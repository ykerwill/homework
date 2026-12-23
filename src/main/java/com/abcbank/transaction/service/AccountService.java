package com.abcbank.transaction.service;

import java.math.BigDecimal;

import com.abcbank.transaction.entity.AccountBalance;

public interface AccountService {

    /** 实时余额直接查主库。 */
    BigDecimal getBalance(String accountNo);

    /** 账户概览可能来自缓存。 */
    AccountBalance getAccountSummary(String accountNo);
}
