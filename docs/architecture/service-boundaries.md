# Oozly Search Service Boundaries and Ownership

This document defines the strict module boundaries, data ownership rules, and communication contracts across Oozly Search. Each deployable service owns its own persistent state; **cross-service SQL reads or writes are prohibited**.

---

## 1. Bounded Contexts and Dependency Graph

```mermaid
flowchart TB
    subgraph SharedLibs["Pure Java Libraries (No Spring Boot)"]
        Contracts["oozly-contracts (Events, PageFetchedEvent, DocumentProcessedEvent, DocId, ShardRouter)"]
        CrawlerCore["crawler-core (URL Norm, Robots, SSRF, Redirects, HTML Links)"]
        DocCore["document-processor-core (Safe HTML Parse, Boilerplate, Unicode, SimHash)"]
        Core["oozly-core (Index, Postings, BM25, Analyzer, Query)"]
    end

    subgraph Services["Deployable Spring Boot Services"]
        Coordinator["crawler-coordinator"]
        Fetcher["fetcher-worker"]
        DocProc["document-processor"]
        Indexer["indexer-worker"]
        SearchNode["search-shard-node"]
        Gateway["query-gateway"]
    end

    subgraph Frontend["Frontend Application"]
        NextJS["apps/web (Next.js + TypeScript)"]
    end

    Coordinator --> Contracts
    Coordinator --> CrawlerCore
    Fetcher --> Contracts
    Fetcher --> CrawlerCore
    DocProc --> Contracts
    DocProc --> DocCore
    Indexer --> Contracts
    Indexer --> Core
    SearchNode --> Contracts
    SearchNode --> Core
    Gateway --> Contracts
    Gateway --> Core

    Fetcher -->|Worker Lease Heartbeat| Coordinator
    NextJS -->|Public + Admin HTTP API| Gateway
    Gateway -->|Internal Search RPC| SearchNode
    SearchNode -->|Cold-Start Manifest Lookup| Indexer
```

---

## 2. Module and Service Responsibilities

### 2.1 `crawler-core` (Pure Java 21 Library)

- **Owns**:
  - URL normalization and canonicalization (`UrlNormalizer`, `CanonicalUrl`)
  - SSRF validation (`SsrfAddressValidator` blocking loopback, RFC1918 private, link-local, cloud metadata, CGNAT, and IPv4-mapped IPv6 addresses)
  - `robots.txt` parsing, policy evaluation, and `Crawl-delay` extraction (`RobotsPolicyParser`, `RobotsPolicy`)
  - Redirect loop / hop-limit and conditional fetch (`ETag` / `If-Modified-Since` / `304`) orchestration (`FetchPipeline`)
  - `Retry-After` parsing and exponential retry backoff calculations
  - Static HTML link, title, meta, and clean-text extraction via non-JS DOM parsing (`HtmlLinkExtractor`)
  - Crawl depth and per-domain/global page-limit policy rules
- **Explicit Exclusions**:
  - Zero Spring annotations, zero Kafka, PostgreSQL, or Redis dependencies. All network/clock/cache interactions use clean Java port interfaces.

### 2.2 `oozly-core` (Pure Java 21 Library — Search & Index Engine)

- **Owns**:
  - Text analysis (`Analyzer`, normalization, tokenization, stop words, deterministic stemming)
  - Binary index format (`SegmentWriter`, `SegmentReader`, `TermDictionary`, `PostingsList`, `BlockSkipIndex`, `NormsCodec`, `StoredDocCodec`, `TombstoneSet`)
  - Segment merging (`SegmentMerger`)
  - Query parsing and scoring (`QueryParser`, Boolean/Phrase AST, DAAT execution, `BM25Similarity`)
- **Explicit Exclusions**:
  - Zero Spring annotations (`@Service`, `@Component`, `@Configuration`), zero Spring Data/Web imports.
  - Zero Kafka, PostgreSQL, Redis, or AWS/MinIO SDK dependencies.

### 2.3 `oozly-contracts` (Pure Java 21 Library)

