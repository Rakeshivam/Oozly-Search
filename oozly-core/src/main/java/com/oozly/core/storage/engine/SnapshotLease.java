package com.oozly.core.storage.engine;

import com.oozly.core.index.SearchableSegment;
import com.oozly.core.search.QueryExecutor;
import com.oozly.core.search.SearchResult;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AutoCloseable lease pinned to a specific IndexSnapshot generation.
 * Closing the lease decrements reference counts and enables GC of retired segments.
 */
public final class SnapshotLease implements AutoCloseable {

    private final IndexSnapshot snapshot;
    private final List<SearchableSegment> querySegments;
    private final QueryExecutor queryExecutor;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    SnapshotLease(IndexSnapshot snapshot, List<SearchableSegment> querySegments, QueryExecutor queryExecutor) {
        this.snapshot = snapshot;
        this.querySegments = List.copyOf(querySegments);
        this.queryExecutor = queryExecutor;
    }

    public SearchResult search(String rawQuery, int topK) {
        if (closed.get()) {
            throw new IllegalStateException("SnapshotLease is already closed");
        }
        return queryExecutor.search(querySegments, rawQuery, topK);
    }

    public long generation() {
        return snapshot.generation();
    }

    public int segmentCount() {
        return snapshot.segmentHandles().size();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            snapshot.release();
        }
    }
}
