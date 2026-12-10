package com.oozly.core.storage.codec;

public class CorruptIndexException extends RuntimeException {

    public CorruptIndexException(String message) {
        super(message);
    }

    public CorruptIndexException(String message, Throwable cause) {
        super(message, cause);
    }
}
