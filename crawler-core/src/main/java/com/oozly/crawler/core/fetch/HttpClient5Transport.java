package com.oozly.crawler.core.fetch;

import com.oozly.crawler.core.policy.CrawlScopePolicy;
import com.oozly.crawler.core.security.PinningDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.util.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Apache HttpClient 5 single-hop transport with DNS pinning, disabled auto-redirects,
 * bounded timeouts, and streaming payload size enforcement.
 */
public final class HttpClient5Transport implements HttpTransport, Closeable {

    private static final Set<String> ALLOWED_MIME_TYPES = Set.of(
            "text/html",
            "application/xhtml+xml",
            "text/plain"
    );

    private final CloseableHttpClient httpClient;
    private final PinningDnsResolver pinningDnsResolver;
    private final PoolingHttpClientConnectionManager connectionManager;
    private final CrawlScopePolicy policy;

    public HttpClient5Transport(PinningDnsResolver pinningDnsResolver, CrawlScopePolicy policy) {
        this.pinningDnsResolver = pinningDnsResolver;
        this.policy = policy;
        ConnectionConfig connConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(policy.connectTimeout()))
                .setSocketTimeout(Timeout.of(policy.socketTimeout()))
                .build();
        this.connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(pinningDnsResolver)
                .setDefaultConnectionConfig(connConfig)
                .setMaxConnTotal(100)
                .setMaxConnPerRoute(10)
                .build();

        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.of(policy.connectTimeout()))
                .setResponseTimeout(Timeout.of(policy.socketTimeout()))
                .setRedirectsEnabled(false)
                .build();

        this.httpClient = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setDefaultRequestConfig(requestConfig)
                .disableRedirectHandling()
                .disableCookieManagement()
                .disableAutomaticRetries()
                .build();
    }

    @Override
    public HttpTransportResponse execute(HttpTransportRequest request) throws IOException {
        HttpGet get = new HttpGet(request.url());
        get.setHeader("User-Agent", request.userAgent());
        get.setHeader("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.1");
        if (request.ifNoneMatch() != null && !request.ifNoneMatch().isBlank()) {
            get.setHeader("If-None-Match", request.ifNoneMatch());
        }
        if (request.ifModifiedSince() != null && !request.ifModifiedSince().isBlank()) {
            get.setHeader("If-Modified-Since", request.ifModifiedSince());
        }

        try (PinningDnsResolver.Scope ignored = pinningDnsResolver.openScope()) {
            return httpClient.execute(get, response -> {
                int status = response.getCode();
                Map<String, String> headers = new LinkedHashMap<>();
                for (Header header : response.getHeaders()) {
                    headers.putIfAbsent(header.getName(), header.getValue());
                }

                HttpEntity entity = response.getEntity();
                if (entity == null || status == 304 || (status >= 300 && status < 400)) {
                    return new HttpTransportResponse(status, headers, null, StandardCharsets.UTF_8.name(), new byte[0]);
                }

                String rawContentType = entity.getContentType();
                String mimeType = extractMimeType(rawContentType);
                if (status >= 200 && status < 300 && !isAllowedMimeType(mimeType)) {
                    throw new UnsupportedContentTypeException("Unsupported Content-Type: " + mimeType);
                }

                long declaredLength = entity.getContentLength();
                long maxBytes = request.maxResponseBytes() > 0 ? request.maxResponseBytes() : policy.maxResponseBytes();
                if (declaredLength > maxBytes) {
                    throw new PayloadTooLargeException("Declared Content-Length exceeds limit: " + declaredLength);
                }

                byte[] body = readBounded(entity.getContent(), maxBytes);
                Charset charset = extractCharset(rawContentType);
                return new HttpTransportResponse(status, headers, mimeType, charset.name(), body);
            });
        }
    }

    private static byte[] readBounded(InputStream in, long maxBytes) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new PayloadTooLargeException("Response stream exceeded maxResponseBytes: " + maxBytes);
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static String extractMimeType(String rawContentType) {
        if (rawContentType == null || rawContentType.isBlank()) {
            return "text/html";
        }
        ContentType parsed = ContentType.parse(rawContentType);
        return parsed.getMimeType().toLowerCase(Locale.ROOT);
    }

    private static Charset extractCharset(String rawContentType) {
        if (rawContentType == null || rawContentType.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            ContentType parsed = ContentType.parse(rawContentType);
            return parsed.getCharset() != null ? parsed.getCharset() : StandardCharsets.UTF_8;
        } catch (Exception ex) {
            return StandardCharsets.UTF_8;
        }
    }

    private static boolean isAllowedMimeType(String mimeType) {
        return mimeType != null && ALLOWED_MIME_TYPES.contains(mimeType.toLowerCase(Locale.ROOT));
    }

    @Override
    public void close() throws IOException {
        httpClient.close();
        connectionManager.close();
    }

    public static final class PayloadTooLargeException extends IOException {
        public PayloadTooLargeException(String message) {
            super(message);
        }
    }

    public static final class UnsupportedContentTypeException extends IOException {
        public UnsupportedContentTypeException(String message) {
            super(message);
        }
    }
}
