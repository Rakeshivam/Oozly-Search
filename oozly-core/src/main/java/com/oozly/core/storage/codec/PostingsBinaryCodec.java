package com.oozly.core.storage.codec;

import com.oozly.core.index.PostingsCursor;
import com.oozly.core.index.PostingsList;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Serializes and decodes positional postings lists in either uncompressed int32 format
 * (benchmark baseline) or delta-encoded VarInt format with 128-doc skip blocks.
 */
public final class PostingsBinaryCodec {

    private PostingsBinaryCodec() {
    }

    public static byte[] encode(PostingsList list, PostingsCompressionMode mode) {
        int df = list.docFreq();
        PostingsCursor cursor = list.cursor();

        if (mode == PostingsCompressionMode.UNCOMPRESSED_INT32) {
            return encodeUncompressed(cursor, df);
        }
        return encodeDeltaVarInt(cursor, df);
    }

    private static byte[] encodeUncompressed(PostingsCursor cursor, int df) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(32, df * 16));
        try (DataOutputStream dos = new DataOutputStream(out)) {
            dos.writeByte(PostingsCompressionMode.UNCOMPRESSED_INT32.code());
            dos.writeInt(df);
            int docId;
            while ((docId = cursor.nextDoc()) != PostingsCursor.NO_MORE_DOCS) {
                dos.writeInt(docId);
                int tf = cursor.termFreq();
                dos.writeInt(tf);
                for (int i = 0; i < tf; i++) {
                    dos.writeInt(cursor.positionAt(i));
                }
            }
            dos.flush();
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode uncompressed postings", ex);
        }
    }

    private static byte[] encodeDeltaVarInt(PostingsCursor cursor, int df) {
        ByteArrayOutputStream payload = new ByteArrayOutputStream(Math.max(32, df * 6));
        List<SkipEntry> skipTable = new ArrayList<>();

        int prevDocId = 0;
        int docIndex = 0;
        int blockStartOffset = 0;
        int lastDocInBlock = 0;

        int docId;
        while ((docId = cursor.nextDoc()) != PostingsCursor.NO_MORE_DOCS) {
            if (docIndex > 0 && (docIndex % FormatConstants.SKIP_BLOCK_INTERVAL) == 0) {
                skipTable.add(new SkipEntry(lastDocInBlock, blockStartOffset));
                blockStartOffset = payload.size();
            }

            int deltaDoc = docIndex == 0 ? docId : (docId - prevDocId);
            VarIntCodec.writeVarInt(payload, deltaDoc);
            prevDocId = docId;

            int tf = cursor.termFreq();
            VarIntCodec.writeVarInt(payload, tf);

            int prevPos = 0;
            for (int i = 0; i < tf; i++) {
                int pos = cursor.positionAt(i);
                int deltaPos = i == 0 ? pos : (pos - prevPos);
                VarIntCodec.writeVarInt(payload, deltaPos);
                prevPos = pos;
            }

            lastDocInBlock = docId;
            docIndex++;
        }

        if (docIndex > FormatConstants.SKIP_BLOCK_INTERVAL) {
            skipTable.add(new SkipEntry(lastDocInBlock, blockStartOffset));
        }

        byte[] encodedPayload = payload.toByteArray();
        ByteArrayOutputStream framed = new ByteArrayOutputStream(encodedPayload.length + 32 + skipTable.size() * 10);
        framed.write(PostingsCompressionMode.DELTA_VARINT.code());
        VarIntCodec.writeVarInt(framed, df);
        VarIntCodec.writeVarInt(framed, skipTable.size());

        int prevBlockLastDoc = 0;
        int prevBlockOffset = 0;
        for (int i = 0; i < skipTable.size(); i++) {
            SkipEntry entry = skipTable.get(i);
            int deltaLastDoc = i == 0 ? entry.lastDocId() : (entry.lastDocId() - prevBlockLastDoc);
            int deltaOffset = i == 0 ? entry.payloadOffset() : (entry.payloadOffset() - prevBlockOffset);
            VarIntCodec.writeVarInt(framed, deltaLastDoc);
            VarIntCodec.writeVarInt(framed, deltaOffset);
            prevBlockLastDoc = entry.lastDocId();
            prevBlockOffset = entry.payloadOffset();
        }
        framed.write(encodedPayload, 0, encodedPayload.length);
        return framed.toByteArray();
    }

    public static PostingsCursor decodeCursor(byte[] slice) {
        if (slice == null || slice.length < 2) {
            throw new CorruptIndexException("Empty or truncated postings slice");
        }
        ByteBuffer buf = ByteBuffer.wrap(slice);
        PostingsCompressionMode mode = PostingsCompressionMode.fromCode(buf.get());
        return switch (mode) {
            case UNCOMPRESSED_INT32 -> new UncompressedCursor(buf);
            case DELTA_VARINT -> new DeltaVarIntCursor(buf);
        };
    }

    private record SkipEntry(int lastDocId, int payloadOffset) {
    }

    private static final class UncompressedCursor implements PostingsCursor {
        private final ByteBuffer buf;
        private final int df;
        private int seenDocs = 0;
        private int currentDoc = -1;
        private int currentTf = 0;
        private int[] currentPositions = new int[0];

        private UncompressedCursor(ByteBuffer buf) {
            this.buf = buf;
            if (buf.remaining() < 4) {
                throw new CorruptIndexException("Truncated uncompressed postings header");
            }
            this.df = buf.getInt();
        }

        @Override
        public int docId() {
            return currentDoc;
        }

        @Override
        public int termFreq() {
            if (currentDoc < 0 || currentDoc == NO_MORE_DOCS) {
                throw new IllegalStateException("Cursor not positioned on valid doc");
            }
            return currentTf;
        }

        @Override
        public int positionAt(int index) {
            return currentPositions[index];
        }

        @Override
        public int nextDoc() {
            if (seenDocs >= df) {
                currentDoc = NO_MORE_DOCS;
                return NO_MORE_DOCS;
            }
            if (buf.remaining() < 8) {
                throw new CorruptIndexException("Truncated uncompressed posting");
            }
            currentDoc = buf.getInt();
            currentTf = buf.getInt();
            if (currentTf <= 0 || buf.remaining() < currentTf * 4) {
                throw new CorruptIndexException("Invalid or truncated uncompressed positions");
            }
            if (currentPositions.length < currentTf) {
                currentPositions = new int[currentTf];
            }
            for (int i = 0; i < currentTf; i++) {
                currentPositions[i] = buf.getInt();
            }
            seenDocs++;
            return currentDoc;
        }

        @Override
        public int advance(int targetDocId) {
            if (currentDoc >= targetDocId) {
                return currentDoc;
            }
            int doc;
            while ((doc = nextDoc()) != NO_MORE_DOCS) {
                if (doc >= targetDocId) {
                    return doc;
                }
            }
            return NO_MORE_DOCS;
        }

        @Override
        public int docFreq() {
            return df;
        }
    }

    private static final class DeltaVarIntCursor implements PostingsCursor {
        private final ByteBuffer buf;
        private final int df;
        private final int payloadBaseOffset;
        private final int[] skipLastDocs;
        private final int[] skipOffsets;

        private int seenDocs = 0;
        private int currentDoc = -1;
        private int prevDoc = 0;
        private int currentTf = 0;
        private int[] currentPositions = new int[8];

        private DeltaVarIntCursor(ByteBuffer buf) {
            this.buf = buf;
            this.df = VarIntCodec.readVarInt(buf);
            int skipCount = VarIntCodec.readVarInt(buf);
            this.skipLastDocs = new int[skipCount];
            this.skipOffsets = new int[skipCount];

            int accDoc = 0;
            int accOffset = 0;
            for (int i = 0; i < skipCount; i++) {
                accDoc += VarIntCodec.readVarInt(buf);
                accOffset += VarIntCodec.readVarInt(buf);
                skipLastDocs[i] = accDoc;
                skipOffsets[i] = accOffset;
            }
            this.payloadBaseOffset = buf.position();
        }

        @Override
        public int docId() {
            return currentDoc;
        }

        @Override
        public int termFreq() {
            if (currentDoc < 0 || currentDoc == NO_MORE_DOCS) {
                throw new IllegalStateException("Cursor not positioned on valid doc");
            }
            return currentTf;
        }

        @Override
        public int positionAt(int index) {
            if (index < 0 || index >= currentTf) {
                throw new IndexOutOfBoundsException("index=" + index + ", tf=" + currentTf);
            }
            return currentPositions[index];
        }

        @Override
        public int nextDoc() {
            if (seenDocs >= df) {
                currentDoc = NO_MORE_DOCS;
                return NO_MORE_DOCS;
            }
            int deltaDoc = VarIntCodec.readVarInt(buf);
            currentDoc = seenDocs == 0 ? deltaDoc : (prevDoc + deltaDoc);
            prevDoc = currentDoc;

            currentTf = VarIntCodec.readVarInt(buf);
            if (currentTf <= 0) {
                throw new CorruptIndexException("Invalid termFreq " + currentTf + " in postings");
            }
            if (currentPositions.length < currentTf) {
                currentPositions = new int[currentTf];
            }
            int prevPos = 0;
            for (int i = 0; i < currentTf; i++) {
                int deltaPos = VarIntCodec.readVarInt(buf);
                int pos = i == 0 ? deltaPos : (prevPos + deltaPos);
                currentPositions[i] = pos;
                prevPos = pos;
            }
            seenDocs++;
            return currentDoc;
        }

        @Override
        public int advance(int targetDocId) {
            if (currentDoc == NO_MORE_DOCS) {
                return NO_MORE_DOCS;
            }
            if (currentDoc >= targetDocId) {
                return currentDoc;
            }

            // Skip whole 128-doc blocks when skip table is present and target lies beyond current block.
            if (skipLastDocs.length > 0) {
                int currentBlockIdx = seenDocs / FormatConstants.SKIP_BLOCK_INTERVAL;
                int targetBlockIdx = currentBlockIdx;
                while (targetBlockIdx + 1 < skipLastDocs.length && skipLastDocs[targetBlockIdx] < targetDocId) {
                    targetBlockIdx++;
                }
                if (targetBlockIdx > currentBlockIdx && targetBlockIdx < skipLastDocs.length) {
                    buf.position(payloadBaseOffset + skipOffsets[targetBlockIdx]);
                    seenDocs = targetBlockIdx * FormatConstants.SKIP_BLOCK_INTERVAL;
                    prevDoc = skipLastDocs[targetBlockIdx - 1];
                }
            }

            int doc;
            while ((doc = nextDoc()) != NO_MORE_DOCS) {
                if (doc >= targetDocId) {
                    return doc;
                }
            }
            return NO_MORE_DOCS;
        }

        @Override
        public int docFreq() {
            return df;
        }
    }
}
