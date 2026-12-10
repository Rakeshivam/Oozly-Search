# Oozly Search Implementation Roadmap

This roadmap organizes Oozly Search delivery into incremental, testable phases designed to move cleanly from the distributed web crawler foundation and pure-Java search kernel to a Kubernetes-ready distributed search engine targeting **10 million indexed documents**.

> **Benchmark Policy:** Target corpus size (10M documents) and latency goals are **aspirational engineering objectives**, not measured results. Every performance claim must follow an actual recorded benchmark run in `benchmarks/`.

---

## Phase Progression Overview

```mermaid
flowchart LR
    P0["Phase 0: Architecture and ADRs"] --> P1["Phase 1: Distributed Web Crawler Foundation"]
    P1 --> P2["Phase 2: Pure Java Search Core (oozly-core)"]
    P2 --> P3["Phase 3: Segments, MinIO, and Shards"]
    P3 --> P4["Phase 4: Query Gateway and Next.js UI"]
    P4 --> P5["Phase 5: K8s, Observability, and Scale Benchmarks"]
```

---

## Phase 0 — Architecture and Governance Baseline (Completed)

- **Scope**: System overview, end-to-end data flows, bounded contexts, security threat model, ADRs (001-003), roadmap, and contributor workflow.
- **Exit Criteria**: All core architectural documents reviewed and accepted prior to writing application code.

---

## Phase 1 — Distributed Web Crawler Foundation (`crawler-core`, `crawler-coordinator`, `fetcher-worker`)

### Deliverables

1. Root Maven multi-module `pom.xml` (Java 21, JUnit 5, Testcontainers) and `oozly-contracts` (`PageFetchedEvent`, `CrawlUrlScheduledEvent`, `CrawlLinksDiscoveredEvent`, `CrawlFetchOutcomeEvent`, `DocIdGenerator`, `ShardRouter`).
2. Local infrastructure Docker Compose stack (`deploy/docker/docker-compose.yml`: PostgreSQL, Kafka, Redis, MinIO, Prometheus, Grafana).
3. Pure-Java `crawler-core` library (zero Spring Boot dependencies):
   - URL normalization & canonicalization
   - SSRF validator (IPv4/IPv6 loopback, private, link-local, cloud metadata, CGNAT, IPv4-mapped IPv6, pre-connect DNS validation)
   - `robots.txt` parser and compliance evaluator (`User-Agent: OozlyBot/...`, `Crawl-delay`)
   - Redirect loop/hop-limit handler with hop-by-hop SSRF + robots revalidation
   - Conditional HTTP headers (`ETag` / `If-Modified-Since` / `304 Not Modified`), `Retry-After`, and exponential backoff calculator
   - Static HTML link, title, and text extraction (never executes JavaScript)
   - Crawl depth and per-domain/global page limits
4. `crawler-coordinator` (Spring Boot + PostgreSQL + Flyway + Kafka):
   - Seed URL ingestion, durable `crawl_frontier`, URL deduplication, domain-based scheduling, worker lease allocation, heartbeat extension endpoint, and expired-lease crash recovery
   - Transactional Outbox + Idempotent Inbox consumers for `crawl.links.discovered` and `crawl.fetch.outcome`
5. `fetcher-worker` (Spring Boot + `crawler-core` + Redis + Kafka):
   - SSRF-hardened HTTP client with IP pinning and bounded response size/timeouts
   - Redis-backed `robots.txt` caching with expiry and per-host concurrency/rate throttling
   - Periodic lease heartbeats and structured `PageFetchedEvent` emission

### Verification Gate

- Unit & integration test suites covering: URL normalization, redirects, robots compliance, SSRF protection, duplicate URLs, retries, host concurrency, and worker crash recovery.
- Controlled crawl smoke test verifying `PageFetchedEvent` messages emitted cleanly to Kafka without starting indexing yet.

---

## Phase 2 — Pure-Java Search Core (`oozly-core`)

### Deliverables

1. Pure-Java `oozly-core` MVP (zero Spring dependencies):
   - Deterministic `Analyzer` (lowercase, Unicode normalization, punctuation tokenization, stop words, stemmer)
   - In-memory `RamSegmentBuffer` and binary immutable `SegmentWriter` / `SegmentReader`
   - Delta + VarInt `PostingsCodec` with fixed-interval skip pointers and `DocIdSetIterator`
   - Forward `StoredDocCodec`, `NormsCodec`, and `TombstoneSet`
   - `QueryParser` (term, implicit/explicit `AND`/`OR`, phrase queries) + DAAT executor + Okapi `BM25Similarity`
   - `SegmentMerger` for k-way segment compaction

