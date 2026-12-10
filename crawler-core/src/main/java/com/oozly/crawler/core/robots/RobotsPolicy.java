package com.oozly.crawler.core.robots;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Immutable evaluated robots.txt policy for a host and crawler agent.
 */
public final class RobotsPolicy {

    private final List<Rule> rules;
    private final Duration crawlDelay;
    private final List<String> sitemaps;
    private final Instant expiresAt;
    private final boolean disallowAll;

    public RobotsPolicy(
            List<Rule> rules,
            Duration crawlDelay,
            List<String> sitemaps,
            Instant expiresAt,
            boolean disallowAll
    ) {
        this.rules = rules == null ? List.of() : List.copyOf(rules);
        this.crawlDelay = crawlDelay;
        this.sitemaps = sitemaps == null ? List.of() : List.copyOf(sitemaps);
        this.expiresAt = expiresAt;
        this.disallowAll = disallowAll;
    }

    public static RobotsPolicy allowAll(Instant expiresAt) {
        return new RobotsPolicy(List.of(), null, List.of(), expiresAt, false);
    }

    public static RobotsPolicy disallowAll(Instant expiresAt) {
        return new RobotsPolicy(List.of(), null, List.of(), expiresAt, true);
    }

    public boolean isAllowed(String normalizedUrl) {
        if (disallowAll) {
            return false;
        }
        if (rules.isEmpty()) {
            return true;
        }
        URI uri = URI.create(normalizedUrl);
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        String query = uri.getRawQuery();
        String pathAndQuery = (query == null || query.isEmpty()) ? path : path + "?" + query;

        // Per RFC 9309: /robots.txt itself is always allowed for re-evaluation.
        if ("/robots.txt".equals(path)) {
            return true;
        }

        Rule bestMatch = null;
        for (Rule rule : rules) {
            if (rule.matches(pathAndQuery)) {
                if (bestMatch == null
                        || rule.patternLength() > bestMatch.patternLength()
                        || (rule.patternLength() == bestMatch.patternLength() && rule.allow() && !bestMatch.allow())) {
                    bestMatch = rule;
                }
            }
        }
        return bestMatch == null || bestMatch.allow();
    }

    public Optional<Duration> crawlDelay() {
        return Optional.ofNullable(crawlDelay);
    }

    public List<String> sitemaps() {
        return sitemaps;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    public boolean isExpired(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }

    public List<Rule> rules() {
        return rules;
    }

    public boolean isDisallowAll() {
        return disallowAll;
    }

    public record Rule(boolean allow, String rawPattern, Pattern compiledPattern, int patternLength) {

        public static Rule of(boolean allow, String rawPattern) {
            String pattern = rawPattern.trim();
            Pattern regex = compileRobotsPattern(pattern);
            return new Rule(allow, pattern, regex, pattern.length());
        }

        public boolean matches(String pathAndQuery) {
            return compiledPattern.matcher(pathAndQuery).find();
        }

        private static Pattern compileRobotsPattern(String raw) {
            StringBuilder regex = new StringBuilder("^");
            boolean endsWithAnchor = raw.endsWith("$");
            String body = endsWithAnchor ? raw.substring(0, raw.length() - 1) : raw;
            for (int i = 0; i < body.length(); i++) {
                char c = body.charAt(i);
                if (c == '*') {
                    regex.append(".*");
                } else {
                    regex.append(Pattern.quote(String.valueOf(c)));
                }
            }
            if (endsWithAnchor) {
                regex.append('$');
            }
            return Pattern.compile(regex.toString());
        }
    }
}
