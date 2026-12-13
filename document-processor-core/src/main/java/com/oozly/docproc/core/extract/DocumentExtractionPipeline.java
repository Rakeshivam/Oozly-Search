package com.oozly.docproc.core.extract;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.events.DocumentProcessedEvent;
import com.oozly.contracts.identity.DocIdGenerator;
import com.oozly.crawler.core.extract.HtmlLinkExtractor;
import com.oozly.crawler.core.url.UrlNormalizer;
import com.oozly.docproc.core.fingerprint.SimHashFingerprinter;
import com.oozly.docproc.core.lang.LanguageDetector;
import com.oozly.docproc.core.model.ExtractedDocument;
import com.oozly.docproc.core.text.UnicodeNormalizer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.select.Elements;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Pure-Java HTML extraction pipeline that safely parses HTML with Jsoup, normalizes Unicode,
 * strips navigation/boilerplate, separates title/headings/body fields, detects language and
 * publication dates, extracts structured metadata and links, and calculates SHA-256 + SimHash.
 */
public final class DocumentExtractionPipeline {

    public static final String PIPELINE_VERSION = "1.0.0";

    private static final Pattern BOILERPLATE_CLASS_OR_ID = Pattern.compile(
            "(^|[-_\\s])(nav|navbar|navigation|menu|sidebar|footer|header|cookie|consent|"
                    + "breadcrumb|breadcrumbs|social|share|newsletter|promo|banner|advert|ads|popup|modal)([-_\\s]|$)",
            Pattern.CASE_INSENSITIVE
    );

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final TypeReference<Object> ANY_JSON = new TypeReference<>() {
    };

    public ExtractedDocument extract(String rawHtml, String fallbackUrl, String rawHtmlSha256) {
        String safeFallbackUrl = UrlNormalizer.normalize(fallbackUrl).orElse(fallbackUrl);
        String computedRawSha = (rawHtmlSha256 != null && !rawHtmlSha256.isBlank())
                ? rawHtmlSha256
                : DocIdGenerator.sha256Hex(rawHtml == null ? "" : rawHtml);

        if (rawHtml == null || rawHtml.isBlank()) {
            return emptyExtractedDocument(safeFallbackUrl, computedRawSha);
        }

        Document doc = Jsoup.parse(rawHtml, safeFallbackUrl, Parser.htmlParser());

        String canonicalUrl = resolveCanonicalUrl(doc, safeFallbackUrl);
        DocumentProcessedEvent.StructuredMetadata structured = extractStructuredMetadata(doc);
        Instant publishedAt = PublicationDateExtractor.extract(doc, structured.jsonLdObjects());

        List<DocumentProcessedEvent.OutgoingLink> outgoingLinks = HtmlLinkExtractor.extractLinks(rawHtml, safeFallbackUrl)
                .stream()
                .map(anchor -> new DocumentProcessedEvent.OutgoingLink(
                        anchor.canonicalUrl(),
                        UnicodeNormalizer.normalizeInline(anchor.anchorText()),
                        anchor.rel()
                ))
                .toList();

        String title = extractTitle(doc, structured);
        String metaDescription = extractMetaDescription(doc, structured);

        Element contentRoot = isolateContentRoot(doc);
        List<DocumentProcessedEvent.HeadingSection> headings = extractHeadings(contentRoot);
        String mainContent = extractBodyWithoutHeadings(contentRoot);

        boolean emptyDocument = title.isEmpty() && headings.isEmpty() && mainContent.isEmpty();
        if (emptyDocument) {
            return new ExtractedDocument(
                    PIPELINE_VERSION,
                    canonicalUrl,
                    safeFallbackUrl,
                    "",
                    metaDescription,
                    List.of(),
                    "",
                    "und",
                    publishedAt,
                    outgoingLinks,
                    structured,
                    DocIdGenerator.sha256Hex(""),
                    computedRawSha,
                    0L,
                    0,
                    true
            );
        }

        String language = LanguageDetector.detect(doc, title + " " + mainContent);
        String canonicalHashInput = buildCanonicalHashInput(title, headings, mainContent);
        String contentSha256 = DocIdGenerator.sha256Hex(canonicalHashInput);
        SimHashFingerprinter.FingerprintResult simHash = SimHashFingerprinter.compute(title, mainContent);

        return new ExtractedDocument(
                PIPELINE_VERSION,
                canonicalUrl,
                safeFallbackUrl,
                title,
                metaDescription,
                headings,
                mainContent,
                language,
                publishedAt,
                outgoingLinks,
                structured,
                contentSha256,
                computedRawSha,
                simHash.simHash64(),
                simHash.wordCount(),
                false
        );
    }

