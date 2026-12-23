package com.abcbank.transaction;

import java.util.concurrent.atomic.AtomicInteger;

import com.abcbank.transaction.cache.AccountSummaryCache;
import com.abcbank.transaction.config.TransactionConfiguration;
import com.abcbank.transaction.entity.AccountBalance;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class TransactionConfigurationTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(TransactionConfiguration.class)
            .withBean(SimpleMeterRegistry.class, () -> new SimpleMeterRegistry())
            .withBean(StringRedisTemplate.class, () -> redis)
            .withBean(ObjectMapper.class, JsonMapper::new)
            .withPropertyValues("transaction.transfer.timeout-seconds=3", "transaction.transfer.retry.max-attempts=1",
                    "transaction.transfer.retry.initial-delay=20ms", "transaction.transfer.retry.jitter=10ms",
                    "transaction.transfer.retry.timeout=4s", "transaction.cache.ttl=0s");

    @Test
    void countsRetriesButNotTheFirstAttempt() {
        context.withPropertyValues("transaction.transfer.retry.max-attempts=3").run(application -> {
            AtomicInteger attempts = new AtomicInteger();
            application.getBean(RetryTemplate.class).invoke(() -> {
                if (attempts.incrementAndGet() < 3) {
                    throw new CannotAcquireLockException("locked");
                }
            });
            SimpleMeterRegistry metrics = application.getBean(SimpleMeterRegistry.class);
            assertThat(metrics.get("bank.transfer.retries").counter().count()).isEqualTo(2);
        });
    }

    @Test
    void oneAttemptAndZeroTtlDisableRetriesAndCacheAccess() {
        context.run(application -> {
            assertThat(application).hasNotFailed();
            AtomicInteger calls = new AtomicInteger();
            RetryTemplate retry = application.getBean("transferRetry", RetryTemplate.class);
            assertThrows(CannotAcquireLockException.class, () -> retry.invoke(() -> {
                calls.incrementAndGet();
                throw new CannotAcquireLockException("locked");
            }));
            assertThat(calls.get()).isOne();

            AccountSummaryCache cache = application.getBean(AccountSummaryCache.class);
            AccountBalance account = new AccountBalance();
            // 忽略 Spring 启动时对 Redis 模板的调用。
            clearInvocations(redis);
            assertThat(cache.getOrLoad("A", accountNo -> account)).isSameAs(account);
            cache.evict("A", "B");
            verifyNoInteractions(redis);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"transaction.transfer.timeout-seconds=0", "transaction.transfer.retry.max-attempts=0",
            "transaction.transfer.retry.initial-delay=-1ms", "transaction.transfer.retry.jitter=-1ms",
            "transaction.transfer.retry.timeout=0s", "transaction.cache.ttl=-1s"})
    void rejectsInvalidSettingsAtStartup(String invalid) {
        context.withPropertyValues(invalid).run(application -> {
            assertThat(application).hasFailed();
            assertThat(application.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasStackTraceContaining(invalid.split("=")[0]);
        });
    }
}
