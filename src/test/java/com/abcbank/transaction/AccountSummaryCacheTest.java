package com.abcbank.transaction;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.abcbank.transaction.cache.AccountSummaryCache;
import com.abcbank.transaction.dto.TransferRequest;
import com.abcbank.transaction.entity.AccountBalance;
import com.abcbank.transaction.enums.StatusCode;
import com.abcbank.transaction.enums.TransactionStatus;
import com.abcbank.transaction.exception.BankingException;
import com.abcbank.transaction.service.AccountService;
import com.abcbank.transaction.service.TransferService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@EnabledIfEnvironmentVariable(named = "BALANCE_MYSQL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "BALANCE_REDIS_TEST", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/core_banking_test",
        "spring.data.redis.host=127.0.0.1", "spring.data.redis.port=6379", "spring.data.redis.database=15",
        "transaction.cache.ttl=5s"})
class AccountSummaryCacheTest {

    private final String id = UUID.randomUUID().toString();
    private final String source = "00" + id.substring(0, 18);
    private final String destination = "01" + id.substring(0, 18);
    private final String key = "bal:" + source;
    private final String otherKey = "bal:" + destination;
    private boolean seeded;

    @Autowired
    private AccountService accountService;
    @Autowired
    private TransferService transfers;
    @Autowired
    private AccountSummaryCache cache;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("core_banking_test");
        assertThat(redis.hasKey(key)).isFalse();
        assertThat(redis.hasKey(otherKey)).isFalse();
        jdbc.update("INSERT INTO account_balance " +
                "(account_no, currency_code, account_status, balance_amount, updated_datetime) VALUES " +
                "(?, 'CNY', 'ACTIVE', 100.00, '2026-01-01 00:00:00.123456'), " +
                "(?, 'CNY', 'ACTIVE', 0.00, '2026-01-01 00:00:00.123456')", source, destination);
        seeded = true;
    }

    @AfterEach
    void cleanUp() {
        if (seeded) {
            jdbc.update("DELETE FROM transaction_detail WHERE transaction_id = ?", id);
            jdbc.update("DELETE FROM account_balance WHERE account_no IN (?, ?)", source, destination);
            redis.delete(Arrays.asList(key, otherKey));
        }
    }

    @Test
    void cachesOnlyDisplayFieldsAndSkipsDatabaseOnHit() {
        AccountBalance account = accountService.getAccountSummary(source);
        assertThat(account.getBalanceAmount().toPlainString()).isEqualTo("100.00");
        assertThat(redis.opsForValue().get(key)).contains("\"balance_amount\":\"100.00\"", "CNY", "ACTIVE",
                "2026-01-01T00:00:00.123456Z").doesNotContain(source, "version");
        assertThat(redis.getExpire(key, TimeUnit.MILLISECONDS)).isBetween(1L, 5000L);
        AccountBalance hit = cache.getOrLoad(source, accountNo -> {
            throw new AssertionError("Unexpected database read on cache hit");
        });
        assertThat(hit).usingRecursiveComparison().isEqualTo(account);
    }

    @Test
    void staleSummaryCannotOverrideRealTimeBalanceOrSpendingLimit() {
        accountService.getAccountSummary(source);
        jdbc.update("UPDATE account_balance SET balance_amount=1.00 WHERE account_no=?", source);
        assertThat(accountService.getAccountSummary(source).getBalanceAmount()).isEqualByComparingTo("100");
        assertThat(accountService.getBalance(source)).isEqualByComparingTo("1");
        assertThat(transfers.transfer(request()).getStatusCode())
                .isEqualTo(StatusCode.INSUFFICIENT_FUNDS);
        assertThat(redis.hasKey(key)).isTrue();
        assertThat(accountService.getBalance(destination)).isZero();
    }

    @Test
    void evictsBothKeysOnCommitAndLeavesRefilledKeysAloneOnReplay() {
        accountService.getAccountSummary(source);
        accountService.getAccountSummary(destination);
        assertThat(transfers.transfer(request()).getTransactionStatus())
                .isEqualTo(TransactionStatus.SUCCESS);
        assertThat(redis.hasKey(key)).isFalse();
        assertThat(redis.hasKey(otherKey)).isFalse();
        assertThat(accountService.getAccountSummary(source).getBalanceAmount()).isEqualByComparingTo("87.50");
        assertThat(accountService.getAccountSummary(destination).getBalanceAmount()).isEqualByComparingTo("12.50");
        transfers.transfer(request());
        assertThat(redis.hasKey(key)).isTrue();
        assertThat(redis.hasKey(otherKey)).isTrue();
        assertThat(redis.hasKey("txn:" + id)).isFalse();
    }

    @Test
    void malformedDataFallsBackToPrimary() {
        String payload = "{\"balance_amount\":\"5.00\",\"currency_code\":\"CNY\","
                + "\"account_status\":\"ACTIVE\",\"updated_datetime\":\"2026-01-01T00:00:00.123456Z\"}";
        for (String invalid : new String[] {"invalid", "null", "{}", payload.replace("ACTIVE", "UNKNOWN"),
                payload.replace("\"5.00\"", "null"), payload.replace("\"ACTIVE\"", "null"),
                payload.replace("updated_datetime", "legacy_timestamp"),
                payload.replace("5.00", "5.001"), payload.replace("CNY", "USD"), payload.replace("2026", "xxxx")}) {
            redis.opsForValue().set(key, invalid, Duration.ofSeconds(5));
            assertThat(accountService.getAccountSummary(source).getBalanceAmount()).isEqualByComparingTo("100");
            assertThat(redis.opsForValue().get(key)).contains("\"balance_amount\":\"100.00\"");
        }
    }

    @Test
    void failedLookupLeavesNoCacheEntry() {
        String missing = "02" + id.substring(0, 18);
        BankingException failure = assertThrows(BankingException.class, () -> accountService.getAccountSummary(missing));
        assertThat(failure.getErrorCode()).isEqualTo(StatusCode.ACCOUNT_UNAVAILABLE);
        assertThat(redis.hasKey("bal:" + missing)).isFalse();
    }

    @Test
    void cannotCacheUncommittedData(@Autowired TransactionTemplate transactions) {
        assertThrows(IllegalTransactionStateException.class, () ->
                transactions.executeWithoutResult(status -> accountService.getAccountSummary(source)));
        assertThat(redis.hasKey(key)).isFalse();
    }

    private TransferRequest request() {
        return new TransferRequest(id, source, destination, "CNY", new BigDecimal("12.50"), null);
    }
}
