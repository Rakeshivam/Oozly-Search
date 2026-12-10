package com.oozly.core.bench;

import com.oozly.core.index.InMemorySearchIndex;
import com.oozly.core.model.IndexField;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.search.QueryExecutor;
import com.oozly.core.search.SearchResult;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Reproducible local memory and indexing/query throughput benchmark harness for Oozly Search core.
 * Measures actual observed runtime behavior without hardcoded performance assumptions.
 */
public final class InMemoryIndexBenchmark {

    private static final String[] VOCABULARY = {
            "search", "engine", "distributed", "crawler", "inverted", "index", "postings", "bm25",
            "ranking", "query", "parser", "unicode", "normalization", "tokenizer", "stemmer", "java",
            "segment", "shard", "latency", "throughput", "memory", "kafka", "postgres", "minio",
            "redis", "robots", "canonical", "redirect", "ssrf", "fingerprint", "simhash", "document"
    };

    public BenchmarkReport run(int docCount, int wordsPerDoc, int queryIterations, long randomSeed) {
        if (docCount <= 0 || wordsPerDoc <= 0 || queryIterations <= 0) {
            throw new IllegalArgumentException("Benchmark counts must be positive");
        }

        List<SearchDocument> corpus = generateSyntheticCorpus(docCount, wordsPerDoc, randomSeed);
        forceGcAndSettle();
        long heapBeforeBytes = usedHeapBytes();

        InMemorySearchIndex index = new InMemorySearchIndex();
        long indexStartNanos = System.nanoTime();
        index.indexAll(corpus);
        index.trimToSize();
        long indexElapsedNanos = System.nanoTime() - indexStartNanos;

        forceGcAndSettle();
        long heapAfterBytes = usedHeapBytes();
        long heapDeltaBytes = Math.max(0L, heapAfterBytes - heapBeforeBytes);

        QueryExecutor executor = new QueryExecutor(index);
        String[] sampleQueries = {
                "crawler",
                "\"inverted index\"",
                "distributed AND bm25",
                "title:search OR kafka NOT lucene"
        };

        // Warmup
        for (int i = 0; i < Math.min(50, queryIterations); i++) {
            executor.search(sampleQueries[i % sampleQueries.length], 10);
        }

        long[] queryLatenciesNanos = new long[queryIterations];
        for (int i = 0; i < queryIterations; i++) {
            SearchResult res = executor.search(sampleQueries[i % sampleQueries.length], 10);
            queryLatenciesNanos[i] = res.tookNanos();
        }
        Arrays.sort(queryLatenciesNanos);

        double indexSeconds = indexElapsedNanos / 1_000_000_000.0;
        double docsPerSecond = indexSeconds > 0.0 ? docCount / indexSeconds : 0.0;
        long p50Nanos = queryLatenciesNanos[queryIterations / 2];
        long p95Nanos = queryLatenciesNanos[Math.min(queryIterations - 1, (int) (queryIterations * 0.95))];

        return new BenchmarkReport(
                index.liveDocCount(),
                index.fieldIndex(IndexField.TITLE).termDictionary().vocabularySize(),
                index.fieldIndex(IndexField.BODY).termDictionary().vocabularySize(),
                index.fieldIndex(IndexField.BODY).lengthStats().liveTotalTokens(),
                indexElapsedNanos,
                docsPerSecond,
                heapDeltaBytes,
                p50Nanos,
                p95Nanos
        );
    }

    public static List<SearchDocument> generateSyntheticCorpus(int docCount, int wordsPerDoc, long seed) {
        Random random = new Random(seed);
        List<SearchDocument> docs = new ArrayList<>(docCount);
        for (int i = 0; i < docCount; i++) {
            String title = VOCABULARY[random.nextInt(VOCABULARY.length)]
                    + " " + VOCABULARY[random.nextInt(VOCABULARY.length)]
                    + " guide " + i;
            StringBuilder body = new StringBuilder(wordsPerDoc * 8);
            for (int w = 0; w < wordsPerDoc; w++) {
                if (w > 0) {
                    body.append(' ');
                }
                // Skew distribution toward early vocabulary terms to simulate Zipfian frequencies.
                int idx = random.nextDouble() < 0.6
                        ? random.nextInt(Math.min(10, VOCABULARY.length))
                        : random.nextInt(VOCABULARY.length);
                body.append(VOCABULARY[idx]);
            }
            docs.add(new SearchDocument("doc-" + i, title, body.toString()));
        }
        return docs;
    }

    private static long usedHeapBytes() {
        MemoryMXBean bean = ManagementFactory.getMemoryMXBean();
        return bean.getHeapMemoryUsage().getUsed();
    }

    private static void forceGcAndSettle() {
        System.gc();
        try {
            Thread.sleep(20);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    public static void main(String[] args) {
        int docs = args.length > 0 ? Integer.parseInt(args[0]) : 10_000;
        int words = args.length > 1 ? Integer.parseInt(args[1]) : 100;
        int queries = args.length > 2 ? Integer.parseInt(args[2]) : 500;
        BenchmarkReport report = new InMemoryIndexBenchmark().run(docs, words, queries, 42L);
        System.out.printf(
                "Oozly Core Benchmark | docs=%d | bodyVocab=%d | bodyTokens=%d | indexTime=%.3fs | throughput=%.1f docs/s | heapDelta=%.2f MB | queryP50=%.3f ms | queryP95=%.3f ms%n",
                report.indexedDocs(),
                report.bodyVocabularySize(),
                report.bodyTotalTokens(),
                report.indexingNanos() / 1_000_000_000.0,
                report.docsPerSecond(),
                report.heapDeltaBytes() / (1024.0 * 1024.0),
                report.queryP50Nanos() / 1_000_000.0,
                report.queryP95Nanos() / 1_000_000.0
        );
    }

    public record BenchmarkReport(
            int indexedDocs,
            int titleVocabularySize,
            int bodyVocabularySize,
            long bodyTotalTokens,
            long indexingNanos,
            double docsPerSecond,
            long heapDeltaBytes,
            long queryP50Nanos,
            long queryP95Nanos
    ) {
    }
}
