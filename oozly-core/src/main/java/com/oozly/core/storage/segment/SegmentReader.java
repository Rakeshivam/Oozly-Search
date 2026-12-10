package com.oozly.core.storage.segment;

import com.oozly.core.index.PostingsCursor;
import com.oozly.core.model.IndexField;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.storage.codec.ChecksumUtils;
import com.oozly.core.storage.codec.CorruptIndexException;
import com.oozly.core.storage.codec.FormatConstants;
import com.oozly.core.storage.codec.IncompatibleFormatException;
import com.oozly.core.storage.codec.PostingsBinaryCodec;
import com.oozly.core.storage.codec.PostingsCompressionMode;
import com.oozly.core.storage.codec.VarIntCodec;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Read-only, checksum-verified reader over a single immutable segment directory.
 * Reads term slices from postings.bin and documents from stored.bin on demand via FileChannels.
 */
public final class SegmentReader implements Closeable {

    private final Path segmentDir;
    private final SegmentMetadata metadata;
    private final Map<IndexField, Map<String, TermSliceMeta>> termsByField;
    private final Map<IndexField, int[]> fieldLengths;
    private final FileChannel postingsChannel;
    private final DocumentStore.Reader documentStoreReader;

    private SegmentReader(
            Path segmentDir,
            SegmentMetadata metadata,
            Map<IndexField, Map<String, TermSliceMeta>> termsByField,
            Map<IndexField, int[]> fieldLengths,
            FileChannel postingsChannel,
            DocumentStore.Reader documentStoreReader
    ) {
        this.segmentDir = segmentDir;
        this.metadata = metadata;
        this.termsByField = termsByField;
        this.fieldLengths = fieldLengths;
        this.postingsChannel = postingsChannel;
        this.documentStoreReader = documentStoreReader;
    }

    public static SegmentReader open(Path segmentDir) throws IOException {
        if (!Files.isDirectory(segmentDir)) {
            throw new CorruptIndexException("Segment directory does not exist: " + segmentDir);
        }

        // 1. Read & verify segment.meta
        SegmentMetadata meta = readAndVerifyMeta(segmentDir.resolve(SegmentWriter.META_FILE));

        // 2. Verify SHA-256, CRC32, and file sizes of every constituent file
        for (String required : List.of(SegmentWriter.TERMS_FILE, SegmentWriter.POSTINGS_FILE,
                SegmentWriter.NORMS_FILE, DocumentStore.FILE_NAME)) {
            ChecksumUtils.FileDigest expected = meta.fileDigests().get(required);
            if (expected == null) {
                throw new CorruptIndexException("Missing file digest entry for " + required + " in segment.meta");
            }
            ChecksumUtils.verifyFileDigest(segmentDir.resolve(required), expected);
        }

        // 3. Verify postings.bin header & trailer CRC32
        Path postingsPath = segmentDir.resolve(SegmentWriter.POSTINGS_FILE);
        verifyPostingsFileHeaderAndCrc(postingsPath);

        // 4. Load norms.bin
        Path normsPath = segmentDir.resolve(SegmentWriter.NORMS_FILE);
        Map<IndexField, int[]> norms = readNorms(normsPath, meta.docCount());

        // 5. Load terms.dict
        Map<IndexField, Map<String, TermSliceMeta>> terms = readTerms(segmentDir.resolve(SegmentWriter.TERMS_FILE));

        // 6. Open lazy channels for postings.bin and stored.bin
        FileChannel postingsCh = FileChannel.open(postingsPath, StandardOpenOption.READ);
        try {
            DocumentStore.Reader storeReader = DocumentStore.Reader.open(segmentDir.resolve(DocumentStore.FILE_NAME));
            return new SegmentReader(segmentDir, meta, terms, norms, postingsCh, storeReader);
        } catch (IOException | RuntimeException ex) {
            postingsCh.close();
            throw ex;
        }
    }

