package com.oozly.crawler.coordinator;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

@ConfigurationProperties(prefix = "oozly.crawler")
public record CoordinatorProperties(
        String instanceId,
        int maxDepth,
        int defaultMaxPagesPerDomain,
        int defaultHostConcurrency,
        Duration defaultHostDelay,
        Duration leaseDuration,
        int dispatchBatchSize,
        Duration schedulerInterval,
        Duration reaperInterval,
        Duration outboxInterval,
        Duration recrawlInterval,
        int maxRetries,
        List<String> allowedDomains
) {

    public CoordinatorProperties {
        instanceId = (instanceId == null || instanceId.isBlank()) ? "coordinator-1" : instanceId;
        maxDepth = maxDepth < 0 ? 3 : maxDepth;
        defaultMaxPagesPerDomain = defaultMaxPagesPerDomain <= 0 ? 500 : defaultMaxPagesPerDomain;
        defaultHostConcurrency = defaultHostConcurrency <= 0 ? 2 : defaultHostConcurrency;
        defaultHostDelay = defaultHostDelay == null ? Duration.ofMillis(500) : defaultHostDelay;
        leaseDuration = leaseDuration == null ? Duration.ofSeconds(30) : leaseDuration;
        dispatchBatchSize = dispatchBatchSize <= 0 ? 20 : dispatchBatchSize;
        schedulerInterval = schedulerInterval == null ? Duration.ofSeconds(1) : schedulerInterval;
        reaperInterval = reaperInterval == null ? Duration.ofSeconds(5) : reaperInterval;
        outboxInterval = outboxInterval == null ? Duration.ofMillis(500) : outboxInterval;
        recrawlInterval = recrawlInterval == null ? Duration.ofHours(24) : recrawlInterval;
        maxRetries = maxRetries < 0 ? 4 : maxRetries;
        allowedDomains = allowedDomains == null ? List.of() : List.copyOf(allowedDomains);
    }
}
