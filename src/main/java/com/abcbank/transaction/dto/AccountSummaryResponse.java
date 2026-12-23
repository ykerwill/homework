package com.abcbank.transaction.dto;

import java.math.BigDecimal;
import java.time.Instant;

import com.abcbank.transaction.enums.AccountStatus;

public final class AccountSummaryResponse extends BalanceResponse {

    private final String currencyCode;
    private final String accountStatus;
    private final Instant updatedDatetime;

    public AccountSummaryResponse(String accountNo, BigDecimal balanceAmount, String currencyCode,
                                  AccountStatus accountStatus, Instant updatedDatetime) {
        super(accountNo, balanceAmount);
        this.currencyCode = currencyCode;
        this.accountStatus = accountStatus.name();
        this.updatedDatetime = updatedDatetime;
    }

    public String getCurrencyCode() {
        return currencyCode;
    }

    public String getAccountStatus() {
        return accountStatus;
    }

    public Instant getUpdatedDatetime() {
        return updatedDatetime;
    }
}
