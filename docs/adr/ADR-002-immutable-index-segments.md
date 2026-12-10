# ADR-002: Immutable Index Segments with Versioned Manifest Promotion

- **Status:** Accepted
- **Date:** 2026-12-10
- **Deciders:** Principal Architecture / Oozly Search Core Engineering

---

## 1. Context

In a distributed search engine targeting **10 million documents**, new documents arrive continuously from the crawl pipeline while existing URLs are re-crawled and updated—at the same time `search-shard-node` pods serve low-latency concurrent BM25 queries.

Updating a single monolithic on-disk inverted index in place creates severe operational and correctness problems:
1. **Lock Contention**: Readers must coordinate around structural postings mutations, causing tail-latency spikes.
2. **Crash Corruption**: A mid-write crash leaves term dictionaries and postings lists inconsistent.
3. **Distributed Sync Complexity**: Shipping incremental random byte mutations from `indexer-worker` to multiple `search-shard-node` replicas over MinIO/S3 is brittle and error-prone.

---

## 2. Decision

Oozly Search adopts **LSM-inspired immutable index segments** stored in MinIO/S3 and promoted atomically via **versioned shard manifests**:

1. **Write-Once Immutable Segments**:
   - Each `indexer-worker` shard partition buffers parsed documents in an in-memory `RamSegmentBuffer`.
   - On flush (doc count, memory budget, or max age threshold), `SegmentWriter` writes a self-contained, immutable segment directory (`seg-{uuid}`) containing `segment.meta`, `terms.idx`, `terms.dict`, `postings.bin`, `norms.bin`, `stored.bin`, and optional `tombstones.bin`.
   - Once written and SHA-256 checksummed, segment files are **never mutated**.
2. **Updates and Deletes via Tombstones**:
   - Re-crawling an existing `docId` marks its previous `(segmentId, localDocId)` in a tombstone bitmap tracked in `indexer.doc_registry` and emitted with the new generation's tombstone state, while the new version is appended to a new segment.
3. **Atomic Generation Promotion**:
   - `indexer-worker` uploads all segment objects to MinIO first, then commits a new `generation` row in PostgreSQL (`indexer.shard_manifests`) using optimistic Compare-And-Swap (`WHERE generation = expectedGeneration`), writes an immutable `gen-{generation}.json` manifest to MinIO, and emits `index.segment.published` via the Transactional Outbox.
4. **Lock-Free Reader Snapshot Swaps**:
   - `search-shard-node` downloads only segments not already cached on local NVMe, verifies checksums, constructs a new immutable `ShardSnapshot` (`List<SegmentReader>`), and atomically swaps the `AtomicReference<ShardSnapshot>` used by incoming queries.
5. **Size-Tiered Compaction & Grace-Period GC**:
   - Background compaction on the shard-owning `indexer-worker` merges multiple small segments into a larger immutable segment, expunging tombstoned documents and updating `shard_manifests` atomically. Old segments remain in MinIO for a grace window before garbage collection so active readers finish without `404` errors.

```mermaid
sequenceDiagram
    participant Ram as RamSegmentBuffer
    participant MinIO as MinIO (oozly-index)
    participant PG as Postgres (shard_manifests)
    participant Node as Search Shard Node

    Ram->>MinIO: Upload immutable seg-0042 blobs + checksums
    Note over MinIO,PG: Readers still see gen-10 (seg-0042 invisible)
    Ram->>PG: TX: CAS shard_manifests gen 10 -> 11 + doc_registry + Outbox
    Ram->>MinIO: Write immutable manifests/gen-11.json
    Ram->>Node: Kafka index.segment.published (shardId, gen=11)
    Node->>MinIO: Fetch seg-0042 (cached local NVMe) + verify SHA-256
    Node->>Node: Atomic swap IndexReader snapshot to gen-11
```

---

## 3. Alternatives Considered

| Option | Pros | Cons | Verdict |
| :--- | :--- | :--- | :--- |
| **Mutable B-Tree / In-Place Postings Files** | No background compaction step | Heavy write amplification, reader/writer locking, fragile crash recovery, hard to replicate via S3/MinIO | **Rejected** |
| **Index directly on `search-shard-node` local disk without MinIO** | Simpler initial single-node prototype | Node failure loses index state; scaling read replicas requires duplicating indexing CPU or shipping local disks | **Rejected** |
| **Immutable Segments in MinIO + Versioned Manifests** | Zero-lock reads, trivial read-replica hydration, crash-safe atomic commits, natural object caching | Requires tombstone tracking, periodic compaction, and orphan segment garbage collection | **Accepted** |

---

## 4. Consequences

### Positive

- **Crash-Safe by Default**: A crash during segment creation or MinIO upload leaves `shard_manifests` untouched; orphan files are never visible to search nodes and are cleaned up asynchronously.
- **Horizontal Read Scaling**: Adding a `search-shard-node` replica only requires hydrating immutable segments from MinIO—no re-indexing or lock coordination.
- **Zero-Downtime Querying**: In-flight BM25 queries hold a reference to the prior immutable `ShardSnapshot` until completion while new queries immediately use the newly promoted generation.

### Negative / Tradeoffs & Mitigations

- **Read Amplification Before Compaction**: Too many unmerged L0 segments slow down multi-segment DAAT query execution.
  - *Mitigation*: Enforce bounded L0 segment count triggers in size-tiered compaction and monitor `oozly_shard_segment_count` in Prometheus/Grafana.
- **Storage Bloat from Tombstones and Orphans**: Re-crawls leave superseded documents and aborted uploads in MinIO.
  - *Mitigation*: Compaction reclaims tombstones when ratio thresholds exceed limits (e.g., 20%), and a scheduled GC sweep deletes unreferenced objects only after both grace TTL expiration and manifest non-membership verification.
