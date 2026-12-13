package com.oozly.docproc.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.DocumentProcessedEvent;
import com.oozly.contracts.events.EventEnvelope;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.docproc.core.fingerprint.SimHashFingerprinter;
import com.oozly.docproc.core.model.ExtractedDocument;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Repository;

import java.net.URI;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Repository
public class DocumentMetadataRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public DocumentMetadataRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public boolean markInboxProcessed(String consumerGroup, String eventId, Instant now) {
        int inserted = jdbc.update("""
                INSERT INTO docproc.inbox_processed_events (consumer_group, event_id, processed_at)
                VALUES (?, ?, ?)
                ON CONFLICT (consumer_group, event_id) DO NOTHING
                """, consumerGroup, eventId, utc(now));
        return inserted > 0;
    }

    public boolean isAlreadyProcessedAtVersion(String docId, String rawHtmlSha256, String pipelineVersion) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM docproc.document_metadata
                WHERE doc_id = ?
                  AND raw_html_sha256 = ?
                  AND pipeline_version = ?
                """, Integer.class, docId, rawHtmlSha256, pipelineVersion);
        return count != null && count > 0;
    }

    public Optional<NearDuplicateMatch> findClosestNearDuplicate(
            String docId,
            long simHash64,
            short[] bands,
            int maxHammingDistance
    ) {
        List<CandidateRow> candidates = jdbc.query("""
                SELECT doc_id, simhash64
                FROM docproc.document_metadata
                WHERE is_empty = FALSE
                  AND word_count >= ?
                  AND doc_id <> ?
                  AND (band0 = ? OR band1 = ? OR band2 = ? OR band3 = ?)
                LIMIT 100
                """, (rs, rowNum) -> new CandidateRow(
                rs.getString("doc_id").trim(),
                rs.getLong("simhash64")
        ), SimHashFingerprinter.MIN_TOKENS_FOR_SIMHASH, docId, bands[0], bands[1], bands[2], bands[3]);

        NearDuplicateMatch best = null;
        for (CandidateRow candidate : candidates) {
            int distance = SimHashFingerprinter.hammingDistance(simHash64, candidate.simHash64());
            if (distance <= maxHammingDistance) {
                if (best == null || distance < best.distance()) {
                    best = new NearDuplicateMatch(candidate.docId(), distance);
                }
            }
        }
        return Optional.ofNullable(best);
    }

    public void saveMetadataAndOutbox(
            String docId,
            int shardId,
            ExtractedDocument extracted,
            short[] bands,
            NearDuplicateMatch nearDuplicate,
            String rawObjectUri,
            Instant fetchedAt,
            Instant processedAt,
            DocumentProcessedEvent event,
            String traceId
    ) {
        String headingsJson = toJson(extracted.headings());
        String structuredJson = toJson(extracted.structuredMetadata());

        jdbc.update("""
                INSERT INTO docproc.document_metadata (
                    doc_id, canonical_url, final_url, pipeline_version, title, meta_description,
                    headings_json, language, published_at, content_sha256, raw_html_sha256,
                    simhash64, band0, band1, band2, band3,
                    near_duplicate_of_doc_id, near_duplicate_distance,
                    raw_object_uri, structured_metadata_json, outgoing_links_count, word_count,
                    is_empty, fetched_at, processed_at
                )
                VALUES (
                    ?, ?, ?, ?, ?, ?,
                    CAST(? AS jsonb), ?, ?, ?, ?,
                    ?, ?, ?, ?, ?,
                    ?, ?,
                    ?, CAST(? AS jsonb), ?, ?,
                    ?, ?, ?
                )
                ON CONFLICT (doc_id) DO UPDATE SET
                    canonical_url = EXCLUDED.canonical_url,
                    final_url = EXCLUDED.final_url,
                    pipeline_version = EXCLUDED.pipeline_version,
                    title = EXCLUDED.title,
                    meta_description = EXCLUDED.meta_description,
                    headings_json = EXCLUDED.headings_json,
                    language = EXCLUDED.language,
                    published_at = EXCLUDED.published_at,
                    content_sha256 = EXCLUDED.content_sha256,
                    raw_html_sha256 = EXCLUDED.raw_html_sha256,
                    simhash64 = EXCLUDED.simhash64,
                    band0 = EXCLUDED.band0,
                    band1 = EXCLUDED.band1,
                    band2 = EXCLUDED.band2,
                    band3 = EXCLUDED.band3,
                    near_duplicate_of_doc_id = EXCLUDED.near_duplicate_of_doc_id,
                    near_duplicate_distance = EXCLUDED.near_duplicate_distance,
                    raw_object_uri = EXCLUDED.raw_object_uri,
                    structured_metadata_json = EXCLUDED.structured_metadata_json,
                    outgoing_links_count = EXCLUDED.outgoing_links_count,
                    word_count = EXCLUDED.word_count,
                    is_empty = EXCLUDED.is_empty,
                    fetched_at = EXCLUDED.fetched_at,
                    processed_at = EXCLUDED.processed_at
                """,
                docId,
                extracted.canonicalUrl(),
                extracted.finalUrl(),
                extracted.pipelineVersion(),
                extracted.title(),
                extracted.metaDescription(),
                headingsJson,
                extracted.language(),
                new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE,
                        extracted.publishedAt() != null ? utc(extracted.publishedAt()) : null),
                extracted.contentSha256(),
                extracted.rawHtmlSha256(),
                extracted.simHash64(),
                bands[0],
                bands[1],
                bands[2],
                bands[3],
                new SqlParameterValue(Types.CHAR, nearDuplicate != null ? nearDuplicate.docId() : null),
                new SqlParameterValue(Types.INTEGER, nearDuplicate != null ? nearDuplicate.distance() : null),
                rawObjectUri,
                structuredJson,
                extracted.outgoingLinks().size(),
                extracted.wordCount(),
                extracted.emptyDocument(),
                utc(fetchedAt),
                utc(processedAt)
        );

        EventEnvelope<DocumentProcessedEvent> envelope = EventEnvelope.create(
                "DocumentProcessedEvent", 1, String.valueOf(shardId), traceId, event);
        jdbc.update("""
                INSERT INTO docproc.outbox_events (id, topic, partition_key, event_type, payload_json, created_at)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?)
                """,
                UUID.randomUUID(),
                KafkaTopics.DOC_PROCESSED,
                String.valueOf(shardId),
                "DocumentProcessedEvent",
                toJson(envelope),
                utc(processedAt)
        );
    }

    public List<OutboxRow> claimUnpublishedOutbox(int limit) {
        return jdbc.query("""
                SELECT id, topic, partition_key, event_type, payload_json::text AS payload_text
                FROM docproc.outbox_events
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
                UPDATE docproc.outbox_events
                SET published_at = ?
                WHERE id = ? AND published_at IS NULL
                """, utc(now), id);
    }

    /**
     * Batch-resolves canonical URLs, domains, descriptions, and publication timestamps
     * for search hits by document ID.
     */
    public Map<String, DistributedSearchContracts.DocumentMetadataItem> findMetadataByDocIds(List<String> docIds) {
        if (docIds == null || docIds.isEmpty()) {
            return Map.of();
        }
        List<String> cleanIds = docIds.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .limit(250)
                .toList();
        if (cleanIds.isEmpty()) {
            return Map.of();
        }

        String placeholders = String.join(",", Collections.nCopies(cleanIds.size(), "?"));
        String sql = """
                SELECT doc_id, canonical_url, final_url, meta_description, published_at
                FROM docproc.document_metadata
                WHERE doc_id IN (%s)
                """.formatted(placeholders);

        Map<String, DistributedSearchContracts.DocumentMetadataItem> results = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            String docId = rs.getString("doc_id");
            if (docId == null) {
                return;
            }
            String trimmedId = docId.trim();
            String finalUrl = rs.getString("final_url");
            String canonicalUrl = rs.getString("canonical_url");
            String effectiveUrl = resolveEffectiveUrl(finalUrl, canonicalUrl);
            String domain = extractHost(effectiveUrl);
            String metaDescription = rs.getString("meta_description");
            Timestamp ts = rs.getTimestamp("published_at");
            Instant publishedAt = ts != null ? ts.toInstant() : null;

            results.put(trimmedId, new DistributedSearchContracts.DocumentMetadataItem(
                    trimmedId,
                    effectiveUrl,
                    domain,
                    metaDescription,
                    publishedAt
            ));
        }, cleanIds.toArray());
        return results;
    }

    private static String resolveEffectiveUrl(String finalUrl, String canonicalUrl) {
        if (isHttpUrl(finalUrl)) {
            return finalUrl.trim();
        }
        if (isHttpUrl(canonicalUrl)) {
            return canonicalUrl.trim();
        }
        return canonicalUrl != null && !canonicalUrl.isBlank() ? canonicalUrl.trim() : finalUrl;
    }

    private static boolean isHttpUrl(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim().toLowerCase(java.util.Locale.ROOT);
        return trimmed.startsWith("http://") || trimmed.startsWith("https://");
    }

    private static String extractHost(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            String host = URI.create(url).getHost();
            return host != null && !host.isBlank() ? host.toLowerCase(java.util.Locale.ROOT) : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize JSON payload", ex);
        }
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private record CandidateRow(String docId, long simHash64) {
    }

    public record NearDuplicateMatch(String docId, int distance) {
    }

    public record OutboxRow(UUID id, String topic, String partitionKey, String eventType, String payloadJson) {
    }
}
