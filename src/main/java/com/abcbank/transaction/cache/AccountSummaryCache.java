package com.abcbank.transaction.cache;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.abcbank.transaction.entity.AccountBalance;
import com.abcbank.transaction.enums.AccountStatus;
import com.abcbank.transaction.util.TransferValidator;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.serializer.SerializationException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

public class AccountSummaryCache {

    private static final Logger LOG = LoggerFactory.getLogger(AccountSummaryCache.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final Duration ttl;
    private final AtomicLong lastWarning = new AtomicLong();

    public AccountSummaryCache(StringRedisTemplate redis, ObjectMapper json, Duration ttl) {
        this.redis = redis;
        this.json = json;
        this.ttl = ttl;
    }

    public AccountBalance getOrLoad(String accountNo, Function<String, AccountBalance> loadAccount) {
        if (ttl.isZero()) {
            return loadAccount.apply(accountNo);
        }

        String key = key(accountNo);
        String payload;
        try {
            payload = redis.opsForValue().get(key);
        } catch (DataAccessException | SerializationException | IllegalStateException failure) {
            logFailure("read", failure);
            return loadAccount.apply(accountNo);
        }

        AccountBalance cached = payload == null ? null : decode(accountNo, payload);
        if (cached != null) {
            LOG.debug("Account summary cache hit");
            return cached;
        }

        LOG.debug("Account summary cache miss, reading MySQL");
        AccountBalance account = loadAccount.apply(accountNo);
        put(key, account);
        return account;
    }

    public void evict(String sourceAccountNo, String destinationAccountNo) {
        if (ttl.isZero()) {
            return;
        }
        try {
            Long removed = redis.delete(Arrays.asList(key(sourceAccountNo), key(destinationAccountNo)));
            LOG.debug("Evicted {} account summaries", removed);
        } catch (RuntimeException failure) {
            // 转账已提交，删缓存失败只记日志。
            logFailure("evict", failure);
        }
    }

    private AccountBalance decode(String accountNo, String payload) {
        try {
            Entry entry = json.readValue(payload, Entry.class);
            return entry == null ? null : entry.toAccount(accountNo);
        } catch (JacksonException | IllegalArgumentException | DateTimeParseException failure) {
            logFailure("decode", failure);
            return null;
        }
    }

    private void put(String key, AccountBalance account) {
        try {
            String payload = json.writeValueAsString(Entry.from(account));
            redis.opsForValue().set(key, payload, ttl);
        } catch (JacksonException | DataAccessException | SerializationException | IllegalStateException failure) {
            logFailure("write", failure);
        }
    }

    private static String key(String accountNo) {
        return "bal:" + accountNo;
    }

    private void logFailure(String operation, RuntimeException failure) {
        long now = System.currentTimeMillis();
        long last = lastWarning.get();
        if (now - last >= 30_000 && lastWarning.compareAndSet(last, now)) {
            LOG.warn("Account summary cache {} failed ({})", operation, failure.getClass().getSimpleName());
        } else {
            LOG.debug("Account summary cache {} failed ({})", operation, failure.getClass().getSimpleName());
        }
    }

    private static final class Entry {

        private static final Pattern AMOUNT = Pattern.compile("[0-9]{1,17}[.][0-9]{2}");

        @JsonProperty("balance_amount")
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private BigDecimal balanceAmount;

        @JsonProperty("currency_code")
        private String currencyCode;

        @JsonProperty("account_status")
        private String accountStatus;

        @JsonProperty("updated_datetime")
        private String updatedDatetime;

        @JsonSetter("balance_amount")
        private void readAmount(String amount) {
            if (amount == null || !AMOUNT.matcher(amount).matches()) {
                throw new IllegalArgumentException("Invalid cached balance");
            }
            balanceAmount = new BigDecimal(amount);
        }

        static Entry from(AccountBalance account) {
            Entry entry = new Entry();
            entry.balanceAmount = account.getBalanceAmount().setScale(2, RoundingMode.UNNECESSARY);
            entry.currencyCode = account.getCurrencyCode();
            entry.accountStatus = account.getAccountStatus().name();
            entry.updatedDatetime = account.getUpdatedDatetime().toString();
            return entry;
        }

        AccountBalance toAccount(String accountNo) {
            if (balanceAmount == null
                    || !TransferValidator.isSupportedCurrency(currencyCode)
                    || accountStatus == null || updatedDatetime == null) {
                throw new IllegalArgumentException("Invalid cached account summary");
            }
            AccountBalance account = new AccountBalance();
            account.setAccountNo(accountNo);
            account.setBalanceAmount(balanceAmount);
            account.setCurrencyCode(currencyCode);
            account.setAccountStatus(AccountStatus.valueOf(accountStatus));
            account.setUpdatedDatetime(Instant.parse(updatedDatetime));
            return account;
        }
    }
}
