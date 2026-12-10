# Oozly Search — Benchmarking & Chaos Test Methodology

> **Standard:** Every metric reported in [results.md](results.md) MUST distinguish strictly between:
> 1. **`[MEASURED]`**: Direct observed output captured from running actual Oozly Search code/harnesses on recorded hardware.
> 2. **`[ESTIMATE]`**: Analytical storage/RAM/compute extrapolation derived transparently from binary layout math.
> 3. **`[TARGET]`**: Production SLO / capacity bar required for Go/No-Go sign-off.
>
> **Zero fabricated numbers policy:** Any suite not yet executed on target hardware must remain explicitly marked `PENDING EXECUTION`.

---

## 1. Benchmark Architecture & Dataset Design

The scale harness is implemented in pure Java 21 inside [ProductionScaleBenchmarkSuite.java](../../oozly-core/src/main/java/com/oozly/core/bench/ProductionScaleBenchmarkSuite.java).

### 1.1 Dataset Tiers

| Tier Label | Total Documents | Avg Document Profile | Flush Threshold (`autoFlushDocs`) | Query Batch | Concurrent Query Threads |
| :--- | ---: | :--- | ---: | ---: | ---: |
| **10K** | `10,000` | Multi-field (`title`, `headings`, ~`120` body tokens), `publishedAt`, `inboundLinkCount` | `2,000` docs | `2,000` queries | `8` threads |
| **100K** | `100,000` | Multi-field, 10,000-term skewed Zipfian + long-tail vocabulary | `10,000` docs | `4,000` queries | `8` threads |
| **1M** | `1,000,000` | Multi-field across realistic long-tail terms (single-shard or 3-shard split) | `10,000` docs | `5,000` queries | `16` threads |
| **10M** *(Aspirational)* | `10,000,000` | Sharded across 3 logical shards (`~3.33M docs/shard`) | `25,000`–`50,000` docs | `5,000` queries | `16`+ threads |

### 1.2 Workload Distribution
- **Synthetic Vocabulary Generation:** Combines 40 high-frequency technical domain terms with 9,960 domain-suffixed long-tail terms sampled with a 50% core / 35% mid-head / 15% long-tail probability split to stress both compressed high-DF postings lists (with 128-doc skip blocks) and sparse `terms.dict` lookup paths.
- **Query Mix (Executed Concurently Post-Reopen):**
  1. Multi-term natural query (`distributed search`)
  2. Exact positional phrase (`"inverted index"`)
  3. Boolean conjunction (`bm25 AND ranking`)
  4. Boolean disjunction (`kafka outbox OR minio`)
  5. Field-qualified query (`title:crawler ssrf`)

---

## 2. Measured Metrics & Instrumentation Definitions

| Metric | How Captured in Harness | Formula / Notes |
| :--- | :--- | :--- |
| **Documents / sec** | Wall-clock `System.nanoTime()` spanning initial index open through final `commit()` | `documentCount / indexWallSeconds` (includes tokenization, RAM inverted build, WAL append, segment flush, and CRC32/SHA-256 writes) |
| **Raw Bytes / doc** | UTF-8 byte lengths of `docId`, `title`, `headings`, `body` | Baseline unindexed payload size |
| **Index Bytes / doc** | Recursive byte walk over `<index-root>` (`segments/`, `manifests/`, `wal/`, `deletes/`) post-`commit()` | Divided by `documentCount`; measures on-disk compression & storage overhead |
| **Index Size (MB / GB)** | Total filesystem footprint of persisted index artifacts | Captures real `DELTA_VARINT` postings + `stored.bin` + `terms.dict` + `norms.bin` |
| **Peak Heap Memory** | `ManagementFactory.getMemoryPoolMXBeans()` heap pool `getPeakUsage()` after `resetPeakUsage()` | True high-watermark allocation pressure across GC cycles, not point-in-time snapshot |
| **CPU Utilization (%)** | `OperatingSystemMXBean.getProcessCpuTime()` delta during indexing & query phases | `(cpuNanos / (wallNanos * availableProcessors)) * 100` |
| **Query p50 / p95 / p99 (ms)** | Per-query `SearchResult.tookNanos()` sorted array after 100-query JIT warmup | Exact percentile indices (`ceil(p * N) - 1`) without histogram interpolation distortion |
| **Queries / sec (QPS)** | `queryCount / concurrentWallSeconds` across fixed worker pool | Measures steady-state parallel throughput on immutable `SegmentReader` snapshots |
| **Recovery Time (ms)** | `System.nanoTime()` of `PersistentSearchEngine.open(indexDir)` cold reopen | Measures `ManifestStore.loadCurrent()` + segment handle opening/checksum validation + WAL tail inspection |
| **Search Relevance** | `RankingEvaluationRunner` over `corpus.tsv`, `links.tsv`, `qrels.tsv` | Reports Precision@10, Recall@10, MRR, and NDCG@10 across ranking profiles |

