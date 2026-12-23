package com.abcbank.transaction;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.abcbank.transaction.cache.AccountSummaryCache;
import com.abcbank.transaction.dto.TransferReceipt;
import com.abcbank.transaction.dto.TransferRequest;
import com.abcbank.transaction.entity.AccountBalance;
import com.abcbank.transaction.entity.TransactionDetail;
import com.abcbank.transaction.enums.AccountStatus;
import com.abcbank.transaction.enums.StatusCode;
import com.abcbank.transaction.enums.TransactionStatus;
import com.abcbank.transaction.exception.BankingException;
import com.abcbank.transaction.mapper.AccountBalanceMapper;
import com.abcbank.transaction.mapper.MySqlErrorClassifier;
import com.abcbank.transaction.mapper.TransactionDetailMapper;
import com.abcbank.transaction.service.AccountService;
import com.abcbank.transaction.service.TransferPostingService;
import com.abcbank.transaction.service.TransferService;
import com.abcbank.transaction.service.impl.AccountServiceImpl;
import com.abcbank.transaction.service.impl.TransferPostingServiceImpl;
import com.abcbank.transaction.service.impl.TransferServiceImpl;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TransferServiceTest {

    private final TransferPostingService posting = mock(TransferPostingService.class);
    private final TransactionDetailMapper details = mock(TransactionDetailMapper.class);
    private final AccountSummaryCache cache = mock(AccountSummaryCache.class);
    private final RetryTemplate retry = new RetryTemplate(RetryPolicy.builder()
            .maxRetries(2).delay(Duration.ZERO).predicate(MySqlErrorClassifier::isLockConflict).build());
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final TransferService service = new TransferServiceImpl(posting, details, cache, retry, meters);
    private final TransferRequest request = request("12.50", " 房租 ");

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"0", "-1", "0.001", "1.000", "1e2", "100000000000000000"})
    void rejectsInvalidAmounts(String amount) {
        BigDecimal value = amount == null ? null : new BigDecimal(amount);
        BankingException failure = assertThrows(BankingException.class,
                () -> new TransferRequest("T", "A", "B", "CNY", value, null));
        assertThat(failure.getErrorCode()).isEqualTo(StatusCode.INVALID_REQUEST);
    }

    @Test
    void validatesIdentifiersCurrencyAndUnicodeNote() {
        assertThrows(BankingException.class, () -> new TransferRequest(" ", "A", "B", "CNY", BigDecimal.ONE, null));
        assertThrows(BankingException.class, () -> new TransferRequest("T", "A", "A", "CNY", BigDecimal.ONE, null));
        assertThrows(BankingException.class, () -> new TransferRequest("T", "A", " B", "CNY", BigDecimal.ONE, null));
        assertThrows(BankingException.class, () -> new TransferRequest("T", "A", "B", "cny", BigDecimal.ONE, null));
        assertThrows(BankingException.class, () -> request("1", "备注\n"));
        assertThrows(BankingException.class, () -> request("1", "备注\uD800"));
        assertThrows(BankingException.class, () -> request("1", "字".repeat(141)));
        String note = "𠀀".repeat(140);
        assertThat(request("1", note).getTransactionNote()).isEqualTo(note);
        assertThat(request("1", "   ").getTransactionNote()).isNull();
        assertThat(request("12.5", " 房租 ").getTransactionAmount().toPlainString()).isEqualTo("12.50");
        assertThat(request.getTransactionNote()).isEqualTo("房租");
    }

    @Test
    void rejectsMissingRequestBeforePosting() {
        BankingException failure = assertThrows(BankingException.class, () -> service.transfer(null));
        assertThat(failure.getErrorCode()).isEqualTo(StatusCode.INVALID_REQUEST);
        verifyNoInteractions(posting, details, cache);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void skipsBalanceUpdateUnlessExactlyOneDetailWasInserted(int inserted) {
        AccountBalanceMapper accounts = mock(AccountBalanceMapper.class);
        when(accounts.lockAccounts("A", "B")).thenReturn(Arrays.asList(account("A"), account("B")));
        when(details.insertDetail(any())).thenReturn(inserted);

        TransferPostingService service = new TransferPostingServiceImpl(accounts, details);
        assertThrows(IllegalStateException.class, () -> service.post(request, Instant.EPOCH));
        verify(details).insertDetail(any());
        verify(accounts, never()).transferFunds(any(), any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({"A,A", "B,B", "A,C"})
    void unexpectedLockedRowsAbortBeforeWriting(String first, String second) {
        AccountBalanceMapper accounts = mock(AccountBalanceMapper.class);
        when(accounts.lockAccounts("A", "B")).thenReturn(Arrays.asList(account(first), account(second)));
        TransferPostingService transfers = new TransferPostingServiceImpl(accounts, details);

        assertThrows(IllegalStateException.class, () -> transfers.post(request, Instant.EPOCH));
        verifyNoInteractions(details);
        verify(accounts, never()).transferFunds(any(), any(), any(), any());
    }

    @Test
    void checksTheSourceBalanceEvenWhenDestinationIsLockedFirst() {
        AccountBalanceMapper accounts = mock(AccountBalanceMapper.class);
        AccountBalance source = account("A");
        source.setBalanceAmount(BigDecimal.ZERO);
        when(accounts.lockAccounts("A", "B")).thenReturn(Arrays.asList(account("B"), source));
        when(details.insertDetail(any())).thenReturn(1);

        TransactionDetail result = new TransferPostingServiceImpl(accounts, details).post(request, Instant.EPOCH);

        assertThat(result.getStatusCode()).isEqualTo(StatusCode.INSUFFICIENT_FUNDS);
        verify(details).insertDetail(result);
        verify(accounts, never()).transferFunds(any(), any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({"FROZEN,ACTIVE", "ACTIVE,CLOSED"})
    void inactiveAccountRecordsRejectionWithoutMovingFunds(AccountStatus from, AccountStatus to) {
        AccountBalanceMapper accounts = mock(AccountBalanceMapper.class);
        AccountBalance source = account("A");
        AccountBalance destination = account("B");
        source.setAccountStatus(from);
        destination.setAccountStatus(to);
        when(accounts.lockAccounts("A", "B")).thenReturn(Arrays.asList(source, destination));
        when(details.insertDetail(any())).thenReturn(1);

        TransactionDetail result = new TransferPostingServiceImpl(accounts, details).post(request, Instant.EPOCH);

        assertThat(result.getStatusCode()).isEqualTo(StatusCode.ACCOUNT_UNAVAILABLE);
        verify(details).insertDetail(result);
        verify(accounts, never()).transferFunds(any(), any(), any(), any());
    }

    private AccountBalance account(String accountNo) {
        AccountBalance account = new AccountBalance();
        account.setAccountNo(accountNo);
        account.setCurrencyCode("CNY");
        account.setAccountStatus(AccountStatus.ACTIVE);
        account.setBalanceAmount(new BigDecimal("100.00"));
        return account;
    }

    @Test
    void debugLogsTraceTheTransferWithoutExposingFinancialDetails() {
        AccountBalanceMapper accounts = mock(AccountBalanceMapper.class);
        String source = "100000001234";
        String destination = "100000005678";
        TransferRequest transfer = new TransferRequest("TX-42", source, destination,
                "CNY", new BigDecimal("21.37"), "private note");
        when(accounts.findByAccountNo(source)).thenReturn(account(source));
        when(accounts.lockAccounts(source, destination)).thenReturn(Arrays.asList(account(source), account(destination)));
        when(accounts.transferFunds(eq(source), eq(destination), any(), any())).thenReturn(2);
        when(details.insertDetail(any())).thenReturn(1);
        TransferPostingService writer = new TransferPostingServiceImpl(accounts, details);
        TransferService transfers = new TransferServiceImpl(writer, details, cache, retry, meters);

        Logger logger = (Logger) LoggerFactory.getLogger(TransferServiceImpl.class.getPackageName());
        Level previous = logger.getLevel();
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            logger.setLevel(Level.DEBUG);
            new AccountServiceImpl(accounts, cache).getBalance(source);
            transfers.transfer(transfer);
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(logs);
            logs.stop();
        }
        String trace = String.join("\n", logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(trace).contains("id=TX-42 sourceAccountNo=****1234 destinationAccountNo=****5678",
                        "Reading balance accountNo=****1234", "Locked 2", "Updated 2", "result=SUCCESS")
                .doesNotContain(source, destination, "21.37", "100.00", "private note");
    }

    @Test
    void duplicateRequestsCountAsReplaysOnly() {
        SQLException cause = new SQLException("Duplicate entry for key 'uk_transaction_id'", "23000", 1062);
        when(posting.post(eq(request), any())).thenThrow(new DuplicateKeyException("duplicate", cause));
        when(details.findByTransactionId(request.getTransactionId())).thenReturn(original());

        service.transfer(request);

        assertThat(meters.get("bank.transfer.responses").tag("result", "replayed").counter().count()).isOne();
        assertThat(meters.get("bank.transfer.responses").tag("result", "success").counter().count()).isZero();
        verifyNoInteractions(cache);
    }

    @Test
    void retriesLockFailuresWithSameRequestAndAcceptanceTime() {
        TransactionDetail success = original();
        when(posting.post(eq(request), any())).thenThrow(new CannotAcquireLockException("locked"))
                .thenReturn(success);
        assertThat(service.transfer(request).getTransactionStatus()).isEqualTo(TransactionStatus.SUCCESS);

        ArgumentCaptor<Instant> received = ArgumentCaptor.forClass(Instant.class);
        verify(posting, times(2)).post(eq(request), received.capture());
        assertThat(received.getAllValues()).containsOnly(received.getValue());
        verifyNoInteractions(details);
    }

    @Test
    void stopsAfterThreeRolledBackAttempts() {
        when(posting.post(eq(request), any())).thenThrow(new CannotAcquireLockException("locked"));
        BankingException failure = assertThrows(BankingException.class, () -> service.transfer(request));
        assertThat(failure.getErrorCode()).isEqualTo(StatusCode.TEMPORARILY_UNAVAILABLE);
        verify(posting, times(3)).post(eq(request), any());
        verifyNoInteractions(cache);
    }

    @Test
    void expiredTransactionReturnsTemporaryFailureWithoutAnotherPostingAttempt() {
        when(posting.post(eq(request), any())).thenThrow(new TransactionTimedOutException("deadline"));

        BankingException failure = assertThrows(BankingException.class, () -> service.transfer(request));

        assertThat(failure.getErrorCode()).isEqualTo(StatusCode.TEMPORARILY_UNAVAILABLE);
        verify(posting).post(eq(request), any());
        verifyNoInteractions(details, cache);
    }

    @Test
    void failureToStartTransactionDoesNotTriggerCommitRecovery() {
        when(posting.post(eq(request), any())).thenThrow(new CannotCreateTransactionException("pool exhausted"));

        BankingException failure = assertThrows(BankingException.class, () -> service.transfer(request));

        assertThat(failure.getErrorCode()).isEqualTo(StatusCode.TEMPORARILY_UNAVAILABLE);
        verify(posting).post(eq(request), any());
        verifyNoInteractions(details, cache);
    }

    @Test
    void balanceTimeoutDoesNotReturnCachedOrZeroBalance() {
        AccountBalanceMapper accounts = mock(AccountBalanceMapper.class);
        when(accounts.findByAccountNo("A")).thenThrow(new QueryTimeoutException("timeout"));
        AccountService balances = new AccountServiceImpl(accounts, cache);

        BankingException failure = assertThrows(BankingException.class, () -> balances.getBalance("A"));

        assertThat(failure.getErrorCode()).isEqualTo(StatusCode.TEMPORARILY_UNAVAILABLE);
        verifyNoInteractions(cache);
    }

    @ParameterizedTest
    @CsvSource({"C,B,CNY", "A,C,CNY", "A,B,USD"})
    void recoveryRejectsSameIdWithDifferentAccountsOrCurrency(String source, String destination, String currency) {
        TransferRequest changed = new TransferRequest("T", source, destination, currency,
                request.getTransactionAmount(), request.getTransactionNote());
        when(posting.post(eq(changed), any())).thenThrow(new TransactionSystemException("commit"));
        when(details.findByTransactionId("T")).thenReturn(original());

        BankingException failure = assertThrows(BankingException.class, () -> service.transfer(changed));

        assertThat(failure.getErrorCode()).isEqualTo(StatusCode.IDEMPOTENCY_CONFLICT);
        verify(posting).post(eq(changed), any());
        verifyNoInteractions(cache);
    }

    @Test
    void refusesContradictoryPersistedOutcomes() {
        TransactionDetail successWithReason = original();
        successWithReason.setStatusCode(StatusCode.INSUFFICIENT_FUNDS);
        when(details.findByTransactionId("T")).thenReturn(successWithReason);
        assertThrows(IllegalStateException.class, () -> service.getReceipt("T"));

        TransactionDetail postedFailure = TransactionDetail.rejected(request, Instant.EPOCH,
                StatusCode.ACCOUNT_UNAVAILABLE);
        postedFailure.setPostingDatetime(Instant.EPOCH);
        when(details.findByTransactionId("T")).thenReturn(postedFailure);
        assertThrows(IllegalStateException.class, () -> service.getReceipt("T"));

        TransactionDetail missingReason = TransactionDetail.rejected(request, Instant.EPOCH,
                StatusCode.ACCOUNT_UNAVAILABLE);
        missingReason.setStatusCode(null);
        when(details.findByTransactionId("T")).thenReturn(missingReason);
        assertThrows(IllegalArgumentException.class, () -> service.getReceipt("T"));
        verifyNoInteractions(posting, cache);
    }

    @Test
    void neverTreatsPrimaryKeyConflictAsReplay() {
        SQLException sql = new SQLException("Duplicate entry 'uk_transaction_id' for key 'PRIMARY'", "23000", 1062);
        when(posting.post(eq(request), any())).thenThrow(new DuplicateKeyException("duplicate", sql));
        assertThrows(DuplicateKeyException.class, () -> service.transfer(request));
        verify(posting).post(eq(request), any());
        verifyNoInteractions(details);
    }

    @Test
    void receiptLookupRejectsInvalidIdsBeforeReadingDetails() {
        for (String id : Arrays.asList(null, " ", "T".repeat(65))) {
            assertThat(assertThrows(BankingException.class, () -> service.getReceipt(id)).getErrorCode())
                    .isEqualTo(StatusCode.INVALID_REQUEST);
        }
        verifyNoInteractions(details);
    }

    @Test
    void receiptLookupDistinguishesTimeoutFromRejection() {
        when(details.findByTransactionId("T")).thenThrow(new QueryTimeoutException("timeout")).thenReturn(original());
        assertThat(assertThrows(BankingException.class, () -> service.getReceipt("T")).getErrorCode())
                .isEqualTo(StatusCode.RESULT_UNKNOWN);
        assertThat(service.getReceipt("T").getTransactionStatus()).isEqualTo(TransactionStatus.SUCCESS);
    }

    @Test
    void redisOutageFallsBackToTheDatabaseAndDoesNotRetryCommittedTransfers() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        AccountSummaryCache unavailable = new AccountSummaryCache(redis, new JsonMapper(), Duration.ofSeconds(5));
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("offline"));
        when(redis.delete(Arrays.asList("bal:A", "bal:B"))).thenThrow(new RedisConnectionFailureException("offline"));
        AccountBalanceMapper accounts = mock(AccountBalanceMapper.class);
        AccountBalance account = account("A");
        when(accounts.findByAccountNo("A")).thenReturn(account);
        AccountService accountService = new AccountServiceImpl(accounts, unavailable);
        assertThat(accountService.getAccountSummary("A")).isSameAs(account);
        verify(accounts).findByAccountNo("A");

        when(posting.post(eq(request), any())).thenReturn(original());
        TransferService transfers = new TransferServiceImpl(posting, details, unavailable, retry, meters);
        assertThat(transfers.transfer(request).getTransactionStatus()).isEqualTo(TransactionStatus.SUCCESS);
        verify(posting).post(eq(request), any());
        verify(redis).delete(Arrays.asList("bal:A", "bal:B"));
    }

    @Test
    void lostCommitReplyReadsOriginalWithoutPostingAgain() {
        TransactionDetail previous = original();
        when(posting.post(eq(request), any())).thenThrow(new TransactionSystemException("commit"));
        when(details.findByTransactionId("T")).thenReturn(previous);
        TransferReceipt receipt = service.transfer(request);
        assertThat(receipt.getPostingDatetime()).isEqualTo(previous.getPostingDatetime());
        verify(cache).evict("A", "B");
        verify(posting).post(eq(request), any());
    }

    @Test
    void missingOrUnavailableHistoryCannotTurnUncertainCommitIntoFailure() {
        when(posting.post(eq(request), any())).thenThrow(new TransactionSystemException("commit"));
        when(details.findByTransactionId("T")).thenReturn(null)
                .thenThrow(new DataAccessResourceFailureException("offline"));
        for (int i = 0; i < 2; i++) {
            BankingException failure = assertThrows(BankingException.class, () -> service.transfer(request));
            assertThat(failure.getErrorCode()).isEqualTo(StatusCode.RESULT_UNKNOWN);
        }
        verify(posting, times(2)).post(eq(request), any());
        verifyNoInteractions(cache);
    }

    @Test
    void preservesUniqueFourDigitCodesAndRejectsInvalidReceiptStates() {
        assertThat(StatusCode.values()).extracting(StatusCode::getCode).doesNotHaveDuplicates()
                .allMatch(code -> code.matches("[0-9]{4}"));
        Instant received = Instant.parse("2026-01-01T00:00:00Z");
        assertThrows(IllegalArgumentException.class, () -> TransferReceipt.success("T", received, null));
        assertThrows(IllegalArgumentException.class,
                () -> TransferReceipt.success("T", received, received.minusSeconds(1)));
        assertThrows(IllegalArgumentException.class,
                () -> TransferReceipt.rejected("T", received, StatusCode.RESULT_UNKNOWN));
        assertThrows(IllegalArgumentException.class,
                () -> new TransactionDetail().setStatusCode(StatusCode.INTERNAL_ERROR));
        assertThrows(IllegalArgumentException.class, () -> new BankingException(StatusCode.SUCCESS));
    }

    @Test
    void detailFactoriesRequireConsistentTransferOutcomes() {
        Instant received = Instant.parse("2026-01-01T00:00:00.123456Z");
        TransactionDetail success = TransactionDetail.posted(request, received, received);
        assertThat(success.getTransactionStatus()).isEqualTo(TransactionStatus.SUCCESS);
        assertThat(success.getPostingDatetime()).isEqualTo(received);
        assertThat(success.getStatusCode()).isNull();
        TransactionDetail rejected = TransactionDetail.rejected(request, received,
                StatusCode.INSUFFICIENT_FUNDS);
        assertThat(rejected.getTransactionStatus()).isEqualTo(TransactionStatus.FAILED);
        assertThat(rejected.getPostingDatetime()).isNull();
        assertThat(rejected.getStatusCode()).isEqualTo(StatusCode.INSUFFICIENT_FUNDS);
        assertThat(rejected.getTransactionNote()).isEqualTo("房租");
        assertThrows(IllegalStateException.class, () ->
                TransactionDetail.posted(request, received, received.minusNanos(1000)));
        assertThrows(IllegalArgumentException.class, () ->
                TransactionDetail.rejected(request, received, StatusCode.RESULT_UNKNOWN));
    }

    private TransferRequest request(String amount, String note) {
        return new TransferRequest("T", "A", "B", "CNY", new BigDecimal(amount), note);
    }

    private TransactionDetail original() {
        return TransactionDetail.posted(request, Instant.parse("2026-01-01T00:00:00.001Z"),
                Instant.parse("2026-01-01T00:00:00.002Z"));
    }
}
