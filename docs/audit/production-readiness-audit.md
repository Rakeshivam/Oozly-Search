# Oozly Search — Production Readiness Audit

> **Auditor Perspective:** Site Reliability Engineering (SRE) & Distributed Systems Performance Engineering  
> **Scope:** Full-stack audit across `oozly-core`, `oozly-contracts`, `crawler-core`, `document-processor-core`, `oozly-infra-common`, 8 backend microservices (`services/*`), `deploy/`, `apps/search-web`, and `apps/oozly-studio`.  
> **Project Identity Verified:** All subsystems and documentation adhere to **Oozly Search** (`com.oozly`).

---

## Executive Readiness Summary

| Dimension | Rating | Summary Assessment | Key Blocking / High Gaps |
| :--- | :---: | :--- | :--- |
| **1. Correctness** | Strong | Deterministic DocID hashing, custom positional/BM25F core, strict IR evaluation harness | Outbox claim concurrency (`SKIP LOCKED` missing under multi-instance HA) |
| **2. Data Consistency** | Solid | Transactional Outbox + Idempotent Inbox (`ON CONFLICT DO NOTHING`) + PostgreSQL CAS manifests | Non-transactional `ShardIndexingService` RAM/WAL vs PG rollback edge case |
| **3. Failure Recovery** | Solid | CRC32 WAL recovery, staging cleanup, lease reaper, replica health probing & catch-up sync | `ShardGenerationListener` lacks `.retry`/`.dlq` routing on transient MinIO failure |
| **4. Security** | Needs Hardening | Strong crawler SSRF + `PinningDnsResolver`, React XSS-safe UI, Studio HMAC RBAC | **Blocker:** Internal service RPCs (`/internal/**`, `/api/v1/admin/**`, `/api/v1/seeds`) lack service-to-service auth/mTLS |
| **5. Resource Utilization** | Moderate | Bounded Jsoup/HTTP body caps (`5 MB`), bounded analytics ring buffers (`2,000` samples) | **High:** `QueryCoordinator` uses unpooled `SimpleClientHttpRequestFactory` (`7` fresh TCP sockets/query) |
| **6. Memory Usage** | Moderate | VarInt + Delta postings compression, `trimToSize()`, auto-flush segment rotation | **High:** `InMemorySearchIndex` unbounded if `autoFlushThreshold <= 0`; `DocumentStore` loads full offset table in RAM |
| **7. Indexing Throughput** | Moderate | Segmented batch commits + content-addressed MinIO uploads + SimHash banding | Synchronous `ShardIndexingService.processDocument` flush blocks Kafka partition thread + `autoFlushDocs=25` tiny segments |
| **8. Query Latency** | Moderate | 2-phase scatter-gather with virtual threads + early query cancellation | Synchronous `/internal/cluster/routes` HTTP fetch on *every* query; tight `500ms` total vs `450ms` shard read budget |
| **9. Kafka Consumer Lag** | Needs Hardening | Manual immediate acks, bounded `.retry.1/.retry.2` + `.dlq`, Prometheus `oozly.kafka.consumer.lag` | **High:** `KafkaRetryRouter.awaitRetryBackoffIfDue` uses blocking `Thread.sleep` up to 30s on listener thread; `AdminClient` recreated every 10s |
| **10. Database Bottlenecks** | Needs Hardening | Clean schema separation (`crawler`, `docproc`, `indexer`, `indexmgr`), partial indexes on frontier & SimHash bands | Missing HikariCP tuning, missing `FOR UPDATE SKIP LOCKED` on outbox polls, single PG instance in `docker-compose.yml` |
| **11. Observability** | Solid | Micrometer/Prometheus `/actuator/prometheus` across all 9 JVMs, lag gauges, Studio 13-module SSE console | Distributed trace propagation (`traceId` in events not yet wired to Micrometer Tracing / OpenTelemetry HTTP headers) |
| **12. Deployment Reliability** | **Not Prod Ready** | Clean local `docker-compose.yml` for stateful infra (`postgres`, `redis`, `kafka`, `minio`, `prometheus`, `grafana`) | **Blocker:** No service `Dockerfile`s, no Kubernetes manifests (`Deployment`, `StatefulSet`, `HPA`, `PDB`, `NetworkPolicy`), no persistent PVC spec for `indexing-worker` WAL |

