# Oozly Search System Overview

> **Repository:** `Oozly-Search` | **Status:** Architecture Baseline (Pre-Implementation)
>
> **Aspirational Scale Target:** 10,000,000 indexed web documents (design target; no benchmarks have been executed yet).

## 1. Purpose and Architectural Goals

Oozly Search is an independent, distributed web search engine built from first principles in **Java 21**. Its primary objective is to crawl, parse, index, rank, and serve full-text web queries across an aspirational target corpus of **10 million documents** without delegating core search responsibilities to Elasticsearch, OpenSearch, or Solr.

### Core Architectural Principles

1. **Framework-Independent Core Libraries (`crawler-core` & `oozly-core`)**:
   - `crawler-core` encapsulates URL normalization, `robots.txt` parsing/compliance, SSRF IP/DNS validation, redirect/conditional-fetch logic, retry/politeness policies, and static HTML link extraction with zero Spring Boot dependencies.
   - `oozly-core` (indexing/search phase) will encapsulate the inverted index, term dictionary, delta-encoded postings lists, analyzer pipeline, query parser, and Okapi BM25 ranking engine with zero Spring Boot dependencies.
2. **Document-Partitioned Sharding**: The search corpus is horizontally partitioned across a fixed number of logical shards (default target: **16 logical shards**) via deterministic hashing of canonical document IDs. Every shard maintains an independent local inverted index so multi-term BM25 scoring executes locally without cross-shard postings transfers.
3. **Immutable Index Segments**: Index segments are written once, checksummed, stored durably in MinIO/S3, and promoted atomically via versioned manifests. Search nodes load immutable segments without write locks.
4. **Event-Driven Ingestion and Indexing**: Apache Kafka decouples crawl coordination, untrusted page fetching, shard-local indexing, and search-node segment refreshes.
5. **Crash Recovery and Idempotency by Construction**: Critical state transitions use PostgreSQL ACID transactions paired with the Transactional Outbox pattern, idempotent inbox/epoch checks, worker leases with heartbeats, and write-once object storage.
6. **Pragmatic Simplicity**: Start with proven, inspectable algorithms (PostgreSQL durable frontier with leases, hash-partitioned shards, DAAT BM25 scoring with skip-block posting traversal, size-tiered segment compaction) before adding premature optimizations.

---

## 2. High-Level System Architecture

```mermaid
flowchart TB
    subgraph ClientLayer["Client and Operator Plane"]
        WebUI["Next.js Search UI (TypeScript)"]
        AdminUI["Operator Diagnostics Console (TypeScript)"]
    end

    subgraph EdgePlane["Query Serving Plane"]
        Gateway["Query Gateway (Spring Boot)"]
        RedisCache["Redis (Cache, Politeness, Rate Limits)"]
        ShardNodes["Search Shard Nodes (16 Logical Shards)"]
    end

    subgraph IngestionPlane["Crawling and Indexing Plane"]
        Coordinator["Crawler Coordinator (Spring Boot)"]
        Fetcher["Fetcher Workers (crawler-core + SSRF Isolated)"]
        Kafka["Apache Kafka Event Backbone"]
        Indexer["Indexer and Compaction Workers (oozly-core)"]
    end

    subgraph StoragePlane["Durable State and Object Storage"]
        Postgres["PostgreSQL (Crawler, Indexer Schemas)"]
        MinIO["MinIO / S3 (Raw Pages, Segments, Manifests)"]
    end

    subgraph ObservabilityPlane["Observability Stack"]
        Prom["Prometheus"]
        Grafana["Grafana Dashboards and Alerts"]
    end

    WebUI -->|HTTPS REST| Gateway
    AdminUI -->|Authenticated HTTPS| Gateway
    Gateway --> RedisCache
    Gateway -->|Scatter-Gather RPC| ShardNodes
    ShardNodes -->|Load Segments and Manifests| MinIO

    Coordinator <-->|Frontier Leases and Outbox| Postgres
    Coordinator <-->|Host Coordination Cache| RedisCache
    Coordinator -->|crawl.url.scheduled| Kafka

    Kafka -->|crawl.url.scheduled| Fetcher
    Fetcher <-->|Robots Cache and Host Throttling| RedisCache
    Fetcher -->|Heartbeat and Link Discovery| Coordinator
    Fetcher -->|Raw HTML Snapshots| MinIO
    Fetcher -->|PageFetchedEvent and crawl.links.discovered| Kafka
    Kafka -->|crawl.links.discovered| Coordinator

    Kafka -->|PageFetchedEvent by shardId| Indexer
    Indexer <-->|doc_registry and shard_manifests| Postgres
    Indexer -->|Immutable Segments and Manifests| MinIO
    Indexer -->|index.segment.published| Kafka
    Kafka -->|index.segment.published| ShardNodes

    Gateway -.->|Metrics| Prom
    ShardNodes -.->|Metrics| Prom
    Coordinator -.->|Metrics| Prom
    Fetcher -.->|Metrics| Prom
    Indexer -.->|Metrics| Prom
    Prom --> Grafana
```

