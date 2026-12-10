package com.oozly.crawler.fetcher.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.CrawlFetchOutcomeEvent;
import com.oozly.contracts.events.CrawlLinksDiscoveredEvent;
import com.oozly.contracts.events.CrawlUrlScheduledEvent;
import com.oozly.contracts.events.EventEnvelope;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.contracts.events.PageFetchedEvent;
import com.oozly.contracts.identity.DocIdGenerator;
import com.oozly.contracts.identity.ShardRouter;
import com.oozly.crawler.core.fetch.FetchOutcome;
import com.oozly.crawler.core.fetch.FetchRequest;
import com.oozly.crawler.core.fetch.RedirectingFetchExecutor;
import com.oozly.crawler.core.fetch.RobotsPolicyProvider;
import com.oozly.crawler.core.robots.RobotsPolicy;
import com.oozly.crawler.fetcher.politeness.HostConcurrencyCoordinator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class FetcherPipelineService {

    private static final Logger log = LoggerFactory.getLogger(FetcherPipelineService.class);

    private final RedirectingFetchExecutor fetchExecutor;
    private final RobotsPolicyProvider robotsProvider;
    private final HostConcurrencyCoordinator concurrencyCoordinator;
    private final LeaseHeartbeatClient heartbeatClient;
    private final ShardRouter shardRouter;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public FetcherPipelineService(
            RedirectingFetchExecutor fetchExecutor,
            RobotsPolicyProvider robotsProvider,
            HostConcurrencyCoordinator concurrencyCoordinator,
            LeaseHeartbeatClient heartbeatClient,
            ShardRouter shardRouter,
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.fetchExecutor = fetchExecutor;
        this.robotsProvider = robotsProvider;
        this.concurrencyCoordinator = concurrencyCoordinator;
        this.heartbeatClient = heartbeatClient;
        this.shardRouter = shardRouter;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public void processScheduledUrl(CrawlUrlScheduledEvent scheduled) {
        Instant now = clock.instant();
        URI uri = URI.create(scheduled.canonicalUrl());
        Duration hostDelay = resolveCrawlDelay(uri, now);

        HostConcurrencyCoordinator.HostPermit permit = concurrencyCoordinator.tryAcquire(scheduled.domain(), hostDelay);
        if (permit == null) {
            emitOutcome(scheduled, new FetchOutcome(
                    FetchOutcome.Status.DEFERRED,
                    scheduled.canonicalUrl(),
                    scheduled.canonicalUrl(),
                    scheduled.canonicalUrl(),
                    List.of(),
                    0,
                    null,
                    null,
                    "",
                    0L,
                    null,
                    null,
                    now.plusSeconds(2),
                    "Host concurrency saturated for " + scheduled.domain(),
                    List.of()
            ), null, now);
            return;
        }

        try (permit; AutoCloseable ignoredHeartbeat = heartbeatClient.startHeartbeat(scheduled.leaseToken())) {
            FetchOutcome outcome = fetchExecutor.fetch(new FetchRequest(
                    scheduled.canonicalUrl(),
                    scheduled.depth(),
                    scheduled.retryCount(),
                    scheduled.lastEtag(),
                    scheduled.lastModified()
            ));

            String rawHtmlSha256 = null;
            if (outcome.status() == FetchOutcome.Status.FETCHED) {
                rawHtmlSha256 = DocIdGenerator.sha256Hex(outcome.rawHtml());
                emitPageFetched(scheduled, outcome, rawHtmlSha256, now);
                emitDiscoveredLinks(scheduled, outcome, now);
            }

            emitOutcome(scheduled, outcome, rawHtmlSha256, now);
        } catch (Exception ex) {
            log.warn("Unexpected error processing scheduled URL {}: {}", scheduled.canonicalUrl(), ex.getMessage());
            emitOutcome(scheduled, new FetchOutcome(
                    FetchOutcome.Status.DEFERRED,
                    scheduled.canonicalUrl(),
                    scheduled.canonicalUrl(),
                    scheduled.canonicalUrl(),
                    List.of(),
                    0,
                    null,
                    null,
                    "",
                    0L,
                    null,
                    null,
                    now.plusSeconds(10),
                    "Worker error: " + ex.getMessage(),
                    List.of()
            ), null, now);
        }
    }

    private Duration resolveCrawlDelay(URI uri, Instant now) {
        try {
            Optional<RobotsPolicy> policy = robotsProvider.policyForHost(
                    uri.getScheme(), uri.getHost(), uri.getPort(), now);
            return policy.flatMap(RobotsPolicy::crawlDelay).orElse(null);
        } catch (Exception ex) {
            return null;
        }
    }

    private void emitPageFetched(
            CrawlUrlScheduledEvent scheduled,
            FetchOutcome outcome,
            String rawHtmlSha256,
            Instant now
    ) throws Exception {
        String canonicalUrl = outcome.canonicalUrl();
        String docId = DocIdGenerator.fromCanonicalUrl(canonicalUrl);
        int shardId = shardRouter.shardFor(docId);

        PageFetchedEvent pageEvent = new PageFetchedEvent(
                UUID.randomUUID().toString(),
                docId,
                shardId,
                outcome.requestedUrl(),
                canonicalUrl,
                outcome.finalUrl(),
                outcome.redirectChain(),
                outcome.httpStatus(),
                outcome.contentType(),
                outcome.charset(),
                outcome.rawHtml(),
                rawHtmlSha256,
                outcome.rawBytes(),
                outcome.etag(),
                outcome.lastModified(),
                scheduled.depth(),
                now,
                scheduled.traceId()
        );

        EventEnvelope<PageFetchedEvent> envelope = EventEnvelope.create(
                "PageFetchedEvent", 1, String.valueOf(shardId), scheduled.traceId(), pageEvent);
        kafkaTemplate.send(KafkaTopics.DOC_PAGE_FETCHED, String.valueOf(shardId), objectMapper.writeValueAsString(envelope));
    }

    private void emitDiscoveredLinks(
            CrawlUrlScheduledEvent scheduled,
            FetchOutcome outcome,
            Instant now
    ) throws Exception {
        if (outcome.extractedLinks().isEmpty()) {
            return;
        }
        List<CrawlLinksDiscoveredEvent.DiscoveredLink> links = outcome.extractedLinks().stream()
                .map(anchor -> new CrawlLinksDiscoveredEvent.DiscoveredLink(
                        anchor.canonicalUrl(),
                        DocIdGenerator.fromCanonicalUrl(anchor.canonicalUrl()),
                        anchor.anchorText(),
                        anchor.rel()
                ))
                .toList();

        CrawlLinksDiscoveredEvent event = new CrawlLinksDiscoveredEvent(
                UUID.randomUUID().toString(),
                scheduled.urlHash(),
                outcome.canonicalUrl(),
                scheduled.depth(),
                links,
                now,
                scheduled.traceId()
        );
        EventEnvelope<CrawlLinksDiscoveredEvent> envelope = EventEnvelope.create(
                "CrawlLinksDiscoveredEvent", 1, scheduled.urlHash(), scheduled.traceId(), event);
        kafkaTemplate.send(KafkaTopics.CRAWL_LINKS_DISCOVERED, scheduled.urlHash(), objectMapper.writeValueAsString(envelope));
    }

    private void emitOutcome(
            CrawlUrlScheduledEvent scheduled,
            FetchOutcome outcome,
            String rawHtmlSha256,
            Instant now
    ) {
        CrawlFetchOutcomeEvent.OutcomeStatus mapped = switch (outcome.status()) {
            case FETCHED -> CrawlFetchOutcomeEvent.OutcomeStatus.FETCHED;
            case NOT_MODIFIED -> CrawlFetchOutcomeEvent.OutcomeStatus.NOT_MODIFIED;
            case DEFERRED -> CrawlFetchOutcomeEvent.OutcomeStatus.DEFERRED;
            case BLOCKED -> CrawlFetchOutcomeEvent.OutcomeStatus.BLOCKED;
            case FAILED -> CrawlFetchOutcomeEvent.OutcomeStatus.FAILED;
        };

        CrawlFetchOutcomeEvent outcomeEvent = new CrawlFetchOutcomeEvent(
                UUID.randomUUID().toString(),
                scheduled.urlHash(),
                outcome.canonicalUrl(),
                scheduled.domain(),
                scheduled.leaseToken(),
                mapped,
                outcome.httpStatus(),
                outcome.etag(),
                outcome.lastModified(),
                rawHtmlSha256,
                outcome.nextRetryAt(),
                outcome.failureReason(),
                now,
                scheduled.traceId()
        );

        try {
            EventEnvelope<CrawlFetchOutcomeEvent> envelope = EventEnvelope.create(
                    "CrawlFetchOutcomeEvent", 1, scheduled.urlHash(), scheduled.traceId(), outcomeEvent);
            kafkaTemplate.send(KafkaTopics.CRAWL_FETCH_OUTCOME, scheduled.urlHash(), objectMapper.writeValueAsString(envelope));
        } catch (Exception ex) {
            log.error("Failed to publish fetch outcome for {}: {}", scheduled.canonicalUrl(), ex.getMessage());
        }
    }
}
