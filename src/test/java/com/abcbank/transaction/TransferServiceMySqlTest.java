package com.abcbank.transaction;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import javax.sql.DataSource;

import com.abcbank.transaction.dto.TransferReceipt;
import com.abcbank.transaction.dto.TransferRequest;
import com.abcbank.transaction.enums.StatusCode;
import com.abcbank.transaction.enums.TransactionStatus;
import com.abcbank.transaction.exception.BankingException;
import com.abcbank.transaction.mapper.AccountBalanceMapper;
import com.abcbank.transaction.service.AccountService;
import com.abcbank.transaction.service.TransferService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

@EnabledIfEnvironmentVariable(named = "BALANCE_MYSQL_TEST", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.datasource.url=jdbc:mysql://localhost:3306/core_banking_test",
                "transaction.cache.ttl=0s"})
class TransferServiceMySqlTest {

    private final String prefix = UUID.randomUUID().toString().substring(0, 18) + "-";
    private final String source = prefix + "Z";
    private final String destination = prefix + "A";
    private final String id = prefix + "T";
    private boolean testSchema;

    @Autowired
    private TransferService transfers;
    @Autowired
    private AccountService accountService;
    @Autowired
    private JdbcTemplate jdbc;
    @MockitoSpyBean
    private AccountBalanceMapper accounts;