    public Optional<PostingsCursor> postingsCursor(IndexField field, String analyzedTerm, BitSet deletedLocalDocs) throws IOException {
        TermSliceMeta sliceMeta = termsByField.getOrDefault(field, Map.of()).get(analyzedTerm);
        if (sliceMeta == null) {
            return Optional.empty();
        }
        ByteBuffer buf = ByteBuffer.allocate(sliceMeta.byteLength());
        long pos = sliceMeta.postingsOffset();
        while (buf.hasRemaining()) {
            int read = postingsChannel.read(buf, pos);
            if (read < 0) {
                throw new CorruptIndexException("Unexpected EOF reading postings slice for term " + analyzedTerm);
            }
            pos += read;
        }
        PostingsCursor raw = PostingsBinaryCodec.decodeCursor(buf.array());
        if (deletedLocalDocs == null || deletedLocalDocs.isEmpty()) {
            return Optional.of(raw);
        }
        return Optional.of(new DeletedLocalFilteringCursor(raw, deletedLocalDocs));
    }

    public int docFreq(IndexField field, String analyzedTerm) {
        TermSliceMeta slice = termsByField.getOrDefault(field, Map.of()).get(analyzedTerm);
        return slice == null ? 0 : slice.docFreq();
    }

    public List<String> sortedTerms(IndexField field) {
        return new ArrayList<>(termsByField.getOrDefault(field, Map.of()).keySet());
    }

    public int docLength(IndexField field, int localDocId) {
        int[] lengths = fieldLengths.get(field);
        return lengths == null ? 0 : lengths[localDocId];
    }

    public SearchDocument readStoredDocument(int localDocId) throws IOException {
        return documentStoreReader.read(localDocId);
    }

    public SegmentMetadata metadata() {
        return metadata;
    }

    public Path segmentDir() {
        return segmentDir;
    }

    public int docCount() {
        return metadata.docCount();
    }

    @Override
    public void close() throws IOException {
        IOException firstError = null;
        try {
            documentStoreReader.close();
        } catch (IOException ex) {
            firstError = ex;
        }
        try {
            postingsChannel.close();
        } catch (IOException ex) {
            if (firstError == null) {
                firstError = ex;
            }
        }
        if (firstError != null) {
            throw firstError;
        }
    }

    private static SegmentMetadata readAndVerifyMeta(Path metaPath) throws IOException {
        ByteBuffer body = ChecksumUtils.readAndVerifyFramedFile(
                metaPath, FormatConstants.MAGIC_META, FormatConstants.FORMAT_VERSION);
        String segmentId = VarIntCodec.readString(body);
        int docCount = body.getInt();
        long createdAt = body.getLong();

        int fieldCount = body.getInt();
        Map<IndexField, Long> tokenSums = new EnumMap<>(IndexField.class);
        for (int i = 0; i < fieldCount; i++) {
            IndexField field = IndexField.fromName(VarIntCodec.readString(body));
            long sum = body.getLong();
            tokenSums.put(field, sum);
        }

        int fileCount = body.getInt();
        Map<String, ChecksumUtils.FileDigest> digests = new LinkedHashMap<>();
        for (int i = 0; i < fileCount; i++) {
            String name = VarIntCodec.readString(body);
            long size = body.getLong();
            int crc32 = body.getInt();
            int shaLen = body.getInt();
            if (shaLen != 32 || body.remaining() < shaLen) {
                throw new CorruptIndexException("Invalid SHA-256 digest entry in segment.meta for " + name);
            }
            byte[] sha = new byte[shaLen];
            body.get(sha);
            digests.put(name, new ChecksumUtils.FileDigest(size, crc32, sha));
        }

        return new SegmentMetadata(FormatConstants.FORMAT_VERSION, segmentId, docCount, createdAt, tokenSums, digests);
    }

