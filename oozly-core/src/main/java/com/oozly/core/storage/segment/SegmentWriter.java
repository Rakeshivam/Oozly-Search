package com.oozly.core.storage.segment;

import com.oozly.core.index.FieldInvertedIndex;
import com.oozly.core.index.InMemorySearchIndex;
import com.oozly.core.index.PostingsCursor;
import com.oozly.core.index.PostingsList;
import com.oozly.core.model.IndexField;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.model.StoredDocumentInfo;
import com.oozly.core.storage.codec.ChecksumUtils;
import com.oozly.core.storage.codec.FormatConstants;
import com.oozly.core.storage.codec.PostingsBinaryCodec;
import com.oozly.core.storage.codec.PostingsCompressionMode;
import com.oozly.core.storage.codec.VarIntCodec;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes an immutable segment directory containing segment.meta, terms.dict, postings.bin, norms.bin, and stored.bin.
 * All files are checksummed with CRC32 trailers and SHA-256 digests and fsynced before segment promotion.
 */
public final class SegmentWriter {

    public static final String META_FILE = "segment.meta";
    public static final String TERMS_FILE = "terms.dict";
    public static final String POSTINGS_FILE = "postings.bin";
    public static final String NORMS_FILE = "norms.bin";

    private SegmentWriter() {
    }

    /**
     * Flushes all live documents from an InMemorySearchIndex into an immutable on-disk segment.
     * Reassigns contiguous localDocIds 0..liveDocCount-1, compacting away any RAM tombstones.
     */
    public static SegmentMetadata writeFromInMemoryIndex(
            Path stagingDir,
            String segmentId,
            InMemorySearchIndex ramIndex,
            PostingsCompressionMode compressionMode,
            long createdAtEpochMillis
    ) throws IOException {
        return writeFromInMemoryIndex(stagingDir, segmentId, ramIndex, Map.of(), compressionMode, createdAtEpochMillis);
    }

    public static SegmentMetadata writeFromInMemoryIndex(
            Path stagingDir,
            String segmentId,
            InMemorySearchIndex ramIndex,
            Map<Integer, SearchDocument> fullDocumentsByInternalId,
            PostingsCompressionMode compressionMode,
            long createdAtEpochMillis
    ) throws IOException {
        int totalAllocated = ramIndex.totalAllocatedDocs();
        int[] oldToNewDocId = new int[totalAllocated];
        List<SearchDocument> liveDocs = new ArrayList<>(ramIndex.liveDocCount());
        Map<IndexField, int[]> fieldLengths = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            fieldLengths.put(field, new int[ramIndex.liveDocCount()]);
        }

        int nextLocalId = 0;
        for (int oldId = 0; oldId < totalAllocated; oldId++) {
            if (!ramIndex.isLive(oldId)) {
                oldToNewDocId[oldId] = -1;
                continue;
            }
            StoredDocumentInfo info = ramIndex.documentInfo(oldId);
            SearchDocument fullDoc = fullDocumentsByInternalId.get(oldId);
            liveDocs.add(fullDoc != null ? fullDoc
                    : new SearchDocument(info.externalDocId(), info.title(), "", info.snippet(),
                    info.publishedAt(), List.of(), info.inboundLinkCount()));
            for (IndexField field : IndexField.values()) {
                fieldLengths.get(field)[nextLocalId] = ramIndex.fieldIndex(field).lengthStats().lengthOf(oldId);
            }
            oldToNewDocId[oldId] = nextLocalId++;
        }

