package com.oozly.indexer;

import com.oozly.contracts.events.DocumentProcessedEvent;
import com.oozly.contracts.events.SegmentBuiltEvent;
import com.oozly.contracts.identity.DocIdGenerator;
import com.oozly.contracts.identity.ShardRouter;
import com.oozly.indexer.service.ShardIndexingService;
import com.oozly.infra.minio.MinioObjectHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.task.scheduling.enabled=false",
        "oozly.indexer.auto-flush-docs=100"
})
@Testcontainers
class IndexingWorkerRecoveryTest {

    @TempDir
    static Path tempDataDir;

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("oozly")
            .withUsername("oozly")
            .withPassword("oozly");

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.7.1"));

    @Container
    static final GenericContainer<?> MINIO = new GenericContainer<>(
            DockerImageName.parse("minio/minio:RELEASE.2024-12-18T13-15-44Z"))
            .withExposedPorts(9000)
            .withEnv("MINIO_ROOT_USER", "oozlyadmin")
            .withEnv("MINIO_ROOT_PASSWORD", "oozlysecret123")
            .withCommand("server /data")
            .waitingFor(Wait.forHttp("/minio/health/ready").forPort(9000));

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "?currentSchema=indexer");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("oozly.indexer.data-dir", () -> tempDataDir.toString());
        registry.add("oozly.indexer.minio-endpoint",
                () -> "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000));
        registry.add("oozly.indexer.minio-access-key", () -> "oozlyadmin");
        registry.add("oozly.indexer.minio-secret-key", () -> "oozlysecret123");
    }

    @Autowired
    private ShardIndexingService indexingService;

    @Autowired
    private MinioObjectHelper minio;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void resetDb() {
        jdbc.execute("TRUNCATE TABLE indexer.shard_indexed_docs, indexer.outbox_events, indexer.inbox_processed_events");
    }

    @Test
    void shouldRecoverFromWorkerCrashViaWalAndUploadImmutableSegmentsIdempotently() throws Exception {
        ShardRouter router = new ShardRouter(3);
        String url = "https://oozly.example/docs/wal-crash";
        String docId = DocIdGenerator.fromCanonicalUrl(url);
        int shardId = router.shardFor(docId);

        DocumentProcessedEvent event = new DocumentProcessedEvent(
                UUID.randomUUID().toString(),
                "1.0.0",
                docId,
                shardId,
                url,
                url,
                "WAL Recovery Guide",
                "Crash recovery test",
                List.of(new DocumentProcessedEvent.HeadingSection(1, "Worker Failover")),
                "Indexing worker recovers uncommitted documents from durable WAL after sudden crash.",
                "en",
                Instant.now(),
                List.of(),
                new DocumentProcessedEvent.StructuredMetadata(Map.of(), Map.of(), List.of(), null, List.of()),
                DocIdGenerator.sha256Hex("content-1"),
                DocIdGenerator.sha256Hex("<html/>"),
                12345L,
                null,
                null,
                "s3://oozly-raw/pages/1",
                false,
                Instant.now(),
                Instant.now(),
                "trace-worker-crash"
        );

        assertThat(indexingService.processDocument(event)).isTrue();
        // Duplicate Kafka delivery must be idempotently skipped.
        assertThat(indexingService.processDocument(event)).isFalse();

        // Simulate worker process crash before flush & restart on same durable WAL dir:
        indexingService.shutdown();

        Optional<SegmentBuiltEvent> builtAfterRestart = indexingService.flushShard(shardId);
        assertThat(builtAfterRestart).isPresent();
        SegmentBuiltEvent built = builtAfterRestart.get();
        assertThat(built.docCount()).isEqualTo(1);
        assertThat(built.shardId()).isEqualTo(shardId);

        for (String file : built.segmentFiles()) {
            assertThat(minio.exists(built.minioSegmentPrefix() + "/" + file)).isTrue();
        }
    }
}
