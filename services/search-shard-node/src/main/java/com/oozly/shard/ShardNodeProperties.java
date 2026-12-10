package com.oozly.shard;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

@ConfigurationProperties(prefix = "oozly.shard")
public record ShardNodeProperties(
        String replicaId,
        List<Integer> assignedShards,
        String selfBaseUrl,
        String indexManagerBaseUrl,
        String cacheDir,
        Duration heartbeatInterval,
        String minioEndpoint,
        String minioAccessKey,
        String minioSecretKey,
        String indexBucket
) {

    public ShardNodeProperties {
        replicaId = (replicaId == null || replicaId.isBlank()) ? "replica-local-1" : replicaId;
        assignedShards = (assignedShards == null || assignedShards.isEmpty()) ? List.of(0, 1, 2) : List.copyOf(assignedShards);
        selfBaseUrl = (selfBaseUrl == null || selfBaseUrl.isBlank()) ? "http://localhost:8090" : selfBaseUrl;
        indexManagerBaseUrl = (indexManagerBaseUrl == null || indexManagerBaseUrl.isBlank())
                ? "http://localhost:8085" : indexManagerBaseUrl;
        cacheDir = (cacheDir == null || cacheDir.isBlank()) ? "./data/search-shard-node" : cacheDir;
        heartbeatInterval = heartbeatInterval == null ? Duration.ofSeconds(5) : heartbeatInterval;
        minioEndpoint = (minioEndpoint == null || minioEndpoint.isBlank()) ? "http://localhost:9000" : minioEndpoint;
        minioAccessKey = minioAccessKey == null ? "" : minioAccessKey;
        minioSecretKey = minioSecretKey == null ? "" : minioSecretKey;
        indexBucket = (indexBucket == null || indexBucket.isBlank()) ? "oozly-index" : indexBucket;
    }
}
