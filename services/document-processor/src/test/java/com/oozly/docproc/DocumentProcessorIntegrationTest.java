package com.oozly.docproc;

import com.oozly.contracts.events.DocumentProcessedEvent;
import com.oozly.contracts.events.PageFetchedEvent;
import com.oozly.contracts.identity.DocIdGenerator;
import com.oozly.contracts.identity.ShardRouter;
import com.oozly.docproc.service.DocProcOutboxRelay;
import com.oozly.docproc.service.DocumentProcessingService;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.task.scheduling.enabled=false"
})
@Testcontainers
class DocumentProcessorIntegrationTest {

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
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "?currentSchema=docproc");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("oozly.docproc.minio-endpoint",
                () -> "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000));
        registry.add("oozly.docproc.minio-access-key", () -> "oozlyadmin");
        registry.add("oozly.docproc.minio-secret-key", () -> "oozlysecret123");
    }

    @Autowired
    private DocumentProcessingService processingService;

    @Autowired
    private DocProcOutboxRelay outboxRelay;

    @Autowired
    private MinioClient minioClient;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.execute("TRUNCATE TABLE docproc.document_metadata, docproc.outbox_events, docproc.inbox_processed_events");
    }

    @Test
    void shouldArchiveRawHtmlToMinioPersistMetadataDeduplicateEventsAndDetectNearDuplicates() throws Exception {
        String urlA = "https://mirror1.example.org/notes";
        String docIdA = DocIdGenerator.fromCanonicalUrl(urlA);
        String htmlA = """
                <!DOCTYPE html>
                <html lang="en">
                <head><title>Oozly Search Crawler Release</title></head>
                <body>
                  <nav><a href="/home">Nav A</a></nav>
                  <main>
                    <article>
                      <h1>Oozly Search Crawler Release</h1>
                      <p>Oozly Search completed the distributed web crawler milestone using PostgreSQL frontier leases, Apache Kafka event streaming, and Redis host politeness throttling.</p>
                      <p>Workers validate every DNS resolution and redirect hop against private IP ranges and cloud metadata services before establishing outbound TCP connections.</p>
                    </article>
                  </main>
                </body>
                </html>
                """;

        PageFetchedEvent eventA = new PageFetchedEvent(
                UUID.randomUUID().toString(),
                docIdA,
                ShardRouter.defaultRouter().shardFor(docIdA),
                urlA,
                urlA,
                urlA,
                List.of(),
                200,
                "text/html",
                "UTF-8",
                htmlA,
                DocIdGenerator.sha256Hex(htmlA),
                htmlA.getBytes(StandardCharsets.UTF_8).length,
                "\"v1\"",
                null,
                0,
                Instant.now(),
                "trace-a"
        );

        Optional<DocumentProcessedEvent> resultA = processingService.process(eventA);
        assertThat(resultA).isPresent();
        assertThat(resultA.get().pipelineVersion()).isEqualTo("1.0.0");
        assertThat(resultA.get().nearDuplicateOfDocId()).isNull();

        // Duplicate PageFetchedEvent with identical eventId must be idempotently skipped.
        assertThat(processingService.process(eventA)).isEmpty();

        // Verify raw HTML gzipped object exists in MinIO and decompresses cleanly.
        String objectKeyA = resultA.get().rawObjectUri().replace("s3://oozly-raw/", "");
        try (InputStream rawStream = minioClient.getObject(
                GetObjectArgs.builder().bucket("oozly-raw").object(objectKeyA).build());
             GZIPInputStream gz = new GZIPInputStream(rawStream)) {
            String restored = new String(gz.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(restored).isEqualTo(htmlA);
        }

        // Process near-duplicate page B with slightly modified boilerplate and one word changed.
        String urlB = "https://mirror2.example.org/notes";
        String docIdB = DocIdGenerator.fromCanonicalUrl(urlB);
        String htmlB = """
                <!DOCTYPE html>
                <html lang="en">
                <head><title>Oozly Search Crawler Release</title></head>
                <body>
                  <nav><a href="/other">Different Nav B</a></nav>
                  <main>
                    <article>
                      <h1>Oozly Search Crawler Release</h1>
                      <p>Oozly Search completed the distributed web crawler milestone using PostgreSQL frontier leases, Apache Kafka event streaming, and Redis host politeness throttling.</p>
                      <p>Workers validate every DNS resolution and redirect hop against private IP ranges and cloud metadata services before opening outbound TCP connections.</p>
                    </article>
                  </main>
                  <footer>Mirror B</footer>
                </body>
                </html>
                """;

        PageFetchedEvent eventB = new PageFetchedEvent(
                UUID.randomUUID().toString(),
                docIdB,
                ShardRouter.defaultRouter().shardFor(docIdB),
                urlB,
                urlB,
                urlB,
                List.of(),
                200,
                "text/html",
                "UTF-8",
                htmlB,
                DocIdGenerator.sha256Hex(htmlB),
                htmlB.getBytes(StandardCharsets.UTF_8).length,
                null,
                null,
                0,
                Instant.now(),
                "trace-b"
        );

        Optional<DocumentProcessedEvent> resultB = processingService.process(eventB);
        assertThat(resultB).isPresent();
        assertThat(resultB.get().nearDuplicateOfDocId()).isEqualTo(docIdA);
        assertThat(resultB.get().nearDuplicateDistance()).isLessThanOrEqualTo(3);

        // Relay outbox events to Kafka doc.processed cleanly.
        int relayed = outboxRelay.publishPendingEvents();
        assertThat(relayed).isEqualTo(2);
    }
}