    private static void verifyPostingsFileHeaderAndCrc(Path postingsPath) throws IOException {
        ChecksumUtils.verifyLargeFramedFile(postingsPath, FormatConstants.MAGIC_POSTINGS, FormatConstants.FORMAT_VERSION);
        try (FileChannel ch = FileChannel.open(postingsPath, StandardOpenOption.READ)) {
            ByteBuffer modeBuf = ByteBuffer.allocate(1);
            ChecksumUtils.readFully(ch, modeBuf, 8L);
            modeBuf.flip();
            PostingsCompressionMode.fromCode(modeBuf.get());
        }
    }

    private static Map<IndexField, int[]> readNorms(Path normsPath, int expectedDocCount) throws IOException {
        ByteBuffer body = ChecksumUtils.readAndVerifyFramedFile(
                normsPath, FormatConstants.MAGIC_NORMS, FormatConstants.FORMAT_VERSION);
        int docCount = body.getInt();
        if (docCount != expectedDocCount) {
            throw new CorruptIndexException("norms.bin docCount mismatch: expected=" + expectedDocCount + ", actual=" + docCount);
        }
        int fieldCount = body.getInt();
        Map<IndexField, int[]> map = new EnumMap<>(IndexField.class);
        for (int f = 0; f < fieldCount; f++) {
            IndexField field = IndexField.fromName(VarIntCodec.readString(body));
            int[] lengths = new int[docCount];
            for (int i = 0; i < docCount; i++) {
                lengths[i] = VarIntCodec.readVarInt(body);
            }
            map.put(field, lengths);
        }
        return map;
    }

    private static Map<IndexField, Map<String, TermSliceMeta>> readTerms(Path termsPath) throws IOException {
        ByteBuffer body = ChecksumUtils.readAndVerifyFramedFile(
                termsPath, FormatConstants.MAGIC_TERMS, FormatConstants.FORMAT_VERSION);
        int fieldCount = body.getInt();
        Map<IndexField, Map<String, TermSliceMeta>> map = new EnumMap<>(IndexField.class);
        for (int f = 0; f < fieldCount; f++) {
            IndexField field = IndexField.fromName(VarIntCodec.readString(body));
            int termCount = body.getInt();
            Map<String, TermSliceMeta> terms = new LinkedHashMap<>(termCount);
            for (int t = 0; t < termCount; t++) {
                String term = VarIntCodec.readString(body);
                int df = VarIntCodec.readVarInt(body);
                long totalTf = VarIntCodec.readVarLong(body);
                long offset = body.getLong();
                int byteLen = VarIntCodec.readVarInt(body);
                terms.put(term, new TermSliceMeta(df, totalTf, offset, byteLen));
            }
            map.put(field, terms);
        }
        return map;
    }

    public record TermSliceMeta(int docFreq, long totalTermFreq, long postingsOffset, int byteLength) {
    }

    private static final class DeletedLocalFilteringCursor implements PostingsCursor {
        private final PostingsCursor delegate;
        private final BitSet deletedDocs;

        private DeletedLocalFilteringCursor(PostingsCursor delegate, BitSet deletedDocs) {
            this.delegate = delegate;
            this.deletedDocs = deletedDocs;
        }

        @Override
        public int docId() {
            return delegate.docId();
        }

        @Override
        public int termFreq() {
            return delegate.termFreq();
        }

        @Override
        public int positionAt(int index) {
            return delegate.positionAt(index);
        }

        @Override
        public int nextDoc() {
            int doc;
            while ((doc = delegate.nextDoc()) != NO_MORE_DOCS) {
                if (!deletedDocs.get(doc)) {
                    return doc;
                }
            }
            return NO_MORE_DOCS;
        }

        @Override
        public int advance(int targetDocId) {
            int doc = delegate.advance(targetDocId);
            while (doc != NO_MORE_DOCS && deletedDocs.get(doc)) {
                doc = delegate.nextDoc();
            }
            return doc;
        }

        @Override
        public int docFreq() {
            return delegate.docFreq();
        }
    }
}
