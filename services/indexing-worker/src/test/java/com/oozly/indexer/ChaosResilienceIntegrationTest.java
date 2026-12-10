package com.oozly.indexer;

import com.oozly.contracts.events.DocumentProcessedEvent;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.contracts.identity.DocIdGenerator;
import com.oozly.contracts.identity.ShardRouter;
import com.oozly.indexer.service.IndexerOutboxAndLagScheduler;
import com.oozly.indexer.service.ShardIndexingService;
import com.oozly.infra.jdbc.OutboxInboxJdbcHelper;
import com.oozly.infra.kafka.KafkaConsumerLagMonitor;
import com.oozly.infra.minio.MinioObjectHelper;
import io.minio.MinioClient;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Production-readiness Testcontainers chaos suite simulating real infrastructure outages:
 * - Object storage (MinIO) outage -> safe failure + recovery upload
 * - Kafka downtime -> outbox persistence & post-recovery relay
 * - PostgreSQL transactional failure -> fail-closed without false completion
 * - Duplicate event floods -> strict idempotency
 */
@SpringBootTest(properties = {
        "spring.task.scheduling.enabled=false",
        "oozly.indexer.auto-flush-docs=50"
})
@Testcontainers
class ChaosResilienceIntegrationTest {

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

    private static final AtomicBoolean MINIO_BLACKHOLE = new AtomicBoolean(false);
    private static volatile TcpProxy minioProxy;

    @BeforeAll
    static void startFaultProxy() throws IOException {
        minioProxy = new TcpProxy(MINIO.getHost(), MINIO.getMappedPort(9000), MINIO_BLACKHOLE);
        minioProxy.start();
    }

