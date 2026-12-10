package com.oozly.indexer.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.identity.ShardRouter;
import com.oozly.indexer.IndexerProperties;
import com.oozly.infra.jdbc.OutboxInboxJdbcHelper;
import com.oozly.infra.kafka.KafkaConsumerLagMonitor;
import com.oozly.infra.kafka.KafkaRetryRouter;
import com.oozly.infra.minio.MinioObjectHelper;
import io.micrometer.core.instrument.MeterRegistry;
import io.minio.MinioClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Clock;
import java.util.List;

@Configuration
public class IndexerConfig {

    @Bean
    public Clock indexerClock() {
        return Clock.systemUTC();
    }

    @Bean
    public ShardRouter shardRouter(IndexerProperties props) {
        return new ShardRouter(props.logicalShards());
    }

    @Bean
    public OutboxInboxJdbcHelper indexerOutboxInbox(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        return new OutboxInboxJdbcHelper("indexer", jdbc, objectMapper);
    }

    @Bean
    public KafkaRetryRouter indexerRetryRouter(KafkaTemplate<String, String> kafkaTemplate, Clock clock) {
        return new KafkaRetryRouter(kafkaTemplate, 2,
                List.of(java.time.Duration.ofMillis(250), java.time.Duration.ofSeconds(1)), clock);
    }

    @Bean
    public KafkaConsumerLagMonitor indexerLagMonitor(KafkaAdmin kafkaAdmin, MeterRegistry meterRegistry) {
        return new KafkaConsumerLagMonitor(kafkaAdmin, meterRegistry, List.of("indexing-worker-cg"));
    }

    @Bean
    public MinioClient indexerMinioClient(IndexerProperties props) {
        return MinioClient.builder()
                .endpoint(props.minioEndpoint())
                .credentials(props.minioAccessKey(), props.minioSecretKey())
                .build();
    }

    @Bean
    public MinioObjectHelper indexBucketHelper(MinioClient minioClient, IndexerProperties props) {
        return new MinioObjectHelper(minioClient, props.indexBucket());
    }
}