---

## Detailed Findings by Audit Dimension

### 1. Correctness & 2. Data Consistency
- **Strengths Observed:**
  - `ShardIndexingService` (`services/indexing-worker`) enforces idempotency via `OutboxInboxJdbcHelper.markInboxProcessed` and `indexer.shard_indexed_docs (shard_id, doc_id)` content SHA-256 checks.
  - `PersistentSearchEngine` (`oozly-core`) never mutates published segments in place; updates mark prior committed docs via immutable generation-scoped `.del` bitsets and swap `AtomicReference<IndexSnapshot>` with reference-counted `SnapshotLease`s so in-flight readers never see torn segments or deleted backing files.
  - `ManifestCoordinatorService` (`services/index-manager`) verifies every segment artifact exists in MinIO before performing an optimistic PostgreSQL CAS update (`WHERE shard_id = ? AND current_generation = ?`) and emitting `IndexGenerationPublishedEvent` via transactional outbox.
- **Concrete Code Findings:**
  1. **Outbox Multi-Instance Race (`HIGH`):** `OutboxInboxJdbcHelper.claimUnpublished(int limit)` and `FrontierRepository.claimUnpublishedOutbox(int limit)` select `WHERE published_at IS NULL ORDER BY created_at ASC LIMIT ?` without `FOR UPDATE SKIP LOCKED` inside an explicit claim transaction. Scaling any coordinator/worker horizontally (`replicas > 1`) will publish duplicate outbox messages on every 500ms tick.
  2. **Mixed Local Disk + DB Atomicity (`MEDIUM`):** `ShardIndexingService.processDocument` mutates local `PersistentSearchEngine` WAL/RAM buffer before the Spring `@Transactional` PostgreSQL commit completes. If Postgres throws on commit, local RAM contains the doc while DB rolls back (though next WAL replay / idempotency handles content hash safely, RAM counts drift until restart).
  3. **Segment Sync FD Leak Fixed During Audit (`FIXED`):** `ShardReplicaService.applyManifestJson` previously did not close already-opened `SegmentReader` instances if hydration or `SegmentReader.open` failed mid-loop on a later segment. Fixed during this audit by wrapping loop cleanup in `try/catch`.

### 3. Failure Recovery
- **Strengths Observed:**
  - Uncommitted docs in `wal/wal.log` replay cleanly on restart; corrupt/partial WAL tails truncate cleanly, orphan `staging/` dirs and `*.tmp` manifests purge on startup (`PersistentSearchEngine.open`).
  - `CoordinatorService.reapExpiredLeases` reclaims expired worker leases every 5s.
  - `ReplicaHealthAndReconciliationService` actively probes replicas every 5s, marks unreachable replicas `UNHEALTHY`, and triggers `/internal/shards/{shardId}/sync` if a replica lags committed generation.
- **Concrete Gaps:**
  1. **`ShardGenerationListener` Exception Handling (`HIGH`):** `services/search-shard-node/.../ShardGenerationListener.java` catches exceptions, logs an error, and returns without calling `ack.acknowledge()` or routing to a retry topic—stalling Kafka consumption for that partition until health-probe catch-up or container restart.
  2. **Ephemeral Indexing Worker Storage Risk (`BLOCKER` for K8s):** Default `oozly.indexer.data-dir: ./data/indexing-worker` stores active WAL and un-flushed segments on local pod filesystem. Without a Kubernetes `StatefulSet` PVC per shard partition, sudden pod eviction destroys un-flushed WAL tail entries already acked in Kafka!

