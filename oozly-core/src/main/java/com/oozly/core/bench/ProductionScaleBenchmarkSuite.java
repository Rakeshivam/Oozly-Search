package com.oozly.core.bench;

import com.oozly.core.analysis.StandardAnalyzer;
import com.oozly.core.eval.RankingEvaluationRunner;
import com.oozly.core.eval.RelevanceDataset;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.ranking.RankingProfile;
import com.oozly.core.search.SearchResult;
import com.oozly.core.storage.codec.PostingsCompressionMode;
import com.oozly.core.storage.engine.PersistentSearchEngine;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryPoolMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Production-scale benchmark runner across 10K, 100K, 1M, and aspirational 10M datasets.
 * Measures real documents/sec, bytes/doc, disk index size, peak heap/memory pools, process CPU time,
 * concurrent query p50/p95/p99 latency & QPS, crash/restart recovery time, and ranking relevance.
 */
public final class ProductionScaleBenchmarkSuite {

    private static final String[] CORE_TERMS = {
            "search", "distributed", "index", "segment", "shard", "bm25", "bm25f", "ranking",
            "crawler", "frontier", "robots", "canonical", "redirect", "ssrf", "dns", "kafka",
            "postgres", "minio", "redis", "outbox", "idempotent", "checksum", "wal", "manifest",
            "varint", "delta", "postings", "dictionary", "proximity", "phrase", "pagerank", "freshness",
            "latency", "throughput", "concurrency", "failover", "reconciliation", "snapshot", "tombstone", "merge"
    };

    private static final String[] DOMAIN_SUFFIXES = {
            "alpha", "beta", "gamma", "delta", "epsilon", "zeta", "eta", "theta", "iota", "kappa",
            "lambda", "mu", "nu", "xi", "omicron", "pi", "rho", "sigma", "tau", "upsilon",
            "phi", "chi", "psi", "omega", "cloud", "infra", "core", "mesh", "stream", "store"
    };

    public enum DatasetTier {
        TIER_10K("10K", 10_000, 120, 2_000, 8),
        TIER_100K("100K", 100_000, 120, 4_000, 8),
        TIER_1M("1M", 1_000_000, 120, 5_000, 16),
        TIER_10M("10M", 10_000_000, 120, 5_000, 16);

        public final String label;
        public final int documentCount;
        public final int wordsPerDoc;
        public final int queryCount;
        public final int queryConcurrency;

        DatasetTier(String label, int documentCount, int wordsPerDoc, int queryCount, int queryConcurrency) {
            this.label = label;
            this.documentCount = documentCount;
            this.wordsPerDoc = wordsPerDoc;
            this.queryCount = queryCount;
            this.queryConcurrency = queryConcurrency;
        }
    }

