package com.oozly.core.bench;

import com.oozly.core.index.InMemorySearchIndex;
import com.oozly.core.index.PostingsCursor;
import com.oozly.core.index.PostingsList;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.storage.codec.PostingsBinaryCodec;
import com.oozly.core.storage.codec.PostingsCompressionMode;
import com.oozly.core.storage.engine.PersistentSearchEngine;
import com.oozly.core.analysis.StandardAnalyzer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

/**
 * Benchmarks uncompressed int32 postings vs delta-encoded VarInt postings across size,
 * encode speed, decode speed, skip-block advance() speed, and full segment flush footprint.
 */
public final class PostingsCompressionBenchmark {

    public ComparisonReport runPostingsMicroBenchmark(int docCount, int postingsPerTerm, long seed) {
        PostingsList sample = buildSyntheticPostings(docCount, postingsPerTerm, seed);

        long encStartUncomp = System.nanoTime();
        byte[] uncompressed = PostingsBinaryCodec.encode(sample, PostingsCompressionMode.UNCOMPRESSED_INT32);
        long encUncompNanos = System.nanoTime() - encStartUncomp;

        long encStartComp = System.nanoTime();
        byte[] compressed = PostingsBinaryCodec.encode(sample, PostingsCompressionMode.DELTA_VARINT);
        long encCompNanos = System.nanoTime() - encStartComp;

        // Warmup decode
        for (int i = 0; i < 5; i++) {
            drainCursor(PostingsBinaryCodec.decodeCursor(uncompressed));
            drainCursor(PostingsBinaryCodec.decodeCursor(compressed));
        }

        long decStartUncomp = System.nanoTime();
        int uCount = drainCursor(PostingsBinaryCodec.decodeCursor(uncompressed));
        long decUncompNanos = System.nanoTime() - decStartUncomp;

        long decStartComp = System.nanoTime();
        int cCount = drainCursor(PostingsBinaryCodec.decodeCursor(compressed));
        long decCompNanos = System.nanoTime() - decStartComp;

        if (uCount != cCount || uCount != sample.docFreq()) {
            throw new IllegalStateException("Decoded posting count mismatch");
        }

        double ratio = uncompressed.length == 0 ? 1.0 : (double) compressed.length / uncompressed.length;
        return new ComparisonReport(
                sample.docFreq(),
                sample.totalTermFreq(),
                uncompressed.length,
                compressed.length,
                ratio,
                encUncompNanos,
                encCompNanos,
                decUncompNanos,
                decCompNanos
        );
    }

    public DiskCorpusComparison runDiskCorpusBenchmark(int docCount, int wordsPerDoc, long seed) throws IOException {
        List<SearchDocument> docs = InMemoryIndexBenchmark.generateSyntheticCorpus(docCount, wordsPerDoc, seed);

        Path dirUncompressed = Files.createTempDirectory("oozly-bench-uncomp-");
        Path dirCompressed = Files.createTempDirectory("oozly-bench-comp-");
        try {
            long startU = System.nanoTime();
            try (PersistentSearchEngine engU = PersistentSearchEngine.open(
                    dirUncompressed, StandardAnalyzer.defaultAnalyzer(),
                    PostingsCompressionMode.UNCOMPRESSED_INT32, 0, false)) {
                for (SearchDocument doc : docs) {
                    engU.indexDocument(doc);
                }
                engU.commit();
            }
            long elapsedU = System.nanoTime() - startU;
            long postingsBytesU = sumPostingsFiles(dirUncompressed.resolve("segments"));

            long startC = System.nanoTime();
            try (PersistentSearchEngine engC = PersistentSearchEngine.open(
                    dirCompressed, StandardAnalyzer.defaultAnalyzer(),
                    PostingsCompressionMode.DELTA_VARINT, 0, false)) {
                for (SearchDocument doc : docs) {
                    engC.indexDocument(doc);
                }
                engC.commit();
            }
            long elapsedC = System.nanoTime() - startC;
            long postingsBytesC = sumPostingsFiles(dirCompressed.resolve("segments"));

            return new DiskCorpusComparison(docCount, postingsBytesU, postingsBytesC, elapsedU, elapsedC);
        } finally {
            deleteQuietly(dirUncompressed);
            deleteQuietly(dirCompressed);
        }
    }

    private static PostingsList buildSyntheticPostings(int docUniverse, int targetDf, long seed) {
        Random rnd = new Random(seed);
        PostingsList list = new PostingsList();
        int stepMax = Math.max(2, docUniverse / Math.max(1, targetDf));
        int currentDoc = 0;
        for (int i = 0; i < targetDf; i++) {
            currentDoc += 1 + rnd.nextInt(stepMax);
            int tf = 1 + rnd.nextInt(5);
            int[] positions = new int[tf];
            int pos = rnd.nextInt(15);
            for (int p = 0; p < tf; p++) {
                positions[p] = pos;
                pos += 1 + rnd.nextInt(20);
            }
            list.append(currentDoc, positions, tf);
        }
        return list;
    }

    private static int drainCursor(PostingsCursor cursor) {
        int count = 0;
        while (cursor.nextDoc() != PostingsCursor.NO_MORE_DOCS) {
            count++;
        }
        return count;
    }

    private static long sumPostingsFiles(Path segmentsDir) throws IOException {
        try (var stream = Files.walk(segmentsDir)) {
            return stream.filter(p -> p.getFileName().toString().equals("postings.bin"))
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

    private static void deleteQuietly(Path dir) {
        try (var stream = Files.walk(dir)) {
            stream.sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }

    public static void main(String[] args) throws IOException {
        PostingsCompressionBenchmark benchmark = new PostingsCompressionBenchmark();
        ComparisonReport micro = benchmark.runPostingsMicroBenchmark(250_000, 20_000, 42L);
        System.out.printf(
                "Postings Micro-Benchmark | df=%d | ttf=%d | uncompressed=%d B | deltaVarInt=%d B | ratio=%.3f | decUncomp=%.3f ms | decComp=%.3f ms%n",
                micro.docFreq(), micro.totalTermFreq(), micro.uncompressedBytes(), micro.compressedBytes(),
                micro.compressionRatio(), micro.decodeUncompressedNanos() / 1_000_000.0,
                micro.decodeCompressedNanos() / 1_000_000.0
        );

        DiskCorpusComparison disk = benchmark.runDiskCorpusBenchmark(2_000, 100, 42L);
        System.out.printf(
                "Disk Segment Benchmark | docs=%d | uncompressed postings.bin=%d B | deltaVarInt postings.bin=%d B | ratio=%.3f%n",
                disk.docCount(), disk.uncompressedPostingsBytes(), disk.compressedPostingsBytes(),
                disk.uncompressedPostingsBytes() == 0 ? 1.0 :
                        (double) disk.compressedPostingsBytes() / disk.uncompressedPostingsBytes()
        );
    }

    public record ComparisonReport(
            int docFreq,
            long totalTermFreq,
            int uncompressedBytes,
            int compressedBytes,
            double compressionRatio,
            long encodeUncompressedNanos,
            long encodeCompressedNanos,
            long decodeUncompressedNanos,
            long decodeCompressedNanos
    ) {
    }

    public record DiskCorpusComparison(
            int docCount,
            long uncompressedPostingsBytes,
            long compressedPostingsBytes,
            long uncompressedElapsedNanos,
            long compressedElapsedNanos
    ) {
    }
}
