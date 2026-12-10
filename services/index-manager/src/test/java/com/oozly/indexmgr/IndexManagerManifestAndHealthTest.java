package com.oozly.indexmgr;

import com.oozly.contracts.events.IndexGenerationPublishedEvent;
import com.oozly.contracts.events.SegmentBuiltEvent;
import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.indexmgr.service.ManifestCoordinatorService;
import com.oozly.indexmgr.service.ReplicaHealthAndReconciliationService;
import com.oozly.infra.minio.MinioObjectHelper;
import com.sun.net.httpserver.HttpServer;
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

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.task.scheduling.enabled=false"
})
@Testcontainers
class IndexManagerManifestAndHealthTest {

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
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "?currentSchema=indexmgr");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("oozly.indexmgr.minio-endpoint",
                () -> "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000));
        registry.add("oozly.indexmgr.minio-access-key", () -> "oozlyadmin");
        registry.add("oozly.indexmgr.minio-secret-key", () -> "oozlysecret123");
    }

    @Autowired
    private ManifestCoordinatorService manifestService;

    @Autowired
    private ReplicaHealthAndReconciliationService replicaService;

    @Autowired
    private MinioObjectHelper minio;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE TABLE indexmgr.shard_manifests, indexmgr.replica_registry, indexmgr.reconciliation_log, indexmgr.outbox_events, indexmgr.inbox_processed_events");
        jdbc.update("UPDATE indexmgr.shard_current_generation SET current_generation = 0");
    }

    @Test
    void shouldPublishValidManifestAtomicallyAndRejectMissingSegmentBlobs() throws Exception {
        String prefix = "shards/0/segments/seg-00000001";
        SegmentBuiltEvent missingFilesEvent = new SegmentBuiltEvent(
                UUID.randomUUID().toString(), 0, "seg-00000001", 2, prefix,
                List.of("segment.meta", "postings.bin"), 2L, Instant.now(), "t1");

        assertThatThrownBy(() -> manifestService.publishBuiltSegment(missingFilesEvent))
                .isInstanceOf(IllegalStateException.class);

        minio.putUtf8String(prefix + "/segment.meta", "meta", "application/octet-stream");
        minio.putUtf8String(prefix + "/postings.bin", "postings", "application/octet-stream");

        SegmentBuiltEvent validEvent = new SegmentBuiltEvent(
                UUID.randomUUID().toString(), 0, "seg-00000001", 2, prefix,
                List.of("segment.meta", "postings.bin"), 2L, Instant.now(), "t2");

        Optional<IndexGenerationPublishedEvent> published = manifestService.publishBuiltSegment(validEvent);
        assertThat(published).isPresent();
        assertThat(published.get().generation()).isEqualTo(1L);
        assertThat(minio.exists(published.get().manifestMinioKey())).isTrue();
    }

    @Test
    void shouldEvictFailedReplicaOnHealthProbeWhileKeepingHealthyReplica() throws Exception {
        HttpServer replicaA = createHealthServer(1, 1L);
        HttpServer replicaB = createHealthServer(1, 1L);
        replicaA.start();
        replicaB.start();

        try {
            replicaService.registerOrHeartbeat(new DistributedSearchContracts.ReplicaRegistrationRequest(
                    "rep-1a", 1, "http://127.0.0.1:" + replicaA.getAddress().getPort(), 1L));
            replicaService.registerOrHeartbeat(new DistributedSearchContracts.ReplicaRegistrationRequest(
                    "rep-1b", 1, "http://127.0.0.1:" + replicaB.getAddress().getPort(), 1L));

            replicaService.probeAndReconcileReplicas();
            assertThat(replicaService.getHealthyClusterRoutes().healthyReplicasByShard().get(1))
                    .extracting(DistributedSearchContracts.ReplicaEndpointInfo::replicaId)
                    .containsExactlyInAnyOrder("rep-1a", "rep-1b");

            // Fail replica A
            replicaA.stop(0);
            replicaService.probeAndReconcileReplicas();

            assertThat(replicaService.getHealthyClusterRoutes().healthyReplicasByShard().get(1))
                    .extracting(DistributedSearchContracts.ReplicaEndpointInfo::replicaId)
                    .containsExactly("rep-1b");
        } finally {
            replicaA.stop(0);
            replicaB.stop(0);
        }
    }

    private static HttpServer createHealthServer(int shardId, long generation) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/shards/" + shardId + "/health", exchange -> {
            byte[] json = ("{\"shardId\":" + shardId + ",\"loadedGeneration\":" + generation + "}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, json.length);
            exchange.getResponseBody().write(json);
            exchange.close();
        });
        return server;
    }
}
