package com.abcbank.transaction.performance;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static com.abcbank.transaction.performance.LoadGenerator.JSON;

public final class Benchmark {
    public static void main(String[] args) throws Exception {
        if (!LoadGenerator.CLUSTER) throw new IllegalStateException("ACK test database required");
        for (int i = 0; i < args.length; i++) {
            if (i > 0) Thread.sleep(60000);
            var input = JSON.readTree(args[i]);
            String name = input.path("name").asString();
            boolean calibration = name.startsWith("P0");
            var p = LoadPlan.batch(input);
            if (calibration) {
                p = new LoadPlan("calibration", p.users(), p.seconds(), p.warmup(), 0, 0,
                        p.rate(), p.accounts(), p.opening(), p.amount(), 0, 0, p.seed());
            }
            var job = new LoadGenerator(p);
            if (p.seconds() > 300) job.stats.enableWindows();
            var monitor = new BenchmarkMonitor(name, calibration ? null : new TestLedger(p));
            Thread sampling = Thread.startVirtualThread(monitor);
            String start = Instant.now().toString();
            System.out.println("START " + name + " " + start);
            var worker = Thread.ofPlatform().start(job);
            int unhealthy = 0;
            while (worker.isAlive()) {
                worker.join(1000);
                job.stats.sample(false);
                var summary = job.stats.summary();
                List<RunStatistics.Point> points = summary.points();
                if (points.size() < 2) continue;
                var current = points.getLast();
                var previous = points.get(points.size() - 2);
                boolean slow = current.p99() > 1000 || current.failures() - previous.failures() > current.rps() * .01;
                unhealthy = slow ? unhealthy + 1 : 0;
                if (unhealthy >= 30 || summary.conflicts() > 0) job.stop();
            }
            if (p.seconds() > 300) {
                System.out.println("WINDOWS " + JSON.writeValueAsString(job.stats.windows()));
                System.out.println("COOLDOWN " + Instant.now());
                Thread.sleep(300_000);
            }
            sampling.interrupt();
            sampling.join(5000);
            var state = job.state();
            if ("spike".equals(p.scenario())) job.printSpikeResults();
            System.out.println("RESULT " + JSON.writeValueAsString(Map.of("name", name, "start", start,
                    "end", Instant.now().toString(), "measuredAt", String.valueOf(job.stats.startedAt()), "run", state)));
            var s = state.stats();
            System.out.printf("DONE %s %s %d %.1f %.1f %.1f %d %d %d%n", name, state.phase(), s.requests(),
                    s.rps(), s.p95(), s.p99(), s.late(), s.busy(), s.errors() + s.timeouts());
            if (name.startsWith("P2-") && s.dropped() > 0 && s.errors() == 0 && s.timeouts() == 0
                    && "complete".equals(state.phase()) && state.audit().passed() && s.posted() == state.audit().posted()) {
                System.out.println("REVIEW " + name);
                return;
            }
            if (!"complete".equals(state.phase()) || s.requests() == 0 || s.errors() + s.timeouts() > s.requests() * .01
                    || (!calibration && (state.audit() == null || !state.audit().passed()
                    || state.audit().posted() != s.posted() || s.rejected() > 0))) {
                throw new IllegalStateException("Stop and review " + name);
            }
        }
    }
}
