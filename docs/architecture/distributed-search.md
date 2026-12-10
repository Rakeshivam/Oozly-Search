# Oozly Search — Distributed Indexing and Querying Architecture

> **Default Initial Topology:** `3` Logical Shards (`0, 1, 2`) with multi-replica serving per shard.
> **Consistency Model:** At-least-once Kafka delivery + idempotent consumers + PostgreSQL CAS durable commits + MinIO immutable artifacts + reconciliation (no false "global exactly-once" claims across external systems).

---

## 1. Distributed Component Architecture

```mermaid
flowchart TB
    User["Client / Search UI"] --> QC["Query Coordinator (8086)"]
    QC -->|Global Ranking & Explanations| Rank["Ranking Service (8087)"]
    QC -->|Healthy Replica Lookup| IM["Index Manager (8085)"]
    QC -->|Phase 1 Stats & Phase 2 Candidates| Shards["Replicated Search Shard Nodes (0a/0b, 1a/1b, 2a/2b)"]

    Coord["Crawler Coordinator (8081)"] -->|crawl.url.scheduled| Kafka["Apache Kafka (3 Partitions)"]
    Kafka --> Fetch["Fetcher Workers (8082)"]
    Fetch -->|doc.page.fetched| Kafka
    Kafka --> DocProc["Processing Workers (8083)"]
    DocProc -->|doc.processed by shardId| Kafka

    Kafka -->|doc.processed + retry + dlq| Idx["Indexing Workers (8084)"]
    Idx -->|Upload Immutable Segments| MinIO["MinIO / S3 (oozly-index)"]
    Idx -->|index.segment.built| Kafka
    Kafka --> IM
    IM <-->|CAS Manifests & Replica Health| PG["PostgreSQL (indexmgr)"]
    IM -->|Manifest JSON| MinIO
    IM -->|index.generation.published| Kafka
    Kafka --> Shards
    Shards -->|Replicate Segments & Manifests| MinIO
    Shards -->|Heartbeat & Health| IM
```

---

## 2. Kafka Reliability & Delivery Semantics

We explicitly **do not** claim distributed exactly-once processing across Kafka, PostgreSQL, and MinIO/S3. Instead, correctness relies on four concrete mechanisms:

1. **Versioned Event Envelopes**: Every message uses `EventEnvelope<T>` (`eventId`, `eventType`, `schemaVersion`, `occurredAt`, `partitionKey`, `traceId`, `payload`).
2. **Stable Partition Keys**:
   - Crawl URLs partition by `urlHash` (`SHA-256(canonicalUrl)`).
   - Processed documents, built segments, and published generations partition by `shardId` (`0..2`).
3. **Idempotent Consumers & Transactional Outbox**:
   - Every stateful consumer records `eventId` inside `inbox_processed_events` (`ON CONFLICT DO NOTHING`) inside the same PostgreSQL transaction that writes domain state and `outbox_events`.
   - Content-addressed segment/raw object keys in MinIO make uploads idempotent across retries.
4. **Retry Topics, Dead Letter Queues & Consumer Lag Monitoring**:
   - Transient failures route to `<topic>.retry.1` -> `<topic>.retry.2` with bounded backoff headers (`x-oozly-retry-attempt`, `x-oozly-next-attempt-at`) before falling into `<topic>.dlq`.
   - `KafkaConsumerLagMonitor` queries broker committed vs end offsets and exposes `oozly_kafka_consumer_lag` gauges to Prometheus.
5. **Replay & Reconciliation**:
   - `index-manager` tracks `shard_current_generation` vs replica `loaded_generation` and triggers reconciliation notifications or MinIO-backed shard replay jobs (`index.replay.requested`) whenever drift or stale replicas are detected.

---

## 3. Distributed Query Flow (2-Phase Global BM25 + Cancellation)

```mermaid
sequenceDiagram
    autonumber
    participant Client as Search Client
    participant QC as Query Coordinator
    participant IM as Index Manager
    participant S0 as Shard 0 Healthy Replica
    participant S1 as Shard 1 Backup Replica
    participant S2 as Shard 2 Healthy Replica
    participant Rank as Ranking Service

    Client->>QC: GET /api/v1/search?q=bm25&partialPolicy=ALLOW_PARTIAL
    QC->>IM: Fetch healthy replicas for shards 0, 1, 2
    par Phase 1: Parallel Shard Corpus Stats
        QC->>S0: POST /internal/shards/0/stats
        QC->>S1: POST /internal/shards/1/stats (failover if primary down)
        QC->>S2: POST /internal/shards/2/stats
    end
    QC->>QC: Merge into GlobalCorpusStats (N, avgdl, global df)
    par Phase 2: Parallel Candidate Generation (with queryId & timeout)
        QC->>S0: POST /internal/shards/0/candidates (globalStats)
        QC->>S1: POST /internal/shards/1/candidates (globalStats)
        QC->>S2: POST /internal/shards/2/candidates (globalStats)
    end
    QC->>Rank: POST /internal/rank (global candidates, profile, explain)
    Rank-->>QC: Global Top-K SearchResult + SearchExplanation
    QC-->>Client: 200 OK (hits, partial=false, respondedShards=3)
```

### Partial Failure & Cancellation Guarantees

- **Replica Failover**: If a shard's primary replica times out or returns 5xx, `query-coordinator` transparently fails over to another healthy replica for that shard before marking the shard failed.
- **Partial Failure Policies**:
  - `ALLOW_PARTIAL`: Merges available shard results and flags `partial=true` plus `failedShards` in the response.
  - `REQUIRE_ALL`: Aborts remaining requests and returns HTTP `503` if any shard fails completely.
- **Query Cancellation**: `DELETE /api/v1/search/{queryId}` (or query timeout expiry) marks the query cancelled in `query-coordinator` and propagates `/internal/shards/{shardId}/cancel/{queryId}` to shard replicas so running postings loops abort early.