    private static ExtractedDocument emptyExtractedDocument(String finalUrl, String rawHtmlSha256) {
        return new ExtractedDocument(
                PIPELINE_VERSION,
                finalUrl,
                finalUrl,
                "",
                "",
                List.of(),
                "",
                "und",
                null,
                List.of(),
                new DocumentProcessedEvent.StructuredMetadata(Map.of(), Map.of(), List.of(), null, List.of()),
                DocIdGenerator.sha256Hex(""),
                rawHtmlSha256,
                0L,
                0,
                true
        );
    }

    private static final String NESTED_BLOCK_SELECTOR =
            "p, div, section, article, main, blockquote, pre, ul, ol, li, table, dl, figure, figcaption";

    private static String resolveCanonicalUrl(Document doc, String fallbackUrl) {
        for (Element canonicalEl : doc.select("link[href]")) {
            String rel = canonicalEl.attr("rel").trim();
            if (!rel.isEmpty() && Arrays.stream(rel.split("\\s+"))
                    .anyMatch(token -> "canonical".equalsIgnoreCase(token))) {
                Optional<String> normalized = UrlNormalizer.resolveAndNormalize(fallbackUrl, canonicalEl.attr("href"));
                if (normalized.isPresent()) {
                    return normalized.get();
                }
            }
        }
        return fallbackUrl;
    }

    private static String extractTitle(Document doc, DocumentProcessedEvent.StructuredMetadata structured) {
        String title = UnicodeNormalizer.normalizeInline(doc.title());
        if (!title.isEmpty()) {
            return title;
        }
        String ogTitle = structured.openGraph().get("og:title");
        if (ogTitle != null && !ogTitle.isBlank()) {
            return UnicodeNormalizer.normalizeInline(ogTitle);
        }
        Element h1 = doc.selectFirst("h1");
        return h1 != null ? UnicodeNormalizer.normalizeInline(h1.text()) : "";
    }

    private static String extractMetaDescription(Document doc, DocumentProcessedEvent.StructuredMetadata structured) {
        for (Element metaDesc : doc.select("meta[name][content]")) {
            if ("description".equalsIgnoreCase(metaDesc.attr("name").trim())) {
                String normalized = UnicodeNormalizer.normalizeInline(metaDesc.attr("content"));
                if (!normalized.isEmpty()) {
                    return normalized;
                }
            }
        }
        String ogDesc = structured.openGraph().get("og:description");
        return ogDesc != null ? UnicodeNormalizer.normalizeInline(ogDesc) : "";
    }

    private static Element isolateContentRoot(Document doc) {
        Element body = doc.body();
        if (body == null) {
            return new Element("body");
        }
        Element cleanBody = body.clone();
        cleanBody.select("script, style, noscript, template, svg, iframe, canvas, form[role=search]").remove();
        cleanBody.select("nav, header, footer, aside, [role=navigation], [role=banner], [role=contentinfo], [role=complementary], [aria-hidden=true]").remove();

        for (Element el : new ArrayList<>(cleanBody.getAllElements())) {
            if (el == cleanBody) {
                continue;
            }
            String tag = el.tagName().toLowerCase(Locale.ROOT);
            if ("main".equals(tag) || "article".equals(tag)) {
                continue;
            }
            String idAndClass = (el.id() + " " + el.className()).trim();
            if (!idAndClass.isEmpty() && BOILERPLATE_CLASS_OR_ID.matcher(idAndClass).find()) {
                // Only prune if it does not wrap a <main> or <article> container.
                if (el.selectFirst("main, article") == null) {
                    el.remove();
                }
            }
        }

        Element article = cleanBody.selectFirst("article");
        if (article != null && !UnicodeNormalizer.normalizeInline(article.text()).isEmpty()) {
            return article;
        }
        Element main = cleanBody.selectFirst("main");
        if (main != null && !UnicodeNormalizer.normalizeInline(main.text()).isEmpty()) {
            return main;
        }
        return cleanBody;
    }

    private static List<DocumentProcessedEvent.HeadingSection> extractHeadings(Element contentRoot) {
        Elements headingEls = contentRoot.select("h1, h2, h3, h4, h5, h6");
        List<DocumentProcessedEvent.HeadingSection> headings = new ArrayList<>();
        for (Element headingEl : headingEls) {
            Element cleanHeading = headingEl.clone();
            cleanHeading.select(NESTED_BLOCK_SELECTOR).remove();
            String text = UnicodeNormalizer.normalizeInline(cleanHeading.text());
            if (!text.isEmpty()) {
                int level = Character.getNumericValue(headingEl.tagName().charAt(1));
                headings.add(new DocumentProcessedEvent.HeadingSection(level, text));
            }
        }
        return headings;
    }

