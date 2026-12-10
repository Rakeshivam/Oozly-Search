package com.oozly.contracts.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Generates deterministic 64-character SHA-256 document and URL identifiers.
 */
public final class DocIdGenerator {

    private static final HexFormat HEX = HexFormat.of();

    private DocIdGenerator() {
    }

    /**
     * Computes a deterministic lowercase SHA-256 hex digest from a canonical URL.
     */
    public static String fromCanonicalUrl(String canonicalUrl) {
        Objects.requireNonNull(canonicalUrl, "canonicalUrl must not be null");
        if (canonicalUrl.isBlank()) {
            throw new IllegalArgumentException("canonicalUrl must not be blank");
        }
        return sha256Hex(canonicalUrl.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Computes a lowercase SHA-256 hex digest for arbitrary UTF-8 content.
     */
    public static String sha256Hex(String text) {
        Objects.requireNonNull(text, "text must not be null");
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256Hex(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes must not be null");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HEX.formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
