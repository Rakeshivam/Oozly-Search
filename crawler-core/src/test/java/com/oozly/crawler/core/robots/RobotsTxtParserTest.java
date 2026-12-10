package com.oozly.crawler.core.robots;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class RobotsTxtParserTest {

    @Test
    void shouldPreferSpecificAgentGroupAndLongestRuleMatch() {
        String robots = """
                User-agent: *
                Disallow: /
                Crawl-delay: 10

                User-agent: OozlyBot
                Disallow: /admin
                Allow: /admin/public
                Disallow: /private/*.json$
                Crawl-delay: 1.5
                Sitemap: https://example.com/sitemap.xml
                """;

        Instant expires = Instant.parse("2026-12-10T18:00:00Z");
        RobotsPolicy policy = RobotsTxtParser.parse(robots, "OozlyBot", expires);

        assertThat(policy.isAllowed("https://example.com/docs/intro")).isTrue();
        assertThat(policy.isAllowed("https://example.com/admin/users")).isFalse();
        assertThat(policy.isAllowed("https://example.com/admin/public/status")).isTrue();
        assertThat(policy.isAllowed("https://example.com/private/feed.json")).isFalse();
        assertThat(policy.isAllowed("https://example.com/private/feed.json?v=1")).isTrue();
        assertThat(policy.isAllowed("https://example.com/robots.txt")).isTrue();
        assertThat(policy.crawlDelay()).contains(Duration.ofMillis(1500));
        assertThat(policy.sitemaps()).containsExactly("https://example.com/sitemap.xml");
    }

    @Test
    void shouldTrackPolicyExpiration() {
        Instant expires = Instant.parse("2026-12-10T18:00:00Z");
        RobotsPolicy policy = RobotsPolicy.allowAll(expires);

        assertThat(policy.isExpired(Instant.parse("2026-12-10T17:59:59Z"))).isFalse();
        assertThat(policy.isExpired(Instant.parse("2026-12-10T18:00:00Z"))).isTrue();
    }
}
