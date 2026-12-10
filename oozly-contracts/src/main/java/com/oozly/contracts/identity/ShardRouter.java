package com.oozly.contracts.identity;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Deterministically maps document IDs to logical shard IDs.
 */
public final class ShardRouter {

    public static final int DEFAULT_LOGICAL_SHARDS = 3;

    private static final long FNV_OFFSET_BASIS = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private final int shardCount;

    public ShardRouter(int shardCount) {
        if (shardCount <= 0) {
            throw new IllegalArgumentException("shardCount must be positive: " + shardCount);
        }
        this.shardCount = shardCount;
    }

    public static ShardRouter defaultRouter() {
        return new ShardRouter(DEFAULT_LOGICAL_SHARDS);
    }

    public int shardFor(String docId) {
        Objects.requireNonNull(docId, "docId must not be null");
        if (docId.isBlank()) {
            throw new IllegalArgumentException("docId must not be blank");
        }
        long hash = fnv1a64(docId.getBytes(StandardCharsets.UTF_8));
        return (int) Long.remainderUnsigned(hash, shardCount);
    }

    public int shardCount() {
        return shardCount;
    }

    private static long fnv1a64(byte[] bytes) {
        long hash = FNV_OFFSET_BASIS;
        for (byte b : bytes) {
            hash ^= (b & 0xffL);
            hash *= FNV_PRIME;
        }
        return hash;
    }
}
