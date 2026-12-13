package com.oozly.docproc.core.extract;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/**
 * Extracts publication timestamps from OpenGraph/meta tags, HTML time elements, and JSON-LD.
 */
public final class PublicationDateExtractor {

    private static final List<String> META_PROPERTIES = List.of(
            "article:published_time",
            "og:article:published_time"
    );

    private static final List<String> META_NAMES = List.of(
            "pubdate",
            "publishdate",
            "publish_date",
            "date",
            "dc.date.issued",
            "dcterms.created"
    );

    private PublicationDateExtractor() {
    }

    public static Instant extract(Document doc, List<Map<String, Object>> jsonLdObjects) {
        if (doc != null) {
            var metaTags = doc.select("meta[content]");
            for (String prop : META_PROPERTIES) {
                for (Element el : metaTags) {
                    if (prop.equalsIgnoreCase(el.attr("property").trim())) {
                        Instant parsed = parseTimestamp(el.attr("content"));
                        if (parsed != null) {
                            return parsed;
                        }
                    }
                }
            }
            for (String name : META_NAMES) {
                for (Element el : metaTags) {
                    if (name.equalsIgnoreCase(el.attr("name").trim())) {
                        Instant parsed = parseTimestamp(el.attr("content"));
                        if (parsed != null) {
                            return parsed;
                        }
                    }
                }
            }
            Element timeEl = doc.selectFirst("article time[datetime], main time[datetime], time[datetime]");
            if (timeEl != null) {
                Instant parsed = parseTimestamp(timeEl.attr("datetime"));
                if (parsed != null) {
                    return parsed;
                }
            }
        }

        if (jsonLdObjects != null) {
            for (Map<String, Object> obj : jsonLdObjects) {
                for (String key : List.of("datePublished", "dateCreated")) {
                    Object raw = obj.get(key);
                    if (raw instanceof String s) {
                        Instant parsed = parseTimestamp(s);
                        if (parsed != null) {
                            return parsed;
                        }
                    }
                }
            }
        }
        return null;
    }

    public static Instant parseTimestamp(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        try {
            return Instant.parse(trimmed);
        } catch (DateTimeParseException ignored) {
        }
        try {
            return OffsetDateTime.parse(trimmed).toInstant();
        } catch (DateTimeParseException ignored) {
        }
        try {
            return LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException ignored) {
        }
        try {
            return LocalDate.parse(trimmed).atStartOfDay(ZoneOffset.UTC).toInstant();
        } catch (DateTimeParseException ignored) {
        }
        try {
            return OffsetDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeParseException ignored) {
        }
        return null;
    }
}
