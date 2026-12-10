package com.oozly.core.storage.codec;

public enum PostingsCompressionMode {
    UNCOMPRESSED_INT32((byte) 0),
    DELTA_VARINT((byte) 1);

    private final byte code;

    PostingsCompressionMode(byte code) {
        this.code = code;
    }

    public byte code() {
        return code;
    }

    public static PostingsCompressionMode fromCode(byte code) {
        return switch (code) {
            case 0 -> UNCOMPRESSED_INT32;
            case 1 -> DELTA_VARINT;
            default -> throw new IncompatibleFormatException("Unknown postings compression mode: " + code);
        };
    }
}
