package com.abcbank.transaction.config;

import com.abcbank.transaction.cache.AccountSummaryCache;
import com.abcbank.transaction.mapper.MySqlErrorClassifier;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.retry.RetryListener;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryState;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.retry.Retryable;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TransactionProperties.class)
public class TransactionConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(TransactionConfiguration.class);

    @Bean
    RetryTemplate transferRetry(TransactionProperties properties, MeterRegistry meters) {
        TransactionProperties.Retry retry = properties.getTransfer().getRetry();
        // maxAttempts 包含第一次执行，maxRetries 不含。
        RetryPolicy policy = RetryPolicy.builder()
                .maxRetries(retry.getMaxAttempts() - 1)
                .delay(retry.getInitialDelay())
                .jitter(retry.getJitter())
                .timeout(retry.getTimeout())
                .predicate(MySqlErrorClassifier::isLockConflict)
                .build();
        RetryTemplate template = new RetryTemplate(policy);
        Counter retries = meters.counter("bank.transfer.retries");
        template.setRetryListener(new RetryListener() {
            @Override
            public void beforeRetry(RetryPolicy policy, Retryable<?> operation, RetryState state) {
                retries.increment();
                LOG.debug("Retrying transfer after lock conflict, retry={}", state.getRetryCount());
            }
        });
        return template;
    }

    @Bean
    AccountSummaryCache accountSummaryCache(StringRedisTemplate redis, ObjectMapper json,
                                             TransactionProperties properties) {
        return new AccountSummaryCache(redis, json, properties.getCache().getTtl());
    }
}
