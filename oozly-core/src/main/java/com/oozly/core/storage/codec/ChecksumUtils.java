package com.oozly.core.storage.codec;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * CRC32, SHA-256, header validation, and fsync helpers for persistent segment integrity.
 */
public final class ChecksumUtils {

    private ChecksumUtils() {
    }

    public static int crc32(byte[] data, int offset, int length) {
        CRC32 crc = new CRC32();
        crc.update(data, offset, length);
        return (int) crc.getValue();
    }

    public static FileDigest digestFile(Path path) throws IOException {
        long size = Files.size(path);
        CRC32 crc = new CRC32();
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }

        byte[] buffer = new byte[8192];
        try (InputStream in = Files.newInputStream(path)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                crc.update(buffer, 0, read);
                sha.update(buffer, 0, read);
            }
        }
        return new FileDigest(size, (int) crc.getValue(), sha.digest());
    }

    /**
     * Reads a checksummed binary file, verifying trailing CRC32, magic header, and format version.
     * Returns a ByteBuffer positioned immediately after [magic][version] and bounded before [crc32].
     */
    public static ByteBuffer readAndVerifyFramedFile(
            Path path,
            int expectedMagic,
            int supportedVersion
    ) throws IOException {
        if (!Files.exists(path)) {
            throw new CorruptIndexException("Missing index file: " + path);
        }
        byte[] all = Files.readAllBytes(path);
        if (all.length < 12) {
            throw new CorruptIndexException("Truncated index file (" + all.length + " bytes): " + path);
        }

        int payloadLen = all.length - 4;
        ByteBuffer trailerBuf = ByteBuffer.wrap(all, payloadLen, 4);
        int expectedCrc = trailerBuf.getInt();
        int actualCrc = crc32(all, 0, payloadLen);
        if (expectedCrc != actualCrc) {
            throw new CorruptIndexException(
                    "CRC32 mismatch in " + path.getFileName() + ": expected=" + expectedCrc + ", actual=" + actualCrc);
        }

        ByteBuffer body = ByteBuffer.wrap(all, 0, payloadLen);
        int magic = body.getInt();
        if (magic != expectedMagic) {
            throw new CorruptIndexException(
                    "Invalid magic header in " + path.getFileName() + ": 0x" + Integer.toHexString(magic));
        }
        int version = body.getInt();
        if (version != supportedVersion) {
            throw new IncompatibleFormatException(
                    "Unsupported format version " + version + " in " + path.getFileName()
                            + " (expected " + supportedVersion + ")");
        }
        return body;
    }

    public static void verifyFileDigest(Path path, FileDigest expected) throws IOException {
        if (!Files.exists(path)) {
            throw new CorruptIndexException("Missing segment file: " + path);
        }
        FileDigest actual = digestFile(path);
        if (actual.size() != expected.size()) {
            throw new CorruptIndexException(
                    "File size mismatch for " + path.getFileName()
                            + ": expected=" + expected.size() + ", actual=" + actual.size());
        }
        if (actual.crc32() != expected.crc32()) {
            throw new CorruptIndexException(
                    "CRC32 mismatch for " + path.getFileName()
                            + ": expected=" + expected.crc32() + ", actual=" + actual.crc32());
        }
        if (!Arrays.equals(actual.sha256(), expected.sha256())) {
            throw new CorruptIndexException("SHA-256 mismatch for " + path.getFileName());
        }
    }

    public static void fsyncFile(Path path) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    /**
     * Streams a large framed file using an 8KB buffer to verify magic, version, and trailing CRC32
     * without loading the entire file into heap memory.
     */
    public static void verifyLargeFramedFile(
            Path path,
            int expectedMagic,
            int supportedVersion
    ) throws IOException {
        if (!Files.exists(path)) {
            throw new CorruptIndexException("Missing index file: " + path);
        }
        long fileSize = Files.size(path);
        if (fileSize < 12) {
            throw new CorruptIndexException("Truncated index file (" + fileSize + " bytes): " + path);
        }

        CRC32 crc = new CRC32();
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer header = ByteBuffer.allocate(8);
            readFully(ch, header, 0L);
            header.flip();
            int magic = header.getInt();
            if (magic != expectedMagic) {
                throw new CorruptIndexException(
                        "Invalid magic header in " + path.getFileName() + ": 0x" + Integer.toHexString(magic));
            }
            int version = header.getInt();
            if (version != supportedVersion) {
                throw new IncompatibleFormatException(
                        "Unsupported format version " + version + " in " + path.getFileName()
                                + " (expected " + supportedVersion + ")");
            }

            ch.position(0L);
            ByteBuffer buf = ByteBuffer.allocate(8192);
            long remaining = fileSize - 4L;
            while (remaining > 0) {
                buf.clear();
                if (remaining < buf.capacity()) {
                    buf.limit((int) remaining);
                }
                int read = ch.read(buf);
                if (read <= 0) {
                    throw new CorruptIndexException("Unexpected EOF verifying " + path.getFileName());
                }
                buf.flip();
                crc.update(buf);
                remaining -= read;
            }

            ByteBuffer trailer = ByteBuffer.allocate(4);
            readFully(ch, trailer, fileSize - 4L);
            trailer.flip();
            int expectedCrc = trailer.getInt();
            int actualCrc = (int) crc.getValue();
            if (expectedCrc != actualCrc) {
                throw new CorruptIndexException(
                        "CRC32 mismatch in " + path.getFileName()
                                + ": expected=" + expectedCrc + ", actual=" + actualCrc);
            }
        }
    }

    public static void readFully(FileChannel channel, ByteBuffer dst, long position) throws IOException {
        long pos = position;
        while (dst.hasRemaining()) {
            int read = channel.read(dst, pos);
            if (read < 0) {
                throw new CorruptIndexException("Unexpected EOF reading file at offset " + pos);
            }
            pos += read;
        }
    }

    public record FileDigest(long size, int crc32, byte[] sha256) {
        public FileDigest {
            sha256 = sha256.clone();
        }

        @Override
        public byte[] sha256() {
            return sha256.clone();
        }
    }
}
