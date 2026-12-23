package com.abcbank.transaction;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

import com.abcbank.transaction.entity.AccountBalance;
import com.abcbank.transaction.entity.TransactionDetail;
import com.abcbank.transaction.enums.AccountStatus;
import com.abcbank.transaction.enums.StatusCode;
import com.abcbank.transaction.enums.TransactionStatus;
import com.abcbank.transaction.mapper.AccountBalanceMapper;
import com.abcbank.transaction.mapper.TransactionDetailMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

@EnabledIfEnvironmentVariable(named = "BALANCE_MYSQL_TEST", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:mysql://localhost:3306/core_banking_test")
class TransferMapperTest {

    private static final Instant RECEIVED = Instant.parse("2026-01-01T23:59:59.123456Z");
    private static final Instant POSTED = Instant.parse("2026-01-02T00:00:00.126789Z");
    private static final BigDecimal AMOUNT = new BigDecimal("12.50");

    private final String transactionId = "TX-" + UUID.randomUUID();
    private final String source = "00" + transactionId.substring(3, 23);
    private final String destination = "01" + transactionId.substring(3, 23);

    @Autowired
    private AccountBalanceMapper accounts;
    @Autowired
    private TransactionDetailMapper details;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transactions;

    @BeforeEach
    void checkTestSchema() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("core_banking_test");
    }

    @Test
    @Transactional
    void postsAndReadsExactAmountsAndUtcMicroseconds() {
        insertAccounts();
        assertThat(accounts.lockAccounts(source, destination)).extracting(AccountBalance::getAccountNo)
                .containsExactlyInAnyOrder(source, destination);
        TransactionDetail transfer = successfulTransfer();
        assertThat(details.insertDetail(transfer)).isOne();
        assertThat(accounts.transferFunds(source, destination, AMOUNT, POSTED)).isEqualTo(2);

        AccountBalance payer = accounts.findByAccountNo(source);
        AccountBalance payee = accounts.findByAccountNo(destination);
        assertThat(payer.getBalanceAmount()).isEqualTo(new BigDecimal("87.50"));
        assertThat(payee.getBalanceAmount()).isEqualTo(new BigDecimal("32.50"));
        assertThat(payer.getAccountStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(payer.getCurrencyCode()).isEqualTo("CNY");
        assertThat(payer.getUpdatedDatetime()).isEqualTo(POSTED);
        assertThat(payee.getUpdatedDatetime()).isEqualTo(POSTED);
        assertThat(details.findByTransactionId(transactionId)).usingRecursiveComparison().isEqualTo(transfer);
        // 直接查库里的时间，防止读写时的时区错误互相抵消。
        String stored = jdbc.queryForObject("SELECT DATE_FORMAT(posting_datetime, '%Y-%m-%d %H:%i:%s.%f') " +
                "FROM transaction_detail WHERE transaction_id = ?", String.class, transactionId);
        assertThat(stored).isEqualTo("2026-01-02 00:00:00.126789");
    }

    @Test
    @Transactional
    void preservesRejectionForMissingDestination() {
        insertAccounts();
        String missing = "missing-" + source;
        assertThat(accounts.findByAccountNo(missing)).isNull();
        assertThat(accounts.transferFunds(source, missing, AMOUNT, POSTED)).isZero();
        assertThat(accounts.lockAccounts(source, missing)).extracting(AccountBalance::getAccountNo)
                .containsExactly(source);
        TransactionDetail rejected = successfulTransfer();
        rejected.setDestinationAccountNo(missing);
        rejected.setTransactionStatus(TransactionStatus.FAILED);
        rejected.setStatusCode(StatusCode.ACCOUNT_UNAVAILABLE);
        rejected.setPostingDatetime(null);
        rejected.setTransactionNote(null);
        assertThat(details.insertDetail(rejected)).isOne();
        assertThat(details.findByTransactionId(transactionId)).usingRecursiveComparison().isEqualTo(rejected);
        assertThat(accounts.findByAccountNo(source).getBalanceAmount()).isEqualByComparingTo("100.00");
    }

    @Test
    @Transactional
    void duplicateIdRaisesUniqueKeyConflictWithoutOverwriting() {
        TransactionDetail original = successfulTransfer();
        assertThat(details.insertDetail(original)).isOne();
        assertThat(details.findByTransactionId(transactionId.toLowerCase(java.util.Locale.ROOT))).isNull();
        TransactionDetail duplicate = successfulTransfer();
        duplicate.setTransactionAmount(new BigDecimal("99.00"));
        assertThatThrownBy(() -> details.insertDetail(duplicate))
                .isInstanceOf(DuplicateKeyException.class).hasMessageContaining("uk_transaction_id");
        assertThat(details.findByTransactionId(transactionId)).usingRecursiveComparison().isEqualTo(original);
    }

    @Test
    @Transactional
    void conditionalUpdatesProtectBalanceBoundaries() {
        insertAccounts();
        assertThat(accounts.transferFunds(source, source, AMOUNT, POSTED)).isZero();
        assertThat(accounts.transferFunds(source, destination, new BigDecimal("100.01"), POSTED)).isZero();
        assertThat(accounts.transferFunds(source, destination, AMOUNT.negate(), POSTED)).isZero();
        assertThat(accounts.transferFunds(source, destination, BigDecimal.ZERO, POSTED)).isZero();
        assertThat(accounts.transferFunds(source, destination, new BigDecimal("100.00"), POSTED)).isEqualTo(2);
        assertThat(accounts.findByAccountNo(source).getBalanceAmount()).isZero();
        assertThat(accounts.findByAccountNo(destination).getBalanceAmount()).isEqualByComparingTo("120.00");
    }

    @Test
    @Transactional
    void reachingDestinationLimitPreventsAnyFurtherDebit() {
        insertAccounts();
        jdbc.update("UPDATE account_balance SET balance_amount=99999999999999999.98 WHERE account_no=?", destination);
        BigDecimal cent = new BigDecimal("0.01");
        assertThat(accounts.transferFunds(source, destination, cent, POSTED)).isEqualTo(2);
        assertThat(accounts.transferFunds(source, destination, cent, POSTED)).isZero();
        assertThat(accounts.findByAccountNo(source).getBalanceAmount()).isEqualByComparingTo("99.99");
        assertThat(accounts.findByAccountNo(destination).getBalanceAmount())
                .isEqualByComparingTo("99999999999999999.99");
    }

    @Test
    @Transactional
    void frozenAndClosedAccountsCannotBeUpdated() {
        insertAccounts();
        jdbc.update("UPDATE account_balance SET account_status='FROZEN' WHERE account_no=?", source);
        assertThat(accounts.transferFunds(source, destination, AMOUNT, POSTED)).isZero();
        jdbc.update("UPDATE account_balance SET account_status='ACTIVE' WHERE account_no=?", source);
        jdbc.update("UPDATE account_balance SET account_status='CLOSED' WHERE account_no=?", destination);
        assertThat(accounts.transferFunds(source, destination, AMOUNT, POSTED)).isZero();
        assertThat(accounts.findByAccountNo(source).getBalanceAmount()).isEqualByComparingTo("100.00");
        assertThat(accounts.findByAccountNo(destination).getBalanceAmount()).isEqualByComparingTo("20.00");
    }

    @Test
    void locksAndWritesRequireAnExistingTransaction() {
        assertThrows(IllegalTransactionStateException.class, () -> accounts.lockAccounts(source, destination));
        assertThrows(IllegalTransactionStateException.class,
                () -> accounts.transferFunds(source, destination, AMOUNT, POSTED));
        assertThrows(IllegalTransactionStateException.class, () -> details.insertDetail(successfulTransfer()));
    }

    @Test
    void rollsBackBothBalancesAndDetailWhenFailureOccursBeforeCommit() {
        insertAccounts();
        try {
            assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
                accounts.lockAccounts(source, destination);
                assertThat(details.insertDetail(successfulTransfer())).isOne();
                assertThat(accounts.transferFunds(source, destination, AMOUNT, POSTED)).isEqualTo(2);
                throw new IllegalStateException("before commit");
            })).isInstanceOf(IllegalStateException.class).hasMessage("before commit");
            assertThat(details.findByTransactionId(transactionId)).isNull();
            assertThat(accounts.findByAccountNo(source).getBalanceAmount()).isEqualByComparingTo("100.00");
            assertThat(accounts.findByAccountNo(destination).getBalanceAmount()).isEqualByComparingTo("20.00");
        } finally {
            removeAccounts();
        }
    }

    @Test
    void locksBothAccountsUntilTransactionEnds(@Autowired DataSource dataSource) throws SQLException {
        insertAccounts();
        try (Connection observer = dataSource.getConnection();
             PreparedStatement lock = observer.prepareStatement(
                     "SELECT account_no FROM account_balance WHERE account_no=? FOR UPDATE NOWAIT")) {
            observer.setAutoCommit(false);
            try {
                transactions.executeWithoutResult(status -> {
                    accounts.lockAccounts(source, destination);
                    for (String number : new String[] {source, destination}) {
                        SQLException conflict = assertThrows(SQLException.class, () -> {
                            lock.setString(1, number);
                            lock.executeQuery().close();
                        });
                        assertThat(conflict.getErrorCode()).isEqualTo(3572);
                    }
                });
                for (String number : new String[] {source, destination}) {
                    lock.setString(1, number);
                    try (java.sql.ResultSet rows = lock.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                    }
                }
            } finally {
                observer.rollback();
            }
        } finally {
            removeAccounts();
        }
    }

    @Test
    void concurrentDebitsCannotOverdraw() throws Exception {
        insertAccounts();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier start = new CyclicBarrier(2);
            Callable<Integer> debit = () -> {
                start.await(5, TimeUnit.SECONDS);
                return transactions.execute(status ->
                        accounts.transferFunds(source, destination, new BigDecimal("80.00"), POSTED));
            };
            Future<Integer> first = executor.submit(debit);
            Future<Integer> second = executor.submit(debit);
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(2, 0);
            assertThat(accounts.findByAccountNo(source).getBalanceAmount()).isEqualByComparingTo("20.00");
            assertThat(accounts.findByAccountNo(destination).getBalanceAmount()).isEqualByComparingTo("100.00");
        } finally {
            executor.shutdownNow();
            removeAccounts();
        }
    }

    private void insertAccounts() {
        jdbc.update("INSERT INTO account_balance " +
                "(account_no, currency_code, account_status, balance_amount, updated_datetime) VALUES " +
                "(?, 'CNY', 'ACTIVE', 100.00, '2026-01-01'), (?, 'CNY', 'ACTIVE', 20.00, '2026-01-01')",
                source, destination);
    }

    private void removeAccounts() {
        jdbc.update("DELETE FROM account_balance WHERE account_no IN (?, ?)", source, destination);
    }

    private TransactionDetail successfulTransfer() {
        TransactionDetail detail = new TransactionDetail();
        detail.setTransactionId(transactionId);
        detail.setTransactionTypeCode(TransactionDetail.INTERNAL_TRANSFER);
        detail.setChannelCode(TransactionDetail.API);
        detail.setSourceAccountNo(source);
        detail.setDestinationAccountNo(destination);
        detail.setCurrencyCode("CNY");
        detail.setTransactionAmount(AMOUNT);
        detail.setTransactionNote("房租");
        detail.setTransactionDatetime(RECEIVED);
        detail.setPostingDatetime(POSTED);
        detail.setTransactionStatus(TransactionStatus.SUCCESS);
        return detail;
    }
}