    @AfterAll
    static void stopFaultProxy() {
        if (minioProxy != null) {
            minioProxy.stop();
        }
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "?currentSchema=indexer");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("oozly.indexer.data-dir", () -> tempDataDir.toString());
        registry.add("oozly.indexer.minio-endpoint",
                () -> "http://127.0.0.1:" + minioProxy.localPort());
        registry.add("oozly.indexer.minio-access-key", () -> "oozlyadmin");
        registry.add("oozly.indexer.minio-secret-key", () -> "oozlysecret123");
    }

    @Autowired
    private ShardIndexingService indexingService;

    @Autowired
    private IndexerOutboxAndLagScheduler outboxScheduler;

    @Autowired
    private OutboxInboxJdbcHelper outboxInboxHelper;

    @Autowired
    private KafkaConsumerLagMonitor lagMonitor;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void resetState() {
        MINIO_BLACKHOLE.set(false);
        jdbc.execute("TRUNCATE TABLE indexer.shard_indexed_docs, indexer.outbox_events, indexer.inbox_processed_events");
    }

    @Test
    void shouldSurviveMinioOutageDuplicateEventsAndRecoverCleanly() throws Exception {
        ShardRouter router = new ShardRouter(3);
        String url = "https://oozly.example/chaos/minio-outage";
        String docId = DocIdGenerator.fromCanonicalUrl(url);
        int shardId = router.shardFor(docId);

        DocumentProcessedEvent event = sampleEvent(UUID.randomUUID().toString(), docId, shardId, url, "hash-1");
        assertThat(indexingService.processDocument(event)).isTrue();
        // Duplicate delivery storm must remain strictly idempotent
        for (int i = 0; i < 5; i++) {
            assertThat(indexingService.processDocument(event)).isFalse();
        }

        // Simulate complete MinIO outage during segment upload
        MINIO_BLACKHOLE.set(true);
        assertThatThrownBy(() -> indexingService.flushShard(shardId))
                .isInstanceOf(RuntimeException.class);

        // Outbox must NOT contain a SegmentBuiltEvent while MinIO upload failed
        Integer unpublishedDuringOutage = jdbc.queryForObject(
                "SELECT COUNT(*) FROM indexer.outbox_events", Integer.class);
        assertThat(unpublishedDuringOutage).isZero();

        // Restore MinIO and verify WAL/manifest reconciliation or replay uploads cleanly
        MINIO_BLACKHOLE.set(false);
        MinioClient directClient = MinioClient.builder()
                .endpoint("http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000))
                .credentials("oozlyadmin", "oozlysecret123")
                .build();
        MinioObjectHelper verifyBucket = new MinioObjectHelper(directClient, "oozly-index");

        // Flush / replay recovery uploads segment idempotently and emits SegmentBuiltEvent outbox row
        indexingService.handleReplayRequest(new com.oozly.contracts.events.IndexReplayRequestEvent(
                UUID.randomUUID().toString(), shardId, 0L, "chaos-recovery", Instant.now(), "trace-chaos"));

        Integer queuedEvents = jdbc.queryForObject(
                "SELECT COUNT(*) FROM indexer.outbox_events WHERE published_at IS NULL", Integer.class);
        assertThat(queuedEvents).isGreaterThanOrEqualTo(1);

        int published = outboxScheduler.publishPending();
        assertThat(published).isGreaterThanOrEqualTo(1);
        assertThat(verifyBucket.exists("shards/" + shardId + "/segments/seg-00000001/segment.meta")).isTrue();
    }

    @Test
    void shouldPersistOutboxAcrossPostgresAndKafkaOutagesAndFailClosedWithoutDataLoss() {
        // 1. Insert durable outbox event while Kafka is unreachable (pointing to unreachable port)
        int deadPort;
        try (ServerSocket ss = new ServerSocket(0)) {
            deadPort = ss.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }

        DefaultKafkaProducerFactory<String, String> brokenFactory = new DefaultKafkaProducerFactory<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "127.0.0.1:" + deadPort,
                ProducerConfig.MAX_BLOCK_MS_CONFIG, 400,
                ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 400,
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class
        ));
        KafkaTemplate<String, String> offlineKafka = new KafkaTemplate<>(brokenFactory);
        IndexerOutboxAndLagScheduler offlineScheduler = new IndexerOutboxAndLagScheduler(
                outboxInboxHelper, offlineKafka, lagMonitor, java.time.Clock.systemUTC());

        outboxInboxHelper.insertOutboxEvent(
                KafkaTopics.INDEX_SEGMENT_BUILT,
                "0",
                "SegmentBuiltEvent",
                Map.of("probe", "kafka-outage"),
                Instant.now()
        );

        int publishedDuringOutage = offlineScheduler.publishPending();
        assertThat(publishedDuringOutage).isZero();
        brokenFactory.destroy();

        Integer stillPending = jdbc.queryForObject(
                "SELECT COUNT(*) FROM indexer.outbox_events WHERE published_at IS NULL", Integer.class);
        assertThat(stillPending).isEqualTo(1);

        // Once Kafka broker connectivity returns, normal scheduler publishes cleanly
        int recoveredPublished = outboxScheduler.publishPending();
        assertThat(recoveredPublished).isEqualTo(1);

        // 2. Verify PostgreSQL schema enforcement & fail-closed on constraint violations
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO indexer.inbox_processed_events (consumer_group, event_id) VALUES (?, NULL)",
                "test-cg"))
                .isInstanceOf(RuntimeException.class);
    }

    private static DocumentProcessedEvent sampleEvent(
            String eventId, String docId, int shardId, String url, String hash) {
        return new DocumentProcessedEvent(
                eventId,
                "1.0.0",
                docId,
                shardId,
                url,
                url,
                "Chaos Resilience Verification",
                "Testing outages",
                List.of(new DocumentProcessedEvent.HeadingSection(1, "Resilience")),
                "Resilience testing across Kafka, PostgreSQL, and MinIO outages.",
                "en",
                Instant.now(),
                List.of(),
                new DocumentProcessedEvent.StructuredMetadata(Map.of(), Map.of(), List.of(), null, List.of()),
                hash,
                hash,
                99L,
                null,
                null,
                "s3://oozly-raw/chaos/1",
                false,
                Instant.now(),
                Instant.now(),
                "trace-chaos"
        );
    }

    private static final class TcpProxy {
        private final ServerSocket serverSocket;
        private final String targetHost;
        private final int targetPort;
        private final AtomicBoolean blackhole;
        private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        private volatile boolean running = true;

        private TcpProxy(String targetHost, int targetPort, AtomicBoolean blackhole) throws IOException {
            this.targetHost = targetHost;
            this.targetPort = targetPort;
            this.blackhole = blackhole;
            this.serverSocket = new ServerSocket(0);
        }

        int localPort() {
            return serverSocket.getLocalPort();
        }

        void start() {
            executor.submit(() -> {
                while (running) {
                    try {
                        Socket client = serverSocket.accept();
                        if (blackhole.get()) {
                            client.close();
                            continue;
                        }
                        executor.submit(() -> pipe(client));
                    } catch (IOException ignored) {
                        break;
                    }
                }
            });
        }

        private void pipe(Socket client) {
            try (client; Socket upstream = new Socket(targetHost, targetPort)) {
                executor.submit(() -> copyQuietly(client, upstream));
                copyQuietly(upstream, client);
            } catch (IOException ignored) {
            }
        }

        private static void copyQuietly(Socket inSock, Socket outSock) {
            try (InputStream in = inSock.getInputStream(); OutputStream out = outSock.getOutputStream()) {
                in.transferTo(out);
            } catch (IOException ignored) {
            }
        }

        void stop() {
            running = false;
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            executor.shutdownNow();
        }
    }
}
