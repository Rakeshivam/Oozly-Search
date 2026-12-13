package com.oozly.query;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;

@ConfigurationProperties(prefix = "oozly.query")
public record QueryCoordinatorProperties(
        int logicalShards,
        String indexManagerBaseUrl,
        String rankingServiceBaseUrl,
        Duration defaultTimeout,
        Duration shardConnectTimeout,
        Duration shardReadTimeout,
        String documentProcessorBaseUrl,
        String crawlerCoordinatorBaseUrl,
        boolean liveDiscoveryEnabled,
        int minLocalHitsBeforeLiveFallback,
        int maxLiveResults,
        Duration liveDiscoveryTimeout,
        boolean autoSeedDiscoveredUrls,
        int autoSeedPriority,
        String searxngBaseUrl,
        String braveApiKey,
        String serperApiKey,
        String wikipediaApiBaseUrl,
        String duckDuckGoApiBaseUrl,
        String stackExchangeApiBaseUrl,
        String githubApiBaseUrl
) {

    public static final String DEFAULT_DOCPROC_URL = "http://localhost:8083";
    public static final String DEFAULT_CRAWLER_URL = "http://localhost:8081";
    public static final String DEFAULT_WIKIPEDIA_API = "https://en.wikipedia.org/w/api.php";
    public static final String DEFAULT_DDG_API = "https://api.duckduckgo.com";
    public static final String DEFAULT_STACKEXCHANGE_API = "https://api.stackexchange.com/2.3";
    public static final String DEFAULT_GITHUB_API = "https://api.github.com";

    @ConstructorBinding
    public QueryCoordinatorProperties {
        logicalShards = logicalShards <= 0 ? 3 : logicalShards;
        indexManagerBaseUrl = blankOr(indexManagerBaseUrl, "http://localhost:8085");
        rankingServiceBaseUrl = blankOr(rankingServiceBaseUrl, "http://localhost:8087");
        defaultTimeout = defaultTimeout == null ? Duration.ofMillis(2000) : defaultTimeout;
        shardConnectTimeout = shardConnectTimeout == null ? Duration.ofMillis(300) : shardConnectTimeout;
        shardReadTimeout = shardReadTimeout == null ? Duration.ofMillis(450) : shardReadTimeout;
        documentProcessorBaseUrl = blankOr(documentProcessorBaseUrl, DEFAULT_DOCPROC_URL);
        crawlerCoordinatorBaseUrl = blankOr(crawlerCoordinatorBaseUrl, DEFAULT_CRAWLER_URL);
        minLocalHitsBeforeLiveFallback = minLocalHitsBeforeLiveFallback <= 0 ? 3 : minLocalHitsBeforeLiveFallback;
        maxLiveResults = maxLiveResults <= 0 ? 8 : maxLiveResults;
        liveDiscoveryTimeout = liveDiscoveryTimeout == null ? Duration.ofMillis(2200) : liveDiscoveryTimeout;
        autoSeedPriority = autoSeedPriority <= 0 ? 120 : autoSeedPriority;
        searxngBaseUrl = searxngBaseUrl == null ? "" : searxngBaseUrl.trim();
        braveApiKey = braveApiKey == null ? "" : braveApiKey.trim();
        serperApiKey = serperApiKey == null ? "" : serperApiKey.trim();
        wikipediaApiBaseUrl = blankOr(wikipediaApiBaseUrl, DEFAULT_WIKIPEDIA_API);
        duckDuckGoApiBaseUrl = blankOr(duckDuckGoApiBaseUrl, DEFAULT_DDG_API);
        stackExchangeApiBaseUrl = blankOr(stackExchangeApiBaseUrl, DEFAULT_STACKEXCHANGE_API);
        githubApiBaseUrl = blankOr(githubApiBaseUrl, DEFAULT_GITHUB_API);
    }

    public QueryCoordinatorProperties(
            int logicalShards,
            String indexManagerBaseUrl,
            String rankingServiceBaseUrl,
            Duration defaultTimeout,
            Duration shardConnectTimeout,
            Duration shardReadTimeout
    ) {
        this(
                logicalShards,
                indexManagerBaseUrl,
                rankingServiceBaseUrl,
                defaultTimeout,
                shardConnectTimeout,
                shardReadTimeout,
                DEFAULT_DOCPROC_URL,
                DEFAULT_CRAWLER_URL,
                false,
                3,
                8,
                Duration.ofMillis(2200),
                false,
                120,
                "",
                "",
                "",
                DEFAULT_WIKIPEDIA_API,
                DEFAULT_DDG_API,
                DEFAULT_STACKEXCHANGE_API,
                DEFAULT_GITHUB_API
        );
    }

    private static String blankOr(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }
}
