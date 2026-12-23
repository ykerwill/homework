package com.abcbank.transaction.service.impl;

import java.time.Instant;

import com.abcbank.transaction.cache.AccountSummaryCache;
import com.abcbank.transaction.dto.TransferReceipt;
import com.abcbank.transaction.dto.TransferRequest;
import com.abcbank.transaction.entity.TransactionDetail;
import com.abcbank.transaction.enums.StatusCode;
import com.abcbank.transaction.enums.TransactionStatus;
import com.abcbank.transaction.exception.BankingException;
import com.abcbank.transaction.mapper.MySqlErrorClassifier;
import com.abcbank.transaction.mapper.TransactionDetailMapper;
import com.abcbank.transaction.service.TransferPostingService;
import com.abcbank.transaction.service.TransferService;
import com.abcbank.transaction.util.DateTimeUtils;
import com.abcbank.transaction.util.LogUtils;
import com.abcbank.transaction.util.TransferValidator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TransferServiceImpl implements TransferService {

    private static final Logger LOG = LoggerFactory.getLogger(TransferServiceImpl.class);

    private final TransferPostingService posting;
    private final TransactionDetailMapper details;
    private final AccountSummaryCache summaryCache;
    private final RetryTemplate retry;
    private final Counter successful;
    private final Counter rejected;
    private final Counter replayed;

    public TransferServiceImpl(TransferPostingService posting, TransactionDetailMapper details,
                               AccountSummaryCache summaryCache, @Qualifier("transferRetry") RetryTemplate retry,
                               MeterRegistry meters) {
        this.posting = posting;
        this.details = details;
        this.summaryCache = summaryCache;
        this.retry = retry;
        this.successful = meters.counter("bank.transfer.responses", "result", "success");
        this.rejected = meters.counter("bank.transfer.responses", "result", "rejected");
        this.replayed = meters.counter("bank.transfer.responses", "result", "replayed");
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public TransferReceipt transfer(TransferRequest request) {
        if (request == null) {
            throw new BankingException(StatusCode.INVALID_REQUEST);
        }

        if (LOG.isDebugEnabled()) {
            LOG.debug("Processing transfer id={} sourceAccountNo={} destinationAccountNo={}",
                    request.getTransactionId(), LogUtils.maskAccountNo(request.getSourceAccountNo()),
                    LogUtils.maskAccountNo(request.getDestinationAccountNo()));
        }
        TransactionDetail detail;
        try {
            detail = executeTransfer(request, DateTimeUtils.now());
        } catch (DuplicateKeyException duplicate) {
            if (!MySqlErrorClassifier.isDuplicateKey(duplicate, TransactionDetailMapper.TRANSACTION_ID_INDEX)) {
                throw duplicate;
            }
            TransferReceipt receipt = toReceipt(findOriginalTransfer(request, duplicate));
            replayed.increment();
            LOG.debug("Replayed transfer id={}", request.getTransactionId());
            return receipt;
        }

        TransferReceipt receipt = toReceipt(detail);
        if (detail.getTransactionStatus() == TransactionStatus.SUCCESS) {
            successful.increment();
            summaryCache.evict(detail.getSourceAccountNo(), detail.getDestinationAccountNo());
        } else {
            rejected.increment();
        }
        LOG.debug("Transfer id={} result={}", detail.getTransactionId(),
                detail.getStatusCode() == null ? StatusCode.SUCCESS : detail.getStatusCode());
        return receipt;
    }

    @Override
    public TransferReceipt getReceipt(String transactionId) {
        TransferValidator.requireTransactionId(transactionId);
        LOG.debug("Looking up receipt id={}", transactionId);
        return toReceipt(loadDetail(transactionId));
    }

    private TransactionDetail executeTransfer(TransferRequest request, Instant received) {
        try {
            return retry.invoke(() -> posting.post(request, received));
        } catch (TransactionSystemException | DataAccessResourceFailureException
                | RecoverableDataAccessException | QueryTimeoutException uncertain) {
            // 数据库可能已经提交，先查原交易，不能直接重试。
            TransactionDetail original = findOriginalTransfer(request, uncertain);
            LOG.warn("Confirmed transfer id={} status={} after {}", request.getTransactionId(),
                    original.getTransactionStatus(), uncertain.getClass().getSimpleName());
            return original;
        } catch (CannotCreateTransactionException | TransactionTimedOutException unavailable) {
            throw new BankingException(StatusCode.TEMPORARILY_UNAVAILABLE, unavailable);
        } catch (DataAccessException failure) {
            if (MySqlErrorClassifier.isLockConflict(failure)) {
                LOG.debug("Lock conflict persisted after retry policy exhausted");
                throw new BankingException(StatusCode.TEMPORARILY_UNAVAILABLE, failure);
            }
            throw failure;
        }
    }

    private TransactionDetail findOriginalTransfer(TransferRequest request, RuntimeException originalFailure) {
        TransactionDetail detail;
        try {
            detail = loadDetail(request.getTransactionId());
        } catch (BankingException failure) {
            failure.addSuppressed(originalFailure);
            throw failure;
        }
        if (!detail.matches(request)) {
            LOG.debug("Conflicting transfer id={}", request.getTransactionId());
            throw new BankingException(StatusCode.IDEMPOTENCY_CONFLICT);
        }
        return detail;
    }

    private TransactionDetail loadDetail(String transactionId) {
        TransactionDetail detail;
        try {
            detail = details.findByTransactionId(transactionId);
        } catch (DataAccessException failure) {
            throw new BankingException(StatusCode.RESULT_UNKNOWN, failure);
        }
        if (detail == null) {
            throw new BankingException(StatusCode.RESULT_UNKNOWN);
        }
        return detail;
    }

    private TransferReceipt toReceipt(TransactionDetail detail) {
        String id = detail.getTransactionId();
        Instant received = detail.getTransactionDatetime();
        if (detail.getTransactionStatus() == TransactionStatus.SUCCESS && detail.getStatusCode() == null) {
            return TransferReceipt.success(id, received, detail.getPostingDatetime());
        }
        if (detail.getTransactionStatus() == TransactionStatus.FAILED && detail.getPostingDatetime() == null) {
            return TransferReceipt.rejected(id, received, detail.getStatusCode());
        }
        throw new IllegalStateException("Inconsistent transaction detail");
    }
}