- **Owns**:
  - Canonical URL hashing and deterministic `docId` calculation (`SHA-256(canonicalUrl)`)
  - Consistent `ShardRouter` (`shardId` mapping)
  - Versioned Kafka event envelope (`eventId`, `eventType`, `schemaVersion`, `occurredAt`, `traceId`, `payload`)
  - `PageFetchedEvent`, `CrawlUrlScheduledEvent`, `CrawlLinksDiscoveredEvent`, `CrawlFetchOutcomeEvent`, and shared internal DTO contracts

### 2.4 `crawler-coordinator` (Spring Boot Service)

- **Bounded Context**: Seed Ingestion, Durable Frontier, Domain Scheduling, and Worker Lease Authority.
- **Owns**:
  - `crawler` PostgreSQL schema (`crawl_domains`, `crawl_frontier`, `crawl_leases`, `outbox_events`, `inbox_processed_events`)
  - Seed URL ingestion API/CLI, URL deduplication, crawl depth and max-page limit enforcement
  - Domain-based scheduling (respecting host concurrency and `next_fetch_at`), worker lease assignment, heartbeat extension endpoint, and expired-lease crash recovery
- **Publishes**: `crawl.url.scheduled`
- **Consumes**: `crawl.links.discovered`, `crawl.fetch.outcome`
- **Must NOT**: Fetch external web pages directly, execute HTML parsing, or build inverted index segments.

### 2.5 `fetcher-worker` (Spring Boot Service)

- **Bounded Context**: Untrusted External Content Acquisition and Link Extraction.
- **Owns**:
  - SSRF-hardened HTTP client with custom `DnsResolver` IP pinning, bounded timeouts, response size limits, and hop-by-hop redirect re-validation via `crawler-core`
  - `robots.txt` fetch & Redis/local cache with TTL expiry (`OozlyBot` `User-Agent`)
  - Per-host request throttling & `Retry-After` enforcement backed by Redis
  - Static HTML parsing & link extraction (never executes JavaScript)
  - Periodic worker lease heartbeats to `crawler-coordinator`
  - Optional compressed raw page archival to `oozly-raw` in MinIO
- **Consumes**: `crawl.url.scheduled`
- **Publishes**: `PageFetchedEvent` (`doc.page.fetched`), `crawl.links.discovered`, `crawl.fetch.outcome`
- **Must NOT**: Access `crawler` or `indexer` PostgreSQL schemas directly, mutate index segments, or serve user queries.

### 2.6 `indexer-worker` (Spring Boot Service — Indexing Phase)

- **Bounded Context**: Shard Indexing, Manifest Authority, and Compaction.
- **Owns**:
  - `indexer` PostgreSQL schema (`doc_registry`, `shard_manifests`, `segment_catalog`, `outbox_events`, `inbox_processed_events`)
  - Write access to `oozly-index` bucket in MinIO (segment blobs + immutable generation manifests)
  - Read-only internal HTTP endpoint `/internal/shards/{shardId}/manifest` for `search-shard-node` startup/catch-up
- **Consumes**: `PageFetchedEvent` (`doc.page.fetched`, Kafka partition-aligned 1:1 with `shardId`)
- **Publishes**: `index.segment.published`
- **Must NOT**: Serve end-user queries directly or crawl external URLs.

### 2.7 `search-shard-node` (Spring Boot Service — Serving Phase)

- **Bounded Context**: Shard-Local Index Serving.
- **Owns**:
  - Local NVMe/PVC segment cache directory and active in-memory `IndexReader` snapshot registry per assigned `shardId`
  - Read-only access to `oozly-index` in MinIO
- **Consumes**: `index.segment.published`
- **Exposes**: Internal RPC `/internal/shards/{shardId}/search`, `/internal/shards/{shardId}/status`, health/readiness probes
- **Must NOT**: Write to MinIO, write to PostgreSQL, or route cross-shard user requests.

### 2.8 `query-gateway` (Spring Boot Service — Serving Phase)

