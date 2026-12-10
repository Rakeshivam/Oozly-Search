# Oozly Search Data Flow and Lifecycle

This document traces the end-to-end data flows in Oozly Search across three primary pipelines:

1. **Crawl, Fetch, and Link Extraction Pipeline** (Seed/Discovery -> Robots & SSRF Checks -> `PageFetchedEvent`)
2. **Indexing, Segment Publication, and Compaction Pipeline** (Buffer -> Immutable Segment -> Search Node Activation)
3. **Query Execution Pipeline** (User Query -> Scatter-Gather -> Top-K BM25 Merge)

---

## 1. End-to-End Crawl, Fetch, and Indexing Sequence

```mermaid
sequenceDiagram
    autonumber
    participant Coord as Crawler Coordinator
    participant PG_C as Postgres (crawler)
    participant Redis as Redis (Robots and Host Locks)
    participant Kafka as Apache Kafka
    participant Fetch as Fetcher Worker
    participant MinIO as MinIO / S3
    participant Index as Indexer Worker
    participant PG_I as Postgres (indexer)
    participant Shard as Search Shard Node

    Coord->>PG_C: Claim due frontier URLs by domain with lease_expires_at
    Coord->>PG_C: Insert crawl.url.scheduled into outbox_events (same TX)
    Coord->>Kafka: Outbox relay publishes crawl.url.scheduled

    Kafka->>Fetch: Deliver crawl.url.scheduled
    Fetch->>Coord: Send worker heartbeat while lease active
    Fetch->>Redis: Check cached robots.txt and acquire per-host concurrency slot
    alt Disallowed by robots or SSRF policy
        Fetch->>Kafka: Publish crawl.fetch.outcome (BLOCKED)
    else Host rate-limited / Retry-After active
        Fetch->>Kafka: Publish crawl.fetch.outcome (DEFERRED with nextFetchAt)
    else Allowed to fetch
        Fetch->>Fetch: Validate DNS and IP against SSRF rules (per redirect hop)
        Fetch->>Fetch: HTTP GET with ETag / If-Modified-Since and static HTML link extraction
        Fetch->>MinIO: Store compressed raw snapshot if enabled (oozly-raw)
        Fetch->>Kafka: Publish PageFetchedEvent (doc.page.fetched, keyed by shardId)
        Fetch->>Kafka: Publish crawl.links.discovered and crawl.fetch.outcome
    end

    Kafka->>Coord: Consume crawl.links.discovered and crawl.fetch.outcome (dedup + depth/page limits)
    Kafka->>Index: Consume PageFetchedEvent (partition == shardId)
    Index->>PG_I: Check inbox_processed_events and doc_registry epoch/hash
    alt New or modified content
        Index->>Index: Tokenize and buffer into RamSegmentBuffer
        Note over Index: On flush threshold (docs, RAM, or time)
        Index->>Index: Build sorted TermDict, Postings, Norms, Stored, Tombstones
        Index->>MinIO: Upload immutable segment files + SHA-256 metadata
        Index->>PG_I: TX: Update doc_registry, shard_manifests (CAS), outbox_events
        Index->>MinIO: Write immutable manifest gen-N.json
        Index->>Kafka: Publish index.segment.published
        Kafka->>Shard: Notify shard replicas of generation N
        Shard->>MinIO: Download missing segments and verify checksums
        Shard->>Shard: Atomically swap active IndexReader snapshot
    end
```

---

## 2. Crawl Frontier State Machine and Failure Recovery

Every candidate URL tracked in `crawler.crawl_frontier` moves through explicit, durable states so worker crashes never lose URLs or silently drop work.

```mermaid
stateDiagram-v2
    [*] --> PENDING : Seeded or discovered link (within depth and domain caps)
    PENDING --> LEASED : Coordinator assigns lease_owner and lease_expires_at
    LEASED --> LEASED : Worker heartbeat extends lease_expires_at
    LEASED --> FETCHED : Fetch success (2xx or 304 Not Modified)
    LEASED --> PENDING : Lease expired (worker crash) or Retry-After / transient 5xx backoff
    LEASED --> FAILED : Retries exhausted (routed to DLQ)
    LEASED --> BLOCKED : Disallowed by robots.txt, SSRF policy, domain policy, or permanent 4xx
    FETCHED --> PENDING : Recrawl interval elapsed
```

