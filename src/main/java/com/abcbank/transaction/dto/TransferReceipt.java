package com.abcbank.transaction.dto;

import java.time.Instant;
import java.util.Objects;

import com.abcbank.transaction.enums.StatusCode;
import com.abcbank.transaction.enums.TransactionStatus;
import com.fasterxml.jackson.annotation.JsonIgnore;

/** 转账成功或被拒都会有回执。 */
public final class TransferReceipt {

    private final String transactionId;
    private final Instant transactionDatetime;
    private final Instant postingDatetime;
    private final StatusCode statusCode;

    private TransferReceipt(String transactionId, Instant received, Instant posted, StatusCode statusCode) {
        if (transactionId == null || transactionId.isBlank()) {
            throw new IllegalArgumentException("Missing transaction ID");
        }
        this.transactionId = transactionId;
        this.transactionDatetime = Objects.requireNonNull(received, "Missing acceptance time");
        this.postingDatetime = posted;
        this.statusCode = statusCode;
    }

    public static TransferReceipt success(String transactionId, Instant received, Instant posted) {
        if (posted == null || received == null || posted.isBefore(received)) {
            throw new IllegalArgumentException("Invalid posting time");
        }
        return new TransferReceipt(transactionId, received, posted, StatusCode.SUCCESS);
    }

    public static TransferReceipt rejected(String transactionId, Instant received, StatusCode reason) {
        if (reason == null || !reason.isTransferRejection()) {
            throw new IllegalArgumentException("Invalid transfer rejection");
        }
        return new TransferReceipt(transactionId, received, null, reason);
    }

    @JsonIgnore
    public boolean isSuccessful() {
        return statusCode == StatusCode.SUCCESS;
    }

    public String getTransactionId() {
        return transactionId;
    }

    public TransactionStatus getTransactionStatus() {
        return isSuccessful() ? TransactionStatus.SUCCESS : TransactionStatus.FAILED;
    }

    public Instant getTransactionDatetime() {
        return transactionDatetime;
    }

    public Instant getPostingDatetime() {
        return postingDatetime;
    }

    public StatusCode getStatusCode() {
        return statusCode;
    }
}
