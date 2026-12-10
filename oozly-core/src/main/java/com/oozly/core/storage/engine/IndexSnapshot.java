package com.oozly.core.storage.engine;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Immutable generation snapshot held by active readers with reference counting so retired
 * segments remain readable until all active SnapshotLeases close.
 */
public final class IndexSnapshot {

    private final long generation;
    private final List<SegmentHandle> segmentHandles;
    private final AtomicInteger refCount = new AtomicInteger(1);

    IndexSnapshot(long generation, List<SegmentHandle> segmentHandles) {
        this.generation = generation;
        this.segmentHandles = List.copyOf(segmentHandles);
        for (SegmentHandle handle : this.segmentHandles) {
            handle.retain();
        }
    }

    boolean tryRetain() {
        while (true) {
            int current = refCount.get();
            if (current <= 0) {
                return false;
            }
            if (refCount.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    void release() {
        int remaining = refCount.decrementAndGet();
        if (remaining == 0) {
            for (SegmentHandle handle : segmentHandles) {
                handle.release();
            }
        }
    }

    public long generation() {
        return generation;
    }

    List<SegmentHandle> segmentHandles() {
        return segmentHandles;
    }

    public int activeReferenceCount() {
        return refCount.get();
    }
}
