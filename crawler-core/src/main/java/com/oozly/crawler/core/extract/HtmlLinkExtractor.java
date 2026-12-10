package com.oozly.crawler.core.extract;

import com.oozly.crawler.core.url.UrlNormalizer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.select.Elements;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Extracts static HTML anchor links without executing any JavaScript.
 */
public final class HtmlLinkExtractor {

    private static final int MAX_ANCHOR_LENGTH = 512;

    private HtmlLinkExtractor() {
    }

    public static List<ExtractedAnchor> extractLinks(String html, String baseUrl) {
        if (html == null || html.isBlank() || baseUrl == null || baseUrl.isBlank()) {
            return List.of();
        }
        Document doc = Jsoup.parse(html, baseUrl, Parser.htmlParser());
        doc.select("script, style, noscript, template").remove();

        String resolvedBase = baseUrl;
        Element baseEl = doc.selectFirst("base[href]");
        if (baseEl != null) {
            String absBase = baseEl.absUrl("href");
            if (!absBase.isBlank() && UrlNormalizer.normalize(absBase).isPresent()) {
                resolvedBase = absBase;
            }
        }

        Elements anchors = doc.select("a[href]");
        Map<String, ExtractedAnchor> deduped = new LinkedHashMap<>();
        for (Element anchor : anchors) {
            String rawHref = anchor.attr("href");
            if (rawHref.isBlank()) {
                continue;
            }
            var normalized = UrlNormalizer.resolveAndNormalize(resolvedBase, rawHref);
            if (normalized.isEmpty()) {
                continue;
            }
            String targetUrl = normalized.get();
            String rel = anchor.attr("rel").trim().toLowerCase(Locale.ROOT);
            String anchorText = normalizeText(anchor.text());
            if (anchorText.length() > MAX_ANCHOR_LENGTH) {
                anchorText = anchorText.substring(0, MAX_ANCHOR_LENGTH);
            }
            deduped.putIfAbsent(targetUrl, new ExtractedAnchor(targetUrl, anchorText, rel));
        }
        return new ArrayList<>(deduped.values());
    }

    private static String normalizeText(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("\\s+", " ").trim();
    }

    public record ExtractedAnchor(String canonicalUrl, String anchorText, String rel) {

        public boolean isNofollow() {
            return rel != null && rel.contains("nofollow");
        }
    }
}
