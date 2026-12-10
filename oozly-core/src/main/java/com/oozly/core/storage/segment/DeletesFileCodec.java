package com.oozly.core.storage.segment;

import com.oozly.core.storage.codec.ChecksumUtils;
import com.oozly.core.storage.codec.FormatConstants;
import com.oozly.core.storage.codec.VarIntCodec;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;

/**
 * Serializes and reads generation-scoped immutable tombstone files (*.del) using delta + VarInt encoding.
 */
public final class DeletesFileCodec {

    private DeletesFileCodec() {
    }

    public static void write(Path targetFile, String segmentId, long generation, BitSet deletedLocalDocs) throws IOException {
        Files.createDirectories(targetFile.getParent());
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buf)) {
            out.writeInt(FormatConstants.MAGIC_DELETES);
            out.writeInt(FormatConstants.FORMAT_VERSION);
            VarIntCodec.writeString(out, segmentId);
            out.writeLong(generation);
            VarIntCodec.writeVarInt(out, deletedLocalDocs.cardinality());

            int prevDocId = 0;
            boolean first = true;
            for (int docId = deletedLocalDocs.nextSetBit(0); docId >= 0; docId = deletedLocalDocs.nextSetBit(docId + 1)) {
                int delta = first ? docId : (docId - prevDocId);
                VarIntCodec.writeVarInt(out, delta);
                prevDocId = docId;
                first = false;
            }
            out.flush();
        }
        byte[] payload = buf.toByteArray();
        int crc = ChecksumUtils.crc32(payload, 0, payload.length);
        ByteBuffer framed = ByteBuffer.allocate(payload.length + 4);
        framed.put(payload);
        framed.putInt(crc);

        Path tmp = targetFile.resolveSibling(targetFile.getFileName() + ".tmp");
        Files.write(tmp, framed.array());
        ChecksumUtils.fsyncFile(tmp);
        Files.move(tmp, targetFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    public static BitSet read(Path file, String expectedSegmentId) throws IOException {
        ByteBuffer body = ChecksumUtils.readAndVerifyFramedFile(
                file, FormatConstants.MAGIC_DELETES, FormatConstants.FORMAT_VERSION);
        String segId = VarIntCodec.readString(body);
        if (!expectedSegmentId.equals(segId)) {
            throw new com.oozly.core.storage.codec.CorruptIndexException(
                    "Delete file segmentId mismatch: expected=" + expectedSegmentId + ", actual=" + segId);
        }
        body.getLong(); // generation
        int count = VarIntCodec.readVarInt(body);
        BitSet bitSet = new BitSet();
        int prevDoc = 0;
        for (int i = 0; i < count; i++) {
            int delta = VarIntCodec.readVarInt(body);
            int docId = i == 0 ? delta : (prevDoc + delta);
            bitSet.set(docId);
            prevDoc = docId;
        }
        return bitSet;
    }
}
