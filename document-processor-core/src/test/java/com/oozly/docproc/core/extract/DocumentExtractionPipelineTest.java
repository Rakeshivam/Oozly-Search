package com.oozly.docproc.core.extract;

import com.oozly.contracts.events.DocumentProcessedEvent;
import com.oozly.docproc.core.fingerprint.SimHashFingerprinter;
import com.oozly.docproc.core.model.ExtractedDocument;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentExtractionPipelineTest {

    private final DocumentExtractionPipeline pipeline = new DocumentExtractionPipeline();

    @Test
    void shouldExtractStructuredFieldsStripBoilerplateAndSeparateHeadingsFromBody() throws IOException {
        String html = readFixture("fixtures/article-boilerplate.html");

        ExtractedDocument doc = pipeline.extract(html, "https://docs.oozly.example/raw/page", null);

        assertThat(doc.pipelineVersion()).isEqualTo(DocumentExtractionPipeline.PIPELINE_VERSION);
        assertThat(doc.canonicalUrl()).isEqualTo("https://docs.oozly.example/architecture/crawler");
        assertThat(doc.title()).isEqualTo("Oozly Search Distributed Indexing Architecture");
        assertThat(doc.metaDescription()).contains("inverted indexing in Oozly Search");
        assertThat(doc.language()).isEqualTo("en");
        assertThat(doc.publishedAt()).isEqualTo(Instant.parse("2026-12-01T10:15:30Z"));
        assertThat(doc.emptyDocument()).isFalse();

        // Headings and body preserved separately
        assertThat(doc.headings()).containsExactly(
                new DocumentProcessedEvent.HeadingSection(1, "Distributed Crawling Foundations"),
                new DocumentProcessedEvent.HeadingSection(2, "SSRF and Politeness Safeguards")
        );
        assertThat(doc.mainContent()).contains("independent distributed web crawler in Java 21");
        assertThat(doc.mainContent()).doesNotContain("Distributed Crawling Foundations");
        assertThat(doc.mainContent()).doesNotContain("Sign In");
        assertThat(doc.mainContent()).doesNotContain("Accept all cookies");
        assertThat(doc.mainContent()).doesNotContain("Subscribe to our newsletter");

        // Outgoing links & anchor text
        assertThat(doc.outgoingLinks()).anySatisfy(link -> {
            assertThat(link.targetUrl()).isEqualTo("https://docs.oozly.example/docs/security-model.html");
            assertThat(link.anchorText()).isEqualTo("Security Model Guide");
        });
        assertThat(doc.outgoingLinks()).anySatisfy(link -> {
            assertThat(link.targetUrl()).isEqualTo("https://example.org/specs");
            assertThat(link.rel()).contains("nofollow");
        });

        // Structured metadata (OG, Twitter, JSON-LD, author, keywords)
        assertThat(doc.structuredMetadata().author()).isEqualTo("Rakesh Engineering");
        assertThat(doc.structuredMetadata().keywords()).contains("search engine", "java 21");
        assertThat(doc.structuredMetadata().openGraph()).containsEntry("og:type", "article");
        assertThat(doc.structuredMetadata().twitterCard()).containsEntry("twitter:card", "summary_large_image");
        assertThat(doc.structuredMetadata().jsonLdObjects()).hasSize(1);
        assertThat(doc.contentSha256()).hasSize(64);
    }

    @Test
    void shouldSafelyParseMalformedHtmlAndIgnoreBrokenJsonLdAndXss() throws IOException {
        String html = readFixture("fixtures/malformed.html");

        ExtractedDocument doc = pipeline.extract(html, "https://example.com/broken", null);

        assertThat(doc.emptyDocument()).isFalse();
        assertThat(doc.title()).isEqualTo("Broken & Malformed Page");
        assertThat(doc.mainContent()).doesNotContain("alert(");
        assertThat(doc.mainContent()).doesNotContain("Site Top Menu");
        assertThat(doc.mainContent()).contains("5 < 10 & \"quoted\"");
        assertThat(doc.outgoingLinks()).extracting("targetUrl")
                .containsExactly("https://example.com/valid/page?a=1&b=2");
        assertThat(doc.structuredMetadata().jsonLdObjects()).isEmpty();
    }

    @Test
    void shouldResolveRelativeCanonicalUrlAfterRedirect() throws IOException {
        String html = readFixture("fixtures/redirect-canonical.html");

        ExtractedDocument doc = pipeline.extract(html, "https://docs.oozly.example/v2/guide", null);

        assertThat(doc.finalUrl()).isEqualTo("https://docs.oozly.example/v2/guide");
        assertThat(doc.canonicalUrl()).isEqualTo("https://docs.oozly.example/canonical/guide");
    }

    @Test
    void shouldNormalizeUnicodeAndDetectMultilingualDocuments() throws IOException {
        ExtractedDocument hiDoc = pipeline.extract(readFixture("fixtures/multilingual-hi.html"), "https://hi.example/1", null);
        ExtractedDocument jaDoc = pipeline.extract(readFixture("fixtures/multilingual-ja.html"), "https://ja.example/1", null);
        ExtractedDocument esDoc = pipeline.extract(readFixture("fixtures/multilingual-es.html"), "https://es.example/1", null);

        assertThat(hiDoc.language()).isEqualTo("hi");
        // NFD "Cafe\u0301" normalized to NFC "Café", zero-width space removed.
        assertThat(hiDoc.mainContent()).contains("Café");
        assertThat(hiDoc.mainContent()).doesNotContain("\u200B");

        assertThat(jaDoc.language()).isEqualTo("ja");
        assertThat(jaDoc.headings().get(0).text()).isEqualTo("ドキュメント処理パイプライン");

        assertThat(esDoc.language()).isEqualTo("es");
        assertThat(esDoc.title()).isEqualTo("Motor de búsqueda distribuido");
    }

    @Test
    void shouldDetectNearDuplicatesViaSimHashWhileSeparatingDistinctTopics() throws IOException {
        ExtractedDocument dupA = pipeline.extract(readFixture("fixtures/near-dup-a.html"), "https://mirror1.example/rn", null);
        ExtractedDocument dupB = pipeline.extract(readFixture("fixtures/near-dup-b.html"), "https://mirror2.example/rn", null);
        ExtractedDocument distinct = pipeline.extract(readFixture("fixtures/distinct-topic.html"), "https://bread.example/1", null);

        assertThat(dupA.contentSha256()).isNotEqualTo(dupB.contentSha256());
        int nearDistance = SimHashFingerprinter.hammingDistance(dupA.simHash64(), dupB.simHash64());
        int distinctDistance = SimHashFingerprinter.hammingDistance(dupA.simHash64(), distinct.simHash64());

        assertThat(nearDistance).isLessThanOrEqualTo(SimHashFingerprinter.DEFAULT_HAMMING_THRESHOLD);
        assertThat(distinctDistance).isGreaterThan(SimHashFingerprinter.DEFAULT_HAMMING_THRESHOLD);
    }

    @Test
    void shouldFlagEmptyAndWhitespaceDocumentsSafely() throws IOException {
        ExtractedDocument navOnly = pipeline.extract(readFixture("fixtures/empty.html"), "https://example.com/empty", null);
        ExtractedDocument whitespace = pipeline.extract(readFixture("fixtures/whitespace-only.html"), "https://example.com/ws", null);

        assertThat(navOnly.emptyDocument()).isTrue();
        assertThat(navOnly.simHash64()).isZero();
        assertThat(whitespace.emptyDocument()).isTrue();
        assertThat(whitespace.wordCount()).isZero();
    }

    private static String readFixture(String classpathResource) throws IOException {
        try (InputStream in = DocumentExtractionPipelineTest.class.getClassLoader().getResourceAsStream(classpathResource)) {
            if (in == null) {
                throw new IOException("Fixture not found: " + classpathResource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
