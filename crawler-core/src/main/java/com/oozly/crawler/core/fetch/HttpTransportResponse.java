package com.oozly.crawler.core.fetch;

import java.util.Map;

/**
 * Response captured from a single HTTP hop without automatic redirects.
 */
public record HttpTransportResponse(
        int statusCode,
        Map<String, String> headers,
        String contentType,
        String charset,
        byte[] bodyBytes
) {

    public HttpTransportResponse {
        headers = headers == null ? Map.of() : Map.copyOf(headers);
        bodyBytes = bodyBytes == null ? new byte[0] : bodyBytes.clone();
    }

    public String headerIgnoreCase(String name) {
        if (name == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }
}
