# Oozly Search — Performance Benchmarks & Verification Results

> **Strict Integrity Notice:** In accordance with engineering rules, **zero benchmark numbers in this document are fabricated**. Sections clearly distinguish between **Observed Verification Runs (`[MEASURED]`)**, **Unexecuted Java Suites (`[PENDING EXECUTION]`)**, **Analytical Extrapolations (`[ESTIMATE]`)**, and **Service Level Objectives (`[TARGET]`)**.

---

## 1. Execution Environment & Verification Status (`[MEASURED]`)

As of the latest audit timestamp (**2026-12-10**), the local audit workspace contains **Node.js v24.21.0 / pnpm 12.26.0**, whereas **JDK 21 (`java`), Apache Maven (`mvn`), and a running Docker daemon are absent** on the local machine. Consequently:

| Test / Verification Suite | Environment | Outcome | Observed Evidence |
| :--- | :--- | :---: | :--- |
| **`apps/search-web` TypeScript + Unit Tests + `next build`** | Node v24.21.0, Windows Sandbox | **PASSED** | `tsc --noEmit` exit `0`; `node --test`: **6/6 pass** (4 suites); `next build` static+dynamic routes compiled |
| **`apps/oozly-studio` TypeScript + Unit Tests + `next build`** | Node v24.21.0, Windows Sandbox | **PASSED** | `tsc --noEmit` exit `0`; `node --test`: **3/3 pass** (3 suites: RBAC, HMAC cookie, fail-closed auth); `next build` exit `0` |
| **Frontend Naming & Security Hygiene Scan** | PowerShell `Select-String` | **PASSED** | Zero legacy project-name strings; zero `NEXT_PUBLIC_` secret leaks; zero `dangerouslySetInnerHTML` usages |
| **`oozly-core` (`InMemoryIndexBenchmark`, `PostingsCompressionBenchmark`, `ProductionScaleBenchmarkSuite`, `RankingEvaluationRunner`, Crash & Corruption Tests)** | Requires JDK 21 + Maven | **PENDING EXECUTION** | Source & JUnit 5 suites verified by inspection; not yet compiled/run due to missing JDK 21 & Maven locally |
| **`services/*` Chaos & Integration Tests (`QueryConcurrencyAndChaosTest`, `ChaosResilienceIntegrationTest`, `DistributedQueryFaultToleranceTest`, etc.)** | Requires JDK 21 + Maven (+ Docker for Testcontainers) | **PENDING EXECUTION** | Requires JDK 21 + Maven (+ Docker daemon for Kafka/PostgreSQL/MinIO containers) |

---

## 2. Scale Benchmark Results (`10K`, `100K`, `1M`, `10M` Documents)

### 2.1 `[MEASURED]` Observed Runtime Output
Run `ProductionScaleBenchmarkSuite` on target JDK 21 hardware to fill this table with genuine measurements:

| Tier | Docs | Docs/s | Raw B/doc | Index B/doc | Index Size | Peak Heap | Idx CPU% | Query CPU% | p50 ms | p95 ms | p99 ms | QPS | Recovery ms | NDCG@10 |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **10K** | 10,000 | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* |
| **100K** | 100,000 | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* |
| **1M** | 1,000,000 | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* |
| **10M** | 10,000,000 | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* | *Pending* |

*(Status: Pending execution on a host with JDK 21 + Maven installed — e.g. `mvn -pl oozly-core test-compile exec:java -Dexec.mainClass="com.oozly.core.bench.ProductionScaleBenchmarkSuite" -Dexec.classpathScope="test" -Dexec.args="all"`.)*

### 2.2 `[TARGET]` Production SLOs (Go/No-Go Release Gates)

| Tier | Target Topology | Target Indexing Rate | Target p50 | Target p95 | Target p99 | Target Single-Shard QPS | Target Cold Reopen (RTO) | Minimum Relevance (`FULL_COMPOSITE`) |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: | :--- |
| **10K** | 1 Shard Node (Dev/CI) | >= `2,500 docs/s` | <= `5 ms` | <= `12 ms` | <= `25 ms` | >= `800 QPS` | <= `250 ms` | `NDCG@10 >= 0.80`, `MRR >= 0.85` |
| **100K** | 3 Shards (~33K/shard) | >= `4,000 docs/s` cluster | <= `10 ms` | <= `25 ms` | <= `50 ms` | >= `500 QPS` | <= `750 ms` | `NDCG@10 >= 0.80` |
| **1M** | 3 Shards (~333K/shard) | >= `5,000 docs/s` cluster | <= `20 ms` | <= `50 ms` | <= `100 ms` | >= `300 QPS` | <= `2,500 ms` | `NDCG@10 >= 0.80` |
| **10M** | 3–6 Shards (`~1.6M–3.3M/shard`) | >= `8,000 docs/s` cluster | <= `35 ms` | <= `90 ms` | <= `180 ms` | >= `200 QPS` / coordinator | <= `8,000 ms` *(local SSD)* | `NDCG@10 >= 0.80` |

