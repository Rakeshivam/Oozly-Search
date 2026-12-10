package com.oozly.crawler.coordinator.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.CrawlFetchOutcomeEvent;
import com.oozly.contracts.events.CrawlUrlScheduledEvent;
import com.oozly.contracts.events.EventEnvelope;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.crawler.core.policy.RetryPolicy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
public class FrontierRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public FrontierRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public void upsertDomainIfAbsent(String domain, int maxConcurrency, long crawlDelayMs, int maxPages) {
        jdbc.update("""
                INSERT INTO crawler.crawl_domains (domain, status, max_concurrency, crawl_delay_ms, max_pages)
                VALUES (?, 'ALLOWED', ?, ?, ?)
                ON CONFLICT (domain) DO NOTHING
                """, domain, maxConcurrency, crawlDelayMs, maxPages);
    }

    public boolean enqueueUrlIfAbsent(String urlHash, String canonicalUrl, String domain, int depth, int priority, Instant now) {
        OffsetDateTime ts = utc(now);
        int inserted = jdbc.update("""
                INSERT INTO crawler.crawl_frontier
                    (url_hash, canonical_url, domain, depth, priority, status, next_fetch_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'PENDING', ?, ?, ?)
                ON CONFLICT (url_hash) DO NOTHING
                """, urlHash, canonicalUrl, domain, depth, priority, ts, ts, ts);
        return inserted > 0;
    }

    public int countEligibleCapacityForDomain(String domain) {
        Integer remaining = jdbc.queryForObject("""
                SELECT GREATEST(0, max_pages - pages_fetched)
                FROM crawler.crawl_domains
                WHERE domain = ? AND status = 'ALLOWED'
                """, Integer.class, domain);
        return remaining != null ? remaining : 0;
    }

    @Transactional
    public List<CrawlUrlScheduledEvent> claimDueUrls(
            int maxBatchSize,
            String leaseOwner,
            Duration leaseDuration,
            Instant now
    ) {
        OffsetDateTime nowUtc = utc(now);
        OffsetDateTime leaseExpires = utc(now.plus(leaseDuration));

        List<DomainCandidate> domains = jdbc.query("""
                SELECT d.domain, d.max_concurrency, d.crawl_delay_ms,
                       (SELECT COUNT(*) FROM crawler.crawl_frontier f
                        WHERE f.domain = d.domain AND f.status = 'LEASED' AND f.lease_expires_at > ?) AS active_leases
                FROM crawler.crawl_domains d
                WHERE d.status = 'ALLOWED'
                  AND d.pages_fetched < d.max_pages
                  AND d.next_allowed_at <= ?
                ORDER BY d.next_allowed_at ASC
                """, (rs, rowNum) -> new DomainCandidate(
                rs.getString("domain"),
                rs.getInt("max_concurrency"),
                rs.getLong("crawl_delay_ms"),
                rs.getInt("active_leases")
        ), nowUtc, nowUtc);

        List<CrawlUrlScheduledEvent> claimedEvents = new ArrayList<>();
        int remainingBudget = maxBatchSize;

        for (DomainCandidate candidate : domains) {
            if (remainingBudget <= 0) {
                break;
            }
            int availableSlots = candidate.maxConcurrency() - candidate.activeLeases();
            if (availableSlots <= 0) {
                continue;
            }
            int limit = Math.min(availableSlots, remainingBudget);

            List<FrontierRow> rows = jdbc.query("""
                    SELECT url_hash, canonical_url, domain, depth, retry_count, last_etag, last_modified
                    FROM crawler.crawl_frontier
                    WHERE domain = ?
                      AND status = 'PENDING'
                      AND next_fetch_at <= ?
                    ORDER BY priority DESC, next_fetch_at ASC
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                    """, (rs, rowNum) -> new FrontierRow(
                    rs.getString("url_hash"),
                    rs.getString("canonical_url"),
                    rs.getString("domain"),
                    rs.getInt("depth"),
                    rs.getInt("retry_count"),
                    rs.getString("last_etag"),
                    rs.getString("last_modified")
            ), candidate.domain(), nowUtc, limit);

            if (rows.isEmpty()) {
                continue;
            }

            for (FrontierRow row : rows) {
                String leaseToken = UUID.randomUUID().toString();
                String traceId = UUID.randomUUID().toString();
                jdbc.update("""
                        UPDATE crawler.crawl_frontier
                        SET status = 'LEASED',
                            lease_owner = ?,
                            lease_token = ?,
                            lease_expires_at = ?,
                            updated_at = ?
                        WHERE url_hash = ?
                        """, leaseOwner, leaseToken, leaseExpires, nowUtc, row.urlHash());

                CrawlUrlScheduledEvent event = new CrawlUrlScheduledEvent(
                        row.urlHash(),
                        row.canonicalUrl(),
                        row.domain(),
                        row.depth(),
                        row.retryCount(),
                        leaseToken,
                        leaseExpires.toInstant(),
                        row.lastEtag(),
                        row.lastModified(),
                        traceId
                );

                insertOutboxEvent(
                        KafkaTopics.CRAWL_URL_SCHEDULED,
                        row.urlHash(),
                        "CrawlUrlScheduledEvent",
                        EventEnvelope.create("CrawlUrlScheduledEvent", 1, row.urlHash(), traceId, event),
                        now
                );
                claimedEvents.add(event);
                remainingBudget--;
            }

            OffsetDateTime nextAllowed = utc(now.plusMillis(candidate.crawlDelayMs()));
            jdbc.update("""
                    UPDATE crawler.crawl_domains
                    SET next_allowed_at = ?, updated_at = ?
                    WHERE domain = ?
                    """, nextAllowed, nowUtc, candidate.domain());
        }

        return claimedEvents;
    }

    @Transactional
    public boolean extendLease(String leaseToken, Duration extension, Instant now) {
        OffsetDateTime nowUtc = utc(now);
        OffsetDateTime newExpiry = utc(now.plus(extension));
        int updated = jdbc.update("""
                UPDATE crawler.crawl_frontier
                SET lease_expires_at = ?, updated_at = ?
                WHERE lease_token = ?
                  AND status = 'LEASED'
                  AND lease_expires_at > ?
                """, newExpiry, nowUtc, leaseToken, nowUtc);
        return updated > 0;
    }

    @Transactional
    public int reclaimExpiredLeases(RetryPolicy retryPolicy, Instant now) {
        OffsetDateTime nowUtc = utc(now);
        List<ExpiredLease> expired = jdbc.query("""
                SELECT url_hash, retry_count
                FROM crawler.crawl_frontier
                WHERE status = 'LEASED'
                  AND lease_expires_at <= ?
                FOR UPDATE SKIP LOCKED
                """, (rs, rowNum) -> new ExpiredLease(
                rs.getString("url_hash"),
                rs.getInt("retry_count")
        ), nowUtc);

        for (ExpiredLease lease : expired) {
            if (retryPolicy.canRetry(lease.retryCount())) {
                Instant nextRetry = retryPolicy.nextRetryAt(lease.retryCount(), null, now);
                jdbc.update("""
                        UPDATE crawler.crawl_frontier
                        SET status = 'PENDING',
                            lease_owner = NULL,
                            lease_token = NULL,
                            lease_expires_at = NULL,
                            retry_count = retry_count + 1,
                            next_fetch_at = ?,
                            last_error = 'Worker lease expired (crash recovery)',
                            updated_at = ?
                        WHERE url_hash = ?
                        """, utc(nextRetry), nowUtc, lease.urlHash());
            } else {
                jdbc.update("""
                        UPDATE crawler.crawl_frontier
                        SET status = 'FAILED',
                            lease_owner = NULL,
                            lease_token = NULL,
                            lease_expires_at = NULL,
                            last_error = 'Worker lease expired and max retries exhausted',
                            updated_at = ?
                        WHERE url_hash = ?
                        """, nowUtc, lease.urlHash());
            }
        }
        return expired.size();
    }

    @Transactional
    public boolean applyFetchOutcome(CrawlFetchOutcomeEvent outcome, Duration recrawlInterval, Instant now) {
        OffsetDateTime nowUtc = utc(now);
        OffsetDateTime nextRecrawl = utc(now.plus(recrawlInterval));

        return switch (outcome.status()) {
            case FETCHED -> {
                int updated = jdbc.update("""
                        UPDATE crawler.crawl_frontier
                        SET status = 'FETCHED',
                            lease_owner = NULL,
                            lease_token = NULL,
                            lease_expires_at = NULL,
                            last_etag = COALESCE(?, last_etag),
                            last_modified = COALESCE(?, last_modified),
                            last_content_hash = COALESCE(?, last_content_hash),
                            last_http_status = ?,
                            last_error = NULL,
                            next_fetch_at = ?,
                            updated_at = ?
                        WHERE url_hash = ? AND status = 'LEASED' AND lease_token = ?
                        """,
                        nullableVarchar(outcome.etag()), nullableVarchar(outcome.lastModified()), nullableChar(outcome.contentSha256()),
                        outcome.httpStatus(), nextRecrawl, nowUtc,
                        outcome.urlHash(), outcome.leaseToken());
                if (updated > 0) {
                    jdbc.update("""
                            UPDATE crawler.crawl_domains
                            SET pages_fetched = pages_fetched + 1, updated_at = ?
                            WHERE domain = ?
                            """, nowUtc, outcome.domain());
                }
                yield updated > 0;
            }
            case NOT_MODIFIED -> jdbc.update("""
                    UPDATE crawler.crawl_frontier
                    SET status = 'FETCHED',
                        lease_owner = NULL,
                        lease_token = NULL,
                        lease_expires_at = NULL,
                        last_etag = COALESCE(?, last_etag),
                        last_modified = COALESCE(?, last_modified),
                        last_http_status = 304,
                        last_error = NULL,
                        next_fetch_at = ?,
                        updated_at = ?
                    WHERE url_hash = ? AND status = 'LEASED' AND lease_token = ?
                    """,
                    nullableVarchar(outcome.etag()), nullableVarchar(outcome.lastModified()), nextRecrawl, nowUtc,
                    outcome.urlHash(), outcome.leaseToken()) > 0;
            case DEFERRED -> {
                OffsetDateTime retryAt = utc(outcome.nextRetryAt() != null ? outcome.nextRetryAt() : now.plusSeconds(30));
                yield jdbc.update("""
                        UPDATE crawler.crawl_frontier
                        SET status = 'PENDING',
                            lease_owner = NULL,
                            lease_token = NULL,
                            lease_expires_at = NULL,
                            retry_count = retry_count + 1,
                            next_fetch_at = ?,
                            last_http_status = ?,
                            last_error = ?,
                            updated_at = ?
                        WHERE url_hash = ? AND status = 'LEASED' AND lease_token = ?
                        """,
                        retryAt, outcome.httpStatus(), nullableVarchar(outcome.failureReason()), nowUtc,
                        outcome.urlHash(), outcome.leaseToken()) > 0;
            }
            case BLOCKED -> jdbc.update("""
                    UPDATE crawler.crawl_frontier
                    SET status = 'BLOCKED',
                        lease_owner = NULL,
                        lease_token = NULL,
                        lease_expires_at = NULL,
                        last_http_status = ?,
                        last_error = ?,
                        updated_at = ?
                    WHERE url_hash = ? AND status = 'LEASED' AND lease_token = ?
                    """,
                    outcome.httpStatus(), nullableVarchar(outcome.failureReason()), nowUtc,
                    outcome.urlHash(), outcome.leaseToken()) > 0;
            case FAILED -> jdbc.update("""
                    UPDATE crawler.crawl_frontier
                    SET status = 'FAILED',
                        lease_owner = NULL,
                        lease_token = NULL,
                        lease_expires_at = NULL,
                        last_http_status = ?,
                        last_error = ?,
                        updated_at = ?
                    WHERE url_hash = ? AND status = 'LEASED' AND lease_token = ?
                    """,
                    outcome.httpStatus(), nullableVarchar(outcome.failureReason()), nowUtc,
                    outcome.urlHash(), outcome.leaseToken()) > 0;
        };
    }

    public boolean markInboxProcessed(String consumerGroup, String eventId, Instant now) {
        int inserted = jdbc.update("""
                INSERT INTO crawler.inbox_processed_events (consumer_group, event_id, processed_at)
                VALUES (?, ?, ?)
                ON CONFLICT (consumer_group, event_id) DO NOTHING
                """, consumerGroup, eventId, utc(now));
        return inserted > 0;
    }

    public void insertOutboxEvent(String topic, String partitionKey, String eventType, Object envelope, Instant now) {
        try {
            String json = objectMapper.writeValueAsString(envelope);
            jdbc.update("""
                    INSERT INTO crawler.outbox_events (id, topic, partition_key, event_type, payload_json, created_at)
                    VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?)
                    """, UUID.randomUUID(), topic, partitionKey, eventType, json, utc(now));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize outbox payload for " + eventType, ex);
        }
    }

    public List<OutboxRow> claimUnpublishedOutbox(int limit) {
        return jdbc.query("""
                SELECT id, topic, partition_key, event_type, payload_json::text AS payload_text
                FROM crawler.outbox_events
                WHERE published_at IS NULL
                ORDER BY created_at ASC
                LIMIT ?
                """, (rs, rowNum) -> new OutboxRow(
                rs.getObject("id", UUID.class),
                rs.getString("topic"),
                rs.getString("partition_key"),
                rs.getString("event_type"),
                rs.getString("payload_text")
        ), limit);
    }

    public void markOutboxPublished(UUID id, Instant now) {
        jdbc.update("""
                UPDATE crawler.outbox_events
                SET published_at = ?
                WHERE id = ? AND published_at IS NULL
                """, utc(now), id);
    }

    public Map<String, Long> countByStatus() {
        List<Map.Entry<String, Long>> rows = jdbc.query("""
                SELECT status, COUNT(*) AS cnt
                FROM crawler.crawl_frontier
                GROUP BY status
                """, (rs, rowNum) -> Map.entry(rs.getString("status"), rs.getLong("cnt")));
        Map<String, Long> result = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Long> row : rows) {
            result.put(row.getKey(), row.getValue());
        }
        return result;
    }

    public List<DomainSummary> listDomainStats(int limit) {
        return jdbc.query("""
                SELECT domain, status, max_concurrency, crawl_delay_ms, pages_fetched, max_pages, next_allowed_at
                FROM crawler.crawl_domains
                ORDER BY pages_fetched DESC, domain ASC
                LIMIT ?
                """, (rs, rowNum) -> {
            OffsetDateTime nextAllowed = rs.getObject("next_allowed_at", OffsetDateTime.class);
            return new DomainSummary(
                    rs.getString("domain"),
                    rs.getString("status"),
                    rs.getInt("max_concurrency"),
                    rs.getLong("crawl_delay_ms"),
                    rs.getInt("pages_fetched"),
                    rs.getInt("max_pages"),
                    nextAllowed != null ? nextAllowed.toInstant() : null
            );
        }, Math.max(1, Math.min(200, limit)));
    }

    public List<WorkerLeaseSummary> listWorkerLeases() {
        return jdbc.query("""
                SELECT lease_owner,
                       COUNT(*) AS active_leases,
                       MIN(lease_expires_at) AS earliest_expiry,
                       MAX(lease_expires_at) AS latest_expiry
                FROM crawler.crawl_frontier
                WHERE status = 'LEASED' AND lease_owner IS NOT NULL
                GROUP BY lease_owner
                ORDER BY active_leases DESC, lease_owner ASC
                """, (rs, rowNum) -> {
            OffsetDateTime earliest = rs.getObject("earliest_expiry", OffsetDateTime.class);
            OffsetDateTime latest = rs.getObject("latest_expiry", OffsetDateTime.class);
            return new WorkerLeaseSummary(
                    rs.getString("lease_owner"),
                    rs.getLong("active_leases"),
                    earliest != null ? earliest.toInstant() : null,
                    latest != null ? latest.toInstant() : null
            );
        });
    }

    public List<FrontierUrlSummary> listRecentFrontierItems(int limit) {
        return jdbc.query("""
                SELECT url_hash, canonical_url, domain, depth, priority, status,
                       lease_owner, retry_count, next_fetch_at, last_http_status, last_error, updated_at
                FROM crawler.crawl_frontier
                ORDER BY updated_at DESC
                LIMIT ?
                """, (rs, rowNum) -> {
            OffsetDateTime nextFetch = rs.getObject("next_fetch_at", OffsetDateTime.class);
            OffsetDateTime updatedAt = rs.getObject("updated_at", OffsetDateTime.class);
            return new FrontierUrlSummary(
                    rs.getString("url_hash"),
                    rs.getString("canonical_url"),
                    rs.getString("domain"),
                    rs.getInt("depth"),
                    rs.getInt("priority"),
                    rs.getString("status"),
                    rs.getString("lease_owner"),
                    rs.getInt("retry_count"),
                    nextFetch != null ? nextFetch.toInstant() : null,
                    (Integer) rs.getObject("last_http_status"),
                    rs.getString("last_error"),
                    updatedAt != null ? updatedAt.toInstant() : null
            );
        }, Math.max(1, Math.min(200, limit)));
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static SqlParameterValue nullableVarchar(String value) {
        return new SqlParameterValue(Types.VARCHAR, value);
    }

    private static SqlParameterValue nullableChar(String value) {
        return new SqlParameterValue(Types.CHAR, value);
    }

    private record DomainCandidate(String domain, int maxConcurrency, long crawlDelayMs, int activeLeases) {
    }

    private record FrontierRow(
            String urlHash,
            String canonicalUrl,
            String domain,
            int depth,
            int retryCount,
            String lastEtag,
            String lastModified
    ) {
    }

    private record ExpiredLease(String urlHash, int retryCount) {
    }

    public record OutboxRow(UUID id, String topic, String partitionKey, String eventType, String payloadJson) {
    }

    public record DomainSummary(
            String domain,
            String status,
            int maxConcurrency,
            long crawlDelayMs,
            int pagesFetched,
            int maxPages,
            Instant nextAllowedAt
    ) {
    }

    public record WorkerLeaseSummary(
            String leaseOwner,
            long activeLeases,
            Instant earliestExpiry,
            Instant latestExpiry
    ) {
    }

    public record FrontierUrlSummary(
            String urlHash,
            String canonicalUrl,
            String domain,
            int depth,
            int priority,
            String status,
            String leaseOwner,
            int retryCount,
            Instant nextFetchAt,
            Integer lastHttpStatus,
            String lastError,
            Instant updatedAt
    ) {
    }
}
