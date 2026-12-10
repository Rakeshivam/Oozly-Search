package com.oozly.core.storage.wal;

import com.oozly.core.model.SearchDocument;
import com.oozly.core.storage.codec.ChecksumUtils;
import com.oozly.core.storage.codec.FormatConstants;
import com.oozly.core.storage.codec.IncompatibleFormatException;
import com.oozly.core.storage.codec.VarIntCodec;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Durable framed Write-Ahead Log protecting uncheckpointed RAM mutations against crashes.
 * Record frame: [Magic 4B "OOZW"][Version 4B][SeqNo 8B][OpType 1B][PayloadLen 4B][Payload][CRC32 4B].
 */
public final class WriteAheadLog implements Closeable {

    private static final int RECORD_HEADER_BYTES = 21; // 4 + 4 + 8 + 1 + 4

    private final Path walFile;
    private final boolean fsyncOnWrite;
    private FileChannel channel;

    public WriteAheadLog(Path walFile, boolean fsyncOnWrite) throws IOException {
        this.walFile = walFile;
        this.fsyncOnWrite = fsyncOnWrite;
        Files.createDirectories(walFile.getParent());
        this.channel = FileChannel.open(walFile,
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        this.channel.position(this.channel.size());
    }

    public synchronized void appendAdd(long seqNo, SearchDocument doc) throws IOException {
        ByteArrayOutputStream payload = new ByteArrayOutputStream(128);
        try (DataOutputStream out = new DataOutputStream(payload)) {
            VarIntCodec.writeString(out, doc.docId());
            VarIntCodec.writeString(out, doc.title());
            VarIntCodec.writeString(out, doc.headings());
            VarIntCodec.writeString(out, doc.body());
            out.writeLong(doc.publishedAt() != null ? doc.publishedAt().toEpochMilli() : Long.MIN_VALUE);
            VarIntCodec.writeVarInt(out, doc.inboundLinkCount());
            out.flush();
        }
        appendRecord(seqNo, OpType.ADD, payload.toByteArray());
    }

    public synchronized void appendDelete(long seqNo, String externalDocId) throws IOException {
        ByteArrayOutputStream payload = new ByteArrayOutputStream(64);
        try (DataOutputStream out = new DataOutputStream(payload)) {
            VarIntCodec.writeString(out, externalDocId);
            out.flush();
        }
        appendRecord(seqNo, OpType.DELETE, payload.toByteArray());
    }

    /**
     * Reads all intact records after minExclusiveSeqNo, truncating any incomplete trailing record
     * caused by a crash mid-append.
     */
    public synchronized RecoveryResult recoverAfter(long minExclusiveSeqNo) throws IOException {
        long fileSize = channel.size();
        List<WalRecord> records = new ArrayList<>();
        long offset = 0L;
        boolean truncatedTail = false;
        long maxValidSeq = minExclusiveSeqNo;

        while (offset < fileSize) {
            if (fileSize - offset < RECORD_HEADER_BYTES + 4L) {
                truncatedTail = true;
                break;
            }
            ByteBuffer header = ByteBuffer.allocate(RECORD_HEADER_BYTES);
            readFully(channel, header, offset);
            header.flip();

            int magic = header.getInt();
            int version = header.getInt();
            long seqNo = header.getLong();
            byte opByte = header.get();
            int payloadLen = header.getInt();

            if (magic != FormatConstants.MAGIC_WAL || payloadLen < 0
                    || offset + RECORD_HEADER_BYTES + payloadLen + 4L > fileSize) {
                truncatedTail = true;
                break;
            }
            if (version != FormatConstants.FORMAT_VERSION) {
                throw new IncompatibleFormatException("Unsupported WAL record version: " + version);
            }

            ByteBuffer frame = ByteBuffer.allocate(RECORD_HEADER_BYTES + payloadLen + 4);
            readFully(channel, frame, offset);
            byte[] frameBytes = frame.array();

            int expectedCrc = ByteBuffer.wrap(frameBytes, RECORD_HEADER_BYTES + payloadLen, 4).getInt();
            int actualCrc = ChecksumUtils.crc32(frameBytes, 0, RECORD_HEADER_BYTES + payloadLen);
            if (expectedCrc != actualCrc) {
                truncatedTail = true;
                break;
            }

            OpType opType = OpType.fromCode(opByte);
            ByteBuffer payloadBuf = ByteBuffer.wrap(frameBytes, RECORD_HEADER_BYTES, payloadLen);
            if (seqNo > minExclusiveSeqNo) {
                if (opType == OpType.ADD) {
                    String docId = VarIntCodec.readString(payloadBuf);
                    String title = VarIntCodec.readString(payloadBuf);
                    String headings = VarIntCodec.readString(payloadBuf);
                    String body = VarIntCodec.readString(payloadBuf);
                    long pubMillis = payloadBuf.getLong();
                    int inboundLinks = VarIntCodec.readVarInt(payloadBuf);
                    Instant publishedAt = pubMillis == Long.MIN_VALUE ? null : Instant.ofEpochMilli(pubMillis);
                    records.add(new WalRecord(seqNo, OpType.ADD,
                            new SearchDocument(docId, title, headings, body, publishedAt, List.of(), inboundLinks), docId));
                } else {
                    String docId = VarIntCodec.readString(payloadBuf);
                    records.add(new WalRecord(seqNo, OpType.DELETE, null, docId));
                }
            }
            if (seqNo > maxValidSeq) {
                maxValidSeq = seqNo;
            }
            offset += RECORD_HEADER_BYTES + payloadLen + 4L;
        }

        if (truncatedTail && offset < fileSize) {
            channel.truncate(offset);
            if (fsyncOnWrite) {
                channel.force(true);
            }
        }
        channel.position(offset);
        return new RecoveryResult(records, maxValidSeq, truncatedTail);
    }

    /**
     * Atomically resets the WAL after all entries up to the committed manifest have been durably flushed.
     */
    public synchronized void resetAfterCheckpoint() throws IOException {
        channel.close();
        Path tmp = walFile.resolveSibling(walFile.getFileName() + ".tmp");
        Files.write(tmp, new byte[0]);
        if (fsyncOnWrite) {
            ChecksumUtils.fsyncFile(tmp);
        }
        try {
            Files.move(tmp, walFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, walFile, StandardCopyOption.REPLACE_EXISTING);
        }
        this.channel = FileChannel.open(walFile,
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        this.channel.position(0L);
    }

    private void appendRecord(long seqNo, OpType opType, byte[] payload) throws IOException {
        ByteBuffer frame = ByteBuffer.allocate(RECORD_HEADER_BYTES + payload.length + 4);
        frame.putInt(FormatConstants.MAGIC_WAL);
        frame.putInt(FormatConstants.FORMAT_VERSION);
        frame.putLong(seqNo);
        frame.put(opType.code());
        frame.putInt(payload.length);
        frame.put(payload);
        int crc = ChecksumUtils.crc32(frame.array(), 0, RECORD_HEADER_BYTES + payload.length);
        frame.putInt(crc);
        frame.flip();

        while (frame.hasRemaining()) {
            channel.write(frame);
        }
        if (fsyncOnWrite) {
            channel.force(true);
        }
    }

    private static void readFully(FileChannel ch, ByteBuffer dst, long position) throws IOException {
        long pos = position;
        while (dst.hasRemaining()) {
            int read = ch.read(dst, pos);
            if (read < 0) {
                break;
            }
            pos += read;
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (channel != null && channel.isOpen()) {
            channel.close();
        }
    }

    public enum OpType {
        ADD((byte) 1),
        DELETE((byte) 2);

        private final byte code;

        OpType(byte code) {
            this.code = code;
        }

        public byte code() {
            return code;
        }

        public static OpType fromCode(byte code) {
            return switch (code) {
                case 1 -> ADD;
                case 2 -> DELETE;
                default -> throw new IllegalStateException("Unknown WAL op code: " + code);
            };
        }
    }

    public record WalRecord(long seqNo, OpType opType, SearchDocument document, String externalDocId) {
    }

    public record RecoveryResult(List<WalRecord> records, long maxSeqNo, boolean truncatedIncompleteTail) {
    }
}
