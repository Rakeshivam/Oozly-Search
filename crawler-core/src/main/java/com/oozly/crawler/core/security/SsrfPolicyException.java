package com.oozly.crawler.core.security;

/**
 * Thrown when a URL, hostname, or resolved IP violates SSRF security controls.
 */
public class SsrfPolicyException extends RuntimeException {

    public SsrfPolicyException(String message) {
        super(message);
    }
}