    public ScaleBenchmarkResult runTier(DatasetTier tier, Path workingRoot, long seed) throws Exception {
        Path indexDir = workingRoot.resolve("bench-" + tier.label.toLowerCase(Locale.ROOT));
        deleteDirectoryQuietly(indexDir);
        Files.createDirectories(indexDir);

        resetPeakMemoryStats();
        long rawPayloadBytes = 0L;
        long cpuStartNanos = processCpuTimeNanos();
        long wallStartNanos = System.nanoTime();

        int autoFlushDocs = tier.documentCount >= 100_000 ? 10_000 : 2_000;
        long totalRamIndexNanos = 0L;

        Random random = new Random(seed);
        String[] longTailVocab = buildRealisticVocabulary(10_000);

        try (PersistentSearchEngine engine = PersistentSearchEngine.open(
                indexDir,
                StandardAnalyzer.defaultAnalyzer(),
                PostingsCompressionMode.DELTA_VARINT,
                autoFlushDocs,
                false
        )) {
            for (int i = 0; i < tier.documentCount; i++) {
                SearchDocument doc = generateRealisticDoc(i, tier.wordsPerDoc, longTailVocab, random);
                rawPayloadBytes += estimateRawUtf8Bytes(doc);
                long t0 = System.nanoTime();
                engine.indexDocument(doc);
                totalRamIndexNanos += (System.nanoTime() - t0);
            }
            long commitT0 = System.nanoTime();
            engine.commit();
            totalRamIndexNanos += (System.nanoTime() - commitT0);
        }

        long indexWallNanos = System.nanoTime() - wallStartNanos;
        long indexCpuNanos = Math.max(0L, processCpuTimeNanos() - cpuStartNanos);
        long peakHeapBytes = readPeakMemoryPoolHeapBytes();
        long diskIndexBytes = computeDirectoryBytes(indexDir);

        // Measure reopen / crash recovery readiness time
        long reopenStart = System.nanoTime();
        long reopenWallNanos;
        long queryWallNanos;
        long queryCpuNanos;
        long[] queryLatenciesNanos;

        try (PersistentSearchEngine reopened = PersistentSearchEngine.open(indexDir)) {
            reopenWallNanos = System.nanoTime() - reopenStart;

            String[] benchmarkQueries = {
                    "distributed search",
                    "\"inverted index\"",
                    "bm25 AND ranking",
                    "kafka outbox OR minio",
                    "title:crawler ssrf"
            };

            // Warmup phase
            for (int w = 0; w < 100; w++) {
                reopened.search(benchmarkQueries[w % benchmarkQueries.length], 10);
            }

            long qCpuStart = processCpuTimeNanos();
            long qWallStart = System.nanoTime();
            queryLatenciesNanos = executeConcurrentQueries(
                    reopened, benchmarkQueries, tier.queryCount, tier.queryConcurrency);
            queryWallNanos = System.nanoTime() - qWallStart;
            queryCpuNanos = Math.max(0L, processCpuTimeNanos() - qCpuStart);
        } finally {
            deleteDirectoryQuietly(indexDir);
        }

        Arrays.sort(queryLatenciesNanos);
        double indexWallSeconds = Math.max(1e-9, indexWallNanos / 1_000_000_000.0);
        double docsPerSecond = tier.documentCount / indexWallSeconds;
        double queryWallSeconds = Math.max(1e-9, queryWallNanos / 1_000_000_000.0);
        double qps = tier.queryCount / queryWallSeconds;

        int cpuCores = Math.max(1, Runtime.getRuntime().availableProcessors());
        double indexCpuUtilPct = ((double) indexCpuNanos / Math.max(1L, indexWallNanos) / cpuCores) * 100.0;
        double queryCpuUtilPct = ((double) queryCpuNanos / Math.max(1L, queryWallNanos) / cpuCores) * 100.0;

        RelevanceSummary relevance = evaluateJudgedRelevance();

        return new ScaleBenchmarkResult(
                tier.label,
                tier.documentCount,
                docsPerSecond,
                (double) rawPayloadBytes / tier.documentCount,
                (double) diskIndexBytes / tier.documentCount,
                diskIndexBytes,
                peakHeapBytes,
                indexCpuUtilPct,
                queryCpuUtilPct,
                percentileMillis(queryLatenciesNanos, 0.50),
                percentileMillis(queryLatenciesNanos, 0.95),
                percentileMillis(queryLatenciesNanos, 0.99),
                qps,
                reopenWallNanos / 1_000_000.0,
                relevance.ndcgAt10(),
                relevance.mrr(),
                totalRamIndexNanos / 1_000_000_000.0
        );
    }

