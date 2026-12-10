package com.oozly.core.storage.engine;

import com.oozly.core.analysis.StandardAnalyzer;
import com.oozly.core.analysis.TextAnalyzer;
import com.oozly.core.index.InMemorySearchIndex;
import com.oozly.core.index.SearchableSegment;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.query.QueryParser;
import com.oozly.core.search.BM25Similarity;
import com.oozly.core.search.QueryExecutor;
import com.oozly.core.search.SearchResult;
import com.oozly.core.storage.codec.FormatConstants;
import com.oozly.core.storage.codec.PostingsCompressionMode;
import com.oozly.core.storage.manifest.IndexManifest;
import com.oozly.core.storage.manifest.ManifestStore;
import com.oozly.core.storage.segment.DeletesFileCodec;
import com.oozly.core.storage.segment.SegmentMerger;
import com.oozly.core.storage.segment.SegmentMetadata;
import com.oozly.core.storage.segment.SegmentReader;
import com.oozly.core.storage.segment.SegmentWriter;
import com.oozly.core.storage.wal.WriteAheadLog;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Durable segment-based search engine supporting WAL recovery, immutable segments, atomic
 * manifest commits, deleted document tracking, segment merging, and reference-counted readers.
 */
public final class PersistentSearchEngine implements Closeable {

    private final Path rootDir;
    private final Path segmentsDir;
    private final Path stagingDir;
    private final Path deletesDir;
    private final ManifestStore manifestStore;
    private final WriteAheadLog wal;
    private final TextAnalyzer analyzer;
    private final PostingsCompressionMode compressionMode;
    private final QueryExecutor queryExecutor;
    private final int autoFlushThreshold;

    private final Object writeLock = new Object();
    private final ReentrantReadWriteLock ramLock = new ReentrantReadWriteLock();

    private final AtomicReference<IndexSnapshot> activeSnapshot;

    private InMemorySearchIndex ramBuffer;
    private final Map<Integer, SearchDocument> fullRamDocs = new HashMap<>();
    private final Map<String, BitSet> uncommittedDeletesBySegId = new HashMap<>();
    private final Map<String, DocLocation> committedDocLocations = new HashMap<>();

    private long currentGeneration;
    private long nextWalSeqNo;
    private long nextSegmentSeq;
    private boolean walTruncatedIncompleteTailOnOpen;

    private PersistentSearchEngine(
            Path rootDir,
            ManifestStore manifestStore,
            WriteAheadLog wal,
            TextAnalyzer analyzer,
            PostingsCompressionMode compressionMode,
            int autoFlushThreshold,
            IndexSnapshot initialSnapshot,
            long currentGeneration,
            long nextWalSeqNo,
            long nextSegmentSeq,
            boolean walTruncatedIncompleteTailOnOpen
    ) {
        this.rootDir = rootDir;
        this.segmentsDir = rootDir.resolve("segments");
        this.stagingDir = rootDir.resolve("staging");
        this.deletesDir = rootDir.resolve("deletes");
        this.manifestStore = manifestStore;
        this.wal = wal;
        this.analyzer = analyzer;
        this.compressionMode = compressionMode;
        this.autoFlushThreshold = autoFlushThreshold;
        this.queryExecutor = new QueryExecutor(List.of(), new BM25Similarity(), new QueryParser(analyzer));
        this.activeSnapshot = new AtomicReference<>(initialSnapshot);
        this.ramBuffer = new InMemorySearchIndex(analyzer);
        this.currentGeneration = currentGeneration;
        this.nextWalSeqNo = nextWalSeqNo;
        this.nextSegmentSeq = nextSegmentSeq;
        this.walTruncatedIncompleteTailOnOpen = walTruncatedIncompleteTailOnOpen;
    }

    public static PersistentSearchEngine open(Path rootDir) throws IOException {
        return open(rootDir, StandardAnalyzer.defaultAnalyzer(), PostingsCompressionMode.DELTA_VARINT, 0, true);
    }

