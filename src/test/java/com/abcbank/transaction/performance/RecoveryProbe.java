package com.abcbank.transaction.performance;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import tools.jackson.databind.JsonNode;

import static com.abcbank.transaction.performance.LoadGenerator.JSON;
import static com.abcbank.transaction.performance.TestLedger.Payment;

public final class RecoveryProbe {
    private static final String SERVICE = "http://transaction-service:8080";
    private static final String API = "/api/v1/transfers";
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
            .version(HttpClient.Version.HTTP_1_1).build();
    private final TestLedger ledger;

    private RecoveryProbe(String mode) {
        boolean race = mode.equals("race");
        boolean fault = mode.equals("crash") || mode.equals("node");
        ledger = new TestLedger(new LoadPlan("transfer", 1, 1, 0, 0, 0, 0, fault ? 10000 : race ? 1001 : 64,
                new BigDecimal(fault ? "100000.00" : race ? "100.00" : "10000.00"), new BigDecimal("1.00"), 0, 0, 42));
    }

    public static void main(String[] args) throws Exception {
        if (!LoadGenerator.CLUSTER || args.length != 1) throw new IllegalStateException("Expected ACK test mode");
        new RecoveryProbe(args[0]).run(args[0]);
    }

    private void run(String mode) throws Exception {
        ledger.prepare();
        event("START " + mode + " " + ledger.prefix);
        try (http) {
            var addresses = mode.equals("crash") || mode.equals("node")
                    ? new InetAddress[]{InetAddress.getByName(System.getenv("TARGET_IP")),
                        InetAddress.getByName(System.getenv("SURVIVOR_IP"))}
                    : InetAddress.getAllByName("perf-metrics");
            check(addresses.length == 2, "Expected two ready replicas");
            List<String> replicas = new ArrayList<>();
            for (var address : addresses) {
                String base = "http://" + address.getHostAddress() + ":8080";
                JsonNode response = JSON.readTree(get(base + "/api/v1/accounts/" + ledger.account(0) + "/balance"));
                check(ledger.plan.opening().toPlainString().equals(response.path("balance_amount").asString("")), "Wrong test database");
                replicas.add(base);
            }
            int expected = switch (mode) {
                case "retry" -> retries(replicas);
                case "traffic" -> traffic(replicas);
                case "race" -> race(replicas);
                case "crash", "node" -> new FaultTraffic(this, ledger, replicas).run(mode.equals("crash"));
                default -> throw new IllegalArgumentException("Unexpected probe");
            };
            var audit = ledger.reconcile();
            event("AUDIT " + JSON.writeValueAsString(audit));
            int rejected = mode.equals("race") ? 900 : 0;
            check(audit.passed() && audit.posted() == expected && audit.rejected() == rejected, "Ledger mismatch");
            ledger.cleanup();
            event("PASS " + mode);
        }
    }

