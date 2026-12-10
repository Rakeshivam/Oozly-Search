package com.oozly.shard.config;

import com.oozly.core.analysis.StandardAnalyzer;
import com.oozly.core.analysis.TextAnalyzer;
import com.oozly.infra.minio.MinioObjectHelper;
import com.oozly.shard.ShardNodeProperties;
import io.minio.MinioClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.time.Clock;

@Configuration
public class ShardNodeConfig {

    @Bean
    public Clock shardClock() {
        return Clock.systemUTC();
    }

    @Bean
    public TextAnalyzer shardAnalyzer() {
        return StandardAnalyzer.defaultAnalyzer();
    }

    @Bean
    public MinioClient shardMinioClient(ShardNodeProperties props) {
        return MinioClient.builder()
                .endpoint(props.minioEndpoint())
                .credentials(props.minioAccessKey(), props.minioSecretKey())
                .build();
    }

    @Bean
    public MinioObjectHelper shardBucketHelper(MinioClient minioClient, ShardNodeProperties props) {
        return new MinioObjectHelper(minioClient, props.indexBucket());
    }

    @Bean
    public RestClient indexManagerClient(ShardNodeProperties props) {
        return RestClient.builder().baseUrl(props.indexManagerBaseUrl()).build();
    }
}
