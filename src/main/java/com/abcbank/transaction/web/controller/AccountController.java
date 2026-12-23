package com.abcbank.transaction.web.controller;

import com.abcbank.transaction.dto.AccountSummaryResponse;
import com.abcbank.transaction.dto.BalanceResponse;
import com.abcbank.transaction.entity.AccountBalance;
import com.abcbank.transaction.service.AccountService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/accounts/{accountNo}", produces = MediaType.APPLICATION_JSON_VALUE)
public class AccountController {

    private final AccountService accounts;

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @GetMapping("/balance")
    public BalanceResponse getBalance(@PathVariable String accountNo) {
        return new BalanceResponse(accountNo, accounts.getBalance(accountNo));
    }

    @GetMapping("/summary")
    public AccountSummaryResponse getAccountSummary(@PathVariable String accountNo) {
        AccountBalance account = accounts.getAccountSummary(accountNo);
        return new AccountSummaryResponse(account.getAccountNo(), account.getBalanceAmount(),
                account.getCurrencyCode(), account.getAccountStatus(), account.getUpdatedDatetime());
    }
}
