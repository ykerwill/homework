package com.abcbank.transaction.performance;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import com.abcbank.transaction.performance.RunStatistics.Outcome;
import com.abcbank.transaction.performance.TestLedger.Payment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class LoadGenerator implements Runnable {
    static final boolean CLUSTER = System.getenv("PERF_DB_HOST") != null;
    static final String API = CLUSTER ? "http://transaction-service:8080/api/v1" : "http://127.0.0.1:18080/api/v1";
    static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(3)).build();

    final LoadPlan plan;
    final RunStatistics stats = new RunStatistics();
    private final RunStatistics[] stages;
    private volatile String phase = "preparing";
    private volatile String message = "";
    private volatile String batch = "";
    private volatile TestLedger.Audit audit;
    private volatile boolean cancelled;
    private volatile boolean limited;
    private volatile boolean done;

    LoadGenerator(LoadPlan plan) {
        this.plan = plan;
        stages = "spike".equals(plan.scenario())
                ? new RunStatistics[] {new RunStatistics(), new RunStatistics(), new RunStatistics()} : null;
    }

    record State(String phase, String batch, String message, boolean done, LoadPlan plan,
                 RunStatistics.Summary stats, TestLedger.Audit audit) {}

    State state() {
        return new State(phase, batch, message, done, plan, stats.summary(), audit);
    }

    boolean done() {
        return done;
    }

    static int spikeStage(long elapsedNanos) {
        if (elapsedNanos < 60_000_000_000L) return 0;
        return elapsedNanos < 90_000_000_000L ? 1 : 2;
    }

    void printSpikeResults() {
        for (int i = 0; i < stages.length; i++) {
            var s = stages[i].summary();
            var timing = s.endpoints().get("transfer");
            System.out.println("STAGE " + i + " " + JSON.writeValueAsString(java.util.Map.of(
                    "seconds", switch (i) { case 0 -> 60; case 1 -> 30; default -> 120; },
                    "users", i == 1 ? 128 : 4, "posted", s.posted(), "latency", timing)));
        }
    }

    void stop() {
        cancelled = true;
    }

    @Override
    public void run() {
        try {
            if (plan.warmup() > 0) {
                phase = "warmup";
                runPhase(true);
            }
            if (!cancelled) {
                limited = false;
                phase = "preparing";
                runPhase(false);
            }
            phase = cancelled ? "stopped" : "complete";
            if (limited) message = "达到单阶段请求上限，已提前结束。";
        } catch (Exception failure) {
            phase = "failed";
            message = "测试未完成，请检查交易服务、测试库与控制台日志。";
            System.err.println("Test " + batch + " failed: " + failure.getClass().getSimpleName());
        } finally {
            stats.sample(true);
            done = true;
        }
    }

    private void runPhase(boolean warming) throws Exception {
        TestLedger ledger = new TestLedger(plan);
        if ("calibration".equals(plan.scenario())) {
            if (!warming) phase = "running";
            generate(ledger, warming ? new RunStatistics() : stats, warming ? plan.warmup() : plan.seconds(), 0);
            return;
        }
        batch = ledger.prefix;
        ledger.prepare();
        boolean keepBatch = false;
        try {
            // 压测前核对初始余额，确认服务连的是测试库。
            JsonNode check = send(get("/accounts/" + ledger.account(0) + "/balance"));
            if (!"0000".equals(check.path("status_code").asString(""))
                    || !plan.opening().toPlainString().equals(check.path("balance_amount").asString(""))) {
                throw new IllegalStateException("Test account check failed");
            }
            if (cancelled) return;
            if ("receipt".equals(plan.scenario())) {
                Payment seed = ledger.payment(-1, 0, 1);
                keepBatch = true;
                if (classify(send(post(seed)), seed) != Outcome.POSTED) {
                    throw new IllegalArgumentException("Receipt setup needs a funded account");
                }
            }
            RunStatistics counter = warming ? new RunStatistics() : stats;
            if (!warming) phase = "running";
            keepBatch = true;
            generate(ledger, counter, warming ? plan.warmup() : plan.seconds(), warming ? 0 : plan.ramp());
            if (!warming) phase = "checking";
            TestLedger.Audit result = ledger.reconcile();
            if (!warming) audit = result;
            if (!result.passed() || counter.summary().conflicts() > 0) {
                throw new IllegalStateException("Reconciliation failed, retained batch " + batch);
            }
            keepBatch = false;
        } finally {
            // 对账没通过时保留测试数据，方便排查。
            if (!keepBatch) ledger.cleanup();
        }
    }

    private void generate(TestLedger ledger, RunStatistics counter, int seconds, int ramp) {
        long start = System.nanoTime();
        long deadline = start + seconds * 1_000_000_000L;
        counter.start(start);
        boolean spike = "spike".equals(plan.scenario());
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            if (plan.rate() == 0) {
                AtomicInteger next = new AtomicInteger();
                int users = spike && counter != stats ? 4 : plan.users();
                for (int i = 0; i < users; i++) {
                    boolean extra = spike && i >= 4;
                    long join = start + (extra ? 60_000_000_000L : i * 1_000_000_000L * ramp / plan.users());
                    long stop = extra ? start + 90_000_000_000L : deadline;
                    workers.execute(() -> {
                        pauseUntil(join);
                        while (!cancelled && System.nanoTime() < stop) {
                            int index = next.getAndIncrement();
                            if (index >= LoadPlan.MAX_REQUESTS) {
                                limited = true;
                                return;
                            }
                            RunStatistics stage = spike && counter == stats
                                    ? stages[spikeStage(System.nanoTime() - start)] : null;
                            request(ledger, counter, index, -1, stage);
                            if (plan.sleepMs() > 0) {
                                pauseUntil(Math.min(deadline, System.nanoTime() + plan.sleepMs() * 1_000_000L));
                            }
                        }
                    });
                }
            } else {
                // 错过的请求不补发，避免服务恢复时流量骤增。
                Semaphore slots = new Semaphore(plan.users());
                int total = seconds * plan.rate();
                for (int i = 0; i < total; i++) {
                    long due = start + i * 1_000_000_000L / plan.rate();
                    pauseUntil(due);
                    if (cancelled) break;
                    boolean late = System.nanoTime() >= start + (i + 1L) * 1_000_000_000L / plan.rate();
                    if (late || !slots.tryAcquire()) {
                        counter.skip(late);
                        continue;
                    }
                    int index = i;
                    workers.execute(() -> {
                        try {
                                request(ledger, counter, index, due, null);
                        } finally {
                            slots.release();
                        }
                    });
                }
                pauseUntil(deadline);
            }
        }
        counter.sample(true);
    }

    private void pauseUntil(long deadline) {
        long remaining;
        while (!cancelled && !limited && (remaining = deadline - System.nanoTime()) > 0) {
            LockSupport.parkNanos(Math.min(remaining, 50_000_000L));
        }
    }

    private void request(TestLedger ledger, RunStatistics counter, int index, long due, RunStatistics stage) {
        String scenario = plan.scenario();
        if ("spike".equals(scenario)) scenario = "transfer";
        if (scenario.equals("mixed")) {
            scenario = switch (index % 4) {
                case 0 -> "balance";
                case 1 -> "summary";
                default -> "transfer";
            };
        }
        Payment payment = null;
        HttpRequest request;
        if (scenario.equals("calibration")) {
            request = post(ledger.payment(-1, 0, 1));
        } else if (scenario.equals("transfer") || scenario.equals("debit")) {
            payment = payment(ledger, index, scenario.equals("debit"));
            request = post(payment);
        } else if (scenario.equals("receipt")) {
            request = get("/transfers/" + ledger.prefix + "T-1");
        } else {
            int account = new SplittableRandom(plan.seed() + index).nextInt(plan.accounts());
            request = get("/accounts/" + ledger.account(account) + "/" + scenario);
        }

        long start = System.nanoTime();
        Outcome outcome;
        try {
            outcome = classify(send(request), payment);
        } catch (HttpTimeoutException timeout) {
            outcome = Outcome.TIMEOUT;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            outcome = Outcome.ERROR;
        } catch (IOException | RuntimeException failure) {
            outcome = Outcome.ERROR;
        }
        long elapsed = System.nanoTime() - start;
        counter.record(scenario, outcome, elapsed, due == -1 ? -1 : start - due);
        if (stage != null) stage.record(scenario, outcome, elapsed, -1);
    }

    Payment payment(TestLedger ledger, int index, boolean singlePayer) {
        // 重发时沿用上一笔的序号，生成相同的交易内容。
        if (index % 2 == 1 && new SplittableRandom(index - (long) plan.seed()).nextInt(100) < plan.repeats() * 2) {
            index--;
        }
        SplittableRandom random = new SplittableRandom(plan.seed() + (long) index);
        int n = plan.accounts();
        int to = singlePayer ? random.nextInt(1, n) : random.nextInt(100) < plan.hot() ? 0 : random.nextInt(n);
        int from = singlePayer ? 0 : random.nextInt(n - 1);
        if (from >= to) from++;
        return ledger.payment(index, from, to);
    }

    static Outcome classify(JsonNode result, Payment payment) {
        String code = result.path("status_code").asString("");
        boolean ok = "0000".equals(code);
        if (!ok && !code.matches("200[1-4]")) return Outcome.ERROR;
        if (payment == null) return ok ? Outcome.READ : Outcome.REJECTED;
        if (ok && (!payment.id().equals(result.path("transaction_id").asString(""))
                || !"SUCCESS".equals(result.path("transaction_status").asString("")))) return Outcome.ERROR;
        if (!payment.acknowledge(code)) {
            if (!code.equals(payment.response().get())) return Outcome.CONFLICT;
            return ok ? Outcome.REPLAY : Outcome.REJECTED_REPLAY;
        }
        return ok ? Outcome.POSTED : Outcome.REJECTED;
    }

    private static HttpRequest.Builder endpoint(String path) {
        return HttpRequest.newBuilder(URI.create(API + path)).timeout(Duration.ofSeconds(8));
    }

    private static HttpRequest get(String path) {
        return endpoint(path).GET().build();
    }

    private HttpRequest post(Payment payment) {
        String body = JSON.createObjectNode().put("transaction_id", payment.id())
                .put("source_account_no", payment.from()).put("destination_account_no", payment.to())
                .put("currency_code", "CNY").put("transaction_amount", plan.amount().toPlainString()).toString();
        HttpRequest.Builder builder = "calibration".equals(plan.scenario())
                ? HttpRequest.newBuilder(URI.create("http://perf-echo:8080/transfers")).timeout(Duration.ofSeconds(8))
                : endpoint("/transfers");
        return builder.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private static JsonNode send(HttpRequest request) throws IOException, InterruptedException {
        HttpResponse<byte[]> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
        return JSON.readTree(response.body());
    }
}