### 2.3 `[ESTIMATE]` Storage & Memory Sizing Model (Derived from Segment Binary Format `v1`)

Basis: `ProductionScaleBenchmarkSuite` average document (~120 body tokens + ~10 title/heading tokens ≈ **~950 UTF-8 raw bytes/doc**, ~220 total indexed postings entries/doc across `title`/`headings`/`body`).  
Using `DELTA_VARINT` postings compression (see [docs/indexing/segment-format.md](../indexing/segment-format.md)):
- **Postings footprint:** ~2 bytes/posting entry average (delta-docId VarInt + TF VarInt + position delta VarInts) + skip-block pointers ≈ **~440–550 bytes/doc**.
- **Stored document store (`stored.bin`):** Uncompressed UTF-8 fields (`docId` SHA-256 64B + title + headings + body + timestamp + offset table `8B`) ≈ **~990–1,050 bytes/doc** *(note: `stored.bin` is currently uncompressed UTF-8 — Zstd/LZ4 compression is a high-ROI optimization for `10M` scale)*.
- **`norms.bin` + `terms.dict` + `.del` + WAL headroom:** ≈ **~40–70 bytes/doc**.
- **Estimated Total Persisted Index Size (`~1,500–1,650 bytes/doc` before compaction/stored compression):**
  - **10K docs (`[ESTIMATE]`):** `~15–17 MB` on disk total (~5–6 MB/shard across 3 shards).
  - **100K docs (`[ESTIMATE]`):** `~150–170 MB` on disk total (~55 MB/shard across 3 shards).
  - **1M docs (`[ESTIMATE]`):** `~1.5–1.7 GB` on disk total (~550 MB/shard across 3 shards).
  - **10M docs (`[ESTIMATE]`):** `~15–17 GB` on disk total (~5.5 GB/shard across 3 shards; `~3.5–4.5 GB` if Zstd stored compression is added, with `2 GB–4 GB` JVM heap per shard node assuming 50K-doc flush windows and off-disk `FileChannel` seeks on `stored.bin`).

> **Important Memory Observation (`[ESTIMATE]` vs Code Audit):** `SegmentReader` keeps `terms.dict` and `norms.bin` metadata in JVM heap (`HashMap<String, TermEntry>` + `int[]` doc lengths), while `postings.bin` and `stored.bin` can hold in-memory buffers or `FileChannel` seeks. Verify exact peak heap behavior at `1M` and `10M` by running `ProductionScaleBenchmarkSuite` with `-Xmx2g` / `-Xmx4g` and `-XX:+UseG1GC`.

---

## 3. Automated Fault & Chaos Test Matrix Status

| Fault / Load Scenario | Automated Suite Location | Execution Status |
| :--- | :--- | :--- |
| Worker crash (WAL tail truncation + staging cleanup) | `oozly-core/.../PersistentEngineCrashAndMergeTest.java`, `services/indexing-worker/.../IndexingWorkerRecoveryTest.java` | *Pending JDK 21 / Maven / Docker* |
| Kafka outage (outbox durability & post-recovery drain) | `services/indexing-worker/.../ChaosResilienceIntegrationTest.java` | *Pending JDK 21 / Maven / Docker* |
| PostgreSQL failure (fail-closed tx / no false ack) | `services/indexing-worker/.../ChaosResilienceIntegrationTest.java` | *Pending JDK 21 / Maven / Docker* |
| Object storage failure (MinIO blackhole proxy + replay) | `services/indexing-worker/.../ChaosResilienceIntegrationTest.java`, `services/index-manager/.../IndexManagerManifestAndHealthTest.java` | *Pending JDK 21 / Maven / Docker* |
| Shard unavailability (`ALLOW_PARTIAL` vs `REQUIRE_ALL`) | `services/query-coordinator/.../QueryConcurrencyAndChaosTest.java`, `DistributedQueryFaultToleranceTest.java` | *Pending JDK 21 / Maven* |
| Replica lag & health eviction | `services/index-manager/.../IndexManagerManifestAndHealthTest.java` | *Pending JDK 21 / Maven / Docker* |
| Duplicate event storm (`doc.processed`, `segment.built`) | `IndexingWorkerRecoveryTest.java`, `ChaosResilienceIntegrationTest.java`, `DocumentProcessorIntegrationTest.java` | *Pending JDK 21 / Maven / Docker* |
| Corrupt segment / manifest / `CURRENT` checksum detection | `SegmentIntegrityAndVersionTest.java`, `ProductionReadinessScaleAndCorruptionTest.java` | *Pending JDK 21 / Maven* |
| High query concurrency (`200` distributed + concurrent merge) | `QueryConcurrencyAndChaosTest.java`, `ProductionReadinessScaleAndCorruptionTest.java` | *Pending JDK 21 / Maven* |
| Heavy indexing workload & live segment merging | `ProductionReadinessScaleAndCorruptionTest.java`, `ProductionScaleBenchmarkSuite.java` | *Pending JDK 21 / Maven* |
