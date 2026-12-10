package com.oozly.crawler.core.fetch;

import java.io.IOException;

/**
 * Port abstracting single-hop HTTP execution for deterministic testing and transport replacement.
 */
@FunctionalInterface
public interface HttpTransport {

    HttpTransportResponse execute(HttpTransportRequest request) throws IOException;
}
