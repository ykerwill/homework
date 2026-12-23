package com.abcbank.transaction.performance;

import com.abcbank.transaction.TransactionApplication;
import com.abcbank.transaction.dto.TransferRequest;
import com.abcbank.transaction.service.AccountService;
import com.abcbank.transaction.service.TransferService;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static com.abcbank.transaction.performance.LoadGenerator.JSON;

public final class RedisRecoveryProbe {
    public static void main(String[] args) throws Exception {
        String host = System.getenv("SPRING_DATA_REDIS_HOST");
        String url = System.getenv("SPRING_DATASOURCE_URL");
        require(LoadGenerator.CLUSTER && host != null && url != null
                && url.endsWith("/core_banking_test") && "15".equals(System.getenv("SPRING_DATA_REDIS_DATABASE")),
                "Expected isolated test services");
        try (var gate = new RedisGate(host);
             var app = SpringApplication.run(TransactionApplication.class, "--server.port=0", "--server.address=127.0.0.1",
                     "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.port=" + gate.port())) {
            verify(app, gate);
        }
    }

    static void verify(ConfigurableApplicationContext app, RedisGate gate) throws Exception {
        var ledger = new TestLedger(new LoadPlan("transfer", 1, 1, 0, 0, 0, 0, 2,
                new BigDecimal("100.00"), new BigDecimal("1.00"), 0, 0, 42));
        var accounts = app.getBean(AccountService.class);
        var transfers = app.getBean(TransferService.class);
        var redis = app.getBean(StringRedisTemplate.class);
        var payment = ledger.payment(0, 0, 1);
        var request = new TransferRequest(payment.id(), payment.from(), payment.to(), "CNY", ledger.plan.amount(), null);
        String key = "bal:" + payment.from();
        require("core_banking_test".equals(app.getBean(org.springframework.jdbc.core.JdbcTemplate.class)
                .queryForObject("SELECT DATABASE()", String.class)), "Wrong application database");
        awaitRedis(redis, key);
        event("PREPARE " + ledger.prefix);
        ledger.prepare();
        amount(accounts.getAccountSummary(payment.from()).getBalanceAmount(), "100.00");
        require(Boolean.TRUE.equals(redis.hasKey(key)), "Initial cache miss");
        event("CACHED opening=100.00");
        gate.disconnect();
        long down = System.nanoTime();
        require(!reachable(redis, key), "Fault did not take effect");
        var receipt = transfers.transfer(request);
        require(receipt.isSuccessful() && payment.acknowledge("0000"), "Posting failed");
        amount(accounts.getBalance(payment.from()), "99.00");
        amount(accounts.getAccountSummary(payment.from()).getBalanceAmount(), "99.00");
        amount(accounts.getAccountSummary(payment.to()).getBalanceAmount(), "101.00");
        event("OFFLINE committed=1 balance=99.00 summaries=99.00,101.00");
        // 等缓存自然过期后再恢复 Redis。
        Thread.sleep(6000);
        require(!reachable(redis, key), "Expected an open circuit");
        gate.resume();
        long restored = System.nanoTime();
        awaitRedis(redis, key);
        long connected = System.nanoTime();
        require(!Boolean.TRUE.equals(redis.hasKey(key)), "Expected expired summary");
        amount(accounts.getAccountSummary(payment.from()).getBalanceAmount(), "99.00");
        String cached = redis.opsForValue().get(key);
        require(cached != null && "99.00".equals(JSON.readTree(cached).path("balance_amount").asString("")), "Refill failed");
        require(JSON.valueToTree(receipt).equals(JSON.valueToTree(transfers.transfer(request))), "Replay mismatch");
        event("RESTORED blockedMs=" + (restored - down) / 1000000 + " reconnectMs=" + (connected - restored) / 1000000
                + " cached=99.00 identicalReceipt=true");
        var audit = ledger.reconcile();
        event("AUDIT " + JSON.writeValueAsString(audit));
        require(audit.passed() && audit.posted() == 1, "Ledger mismatch");
        redis.delete(java.util.List.of(key, "bal:" + payment.to()));
        ledger.cleanup();
        event("PASS redis");
    }

    private static void awaitRedis(StringRedisTemplate redis, String key) throws InterruptedException {
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (!reachable(redis, key)) {
            require(System.nanoTime() < deadline, "Redis connection timeout");
            Thread.sleep(100);
        }
    }

    private static boolean reachable(StringRedisTemplate redis, String key) {
        try {
            redis.hasKey(key);
            return true;
        } catch (org.springframework.dao.DataAccessException expected) {
            return false;
        }
    }

    private static void amount(BigDecimal amount, String expected) {
        require(amount.compareTo(new BigDecimal(expected)) == 0, "Balance mismatch");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static void event(String message) {
        System.out.println("REDIS_TEST " + Instant.now() + " " + message);
    }

    static final class RedisGate implements AutoCloseable {
        private final ServerSocket listener;
        private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
        private volatile boolean blocked;

        RedisGate(String host) throws IOException {
            listener = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            Thread.startVirtualThread(() -> {
                while (!listener.isClosed()) {
                    try {
                        Socket client = listener.accept();
                        clients.add(client);
                        Thread.startVirtualThread(() -> forward(client, host));
                    } catch (IOException failure) {
                        if (!listener.isClosed()) throw new IllegalStateException(failure);
                    }
                }
            });
        }

        int port() { return listener.getLocalPort(); }

        private void forward(Socket client, String host) {
            try (client) {
                if (blocked) return;
                try (Socket upstream = new Socket(host, 6379)) {
                    Thread.startVirtualThread(() -> copy(upstream, client));
                    copy(client, upstream);
                }
            } catch (IOException ignored) {
                // 模拟断网时会主动断开连接。
            } finally {
                clients.remove(client);
            }
        }

        private static void copy(Socket from, Socket to) {
            try (from; to) {
                from.getInputStream().transferTo(to.getOutputStream());
            } catch (IOException ignored) {
                // 一端断开后，另一端也会关闭。
            }
        }

        void disconnect() throws IOException {
            blocked = true;
            for (Socket client : clients) client.close();
        }

        void resume() { blocked = false; }

        @Override
        public void close() throws IOException {
            listener.close();
            disconnect();
        }
    }
}
