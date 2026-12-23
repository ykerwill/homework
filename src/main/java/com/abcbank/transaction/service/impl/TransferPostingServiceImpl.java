package com.abcbank.transaction.service.impl;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import com.abcbank.transaction.dto.TransferRequest;
import com.abcbank.transaction.entity.AccountBalance;
import com.abcbank.transaction.entity.TransactionDetail;
import com.abcbank.transaction.enums.AccountStatus;
import com.abcbank.transaction.enums.StatusCode;
import com.abcbank.transaction.mapper.AccountBalanceMapper;
import com.abcbank.transaction.mapper.TransactionDetailMapper;
import com.abcbank.transaction.service.TransferPostingService;
import com.abcbank.transaction.util.DateTimeUtils;
import com.abcbank.transaction.util.TransferValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TransferPostingServiceImpl implements TransferPostingService {

    private static final Logger LOG = LoggerFactory.getLogger(TransferPostingServiceImpl.class);
    private static final BigDecimal MAX_BALANCE = new BigDecimal("99999999999999999.99");

    private final AccountBalanceMapper accounts;
    private final TransactionDetailMapper details;

    public TransferPostingServiceImpl(AccountBalanceMapper accounts, TransactionDetailMapper details) {
        this.accounts = accounts;
        this.details = details;
    }

    @Override
    @Transactional(rollbackFor = Exception.class, timeoutString = "${transaction.transfer.timeout-seconds}")
    public TransactionDetail post(TransferRequest request, Instant received) {
        LOG.debug("Posting transfer id={}", request.getTransactionId());
        StatusCode result = lockAndCheckAccounts(request);
        TransactionDetail detail = result == StatusCode.SUCCESS
                ? TransactionDetail.posted(request, received, DateTimeUtils.now())
                : TransactionDetail.rejected(request, received, result);

        // 拒绝的交易也要记明细，保证同一笔交易重发时拿到相同的回执。
        int inserted = details.insertDetail(detail);
        if (inserted != 1) {
            throw new IllegalStateException("Expected one transaction detail, inserted " + inserted);
        }
        if (result == StatusCode.SUCCESS) {
            updateBalances(detail);
        }
        return detail;
    }

    private void updateBalances(TransactionDetail detail) {
        int updated = accounts.transferFunds(detail.getSourceAccountNo(), detail.getDestinationAccountNo(),
                detail.getTransactionAmount(), detail.getPostingDatetime());
        if (updated != 2) {
            throw new IllegalStateException("Expected both accounts to be updated, got " + updated);
        }
        LOG.debug("Updated {} balances for transfer id={}", updated, detail.getTransactionId());
    }

    private StatusCode lockAndCheckAccounts(TransferRequest request) {
        String sourceNo = request.getSourceAccountNo();
        String destinationNo = request.getDestinationAccountNo();
        List<AccountBalance> locked = accounts.lockAccounts(sourceNo, destinationNo);
        // 查询结果不保证付款账户排在前面。
        AccountBalance source = null;
        AccountBalance destination = null;
        for (AccountBalance account : locked) {
            if (sourceNo.equals(account.getAccountNo()) && source == null) {
                source = account;
            } else if (destinationNo.equals(account.getAccountNo()) && destination == null) {
                destination = account;
            } else {
                throw new IllegalStateException("Unexpected account in locked rows");
            }
        }
        StatusCode result = checkAccounts(request, source, destination);
        LOG.debug("Locked {} accounts, validation={}", locked.size(), result);
        return result;
    }

    private StatusCode checkAccounts(TransferRequest request, AccountBalance source, AccountBalance destination) {
        if (!isActive(source) || !isActive(destination)) {
            return StatusCode.ACCOUNT_UNAVAILABLE;
        }
        String currency = request.getCurrencyCode();
        if (!TransferValidator.isSupportedCurrency(currency)
                || !currency.equals(source.getCurrencyCode()) || !currency.equals(destination.getCurrencyCode())) {
            return StatusCode.CURRENCY_MISMATCH;
        }
        BigDecimal amount = request.getTransactionAmount();
        if (source.getBalanceAmount().compareTo(amount) < 0) {
            return StatusCode.INSUFFICIENT_FUNDS;
        }
        if (destination.getBalanceAmount().add(amount).compareTo(MAX_BALANCE) > 0) {
            return StatusCode.BALANCE_LIMIT_EXCEEDED;
        }
        return StatusCode.SUCCESS;
    }

    private boolean isActive(AccountBalance account) {
        return account != null && account.getAccountStatus() == AccountStatus.ACTIVE;
    }
}