    public static PersistentSearchEngine open(
            Path rootDir,
            TextAnalyzer analyzer,
            PostingsCompressionMode compressionMode,
            int autoFlushThreshold,
            boolean fsyncWal
    ) throws IOException {
        Objects.requireNonNull(rootDir, "rootDir must not be null");
        Files.createDirectories(rootDir);
        Path segmentsDir = rootDir.resolve("segments");
        Path stagingDir = rootDir.resolve("staging");
        Path deletesDir = rootDir.resolve("deletes");
        Path manifestsDir = rootDir.resolve("manifests");
        Path walFile = rootDir.resolve("wal").resolve("wal.log");

        Files.createDirectories(segmentsDir);
        Files.createDirectories(stagingDir);
        Files.createDirectories(deletesDir);
        cleanupIncompleteStaging(stagingDir);
        cleanupTempFiles(manifestsDir);
        cleanupTempFiles(deletesDir);

        ManifestStore manifestStore = new ManifestStore(manifestsDir);
        IndexManifest manifest = manifestStore.loadCurrent().orElse(null);

        long generation = manifest != null ? manifest.generation() : 0L;
        long lastCommittedWalSeq = manifest != null ? manifest.lastCommittedWalSeqNo() : 0L;
        long maxSegNum = 0L;

        List<SegmentHandle> handles = new ArrayList<>();
        if (manifest != null) {
            for (IndexManifest.SegmentEntry entry : manifest.segments()) {
                Path segPath = segmentsDir.resolve(entry.segmentId());
                SegmentReader reader = SegmentReader.open(segPath);
                BitSet deleted = new BitSet();
                if (entry.hasDeletes()) {
                    Path delPath = deletesDir.resolve(entry.deleteFileName());
                    deleted = DeletesFileCodec.read(delPath, entry.segmentId());
                }
                handles.add(new SegmentHandle(new SegmentResource(reader), deleted, entry.deleteFileName(), entry.deleteGeneration()));
                maxSegNum = Math.max(maxSegNum, parseSegmentSequence(entry.segmentId()));
            }
        }

        IndexSnapshot snapshot = new IndexSnapshot(generation, handles);
        WriteAheadLog wal = new WriteAheadLog(walFile, fsyncWal);
        WriteAheadLog.RecoveryResult recovery = wal.recoverAfter(lastCommittedWalSeq);

        long nextWal = Math.max(lastCommittedWalSeq, recovery.maxSeqNo()) + 1L;
        PersistentSearchEngine engine = new PersistentSearchEngine(
                rootDir,
                manifestStore,
                wal,
                analyzer,
                compressionMode,
                autoFlushThreshold,
                snapshot,
                generation,
                nextWal,
                maxSegNum + 1L,
                recovery.truncatedIncompleteTail()
        );

        engine.populateCommittedLocations(handles);
        for (WriteAheadLog.WalRecord record : recovery.records()) {
            if (record.opType() == WriteAheadLog.OpType.ADD) {
                engine.applyAddInMemory(record.document());
            } else if (record.opType() == WriteAheadLog.OpType.DELETE) {
                engine.applyDeleteInMemory(record.externalDocId());
            }
        }
        return engine;
    }

    public void indexDocument(SearchDocument document) throws IOException {
        Objects.requireNonNull(document, "document must not be null");
        synchronized (writeLock) {
            long seq = nextWalSeqNo++;
            wal.appendAdd(seq, document);
            ramLock.writeLock().lock();
            try {
                applyAddInMemory(document);
            } finally {
                ramLock.writeLock().unlock();
            }
            if (autoFlushThreshold > 0 && ramBuffer.liveDocCount() >= autoFlushThreshold) {
                commit();
            }
        }
    }

    public void deleteDocument(String externalDocId) throws IOException {
        Objects.requireNonNull(externalDocId, "externalDocId must not be null");
        synchronized (writeLock) {
            long seq = nextWalSeqNo++;
            wal.appendDelete(seq, externalDocId);
            ramLock.writeLock().lock();
            try {
                applyDeleteInMemory(externalDocId);
            } finally {
                ramLock.writeLock().unlock();
            }
        }
    }

