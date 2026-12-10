package com.oozly.core.storage.codec;

public class IncompatibleFormatException extends CorruptIndexException {

    public IncompatibleFormatException(String message) {
        super(message);
    }
}
