package com.oozly.query.config;

import com.oozly.core.analysis.StandardAnalyzer;
import com.oozly.core.analysis.TextAnalyzer;
import com.oozly.query.QueryCoordinatorProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Clock;

@Configuration
public class QueryCoordinatorConfig {

    @Bean
    public Clock queryClock() {
        return Clock.systemUTC();
    }

    @Bean
    public TextAnalyzer queryAnalyzer() {
        return StandardAnalyzer.defaultAnalyzer();
    }

    @Bean
    @Primary
    public RestClient clusterRestClient(QueryCoordinatorProperties props) {
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout((int) props.shardConnectTimeout().toMillis());
        rf.setReadTimeout((int) props.shardReadTimeout().toMillis());
        return RestClient.builder().requestFactory(rf).build();
    }

    @Bean
    @Qualifier("liveWebRestClient")
    public RestClient liveWebRestClient(QueryCoordinatorProperties props) {
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(1200);
        rf.setReadTimeout((int) Math.max(800L, props.liveDiscoveryTimeout().toMillis()));
        return RestClient.builder()
                .requestFactory(rf)
                .defaultHeader("User-Agent", "OozlySearch/1.0 (+https://oozly.search; distributed web index)")
                .build();
    }
}