    /**
     * Atomically flushes buffered RAM documents and pending tombstones into an immutable generation.
     */
    public long commit() throws IOException {
        synchronized (writeLock) {
            IndexSnapshot currentSnap = activeSnapshot.get();
            List<SegmentHandle> currentHandles = currentSnap.segmentHandles();

            boolean hasRamDocs;
            boolean hasDeletes;
            ramLock.readLock().lock();
            try {
                hasRamDocs = ramBuffer.liveDocCount() > 0;
                hasDeletes = !uncommittedDeletesBySegId.isEmpty();
            } finally {
                ramLock.readLock().unlock();
            }

            if (!hasRamDocs && !hasDeletes) {
                return currentGeneration;
            }

            long newGeneration = currentGeneration + 1L;
            long committedWalSeq = nextWalSeqNo - 1L;

            List<SegmentHandle> nextHandles = new ArrayList<>();
            List<IndexManifest.SegmentEntry> manifestEntries = new ArrayList<>();
            List<Path> newDeleteFiles = new ArrayList<>();
            List<Path> obsoleteDeleteFiles = new ArrayList<>();

            // 1. Update delete bitsets on existing segments without mutating segments themselves.
            for (SegmentHandle handle : currentHandles) {
                BitSet extraDeletes;
                ramLock.readLock().lock();
                try {
                    extraDeletes = uncommittedDeletesBySegId.get(handle.segmentId());
                } finally {
                    ramLock.readLock().unlock();
                }

                if (extraDeletes == null || extraDeletes.isEmpty()) {
                    nextHandles.add(handle);
                    manifestEntries.add(new IndexManifest.SegmentEntry(
                            handle.segmentId(),
                            handle.reader().docCount(),
                            handle.deleteFileName(),
                            handle.deleteGeneration()
                    ));
                } else {
                    BitSet mergedDeletes = handle.copyDeletedBitSet();
                    mergedDeletes.or(extraDeletes);
                    String newDelFile = handle.segmentId() + ".v" + newGeneration + ".del";
                    DeletesFileCodec.write(deletesDir.resolve(newDelFile), handle.segmentId(), newGeneration, mergedDeletes);
                    newDeleteFiles.add(deletesDir.resolve(newDelFile));
                    if (handle.deleteFileName() != null) {
                        obsoleteDeleteFiles.add(deletesDir.resolve(handle.deleteFileName()));
                    }
                    SegmentHandle updatedHandle = new SegmentHandle(
                            handle.resource(), mergedDeletes, newDelFile, newGeneration);
                    nextHandles.add(updatedHandle);
                    manifestEntries.add(new IndexManifest.SegmentEntry(
                            handle.segmentId(),
                            handle.reader().docCount(),
                            newDelFile,
                            newGeneration
                    ));
                }
            }

            // 2. Write new immutable segment from RAM buffer into staging -> atomic move to segments/
            SegmentHandle newSegmentHandle = null;
            if (hasRamDocs) {
                String newSegId = String.format("seg-%08d", nextSegmentSeq++);
                Path stagedSeg = stagingDir.resolve(newSegId);
                Path finalSeg = segmentsDir.resolve(newSegId);

                SegmentMetadata meta = SegmentWriter.writeFromInMemoryIndex(
                        stagedSeg, newSegId, ramBuffer, fullRamDocs, compressionMode, System.currentTimeMillis());
                moveDirectoryAtomically(stagedSeg, finalSeg);

                SegmentReader newReader = SegmentReader.open(finalSeg);
                newSegmentHandle = new SegmentHandle(new SegmentResource(newReader), new BitSet(), null, 0L);
                nextHandles.add(newSegmentHandle);
                manifestEntries.add(new IndexManifest.SegmentEntry(newSegId, meta.docCount(), null, 0L));
            }

            // 3. Publish new manifest atomically before readers can see new segment.
            IndexManifest nextManifest = new IndexManifest(
                    FormatConstants.FORMAT_VERSION, newGeneration, committedWalSeq, manifestEntries);
            manifestStore.publishAtomically(nextManifest);

            // 4. Swap active snapshot and clear RAM buffer under ramLock.writeLock()
            IndexSnapshot nextSnapshot = new IndexSnapshot(newGeneration, nextHandles);
            IndexSnapshot oldSnapshot;
            ramLock.writeLock().lock();
            try {
                oldSnapshot = activeSnapshot.getAndSet(nextSnapshot);
                currentGeneration = newGeneration;
                ramBuffer = new InMemorySearchIndex(analyzer);
                fullRamDocs.clear();
                uncommittedDeletesBySegId.clear();
                populateCommittedLocations(nextHandles);
            } finally {
                ramLock.writeLock().unlock();
            }

            oldSnapshot.release();
            wal.resetAfterCheckpoint();
            for (Path obsoleteDel : obsoleteDeleteFiles) {
                Files.deleteIfExists(obsoleteDel);
            }
            return newGeneration;
        }
    }

