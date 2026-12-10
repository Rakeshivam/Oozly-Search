package com.oozly.docproc.core.fingerprint;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Computes 64-bit Charikar SimHash fingerprints over overlapping 3-token shingles for
 * near-duplicate web page detection, plus 4x16-bit bands for indexed candidate lookup.
 */
public final class SimHashFingerprinter {

    public static final int DEFAULT_HAMMING_THRESHOLD = 3;
    public static final int MIN_TOKENS_FOR_SIMHASH = 12;

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[\\p{L}\\p{Nd}]+");
    private static final long FNV_OFFSET_BASIS = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private SimHashFingerprinter() {
    }

    public static FingerprintResult compute(String title, String mainContent) {
        String combined = ((title == null ? "" : title) + " " + (mainContent == null ? "" : mainContent)).trim();
        List<String> tokens = tokenize(combined);
        int wordCount = tokens.size();
        if (wordCount == 0) {
            return new FingerprintResult(0L, 0, false);
        }
        if (wordCount < MIN_TOKENS_FOR_SIMHASH) {
            return new FingerprintResult(computeFromTokens(tokens), wordCount, false);
        }
        return new FingerprintResult(computeFromTokens(tokens), wordCount, true);
    }

    public static int hammingDistance(long a, long b) {
        return Long.bitCount(a ^ b);
    }

    /**
     * Splits a 64-bit SimHash into four 16-bit bands. By the Pigeonhole Principle, any two hashes
     * with Hamming distance <= 3 must share at least one identical 16-bit band.
     */
    public static short[] splitIntoFourBands(long simHash64) {
        return new short[]{
                (short) ((simHash64 >>> 48) & 0xFFFF),
                (short) ((simHash64 >>> 32) & 0xFFFF),
                (short) ((simHash64 >>> 16) & 0xFFFF),
                (short) (simHash64 & 0xFFFF)
        };
    }

    public static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        Matcher matcher = TOKEN_PATTERN.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    private static long computeFromTokens(List<String> tokens) {
        int[] weights = new int[64];
        if (tokens.size() < 3) {
            for (String token : tokens) {
                accumulateHash(fnv1a64(token), weights);
            }
        } else {
            for (int i = 0; i <= tokens.size() - 3; i++) {
                String shingle = tokens.get(i) + " " + tokens.get(i + 1) + " " + tokens.get(i + 2);
                accumulateHash(fnv1a64(shingle), weights);
            }
        }

        long fingerprint = 0L;
        for (int bit = 0; bit < 64; bit++) {
            if (weights[bit] > 0) {
                fingerprint |= (1L << bit);
            }
        }
        return fingerprint;
    }

    private static void accumulateHash(long hash, int[] weights) {
        for (int bit = 0; bit < 64; bit++) {
            if (((hash >>> bit) & 1L) != 0L) {
                weights[bit] += 1;
            } else {
                weights[bit] -= 1;
            }
        }
    }

    private static long fnv1a64(String feature) {
        byte[] bytes = feature.getBytes(StandardCharsets.UTF_8);
        long hash = FNV_OFFSET_BASIS;
        for (byte b : bytes) {
            hash ^= (b & 0xFFL);
            hash *= FNV_PRIME;
        }
        return hash;
    }

    public record FingerprintResult(long simHash64, int wordCount, boolean eligibleForNearDup) {
    }
}