---

## 3. Clean Architecture and Pure-Java Core Libraries

A non-negotiable invariant of Oozly Search is that **`crawler-core` and `oozly-core` have zero Spring Boot or infrastructure framework dependencies**. Domain and engine mechanics are decoupled from transport, messaging, and persistence adapters using Clean Architecture boundaries.

```mermaid
flowchart LR
    subgraph Frameworks["Spring Boot Services and Adapters"]
        SpringCoord["crawler-coordinator (Spring Web + JPA/JDBC + Kafka)"]
        SpringFetch["fetcher-worker (Spring Kafka + Redis + HttpClient)"]
        SpringIndexer["indexer-worker (Spring Kafka + MinIO)"]
        SpringShard["search-shard-node (Spring Web + Local NVMe)"]
        SpringGateway["query-gateway (Spring Web + Redis)"]
    end

    subgraph PureLibraries["Independent Core Libraries (Pure Java 21, Zero Spring)"]
        Contracts["oozly-contracts (Events, DocId, ShardRouter)"]
        CrawlerCore["crawler-core (URL Norm, Robots, SSRF, Redirects, Links)"]
        SearchCore["oozly-core (Analyzer, Postings, Segments, BM25, DAAT)"]
    end

    SpringCoord --> Contracts
    SpringCoord --> CrawlerCore
    SpringFetch --> Contracts
    SpringFetch --> CrawlerCore
    SpringIndexer --> Contracts
    SpringIndexer --> SearchCore
    SpringShard --> Contracts
    SpringShard --> SearchCore
    SpringGateway --> Contracts
    SpringGateway --> SearchCore
```

### Why Pure-Java Core Isolation Matters

- **Fast Unit Verification**: URL canonicalization, SSRF CIDR/IPv6 checks, `robots.txt` precedence rules, redirect validation, postings compression, skip-pointer traversal, and BM25 ranking tests run in milliseconds via JUnit 5 without spinning up Spring contexts or containers.
- **Zero Lock-In**: Core libraries can be embedded inside CLI tools, JMH microbenchmarks, offline workers, or Kubernetes pods interchangeably.
- **Explicit Serialization**: Kafka event envelopes and binary segment formats remain explicit, versioned, and framework-agnostic.

---

## 4. Storage and Sharding Strategy (10M Document Design Target)

### 4.1 Logical Sharding Model

- **Document Identifier (`docId`)**: Deterministic 64-character hex digest computed from the canonicalized URL (`SHA-256(canonicalUrl)`).
- **Shard Routing**: `shardId = positiveHash(docId) % LOGICAL_SHARD_COUNT` where `LOGICAL_SHARD_COUNT = 16` by default.
- **Kafka Alignment**: Once indexing is enabled, `PageFetchedEvent` (and/or parsed indexing events) uses `shardId` as the Kafka partition key across **16 partitions**. Each `indexer-worker` instance owns a disjoint subset of partitions (shards), giving single-writer serialization per shard without distributed locks.
- **Physical Scaling**:
  - Local development: All 16 logical shards can be hosted across 1-2 `search-shard-node` processes.
  - Cluster deployment: Each `search-shard-node` pod in a Kubernetes `StatefulSet` serves 1 or more assigned shards with persistent local NVMe/PVC segment caches hydrated from MinIO.

### 4.2 Sizing Envelope (Estimated Design Targets, Unmeasured)

> **Important:** The figures below are back-of-the-envelope architectural sizing estimates used to provision storage and memory budgets. They are **not** measured benchmarks.

| Dimension | Per-Document Estimate | 10M Document Corpus Target | Per-Shard Target (16 Shards) |
| :--- | :--- | :--- | :--- |
| Compressed raw HTML (`oozly-raw`) | ~10 - 20 KB (zstd) | ~100 - 200 GB | ~6.3 - 12.5 GB |
| Extracted clean text | ~3 - 8 KB | ~30 - 80 GB | ~1.9 - 5.0 GB |
| Inverted index + norms + stored snippets (`oozly-index`) | ~1.5 - 3.5 KB | ~15 - 35 GB | ~0.9 - 2.2 GB |
| `doc_registry` metadata in PostgreSQL | ~120 bytes | ~1.2 - 2.0 GB (with indexes) | ~75 - 125 MB |