    /**
     * Merges all committed segments into one compacted immutable segment, reclaiming deleted docs
     * and retiring old segments safely via snapshot reference counting.
     */
    public long mergeAllSegments() throws IOException {
        synchronized (writeLock) {
            commit();
            IndexSnapshot currentSnap = activeSnapshot.get();
            List<SegmentHandle> currentHandles = currentSnap.segmentHandles();
            if (currentHandles.isEmpty()) {
                return currentGeneration;
            }
            if (currentHandles.size() == 1 && currentHandles.get(0).copyDeletedBitSet().isEmpty()) {
                return currentGeneration;
            }

            long newGeneration = currentGeneration + 1L;
            long committedWalSeq = nextWalSeqNo - 1L;
            String mergedSegId = String.format("seg-%08d", nextSegmentSeq++);
            Path stagedSeg = stagingDir.resolve(mergedSegId);
            Path finalSeg = segmentsDir.resolve(mergedSegId);

            List<SegmentMerger.MergeSource> sources = currentHandles.stream()
                    .map(h -> new SegmentMerger.MergeSource(h.reader(), h.copyDeletedBitSet()))
                    .toList();

            SegmentMetadata mergedMeta = SegmentMerger.merge(
                    sources, stagedSeg, mergedSegId, compressionMode, System.currentTimeMillis());

            List<SegmentHandle> nextHandles = new ArrayList<>();
            List<IndexManifest.SegmentEntry> manifestEntries = new ArrayList<>();
            if (mergedMeta.docCount() > 0) {
                moveDirectoryAtomically(stagedSeg, finalSeg);
                SegmentReader mergedReader = SegmentReader.open(finalSeg);
                nextHandles.add(new SegmentHandle(new SegmentResource(mergedReader), new BitSet(), null, 0L));
                manifestEntries.add(new IndexManifest.SegmentEntry(mergedSegId, mergedMeta.docCount(), null, 0L));
            } else {
                deleteDirectoryRecursively(stagedSeg);
            }

            IndexManifest nextManifest = new IndexManifest(
                    FormatConstants.FORMAT_VERSION, newGeneration, committedWalSeq, manifestEntries);
            manifestStore.publishAtomically(nextManifest);

            IndexSnapshot nextSnapshot = new IndexSnapshot(newGeneration, nextHandles);
            IndexSnapshot oldSnapshot;
            ramLock.writeLock().lock();
            try {
                oldSnapshot = activeSnapshot.getAndSet(nextSnapshot);
                currentGeneration = newGeneration;
                populateCommittedLocations(nextHandles);
            } finally {
                ramLock.writeLock().unlock();
            }

            // Mark merged segments retired; actual deletion awaits all active SnapshotLeases closing.
            for (SegmentHandle oldHandle : currentHandles) {
                oldHandle.markRetired();
            }
            oldSnapshot.release();

            for (SegmentHandle oldHandle : currentHandles) {
                if (oldHandle.deleteFileName() != null) {
                    Files.deleteIfExists(deletesDir.resolve(oldHandle.deleteFileName()));
                }
            }
            return newGeneration;
        }
    }

    /**
     * Acquires a pinned SnapshotLease over committed segments for safe multi-query or concurrent reading.
     */
    public SnapshotLease acquireCommittedLease() {
        while (true) {
            IndexSnapshot snap = activeSnapshot.get();
            if (snap.tryRetain()) {
                List<SearchableSegment> segs = new ArrayList<>(snap.segmentHandles());
                return new SnapshotLease(snap, segs, queryExecutor);
            }
        }
    }