        // Build per-field sorted term postings remapped to contiguous localDocIds.
        Map<IndexField, List<TermPostings>> fieldTerms = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            FieldInvertedIndex fieldIdx = ramIndex.fieldIndex(field);
            List<String> sortedTerms = fieldIdx.termDictionary().sortedTerms();
            List<TermPostings> termEntries = new ArrayList<>();
            for (String term : sortedTerms) {
                PostingsCursor cursor = fieldIdx.cursor(term).orElseThrow();
                PostingsList remapped = new PostingsList();
                int oldDoc;
                while ((oldDoc = cursor.nextDoc()) != PostingsCursor.NO_MORE_DOCS) {
                    int newDoc = oldToNewDocId[oldDoc];
                    if (newDoc >= 0) {
                        remapped.append(newDoc, cursor.copyPositions(), cursor.termFreq());
                    }
                }
                if (remapped.docFreq() > 0) {
                    termEntries.add(new TermPostings(term, remapped));
                }
            }
            fieldTerms.put(field, termEntries);
        }

        return writeSegmentFiles(
                stagingDir, segmentId, liveDocs, fieldLengths, fieldTerms, compressionMode, createdAtEpochMillis);
    }

    /**
     * Low-level segment writer shared by both RAM flush and k-way SegmentMerger.
     */
    public static SegmentMetadata writeSegmentFiles(
            Path stagingDir,
            String segmentId,
            List<SearchDocument> storedDocs,
            Map<IndexField, int[]> fieldLengths,
            Map<IndexField, List<TermPostings>> sortedFieldTerms,
            PostingsCompressionMode compressionMode,
            long createdAtEpochMillis
    ) throws IOException {
        Files.createDirectories(stagingDir);
        int docCount = storedDocs.size();

        // 1. Write stored.bin (Document Store)
        Path storedPath = stagingDir.resolve(DocumentStore.FILE_NAME);
        DocumentStore.writeAll(storedPath, storedDocs);

        // 2. Write norms.bin (Per-doc field lengths)
        Path normsPath = stagingDir.resolve(NORMS_FILE);
        Map<IndexField, Long> fieldTokenSums = writeNorms(normsPath, docCount, fieldLengths);

        // 3. Write postings.bin + terms.dict
        Path postingsPath = stagingDir.resolve(POSTINGS_FILE);
        Path termsPath = stagingDir.resolve(TERMS_FILE);
        writeTermsAndPostings(termsPath, postingsPath, sortedFieldTerms, compressionMode);

        // 4. Compute SHA-256 and CRC32 digests for all segment data files and write segment.meta
        Map<String, ChecksumUtils.FileDigest> digests = new LinkedHashMap<>();
        for (String fileName : List.of(TERMS_FILE, POSTINGS_FILE, NORMS_FILE, DocumentStore.FILE_NAME)) {
            digests.put(fileName, ChecksumUtils.digestFile(stagingDir.resolve(fileName)));
        }

        SegmentMetadata metadata = new SegmentMetadata(
                FormatConstants.FORMAT_VERSION,
                segmentId,
                docCount,
                createdAtEpochMillis,
                fieldTokenSums,
                digests
        );
        writeMeta(stagingDir.resolve(META_FILE), metadata);
        return metadata;
    }

    private static Map<IndexField, Long> writeNorms(
            Path normsPath,
            int docCount,
            Map<IndexField, int[]> fieldLengths
    ) throws IOException {
        Map<IndexField, Long> sums = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            sums.put(field, 0L);
        }

        ByteArrayOutputStream buf = new ByteArrayOutputStream(20 + docCount * IndexField.values().length * 2);
        try (DataOutputStream out = new DataOutputStream(buf)) {
            out.writeInt(FormatConstants.MAGIC_NORMS);
            out.writeInt(FormatConstants.FORMAT_VERSION);
            out.writeInt(docCount);
            out.writeInt(IndexField.values().length);
            for (IndexField field : IndexField.values()) {
                VarIntCodec.writeString(out, field.fieldName());
                int[] lengths = fieldLengths.get(field);
                long sum = 0L;
                for (int i = 0; i < docCount; i++) {
                    int len = lengths != null ? lengths[i] : 0;
                    sum += len;
                    VarIntCodec.writeVarInt(out, len);
                }
                sums.put(field, sum);
            }
            out.flush();
        }
        writeFramedBytes(normsPath, buf.toByteArray());
        return sums;
    }

    private static void writeTermsAndPostings(
            Path termsPath,
            Path postingsPath,
            Map<IndexField, List<TermPostings>> sortedFieldTerms,
            PostingsCompressionMode compressionMode
    ) throws IOException {
        ByteArrayOutputStream postingsBuf = new ByteArrayOutputStream(1024);
        ByteArrayOutputStream termsBuf = new ByteArrayOutputStream(1024);

        try (DataOutputStream pOut = new DataOutputStream(postingsBuf);
             DataOutputStream tOut = new DataOutputStream(termsBuf)) {

            pOut.writeInt(FormatConstants.MAGIC_POSTINGS);
            pOut.writeInt(FormatConstants.FORMAT_VERSION);
            pOut.writeByte(compressionMode.code());

            tOut.writeInt(FormatConstants.MAGIC_TERMS);
            tOut.writeInt(FormatConstants.FORMAT_VERSION);
            tOut.writeInt(IndexField.values().length);

            for (IndexField field : IndexField.values()) {
                VarIntCodec.writeString(tOut, field.fieldName());
                List<TermPostings> entries = sortedFieldTerms.getOrDefault(field, List.of());
                tOut.writeInt(entries.size());

                for (TermPostings entry : entries) {
                    long offset = postingsBuf.size();
                    byte[] encodedSlice = PostingsBinaryCodec.encode(entry.postings(), compressionMode);
                    pOut.write(encodedSlice);

                    VarIntCodec.writeString(tOut, entry.term());
                    VarIntCodec.writeVarInt(tOut, entry.postings().docFreq());
                    VarIntCodec.writeVarLong(tOut, entry.postings().totalTermFreq());
                    tOut.writeLong(offset);
                    VarIntCodec.writeVarInt(tOut, encodedSlice.length);
                }
            }

            pOut.flush();
            tOut.flush();
        }

        writeFramedBytes(postingsPath, postingsBuf.toByteArray());
        writeFramedBytes(termsPath, termsBuf.toByteArray());
    }

    private static void writeMeta(Path metaPath, SegmentMetadata meta) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(512);
        try (DataOutputStream out = new DataOutputStream(buf)) {
            out.writeInt(FormatConstants.MAGIC_META);
            out.writeInt(meta.formatVersion());
            VarIntCodec.writeString(out, meta.segmentId());
            out.writeInt(meta.docCount());
            out.writeLong(meta.createdAtEpochMillis());

            out.writeInt(IndexField.values().length);
            for (IndexField field : IndexField.values()) {
                VarIntCodec.writeString(out, field.fieldName());
                out.writeLong(meta.fieldTokenSums().getOrDefault(field, 0L));
            }

            out.writeInt(meta.fileDigests().size());
            for (Map.Entry<String, ChecksumUtils.FileDigest> entry : meta.fileDigests().entrySet()) {
                VarIntCodec.writeString(out, entry.getKey());
                ChecksumUtils.FileDigest d = entry.getValue();
                out.writeLong(d.size());
                out.writeInt(d.crc32());
                out.writeInt(d.sha256().length);
                out.write(d.sha256());
            }
            out.flush();
        }
        writeFramedBytes(metaPath, buf.toByteArray());
    }

    private static void writeFramedBytes(Path path, byte[] payloadWithoutCrc) throws IOException {
        int crc = ChecksumUtils.crc32(payloadWithoutCrc, 0, payloadWithoutCrc.length);
        ByteBuffer full = ByteBuffer.allocate(payloadWithoutCrc.length + 4);
        full.put(payloadWithoutCrc);
        full.putInt(crc);
        Files.write(path, full.array());
        ChecksumUtils.fsyncFile(path);
    }

    public record TermPostings(String term, PostingsList postings) {
    }
}