### 4. Security
- **Strengths Observed:**
  - `SsrfAddressValidator` + `PinningDnsResolver` (`crawler-core`) block RFC1918, loopback, link-local, metadata (`169.254.169.254`, `metadata.google.internal`), CGNAT, ULA IPv6, and IPv4-mapped IPv6 (`::ffff:127.0.0.1`), pin the validated IP at socket creation, revalidate every redirect hop (max 5 hops), cap response bytes (`5 MB`), and never execute downloaded JavaScript.
  - `apps/search-web` enforces `http://`/`https://` link validation (`sanitizeExternalHttpUrl`), JSX-split highlight rendering (zero `dangerouslySetInnerHTML`), and server-only coordinator proxying.
  - `apps/oozly-studio` uses HMAC-SHA256 HTTP-only signed session cookies (`timingSafeEqual`), RBAC (`VIEWER`, `OPERATOR`, `ADMIN`), server-side service proxying, and fails closed in `NODE_ENV=production` if secrets/users are missing.
- **Concrete Gaps:**
  1. **Unauthenticated Internal & Admin Service Endpoints (`BLOCKER`):** Spring Boot services (`8081..8091`) expose `/api/v1/admin/**`, `/api/v1/seeds`, `/internal/shards/**`, and `/internal/cluster/**` without mTLS, Spring Security bearer validation, or shared-secret enforcement (even though Studio BFF sends `X-Internal-Token` when configured, backend controllers do not validate it yet).
  2. **Dev Default Credentials in YML / Compose (`HIGH`):** Clear dev credentials (`oozly_dev_password`, `oozlysecret123`, `admin_dev_password`) exist as YAML fallbacks; production Helm/Kustomize deployment must enforce mandatory secret injection and fail startup on dev defaults.

### 5. Resource Utilization, 6. Memory Usage, 7. Indexing Throughput & 8. Query Latency
- **Connection Churn (`HIGH`):** `QueryCoordinatorConfig.clusterRestClient` uses `SimpleClientHttpRequestFactory` (`java.net.HttpURLConnection` without HTTP keep-alive pool sizing). Every search performs 1 Index Manager lookup + 3 shard stats POSTs + 3 shard candidate POSTs + 1 Ranking Service POST = **8 HTTP calls per query**. Under 200+ QPS, ephemeral port exhaustion (`TIME_WAIT`) and TLS handshake overhead (once TLS is enabled) will spike P99 tail latency. Switch to pooled `Apache HttpClient 5` (`PoolingHttpClientConnectionManager`).
- **Control Plane on Critical Query Path (`HIGH`):** `QueryCoordinatorService.executeSearch` executes `fetchClusterRoutes()` synchronously over HTTP on every query rather than maintaining a 1–2 second cached routing snapshot invalidated on shard error.
- **Tiny Segment Amplification (`MEDIUM`):** `oozly.indexer.auto-flush-docs: 25` and `flush-interval: 5s` create excessive tiny segments under moderate load, accelerating manifest growth, segment-open file handle count, and merge I/O amplification until background compaction (`SegmentMerger`) catches up. Target `2,500–10,000` docs or `32–64 MB` RAM buffer per segment in production, plus background scheduled segment compaction in `ShardIndexingService` (currently `mergeAllSegments()` exists in `oozly-core`, but no `@Scheduled` compaction policy triggers it automatically in `indexing-worker`!).
- **Global DF Vocabulary Transfer (`MEDIUM`):** Phase 1 (`collectStatsInParallel`) only sends unique `analyzedTerms` in the query, keeping network payloads small (good!). However, Phase 2 (`collectCandidatesInParallel`) requests `topK * 4` candidates across all shards on filtered/deep-paged queries without shard-level metadata indexes for `domain`/`publishedAt` yet.