    private static String extractBodyWithoutHeadings(Element contentRoot) {
        Element bodyClone = contentRoot.clone();
        for (Element heading : bodyClone.select("h1, h2, h3, h4, h5, h6")) {
            if (heading.parentNode() == null) {
                continue;
            }
            // Unclosed headings in malformed HTML can swallow subsequent block elements;
            // rescue top-level block descendants before discarding heading markup.
            Elements nestedBlocks = heading.select(NESTED_BLOCK_SELECTOR);
            for (Element nested : nestedBlocks) {
                if (nested == heading || nested.parentNode() == null) {
                    continue;
                }
                boolean hasAncestorBlockInHeading = nested.parents().stream()
                        .takeWhile(p -> p != heading)
                        .anyMatch(nestedBlocks::contains);
                if (!hasAncestorBlockInHeading) {
                    heading.before(nested);
                }
            }
            heading.remove();
        }

        Elements blocks = bodyClone.select("p, li, blockquote, pre, td, th, dd, dt, figcaption");
        StringBuilder sb = new StringBuilder();
        if (!blocks.isEmpty()) {
            for (Element block : blocks) {
                // Skip blocks nested inside another selected block to prevent duplicate text.
                if (block.parents().stream().anyMatch(p -> blocks.contains(p) && p != bodyClone)) {
                    continue;
                }
                String text = UnicodeNormalizer.normalizeInline(block.text());
                if (!text.isEmpty()) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(text);
                }
            }
        }
        if (sb.isEmpty()) {
            return UnicodeNormalizer.normalizeBlock(bodyClone.text());
        }
        return UnicodeNormalizer.normalizeBlock(sb.toString());
    }

    private static DocumentProcessedEvent.StructuredMetadata extractStructuredMetadata(Document doc) {
        Map<String, String> openGraph = new LinkedHashMap<>();
        Map<String, String> twitterCard = new LinkedHashMap<>();
        String author = null;
        List<String> keywords = List.of();

        for (Element meta : doc.select("meta")) {
            String property = meta.attr("property").trim().toLowerCase(Locale.ROOT);
            String name = meta.attr("name").trim().toLowerCase(Locale.ROOT);
            String content = UnicodeNormalizer.normalizeInline(meta.attr("content"));
            if (content.isEmpty()) {
                continue;
            }
            if (property.startsWith("og:")) {
                openGraph.putIfAbsent(property, content);
            }
            if (name.startsWith("twitter:")) {
                twitterCard.putIfAbsent(name, content);
            } else if (property.startsWith("twitter:")) {
                twitterCard.putIfAbsent(property, content);
            }
            if ("author".equals(name) && author == null) {
                author = content;
            }
            if ("keywords".equals(name) && keywords.isEmpty()) {
                keywords = Arrays.stream(content.split(","))
                        .map(UnicodeNormalizer::normalizeInline)
                        .filter(s -> !s.isEmpty())
                        .toList();
            }
        }

        List<Map<String, Object>> jsonLdObjects = extractJsonLd(doc);
        return new DocumentProcessedEvent.StructuredMetadata(openGraph, twitterCard, jsonLdObjects, author, keywords);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> extractJsonLd(Document doc) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Element script : doc.select("script[type]")) {
            if (!"application/ld+json".equalsIgnoreCase(script.attr("type").trim())) {
                continue;
            }
            String rawJson = script.data().trim();
            if (rawJson.isEmpty()) {
                rawJson = script.html().trim();
            }
            if (rawJson.isEmpty()) {
                continue;
            }
            try {
                Object parsed = OBJECT_MAPPER.readValue(rawJson, ANY_JSON);
                if (parsed instanceof Map<?, ?> map) {
                    result.add((Map<String, Object>) map);
                } else if (parsed instanceof List<?> list) {
                    for (Object item : list) {
                        if (item instanceof Map<?, ?> itemMap) {
                            result.add((Map<String, Object>) itemMap);
                        }
                    }
                }
            } catch (Exception ignored) {
                // Malformed JSON-LD on external pages must never fail page extraction.
            }
        }
        return result;
    }

    private static String buildCanonicalHashInput(
            String title,
            List<DocumentProcessedEvent.HeadingSection> headings,
            String mainContent
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append(title).append('\n');
        for (DocumentProcessedEvent.HeadingSection h : headings) {
            sb.append('H').append(h.level()).append(':').append(h.text()).append('\n');
        }
        sb.append(mainContent);
        return sb.toString();
    }
}
