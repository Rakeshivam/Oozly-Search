package com.oozly.crawler.core.url;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UrlNormalizerTest {

    @Test
    void shouldCanonicalizeCaseDefaultPortFragmentsDotSegmentsAndQueryOrder() {
        String url1 = "HTTP://Example.COM:80/docs/../guide//intro?b=2&utm_source=x&a=1#section";
        String url2 = "http://example.com/guide/intro?a=1&b=2";

        assertThat(UrlNormalizer.normalize(url1)).contains(url2);
        assertThat(UrlNormalizer.normalize("https://EXAMPLE.ORG:443")).contains("https://example.org/");
    }

    @Test
    void shouldStripTrackingParametersWithoutLeavingEmptyQueryMark() {
        assertThat(UrlNormalizer.normalize("https://example.com/news?utm_medium=email&fbclid=123"))
                .contains("https://example.com/news");
    }

    @Test
    void shouldRejectUnsafeSchemesAndEmbeddedCredentials() {
        assertThat(UrlNormalizer.normalize("javascript:alert(1)")).isEmpty();
        assertThat(UrlNormalizer.normalize("file:///etc/passwd")).isEmpty();
        assertThat(UrlNormalizer.normalize("ftp://example.com/file")).isEmpty();
        assertThat(UrlNormalizer.normalize("https://user:pass@example.com/secret")).isEmpty();
    }

    @Test
    void shouldResolveRelativeUrlsSafely() {
        assertThat(UrlNormalizer.resolveAndNormalize("https://example.com/docs/a.html", "../b.html?q=1#top"))
                .contains("https://example.com/b.html?q=1");
        assertThat(UrlNormalizer.resolveAndNormalize("https://example.com/docs/a.html", "#local"))
                .isEmpty();
    }
}
