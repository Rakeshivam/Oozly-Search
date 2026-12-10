package com.oozly.query;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "oozly.query")
public record QueryCoordinatorProperties(
        int logicalShards,
        String indexManagerBaseUrl,
        String rankingServiceBaseUrl,
        Duration defaultTimeout,
        Duration shardConnectTimeout,
        Duration shardReadTimeout
) {

    public QueryCoordinatorProperties {
        logicalShards = logicalShards <= 0 ? 3 : logicalShards;
        indexManagerBaseUrl = (indexManagerBaseUrl == null || indexManagerBaseUrl.isBlank())
                ? "http://localhost:8085" : indexManagerBaseUrl;
        rankingServiceBaseUrl = (rankingServiceBaseUrl == null || rankingServiceBaseUrl.isBlank())
                ? "http://localhost:8087" : rankingServiceBaseUrl;
        defaultTimeout = defaultTimeout == null ? Duration.ofMillis(500) : defaultTimeout;
        shardConnectTimeout = shardConnectTimeout == null ? Duration.ofMillis(300) : shardConnectTimeout;
        shardReadTimeout = shardReadTimeout == null ? Duration.ofMillis(450) : shardReadTimeout;
    }
}