    private int race(List<String> replicas) throws Exception {
        var ready = new CountDownLatch(1000);
        var release = new CountDownLatch(1);
        var retries = new java.util.concurrent.atomic.AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 1000; i++) {
                Payment payment = ledger.payment(i, 0, i + 1);
                String base = replicas.get(i % 2);
                results.add(executor.submit(() -> {
                    ready.countDown();
                    release.await();
                    for (int attempt = 0; attempt < 4; attempt++) {
                        try {
                            var result = send(base, payment, "1.00", 30000);
                            if ("0000".equals(code(result))) {
                                success(result, payment);
                                return "0000";
                            }
                            if ("2002".equals(code(result))) {
                                check(payment.acknowledge("2002"), "Duplicate client completion");
                                return "2002";
                            }
                            check(List.of("9001", "9002").contains(code(result)), "Unexpected business code");
                        } catch (IOException failure) {
                            if (attempt == 3) throw failure;
                        }
                        if (attempt < 3) {
                            retries.incrementAndGet();
                            Thread.sleep(100L * (attempt + 1));
                        }
                    }
                    throw new IllegalStateException("Unresolved payment");
                }));
            }
            ready.await();
            event("RELEASE clients=1000 replicas=2");
            release.countDown();
            int posted = 0;
            for (var result : results) if ("0000".equals(result.get())) posted++;
            var closing = balance(0);
            event("RACE posted=" + posted + " insufficient=" + (1000 - posted)
                    + " payerClosing=" + closing + " clientRetries=" + retries.get());
            check(posted == 100 && closing.signum() == 0, "Payer limit violated");
            return posted;
        }
    }

    private int retries(List<String> replicas) throws Exception {
        String first = replicas.getFirst(), second = replicas.getLast();
        Payment transientLock = ledger.payment(1, 0, 1);
        long initial = retryCount(first);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor(); var db = ledger.connect()) {
            lock(db);
            var future = executor.submit(() -> send(first, transientLock, "1.00", 7000));
            try {
                for (int i = 0; i < 80 && retryCount(first) == initial; i++) Thread.sleep(25);
            } finally {
                db.rollback();
            }
            success(future.get(), transientLock);
            long retries = retryCount(first) - initial;
            check(retries > 0, "Expected lock retry");
            event("TRANSIENT_LOCK retries=" + retries + " response=0000");
        }

        Payment exhausted = ledger.payment(2, 0, 1);
        initial = retryCount(first);
        try (var db = ledger.connect()) {
            lock(db);
            try {
                check("9001".equals(code(send(first, exhausted, "1.00", 7000))), "Expected temporary failure");
                check(retryCount(first) - initial == 2, "Retry budget mismatch");
                check(details(exhausted) == 0, "Unexpected committed transfer");
                check(balance(0).compareTo(new BigDecimal("9999.00")) == 0
                        && balance(1).compareTo(new BigDecimal("10001.00")) == 0, "Partial posting");
            } finally {
                db.rollback();
            }
        }
        success(send(second, exhausted, "1.00", 5000), exhausted);
        event("EXHAUSTED retries=2 response=9001 beforeRetryRows=0 balancesUnchanged=true resubmit=0000");

        Payment timeout = ledger.payment(3, 0, 1);
        try (var db = ledger.connect()) {
            lock(db);
            try {
                send(first, timeout, "1.00", 250);
                throw new IllegalStateException("Expected a client timeout");
            } catch (HttpTimeoutException expected) {
                check(details(timeout) == 0, "Expected an uncommitted request");
            } finally {
                db.rollback();
            }
        }
        for (int i = 0; i < 50 && details(timeout) == 0; i++) Thread.sleep(50);
        check(details(timeout) == 1, "Original did not commit after client timeout");
        JsonNode original = JSON.readTree(get(second + API + "/" + timeout.id()));
        JsonNode replay = send(second, timeout, "1.00", 5000);
        success(replay, timeout);
        check(original.equals(replay) && details(timeout) == 1, "Replay receipt mismatch");
        check("1003".equals(code(send(first, timeout, "2.00", 5000))), "Conflict accepted");
        event("CLIENT_TIMEOUT deadlineMs=250 committedBeforeReplay=1 identicalReceipt=true changedAmount=1003");

        Payment concurrent = ledger.payment(4, 0, 1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch gate = new CountDownLatch(1);
            List<Future<JsonNode>> results = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                String base = replicas.get(i % 2);
                results.add(executor.submit(() -> {
                    gate.await();
                    return send(base, concurrent, "1.00", 7000);
                }));
            }
            gate.countDown();
            JsonNode receipt = results.getFirst().get();
            success(receipt, concurrent);
            for (var result : results) check(receipt.equals(result.get()), "Concurrent receipts differ");
            check(details(concurrent) == 1, "Duplicate posting");
            event("CONCURRENT replicas=2 requests=16 identicalReceipts=16 posted=1");
        }
        return 4;
    }

    private int traffic(List<String> replicas) throws Exception {
        long left = postings(replicas.getFirst()), right = postings(replicas.getLast());
        long start = System.nanoTime(), last = start, gap = 0;
        int completed = 0, attempts = 0, recoveries = 0;
        JsonNode firstReceipt = null;
        Payment first = ledger.payment(0, 0, 1);
        event("TRAFFIC_BEGIN");
        while (System.nanoTime() - start < 120_000_000_000L) {
            int from = completed % 64;
            Payment payment = ledger.payment(completed, from, (from + 1) % 64);
            for (int attempt = 1; attempt <= 4; attempt++) {
                attempts++;
                try {
                    JsonNode result = send(SERVICE, payment, "1.00", 1500);
                    if (!List.of("9001", "9002").contains(code(result))) {
                        success(result, payment);
                        if (completed == 0) firstReceipt = result;
                        if (attempt > 1) recoveries++;
                        break;
                    }
                } catch (IOException failure) {
                    event("TRANSPORT " + failure.getClass().getSimpleName());
                }
                check(attempt < 4, "Unresolved client operation");
                Thread.sleep(attempt * 50L);
            }
            completed++;
            if (completed == 100) {
                long a = postings(replicas.getFirst()) - left;
                long b = postings(replicas.getLast()) - right;
                check(a + b >= completed, "No serving replica");
                String host = URI.create(replicas.get(a >= b ? 0 : 1)).getHost();
                event("SERVING lastOctet=" + host.substring(host.lastIndexOf('.') + 1)
                        + " posted=" + Math.max(a, b));
            }
            long now = System.nanoTime();
            gap = Math.max(gap, now - last);
            last = now;
            if (completed % 200 == 0) event("PROGRESS confirmed=" + completed);
            Thread.sleep(40);
        }
        check(firstReceipt != null && firstReceipt.equals(send(SERVICE, first, "1.00", 5000)), "Lost original receipt");
        event("TRAFFIC_END completed=" + completed + " attempts=" + attempts + " recovered=" + recoveries
                + " maxGapMs=" + gap / 1_000_000 + " firstReplayIdentical=true");
        return completed;
    }

    private void lock(Connection db) throws Exception {
        db.setAutoCommit(false);
        try (var statement = db.prepareStatement("SELECT account_no FROM account_balance WHERE account_no=? FOR UPDATE")) {
            statement.setString(1, ledger.account(0));
            try (var rows = statement.executeQuery()) { check(rows.next(), "Missing test account"); }
        }
    }

    private BigDecimal balance(int index) throws Exception {
        try (var db = ledger.connect(); var query = db.prepareStatement("SELECT balance_amount FROM account_balance WHERE account_no=?")) {
            query.setString(1, ledger.account(index));
            try (var rows = query.executeQuery()) {
                check(rows.next(), "Account missing");
                return rows.getBigDecimal(1);
            }
        }
    }

    int details(Payment payment) throws Exception {
        try (var db = ledger.connect(); var query = db.prepareStatement("SELECT COUNT(*) FROM transaction_detail WHERE transaction_id=?")) {
            query.setString(1, payment.id());
            try (var rows = query.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    private long retryCount(String base) throws Exception {
        return get(base + "/actuator/prometheus").lines().filter(line -> line.startsWith("bank_transfer_retries_total "))
                .mapToLong(line -> (long) Double.parseDouble(line.split(" ")[1])).findFirst().orElseThrow();
    }

    private long postings(String base) throws Exception {
        return get(base + "/actuator/prometheus").lines()
                .filter(line -> line.startsWith("bank_transfer_responses_total{result=\"success\"} "))
                .mapToLong(line -> (long) Double.parseDouble(line.split(" ")[1])).findFirst().orElseThrow();
    }

    private String get(String url) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    JsonNode send(String base, Payment payment, String amount, int timeout) throws IOException, InterruptedException {
        var body = JSON.createObjectNode().put("transaction_id", payment.id()).put("source_account_no", payment.from())
                .put("destination_account_no", payment.to()).put("currency_code", "CNY").put("transaction_amount", amount);
        var request = HttpRequest.newBuilder(URI.create(base + API)).timeout(Duration.ofMillis(timeout))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        JsonNode bodyJson = JSON.readTree(response.body());
        int expected = switch (code(bodyJson)) {
            case "1003" -> 409;
            case "9001", "9002" -> 503;
            default -> 200;
        };
        if (response.statusCode() != expected) throw new IOException("Unexpected HTTP status " + response.statusCode());
        return bodyJson;
    }

    private static String code(JsonNode result) { return result.path("status_code").asString(""); }

    private static void success(JsonNode result, Payment payment) {
        check(LoadGenerator.classify(result, payment) == RunStatistics.Outcome.POSTED, "Expected a successful transfer");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static void event(String message) { System.out.println(Instant.now() + " " + message); }
}