### Crawl Politeness, Conditional Fetch, and Deduplication Mechanics

- **URL Normalization & Canonicalization**: Lowercase scheme/host, strip default ports (`:80`, `:443`), resolve dot segments, sort or filter tracking query parameters (`utm_*`, `fbclid`, etc.), remove fragments (`#...`), and normalize trailing slash rules before computing `docId = SHA-256(canonicalUrl)`.
- **Domain-Based Scheduling & Concurrency Limits**: `crawler-coordinator` schedules eligible URLs respecting per-domain next-fetch windows and max concurrent leases per host, while `fetcher-worker` enforces per-host request throttling and `Crawl-delay` / `Retry-After` delays backed by Redis (falling back cleanly to local/PostgreSQL domain policy if Redis is temporarily unavailable).
- **Robots.txt Caching**: `fetcher-worker` caches parsed `robots.txt` policies in Redis/memory with explicit TTL expiry, identifying itself with a descriptive `User-Agent` (e.g., `OozlyBot/1.0 (+https://oozly.search/bot)`).
- **Conditional Requests & Deduplication**: Frontier rows track `last_etag`, `last_modified`, and `last_content_hash`. Re-crawls attach `If-None-Match` and `If-Modified-Since` headers; `304 Not Modified` updates recrawl timestamps without re-emitting duplicate document content.

---

## 3. Immutable Segment Structure and Indexing Flow

Inside `indexer-worker` (activated in the indexing phase after the crawler foundation), each assigned shard maintains an in-memory `RamSegmentBuffer` powered by `oozly-core`.

```mermaid
flowchart LR
    Doc["PageFetchedEvent"] --> Analyze["Analyzer (Normalize, Tokenize, Stem)"]
    Analyze --> RamBuf["RamSegmentBuffer (Inverted Postings in RAM)"]
    RamBuf -->|Threshold Reached| Sort["Sort Term Dictionary and Delta-Encode Postings"]
    Sort --> Files["Write Immutable Segment Files"]

    subgraph SegmentFiles["Segment Directory: seg-UUID"]
        Meta["segment.meta (Checksums and Stats)"]
        TIdx["terms.idx (In-Memory Prefix Index)"]
        TDict["terms.dict (Sorted Terms and Offsets)"]
        Post["postings.bin (Delta DocID + TF + Skips)"]
        Norms["norms.bin (Field Lengths for BM25)"]
        Stored["stored.bin (URL, Title, Snippet Text)"]
        Tomb["tombstones.bin (Superseded LocalDocIDs)"]
    end

    Files --> SegmentFiles
    SegmentFiles --> Upload["Upload to MinIO (Write-Once)"]
    Upload --> Commit["Postgres CAS Commit: shard_manifests + Outbox"]
```

### Segment Update, Deletion, and Compaction Flow

1. **Updates as Tombstone + Append**: Segments are never edited in place. When an existing `docId` arrives with a newer `eventEpoch` and changed `contentHash`:
   - `indexer-worker` looks up `(previousSegmentId, previousLocalDocId)` in `indexer.doc_registry`.
   - It records a tombstone entry targeting `(previousSegmentId, previousLocalDocId)` in the new generation's delta tombstone artifact.
   - It appends the new document version into the active `RamSegmentBuffer`.