    @BeforeEach
    void checkSchema() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("core_banking_test");
        testSchema = true;
    }

    @AfterEach
    void cleanUp() {
        if (testSchema) {
            jdbc.update("DELETE FROM transaction_detail WHERE transaction_id LIKE ?", prefix + "%");
            jdbc.update("DELETE FROM account_balance WHERE account_no LIKE ?", prefix + "%");
        }
    }

    @Test
    void replaysCommittedReceiptAfterBalanceIsExhausted() {
        seed("12.50", "0");
        TransferReceipt first = transfers.transfer(payment(id, "12.5", " 房租 "));
        TransferReceipt replay = transfers.transfer(payment(id, "12.50", "房租"));
        assertThat(first.getTransactionStatus()).isEqualTo(TransactionStatus.SUCCESS);
        assertThat(first.getPostingDatetime()).isAfterOrEqualTo(first.getTransactionDatetime());
        assertThat(replay).usingRecursiveComparison().isEqualTo(first);
        assertThat(transfers.getReceipt(id)).usingRecursiveComparison().isEqualTo(first);
        assertThat(accounts.findByAccountNo(source).getUpdatedDatetime()).isEqualTo(first.getPostingDatetime());
        assertThat(accounts.findByAccountNo(destination).getUpdatedDatetime()).isEqualTo(first.getPostingDatetime());
        assertCode(StatusCode.IDEMPOTENCY_CONFLICT, () -> transfers.transfer(payment(id, "12.51", "房租")));
        assertCode(StatusCode.IDEMPOTENCY_CONFLICT, () -> transfers.transfer(payment(id, "12.50", "租金")));
        assertThat(detailCount()).isOne();
        checkBalances("0", "12.50");
    }

    @Test
    void rejectionStaysFinalAfterBalanceChanges() {
        seed("10", "30");
        TransferRequest original = payment(id, "20", null);
        TransferReceipt rejected = transfers.transfer(original);
        assertThat(rejected.getTransactionStatus()).isEqualTo(TransactionStatus.FAILED);
        assertThat(rejected.getStatusCode()).isEqualTo(StatusCode.INSUFFICIENT_FUNDS);
        assertThat(rejected.getPostingDatetime()).isNull();
        transfers.transfer(new TransferRequest(id + "2", destination, source, "CNY", new BigDecimal("30"), null));
        assertThat(transfers.transfer(original)).usingRecursiveComparison().isEqualTo(rejected);
        checkBalances("40", "0");
        assertThat(transfers.transfer(payment(id + "3", "20", null)).getTransactionStatus())
                .isEqualTo(TransactionStatus.SUCCESS);
        checkBalances("20", "20");
        assertThat(detailCount()).isEqualTo(3);
    }

    @ParameterizedTest
    @CsvSource({"USD,CNY,CNY", "CNY,USD,CNY", "USD,USD,USD", "CNY,CNY,USD"})
    void rejectsUnsupportedOrMismatchedCurrencyOnce(String sourceCurrency, String destinationCurrency,
                                                   String requestCurrency) {
        seed("10", "20");
        jdbc.update("UPDATE account_balance SET currency_code=? WHERE account_no=?", sourceCurrency, source);
        jdbc.update("UPDATE account_balance SET currency_code=? WHERE account_no=?", destinationCurrency, destination);
        TransferRequest request = new TransferRequest(id, source, destination, requestCurrency, BigDecimal.ONE, null);

        assertThat(transfers.transfer(request).getStatusCode()).isEqualTo(StatusCode.CURRENCY_MISMATCH);
        assertThat(transfers.transfer(request).getStatusCode()).isEqualTo(StatusCode.CURRENCY_MISMATCH);
        assertThat(transfers.getReceipt(id).getTransactionStatus()).isEqualTo(TransactionStatus.FAILED);
        assertThat(detailCount()).isOne();
        assertThat(jdbc.queryForObject("SELECT currency_code FROM transaction_detail WHERE transaction_id=?",
                String.class, id)).isEqualTo(requestCurrency);
        assertThat(accounts.findByAccountNo(source).getBalanceAmount()).isEqualByComparingTo("10");
        assertThat(accounts.findByAccountNo(destination).getBalanceAmount()).isEqualByComparingTo("20");
    }

    @Test
    void rejectsUnsupportedCurrencyOnAccountReads() {
        seed("10", "20");
        jdbc.update("UPDATE account_balance SET currency_code='USD' WHERE account_no=?", source);
        assertCode(StatusCode.CURRENCY_MISMATCH, () -> accountService.getBalance(source));
        assertCode(StatusCode.CURRENCY_MISMATCH, () -> accountService.getAccountSummary(source));
    }

    @Test
    void rejectsMissingFrozenMismatchedAndOverflowWithoutMovingFunds() {
        seed("1", "99999999999999999.99");
        Instant before = accounts.findByAccountNo(source).getUpdatedDatetime();
        assertThat(transfers.transfer(payment(id, "0.01", null)).getStatusCode())
                .isEqualTo(StatusCode.BALANCE_LIMIT_EXCEEDED);
        TransferRequest wrongCurrency = new TransferRequest(id + "2", source, destination, "USD", BigDecimal.ONE, null);
        assertThat(transfers.transfer(wrongCurrency).getStatusCode()).isEqualTo(StatusCode.CURRENCY_MISMATCH);
        TransferRequest missing = new TransferRequest(id + "3", source, prefix + "missing", "CNY", BigDecimal.ONE, null);
        assertThat(transfers.transfer(missing).getStatusCode()).isEqualTo(StatusCode.ACCOUNT_UNAVAILABLE);
        jdbc.update("UPDATE account_balance SET account_status = 'FROZEN' WHERE account_no = ?", destination);
        assertThat(transfers.transfer(payment(id + "4", "1", null)).getStatusCode())
                .isEqualTo(StatusCode.ACCOUNT_UNAVAILABLE);
        checkBalances("1", "99999999999999999.99");
        assertThat(accounts.findByAccountNo(source).getUpdatedDatetime()).isEqualTo(before);
        assertThat(accounts.findByAccountNo(destination).getUpdatedDatetime()).isEqualTo(before);
        assertThat(detailCount()).isEqualTo(4);
    }

    @Test
    void singleRowUpdateRollsBackBothDebitAndDetail() {
        seed("10", "0");
        // 模拟扣款成功、入账失败，检查扣款是否回滚。
        AccountBalanceMapper target = AopTestUtils.getUltimateTargetObject(accounts);
        TransferRequest request = payment(id, "10", null);
        doAnswer(call -> jdbc.update("UPDATE account_balance SET balance_amount = balance_amount - 10 " +
                "WHERE account_no = ?", source))
                .when(target).transferFunds(eq(source), eq(destination), any(), any());
        try {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> transfers.transfer(request));
            assertThat(failure).hasMessageContaining("both accounts").hasMessageEndingWith("got 1");
        } finally {
            reset(target);
        }
        checkBalances("10", "0");
        assertThat(detailCount()).isZero();
        assertThat(transfers.transfer(request).getTransactionStatus()).isEqualTo(TransactionStatus.SUCCESS);
        checkBalances("0", "10");
        assertThat(detailCount()).isOne();
    }

    @Test
    void refusesAnAmbientTransaction(@Autowired TransactionTemplate tx) {
        assertThrows(IllegalTransactionStateException.class, () ->
                tx.executeWithoutResult(s -> transfers.transfer(payment(id, "1", null))));
        assertThat(detailCount()).isZero();
    }

    @Test
    void retriesAfterRealLockTimeout(@Autowired DataSource dataSource) throws Exception {
        seed("10", "0");
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (Connection blocker = dataSource.getConnection();
             PreparedStatement lock = blocker.prepareStatement(
                     "SELECT account_no FROM account_balance WHERE account_no=? FOR UPDATE")) {
            blocker.setAutoCommit(false);
            lock.setString(1, source);
            try (ResultSet row = lock.executeQuery()) {
                assertThat(row.next()).isTrue();
            }
            Future<TransferReceipt> result = worker.submit(() -> transfers.transfer(payment(id, "10", null)));
            try {
                verify(accounts, timeout(5000).atLeast(2)).lockAccounts(source, destination);
            } finally {
                blocker.rollback();
            }
            assertThat(result.get(5, TimeUnit.SECONDS).getTransactionStatus()).isEqualTo(TransactionStatus.SUCCESS);
            checkBalances("0", "10");
            assertThat(detailCount()).isOne();
        } finally {
            worker.shutdownNow();
            worker.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void twentyIdenticalSubmissionsDebitOnlyOnce() throws Exception {
        seed("10", "0");
        List<TransferReceipt> receipts = concurrent(20, i -> transfers.transfer(payment(id, "10", null)));
        for (TransferReceipt receipt : receipts) {
            assertThat(receipt.getTransactionStatus()).isEqualTo(TransactionStatus.SUCCESS);
            assertThat(receipt.getPostingDatetime()).isEqualTo(receipts.get(0).getPostingDatetime());
        }
        assertThat(detailCount()).isOne();
        checkBalances("0", "10");
    }

    @Test
    void differentAmountsCompetingForOneIdPostOnlyTheWinningAmount() throws Exception {
        seed("10", "0");
        List<TransferReceipt> results = concurrent(2, index -> {
            String amount = index == 0 ? "2" : "3";
            try {
                return transfers.transfer(payment(id, amount, null));
            } catch (BankingException conflict) {
                assertThat(conflict.getErrorCode()).isEqualTo(StatusCode.IDEMPOTENCY_CONFLICT);
                return null;
            }
        });
        assertThat(results).filteredOn(receipt -> receipt != null).hasSize(1);
        assertThat(detailCount()).isOne();
        if (results.get(0) != null) {
            checkBalances("8", "2");
        } else {
            checkBalances("7", "3");
        }
    }

    @Test
    void twoFractionalTransfersExhaustBalanceExactly() {
        seed("0.30", "0");
        transfers.transfer(payment(id, "0.10", null));
        transfers.transfer(payment(id + "2", "0.20", null));
        checkBalances("0", "0.30");
        assertThat(detailCount()).isEqualTo(2);
    }

    @Test
    void hundredPaymentsCannotOverdraw() throws Exception {
        seed("1000", "0");
        List<TransferReceipt> receipts = concurrent(100, i -> transfers.transfer(payment(id + i, "20", null)));
        assertThat(receipts).filteredOn(r -> r.getTransactionStatus() == TransactionStatus.SUCCESS).hasSize(50);
        assertThat(receipts).filteredOn(r -> r.getStatusCode() == StatusCode.INSUFFICIENT_FUNDS).hasSize(50);
        checkBalances("0", "1000");
        assertThat(detailCount()).isEqualTo(100);
    }

    @Test
    void hundredDifferentSourcesCreditOneAccount() throws Exception {
        account(destination, "0");
        for (int i = 0; i < 100; i++) {
            account(prefix + i, "1");
        }
        List<TransferReceipt> receipts = concurrent(100, i -> {
            String payer = prefix + i;
            return transfers.transfer(new TransferRequest(id + i, payer, destination, "CNY", BigDecimal.ONE, null));
        });
        assertThat(receipts).allMatch(r -> r.getTransactionStatus() == TransactionStatus.SUCCESS);
        assertThat(accountService.getBalance(destination)).isEqualByComparingTo("100");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_balance WHERE account_no LIKE ? " +
                "AND balance_amount=0", Integer.class, prefix + "%")).isEqualTo(100);
        assertThat(detailCount()).isEqualTo(100);
    }

    private List<TransferReceipt> concurrent(int count, IntFunction<TransferReceipt> action) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<TransferReceipt>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < count; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    return action.apply(index);
                }));
            }
            start.countDown();
            List<TransferReceipt> results = new ArrayList<>();
            for (Future<TransferReceipt> future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    private void seed(String from, String to) {
        account(source, from);
        account(destination, to);
    }

    private void account(String number, String amount) {
        jdbc.update("INSERT INTO account_balance (account_no,currency_code,account_status,balance_amount," +
                "updated_datetime) VALUES (?, 'CNY', 'ACTIVE', ?, '2026-01-01')", number, new BigDecimal(amount));
    }

    private TransferRequest payment(String transactionId, String amount, String note) {
        return new TransferRequest(transactionId, source, destination, "CNY", new BigDecimal(amount), note);
    }

    private int detailCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM transaction_detail WHERE transaction_id LIKE ?",
                Integer.class, prefix + "%");
    }

    private void checkBalances(String from, String to) {
        assertThat(accountService.getBalance(source)).isEqualByComparingTo(from);
        assertThat(accountService.getBalance(destination)).isEqualByComparingTo(to);
    }

    private void assertCode(StatusCode code, Runnable operation) {
        assertThat(assertThrows(BankingException.class, operation::run).getErrorCode()).isEqualTo(code);
    }
}
