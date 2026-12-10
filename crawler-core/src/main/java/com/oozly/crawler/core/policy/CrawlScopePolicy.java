package com.oozly.crawler.core.policy;

import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/**
 * Defines operational crawl safety, scope, and politeness limits.
 */
public record CrawlScopePolicy(
        String userAgent,
        String userAgentProductToken,
        Set<String> allowedDomains,
        int maxDepth,
        int maxPagesPerDomain,
        int maxRedirects,
        long maxResponseBytes,
        Duration connectTimeout,
        Duration socketTimeout,
        Duration defaultHostDelay,
        Duration robotsCacheTtl,
        boolean allowLoopbackForTest
) {

    public static final String DEFAULT_USER_AGENT = "OozlyBot/1.0 (+https://oozly.search/bot)";
    public static final String DEFAULT_AGENT_TOKEN = "OozlyBot";

    public CrawlScopePolicy {
        userAgent = (userAgent == null || userAgent.isBlank()) ? DEFAULT_USER_AGENT : userAgent;
        userAgentProductToken = (userAgentProductToken == null || userAgentProductToken.isBlank())
                ? DEFAULT_AGENT_TOKEN : userAgentProductToken;
        allowedDomains = allowedDomains == null ? Set.of() : allowedDomains.stream()
                .map(d -> d.toLowerCase(Locale.ROOT).trim())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (maxDepth < 0) {
            throw new IllegalArgumentException("maxDepth must be >= 0");
        }
        if (maxPagesPerDomain <= 0) {
            throw new IllegalArgumentException("maxPagesPerDomain must be > 0");
        }
        if (maxRedirects < 0) {
            throw new IllegalArgumentException("maxRedirects must be >= 0");
        }
        if (maxResponseBytes <= 0) {
            throw new IllegalArgumentException("maxResponseBytes must be > 0");
        }
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(3) : connectTimeout;
        socketTimeout = socketTimeout == null ? Duration.ofSeconds(10) : socketTimeout;
        defaultHostDelay = defaultHostDelay == null ? Duration.ofMillis(500) : defaultHostDelay;
        robotsCacheTtl = robotsCacheTtl == null ? Duration.ofHours(6) : robotsCacheTtl;
    }

    public static CrawlScopePolicy defaults() {
        return new CrawlScopePolicy(
                DEFAULT_USER_AGENT,
                DEFAULT_AGENT_TOKEN,
                Set.of(),
                3,
                500,
                5,
                5 * 1024 * 1024L,
                Duration.ofSeconds(3),
                Duration.ofSeconds(10),
                Duration.ofMillis(500),
                Duration.ofHours(6),
                false
        );
    }

    public boolean isHostPermitted(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        if (allowedDomains.isEmpty()) {
            return true;
        }
        String lower = host.toLowerCase(Locale.ROOT);
        for (String allowed : allowedDomains) {
            if (lower.equals(allowed) || lower.endsWith("." + allowed)) {
                return true;
            }
        }
        return false;
    }
}
