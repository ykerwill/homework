package com.abcbank.transaction.performance;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import com.abcbank.transaction.enums.StatusCode;

/** 每轮用独立的账号和交易 ID 前缀，方便对账和清理。 */
final class TestLedger {
    private static final String URL = jdbcUrl(System.getenv().getOrDefault("PERF_DB_HOST", "127.0.0.1"));

    static String jdbcUrl(String host) {
        if (!host.matches("[A-Za-z0-9.-]+")) {
            throw new IllegalArgumentException("Expected a MySQL host name");
        }
        return "jdbc:mysql://" + host + ":3306/core_banking_test"
                + "?rewriteBatchedStatements=true&connectTimeout=3000&socketTimeout=30000";
    }
    final String prefix = "PT" + UUID.randomUUID().toString().replace("-", "").substring(0, 16) + "-";
    final LoadPlan plan;
    private final Map<String, Payment> payments = new ConcurrentHashMap<>();

    record Payment(String id, String from, String to, AtomicReference<String> response) {
        // 只保留第一次响应的状态码，供重发时核对。
        boolean acknowledge(String code) {
            return response.compareAndSet(null, code);
        }
    }

    record Audit(String opening, String closing, String difference, int posted, int rejected,
                 int unresolved, int invalidDetails, int mismatches, int negatives, boolean passed) {}

    TestLedger(LoadPlan plan) {
        this.plan = plan;
    }

    String account(int n) {
        return prefix + "A" + n;
    }

    Payment payment(int index, int from, int to) {
        String id = prefix + "T" + index;
        return payments.computeIfAbsent(id, key ->
                new Payment(key, account(from), account(to), new AtomicReference<>()));
    }

    Connection connect() throws SQLException {
        Connection db = DriverManager.getConnection(URL, System.getenv("SPRING_DATASOURCE_USERNAME"),
                System.getenv("SPRING_DATASOURCE_PASSWORD"));
        if (!"core_banking_test".equals(db.getCatalog())) {
            db.close();
            throw new SQLException("Unexpected database for performance tests");
        }
        return db;
    }

    void prepare() throws SQLException {
        String sql = "INSERT INTO account_balance (account_no, currency_code, account_status, balance_amount,"
                + " updated_datetime) VALUES (?, 'CNY', 'ACTIVE', ?, UTC_TIMESTAMP(6))";
        try (Connection db = connect(); PreparedStatement insert = db.prepareStatement(sql)) {
            db.setAutoCommit(false);
            for (int i = 0; i < plan.accounts(); i++) {
                insert.setString(1, account(i));
                insert.setBigDecimal(2, plan.opening());
                insert.addBatch();
                if ((i + 1) % 500 == 0) {
                    insert.executeBatch();
                }
            }
            insert.executeBatch();
            db.commit();
        }
    }

    Audit reconcile() throws SQLException {
        Map<String, BigDecimal> expected = new HashMap<>();
        for (int i = 0; i < plan.accounts(); i++) {
            expected.put(account(i), plan.opening());
        }
        Map<String, Payment> missing = new HashMap<>(payments);
        int posted = 0, rejected = 0, invalid = 0, mismatches = 0, negatives = 0;
        BigDecimal opening = plan.opening().multiply(BigDecimal.valueOf(plan.accounts()));
        BigDecimal closing = BigDecimal.ZERO;
        try (Connection db = connect()) {
            db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            db.setAutoCommit(false);
            String sql = "SELECT transaction_id, source_account_no, destination_account_no, transaction_amount,"
                    + " transaction_status, status_code, currency_code FROM transaction_detail WHERE transaction_id LIKE ?";
            try (PreparedStatement query = db.prepareStatement(sql)) {
                query.setFetchSize(Integer.MIN_VALUE);
                query.setString(1, prefix + "%");
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        Payment payment = missing.remove(rows.getString(1));
                        if (payment == null || !payment.from().equals(rows.getString(2))
                                || !payment.to().equals(rows.getString(3))
                                || plan.amount().compareTo(rows.getBigDecimal(4)) != 0 || !"CNY".equals(rows.getString(7))) {
                            invalid++;
                            continue;
                        }
                        boolean success = "SUCCESS".equals(rows.getString(5));
                        String code = success ? "0000" : StatusCode.valueOf(rows.getString(6)).getCode();
                        String observed = payment.response().get();
                        if (observed != null && !code.equals(observed)) {
                            invalid++;
                        }
                        if (success) {
                            expected.put(payment.from(), expected.get(payment.from()).subtract(plan.amount()));
                            expected.put(payment.to(), expected.get(payment.to()).add(plan.amount()));
                            if (!payment.id().equals(prefix + "T-1")) posted++;
                        } else {
                            rejected++;
                        }
                    }
                }
            }
            try (PreparedStatement query = db.prepareStatement(
                    "SELECT account_no, balance_amount FROM account_balance WHERE account_no LIKE ?")) {
                query.setString(1, prefix + "%");
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        BigDecimal actual = rows.getBigDecimal(2);
                        BigDecimal wanted = expected.remove(rows.getString(1));
                        closing = closing.add(actual);
                        if (actual.signum() < 0) negatives++;
                        if (wanted == null || actual.compareTo(wanted) != 0) mismatches++;
                    }
                }
            }
            db.commit();
        }
        mismatches += expected.size();
        BigDecimal difference = closing.subtract(opening);
        boolean passed = missing.isEmpty() && invalid == 0 && mismatches == 0 && negatives == 0 && difference.signum() == 0;
        return new Audit(opening.toPlainString(), closing.toPlainString(), difference.toPlainString(),
                posted, rejected, missing.size(), invalid, mismatches, negatives, passed);
    }

    void cleanup() throws SQLException {
        try (Connection db = connect();
             PreparedStatement details = db.prepareStatement("DELETE FROM transaction_detail WHERE transaction_id LIKE ?");
             PreparedStatement accounts = db.prepareStatement("DELETE FROM account_balance WHERE account_no LIKE ?")) {
            db.setAutoCommit(false);
            details.setString(1, prefix + "%");
            details.executeUpdate();
            accounts.setString(1, prefix + "%");
            accounts.executeUpdate();
            db.commit();
        }
    }
}
