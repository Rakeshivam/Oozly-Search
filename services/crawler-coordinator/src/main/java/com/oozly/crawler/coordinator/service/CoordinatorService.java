package com.oozly.crawler.coordinator.service;

import com.oozly.contracts.events.CrawlFetchOutcomeEvent;
import com.oozly.contracts.events.CrawlLinksDiscoveredEvent;
import com.oozly.contracts.events.CrawlUrlScheduledEvent;
import com.oozly.contracts.identity.DocIdGenerator;
import com.oozly.crawler.coordinator.CoordinatorProperties;
import com.oozly.crawler.coordinator.persistence.FrontierRepository;
import com.oozly.crawler.core.policy.CrawlScopePolicy;
import com.oozly.crawler.core.policy.RetryPolicy;
import com.oozly.crawler.core.security.SsrfAddressValidator;
import com.oozly.crawler.core.url.UrlNormalizer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Service
public class CoordinatorService {

    private final FrontierRepository repository;
    private final CrawlScopePolicy scopePolicy;
    private final RetryPolicy retryPolicy;
    private final CoordinatorProperties properties;
    private final SsrfAddressValidator ssrfValidator = new SsrfAddressValidator(false);
    private final Clock clock;

    public CoordinatorService(
            FrontierRepository repository,
            CrawlScopePolicy scopePolicy,
            RetryPolicy retryPolicy,
            CoordinatorProperties properties,
            Clock clock
    ) {
        this.repository = repository;
        this.scopePolicy = scopePolicy;
        this.retryPolicy = retryPolicy;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public SeedIngestionResult ingestSeeds(List<String> rawUrls, int priority) {
        Instant now = clock.instant();
        int accepted = 0;
        int duplicates = 0;
        int rejected = 0;

        for (String rawUrl : rawUrls) {
            var normalizedOpt = UrlNormalizer.normalize(rawUrl);
            if (normalizedOpt.isEmpty()) {
                rejected++;
                continue;
            }
            String canonicalUrl = normalizedOpt.get();
            String host = URI.create(canonicalUrl).getHost();
            if (!scopePolicy.isHostPermitted(host)) {
                rejected++;
                continue;
            }
            try {
                ssrfValidator.validateHostname(host);
            } catch (RuntimeException ex) {
                rejected++;
                continue;
            }

            repository.upsertDomainIfAbsent(
                    host,
                    properties.defaultHostConcurrency(),
                    properties.defaultHostDelay().toMillis(),
                    properties.defaultMaxPagesPerDomain()
            );

            String urlHash = DocIdGenerator.fromCanonicalUrl(canonicalUrl);
            boolean inserted = repository.enqueueUrlIfAbsent(urlHash, canonicalUrl, host, 0, priority, now);
            if (inserted) {
                accepted++;
            } else {
                duplicates++;
            }
        }
        return new SeedIngestionResult(accepted, duplicates, rejected);
    }

    @Transactional
    public int recordDiscoveredLinks(String consumerGroup, CrawlLinksDiscoveredEvent event) {
        Instant now = clock.instant();
        if (!repository.markInboxProcessed(consumerGroup, event.eventId(), now)) {
            return 0;
        }
        int nextDepth = event.sourceDepth() + 1;
        if (nextDepth > scopePolicy.maxDepth()) {
            return 0;
        }
        int enqueued = 0;
        for (CrawlLinksDiscoveredEvent.DiscoveredLink link : event.links()) {
            if (link.rel() != null && link.rel().contains("nofollow")) {
                continue;
            }
            var normalizedOpt = UrlNormalizer.normalize(link.targetCanonicalUrl());
            if (normalizedOpt.isEmpty()) {
                continue;
            }
            String canonicalUrl = normalizedOpt.get();
            String host = URI.create(canonicalUrl).getHost();
            if (!scopePolicy.isHostPermitted(host)) {
                continue;
            }
            try {
                ssrfValidator.validateHostname(host);
            } catch (RuntimeException ex) {
                continue;
            }
            repository.upsertDomainIfAbsent(
                    host,
                    properties.defaultHostConcurrency(),
                    properties.defaultHostDelay().toMillis(),
                    properties.defaultMaxPagesPerDomain()
            );
            if (repository.countEligibleCapacityForDomain(host) <= 0) {
                continue;
            }
            String urlHash = DocIdGenerator.fromCanonicalUrl(canonicalUrl);
            if (repository.enqueueUrlIfAbsent(urlHash, canonicalUrl, host, nextDepth, 50, now)) {
                enqueued++;
            }
        }
        return enqueued;
    }

    @Transactional
    public boolean handleFetchOutcome(String consumerGroup, CrawlFetchOutcomeEvent outcome) {
        Instant now = clock.instant();
        if (!repository.markInboxProcessed(consumerGroup, outcome.eventId(), now)) {
            return false;
        }
        return repository.applyFetchOutcome(outcome, properties.recrawlInterval(), now);
    }

    public boolean heartbeatLease(String leaseToken) {
        return repository.extendLease(leaseToken, properties.leaseDuration(), clock.instant());
    }

    @Scheduled(fixedDelayString = "${oozly.crawler.scheduler-interval:1s}")
    public List<CrawlUrlScheduledEvent> scheduleDueBatch() {
        return repository.claimDueUrls(
                properties.dispatchBatchSize(),
                properties.instanceId(),
                properties.leaseDuration(),
                clock.instant()
        );
    }

    @Scheduled(fixedDelayString = "${oozly.crawler.reaper-interval:5s}")
    public int reapExpiredLeases() {
        return repository.reclaimExpiredLeases(retryPolicy, clock.instant());
    }

    public Map<String, Long> frontierStats() {
        return repository.countByStatus();
    }

    public CrawlerOverview crawlerOverview() {
        return new CrawlerOverview(
                repository.countByStatus(),
                repository.listDomainStats(100),
                repository.listWorkerLeases(),
                repository.listRecentFrontierItems(50),
                clock.instant()
        );
    }

    public record SeedIngestionResult(int accepted, int duplicates, int rejected) {
    }

    public record CrawlerOverview(
            Map<String, Long> statusCounts,
            List<FrontierRepository.DomainSummary> domains,
            List<FrontierRepository.WorkerLeaseSummary> activeWorkers,
            List<FrontierRepository.FrontierUrlSummary> recentFrontierItems,
            Instant collectedAt
    ) {
    }
}