At roughly **1 - 2.2 GB of index artifacts per shard**, each `search-shard-node` can keep hot term dictionaries (`terms.idx`) and skip tables resident in memory while memory-mapping or caching postings blocks on local NVMe storage.

### 4.3 Distributed IDF Consideration

With uniform hash partitioning across 16 shards (~625,000 docs/shard at 10M scale), local term document frequencies (`df_local / N_local`) approximate global corpus frequencies (`df_global / N_global`) for common and mid-frequency terms.

- **Initial Design (v1)**: Single-round-trip scatter-gather using local shard BM25 IDF (`log(1 + (N - df + 0.5) / (df + 0.5))`). This halves network latency compared to 2-phase distributed IDF.
- **Extension Path**: If relevance evaluations reveal IDF skew on rare terms or asymmetric shards, `query-gateway` can optionally execute a lightweight pre-flight term-DF aggregation phase or consume periodic global DF sketches without altering the immutable segment format.

---

## 5. Deployment Topology (Local Docker vs. Kubernetes)

```mermaid
flowchart LR
    subgraph LocalDev["Local Development (Docker Compose)"]
        DCApps["Spring Boot Services + Next.js"]
        DCInfra["Single-Node Postgres, Kafka, Redis, MinIO, Prom/Grafana"]
        DCApps --> DCInfra
    end

    subgraph K8sProd["Production-Style Kubernetes Cluster"]
        Ingress["Ingress / Load Balancer"]
        WebDeploy["Deployment: web (Next.js)"]
        GWDeploy["Deployment: query-gateway (HPA)"]
        ShardSTS["StatefulSet: search-shard-node (PVC Cache)"]
        CrawlDeploy["Deployments: crawler-coordinator, fetcher-worker (Egress NetPol)"]
        IndexSTS["StatefulSet or Deployment: indexer-worker (16 Partitions)"]
        DataTier["Managed/Clustered Postgres, Kafka, Redis, MinIO/S3"]

        Ingress --> WebDeploy
        Ingress --> GWDeploy
        WebDeploy --> GWDeploy
        GWDeploy --> ShardSTS
        ShardSTS --> DataTier
        CrawlDeploy --> DataTier
        IndexSTS --> DataTier
    end
```

---

## 6. Component Summary

| Component | Runtime / Language | Primary Responsibilities | Key Dependencies |
| :--- | :--- | :--- | :--- |
| `oozly-contracts` | Pure Java 21 JAR | Canonical URL/docId hashing, shard routing, `PageFetchedEvent` and crawl/index contracts | JDK 21 standard library |
| `crawler-core` | Pure Java 21 JAR | URL normalization, `robots.txt` compliance, SSRF IP validation, redirects, conditional requests, HTML link extraction | JDK 21, Jsoup (static DOM only), zero Spring |
| `oozly-core` | Pure Java 21 JAR | Tokenization, BM25, postings compression, immutable segments, compaction, query AST | JDK 21 standard library only |
| `crawler-coordinator` | Java 21 + Spring Boot | Seed ingestion, PostgreSQL frontier, domain-based scheduling, worker leases, heartbeats, lease recovery | PostgreSQL (`crawler`), Redis, Kafka |
| `fetcher-worker` | Java 21 + Spring Boot + `crawler-core` | Robots cache, per-host throttling, SSRF-safe HTTP fetching, link extraction, `PageFetchedEvent` emission | Kafka, Redis, MinIO (`oozly-raw`, optional) |
| `indexer-worker` | Java 21 + Spring Boot + `oozly-core` | Shard-partitioned ingestion, segment flushing, tombstones, tiered compaction | Kafka, PostgreSQL (`indexer`), MinIO (`oozly-index`) |
| `search-shard-node` | Java 21 + Spring Boot + `oozly-core` | Segment hydration from MinIO, atomic snapshot swapping, DAAT BM25 shard search | MinIO, Kafka, local NVMe/PVC |
| `query-gateway` | Java 21 + Spring Boot | Query parsing, Redis caching, rate limiting, scatter-gather Top-K merge | Redis, `search-shard-node` |
| `apps/web` | Next.js + TypeScript | Search interface, snippet display, operator diagnostics console | `query-gateway` |

---

## 7. Related Documentation

- [Data Flow and Lifecycle](data-flow.md)
- [Service Boundaries and Ownership](service-boundaries.md)
- [Security Model](security-model.md)
- [ADR-001: Search Engine From Scratch](../adr/ADR-001-search-engine-from-scratch.md)
- [ADR-002: Immutable Index Segments](../adr/ADR-002-immutable-index-segments.md)
- [ADR-003: Event-Driven Pipeline](../adr/ADR-003-event-driven-pipeline.md)
- [Implementation Roadmap](../roadmap.md)
