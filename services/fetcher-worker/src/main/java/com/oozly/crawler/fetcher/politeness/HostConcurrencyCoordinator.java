package com.oozly.crawler.fetcher.politeness;

import com.oozly.crawler.fetcher.FetcherProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Coordinates per-host concurrency caps and minimum inter-request delays across worker threads,
 * backed by Redis when available with deterministic local semaphore fallback.
 */
@Component
public class HostConcurrencyCoordinator {

    private static final Logger log = LoggerFactory.getLogger(HostConcurrencyCoordinator.class);

    private final int maxConcurrencyPerHost;
    private final Duration defaultHostDelay;
    private final StringRedisTemplate redisTemplate;
    private final ConcurrentHashMap<String, Semaphore> localSemaphores = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> localNextAllowedMillis = new ConcurrentHashMap<>();

    public HostConcurrencyCoordinator(
            FetcherProperties properties,
            @Autowired(required = false) StringRedisTemplate redisTemplate
    ) {
        this.maxConcurrencyPerHost = properties.maxHostConcurrency();
        this.defaultHostDelay = properties.defaultHostDelay();
        this.redisTemplate = redisTemplate;
    }

    public HostPermit tryAcquire(String host, Duration hostDelay) {
        Semaphore semaphore = localSemaphores.computeIfAbsent(host, h -> new Semaphore(maxConcurrencyPerHost));
        boolean localAcquired = false;
        try {
            localAcquired = semaphore.tryAcquire(250, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        }
        if (!localAcquired) {
            return null;
        }

        if (!tryAcquireRedisSlot(host)) {
            semaphore.release();
            return null;
        }

        Duration effectiveDelay = hostDelay != null ? hostDelay : defaultHostDelay;
        enforceDelay(host, effectiveDelay);

        return () -> {
            releaseRedisSlot(host);
            semaphore.release();
        };
    }

    private boolean tryAcquireRedisSlot(String host) {
        if (redisTemplate == null) {
            return true;
        }
        String key = "crawl:host:inflight:" + host;
        try {
            Long current = redisTemplate.opsForValue().increment(key);
            if (current != null && current == 1L) {
                redisTemplate.expire(key, Duration.ofSeconds(60));
            }
            if (current != null && current > maxConcurrencyPerHost) {
                redisTemplate.opsForValue().decrement(key);
                return false;
            }
            return true;
        } catch (Exception ex) {
            log.debug("Redis concurrency fallback for {}: {}", host, ex.getMessage());
            return true;
        }
    }

    private void releaseRedisSlot(String host) {
        if (redisTemplate == null) {
            return;
        }
        String key = "crawl:host:inflight:" + host;
        try {
            Long remaining = redisTemplate.opsForValue().decrement(key);
            if (remaining != null && remaining <= 0L) {
                redisTemplate.delete(key);
            }
        } catch (Exception ex) {
            log.debug("Redis concurrency release fallback for {}: {}", host, ex.getMessage());
        }
    }

    private void enforceDelay(String host, Duration delay) {
        if (delay == null || delay.isZero() || delay.isNegative()) {
            return;
        }
        long delayMs = delay.toMillis();
        long now = System.currentTimeMillis();
        long waitUntil = localNextAllowedMillis.compute(host, (h, prev) -> {
            long baseline = prev == null ? now : Math.max(now, prev);
            return baseline + delayMs;
        }) - delayMs;
        long sleepMs = waitUntil - now;
        if (sleepMs > 0) {
            try {
                Thread.sleep(Math.min(sleepMs, 5_000L));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public interface HostPermit extends AutoCloseable {
        @Override
        void close();
    }
}
