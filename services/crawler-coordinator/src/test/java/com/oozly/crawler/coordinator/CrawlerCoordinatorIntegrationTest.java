package com.oozly.crawler.coordinator;

import com.oozly.contracts.events.CrawlFetchOutcomeEvent;
import com.oozly.contracts.events.CrawlLinksDiscoveredEvent;
import com.oozly.contracts.events.CrawlUrlScheduledEvent;
import com.oozly.contracts.identity.DocIdGenerator;
import com.oozly.crawler.coordinator.persistence.FrontierRepository;
import com.oozly.crawler.coordinator.service.CoordinatorService;
import com.oozly.crawler.core.policy.RetryPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.task.scheduling.enabled=false",
        "oozly.crawler.default-host-concurrency=2",
        "oozly.crawler.max-depth=1",
        "oozly.crawler.lease-duration=2s",
        "oozly.crawler.default-host-delay=0ms"
})
@Testcontainers
class CrawlerCoordinatorIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("oozly")
            .withUsername("oozly")
            .withPassword("oozly");

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.7.1"));

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "?currentSchema=crawler");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired
    private CoordinatorService coordinatorService;

    @Autowired
    private FrontierRepository frontierRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.execute("TRUNCATE TABLE crawler.crawl_frontier, crawler.crawl_domains, crawler.outbox_events, crawler.inbox_processed_events");
    }

    @Test
    void shouldDeduplicateNormalizedSeedUrls() {
        CoordinatorService.SeedIngestionResult result = coordinatorService.ingestSeeds(List.of(
                "HTTP://Example.COM:80/docs?b=2&a=1#frag",
                "http://example.com/docs?a=1&b=2&utm_source=test",
                "https://example.com/about"
        ), 100);

        assertThat(result.accepted()).isEqualTo(2);
        assertThat(result.duplicates()).isEqualTo(1);
        assertThat(result.rejected()).isZero();
    }

    @Test
    void shouldEnforcePerHostConcurrencyLimitAcrossScheduledBatch() {
        coordinatorService.ingestSeeds(List.of(
                "https://docs.example.org/p1",
                "https://docs.example.org/p2",
                "https://docs.example.org/p3",
                "https://docs.example.org/p4"
        ), 100);

        List<CrawlUrlScheduledEvent> claimed = coordinatorService.scheduleDueBatch();

        assertThat(claimed).hasSize(2);
        assertThat(coordinatorService.frontierStats())
                .containsEntry("LEASED", 2L)
                .containsEntry("PENDING", 2L);
    }

    @Test
    void shouldRecoverExpiredWorkerLeaseAndRejectStaleOutcome() {
        coordinatorService.ingestSeeds(List.of("https://recover.example.org/page"), 100);
        Instant t0 = Instant.parse("2026-12-10T12:00:00Z");

        List<CrawlUrlScheduledEvent> firstLease = frontierRepository.claimDueUrls(
                10, "worker-dead", java.time.Duration.ofSeconds(5), t0);
        assertThat(firstLease).hasSize(1);
        String deadToken = firstLease.get(0).leaseToken();
        String urlHash = firstLease.get(0).urlHash();

        // Heartbeat before expiry extends lease cleanly.
        assertThat(frontierRepository.extendLease(deadToken, java.time.Duration.ofSeconds(5), t0.plusSeconds(3))).isTrue();

        // Worker crashes -> after extended expiry (t0 + 9s), reaper recovers URL back to PENDING.
        int reclaimed = frontierRepository.reclaimExpiredLeases(
                new RetryPolicy(3, java.time.Duration.ofSeconds(1), java.time.Duration.ofSeconds(10)),
                t0.plusSeconds(9));
        assertThat(reclaimed).isEqualTo(1);
        assertThat(coordinatorService.frontierStats()).containsEntry("PENDING", 1L);

        // Stale outcome with dead worker's token must be ignored.
        boolean appliedStale = frontierRepository.applyFetchOutcome(new CrawlFetchOutcomeEvent(
                UUID.randomUUID().toString(), urlHash, "https://recover.example.org/page",
                "recover.example.org", deadToken, CrawlFetchOutcomeEvent.OutcomeStatus.FETCHED,
                200, null, null, null, null, null, t0.plusSeconds(10), "t1"
        ), java.time.Duration.ofHours(1), t0.plusSeconds(10));
        assertThat(appliedStale).isFalse();

        // Healthy worker claims after retry backoff and succeeds.
        List<CrawlUrlScheduledEvent> secondLease = frontierRepository.claimDueUrls(
                10, "worker-healthy", java.time.Duration.ofSeconds(10), t0.plusSeconds(12));
        assertThat(secondLease).hasSize(1);

        boolean appliedHealthy = frontierRepository.applyFetchOutcome(new CrawlFetchOutcomeEvent(
                UUID.randomUUID().toString(), urlHash, "https://recover.example.org/page",
                "recover.example.org", secondLease.get(0).leaseToken(),
                CrawlFetchOutcomeEvent.OutcomeStatus.FETCHED,
                200, "\"e1\"", null, "abc", null, null, t0.plusSeconds(13), "t2"
        ), java.time.Duration.ofHours(1), t0.plusSeconds(13));
        assertThat(appliedHealthy).isTrue();
        assertThat(coordinatorService.frontierStats()).containsEntry("FETCHED", 1L);
    }

    @Test
    void shouldEnforceIdempotentLinkIngestionAndDepthLimit() {
        String eventId = UUID.randomUUID().toString();
        String childUrl = "https://links.example.org/child";
        CrawlLinksDiscoveredEvent eventDepth0 = new CrawlLinksDiscoveredEvent(
                eventId,
                DocIdGenerator.fromCanonicalUrl("https://links.example.org/"),
                "https://links.example.org/",
                0,
                List.of(new CrawlLinksDiscoveredEvent.DiscoveredLink(
                        childUrl, DocIdGenerator.fromCanonicalUrl(childUrl), "Child", "")),
                Instant.now(),
                "trace-1"
        );

        assertThat(coordinatorService.recordDiscoveredLinks("cg-test", eventDepth0)).isEqualTo(1);
        // Re-delivery of exact same eventId is idempotently ignored.
        assertThat(coordinatorService.recordDiscoveredLinks("cg-test", eventDepth0)).isZero();

        // Depth 1 -> next depth 2 exceeds maxDepth=1, so ignored.
        String tooDeepUrl = "https://links.example.org/too-deep";
        CrawlLinksDiscoveredEvent eventDepth1 = new CrawlLinksDiscoveredEvent(
                UUID.randomUUID().toString(),
                DocIdGenerator.fromCanonicalUrl(childUrl),
                childUrl,
                1,
                List.of(new CrawlLinksDiscoveredEvent.DiscoveredLink(
                        tooDeepUrl, DocIdGenerator.fromCanonicalUrl(tooDeepUrl), "Deep", "")),
                Instant.now(),
                "trace-2"
        );
        assertThat(coordinatorService.recordDiscoveredLinks("cg-test", eventDepth1)).isZero();
    }
}
