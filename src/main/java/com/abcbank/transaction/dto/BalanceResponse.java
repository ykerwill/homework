package com.abcbank.transaction.dto;

import java.math.BigDecimal;
import java.math.RoundingMode;

import com.abcbank.transaction.enums.StatusCode;
import com.fasterxml.jackson.annotation.JsonFormat;

public class BalanceResponse {

    private final String accountNo;
    private final BigDecimal balanceAmount;

    public BalanceResponse(String accountNo, BigDecimal balance) {
        this.accountNo = accountNo;
        this.balanceAmount = balance.setScale(2, RoundingMode.UNNECESSARY);
    }

    public String getStatusCode() {
        return StatusCode.SUCCESS.getCode();
    }

    public String getAccountNo() {
        return accountNo;
    }

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    public BigDecimal getBalanceAmount() {
        return balanceAmount;
    }
}
