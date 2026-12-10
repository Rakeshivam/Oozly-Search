package com.oozly.indexmgr.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.indexmgr.IndexManagerProperties;
import com.oozly.infra.jdbc.OutboxInboxJdbcHelper;
import com.oozly.infra.kafka.KafkaConsumerLagMonitor;
import com.oozly.infra.kafka.KafkaRetryRouter;
import com.oozly.infra.minio.MinioObjectHelper;
import io.micrometer.core.instrument.MeterRegistry;
import io.minio.MinioClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.util.List;

@Configuration
public class IndexManagerConfig {

    @Bean
    public Clock indexManagerClock() {
        return Clock.systemUTC();
    }

    @Bean
    public OutboxInboxJdbcHelper indexMgrOutboxInbox(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        return new OutboxInboxJdbcHelper("indexmgr", jdbc, objectMapper);
    }

    @Bean
    public KafkaRetryRouter indexMgrRetryRouter(KafkaTemplate<String, String> kafkaTemplate, Clock clock) {
        return new KafkaRetryRouter(kafkaTemplate, 2,
                List.of(java.time.Duration.ofMillis(250), java.time.Duration.ofSeconds(1)), clock);
    }

    @Bean
    public KafkaConsumerLagMonitor indexMgrLagMonitor(KafkaAdmin kafkaAdmin, MeterRegistry meterRegistry) {
        return new KafkaConsumerLagMonitor(kafkaAdmin, meterRegistry, List.of("index-manager-cg"));
    }

    @Bean
    public MinioClient indexMgrMinioClient(IndexManagerProperties props) {
        return MinioClient.builder()
                .endpoint(props.minioEndpoint())
                .credentials(props.minioAccessKey(), props.minioSecretKey())
                .build();
    }

    @Bean
    public MinioObjectHelper indexMgrBucketHelper(MinioClient minioClient, IndexManagerProperties props) {
        return new MinioObjectHelper(minioClient, props.indexBucket());
    }

    @Bean
    public RestClient replicaProbeRestClient() {
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(1500);
        rf.setReadTimeout(2000);
        return RestClient.builder().requestFactory(rf).build();
    }
}
