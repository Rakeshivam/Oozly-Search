package com.oozly.crawler.core.fetch;

/**
 * Input command to fetch a single URL across redirects and policy checks.
 */
public record FetchRequest(
        String url,
        int depth,
        int retryCount,
        String lastEtag,
        String lastModified
) {
}
