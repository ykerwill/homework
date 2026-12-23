package com.abcbank.transaction.performance;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.HdrHistogram.Histogram;

final class RunStatistics {
    enum Outcome { POSTED, READ, REPLAY, REJECTED_REPLAY, REJECTED, TIMEOUT, ERROR, CONFLICT }
    record Point(double second, double rps, double tps, double p95, double p99,
                 int late, int busy, int failures) {}
    record Timing(long requests, double p50, double p95, double p99) {
        Timing(Histogram h) {
            this(h.getTotalCount(), h.getValueAtPercentile(50) / 1000.0,
                    h.getValueAtPercentile(95) / 1000.0, h.getValueAtPercentile(99) / 1000.0);
        }
    }
    record Summary(double elapsed, int requests, int posted, int reads, int replays, int rejectedReplays, int rejected, int errors,
                   int timeouts, int conflicts, int dropped, double rps, double tps, double average,
                   double p50, double p95, double p99, double max, List<Point> points, int late, int busy,
                   Map<String, Timing> endpoints, Timing scheduled, Timing dispatch) {}

    private final Histogram latency = new Histogram(60_000_000, 3);
    private final Histogram interval = new Histogram(60_000_000, 2);
    private final int[] counts = new int[Outcome.values().length];
    private final List<Point> points = new ArrayList<>();
    private long start, end, last;
    private volatile java.time.Instant startedAt;

    java.time.Instant startedAt() {
        return startedAt;
    }
    private int lastRequests, lastPosted, late, busy;
    private final Map<String, Histogram> endpoints = new TreeMap<>();
    private final Histogram scheduled = new Histogram(2);
    private final Histogram dispatch = new Histogram(2);
    private final Map<String, Histogram> segments = new TreeMap<>();
    private boolean captureWindows;

    void enableWindows() {
        captureWindows = true;
    }

    synchronized Map<String, Timing> windows() {
        Map<String, Timing> result = new TreeMap<>();
        segments.forEach((key, histogram) -> result.put(key, new Timing(histogram)));
        return result;
    }

    synchronized void start(long now) {
        startedAt = java.time.Instant.now();
        start = last = now;
    }

    synchronized void record(String endpoint, Outcome outcome, long nanos, long delay) {
        counts[outcome.ordinal()]++;
        long micros = Math.max(1, nanos / 1000);
        latency.recordValue(micros);
        interval.recordValue(micros);
        endpoints.computeIfAbsent(endpoint, key -> new Histogram(3)).recordValue(micros);
        if (captureWindows) {
            long window = (System.nanoTime() - start) / 300_000_000_000L;
            segments.computeIfAbsent(window + "/" + endpoint, key -> new Histogram(3)).recordValue(micros);
        }
        if (delay >= 0) {
            dispatch.recordValue(delay / 1000);
            scheduled.recordValue((delay + nanos) / 1000);
        }
    }

    synchronized void skip(boolean overdue) {
        if (overdue) late++;
        else busy++;
    }

    private int count(Outcome outcome) {
        return counts[outcome.ordinal()];
    }

    synchronized void sample(boolean finished) {
        if (start == 0 || end != 0) return;
        long now = System.nanoTime();
        if (finished) end = now;
        double seconds = (now - last) / 1e9;
        if (seconds < 0.5 && (!finished || interval.getTotalCount() == 0)) return;
        int requests = (int) latency.getTotalCount();
        int posted = count(Outcome.POSTED);
        points.add(new Point((now - start) / 1e9, (requests - lastRequests) / seconds,
                (posted - lastPosted) / seconds, interval.getValueAtPercentile(95) / 1000.0,
                interval.getValueAtPercentile(99) / 1000.0, late, busy,
                count(Outcome.ERROR) + count(Outcome.TIMEOUT) + count(Outcome.CONFLICT)));
        last = now;
        lastRequests = requests;
        lastPosted = posted;
        interval.reset();
    }

    synchronized Summary summary() {
        double elapsed = start == 0 ? 0 : ((end == 0 ? System.nanoTime() : end) - start) / 1e9;
        int requests = (int) latency.getTotalCount();
        int posted = count(Outcome.POSTED);
        Map<String, Timing> timings = new TreeMap<>();
        endpoints.forEach((name, histogram) -> timings.put(name, new Timing(histogram)));
        return new Summary(elapsed, requests, posted, count(Outcome.READ), count(Outcome.REPLAY), count(Outcome.REJECTED_REPLAY),
                count(Outcome.REJECTED), count(Outcome.ERROR), count(Outcome.TIMEOUT), count(Outcome.CONFLICT),
                late + busy, elapsed > 0 ? requests / elapsed : 0, elapsed > 0 ? posted / elapsed : 0,
                latency.getMean() / 1000, latency.getValueAtPercentile(50) / 1000.0,
                latency.getValueAtPercentile(95) / 1000.0, latency.getValueAtPercentile(99) / 1000.0,
                latency.getMaxValue() / 1000.0, List.copyOf(points), late, busy, timings, new Timing(scheduled), new Timing(dispatch));
    }
}
