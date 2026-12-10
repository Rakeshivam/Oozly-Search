package com.oozly.crawler.core.extract;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class HtmlLinkExtractorTest {

    @Test
    void shouldExtractNormalizedHttpLinksWithoutExecutingScripts() {
        String html = """
                <html>
                  <head>
                    <base href="https://example.com/docs/">
                    <script>window.location = 'https://evil.example/hijack';</script>
                  </head>
                  <body>
                    <a href="guide.html?utm_source=nav#top">  User   Guide </a>
                    <a href="javascript:alert('xss')">Bad JS</a>
                    <a href="mailto:team@example.com">Email</a>
                    <a href="https://partner.org/ref" rel="nofollow">Partner</a>
                  </body>
                </html>
                """;

        List<HtmlLinkExtractor.ExtractedAnchor> links = HtmlLinkExtractor.extractLinks(html, "https://example.com/");

        assertThat(links).hasSize(2);
        assertThat(links.get(0).canonicalUrl()).isEqualTo("https://example.com/docs/guide.html");
        assertThat(links.get(0).anchorText()).isEqualTo("User Guide");
        assertThat(links.get(1).canonicalUrl()).isEqualTo("https://partner.org/ref");
        assertThat(links.get(1).isNofollow()).isTrue();
    }
}
