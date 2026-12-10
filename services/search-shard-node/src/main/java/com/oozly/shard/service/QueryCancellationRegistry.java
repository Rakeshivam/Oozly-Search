package com.oozly.shard.service;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks cancelled queryIds with expiry cleanup so shard nodes abort timed-out or client-cancelled queries early.
 */
@Component
public class QueryCancellationRegistry {

    private final ConcurrentHashMap<String, Instant> cancelledQueries = new ConcurrentHashMap<>();

    public void cancel(String queryId) {
        if (queryId != null && !queryId.isBlank()) {
            cancelledQueries.put(queryId, Instant.now().plusSeconds(120));
        }
        if (cancelledQueries.size() > 1000) {
            Instant now = Instant.now();
            cancelledQueries.entrySet().removeIf(e -> e.getValue().isBefore(now));
        }
    }

    public boolean isCancelled(String queryId) {
        if (queryId == null) {
            return false;
        }
        Instant expiresAt = cancelledQueries.get(queryId);
        return expiresAt != null && expiresAt.isAfter(Instant.now());
    }

    public void throwIfCancelled(String queryId) {
        if (isCancelled(queryId)) {
            throw new QueryCancelledException("Query cancelled: " + queryId);
        }
    }

    public static final class QueryCancelledException extends RuntimeException {
        public QueryCancelledException(String message) {
            super(message);
        }
    }
}
