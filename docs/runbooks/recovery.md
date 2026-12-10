# Oozly Search — Disaster Recovery & Service Restoration Runbook

> **Audience:** On-Call SREs, Platform Engineers, Search Infrastructure Operators  
> **Consistency Guarantee:** Oozly Search avoids false distributed 2PC claims; recovery leverages durable write-ahead logs (`wal/wal.log`), PostgreSQL Transactional Outbox/Inbox (`ON CONFLICT DO NOTHING`), immutable MinIO segment manifests, and explicit reconciliation.

---

## 1. Recovery Objectives (Target RPO / RTO)

| Subsystem | Backing Durability Layer | Target RPO | Target RTO |
| :--- | :--- | :--- | :--- |
| **Crawler Frontier (`crawler`)** | PostgreSQL `crawler.*` + WAL | `0` committed URLs | `< 2 min` (pod restart + lease reaper `5s`) |
| **Raw Web Corpus (`oozly-raw`)** | MinIO erasure-coded object bucket | `0` processed docs | `< 5 min` (MinIO HA node restore) |
| **Document Metadata (`docproc`)** | PostgreSQL `docproc.*` | `0` processed docs | `< 2 min` |
| **Indexing Worker (`indexer`)** | Persistent PVC `wal/wal.log` + MinIO `oozly-index` | `0` with PVC; replay window if ephemeral | `< 30 sec` WAL reopen / `< 5 min` shard replay |
| **Index Manager (`indexmgr`)** | PostgreSQL `indexmgr.*` + MinIO manifests | `0` committed generations | `< 1 min` |
| **Search Shard Replicas (`8090`, `8091`)** | Ephemeral local cache hydrated from MinIO | `0` (rebuilt cleanly from MinIO) | `< 30–180 sec` per replica |

---

## 2. Fetcher Worker Crash (Expired Leases)

**Symptoms:** High `LEASED` URLs in Oozly Studio **Crawl frontier** with stalled `Active Worker Leases` and stale `latestExpiry`.  
**Automatic Mechanism:** `CoordinatorService.reapExpiredLeases()` runs every `5s` (`oozly.crawler.reaper-interval`) and reclaims leases where `lease_expires_at < NOW()`, scheduling exponential backoff retries or marking terminal failures when `retry_count >= max_retries` (`4`).

**Manual Verification / Intervention:**
```sql
-- Check stuck leases past expiry in PostgreSQL crawler schema
SELECT status, COUNT(*), MIN(lease_expires_at)
FROM crawler.crawl_frontier
GROUP BY status;
```
If `crawler-coordinator` (`8081`) crashed simultaneously: restart `crawler-coordinator`, verify `/actuator/health` reports `UP`, and observe `LEASED -> PENDING` drain in Oozly Studio (**Crawl frontier**).

---

## 3. Indexing Worker Crash & WAL Recovery

**Symptoms:** `indexing-worker` (`8084`) terminated mid-batch before uploading buffered documents to MinIO.

1. **Ensure Persistent Disk Integrity:** Verify the pod reattaches the same `oozly.indexer.data-dir` directory (`shard-0/`, `shard-1/`, `shard-2/`).
2. **Automatic Startup Recovery:** On `PersistentSearchEngine.open(...)`:
   - Orphan `staging/seg-*` directories and `*.tmp` manifests are deleted automatically.
   - `ManifestStore` opens the latest `CURRENT`-pointed immutable manifest generation.
   - `WriteAheadLog.recoverAfter(lastCommittedWalSeq)` validates CRC32 checksums on `wal/wal.log`, replays every valid uncommitted `ADD`/`DELETE` entry back into RAM, and safely truncates any half-written crash tail (`wasWalTailTruncatedOnOpen()`).
3. **Force Immediate Flush & Segment Upload (Optional):**
   Via **Oozly Studio -> Index segments -> Flush Shard N** (requires `OPERATOR`/`ADMIN`), or directly from internal cluster network:
   ```bash
   curl -X POST http://indexing-worker:8084/internal/shards/0/flush
   ```
4. **Confirm Outbox Drain:** Wait `<= 500ms` for `IndexerOutboxAndLagScheduler.publishPending()` to publish `SegmentBuiltEvent` to `index.segment.built`. Verify rows clear:
   ```sql
   SELECT COUNT(*) AS pending_outbox FROM indexer.outbox_events WHERE published_at IS NULL;
   ```

---

## 4. Corrupt Segment Cache on Search Shard Node