### 9. Kafka Consumer Lag & 10. Database Bottlenecks
- **Blocking Consumer Retry Sleep (`HIGH`):** `KafkaRetryRouter.awaitRetryBackoffIfDue` calls `Thread.sleep(waitMillis)` synchronously inside `@KafkaListener` threads (`max 30s`). A burst of retries (> `max.poll.interval.ms` across a `max.poll.records` batch) will kick consumers out of the group and trigger cascading Kafka rebalances. Use Spring Kafka's non-blocking `@RetryableTopic` / paused partition resumption instead.
- **`AdminClient` Churn (`MEDIUM`):** `KafkaConsumerLagMonitor.refreshLagMetrics()` constructs and closes a fresh Kafka `AdminClient` TCP connection on every 10s poll across multiple services. Reuse a persistent injected `AdminClient` singleton bean.
- **SimHash Band & Frontier Scaling (`MEDIUM`):**
  - `crawl_domains` + `crawl_frontier` work cleanly for 10K–1M URLs with the partial `idx_crawl_frontier_due` index, *but* `10M+` crawled URLs on a single PostgreSQL table without partitioning (`HASH(url_hash)` or partitioned `STATUS`) and without HikariCP `maximum-pool-size` / statement timeout tuning will experience autovacuum bloat from frequent `PENDING -> LEASED -> FETCHED` row churn.

### 11. Observability & 12. Deployment Reliability
- **Observability:** Prometheus scrapes `/actuator/prometheus` cleanly across ports `8081..8087, 8090, 8091`, and Oozly Studio aggregates live Actuator health, JVM heap, Kafka lag, crawl frontier, shard generation manifests, zero-result queries, and latency quantiles over SSE. Missing pieces for multi-host production: OpenTelemetry/Micrometer traceparent propagation across `RestClient` + Kafka headers, and pre-provisioned Grafana JSON dashboards + Prometheus Alertmanager rules.
- **Deployment Reliability (`BLOCKER`):** Repository currently provides `deploy/docker/docker-compose.yml` for infrastructure dependencies only. Missing production deployment artifacts:
  - Multi-stage non-root `Dockerfile`s for the 8 Java services and 2 Next.js apps (`apps/search-web`, `apps/oozly-studio`).
  - Kubernetes manifests (`StatefulSet` with PVCs for `indexing-worker`, `Deployment` + `HPA` + `PodDisruptionBudget` + `NetworkPolicy` for stateless/replicated pods, `readinessProbe` / `livenessProbe` mapped to `/actuator/health/readiness` and `/liveness`).

---

## Prioritized Pre-Production Action Plan

1. **[P0 BLOCKER] Authentication & Network Isolation:** Enforce shared internal service token or mTLS + Kubernetes `NetworkPolicy` blocking unauthorized callers from `/internal/**`, `/api/v1/admin/**`, and `/api/v1/seeds`.
2. **[P0 BLOCKER] Kubernetes Packaging & Persistent State:** Add non-root `Dockerfile`s, `StatefulSet` PVCs for `indexing-worker` shards, and non-blocking `readinessProbe` / `livenessProbe`.
3. **[P1 HIGH] Query Coordinator Connection Pooling & Route Cache:** Replace `SimpleClientHttpRequestFactory` with pooled HttpClient 5 (`maxConnTotal=200`), add 1s route cache in `QueryCoordinatorService`, and align timeouts (`default=2000ms`, `shardRead=900ms`).
4. **[P1 HIGH] Kafka Listener Non-Blocking Retry & Outbox `SKIP LOCKED`:** Refactor `KafkaRetryRouter` retry wait away from `Thread.sleep` on listener thread, wire `.retry`/`.dlq` routing in `ShardGenerationListener`, and use transactional `FOR UPDATE SKIP LOCKED` for outbox claiming.
5. **[P1 HIGH] Automatic Background Segment Compaction:** Schedule periodic tiered merging (`mergeAllSegments()` or threshold-based merge) inside `ShardIndexingService` and raise production `autoFlushDocs` from `25` to `2500`.
6. **[P2 MEDIUM] Baseline & Scale Benchmark Verification:** Run `ProductionScaleBenchmarkSuite` (`10K`, `100K`, `1M`, `10M`) and Testcontainers chaos tests on target JDK 21 Linux/Kubernetes hardware to populate measured baselines in `docs/benchmarks/results.md`.
