package com.oozly.core.storage.codec;

import java.io.ByteArrayOutputStream;
import java.io.DataOutput;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Unsigned variable-byte integer encoding (7 payload bits + MSB continuation bit).
 * Values 0..127 occupy 1 byte; max 5 bytes for int and 10 bytes for long.
 */
public final class VarIntCodec {

    private VarIntCodec() {
    }

    public static void writeVarInt(ByteArrayOutputStream out, int value) {
        if (value < 0) {
            throw new IllegalArgumentException("VarInt requires non-negative value: " + value);
        }
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    public static void writeVarInt(DataOutput out, int value) throws IOException {
        if (value < 0) {
            throw new IllegalArgumentException("VarInt requires non-negative value: " + value);
        }
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.writeByte((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.writeByte(v);
    }

    public static void writeVarLong(DataOutput out, long value) throws IOException {
        if (value < 0L) {
            throw new IllegalArgumentException("VarLong requires non-negative value: " + value);
        }
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            out.writeByte((int) ((v & 0x7FL) | 0x80L));
            v >>>= 7;
        }
        out.writeByte((int) v);
    }

    public static int readVarInt(ByteBuffer buf) {
        int result = 0;
        int shift = 0;
        for (int count = 0; count < 5; count++) {
            if (!buf.hasRemaining()) {
                throw new CorruptIndexException("Truncated VarInt stream");
            }
            byte b = buf.get();
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                if (result < 0) {
                    throw new CorruptIndexException("VarInt overflow");
                }
                return result;
            }
            shift += 7;
        }
        throw new CorruptIndexException("VarInt exceeded maximum 5 bytes");
    }

    public static long readVarLong(ByteBuffer buf) {
        long result = 0L;
        int shift = 0;
        for (int count = 0; count < 10; count++) {
            if (!buf.hasRemaining()) {
                throw new CorruptIndexException("Truncated VarLong stream");
            }
            byte b = buf.get();
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                if (result < 0L) {
                    throw new CorruptIndexException("VarLong overflow");
                }
                return result;
            }
            shift += 7;
        }
        throw new CorruptIndexException("VarLong exceeded maximum 10 bytes");
    }

    public static void writeString(DataOutput out, String value) throws IOException {
        byte[] bytes = value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.write(bytes);
    }

    public static String readString(ByteBuffer buf) {
        int len = readVarInt(buf);
        if (len > buf.remaining()) {
            throw new CorruptIndexException("String length " + len + " exceeds remaining bytes " + buf.remaining());
        }
        byte[] bytes = new byte[len];
        buf.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
