package com.oozly.core.query;

public class QueryParseException extends RuntimeException {

    private final int position;

    public QueryParseException(String message, int position) {
        super(message + " (at position " + position + ")");
        this.position = position;
    }

    public int position() {
        return position;
    }
}
