package com.oozly.docproc;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "oozly.docproc")
public record DocProcProperties(
        String minioEndpoint,
        String minioAccessKey,
        String minioSecretKey,
        String rawBucket,
        int simhashHammingThreshold,
        Duration outboxInterval
) {

    public DocProcProperties {
        minioEndpoint = (minioEndpoint == null || minioEndpoint.isBlank()) ? "http://localhost:9000" : minioEndpoint;
        minioAccessKey = minioAccessKey == null ? "" : minioAccessKey;
        minioSecretKey = minioSecretKey == null ? "" : minioSecretKey;
        rawBucket = (rawBucket == null || rawBucket.isBlank()) ? "oozly-raw" : rawBucket;
        simhashHammingThreshold = simhashHammingThreshold < 0 ? 3 : simhashHammingThreshold;
        outboxInterval = outboxInterval == null ? Duration.ofMillis(500) : outboxInterval;
    }
}
