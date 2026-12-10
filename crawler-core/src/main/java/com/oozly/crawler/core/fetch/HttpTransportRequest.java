package com.oozly.crawler.core.fetch;

/**
 * Request model sent to an HttpTransport implementation for a single HTTP hop.
 */
public record HttpTransportRequest(
        String url,
        String userAgent,
        String ifNoneMatch,
        String ifModifiedSince,
        long maxResponseBytes
) {
}
