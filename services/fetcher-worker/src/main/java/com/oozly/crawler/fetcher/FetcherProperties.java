package com.oozly.crawler.fetcher;

import com.oozly.crawler.core.policy.CrawlScopePolicy;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

@ConfigurationProperties(prefix = "oozly.fetcher")
public record FetcherProperties(
        String coordinatorBaseUrl,
        String userAgent,
        String userAgentProductToken,
        List<String> allowedDomains,
        int maxDepth,
        int maxPagesPerDomain,
        int maxRedirects,
        long maxResponseBytes,
        Duration connectTimeout,
        Duration socketTimeout,
        Duration defaultHostDelay,
        Duration robotsCacheTtl,
        int maxHostConcurrency,
        int maxRetries,
        Duration heartbeatInterval,
        int logicalShards,
        boolean allowLoopbackForTest
) {

    public FetcherProperties {
        coordinatorBaseUrl = (coordinatorBaseUrl == null || coordinatorBaseUrl.isBlank())
                ? "http://localhost:8081" : coordinatorBaseUrl;
        userAgent = (userAgent == null || userAgent.isBlank()) ? CrawlScopePolicy.DEFAULT_USER_AGENT : userAgent;
        userAgentProductToken = (userAgentProductToken == null || userAgentProductToken.isBlank())
                ? CrawlScopePolicy.DEFAULT_AGENT_TOKEN : userAgentProductToken;
        allowedDomains = allowedDomains == null ? List.of() : List.copyOf(allowedDomains);
        maxDepth = maxDepth < 0 ? 3 : maxDepth;
        maxPagesPerDomain = maxPagesPerDomain <= 0 ? 500 : maxPagesPerDomain;
        maxRedirects = maxRedirects < 0 ? 5 : maxRedirects;
        maxResponseBytes = maxResponseBytes <= 0 ? 5 * 1024 * 1024L : maxResponseBytes;
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(3) : connectTimeout;
        socketTimeout = socketTimeout == null ? Duration.ofSeconds(10) : socketTimeout;
        defaultHostDelay = defaultHostDelay == null ? Duration.ofMillis(500) : defaultHostDelay;
        robotsCacheTtl = robotsCacheTtl == null ? Duration.ofHours(6) : robotsCacheTtl;
        maxHostConcurrency = maxHostConcurrency <= 0 ? 2 : maxHostConcurrency;
        maxRetries = maxRetries < 0 ? 4 : maxRetries;
        heartbeatInterval = heartbeatInterval == null ? Duration.ofSeconds(5) : heartbeatInterval;
        logicalShards = logicalShards <= 0 ? 3 : logicalShards;
    }
}
