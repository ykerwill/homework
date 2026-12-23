package com.abcbank.transaction.performance;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import static com.abcbank.transaction.performance.LoadGenerator.JSON;

public final class PerformanceApplication {
    private static final String HOST = "127.0.0.1:9090";
    private final String password = System.getenv().getOrDefault("PERF_PASSWORD", "");
    private volatile String session;
    private volatile long expires;
    private volatile LoadGenerator active;

    public static void main(String[] args) throws IOException, ClassNotFoundException {
        // 用 PropertiesLauncher 启动时需要显式加载 MySQL 驱动。
        Class.forName("com.mysql.cj.jdbc.Driver");
        PerformanceApplication console = new PerformanceApplication();
        if (console.password.isBlank()) {
            throw new IllegalStateException("PERF_PASSWORD is required");
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 9090), 16);
        server.createContext("/", console::handle);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        var timer = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());
        timer.scheduleAtFixedRate(() -> {
            LoadGenerator job = console.active;
            if (job != null && !job.done()) job.stats.sample(false);
        }, 1, 1, TimeUnit.SECONDS);
        server.start();
        System.out.println("Performance console at http://" + HOST);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("Cache-Control", "no-store");
            headers.set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'");
            headers.set("X-Content-Type-Options", "nosniff");
            try {
                route(exchange);
            } catch (IllegalArgumentException | JacksonException invalid) {
                json(exchange, 400, Map.of("error", invalid instanceof IllegalArgumentException
                        ? invalid.getMessage() : "请求格式有误"));
            }
        }
    }

    private void route(HttpExchange exchange) throws IOException {
        var headers = exchange.getRequestHeaders();
        String path = exchange.getRequestURI().getPath();
        boolean get = "GET".equals(exchange.getRequestMethod());
        if (!HOST.equals(headers.getFirst("Host"))) {
            json(exchange, 403, Map.of("error", "请使用本机控制台地址"));
            return;
        }
        if (get && (path.equals("/") || path.equals("/console.css") || path.equals("/console.js"))) {
            String page = path.equals("/") ? "/index.html" : path;
            String type = page.endsWith(".js") ? "text/javascript" : page.endsWith(".css") ? "text/css" : "text/html";
            try (var content = getClass().getResourceAsStream("/performance" + page)) {
                send(exchange, 200, type, content.readAllBytes());
            }
            return;
        }
        if (!get && (!"POST".equals(exchange.getRequestMethod())
                || !("http://" + HOST).equals(headers.getFirst("Origin"))
                || !"application/json".equals(headers.getFirst("Content-Type")))) {
            json(exchange, 403, Map.of("error", "请从控制台提交请求"));
            return;
        }
        if (!get && path.equals("/api/login")) {
            JsonNode body = read(exchange);
            if ("tester".equals(body.path("user").asString("")) && !password.isBlank()
                    && password.equals(body.path("password").asString(""))) {
                session = UUID.randomUUID().toString();
                expires = System.currentTimeMillis() + 3_600_000;
                exchange.getResponseHeaders().set("Set-Cookie",
                        "console=" + session + "; Path=/api; HttpOnly; SameSite=Strict; Max-Age=3600");
                json(exchange, 200, Map.of("user", "tester"));
            } else {
                json(exchange, 401, Map.of("error", "用户名或密码不正确"));
            }
            return;
        }
        String cookie = headers.getFirst("Cookie");
        if (session == null || System.currentTimeMillis() >= expires || cookie == null
                || !Arrays.asList(cookie.split("; *")).contains("console=" + session)) {
            json(exchange, 401, Map.of("error", "请先登录"));
            return;
        }
        if (get && path.equals("/api/state")) {
            LoadGenerator run = active;
            json(exchange, 200, run == null ? Map.of("phase", "idle", "done", true) : run.state());
        } else if (!get && path.equals("/api/start")) {
            LoadPlan plan = LoadPlan.parse(read(exchange));
            if (start(plan)) json(exchange, 202, Map.of("started", true));
            else json(exchange, 409, Map.of("error", "已有测试正在运行"));
        } else if (!get && path.equals("/api/stop")) {
            LoadGenerator run = active;
            if (run != null) run.stop();
            json(exchange, 200, Map.of("stopping", true));
        } else if (!get && path.equals("/api/logout")) {
            session = null;
            exchange.getResponseHeaders().set("Set-Cookie", "console=; Path=/api; HttpOnly; SameSite=Strict; Max-Age=0");
            json(exchange, 200, Map.of("ok", true));
        } else {
            json(exchange, 404, Map.of("error", "未知操作"));
        }
    }

    private synchronized boolean start(LoadPlan plan) {
        if (active != null && !active.done()) return false;
        active = new LoadGenerator(plan);
        Thread.startVirtualThread(active);
        return true;
    }

    private static JsonNode read(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readNBytes(4097);
        if (body.length > 4096) throw new IllegalArgumentException("请求过长");
        return JSON.readTree(body);
    }

    private static void json(HttpExchange exchange, int status, Object body) throws IOException {
        send(exchange, status, "application/json", JSON.writeValueAsBytes(body));
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type + "; charset=" + StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }
}
