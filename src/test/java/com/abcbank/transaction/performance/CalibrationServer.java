package com.abcbank.transaction.performance;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/** P0 直接返回模拟回执，用来测压测工具的吞吐量。 */
public final class CalibrationServer {
    public static void main(String[] args) throws Exception {
        var server = HttpServer.create(new InetSocketAddress(8080), 256);
        var body = """
                {"status_code":"0000","transaction_status":"SUCCESS","transaction_id":"calibration","currency_code":"CNY"}
                """.getBytes(StandardCharsets.UTF_8);
        server.createContext("/transfers", exchange -> {
            try (exchange) {
                exchange.getRequestBody().transferTo(OutputStream.nullOutputStream());
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }
}
