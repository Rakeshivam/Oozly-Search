package com.oozly.core.storage.manifest;

import com.oozly.core.storage.codec.ChecksumUtils;
import com.oozly.core.storage.codec.FormatConstants;
import com.oozly.core.storage.codec.VarIntCodec;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Persists and atomically promotes generation-versioned IndexManifest snapshots via manifests/CURRENT.
 */
public final class ManifestStore {

    public static final String CURRENT_FILE = "CURRENT";

    private final Path manifestsDir;

    public ManifestStore(Path manifestsDir) throws IOException {
        this.manifestsDir = manifestsDir;
        Files.createDirectories(manifestsDir);
    }

    public Optional<IndexManifest> loadCurrent() throws IOException {
        Path currentPath = manifestsDir.resolve(CURRENT_FILE);
        if (!Files.exists(currentPath)) {
            return Optional.empty();
        }
        ByteBuffer currentBuf = ChecksumUtils.readAndVerifyFramedFile(
                currentPath, FormatConstants.MAGIC_MANIFEST, FormatConstants.FORMAT_VERSION);
        String manifestFilename = VarIntCodec.readString(currentBuf);
        Path manifestPath = manifestsDir.resolve(manifestFilename);
        return Optional.of(readManifestFile(manifestPath));
    }

    public void publishAtomically(IndexManifest manifest) throws IOException {
        String filename = manifestFilename(manifest.generation());
        Path manifestPath = manifestsDir.resolve(filename);
        Path manifestTmp = manifestsDir.resolve(filename + ".tmp");

        byte[] manifestBytes = serializeManifest(manifest);
        writeFsyncAndAtomicMove(manifestTmp, manifestPath, manifestBytes);

        byte[] currentBytes = serializeCurrentPointer(filename);
        Path currentPath = manifestsDir.resolve(CURRENT_FILE);
        Path currentTmp = manifestsDir.resolve(CURRENT_FILE + ".tmp");
        writeFsyncAndAtomicMove(currentTmp, currentPath, currentBytes);
    }

    public static String manifestFilename(long generation) {
        return String.format("manifest-v%08d.bin", generation);
    }

    private static IndexManifest readManifestFile(Path path) throws IOException {
        ByteBuffer body = ChecksumUtils.readAndVerifyFramedFile(
                path, FormatConstants.MAGIC_MANIFEST, FormatConstants.FORMAT_VERSION);
        long generation = body.getLong();
        long lastWalSeq = body.getLong();
        int segCount = body.getInt();
        List<IndexManifest.SegmentEntry> entries = new ArrayList<>(segCount);
        for (int i = 0; i < segCount; i++) {
            String segmentId = VarIntCodec.readString(body);
            int docCount = body.getInt();
            String deleteFile = VarIntCodec.readString(body);
            long deleteGen = body.getLong();
            entries.add(new IndexManifest.SegmentEntry(
                    segmentId,
                    docCount,
                    deleteFile.isEmpty() ? null : deleteFile,
                    deleteGen
            ));
        }
        return new IndexManifest(FormatConstants.FORMAT_VERSION, generation, lastWalSeq, entries);
    }

    private static byte[] serializeManifest(IndexManifest manifest) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(256);
        try (DataOutputStream out = new DataOutputStream(buf)) {
            out.writeInt(FormatConstants.MAGIC_MANIFEST);
            out.writeInt(manifest.formatVersion());
            out.writeLong(manifest.generation());
            out.writeLong(manifest.lastCommittedWalSeqNo());
            out.writeInt(manifest.segments().size());
            for (IndexManifest.SegmentEntry entry : manifest.segments()) {
                VarIntCodec.writeString(out, entry.segmentId());
                out.writeInt(entry.docCount());
                VarIntCodec.writeString(out, entry.deleteFileName() != null ? entry.deleteFileName() : "");
                out.writeLong(entry.deleteGeneration());
            }
            out.flush();
        }
        return frameWithCrc(buf.toByteArray());
    }

    private static byte[] serializeCurrentPointer(String manifestFilename) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(64);
        try (DataOutputStream out = new DataOutputStream(buf)) {
            out.writeInt(FormatConstants.MAGIC_MANIFEST);
            out.writeInt(FormatConstants.FORMAT_VERSION);
            VarIntCodec.writeString(out, manifestFilename);
            out.flush();
        }
        return frameWithCrc(buf.toByteArray());
    }

    private static byte[] frameWithCrc(byte[] payload) {
        int crc = ChecksumUtils.crc32(payload, 0, payload.length);
        ByteBuffer full = ByteBuffer.allocate(payload.length + 4);
        full.put(payload);
        full.putInt(crc);
        return full.array();
    }

    private static void writeFsyncAndAtomicMove(Path tmp, Path target, byte[] data) throws IOException {
        Files.write(tmp, data);
        ChecksumUtils.fsyncFile(tmp);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
