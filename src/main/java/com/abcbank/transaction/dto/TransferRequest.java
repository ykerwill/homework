package com.abcbank.transaction.dto;

import java.math.BigDecimal;

import com.abcbank.transaction.util.TransferValidator;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.util.StdConverter;

public final class TransferRequest {

    private final String transactionId;
    private final String sourceAccountNo;
    private final String destinationAccountNo;
    private final String currencyCode;
    private final BigDecimal transactionAmount;
    private final String transactionNote;

    @JsonCreator
    public TransferRequest(@JsonProperty("transaction_id") String transactionId,
                           @JsonProperty("source_account_no") String sourceAccountNo,
                           @JsonProperty("destination_account_no") String destinationAccountNo,
                           @JsonProperty("currency_code") String currencyCode,
                           @JsonProperty("transaction_amount")
                           @JsonDeserialize(converter = AmountConverter.class) BigDecimal transactionAmount,
                           @JsonProperty("transaction_note") String transactionNote) {
        TransferValidator.requireTransactionId(transactionId);
        TransferValidator.requireDifferentAccounts(sourceAccountNo, destinationAccountNo);
        TransferValidator.requireCurrencyCode(currencyCode);

        this.transactionId = transactionId;
        this.sourceAccountNo = sourceAccountNo;
        this.destinationAccountNo = destinationAccountNo;
        this.currencyCode = currencyCode;
        this.transactionAmount = TransferValidator.normalizeAmount(transactionAmount);
        this.transactionNote = TransferValidator.normalizeNote(transactionNote);
    }

    public String getTransactionId() {
        return transactionId;
    }

    public String getSourceAccountNo() {
        return sourceAccountNo;
    }

    public String getDestinationAccountNo() {
        return destinationAccountNo;
    }

    public String getCurrencyCode() {
        return currencyCode;
    }

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    public BigDecimal getTransactionAmount() {
        return transactionAmount;
    }

    public String getTransactionNote() {
        return transactionNote;
    }

    /** 金额不接受科学计数法，转换前先检查原文。 */
    private static final class AmountConverter extends StdConverter<String, BigDecimal> {
        @Override
        public BigDecimal convert(String text) {
            return TransferValidator.parseAmount(text);
        }
    }
}
