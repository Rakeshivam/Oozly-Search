package com.oozly.crawler.core.policy;

import java.time.Duration;
import java.time.Instant;

/**
 * Computes deterministic retry eligibility and exponential backoff schedules.
 */
public final class RetryPolicy {

    private final int maxRetries;
    private final Duration baseDelay;
    private final Duration maxDelay;

    public RetryPolicy(int maxRetries, Duration baseDelay, Duration maxDelay) {
        if (maxRetries < 0) {
            throw new IllegalArgumentException("maxRetries must be >= 0");
        }
        this.maxRetries = maxRetries;
        this.baseDelay = baseDelay == null ? Duration.ofSeconds(5) : baseDelay;
        this.maxDelay = maxDelay == null ? Duration.ofMinutes(30) : maxDelay;
    }

    public static RetryPolicy defaults() {
        return new RetryPolicy(4, Duration.ofSeconds(5), Duration.ofMinutes(30));
    }

    public boolean isRetryableHttpStatus(int status) {
        return status == 408 || status == 425 || status == 429 || (status >= 500 && status <= 599);
    }

    public boolean canRetry(int currentRetryCount) {
        return currentRetryCount < maxRetries;
    }

    public Instant nextRetryAt(int currentRetryCount, String retryAfterHeader, Instant now) {
        Duration delay = RetryAfterParser.parse(retryAfterHeader, now)
                .orElseGet(() -> computeBackoff(currentRetryCount));
        if (delay.compareTo(maxDelay) > 0) {
            delay = maxDelay;
        }
        if (delay.isNegative()) {
            delay = Duration.ZERO;
        }
        return now.plus(delay);
    }

    public Duration computeBackoff(int retryAttemptIndex) {
        int exponent = Math.min(Math.max(retryAttemptIndex, 0), 16);
        long multiplier = 1L << exponent;
        Duration candidate = baseDelay.multipliedBy(multiplier);
        return candidate.compareTo(maxDelay) > 0 ? maxDelay : candidate;
    }

    public int maxRetries() {
        return maxRetries;
    }
}
