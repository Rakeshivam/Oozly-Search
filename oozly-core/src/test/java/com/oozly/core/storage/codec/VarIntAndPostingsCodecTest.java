package com.oozly.core.storage.codec;

import com.oozly.core.bench.PostingsCompressionBenchmark;
import com.oozly.core.index.PostingsCursor;
import com.oozly.core.index.PostingsList;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VarIntAndPostingsCodecTest {

    @Test
    void shouldRoundTripVarIntBoundariesAndDetectCorruption() {
        int[] values = {0, 1, 127, 128, 16383, 16384, 2_097_151, Integer.MAX_VALUE};
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int v : values) {
            VarIntCodec.writeVarInt(out, v);
        }
        ByteBuffer buf = ByteBuffer.wrap(out.toByteArray());
        for (int expected : values) {
            assertThat(VarIntCodec.readVarInt(buf)).isEqualTo(expected);
        }

        // Overlong / malformed 6-byte continuation sequence
        ByteBuffer bad = ByteBuffer.wrap(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01});
        assertThatThrownBy(() -> VarIntCodec.readVarInt(bad))
                .isInstanceOf(CorruptIndexException.class);
    }

    @Test
    void shouldEncodeDeltaVarIntWithSkipBlocksAndCompressSmallerThanInt32() {
        PostingsList list = new PostingsList();
        for (int i = 0; i < 400; i++) {
            int docId = i * 3 + 1;
            list.append(docId, new int[]{i % 10, (i % 10) + 5}, 2);
        }

        byte[] uncompressed = PostingsBinaryCodec.encode(list, PostingsCompressionMode.UNCOMPRESSED_INT32);
        byte[] compressed = PostingsBinaryCodec.encode(list, PostingsCompressionMode.DELTA_VARINT);

        assertThat(compressed.length).isLessThan(uncompressed.length);

        PostingsCursor cursor = PostingsBinaryCodec.decodeCursor(compressed);
        // Jump across skip blocks (128 docs per block -> doc 200*3+1 = 601 is in block 1, doc 350*3+1 = 1051 is in block 2)
        assertThat(cursor.advance(600)).isEqualTo(601);
        assertThat(cursor.termFreq()).isEqualTo(2);
        assertThat(cursor.copyPositions()).containsExactly(200 % 10, (200 % 10) + 5);

        assertThat(cursor.advance(1051)).isEqualTo(1051);
        assertThat(cursor.advance(99_999)).isEqualTo(PostingsCursor.NO_MORE_DOCS);
    }

    @Test
    void shouldRunCompressionBenchmarkSmokeTest() {
        PostingsCompressionBenchmark.ComparisonReport report =
                new PostingsCompressionBenchmark().runPostingsMicroBenchmark(10_000, 1_000, 11L);

        assertThat(report.docFreq()).isEqualTo(1_000);
        assertThat(report.compressedBytes()).isLessThan(report.uncompressedBytes());
    }
}
