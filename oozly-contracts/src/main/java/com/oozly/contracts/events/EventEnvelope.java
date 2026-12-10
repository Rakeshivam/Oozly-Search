package com.oozly.contracts.events;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Standard event envelope carrying idempotency, schema versioning, and tracing metadata.
 */
public record EventEnvelope<T>(
        String eventId,
        String eventType,
        int schemaVersion,
        Instant occurredAt,
        String partitionKey,
        String traceId,
        T payload
) {

    public EventEnvelope {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(eventType, "eventType must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        Objects.requireNonNull(partitionKey, "partitionKey must not be null");
        Objects.requireNonNull(payload, "payload must not be null");
    }

    public static <T> EventEnvelope<T> create(
            String eventType,
            int schemaVersion,
            String partitionKey,
            String traceId,
            T payload
    ) {
        return new EventEnvelope<>(
                UUID.randomUUID().toString(),
                eventType,
                schemaVersion,
                Instant.now(),
                partitionKey,
                traceId != null ? traceId : UUID.randomUUID().toString(),
                payload
        );
    }
}
