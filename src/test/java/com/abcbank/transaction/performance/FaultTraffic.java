package com.abcbank.transaction.performance;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import static com.abcbank.transaction.performance.TestLedger.Payment;

/** 前两个测试账户留给中断测试。 */
final class FaultTraffic {
    private static final String SERVICE = "http://transaction-service:8080";
    private final RecoveryProbe client;
    private final TestLedger ledger;
    private final List<String> replicas;
    private final AtomicInteger attempts = new AtomicInteger();
    private final AtomicInteger recovered = new AtomicInteger();
    private final AtomicInteger firstFailures = new AtomicInteger();
    private final AtomicInteger slotsMissed = new AtomicInteger();
    private long last, maxGap;

    FaultTraffic(RecoveryProbe client, TestLedger ledger, List<String> replicas) {
        this.client = client;
        this.ledger = ledger;
        this.replicas = replicas;
    }

    int run(boolean crash) throws Exception {
        int rate = crash ? 200 : 100;
        int seconds = crash ? 180 : 600;
        int warmup = rate * 30;
        int count = warmup + rate * seconds;
        var slots = new Semaphore(crash ? 64 : 128);
        var results = new long[count];
        long start = System.nanoTime();
        log("WARMUP rate=" + rate);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            if (!crash) {
                pool.submit(() -> observe("target", replicas.getFirst(), start, seconds + 30));
                pool.submit(() -> observe("survivor", replicas.getLast(), start, seconds + 30));
            }
            var sentinel = crash ? pool.submit(() -> interruptPayment(start)) : null;
            for (int i = 0; i < count; i++) {
                int index = i;
                long due = start + i * 1_000_000_000L / rate;
                pause(due);
                if (i == warmup) log("MEASURE seconds=" + seconds);
                if (i % rate == 0) log("TICK second=" + (i / rate - 30) + " attempts=" + attempts
                        + " firstFailures=" + firstFailures + " recovered=" + recovered + " confirmed=" + confirmations.get());
                if (!slots.tryAcquire()) {
                    slotsMissed.incrementAndGet();
                    continue;
                }
                pool.execute(() -> {
                    try {
                        int from = 2 + index % 9998;
                        var payment = ledger.payment(index, from, 2 + (index + 1) % 9998);
                        if (!crash) issued.put(index, payment);
                        for (int n = 1; n <= 4; n++) {
                            attempts.incrementAndGet();
                            try {
                                var receipt = client.send(SERVICE, payment, "1.00", 1500);
                                if (LoadGenerator.classify(receipt, payment) == RunStatistics.Outcome.POSTED) {
                                    if (n > 1) recovered.incrementAndGet();
                                    results[index] = confirmed(due);
                                    return;
                                }
                                if (!List.of("9001", "9002").contains(receipt.path("status_code").asString(""))) {
                                    log("UNEXPECTED index=" + index);
                                    return;
                                }
                            } catch (IOException e) {
                                log("IO index=" + index + " attempt=" + n + " type=" + e.getClass().getSimpleName());
                            }
                            if (n == 1) firstFailures.incrementAndGet();
                            Thread.sleep(50L * n);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        slots.release();
                    }
                });
            }
            if (sentinel != null) sentinel.get();
        }
        report(results, 0, warmup, "warmup");
        for (int i = warmup; i < count; i += rate) report(results, i, i + rate, "s" + (i - warmup) / rate);
        log("FINISH scheduled=" + count + " attempts=" + attempts + " missed=" + slotsMissed
                + " firstFailures=" + firstFailures + " recovered=" + recovered + " maxGapUs=" + maxGap / 1000);
        if (!crash) {
            int outstanding = 0;
            for (int i = 0; i < count; i++) {
                if (results[i] != 0) continue;
                Payment payment = issued.get(i);
                if (payment == null) continue;
                outstanding++;
                var result = client.send(SERVICE, payment, "1.00", 5000);
                if (LoadGenerator.classify(result, payment) != RunStatistics.Outcome.POSTED)
                    throw new IllegalStateException("Unconfirmed recovery " + i);
                log("FINAL_REPLAY index=" + i);
            }
            log("SETTLED extraReplays=" + outstanding);
        }
        return count - slotsMissed.get() + (crash ? 1 : 0);
    }

    private final AtomicInteger confirmations = new AtomicInteger();
    private final java.util.Map<Integer, Payment> issued = new java.util.concurrent.ConcurrentHashMap<>();

    private void observe(String role, String base, long start, int duration) {
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build()) {
            var request = HttpRequest.newBuilder(URI.create(base + "/actuator/health/readiness"))
                    .timeout(Duration.ofMillis(800)).GET().build();
            for (int i = 0; i < duration; i++) {
                pause(start + TimeUnit.SECONDS.toNanos(i));
                String status;
                try {
                    status = String.valueOf(http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
                } catch (IOException e) {
                    status = e.getClass().getSimpleName();
                }
                log("PROBE role=" + role + " second=" + (i - 30) + " status=" + status);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private synchronized long confirmed(long due) {
        confirmations.incrementAndGet();
        long now = System.nanoTime();
        if (last != 0) maxGap = Math.max(maxGap, now - last);
        last = now;
        return (now - due) / 1000;
    }

    private static void report(long[] times, int begin, int end, String label) {
        long[] sorted = Arrays.stream(times, begin, end).filter(v -> v > 0).sorted().toArray();
        int n = sorted.length;
        System.out.println("LATENCY " + label + " " + n + " " + (n == 0 ? "0 0" :
                sorted[(95*n-1)/100] + " " + sorted[(99*n-1)/100]));
    }

    private boolean interruptPayment(long start) throws Exception {
        pause(start + TimeUnit.SECONDS.toNanos(65));
        Payment p = ledger.payment(-2, 0, 1);
        boolean interrupted = false;
        try (var db = ledger.connect();
             var lock = db.prepareStatement("SELECT account_no FROM account_balance WHERE account_no=? FOR UPDATE")) {
            db.setAutoCommit(false);
            lock.setString(1, p.to());
            try (var rows = lock.executeQuery()) {
                if (!rows.next()) throw new IllegalStateException("Missing sentinel");
            }
            while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(165)) {
                log("HELD request=T-2");
                try {
                    var result = client.send(replicas.getFirst(), p, "1.00", 6000);
                    if (!"9001".equals(result.path("status_code").asString("")))
                        throw new IllegalStateException("Unexpected lock result");
                } catch (IOException e) {
                    log("INTERRUPTED " + e.getClass().getSimpleName());
                    interrupted = true;
                    break;
                }
            }
            db.rollback();
        }
        if (!interrupted || client.details(p) != 0) throw new IllegalStateException("Check interrupted transfer");
        var receipt = client.send(replicas.getLast(), p, "1.00", 5000);
        if (LoadGenerator.classify(receipt, p) != RunStatistics.Outcome.POSTED || client.details(p) != 1
                || !receipt.equals(client.send(replicas.getLast(), p, "1.00", 5000)))
            throw new IllegalStateException("Recovery mismatch");
        log("SENTINEL before=0 after=1 identicalReplay=true");
        return true;
    }

    private static void pause(long due) {
        long left;
        while ((left = due - System.nanoTime()) > 0) LockSupport.parkNanos(left);
    }

    private static void log(String text) {
        System.out.println(Instant.now() + " " + text);
    }
}