2. **Tiered Compaction**:
   - Over time, small L0 segments accumulate and tombstones fragment postings lists.
   - A background compaction pass (executed on the same shard-owning `indexer-worker` to preserve single-writer semantics) selects candidate segments using a size-tiered policy (for example, merging when >= 4 segments share a size tier or tombstone ratio exceeds a configured threshold such as 20%).
   - `SegmentMerger` in `oozly-core` performs a k-way merge-sort over sorted term dictionaries, skips tombstoned `localDocId`s, recomputes contiguous `localDocId`s, and writes one consolidated immutable segment.
   - Postgres `shard_manifests` atomically swaps `[segA, segB, segC, segD]` for `[segMerged]` in a new manifest generation `G+1`.
   - Old unreferenced segments remain in MinIO for a configurable grace TTL (e.g., 15 minutes) so active queries on `search-shard-node` finish cleanly before garbage collection deletes obsolete segment objects.

---

## 4. Distributed Query Execution Flow

```mermaid
sequenceDiagram
    autonumber
    participant User as Next.js Search UI
    participant GW as Query Gateway
    participant Redis as Redis Query Cache
    participant Shard0 as Search Node (Shards 0..7)
    participant Shard1 as Search Node (Shards 8..15)

    User->>GW: GET /api/v1/search?q=distributed+bm25&page=1&size=10
    GW->>GW: Rate-limit check and input validation
    GW->>GW: Parse AST and normalize query terms (oozly-core)
    GW->>Redis: Lookup query cache key (normalizedQuery + shardEpochDigest)
    alt Cache Hit
        Redis-->>GW: Return cached Top-K response
        GW-->>User: 200 OK (results, cached=true)
    else Cache Miss
        par Scatter across all 16 shards (bounded timeout)
            GW->>Shard0: POST /internal/shards/search (AST, topK)
            GW->>Shard1: POST /internal/shards/search (AST, topK)
        end
        Shard0-->>GW: Top-K hits (docId, bm25Score, title, url, snippet)
        Shard1-->>GW: Top-K hits (docId, bm25Score, title, url, snippet)
        GW->>GW: Merge shard Top-K heaps by BM25 score
        GW->>Redis: Store response with short TTL
        GW-->>User: 200 OK (results, totalHitsEstimate, degradedShards=[])
    end
```

### Partial Availability and Timeout Semantics

- **Hard Per-Shard Timeout**: `query-gateway` enforces a strict deadline (e.g., 150-250 ms internal shard budget) per scatter request.
- **Graceful Degradation**: If 15 of 16 shards respond before the deadline and 1 shard times out or trips its circuit breaker, `query-gateway` merges available hits and sets `"partial": true` and `"degradedShardCount": 1` in response metadata rather than failing the entire user query.
- **No Unbounded Deep Paging**: Pagination is bounded (e.g., max offset + limit <= 1,000) to avoid multi-megabyte Top-K scatter buffers across 16 shards.

---

## 5. Idempotency and Crash Recovery Matrix

| Pipeline Stage | Failure Scenario | Recovery / Idempotency Mechanism |
| :--- | :--- | :--- |
| `crawler-coordinator` -> Kafka | DB commit succeeds, process crashes before Kafka send | Transactional Outbox row remains `published_at IS NULL`; relay retries until broker acks |
| `fetcher-worker` crash mid-fetch | URL stays `LEASED` in PostgreSQL | Coordinator lease reaper resets expired `LEASED` rows (whose heartbeat stopped) back to `PENDING` with backoff |
| Duplicate `PageFetchedEvent` delivery | Kafka at-least-once redelivery | `indexer.inbox_processed_events` dedups by `(consumer_group, event_id)`; `doc_registry.last_event_epoch` ignores stale epochs |
| `indexer-worker` crash during flush | Orphan segment files uploaded to MinIO without manifest commit | Search nodes only load segments listed in committed `shard_manifests`; orphan blobs are ignored and swept by GC |
| `search-shard-node` restart | Missed Kafka `index.segment.published` events during downtime | On startup, node queries `indexer-worker` manifest endpoint (or MinIO latest committed manifest pointer) and catches up before marking `/ready` |
| Poison pill / malformed document | Repeated parser or analyzer exception | Bounded retries with exponential backoff; routed to `<topic>.dlq` after max attempts so healthy traffic is never blocked |
