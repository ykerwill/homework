package com.abcbank.transaction.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

import com.abcbank.transaction.dto.TransferRequest;
import com.abcbank.transaction.enums.StatusCode;
import com.abcbank.transaction.enums.TransactionStatus;
import org.apache.ibatis.type.Alias;

@Alias("transaction_detail")
public class TransactionDetail {

    public static final String INTERNAL_TRANSFER = "INTERNAL_TRANSFER";
    public static final String API = "API";

    private String transactionId;
    private String transactionTypeCode;
    private String channelCode;
    private String sourceAccountNo;
    private String destinationAccountNo;
    private String currencyCode;
    private BigDecimal transactionAmount;
    private String transactionNote;
    private Instant transactionDatetime;
    private Instant postingDatetime;
    private TransactionStatus transactionStatus;
    private StatusCode statusCode;

    public static TransactionDetail posted(TransferRequest request, Instant received, Instant posted) {
        TransactionDetail detail = forTransfer(request, received);
        if (posted == null || posted.isBefore(received)) {
            throw new IllegalStateException("Invalid posting time");
        }
        detail.transactionStatus = TransactionStatus.SUCCESS;
        detail.postingDatetime = posted;
        return detail;
    }

    public static TransactionDetail rejected(TransferRequest request, Instant received, StatusCode reason) {
        if (reason == null || !reason.isTransferRejection()) {
            throw new IllegalArgumentException("Expected a transfer rejection");
        }
        TransactionDetail detail = forTransfer(request, received);
        detail.transactionStatus = TransactionStatus.FAILED;
        detail.statusCode = reason;
        return detail;
    }

    private static TransactionDetail forTransfer(TransferRequest request, Instant received) {
        TransactionDetail detail = new TransactionDetail();
        detail.transactionId = request.getTransactionId();
        detail.transactionTypeCode = INTERNAL_TRANSFER;
        detail.channelCode = API;
        detail.sourceAccountNo = request.getSourceAccountNo();
        detail.destinationAccountNo = request.getDestinationAccountNo();
        detail.currencyCode = request.getCurrencyCode();
        detail.transactionAmount = request.getTransactionAmount();
        detail.transactionNote = request.getTransactionNote();
        detail.transactionDatetime = Objects.requireNonNull(received, "Missing acceptance time");
        return detail;
    }

    /** 重发时，12.5 和 12.50 算同一金额。 */
    public boolean matches(TransferRequest request) {
        return INTERNAL_TRANSFER.equals(transactionTypeCode)
                && request.getTransactionId().equals(transactionId)
                && request.getSourceAccountNo().equals(sourceAccountNo)
                && request.getDestinationAccountNo().equals(destinationAccountNo)
                && request.getCurrencyCode().equals(currencyCode)
                && request.getTransactionAmount().compareTo(transactionAmount) == 0
                && Objects.equals(request.getTransactionNote(), transactionNote);
    }

    public String getTransactionId() {
        return transactionId;
    }

    public void setTransactionId(String transactionId) {
        this.transactionId = transactionId;
    }

    public String getTransactionTypeCode() {
        return transactionTypeCode;
    }

    public void setTransactionTypeCode(String transactionTypeCode) {
        this.transactionTypeCode = transactionTypeCode;
    }

    public String getChannelCode() {
        return channelCode;
    }

    public void setChannelCode(String channelCode) {
        this.channelCode = channelCode;
    }

    public String getSourceAccountNo() {
        return sourceAccountNo;
    }

    public void setSourceAccountNo(String sourceAccountNo) {
        this.sourceAccountNo = sourceAccountNo;
    }

    public String getDestinationAccountNo() {
        return destinationAccountNo;
    }

    public void setDestinationAccountNo(String destinationAccountNo) {
        this.destinationAccountNo = destinationAccountNo;
    }

    public String getCurrencyCode() {
        return currencyCode;
    }

    public void setCurrencyCode(String currencyCode) {
        this.currencyCode = currencyCode;
    }

    public BigDecimal getTransactionAmount() {
        return transactionAmount;
    }

    public void setTransactionAmount(BigDecimal transactionAmount) {
        this.transactionAmount = transactionAmount;
    }

    public String getTransactionNote() {
        return transactionNote;
    }

    public void setTransactionNote(String transactionNote) {
        this.transactionNote = transactionNote;
    }

    public Instant getTransactionDatetime() {
        return transactionDatetime;
    }

    public void setTransactionDatetime(Instant transactionDatetime) {
        this.transactionDatetime = transactionDatetime;
    }

    public Instant getPostingDatetime() {
        return postingDatetime;
    }

    public void setPostingDatetime(Instant postingDatetime) {
        this.postingDatetime = postingDatetime;
    }

    public TransactionStatus getTransactionStatus() {
        return transactionStatus;
    }

    public void setTransactionStatus(TransactionStatus transactionStatus) {
        this.transactionStatus = transactionStatus;
    }

    public StatusCode getStatusCode() {
        return statusCode;
    }

    public void setStatusCode(StatusCode statusCode) {
        if (statusCode != null && !statusCode.isTransferRejection()) {
            throw new IllegalArgumentException("Only a transfer rejection can be persisted");
        }
        this.statusCode = statusCode;
    }
}
