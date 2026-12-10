package com.oozly.infra.jdbc;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Schema-scoped JDBC helper for Transactional Outbox and Idempotent Inbox tables.
 */
public final class OutboxInboxJdbcHelper {

    private static final Pattern VALID_SCHEMA = Pattern.compile("^[a-z_][a-z0-9_]*$");

    private final String schema;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public OutboxInboxJdbcHelper(String schema, JdbcTemplate jdbc, ObjectMapper objectMapper) {
        if (schema == null || !VALID_SCHEMA.matcher(schema).matches()) {
            throw new IllegalArgumentException("Invalid SQL schema identifier: " + schema);
        }
        this.schema = schema;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public boolean markInboxProcessed(String consumerGroup, String eventId, Instant now) {
        int inserted = jdbc.update(
                "INSERT INTO " + schema + ".inbox_processed_events (consumer_group, event_id, processed_at) "
                        + "VALUES (?, ?, ?) ON CONFLICT (consumer_group, event_id) DO NOTHING",
                consumerGroup, eventId, utc(now));
        return inserted > 0;
    }

    public void insertOutboxEvent(String topic, String partitionKey, String eventType, Object envelope, Instant now) {
        try {
            String json = objectMapper.writeValueAsString(envelope);
            jdbc.update(
                    "INSERT INTO " + schema + ".outbox_events "
                            + "(id, topic, partition_key, event_type, payload_json, created_at) "
                            + "VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?)",
                    UUID.randomUUID(), topic, partitionKey, eventType, json, utc(now));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize outbox payload for " + eventType, ex);
        }
    }

    public List<OutboxRow> claimUnpublished(int limit) {
        return jdbc.query(
                "SELECT id, topic, partition_key, event_type, payload_json::text AS payload_text "
                        + "FROM " + schema + ".outbox_events WHERE published_at IS NULL ORDER BY created_at ASC LIMIT ?",
                (rs, rowNum) -> new OutboxRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("topic"),
                        rs.getString("partition_key"),
                        rs.getString("event_type"),
                        rs.getString("payload_text")
                ),
                limit);
    }

    public void markPublished(UUID id, Instant now) {
        jdbc.update(
                "UPDATE " + schema + ".outbox_events SET published_at = ? WHERE id = ? AND published_at IS NULL",
                utc(now), id);
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    public record OutboxRow(UUID id, String topic, String partitionKey, String eventType, String payloadJson) {
    }
}