---

## 3. Automated Production-Readiness Chaos & Stress Test Scenarios

| Scenario | Test Class / Suite | Fault / Stress Injected | Expected Pass Criteria |
| :--- | :--- | :--- | :--- |
| **1. Worker crashes** | `IndexingWorkerRecoveryTest`, `PersistentEngineCrashAndMergeTest` | Abrupt worker shutdown with uncommitted WAL docs + truncated partial WAL tail + orphan `staging/` temp dirs | Cold reopen truncates incomplete WAL tail safely, discards orphan staging files, replays committed WAL records with zero document loss |
| **2. Kafka downtime** | `ChaosResilienceIntegrationTest` | Unreachable bootstrap listener during outbox relay (`publishPending()`) followed by healthy broker recovery | Outbox rows remain `published_at IS NULL` during outage; 0 silent drops; events publish cleanly after connectivity returns |
| **3. PostgreSQL downtime / constraint errors** | `ChaosResilienceIntegrationTest` | Database constraint/connectivity error during transaction | Consumer does not falsely mark inbox processed or advance offsets; transactional rollback keeps pipeline idempotent |
| **4. Object storage (MinIO) failures** | `ChaosResilienceIntegrationTest`, `IndexManagerManifestAndHealthTest` | In-process TCP blackhole proxy disconnects MinIO mid-flush; `ManifestCoordinatorService` receives missing MinIO blobs | Indexing flush throws cleanly without inserting `SegmentBuiltEvent` outbox rows; Index Manager rejects manifest CAS if blobs are missing; post-recovery replay uploads idempotently |
| **5. Shard unavailability** | `DistributedQueryFaultToleranceTest`, `QueryConcurrencyAndChaosTest` | Stop 1 of 3 shard HTTP servers completely | `ALLOW_PARTIAL` returns 2/3 hits with `partial=true, failedShards=[2]`; `REQUIRE_ALL` cancels remaining shards and throws `PartialFailurePolicyViolationException` (HTTP `503`) |
| **6. Replica lag** | `IndexManagerManifestAndHealthTest`, `DistributedQueryFaultToleranceTest` | Primary replica falls behind committed generation or stops responding | `IndexManager` evicts dead replica after health probe failure and triggers `/sync` on trailing healthy replicas; `QueryCoordinator` fails over transparently |
| **7. Duplicate events** | `IndexingWorkerRecoveryTest`, `ChaosResilienceIntegrationTest`, `DocumentProcessorIntegrationTest` | Re-deliver identical `PageFetchedEvent` / `DocumentProcessedEvent` 5× | `inbox_processed_events` (`ON CONFLICT DO NOTHING`) and `content_sha256` checks guarantee zero duplicate documents or redundant segment generations |
| **8. Corrupt index segments** | `SegmentIntegrityAndVersionTest`, `ProductionReadinessScaleAndCorruptionTest` | Byte bit-flips in `segment.meta`, `terms.dict`, `postings.bin`, `norms.bin`, `stored.bin`, `CURRENT`, plus incompatible version headers | Fails fast with explicit `CorruptIndexException` or `IncompatibleFormatException` prior to publishing or querying corrupt readers |
| **9. High query concurrency** | `ProductionReadinessScaleAndCorruptionTest`, `QueryConcurrencyAndChaosTest` | `200` concurrent distributed virtual-thread search queries + concurrent `12`-thread segment searches during compaction | Zero exceptions, deterministic hit counts, accurate `QueryAnalyticsService` percentile tracking |
| **10. Heavy indexing workloads** | `ProductionReadinessScaleAndCorruptionTest`, `ProductionScaleBenchmarkSuite` | Continuous multi-segment batch ingestion (`1,500+` to `10M` docs), deletes/updates, and live background compaction merges | `totalLiveDocCount` exact after updates/deletes/compaction; monotonic generations; active readers remain crash-free |

---

## 4. Exact Execution Commands (JDK 21 + Maven + Docker)

```powershell
# 1. Run core unit, corruption, relevance, concurrency, and 10K scale tests:
mvn -pl oozly-contracts,crawler-core,document-processor-core,oozly-core test

# 2. Run distributed coordinator concurrency + outage chaos tests (no Docker needed):
mvn -pl services/query-coordinator test

# 3. Run full Testcontainers infrastructure chaos suite (requires running Docker daemon):
mvn verify

# 4. Run Scale Benchmark Suite (replace '10k' with 100k, 1m, or all; allocate appropriate heap for 1m/10m):
mvn -pl oozly-core test-compile exec:java `
  -Dexec.mainClass="com.oozly.core.bench.ProductionScaleBenchmarkSuite" `
  -Dexec.classpathScope="test" `
  -Dexec.args="10k"
```
