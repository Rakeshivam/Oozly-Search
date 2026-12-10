package com.oozly.core.storage.segment;

import com.oozly.core.index.InMemorySearchIndex;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.storage.codec.ChecksumUtils;
import com.oozly.core.storage.codec.CorruptIndexException;
import com.oozly.core.storage.codec.IncompatibleFormatException;
import com.oozly.core.storage.codec.PostingsCompressionMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SegmentIntegrityAndVersionTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldDetectCorruptPostingsStoredAndMetaFilesAndUnsupportedVersions() throws IOException {
        InMemorySearchIndex ram = new InMemorySearchIndex();
        ram.indexDocument(new SearchDocument("d1", "Title One", "Body content for checksum verification"));
        ram.indexDocument(new SearchDocument("d2", "Title Two", "Second document with positional postings"));

        Path segDir = tempDir.resolve("seg-00000001");
        SegmentWriter.writeFromInMemoryIndex(
                segDir, "seg-00000001", ram, Map.of(), PostingsCompressionMode.DELTA_VARINT, 1000L);

        // Verify valid open works cleanly
        try (SegmentReader reader = SegmentReader.open(segDir)) {
            assertThat(reader.docCount()).isEqualTo(2);
            assertThat(reader.readStoredDocument(0).docId()).isEqualTo("d1");
        }

        // 1. Corrupt 1 byte inside postings.bin
        Path postingsCopy = copySegmentAndTamper("corrupt-postings", segDir, SegmentWriter.POSTINGS_FILE, 10);
        assertThatThrownBy(() -> SegmentReader.open(postingsCopy))
                .isInstanceOf(CorruptIndexException.class);

        // 2. Truncate stored.bin
        Path storedCopy = copySegment("trunc-stored", segDir);
        Path storedPath = storedCopy.resolve(DocumentStore.FILE_NAME);
        byte[] storedBytes = Files.readAllBytes(storedPath);
        Files.write(storedPath, java.util.Arrays.copyOf(storedBytes, storedBytes.length - 5));
        assertThatThrownBy(() -> SegmentReader.open(storedCopy))
                .isInstanceOf(CorruptIndexException.class);

        // 3. Incompatible version header in segment.meta (version = 99 + updated CRC32)
        Path badVerCopy = copySegment("bad-version", segDir);
        Path metaPath = badVerCopy.resolve(SegmentWriter.META_FILE);
        byte[] metaBytes = Files.readAllBytes(metaPath);
        ByteBuffer.wrap(metaBytes, 4, 4).putInt(99);
        int newCrc = ChecksumUtils.crc32(metaBytes, 0, metaBytes.length - 4);
        ByteBuffer.wrap(metaBytes, metaBytes.length - 4, 4).putInt(newCrc);
        Files.write(metaPath, metaBytes);

        assertThatThrownBy(() -> SegmentReader.open(badVerCopy))
                .isInstanceOf(IncompatibleFormatException.class);
    }

    private Path copySegment(String name, Path source) throws IOException {
        Path dst = tempDir.resolve(name);
        Files.createDirectories(dst);
        try (var stream = Files.list(source)) {
            for (Path p : stream.toList()) {
                Files.copy(p, dst.resolve(p.getFileName()));
            }
        }
        return dst;
    }

    private Path copySegmentAndTamper(String name, Path source, String fileName, int offset) throws IOException {
        Path dst = copySegment(name, source);
        Path target = dst.resolve(fileName);
        byte[] bytes = Files.readAllBytes(target);
        bytes[offset] ^= 0x55;
        Files.write(target, bytes);
        return dst;
    }
}
