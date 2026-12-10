package com.oozly.query.config;

import com.oozly.core.analysis.StandardAnalyzer;
import com.oozly.core.analysis.TextAnalyzer;
import com.oozly.query.QueryCoordinatorProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class QueryCoordinatorConfig {

    @Bean
    public TextAnalyzer queryAnalyzer() {
        return StandardAnalyzer.defaultAnalyzer();
    }

    @Bean
    public RestClient clusterRestClient(QueryCoordinatorProperties props) {
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout((int) props.shardConnectTimeout().toMillis());
        rf.setReadTimeout((int) props.shardReadTimeout().toMillis());
        return RestClient.builder().requestFactory(rf).build();
    }
}
