package com.oozly.indexer;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "oozly.indexer")
public record IndexerProperties(
        int logicalShards,
        String dataDir,
        int autoFlushDocs,
        Duration flushInterval,
        Duration outboxInterval,
        Duration lagPollInterval,
        String minioEndpoint,
        String minioAccessKey,
        String minioSecretKey,
        String indexBucket
) {

    public IndexerProperties {
        logicalShards = logicalShards <= 0 ? 3 : logicalShards;
        dataDir = (dataDir == null || dataDir.isBlank()) ? "./data/indexing-worker" : dataDir;
        autoFlushDocs = autoFlushDocs <= 0 ? 25 : autoFlushDocs;
        flushInterval = flushInterval == null ? Duration.ofSeconds(5) : flushInterval;
        outboxInterval = outboxInterval == null ? Duration.ofMillis(500) : outboxInterval;
        lagPollInterval = lagPollInterval == null ? Duration.ofSeconds(10) : lagPollInterval;
        minioEndpoint = (minioEndpoint == null || minioEndpoint.isBlank()) ? "http://localhost:9000" : minioEndpoint;
        minioAccessKey = minioAccessKey == null ? "" : minioAccessKey;
        minioSecretKey = minioSecretKey == null ? "" : minioSecretKey;
        indexBucket = (indexBucket == null || indexBucket.isBlank()) ? "oozly-index" : indexBucket;
    }
}