### Verification Gate

- Unit test suite covering codec round-trips, skip-block `advance()` edge cases, tombstone filtering, segment merging correctness, and hand-verified BM25 scoring math.
- Maven build check verifying zero Spring imports in `crawler-core` and `oozly-core`.

---

## Phase 3 — Distributed Indexing & Shard Serving (`indexer-worker`, `search-shard-node`)

### Deliverables

1. `oozly-infra-common` with shared Outbox relay, `InboxDeduplicator`, and MinIO object adapter.
2. `indexer-worker`:
   - Flyway migrations for `indexer` schema (`doc_registry`, `shard_manifests`, `segment_catalog`, `outbox_events`, `inbox_processed_events`)
   - Kafka consumer for `PageFetchedEvent` (`doc.page.fetched`) partitioned by `shardId`
   - Flush-to-MinIO pipeline + atomic Postgres CAS manifest promotion + `index.segment.published` emission
   - Background size-tiered compaction + grace-period orphan segment cleanup
   - Internal `/internal/shards/{shardId}/manifest` endpoint for cold-start node sync
3. `search-shard-node`:
   - Kafka `index.segment.published` listener + startup manifest catch-up
   - Local disk cache hydration + SHA-256 verification + atomic `ShardSnapshot` swap
   - Internal `/internal/shards/{shardId}/search` DAAT BM25 RPC

### Failure Scenarios & Tests

- Testcontainers integration suite (Kafka + Postgres + MinIO):
  - Duplicate `PageFetchedEvent` redelivery -> idempotent no-op
  - Stale `eventEpoch` arrival -> ignored safely
  - Simulated crash before Postgres manifest commit -> orphan MinIO blobs never served
  - Re-crawl update -> old `localDocId` tombstoned, new content searchable, compaction purges old doc

---

## Phase 4 — Query Gateway & Next.js Search / Operator UI (`query-gateway`, `apps/web`)

### Deliverables

1. `query-gateway`:
   - Public `/api/v1/search` with input bounds, Redis query cache, IP rate limiting, scatter-gather across 16 shards, per-shard circuit breakers, partial-result degradation flags, and Top-K BM25 merging
   - Authenticated `/api/v1/admin/**` diagnostics and crawl seeding endpoints
2. `apps/web` (Next.js + TypeScript):
   - Public search page with safe plain-text snippet highlighting (`<mark>` over escaped offsets, `http/https` link enforcement)
   - Operator diagnostics view (shard generations, segment counts, degraded shards, seed submission)

### Verification Gate

- End-to-end integration test: seed mock web pages -> crawl -> index -> search via `query-gateway` -> verify ranked hits and partial-shard timeout degradation.
- XSS injection tests with hostile `<script>` and `javascript:` payloads in crawled titles/URLs.

---

## Phase 5 — Observability, Kubernetes, and 10M-Scale Benchmarking

### Deliverables

1. Prometheus metrics (`/actuator/prometheus`) and Grafana dashboards (`deploy/observability/`) covering:
   - Query p50/p95/p99 latency, cache hit ratio, shard timeout rate
   - Kafka consumer lag per topic/partition, DLQ message rate
   - Segment count per shard, compaction duration, tombstone ratio, crawl frontier depth
2. Kubernetes manifests (`deploy/k8s/`):
   - `StatefulSet` for `search-shard-node` with PVC segment caches
   - `Deployment` + HPA for `query-gateway` and `fetcher-worker`
   - Least-privilege `NetworkPolicy` isolating `fetcher-worker` egress
3. Benchmark Harness (`benchmarks/`):
   - JMH microbenchmarks for postings decompression, skip traversal, and BM25 scoring
   - Multi-million-document synthetic/public corpus ingestion and load test harness validating stability, memory footprint, compaction lag, and query latency progression toward the **10M document** benchmark target.

### Verification Gate

- Recorded benchmark reports checked into `benchmarks/` (or release notes) specifying hardware, JVM flags, corpus stats, shard count, p50/p95/p99 latency, and sustained indexing throughput.