    private static long[] executeConcurrentQueries(
            PersistentSearchEngine engine,
            String[] queries,
            int totalQueries,
            int concurrency
    ) throws Exception {
        long[] latencies = new long[totalQueries];
        AtomicInteger cursor = new AtomicInteger(0);
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        try {
            List<Callable<Void>> workers = new ArrayList<>(concurrency);
            for (int t = 0; t < concurrency; t++) {
                workers.add(() -> {
                    while (true) {
                        int idx = cursor.getAndIncrement();
                        if (idx >= totalQueries) {
                            return null;
                        }
                        SearchResult res = engine.search(queries[idx % queries.length], 10);
                        latencies[idx] = res.tookNanos();
                    }
                });
            }
            List<Future<Void>> futures = pool.invokeAll(workers);
            for (Future<Void> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        return latencies;
    }

    public static RelevanceSummary evaluateJudgedRelevance() {
        try {
            RelevanceDataset dataset = RelevanceDataset.loadFromClasspath(
                    "relevance/corpus.tsv",
                    "relevance/links.tsv",
                    "relevance/qrels.tsv",
                    Instant.parse("2026-12-10T00:00:00Z")
            );
            List<RankingEvaluationRunner.ProfileEvaluationResult> results = new RankingEvaluationRunner()
                    .compareProfiles(dataset, List.of(RankingProfile.fullComposite()));
            RankingEvaluationRunner.ProfileEvaluationResult full = results.get(0);
            return new RelevanceSummary(
                    full.meanPrecisionAt10(),
                    full.meanRecallAt10(),
                    full.mrr(),
                    full.meanNdcgAt10()
            );
        } catch (Exception ex) {
            // Relevance TSV fixtures live in src/test/resources; gracefully report N/A if invoked without test classpath
            return new RelevanceSummary(-1.0, -1.0, -1.0, -1.0);
        }
    }

    private static String[] buildRealisticVocabulary(int size) {
        String[] vocab = new String[size];
        for (int i = 0; i < CORE_TERMS.length && i < size; i++) {
            vocab[i] = CORE_TERMS[i];
        }
        for (int i = CORE_TERMS.length; i < size; i++) {
            vocab[i] = DOMAIN_SUFFIXES[i % DOMAIN_SUFFIXES.length] + "term" + i;
        }
        return vocab;
    }

    private static SearchDocument generateRealisticDoc(
            int docSeq,
            int wordsPerDoc,
            String[] vocab,
            Random random
    ) {
        String title = CORE_TERMS[random.nextInt(CORE_TERMS.length)]
                + " " + CORE_TERMS[random.nextInt(CORE_TERMS.length)]
                + " architecture note " + docSeq;
        String headings = "Overview " + vocab[random.nextInt(200)] + " Metrics";
        StringBuilder body = new StringBuilder(wordsPerDoc * 8);
        for (int w = 0; w < wordsPerDoc; w++) {
            if (w > 0) {
                body.append(' ');
            }
            double u = random.nextDouble();
            int idx;
            if (u < 0.50) {
                idx = random.nextInt(CORE_TERMS.length);
            } else if (u < 0.85) {
                idx = random.nextInt(Math.min(1000, vocab.length));
            } else {
                idx = random.nextInt(vocab.length);
            }
            body.append(vocab[idx]);
        }
        return new SearchDocument(
                "bench-doc-" + docSeq,
                title,
                headings,
                body.toString(),
                Instant.ofEpochSecond(1_760_000_000L + (docSeq % 86400)),
                List.of(),
                docSeq % 15
        );
    }

    private static long estimateRawUtf8Bytes(SearchDocument doc) {
        return doc.docId().getBytes(StandardCharsets.UTF_8).length
                + doc.title().getBytes(StandardCharsets.UTF_8).length
                + doc.headings().getBytes(StandardCharsets.UTF_8).length
                + doc.body().getBytes(StandardCharsets.UTF_8).length;
    }

    private static long computeDirectoryBytes(Path root) throws IOException {
        if (!Files.exists(root)) {
            return 0L;
        }
        try (var stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile)
                    .mapToLong(p -> {
                        try {
                            return Files.size(p);
                        } catch (IOException ex) {
                            return 0L;
                        }
                    })
                    .sum();
        }
    }

    private static void deleteDirectoryQuietly(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (var stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private static void resetPeakMemoryStats() {
        System.gc();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == java.lang.management.MemoryType.HEAP) {
                pool.resetPeakUsage();
            }
        }
    }

    private static long readPeakMemoryPoolHeapBytes() {
        long peak = 0L;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == java.lang.management.MemoryType.HEAP && pool.getPeakUsage() != null) {
                peak += Math.max(0L, pool.getPeakUsage().getUsed());
            }
        }
        if (peak == 0L) {
            MemoryMXBean bean = ManagementFactory.getMemoryMXBean();
            peak = bean.getHeapMemoryUsage().getUsed();
        }
        return peak;
    }

    private static long processCpuTimeNanos() {
        var osBean = ManagementFactory.getOperatingSystemMXBean();
        if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOs) {
            return Math.max(0L, sunOs.getProcessCpuTime());
        }
        return 0L;
    }

    private static double percentileMillis(long[] sortedNanos, double p) {
        if (sortedNanos.length == 0) {
            return 0.0;
        }
        int idx = Math.max(0, Math.min(sortedNanos.length - 1, (int) Math.ceil(p * sortedNanos.length) - 1));
        return sortedNanos[idx] / 1_000_000.0;
    }

    public static void main(String[] args) throws Exception {
        String tierArg = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "10k";
        List<DatasetTier> toRun = switch (tierArg) {
            case "10k" -> List.of(DatasetTier.TIER_10K);
            case "100k" -> List.of(DatasetTier.TIER_100K);
            case "1m" -> List.of(DatasetTier.TIER_1M);
            case "10m" -> List.of(DatasetTier.TIER_10M);
            case "all" -> List.of(DatasetTier.TIER_10K, DatasetTier.TIER_100K, DatasetTier.TIER_1M, DatasetTier.TIER_10M);
            default -> throw new IllegalArgumentException("Unknown tier: " + tierArg + " (expected 10k|100k|1m|10m|all)");
        };

        Path root = Files.createTempDirectory("oozly-scale-bench-");
        try {
            ProductionScaleBenchmarkSuite suite = new ProductionScaleBenchmarkSuite();
            System.out.println("| Tier | Docs | Docs/s | Raw B/doc | Idx B/doc | Disk Size MB | Peak Heap MB | Idx CPU% | Qry CPU% | p50 ms | p95 ms | p99 ms | QPS | Reopen ms | NDCG@10 | MRR |");
            System.out.println("| :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |");
            for (DatasetTier tier : toRun) {
                ScaleBenchmarkResult r = suite.runTier(tier, root, 42L);
                System.out.printf(
                        Locale.ROOT,
                        "| %s | %d | %.1f | %.1f | %.1f | %.2f | %.2f | %.1f%% | %.1f%% | %.3f | %.3f | %.3f | %.1f | %.2f | %.4f | %.4f |%n",
                        r.tierLabel(),
                        r.documentCount(),
                        r.docsPerSecond(),
                        r.rawBytesPerDoc(),
                        r.indexBytesPerDoc(),
                        r.totalIndexBytes() / (1024.0 * 1024.0),
                        r.peakHeapBytes() / (1024.0 * 1024.0),
                        r.indexingCpuPct(),
                        r.queryCpuPct(),
                        r.p50Ms(),
                        r.p95Ms(),
                        r.p99Ms(),
                        r.qps(),
                        r.recoveryMillis(),
                        r.ndcgAt10(),
                        r.mrr()
                );
            }
        } finally {
            deleteDirectoryQuietly(root);
        }
    }

    public record RelevanceSummary(double precisionAt10, double recallAt10, double mrr, double ndcgAt10) {
    }

    public record ScaleBenchmarkResult(
            String tierLabel,
            int documentCount,
            double docsPerSecond,
            double rawBytesPerDoc,
            double indexBytesPerDoc,
            long totalIndexBytes,
            long peakHeapBytes,
            double indexingCpuPct,
            double queryCpuPct,
            double p50Ms,
            double p95Ms,
            double p99Ms,
            double qps,
            double recoveryMillis,
            double ndcgAt10,
            double mrr,
            double activeIndexSeconds
    ) {
    }
}
