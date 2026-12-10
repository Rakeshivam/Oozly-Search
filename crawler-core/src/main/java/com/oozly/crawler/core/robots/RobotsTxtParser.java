package com.oozly.crawler.core.robots;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parses robots.txt directives following RFC 9309 longest-match and agent specificity rules.
 */
public final class RobotsTxtParser {

    private static final Duration MAX_CRAWL_DELAY = Duration.ofSeconds(60);

    private RobotsTxtParser() {
    }

    public static RobotsPolicy parse(String robotsTxtContent, String agentProductToken, Instant expiresAt) {
        if (robotsTxtContent == null || robotsTxtContent.isBlank()) {
            return RobotsPolicy.allowAll(expiresAt);
        }

        String normalizedToken = agentProductToken == null ? "oozlybot" : agentProductToken.toLowerCase(Locale.ROOT);
        List<Group> groups = new ArrayList<>();
        List<String> sitemaps = new ArrayList<>();

        Group currentGroup = null;
        boolean sawDirectiveInGroup = false;

        String[] lines = robotsTxtContent.split("\\r?\\n");
        for (String rawLine : lines) {
            String line = stripComment(rawLine).trim();
            if (line.isEmpty()) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String field = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();

            switch (field) {
                case "user-agent" -> {
                    if (currentGroup == null || sawDirectiveInGroup) {
                        currentGroup = new Group();
                        groups.add(currentGroup);
                        sawDirectiveInGroup = false;
                    }
                    if (!value.isEmpty()) {
                        currentGroup.agents.add(value.toLowerCase(Locale.ROOT));
                    }
                }
                case "disallow" -> {
                    if (currentGroup != null) {
                        sawDirectiveInGroup = true;
                        if (!value.isEmpty()) {
                            currentGroup.rules.add(RobotsPolicy.Rule.of(false, value));
                        }
                    }
                }
                case "allow" -> {
                    if (currentGroup != null) {
                        sawDirectiveInGroup = true;
                        if (!value.isEmpty()) {
                            currentGroup.rules.add(RobotsPolicy.Rule.of(true, value));
                        }
                    }
                }
                case "crawl-delay" -> {
                    if (currentGroup != null) {
                        sawDirectiveInGroup = true;
                        var delayOpt = parseCrawlDelay(value);
                        if (delayOpt.isPresent()) {
                            currentGroup.crawlDelay = delayOpt.get();
                        }
                    }
                }
                case "sitemap" -> {
                    if (!value.isEmpty()) {
                        sitemaps.add(value);
                    }
                }
                default -> {
                    // Ignore unknown extensions safely.
                }
            }
        }

        List<RobotsPolicy.Rule> specificRules = new ArrayList<>();
        Duration specificDelay = null;
        boolean hasSpecificMatch = false;

        List<RobotsPolicy.Rule> wildcardRules = new ArrayList<>();
        Duration wildcardDelay = null;

        for (Group group : groups) {
            boolean matchesSpecific = group.agents.stream()
                    .anyMatch(agent -> !"*".equals(agent) && (normalizedToken.equals(agent) || normalizedToken.contains(agent)));
            boolean matchesWildcard = group.agents.contains("*");

            if (matchesSpecific) {
                hasSpecificMatch = true;
                specificRules.addAll(group.rules);
                if (group.crawlDelay != null) {
                    specificDelay = maxDelay(specificDelay, group.crawlDelay);
                }
            } else if (matchesWildcard) {
                wildcardRules.addAll(group.rules);
                if (group.crawlDelay != null) {
                    wildcardDelay = maxDelay(wildcardDelay, group.crawlDelay);
                }
            }
        }

        if (hasSpecificMatch) {
            return new RobotsPolicy(specificRules, specificDelay, sitemaps, expiresAt, false);
        }
        return new RobotsPolicy(wildcardRules, wildcardDelay, sitemaps, expiresAt, false);
    }

    private static String stripComment(String line) {
        int hash = line.indexOf('#');
        return hash >= 0 ? line.substring(0, hash) : line;
    }

    private static java.util.Optional<Duration> parseCrawlDelay(String value) {
        try {
            double seconds = Double.parseDouble(value);
            if (seconds <= 0 || Double.isNaN(seconds) || Double.isInfinite(seconds)) {
                return java.util.Optional.empty();
            }
            long millis = Math.round(seconds * 1000.0);
            Duration duration = Duration.ofMillis(millis);
            if (duration.compareTo(MAX_CRAWL_DELAY) > 0) {
                return java.util.Optional.of(MAX_CRAWL_DELAY);
            }
            return java.util.Optional.of(duration);
        } catch (NumberFormatException ex) {
            return java.util.Optional.empty();
        }
    }

    private static Duration maxDelay(Duration a, Duration b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.compareTo(b) >= 0 ? a : b;
    }

    private static final class Group {
        private final List<String> agents = new ArrayList<>();
        private final List<RobotsPolicy.Rule> rules = new ArrayList<>();
        private Duration crawlDelay;
    }
}
