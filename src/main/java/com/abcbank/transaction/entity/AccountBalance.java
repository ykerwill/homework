package com.abcbank.transaction.entity;

import java.math.BigDecimal;
import java.time.Instant;

import com.abcbank.transaction.enums.AccountStatus;
import org.apache.ibatis.type.Alias;

@Alias("account_balance")
public class AccountBalance {

    private String accountNo;
    private String currencyCode;
    private AccountStatus accountStatus;
    private BigDecimal balanceAmount;
    private Instant updatedDatetime;

    public String getAccountNo() {
        return accountNo;
    }

    public void setAccountNo(String accountNo) {
        this.accountNo = accountNo;
    }

    public String getCurrencyCode() {
        return currencyCode;
    }

    public void setCurrencyCode(String currencyCode) {
        this.currencyCode = currencyCode;
    }

    public AccountStatus getAccountStatus() {
        return accountStatus;
    }

    public void setAccountStatus(AccountStatus accountStatus) {
        this.accountStatus = accountStatus;
    }

    public BigDecimal getBalanceAmount() {
        return balanceAmount;
    }

    public void setBalanceAmount(BigDecimal balanceAmount) {
        this.balanceAmount = balanceAmount;
    }

    public Instant getUpdatedDatetime() {
        return updatedDatetime;
    }

    public void setUpdatedDatetime(Instant updatedDatetime) {
        this.updatedDatetime = updatedDatetime;
    }
}
