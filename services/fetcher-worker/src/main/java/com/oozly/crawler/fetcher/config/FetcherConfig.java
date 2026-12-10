package com.oozly.crawler.fetcher.config;

import com.oozly.contracts.identity.ShardRouter;
import com.oozly.crawler.core.fetch.HttpClient5Transport;
import com.oozly.crawler.core.fetch.HttpTransport;
import com.oozly.crawler.core.fetch.RedirectingFetchExecutor;
import com.oozly.crawler.core.fetch.RobotsPolicyProvider;
import com.oozly.crawler.core.policy.CrawlScopePolicy;
import com.oozly.crawler.core.policy.RetryPolicy;
import com.oozly.crawler.core.security.DnsResolverPort;
import com.oozly.crawler.core.security.PinningDnsResolver;
import com.oozly.crawler.core.security.SsrfAddressValidator;
import com.oozly.crawler.fetcher.FetcherProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;

@Configuration
public class FetcherConfig {

    @Bean
    public Clock fetcherClock() {
        return Clock.systemUTC();
    }

    @Bean
    public CrawlScopePolicy crawlScopePolicy(FetcherProperties props) {
        return new CrawlScopePolicy(
                props.userAgent(),
                props.userAgentProductToken(),
                new HashSet<>(props.allowedDomains()),
                props.maxDepth(),
                props.maxPagesPerDomain(),
                props.maxRedirects(),
                props.maxResponseBytes(),
                props.connectTimeout(),
                props.socketTimeout(),
                props.defaultHostDelay(),
                props.robotsCacheTtl(),
                props.allowLoopbackForTest()
        );
    }

    @Bean
    public RetryPolicy retryPolicy(FetcherProperties props) {
        return new RetryPolicy(props.maxRetries(), Duration.ofSeconds(5), Duration.ofMinutes(30));
    }

    @Bean
    public SsrfAddressValidator ssrfAddressValidator(CrawlScopePolicy scopePolicy) {
        return new SsrfAddressValidator(scopePolicy.allowLoopbackForTest());
    }

    @Bean
    public DnsResolverPort dnsResolverPort() {
        return DnsResolverPort.systemDns();
    }

    @Bean
    public PinningDnsResolver pinningDnsResolver(DnsResolverPort dnsResolverPort, SsrfAddressValidator validator) {
        return new PinningDnsResolver(dnsResolverPort, validator);
    }

    @Bean(destroyMethod = "close")
    public HttpClient5Transport httpTransport(PinningDnsResolver pinningDnsResolver, CrawlScopePolicy scopePolicy) {
        return new HttpClient5Transport(pinningDnsResolver, scopePolicy);
    }

    @Bean
    public RedirectingFetchExecutor redirectingFetchExecutor(
            HttpTransport httpTransport,
            PinningDnsResolver pinningDnsResolver,
            SsrfAddressValidator ssrfValidator,
            RobotsPolicyProvider robotsPolicyProvider,
            CrawlScopePolicy scopePolicy,
            RetryPolicy retryPolicy,
            Clock fetcherClock
    ) {
        return new RedirectingFetchExecutor(
                httpTransport,
                pinningDnsResolver,
                ssrfValidator,
                robotsPolicyProvider,
                scopePolicy,
                retryPolicy,
                fetcherClock
        );
    }

    @Bean
    public ShardRouter shardRouter(FetcherProperties props) {
        return new ShardRouter(props.logicalShards());
    }

    @Bean
    public RestClient coordinatorRestClient(FetcherProperties props) {
        return RestClient.builder().baseUrl(props.coordinatorBaseUrl()).build();
    }
}
