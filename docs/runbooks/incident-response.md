# Oozly Search — Production Incident Response Playbook

> **Monitoring Surface:** **Oozly Studio** (`apps/oozly-studio`, live 3s SSE telemetry) + **Prometheus** (`:9090` scraping `8081..8087, 8090, 8091`) + **Grafana** (`:3001`).

---

## 1. Severity Classification & Escalation Matrix

| Severity | Definition | Initial Response | Examples |
| :--- | :--- | :--- | :--- |
| **SEV-1 (Critical)** | Complete search outage (`HTTP 502/503`), silent data loss, or active SSRF/security breach | `< 5 min` | All replicas down on `>= 1` shard with `REQUIRE_ALL`, PostgreSQL or Kafka total outage, auth bypass |
| **SEV-2 (High)** | Degraded search quorum (`partial=true`), severe P99 latency breach (`> 500ms`), or stalled indexing | `< 15 min` | Single shard replica dead + backup overloaded, Kafka consumer lag climbing continuously, MinIO timeouts |
| **SEV-3 (Medium)** | Single crawler worker down, localized domain errors, elevated zero-result rate | `< 1 hour` | Single `fetcher-worker` crash, DLQ spike on malformed domain, single lagging replica auto-recovering |
| **SEV-4 (Low)** | Non-urgent optimization or transient blip auto-resolved within 2 intervals | Next business day | Brief robots.txt rate-limit (`429`), minor segment fragmentation |

---

## 2. Alert Triage & Mitigation Procedures

### 2.1 Search Partial Shard Failure (`partial=true` or HTTP `503`)
- **Detect:** Oozly Studio **System overview -> Cluster Microservices** shows `search-shard-node-*` `UNREACHABLE` / **Index shards** shows `UNHEALTHY`; Search Web displays amber *Partial Shard Results* banner.
- **Immediate Triage:**
  1. Open **Oozly Studio -> Index shards** to identify which shard (`0`, `1`, or `2`) has `0` healthy replicas vs `1` surviving failover replica.
  2. Inspect **Oozly Studio -> Service health** for probe error (`Connection refused`, timeout, OOM `jvmMemoryUsedMb`).
  3. Check target `search-shard-node` logs for `CorruptIndexException` or MinIO download errors.
- **Mitigate:**
  - If Search Web users receive `503`: verify `partialPolicy` defaults to `ALLOW_PARTIAL` rather than `REQUIRE_ALL` during incident recovery.
  - Restart crashed shard replica pod; if local cache corruption is logged, run **Corrupt Segment Cache Recovery** ([recovery.md §4](recovery.md)).
  - Click **Trigger Catch-up Reconciliation** on the degraded shard once replica restarts.

### 2.2 Query P99 Latency Spike (`P99 > 250ms` or `timeoutMs` Aborts)
- **Detect:** Oozly Studio **Query latency** shows P95/P99 climb; Search Web requests return `504 UPSTREAM_TIMEOUT` or `cancel`.
- **Root Causes & Triage:**
  1. Check shard segment fragmentation in **Oozly Studio -> Index segments**: excessive tiny segments (e.g. `> 50` segments/shard caused by low `autoFlushDocs=25`) force sequential term dictionary + postings merges at query time.
  2. Check `QueryCoordinator` TCP socket churn / `index-manager` latency in **Service health**: `QueryCoordinator` currently fetches `/internal/cluster/routes` per query without pooled HTTP keep-alive or route caching.
  3. Check active queries / cancellation contention or complex multi-clause boolean/phrase bursts.
- **Mitigate:**
  - Compact fragmented shard segments offline/during maintenance window via `PersistentSearchEngine.mergeAllSegments()`.
  - Scale `search-shard-node` replica count horizontally so `QueryCoordinator` distributes failover / latency load.
  - Temporarily raise `oozly.query.default-timeout` (`500ms -> 1500ms`) if tail disk I/O causes false timeouts.

### 2.3 Kafka Consumer Lag Spike or Outbox Backlog
- **Detect:** Prometheus metric `oozly_kafka_consumer_lag{group,topic,partition}` increasing continuously; **Indexing throughput** stalls despite rising crawler `FETCHED` counts.
- **Root Causes:**
  1. Blocking retry backoff inside `KafkaRetryRouter.awaitRetryBackoffIfDue` causing consumer-group rebalances when downstream MinIO/Postgres stalls.
  2. Poison messages cycling through `.retry.1` -> `.retry.2` -> `.dlq`.
  3. `docproc` SimHash band queries or large-HTML Jsoup parsing CPU bottleneck.
- **Mitigate:**
  - Scale `document-processor` partitions/instances cleanly (topics already partition by `shardId`).
  - Check **Service health -> JVM Heap** for GC thrashing on `indexing-worker` (`8084`) or `document-processor` (`8083`).
  - Inspect failing DLQ reason headers and route/quarantine offending URLs rather than blocking live partitions.

### 2.4 Crawler Frontier Stall or SSRF Alert Surge
- **Detect:** **Crawl frontier** shows `PENDING` count fixed with `0` `activeWorkers`, OR sudden burst of `BLOCKED` status with `SsrfPolicyException`.
- **Immediate Triage:**
  1. **Security Check First:** If `SsrfPolicyException` surges unexpectedly (e.g., private IPs `169.254.169.254`, `10.x`, `localhost`), inspect recent seed URLs or compromised redirect chains in **Crawl frontier** (`lastError` column). Verify `oozly.fetcher.allow-loopback-for-test` is strictly `false`!
  2. If `PENDING` stays flat with zero leases: check `crawler-coordinator` (`8081`) `/actuator/health`, PostgreSQL lock waits on `crawler.crawl_frontier`, and domain `max_pages` exhaustion (`pages_fetched >= max_pages`).

### 2.5 Zero-Result Search Spike
- **Detect:** **Oozly Studio -> Zero-result searches** reports rising `zeroResultRate`.
- **Triage:**
  1. Distinguish between **corpus gap** (newly crawled domains not yet flushed/published to shard nodes) vs **shard offline** (`0/3` shards or `docCount == 0` after un-hydrated shard node boot).
  2. Use **Diagnose** button in **Zero-result searches** -> opens **Ranking diagnostics** with `explain=true` to compare `FULL_COMPOSITE` vs `BM25` vs `TF_IDF`.
  3. If indexer buffered docs haven't flushed yet, run **Index segments -> Flush Shard** (or verify Kafka `doc.processed` lag).

---

## 3. Incident Lifecycle Checklist

1. **Acknowledge & Declare Severity:** Open incident channel, assign Incident Commander (IC) and Ops Lead, verify Oozly Studio RBAC session (`OPERATOR`/`ADMIN`).
2. **Stabilize User Impact First:** Restore search availability (`ALLOW_PARTIAL`, restart unhealthy shard replicas, flush pending segments).
3. **Preserve Forensics:** Capture `/actuator/prometheus`, `docker logs` / pod logs, `indexmgr.reconciliation_log`, and MinIO manifest JSON *before* wiping corrupted local caches.
4. **Verify Recovery:** Confirm all 9 microservices report `UP`, `respondedShards == 3`, and SSE P95 latency returns within SLO.
5. **Postmortem (Within 48h for SEV-1/SEV-2):** Record root cause, timeline, customer impact, detection gap, and tracked preventive action items.
