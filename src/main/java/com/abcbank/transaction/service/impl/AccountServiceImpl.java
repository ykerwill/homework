package com.abcbank.transaction.service.impl;

import java.math.BigDecimal;

import com.abcbank.transaction.cache.AccountSummaryCache;
import com.abcbank.transaction.entity.AccountBalance;
import com.abcbank.transaction.enums.StatusCode;
import com.abcbank.transaction.exception.BankingException;
import com.abcbank.transaction.mapper.AccountBalanceMapper;
import com.abcbank.transaction.service.AccountService;
import com.abcbank.transaction.util.LogUtils;
import com.abcbank.transaction.util.TransferValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountServiceImpl implements AccountService {

    private static final Logger LOG = LoggerFactory.getLogger(AccountServiceImpl.class);
    private final AccountBalanceMapper accounts;
    private final AccountSummaryCache summaryCache;

    public AccountServiceImpl(AccountBalanceMapper accounts, AccountSummaryCache summaryCache) {
        this.accounts = accounts;
        this.summaryCache = summaryCache;
    }

    @Override
    public BigDecimal getBalance(String accountNo) {
        TransferValidator.requireAccountNo(accountNo);
        if (LOG.isDebugEnabled()) {
            LOG.debug("Reading balance accountNo={}", LogUtils.maskAccountNo(accountNo));
        }
        return readAccount(accountNo).getBalanceAmount();
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public AccountBalance getAccountSummary(String accountNo) {
        TransferValidator.requireAccountNo(accountNo);
        if (LOG.isDebugEnabled()) {
            LOG.debug("Reading summary accountNo={}", LogUtils.maskAccountNo(accountNo));
        }
        return summaryCache.getOrLoad(accountNo, this::readAccount);
    }

    private AccountBalance readAccount(String accountNo) {
        AccountBalance account;
        try {
            account = accounts.findByAccountNo(accountNo);
        } catch (DataAccessResourceFailureException | QueryTimeoutException failure) {
            throw new BankingException(StatusCode.TEMPORARILY_UNAVAILABLE, failure);
        }
        if (account == null) {
            throw new BankingException(StatusCode.ACCOUNT_UNAVAILABLE);
        }
        if (!TransferValidator.isSupportedCurrency(account.getCurrencyCode())) {
            throw new BankingException(StatusCode.CURRENCY_MISMATCH);
        }
        LOG.debug("Account loaded, status={}", account.getAccountStatus());
        return account;
    }
}