    /**
     * Executes a search across both committed immutable segments and uncommitted WAL-backed RAM docs.
     */
    public SearchResult search(String rawQuery, int topK) {
        IndexSnapshot snap;
        while (true) {
            snap = activeSnapshot.get();
            if (snap.tryRetain()) {
                break;
            }
        }

        try {
            ramLock.readLock().lock();
            try {
                List<SearchableSegment> allSegments = new ArrayList<>(snap.segmentHandles().size() + 1);
                for (SegmentHandle handle : snap.segmentHandles()) {
                    BitSet extra = uncommittedDeletesBySegId.get(handle.segmentId());
                    allSegments.add(handle.withExtraDeletes(extra));
                }
                if (ramBuffer.liveDocCount() > 0) {
                    allSegments.add(ramBuffer);
                }
                return queryExecutor.search(allSegments, rawQuery, topK);
            } finally {
                ramLock.readLock().unlock();
            }
        } finally {
            snap.release();
        }
    }

    public long currentGeneration() {
        return currentGeneration;
    }

    public int committedSegmentCount() {
        return activeSnapshot.get().segmentHandles().size();
    }

    public int totalLiveDocCount() {
        try (SnapshotLease ignored = acquireCommittedLease()) {
            ramLock.readLock().lock();
            try {
                IndexSnapshot snap = activeSnapshot.get();
                int count = ramBuffer.liveDocCount();
                for (SegmentHandle handle : snap.segmentHandles()) {
                    BitSet extra = uncommittedDeletesBySegId.get(handle.segmentId());
                    count += handle.withExtraDeletes(extra).liveDocCount();
                }
                return count;
            } finally {
                ramLock.readLock().unlock();
            }
        }
    }

    public boolean wasWalTailTruncatedOnOpen() {
        return walTruncatedIncompleteTailOnOpen;
    }

    @Override
    public void close() throws IOException {
        synchronized (writeLock) {
            IndexSnapshot snap = activeSnapshot.get();
            for (SegmentHandle handle : snap.segmentHandles()) {
                handle.resource().closeWithoutDelete();
            }
            wal.close();
        }
    }

    private void applyAddInMemory(SearchDocument document) {
        DocLocation committedLoc = committedDocLocations.remove(document.docId());
        if (committedLoc != null) {
            uncommittedDeletesBySegId
                    .computeIfAbsent(committedLoc.segmentId(), ignored -> new BitSet())
                    .set(committedLoc.localDocId());
        }
        int internalId = ramBuffer.indexDocument(document);
        fullRamDocs.put(internalId, document);
    }

    private void applyDeleteInMemory(String externalDocId) {
        ramBuffer.deleteByDocId(externalDocId);
        DocLocation committedLoc = committedDocLocations.remove(externalDocId);
        if (committedLoc != null) {
            uncommittedDeletesBySegId
                    .computeIfAbsent(committedLoc.segmentId(), ignored -> new BitSet())
                    .set(committedLoc.localDocId());
        }
    }

    private void populateCommittedLocations(List<SegmentHandle> handles) throws IOException {
        committedDocLocations.clear();
        for (SegmentHandle handle : handles) {
            int docCount = handle.reader().docCount();
            for (int localId = 0; localId < docCount; localId++) {
                if (handle.isLive(localId)) {
                    String externalId = handle.reader().readStoredDocument(localId).docId();
                    committedDocLocations.put(externalId, new DocLocation(handle.segmentId(), localId));
                }
            }
        }
    }

    private static long parseSegmentSequence(String segmentId) {
        if (segmentId != null && segmentId.startsWith("seg-")) {
            try {
                return Long.parseLong(segmentId.substring(4));
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private static void moveDirectoryAtomically(Path src, Path dst) throws IOException {
        try {
            Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(src, dst);
        }
    }

    private static void cleanupIncompleteStaging(Path stagingDir) throws IOException {
        if (!Files.isDirectory(stagingDir)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(stagingDir)) {
            for (Path entry : stream) {
                deleteDirectoryRecursively(entry);
            }
        }
    }

    private static void cleanupTempFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.tmp")) {
            for (Path tmp : stream) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private static void deleteDirectoryRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        if (!Files.isDirectory(dir)) {
            Files.deleteIfExists(dir);
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path entry : stream) {
                deleteDirectoryRecursively(entry);
            }
        }
        Files.deleteIfExists(dir);
    }

    private record DocLocation(String segmentId, int localDocId) {
    }
}
