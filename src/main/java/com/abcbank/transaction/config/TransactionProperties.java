package com.abcbank.transaction.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.Assert;

@ConfigurationProperties("transaction")
public final class TransactionProperties {

    private final Transfer transfer;
    private final Cache cache;

    public TransactionProperties(Transfer transfer, Cache cache) {
        Assert.notNull(transfer, "transaction.transfer is required");
        Assert.notNull(cache, "transaction.cache is required");
        this.transfer = transfer;
        this.cache = cache;
    }

    public Transfer getTransfer() {
        return transfer;
    }

    public Cache getCache() {
        return cache;
    }

    public static final class Transfer {

        private final int timeoutSeconds;
        private final Retry retry;

        public Transfer(int timeoutSeconds, Retry retry) {
            Assert.isTrue(timeoutSeconds > 0, "transaction.transfer.timeout-seconds must be positive");
            Assert.notNull(retry, "transaction.transfer.retry is required");
            this.timeoutSeconds = timeoutSeconds;
            this.retry = retry;
        }

        public int getTimeoutSeconds() {
            return timeoutSeconds;
        }

        public Retry getRetry() {
            return retry;
        }
    }

    public static final class Retry {

        private final int maxAttempts;
        private final Duration initialDelay;
        private final Duration jitter;
        private final Duration timeout;

        public Retry(int maxAttempts, Duration initialDelay, Duration jitter, Duration timeout) {
            Assert.isTrue(maxAttempts >= 1, "transaction.transfer.retry.max-attempts must include the first attempt");
            Assert.isTrue(initialDelay != null && !initialDelay.isNegative(),
                    "transaction.transfer.retry.initial-delay must be non-negative");
            Assert.isTrue(jitter != null && !jitter.isNegative(), "transaction.transfer.retry.jitter must be non-negative");
            Assert.isTrue(timeout != null && timeout.isPositive(), "transaction.transfer.retry.timeout must be positive");
            this.maxAttempts = maxAttempts;
            this.initialDelay = initialDelay;
            this.jitter = jitter;
            this.timeout = timeout;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public Duration getInitialDelay() {
            return initialDelay;
        }

        public Duration getJitter() {
            return jitter;
        }

        public Duration getTimeout() {
            return timeout;
        }
    }

    public static final class Cache {

        private final Duration ttl;

        public Cache(Duration ttl) {
            Assert.isTrue(ttl != null && !ttl.isNegative(), "transaction.cache.ttl must be non-negative");
            this.ttl = ttl;
        }

        public Duration getTtl() {
            return ttl;
        }
    }
}
