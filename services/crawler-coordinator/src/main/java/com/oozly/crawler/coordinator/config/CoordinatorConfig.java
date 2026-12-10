package com.oozly.crawler.coordinator.config;

import com.oozly.crawler.coordinator.CoordinatorProperties;
import com.oozly.crawler.core.policy.CrawlScopePolicy;
import com.oozly.crawler.core.policy.RetryPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;

@Configuration
public class CoordinatorConfig {

    @Bean
    public Clock coordinatorClock() {
        return Clock.systemUTC();
    }

    @Bean
    public CrawlScopePolicy crawlScopePolicy(CoordinatorProperties props) {
        return new CrawlScopePolicy(
                CrawlScopePolicy.DEFAULT_USER_AGENT,
                CrawlScopePolicy.DEFAULT_AGENT_TOKEN,
                new HashSet<>(props.allowedDomains()),
                props.maxDepth(),
                props.defaultMaxPagesPerDomain(),
                5,
                5 * 1024 * 1024L,
                Duration.ofSeconds(3),
                Duration.ofSeconds(10),
                props.defaultHostDelay(),
                Duration.ofHours(6),
                false
        );
    }

    @Bean
    public RetryPolicy retryPolicy(CoordinatorProperties props) {
        return new RetryPolicy(props.maxRetries(), Duration.ofSeconds(5), Duration.ofMinutes(30));
    }
}
