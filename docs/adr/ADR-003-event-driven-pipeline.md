# ADR-003: Event-Driven Ingestion and Indexing Pipeline on Apache Kafka

- **Status:** Accepted
- **Date:** 2026-12-10
- **Deciders:** Principal Architecture / Oozly Search Core Engineering

---

## 1. Context

Oozly Search coordinates slow, bursty, failure-prone external HTTP crawling with HTML extraction, stateful per-shard index construction, and asynchronous search-node cache invalidation across an aspirational **10 million document** corpus.

Synchronous RPC chaining (`coordinator -> fetcher -> indexer -> search-node`) introduces severe failure coupling:
- Slow external websites or transient DNS failures stall crawl scheduling and waste worker threads.
- Re-indexing or schema evolution requires re-crawling unless intermediate fetched artifacts (`PageFetchedEvent` and raw snapshots) are decoupled.
- Backpressure during bulk seed crawls can overwhelm downstream indexers and cause cascading timeouts.

---

## 2. Decision

We will connect all asynchronous crawl, fetch, indexing, and segment-publication stages using **Apache Kafka** as the durable event backbone, paired with **Transactional Outbox** and **Idempotent Consumer** semantics:

1. **Topic-Based Stage Decoupling**:
   - `crawl.url.scheduled` -> `fetcher-worker`
   - `crawl.links.discovered` and `crawl.fetch.outcome` -> `crawler-coordinator`
   - `doc.page.fetched` (`PageFetchedEvent`, partitioned by `shardId`) -> `indexer-worker` (activated in indexing phase)
   - `index.segment.published` (partitioned by `shardId`) -> `search-shard-node`
2. **Partition-Aligned Shard Ownership**:
   - `doc.page.fetched` uses `shardId` (`0..15`) as its Kafka partition key across 16 partitions. Kafka consumer group rebalance assigns each shard partition to a single active `indexer-worker` instance at a time, serializing segment writes per shard cleanly.
3. **Transactional Outbox for Atomic DB + Event Writes**:
   - Services that persist PostgreSQL state (`crawler-coordinator`, `indexer-worker`) write domain state changes and `outbox_events` rows inside the **same ACID transaction**, avoiding dual-write drift between PostgreSQL and Kafka.
4. **Idempotent Consumers & Dead Letter Queues**:
   - Consumers tolerate at-least-once delivery via `inbox_processed_events` deduplication (`(consumer_group, event_id)`), monotonic `eventEpoch` guards in `doc_registry`, deterministic `docId` keys, and bounded retry -> `<topic>.dlq` routing for poison messages.

```mermaid
flowchart LR
    PG["PostgreSQL Domain TX + outbox_events"] -->|Outbox Relay| Kafka["Apache Kafka Topic (16 Partitions)"]
    Kafka -->|At-Least-Once Delivery| Consumer["Service Consumer"]
    Consumer -->|Dedup Check| Inbox["inbox_processed_events"]
    Consumer -->|Success| Domain["Apply Idempotent State Update"]
    Consumer -->|Retries Exhausted| DLQ["Dead Letter Topic (.dlq)"]
```

---

## 3. Alternatives Considered

| Option | Pros | Cons | Verdict |
| :--- | :--- | :--- | :--- |
| **Synchronous HTTP/gRPC Pipeline** | Simple local call trace | Tight temporal coupling, backpressure cascades, lost work on restarts | **Rejected** |
| **PostgreSQL Table-Polling Queues Everywhere** | One fewer infrastructure component | High DB polling I/O at 10M crawl/index scale, poor fan-out to search node replicas, mixes OLTP state with streaming log | **Rejected** |
| **RabbitMQ / Classic AMQP Broker** | Flexible routing keys | Lacks Kafka's partitioned immutable log semantics and deterministic shard-partition affinity | **Rejected** |
| **Apache Kafka + Outbox + Idempotent Inbox** | Natural shard-partition affinity, replayability, clean backpressure buffering, strong failure isolation | Requires outbox/inbox tables, partition skew awareness, and DLQ tooling | **Accepted** |

---

## 4. Consequences

### Positive

- **Backpressure Absorption**: If downstream indexing slows down during heavy compaction, `PageFetchedEvent` buffers safely in Kafka without stalling `fetcher-worker` or failing frontier leases.
- **Replay & Re-indexing**: Retaining compressed raw pages in MinIO (`oozly-raw`) and retained `PageFetchedEvent` messages in Kafka simplifies re-indexing when tokenizer or ranking rules evolve.
- **Single-Writer Shard Guarantee**: Kafka partition ownership naturally pairs with `shardId` without implementing ZooKeeper/etcd distributed writer locks.

### Negative / Tradeoffs & Mitigations

- **Eventual Search Visibility**: Documents become searchable only after `PageFetchedEvent` ingestion, segment flush, MinIO upload, and `search-shard-node` refresh (seconds rather than synchronous commit).
  - *Mitigation*: Configure bounded flush age thresholds and track end-to-end indexing freshness latency in Prometheus.
- **Kafka Consumer Rebalance Overlap**: During rolling deploys, two workers can briefly process overlapping uncommitted offsets.
  - *Mitigation*: All shard and frontier commits enforce `inbox_processed_events`, lease checks, `eventEpoch` monotonicity, and PostgreSQL CAS checks so duplicate or stale writes are harmlessly rejected.
- **Hot Domain Partition Skew**: Partitioning `crawl.url.scheduled` by domain would stall workers on massive sites.
  - *Mitigation*: Partition `crawl.url.scheduled` by `urlHash` and enforce domain politeness externally via coordinator domain scheduling and Redis host throttling.