- **Bounded Context**: Public Search API, Query Planning, Caching, and Diagnostics Proxy.
- **Owns**:
  - Public API (`/api/v1/search`, `/api/v1/health`) and authenticated admin proxy endpoints (`/api/v1/admin/**`)
  - Redis query cache (`search:cache:{hash}`) and client rate limits (`ratelimit:ip:{hash}`)
  - Scatter-gather fan-out, circuit breakers, shard fallback/degradation metadata, and Top-K BM25 result merging
- **Must NOT**: Hold local index segments or read PostgreSQL tables belonging to `crawler` or `indexer` directly.

### 2.9 `apps/web` (Next.js + TypeScript)

- **Bounded Context**: User Experience and Operator Console.
- **Owns**: Search UI, pagination, safe query-term highlighting, and operator dashboards consuming `query-gateway` APIs.
- **Must NOT**: Connect directly to PostgreSQL, Kafka, Redis, MinIO, or `search-shard-node`.

---

## 3. Data Ownership Matrix

| Data Store / Resource | Owning Service (Read/Write) | Allowed Consumers (Read-Only) | Notes |
| :--- | :--- | :--- | :--- |
| Postgres schema `crawler` | `crawler-coordinator` | None | Managed via `crawler-coordinator` Flyway migrations |
| Postgres schema `docproc` | `document-processor` | None | Managed via `document-processor` Flyway migrations (`document_metadata`, 4-band SimHash) |
| Postgres schema `indexer` | `indexer-worker` | None | Managed via `indexer-worker` Flyway migrations |
| MinIO `oozly-raw` | `document-processor` / `fetcher-worker` (Write) | `indexer-worker` (optional reprocess) | Write-once gzipped raw HTML payloads |
| MinIO `oozly-index` | `indexer-worker` (Write + GC) | `search-shard-node` (Read-Only) | Immutable segments and `gen-*.json` manifests |
| Redis `crawl:robots:*` & `crawl:host:*` | `fetcher-worker` / `crawler-coordinator` | None | Ephemeral cached `robots.txt` policies and host throttling state |
| Redis `search:cache:*` & `ratelimit:*` | `query-gateway` | None | Ephemeral query cache and rate limits |

---

## 4. Event Contract Governance

All Kafka topics carry a uniform JSON envelope defined in `oozly-contracts`:

| Field | Type | Purpose |
| :--- | :--- | :--- |
| `eventId` | UUID string | Globally unique ID used by `inbox_processed_events` for idempotency |
| `eventType` | String | Event discriminator (e.g., `PageFetchedEvent`) |
| `schemaVersion` | Integer | Explicit payload version for backward-compatible evolution |
| `occurredAt` | ISO-8601 UTC timestamp | Producer event timestamp |
| `partitionKey` | String | Routing key (`urlHash`, `host`, or `shardId`) |
| `traceId` | String | Distributed correlation ID propagated across logs and metrics |
| `payload` | Object | Domain-specific payload |

### Topic Topology Summary

| Topic | Partition Key | Partitions (Target) | Producer | Consumer Group(s) | DLQ Topic |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `crawl.url.scheduled` | `urlHash` | 16 | `crawler-coordinator` | `fetcher-worker-cg` | `crawl.url.scheduled.dlq` |
| `crawl.links.discovered` | `targetUrlHash` | 16 | `fetcher-worker` | `crawler-coordinator-links-cg` | `crawl.links.discovered.dlq` |
| `crawl.fetch.outcome` | `urlHash` | 16 | `fetcher-worker` | `crawler-coordinator-outcome-cg` | `crawl.fetch.outcome.dlq` |
| `doc.page.fetched` (`PageFetchedEvent`) | `shardId` | 16 | `fetcher-worker` | `document-processor-cg` | `doc.page.fetched.dlq` |
| `doc.processed` (`DocumentProcessedEvent`) | `shardId` | 16 | `document-processor` | `indexer-worker-cg` | `doc.processed.dlq` |
| `index.segment.published` | `shardId` | 16 | `indexer-worker` | `search-shard-node-cg-{replicaId}` | None (stateful catch-up via manifest endpoint) |

> **Broadcast Consumer Note:** Each `search-shard-node` replica uses a replica-scoped consumer group (or assigns only the shard partitions it hosts) so every replica holding shard `S` receives `index.segment.published` independently.
