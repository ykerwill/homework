package com.abcbank.transaction.performance;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;

record BenchmarkMonitor(String name, TestLedger ledger) implements Runnable {
    private static final String STATUS = """
            SHOW GLOBAL STATUS WHERE Variable_name IN ('Threads_running','Threads_connected','Innodb_row_lock_waits',
            'Innodb_row_lock_time','Innodb_deadlocks','Innodb_log_waits','Innodb_data_fsyncs','Com_commit',
            'Innodb_buffer_pool_reads','Innodb_data_written','Slow_queries')
            """;

    public void run() {
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            while (!Thread.currentThread().isInterrupted()) {
                Map<String,Object> data = new TreeMap<>();
                data.put("name", name);
                data.put("at", Instant.now().toString());
                try {
                    Path file = Path.of("/sys/fs/cgroup/cpu.stat");
                    if (!Files.exists(file)) file = Path.of("/sys/fs/cgroup/cpu/cpu.stat");
                    for (String line : Files.readAllLines(file)) {
                        String[] parts = line.split(" ");
                        data.put(parts[0], Long.parseLong(parts[1]));
                    }
                } catch (Exception e) {
                    data.put("cpuUnavailable", true);
                }
                if (ledger != null) {
                    try (var db = ledger.connect(); var statement = db.createStatement();
                         var rows = statement.executeQuery(STATUS)) {
                        while (rows.next()) data.put(rows.getString(1), rows.getLong(2));
                    } catch (Exception e) {
                        data.put("dbUnavailable", true);
                    }
                }
                try {
                    for (var address : InetAddress.getAllByName("perf-metrics")) {
                        var url = URI.create("http://" + address.getHostAddress() + ":8080/actuator/prometheus");
                        var request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(2)).build();
                        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                        var metrics = new TreeMap<String,Double>();
                        for (String line : response.body().split("\n")) {
                            if (!line.startsWith("process_cpu_") && !line.startsWith("hikaricp_connections_")
                                    && !line.startsWith("jvm_gc_live_data_size_bytes")
                                    && !line.startsWith("jvm_memory_used_bytes{area=\"heap\"")
                                    && !line.startsWith("jvm_threads_live_threads")
                                    && !line.startsWith("bank_transfer_") && !line.startsWith("jvm_gc_pause_seconds_")
                                    && !line.startsWith("http_server_requests_seconds_")) continue;
                            int split = line.lastIndexOf(' ');
                            if (split > 0) metrics.put(line.substring(0, split), Double.parseDouble(line.substring(split + 1)));
                        }
                        data.put("pod-" + address.getHostAddress().substring(address.getHostAddress().lastIndexOf('.') + 1),metrics);
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    data.put("metricsUnavailable", true);
                }
                System.out.println("SAMPLE " + LoadGenerator.JSON.writeValueAsString(data));
                Thread.sleep(15000);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
