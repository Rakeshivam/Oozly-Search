package com.oozly.crawler.core.policy;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Optional;

/**
 * Parses HTTP Retry-After headers supporting delay-seconds and RFC 1123 HTTP-date formats.
 */
public final class RetryAfterParser {

    private RetryAfterParser() {
    }

    public static Optional<Duration> parse(String headerValue, Instant now) {
        if (headerValue == null || headerValue.isBlank()) {
            return Optional.empty();
        }
        String trimmed = headerValue.trim();
        try {
            long seconds = Long.parseLong(trimmed);
            if (seconds < 0) {
                return Optional.of(Duration.ZERO);
            }
            return Optional.of(Duration.ofSeconds(seconds));
        } catch (NumberFormatException ignored) {
            // Fall through to HTTP-date parsing.
        }

        try {
            ZonedDateTime retryAt = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME);
            Duration delta = Duration.between(now, retryAt.toInstant());
            return Optional.of(delta.isNegative() ? Duration.ZERO : delta);
        } catch (DateTimeParseException ex) {
            return Optional.empty();
        }
    }
}
