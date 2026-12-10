package com.oozly.crawler.core.url;

import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Normalizes and canonicalizes HTTP/HTTPS URLs for deduplication and safe crawling.
 */
public final class UrlNormalizer {

    private static final Set<String> TRACKING_PARAMS = Set.of(
            "fbclid", "gclid", "dclid", "yclid", "mc_cid", "mc_eid",
            "igshid", "ref_src", "_hsenc", "_hsmi"
    );

    private UrlNormalizer() {
    }

    public static Optional<String> normalize(String rawUrl) {
        if (rawUrl == null) {
            return Optional.empty();
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }

        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            return Optional.empty();
        }

        String scheme = uri.getScheme();
        if (scheme == null) {
            return Optional.empty();
        }
        String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(normalizedScheme) && !"https".equals(normalizedScheme)) {
            return Optional.empty();
        }

        if (uri.getRawUserInfo() != null) {
            // Reject credentials embedded in URLs to avoid spoofed hosts and credential leakage.
            return Optional.empty();
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return Optional.empty();
        }
        String asciiHost;
        try {
            asciiHost = IDN.toASCII(host).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
        if (asciiHost.endsWith(".")) {
            asciiHost = asciiHost.substring(0, asciiHost.length() - 1);
        }
        if (asciiHost.isBlank()) {
            return Optional.empty();
        }

        int port = uri.getPort();
        if (("http".equals(normalizedScheme) && port == 80)
                || ("https".equals(normalizedScheme) && port == 443)) {
            port = -1;
        }

        URI pathNormalized = uri.normalize();
        String rawPath = pathNormalized.getRawPath();
        String cleanPath = normalizePath(rawPath);
        String cleanQuery = normalizeQuery(uri.getRawQuery());

        StringBuilder sb = new StringBuilder();
        sb.append(normalizedScheme).append("://").append(asciiHost);
        if (port != -1) {
            sb.append(':').append(port);
        }
        sb.append(cleanPath);
        if (cleanQuery != null && !cleanQuery.isEmpty()) {
            sb.append('?').append(cleanQuery);
        }
        return Optional.of(sb.toString());
    }

    public static String normalizeOrThrow(String rawUrl) {
        return normalize(rawUrl).orElseThrow(() ->
                new IllegalArgumentException("Invalid or unsupported URL: " + rawUrl));
    }

    public static Optional<String> resolveAndNormalize(String baseUrl, String candidateUrl) {
        if (baseUrl == null || candidateUrl == null) {
            return Optional.empty();
        }
        String trimmedCandidate = candidateUrl.trim();
        if (trimmedCandidate.isEmpty() || trimmedCandidate.startsWith("#")) {
            return Optional.empty();
        }
        try {
            URI base = URI.create(baseUrl);
            URI resolved = base.resolve(trimmedCandidate);
            return normalize(resolved.toString());
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public static Optional<String> extractHost(String url) {
        return normalize(url).map(norm -> URI.create(norm).getHost());
    }

    private static String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "/";
        }
        String collapsed = rawPath.replaceAll("/{2,}", "/");
        if (!collapsed.startsWith("/")) {
            collapsed = "/" + collapsed;
        }
        return collapsed;
    }

    private static String normalizeQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return null;
        }
        String[] pairs = rawQuery.split("&");
        List<QueryParam> kept = new ArrayList<>();
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
            String rawValue = eq >= 0 ? pair.substring(eq + 1) : "";

            String key = urlDecode(rawKey);
            String lowerKey = key.toLowerCase(Locale.ROOT);
            if (lowerKey.startsWith("utm_") || TRACKING_PARAMS.contains(lowerKey)) {
                continue;
            }
            String value = urlDecode(rawValue);
            kept.add(new QueryParam(key, value));
        }

        if (kept.isEmpty()) {
            return null;
        }
        kept.sort(Comparator.comparing(QueryParam::key).thenComparing(QueryParam::value));

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < kept.size(); i++) {
            if (i > 0) {
                sb.append('&');
            }
            QueryParam param = kept.get(i);
            sb.append(urlEncode(param.key()));
            if (!param.value().isEmpty()) {
                sb.append('=').append(urlEncode(param.value()));
            }
        }
        return sb.toString();
    }

    private static String urlDecode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return value;
        }
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private record QueryParam(String key, String value) {
    }
}
