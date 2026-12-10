package com.oozly.core.storage.segment;

import com.oozly.core.model.SearchDocument;
import com.oozly.core.storage.codec.ChecksumUtils;
import com.oozly.core.storage.codec.CorruptIndexException;
import com.oozly.core.storage.codec.FormatConstants;
import com.oozly.core.storage.codec.VarIntCodec;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;

/**
 * Writes and reads stored.bin with an upfront offset table for O(1) random-access document lookup.
 */
public final class DocumentStore {

    public static final String FILE_NAME = "stored.bin";

    private DocumentStore() {
    }

    public static void writeAll(Path file, List<SearchDocument> docs) throws IOException {
        int docCount = docs.size();
        ByteArrayOutputStream recordsBuf = new ByteArrayOutputStream(Math.max(64, docCount * 128));
        long[] relativeOffsets = new long[docCount];

        try (DataOutputStream dos = new DataOutputStream(recordsBuf)) {
            for (int i = 0; i < docCount; i++) {
                relativeOffsets[i] = recordsBuf.size();
                SearchDocument doc = docs.get(i);
                VarIntCodec.writeString(dos, doc.docId());
                VarIntCodec.writeString(dos, doc.title());
                VarIntCodec.writeString(dos, doc.headings());
                VarIntCodec.writeString(dos, doc.body());
                dos.writeLong(doc.publishedAt() != null ? doc.publishedAt().toEpochMilli() : Long.MIN_VALUE);
                VarIntCodec.writeVarInt(dos, doc.inboundLinkCount());
            }
            dos.flush();
        }

        byte[] recordsBytes = recordsBuf.toByteArray();
        int headerAndTableBytes = 12 + (docCount * 8);
        ByteArrayOutputStream fullPayload = new ByteArrayOutputStream(headerAndTableBytes + recordsBytes.length + 4);
        try (DataOutputStream out = new DataOutputStream(fullPayload)) {
            out.writeInt(FormatConstants.MAGIC_STORED);
            out.writeInt(FormatConstants.FORMAT_VERSION);
            out.writeInt(docCount);
            for (int i = 0; i < docCount; i++) {
                out.writeLong(headerAndTableBytes + relativeOffsets[i]);
            }
            out.write(recordsBytes);
            out.flush();
        }

        byte[] payload = fullPayload.toByteArray();
        int crc = ChecksumUtils.crc32(payload, 0, payload.length);

        ByteBuffer finalBuf = ByteBuffer.allocate(payload.length + 4);
        finalBuf.put(payload);
        finalBuf.putInt(crc);
        Files.write(file, finalBuf.array());
        ChecksumUtils.fsyncFile(file);
    }

    public static final class Reader implements Closeable {
        private final FileChannel channel;
        private final long[] offsets;
        private final long dataEndOffset;

        private Reader(FileChannel channel, long[] offsets, long dataEndOffset) {
            this.channel = channel;
            this.offsets = offsets;
            this.dataEndOffset = dataEndOffset;
        }

        public static Reader open(Path file) throws IOException {
            ChecksumUtils.verifyLargeFramedFile(file, FormatConstants.MAGIC_STORED, FormatConstants.FORMAT_VERSION);
            long fileSize = Files.size(file);
            if (fileSize < 16) {
                throw new CorruptIndexException("Truncated stored.bin: " + fileSize + " bytes");
            }

            FileChannel channel = FileChannel.open(file, StandardOpenOption.READ);
            try {
                ByteBuffer header = ByteBuffer.allocate(12);
                ChecksumUtils.readFully(channel, header, 0L);
                header.flip();
                header.getInt(); // magic already verified
                header.getInt(); // version already verified
                int docCount = header.getInt();
                long tableBytes = (long) docCount * 8L;
                if (docCount < 0 || 12L + tableBytes > fileSize - 4L) {
                    throw new CorruptIndexException("Corrupt docCount in stored.bin: " + docCount);
                }

                long[] offsets = new long[docCount];
                if (docCount > 0) {
                    ByteBuffer tableBuf = ByteBuffer.allocate(docCount * 8);
                    ChecksumUtils.readFully(channel, tableBuf, 12L);
                    tableBuf.flip();
                    for (int i = 0; i < docCount; i++) {
                        offsets[i] = tableBuf.getLong();
                    }
                }
                return new Reader(channel, offsets, fileSize - 4L);
            } catch (RuntimeException | IOException ex) {
                channel.close();
                throw ex;
            }
        }

        public SearchDocument read(int localDocId) throws IOException {
            if (localDocId < 0 || localDocId >= offsets.length) {
                throw new IndexOutOfBoundsException("localDocId=" + localDocId + ", docCount=" + offsets.length);
            }
            long start = offsets[localDocId];
            long end = (localDocId + 1 < offsets.length) ? offsets[localDocId + 1] : dataEndOffset;
            int len = Math.toIntExact(end - start);
            if (len < 0) {
                throw new CorruptIndexException("Corrupt offset ordering in stored.bin for doc " + localDocId);
            }
            ByteBuffer buf = ByteBuffer.allocate(len);
            ChecksumUtils.readFully(channel, buf, start);
            buf.flip();
            String docId = VarIntCodec.readString(buf);
            String title = VarIntCodec.readString(buf);
            String headings = VarIntCodec.readString(buf);
            String body = VarIntCodec.readString(buf);
            long pubMillis = buf.getLong();
            int inboundLinks = VarIntCodec.readVarInt(buf);
            Instant publishedAt = pubMillis == Long.MIN_VALUE ? null : Instant.ofEpochMilli(pubMillis);
            return new SearchDocument(docId, title, headings, body, publishedAt, List.of(), inboundLinks);
        }

        public int docCount() {
            return offsets.length;
        }

        @Override
        public void close() throws IOException {
            channel.close();
        }
    }
}