**Symptoms:** `ShardReplicaService` throws `CorruptIndexException` or `IncompatibleFormatException` during segment open/sync; shard health reports `UNHEALTHY` or crashes on startup.

> **Safety Rule:** Published segments in MinIO (`oozly-index/shards/<shardId>/segments/<segmentId>/`) are immutable and SHA-256 checksummed in `segment.meta`. Local caches on shard nodes are disposable read replicas.

**Recovery Procedure:**
1. Remove the affected `search-shard-node` from healthy rotation (Index Manager auto-evicts on failed `/internal/shards/{shardId}/health` within `5s`–`15s`).
2. Stop the affected `search-shard-node` instance.
3. Wipe only its local segment cache directory (`${OOZLY_SHARD_CACHE_DIR}` — default `./data/search-shard-node`):
   ```bash
   rm -rf /var/lib/oozly/search-shard-node/shard-*
   ```
4. Restart `search-shard-node`. On `@PostConstruct startupSyncAndRegister()`, it pulls latest `manifest` from `index-manager:8085`, downloads immutable segments from MinIO into `staging/`, verifies `segment.meta` CRC32/SHA-256, swaps atomically, and re-registers `HEALTHY`.
5. If MinIO object itself was corrupted (checksum mismatch persists after re-download), trigger **Shard Replay** from `index-manager` so `indexing-worker` re-uploads clean local segment blobs (`Procedure #5`).

---

## 5. Replica Lag & Generation Replay (`index.replay.requested`)

**Symptoms:** In Oozly Studio **Index shards**, a replica's `loadedGeneration` trails `committedGeneration`, or `index.generation.published` consumer stalled after transient MinIO timeout.

1. Check latest reconciliation audit entries in **Oozly Studio -> Service health** (or `indexmgr.reconciliation_log`).
2. Trigger manual catch-up & replay from **Oozly Studio -> Index shards -> Trigger Catch-up Reconciliation** (`OPERATOR`+):
   ```bash
   curl -X POST "http://index-manager:8085/api/v1/admin/reconcile/shard/0?targetGeneration=0&reason=manual-catchup"
   ```
   This emits `IndexReplayRequestEvent` on `index.replay.requested` (consumed by `indexing-worker` to re-verify/upload all active segments to MinIO) and actively triggers `replicaService.probeAndReconcileReplicas()`.

---

## 6. Kafka Downtime & Dead-Letter Queue (`.dlq`) Replay

**Behavior During Broker Outage:**
- Outbox tables (`crawler.outbox_events`, `docproc.outbox_events`, `indexer.outbox_events`, `indexmgr.outbox_events`) retain unpublished rows (`published_at IS NULL`) safely inside PostgreSQL.
- `publishPending()` / `publishOutbox()` pauses on the first send exception and automatically drains backlog once Kafka brokers recover.

**DLQ Recovery Procedure (`*.dlq` topics):**
1. Inspect failure headers (`x-oozly-original-topic`, `x-oozly-failure-reason`, `x-oozly-retry-attempt`) on DLQ messages:
   - `crawl.url.scheduled.dlq`
   - `crawl.links.discovered.dlq`
   - `crawl.fetch.outcome.dlq`
   - `doc.page.fetched.dlq`
   - `doc.processed.dlq`
   - `index.segment.built.dlq`
2. Fix root cause (e.g., MinIO credential expiry, malformed legacy schema fix).
3. Clear old `inbox_processed_events` entry **only if** the prior attempt partially rolled back vs intentionally deduplicated:
   > Because successful deliveries only mark `inbox_processed_events` inside the same PostgreSQL transaction as domain writes, DLQ messages generally failed *before* marking inbox processed and can be safely republished directly onto their original base topic.

---

## 7. PostgreSQL Restoration & Outbox Consistency Check

1. Restore PostgreSQL via PITR snapshot up to last consistent backup.
2. Verify Flyway migration consistency (`flyway_schema_history` across `crawler`, `docproc`, `indexer`, `indexmgr`).
3. Verify MinIO segment blobs exist for every generation referenced by `indexmgr.shard_current_generation`:
   - If PostgreSQL rolled back slightly behind MinIO/local indexer, trigger `POST /api/v1/admin/reconcile/shard/{shardId}` for shards `0, 1, 2` so `indexing-worker` re-emits `SegmentBuiltEvent` idempotently until `indexmgr.shard_manifests` matches active segments.
4. For any `doc.page.fetched` or `doc.processed` window older than PITR restore timestamp, seek Kafka consumer groups back to the pre-backup offset timestamp to reprocess idempotently through the pipeline.
