package com.oozly.core.storage.engine;

import com.oozly.core.storage.segment.SegmentReader;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared physical lifecycle tracker for an immutable SegmentReader across multiple manifest generations.
 * Ensures the segment directory and FileChannels are closed and deleted only when retired AND all
 * IndexSnapshots referencing it have been released.
 */
final class SegmentResource {

    private final SegmentReader reader;
    private final AtomicInteger useCount = new AtomicInteger(0);
    private final AtomicBoolean retired = new AtomicBoolean(false);

    SegmentResource(SegmentReader reader) {
        this.reader = reader;
    }

    SegmentReader reader() {
        return reader;
    }

    void retain() {
        useCount.incrementAndGet();
    }

    void markRetired() {
        retired.set(true);
        tryCleanupIfUnreferenced();
    }

    void release() {
        int remaining = useCount.decrementAndGet();
        if (remaining == 0 && retired.get()) {
            tryCleanupIfUnreferenced();
        }
    }

    void closeWithoutDelete() throws IOException {
        reader.close();
    }

    private void tryCleanupIfUnreferenced() {
        if (retired.get() && useCount.get() == 0) {
            try {
                reader.close();
                deleteDirectoryRecursively(reader.segmentDir());
            } catch (IOException ignored) {
                // Best-effort physical cleanup; unreferenced directories can be swept safely.
            }
        }
    }

    private static void deleteDirectoryRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path entry : stream) {
                if (Files.isDirectory(entry)) {
                    deleteDirectoryRecursively(entry);
                } else {
                    Files.deleteIfExists(entry);
                }
            }
        }
        Files.deleteIfExists(dir);
    }
}
