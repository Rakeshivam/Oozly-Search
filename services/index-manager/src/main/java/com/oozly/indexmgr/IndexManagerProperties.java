package com.oozly.indexmgr;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "oozly.indexmgr")
public record IndexManagerProperties(
        int logicalShards,
        Duration healthCheckInterval,
        Duration replicaTimeout,
        Duration outboxInterval,
        Duration lagPollInterval,
        String minioEndpoint,
        String minioAccessKey,
        String minioSecretKey,
        String indexBucket
) {

    public IndexManagerProperties {
        logicalShards = logicalShards <= 0 ? 3 : logicalShards;
        healthCheckInterval = healthCheckInterval == null ? Duration.ofSeconds(5) : healthCheckInterval;
        replicaTimeout = replicaTimeout == null ? Duration.ofSeconds(15) : replicaTimeout;
        outboxInterval = outboxInterval == null ? Duration.ofMillis(500) : outboxInterval;
        lagPollInterval = lagPollInterval == null ? Duration.ofSeconds(10) : lagPollInterval;
        minioEndpoint = (minioEndpoint == null || minioEndpoint.isBlank()) ? "http://localhost:9000" : minioEndpoint;
        minioAccessKey = minioAccessKey == null ? "" : minioAccessKey;
        minioSecretKey = minioSecretKey == null ? "" : minioSecretKey;
        indexBucket = (indexBucket == null || indexBucket.isBlank()) ? "oozly-index" : indexBucket;
    }
}
