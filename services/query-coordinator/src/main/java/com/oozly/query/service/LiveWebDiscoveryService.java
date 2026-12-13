package com.oozly.query.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oozly.contracts.identity.DocIdGenerator;
import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.query.QueryCoordinatorProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Multi-provider live web discovery and autocomplete fallback service.
 * Combines configured full-web search APIs (Serper, Brave, SearXNG) with zero-key
 * open web knowledge APIs (Wikipedia, DuckDuckGo Instant Answer, StackOverflow, GitHub)
 * so unseen queries return immediate real-world clickable results while auto-seeding Oozly.
 */
@Service
public class LiveWebDiscoveryService {

    private static final Logger log = LoggerFactory.getLogger(LiveWebDiscoveryService.class);
    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]+>");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern BOOLEAN_OPS_PATTERN = Pattern.compile("\\b(AND|OR|NOT)\\b");
    private static final Pattern FIELD_PREFIX_PATTERN = Pattern.compile("\\b(title|headings|body):");
    private static final Set<String> QUERY_STOPWORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "by", "for", "from", "how", "i", "in", "is",
            "it", "of", "on", "or", "the", "to", "what", "when", "where", "which", "who", "why", "with"
    );
    private static final Duration SUGGEST_CACHE_TTL = Duration.ofMinutes(5);
    private static final int MAX_SUGGEST_CACHE_ENTRIES = 500;

    private final QueryCoordinatorProperties properties;
    private final RestClient liveRestClient;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentHashMap<String, CachedSuggestions> suggestCache = new ConcurrentHashMap<>();

    public LiveWebDiscoveryService(
            QueryCoordinatorProperties properties,
            @Qualifier("liveWebRestClient") RestClient liveRestClient,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.properties = properties;
        this.liveRestClient = liveRestClient;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    public LiveDiscoveryOutcome discover(String rawQuery, String domainFilter, int maxResults) {
        String cleanQuery = sanitizeWebQuery(rawQuery);
        if (!properties.liveDiscoveryEnabled() || cleanQuery.isBlank()) {
            return LiveDiscoveryOutcome.empty();
        }

        String scopedQuery = (domainFilter != null && !domainFilter.isBlank())
                ? "site:" + domainFilter.trim() + " " + cleanQuery
                : cleanQuery;
        List<String> keywords = extractKeywords(cleanQuery);
        long deadlineNanos = System.nanoTime() + properties.liveDiscoveryTimeout().toNanos();

        List<CompletableFuture<ProviderBatch>> tasks = new ArrayList<>();
        if (!properties.serperApiKey().isBlank()) {
            tasks.add(CompletableFuture.supplyAsync(() -> querySerper(scopedQuery, maxResults), executor));
        }
        if (!properties.braveApiKey().isBlank()) {
            tasks.add(CompletableFuture.supplyAsync(() -> queryBrave(scopedQuery, maxResults), executor));
        }
        if (!properties.searxngBaseUrl().isBlank()) {
            tasks.add(CompletableFuture.supplyAsync(() -> querySearxng(scopedQuery, maxResults), executor));
        }

        // Zero-key open providers run whenever enabled so Oozly always works out-of-the-box.
        if (allowsDomain(domainFilter, "en.wikipedia.org")) {
            tasks.add(CompletableFuture.supplyAsync(() -> queryWikipedia(cleanQuery, maxResults), executor));
        }
        tasks.add(CompletableFuture.supplyAsync(() -> queryDuckDuckGo(cleanQuery, maxResults), executor));
        if (allowsDomain(domainFilter, "stackoverflow.com")) {
            tasks.add(CompletableFuture.supplyAsync(
                    () -> queryStackOverflow(cleanQuery, keywords, Math.min(4, maxResults)), executor));
        }
        if (allowsDomain(domainFilter, "github.com")) {
            tasks.add(CompletableFuture.supplyAsync(
                    () -> queryGitHub(cleanQuery, keywords, Math.min(3, maxResults)), executor));
        }

        List<LiveCandidate> collected = new ArrayList<>();
        Set<String> activeProviders = new LinkedHashSet<>();

        for (CompletableFuture<ProviderBatch> future : tasks) {
            long remMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
            try {
                ProviderBatch batch = future.get(remMs, TimeUnit.MILLISECONDS);
                if (batch != null && !batch.items().isEmpty()) {
                    activeProviders.add(batch.provider());
                    collected.addAll(batch.items());
                }
            } catch (Exception ex) {
                future.cancel(true);
            }
        }

        if (collected.isEmpty()) {
            return LiveDiscoveryOutcome.empty();
        }

        Map<String, DistributedSearchContracts.CandidateHitDto> dedupedByUrl = new LinkedHashMap<>();
        collected.sort(Comparator.comparingDouble(LiveCandidate::score).reversed());
        for (LiveCandidate item : collected) {
            String normalizedUrl = AutoSeedClient.cleanPublicHttpUrl(item.url());
            if (normalizedUrl == null) {
                continue;
            }
            String host = extractHost(normalizedUrl);
            if (!matchesDomainFilter(host, domainFilter)) {
                continue;
            }
            if (dedupedByUrl.containsKey(normalizedUrl)) {
                continue;
            }
            String docId = DocIdGenerator.fromCanonicalUrl(normalizedUrl);
            dedupedByUrl.put(normalizedUrl, new DistributedSearchContracts.CandidateHitDto(
                    -1,
                    "live-" + item.provider(),
                    docId,
                    item.score(),
                    item.title(),
                    item.snippet(),
                    null,
                    normalizedUrl,
                    host,
                    item.publishedAt(),
                    "LIVE_WEB"
            ));
            if (dedupedByUrl.size() >= Math.max(1, maxResults)) {
                break;
            }
        }

        List<DistributedSearchContracts.CandidateHitDto> hits = new ArrayList<>(dedupedByUrl.values());
        return new LiveDiscoveryOutcome(hits, List.copyOf(activeProviders));
    }

    public List<DistributedSearchContracts.SuggestItem> suggestFromWeb(String prefix, int limit) {
        if (!properties.liveDiscoveryEnabled() || prefix == null || prefix.trim().length() < 2) {
            return List.of();
        }
        String key = prefix.trim().toLowerCase(Locale.ROOT);
        Instant now = clock.instant();
        CachedSuggestions cached = suggestCache.get(key);
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return cached.items().stream().limit(limit).toList();
        }

        try {
            String uri = UriComponentsBuilder.fromUriString(properties.wikipediaApiBaseUrl())
                    .queryParam("action", "opensearch")
                    .queryParam("search", prefix.trim())
                    .queryParam("limit", Math.min(8, Math.max(1, limit)))
                    .queryParam("namespace", "0")
                    .queryParam("format", "json")
                    .build()
                    .toUriString();

            String json = liveRestClient.get().uri(uri).retrieve().body(String.class);
            if (json == null || json.isBlank()) {
                return List.of();
            }
            JsonNode root = objectMapper.readTree(json);
            if (!root.isArray() || root.size() < 2 || !root.get(1).isArray()) {
                return List.of();
            }
            List<DistributedSearchContracts.SuggestItem> items = new ArrayList<>();
            for (JsonNode term : root.get(1)) {
                String text = term.asText("").trim();
                if (!text.isEmpty()) {
                    items.add(new DistributedSearchContracts.SuggestItem(text, "live_web", 1L));
                }
            }
            if (suggestCache.size() >= MAX_SUGGEST_CACHE_ENTRIES) {
                suggestCache.clear();
            }
            suggestCache.put(key, new CachedSuggestions(List.copyOf(items), now.plus(SUGGEST_CACHE_TTL)));
            return items.stream().limit(limit).toList();
        } catch (Exception ex) {
            log.debug("Live suggest skipped: {}", ex.getMessage());
            return List.of();
        }
    }

    private ProviderBatch querySerper(String query, int limit) {
        try {
            String json = liveRestClient.post()
                    .uri("https://google.serper.dev/search")
                    .header("X-API-KEY", properties.serperApiKey())
                    .header("Content-Type", "application/json")
                    .body(Map.of("q", query, "num", Math.min(10, Math.max(3, limit))))
                    .retrieve()
                    .body(String.class);
            if (json == null || json.isBlank()) {
                return null;
            }
            JsonNode root = objectMapper.readTree(json);
            List<LiveCandidate> items = new ArrayList<>();
            JsonNode answerBox = root.path("answerBox");
            if (answerBox.isObject() && !answerBox.path("link").asText("").isBlank()) {
                items.add(new LiveCandidate(
                        "serper",
                        0.98,
                        cleanText(answerBox.path("title").asText("Direct Answer")),
                        cleanText(answerBox.path("snippet").asText(answerBox.path("answer").asText(""))),
                        answerBox.path("link").asText(),
                        null
                ));
            }
            int idx = 0;
            for (JsonNode org : root.path("organic")) {
                String link = org.path("link").asText("");
                String title = cleanText(org.path("title").asText(""));
                if (link.isBlank() || title.isBlank()) {
                    continue;
                }
                items.add(new LiveCandidate(
                        "serper",
                        Math.max(0.55, 0.95 - (idx++ * 0.03)),
                        title,
                        cleanText(org.path("snippet").asText("")),
                        link,
                        null
                ));
            }
            return new ProviderBatch("serper", items);
        } catch (Exception ex) {
            log.debug("Serper discovery failed: {}", ex.getMessage());
            return null;
        }
    }

    private ProviderBatch queryBrave(String query, int limit) {
        try {
            String uri = UriComponentsBuilder.fromUriString("https://api.search.brave.com/res/v1/web/search")
                    .queryParam("q", query)
                    .queryParam("count", Math.min(10, Math.max(3, limit)))
                    .build()
                    .toUriString();
            String json = liveRestClient.get()
                    .uri(uri)
                    .header("Accept", "application/json")
                    .header("X-Subscription-Token", properties.braveApiKey())
                    .retrieve()
                    .body(String.class);
            if (json == null || json.isBlank()) {
                return null;
            }
            JsonNode results = objectMapper.readTree(json).path("web").path("results");
            List<LiveCandidate> items = new ArrayList<>();
            int idx = 0;
            for (JsonNode node : results) {
                String url = node.path("url").asText("");
                String title = cleanText(node.path("title").asText(""));
                if (url.isBlank() || title.isBlank()) {
                    continue;
                }
                items.add(new LiveCandidate(
                        "brave",
                        Math.max(0.55, 0.94 - (idx++ * 0.03)),
                        title,
                        cleanText(node.path("description").asText("")),
                        url,
                        null
                ));
            }
            return new ProviderBatch("brave", items);
        } catch (Exception ex) {
            log.debug("Brave Search discovery failed: {}", ex.getMessage());
            return null;
        }
    }

    private ProviderBatch querySearxng(String query, int limit) {
        try {
            String base = properties.searxngBaseUrl().replaceAll("/+$", "");
            String uri = UriComponentsBuilder.fromUriString(base + "/search")
                    .queryParam("q", query)
                    .queryParam("format", "json")
                    .build()
                    .toUriString();
            String json = liveRestClient.get().uri(uri).retrieve().body(String.class);
            if (json == null || json.isBlank()) {
                return null;
            }
            JsonNode results = objectMapper.readTree(json).path("results");
            List<LiveCandidate> items = new ArrayList<>();
            int idx = 0;
            for (JsonNode node : results) {
                String url = node.path("url").asText("");
                String title = cleanText(node.path("title").asText(""));
                if (url.isBlank() || title.isBlank()) {
                    continue;
                }
                Instant publishedAt = parseInstantOrNull(node.path("publishedDate").asText(null));
                items.add(new LiveCandidate(
                        "searxng",
                        Math.max(0.52, 0.92 - (idx++ * 0.03)),
                        title,
                        cleanText(node.path("content").asText("")),
                        url,
                        publishedAt
                ));
                if (items.size() >= limit) {
                    break;
                }
            }
            return new ProviderBatch("searxng", items);
        } catch (Exception ex) {
            log.debug("SearXNG discovery failed: {}", ex.getMessage());
            return null;
        }
    }

    private ProviderBatch queryWikipedia(String query, int limit) {
        try {
            String uri = UriComponentsBuilder.fromUriString(properties.wikipediaApiBaseUrl())
                    .queryParam("action", "query")
                    .queryParam("list", "search")
                    .queryParam("srsearch", query)
                    .queryParam("srlimit", Math.min(6, Math.max(2, limit)))
                    .queryParam("srprop", "snippet|timestamp")
                    .queryParam("format", "json")
                    .queryParam("utf8", "1")
                    .build()
                    .toUriString();

            String json = liveRestClient.get().uri(uri).retrieve().body(String.class);
            if (json == null || json.isBlank()) {
                return null;
            }
            JsonNode searchArr = objectMapper.readTree(json).path("query").path("search");
            List<LiveCandidate> items = new ArrayList<>();
            int idx = 0;
            for (JsonNode entry : searchArr) {
                String title = cleanText(entry.path("title").asText(""));
                if (title.isBlank()) {
                    continue;
                }
                String slug = URLEncoder.encode(title.replace(' ', '_'), StandardCharsets.UTF_8)
                        .replace("%2F", "/")
                        .replace("%3A", ":");
                String url = "https://en.wikipedia.org/wiki/" + slug;
                String snippet = cleanText(entry.path("snippet").asText(""));
                if (!snippet.isEmpty() && !snippet.endsWith(".")) {
                    snippet = snippet + "...";
                }
                Instant ts = parseInstantOrNull(entry.path("timestamp").asText(null));
                items.add(new LiveCandidate(
                        "wikipedia",
                        Math.max(0.50, 0.86 - (idx++ * 0.04)),
                        title + " - Wikipedia",
                        snippet,
                        url,
                        ts
                ));
            }
            return new ProviderBatch("wikipedia", items);
        } catch (Exception ex) {
            log.debug("Wikipedia discovery failed: {}", ex.getMessage());
            return null;
        }
    }

    private ProviderBatch queryDuckDuckGo(String query, int limit) {
        try {
            String base = properties.duckDuckGoApiBaseUrl().replaceAll("/+$", "");
            String uri = UriComponentsBuilder.fromUriString(base + "/")
                    .queryParam("q", query)
                    .queryParam("format", "json")
                    .queryParam("no_html", "1")
                    .queryParam("skip_disambig", "1")
                    .queryParam("t", "oozly_search")
                    .build()
                    .toUriString();

            String json = liveRestClient.get().uri(uri).retrieve().body(String.class);
            if (json == null || json.isBlank()) {
                return null;
            }
            JsonNode root = objectMapper.readTree(json);
            List<LiveCandidate> items = new ArrayList<>();

            for (JsonNode official : root.path("Results")) {
                String url = official.path("FirstURL").asText("");
                String text = cleanText(official.path("Text").asText(""));
                if (!url.isBlank() && !text.isBlank()) {
                    items.add(new LiveCandidate("ddg", 0.90, text, text, url, null));
                }
            }
            String abstractUrl = root.path("AbstractURL").asText("");
            String abstractText = cleanText(root.path("AbstractText").asText(""));
            String heading = cleanText(root.path("Heading").asText(""));
            if (!abstractUrl.isBlank() && !abstractText.isBlank()) {
                items.add(new LiveCandidate(
                        "ddg",
                        0.87,
                        heading.isBlank() ? query : heading,
                        abstractText,
                        abstractUrl,
                        null
                ));
            }
            for (JsonNode topic : root.path("RelatedTopics")) {
                if (items.size() >= limit) {
                    break;
                }
                if (topic.has("FirstURL") && topic.has("Text")) {
                    addDdgTopic(topic, items);
                } else if (topic.has("Topics")) {
                    for (JsonNode nested : topic.path("Topics")) {
                        if (items.size() >= limit) {
                            break;
                        }
                        addDdgTopic(nested, items);
                    }
                }
            }
            return new ProviderBatch("ddg", items);
        } catch (Exception ex) {
            log.debug("DuckDuckGo IA discovery failed: {}", ex.getMessage());
            return null;
        }
    }

    private static void addDdgTopic(JsonNode topic, List<LiveCandidate> items) {
        String url = topic.path("FirstURL").asText("");
        String text = cleanText(topic.path("Text").asText(""));
        if (url.isBlank() || text.isBlank()) {
            return;
        }
        int sep = text.indexOf(" - ");
        String title = sep > 0 ? text.substring(0, sep).trim() : text;
        if (title.length() > 90) {
            title = title.substring(0, 87) + "...";
        }
        items.add(new LiveCandidate("ddg", 0.72, title, text, url, null));
    }

    private ProviderBatch queryStackOverflow(String query, List<String> keywords, int limit) {
        if (keywords.isEmpty()) {
            return null;
        }
        try {
            String base = properties.stackExchangeApiBaseUrl().replaceAll("/+$", "");
            String uri = UriComponentsBuilder.fromUriString(base + "/search/advanced")
                    .queryParam("order", "desc")
                    .queryParam("sort", "relevance")
                    .queryParam("q", query)
                    .queryParam("site", "stackoverflow")
                    .queryParam("pagesize", limit)
                    .build()
                    .toUriString();

            String json = liveRestClient.get().uri(uri).retrieve().body(String.class);
            if (json == null || json.isBlank()) {
                return null;
            }
            List<LiveCandidate> items = new ArrayList<>();
            int idx = 0;
            for (JsonNode qNode : objectMapper.readTree(json).path("items")) {
                String url = qNode.path("link").asText("");
                String title = cleanText(qNode.path("title").asText(""));
                if (url.isBlank() || title.isBlank()) {
                    continue;
                }
                List<String> tags = new ArrayList<>();
                for (JsonNode tag : qNode.path("tags")) {
                    tags.add(tag.asText(""));
                }
                String tagSummary = tags.isEmpty() ? "" : "Tags: " + String.join(", ", tags) + ". ";
                String snippet = tagSummary + "Stack Overflow Q&A (" + qNode.path("answer_count").asInt(0)
                        + " answers, score " + qNode.path("score").asInt(0) + ")";
                if (!passesKeywordRelevance(title + " " + tagSummary, keywords)) {
                    continue;
                }
                long createdEpoch = qNode.path("creation_date").asLong(0L);
                Instant createdAt = createdEpoch > 0 ? Instant.ofEpochSecond(createdEpoch) : null;
                items.add(new LiveCandidate(
                        "stackoverflow",
                        Math.max(0.45, 0.78 - (idx++ * 0.04)),
                        title + " - Stack Overflow",
                        snippet,
                        url,
                        createdAt
                ));
            }
            return new ProviderBatch("stackoverflow", items);
        } catch (Exception ex) {
            log.debug("StackOverflow discovery failed: {}", ex.getMessage());
            return null;
        }
    }

    private ProviderBatch queryGitHub(String query, List<String> keywords, int limit) {
        if (keywords.isEmpty()) {
            return null;
        }
        try {
            String base = properties.githubApiBaseUrl().replaceAll("/+$", "");
            String uri = UriComponentsBuilder.fromUriString(base + "/search/repositories")
                    .queryParam("q", query)
                    .queryParam("sort", "stars")
                    .queryParam("order", "desc")
                    .queryParam("per_page", limit)
                    .build()
                    .toUriString();

            String json = liveRestClient.get()
                    .uri(uri)
                    .header("Accept", "application/vnd.github+json")
                    .retrieve()
                    .body(String.class);
            if (json == null || json.isBlank()) {
                return null;
            }
            List<LiveCandidate> items = new ArrayList<>();
            int idx = 0;
            for (JsonNode repo : objectMapper.readTree(json).path("items")) {
                String url = repo.path("html_url").asText("");
                String fullName = cleanText(repo.path("full_name").asText(""));
                String desc = cleanText(repo.path("description").asText(""));
                if (url.isBlank() || fullName.isBlank()) {
                    continue;
                }
                if (!passesKeywordRelevance(fullName + " " + desc, keywords)) {
                    continue;
                }
                String lang = repo.path("language").asText("");
                int stars = repo.path("stargazers_count").asInt(0);
                String snippet = (desc.isBlank() ? "Open-source GitHub repository" : desc)
                        + (lang.isBlank() ? "" : " · " + lang)
                        + " · " + stars + " stars";
                Instant updatedAt = parseInstantOrNull(repo.path("updated_at").asText(null));
                items.add(new LiveCandidate(
                        "github",
                        Math.max(0.40, 0.70 - (idx++ * 0.04)),
                        fullName + " - GitHub",
                        snippet,
                        url,
                        updatedAt
                ));
            }
            return new ProviderBatch("github", items);
        } catch (Exception ex) {
            log.debug("GitHub discovery failed: {}", ex.getMessage());
            return null;
        }
    }

    static String sanitizeWebQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return "";
        }
        String withoutFields = FIELD_PREFIX_PATTERN.matcher(rawQuery).replaceAll("");
        String withoutOps = BOOLEAN_OPS_PATTERN.matcher(withoutFields).replaceAll(" ");
        String clean = withoutOps.replace("(", " ").replace(")", " ").replace("\"", " ");
        return MULTI_SPACE_PATTERN.matcher(clean).replaceAll(" ").trim();
    }

    private static List<String> extractKeywords(String cleanQuery) {
        return Arrays.stream(cleanQuery.toLowerCase(Locale.ROOT).split("[^\\p{Alnum}]+"))
                .filter(s -> s.length() >= 2 && !QUERY_STOPWORDS.contains(s))
                .distinct()
                .toList();
    }

    private static boolean passesKeywordRelevance(String text, List<String> keywords) {
        if (keywords.isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        int matched = 0;
        for (String kw : keywords) {
            if (lower.contains(kw)) {
                matched++;
            }
        }
        int required = Math.max(1, (int) Math.ceil(keywords.size() * 0.5));
        return matched >= required;
    }

    private static boolean allowsDomain(String domainFilter, String targetDomain) {
        if (domainFilter == null || domainFilter.isBlank()) {
            return true;
        }
        String clean = domainFilter.trim().toLowerCase(Locale.ROOT);
        return targetDomain.equals(clean) || targetDomain.endsWith("." + clean) || clean.endsWith("." + targetDomain);
    }

    private static boolean matchesDomainFilter(String host, String domainFilter) {
        if (domainFilter == null || domainFilter.isBlank()) {
            return true;
        }
        if (host == null || host.isBlank()) {
            return false;
        }
        String clean = domainFilter.trim().toLowerCase(Locale.ROOT);
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.equals(clean) || lower.endsWith("." + clean);
    }

    private static String extractHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? null : host.toLowerCase(Locale.ROOT);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String cleanText(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String unescaped = HtmlUtils.htmlUnescape(input);
        String stripped = HTML_TAG_PATTERN.matcher(unescaped).replaceAll(" ");
        return MULTI_SPACE_PATTERN.matcher(stripped).replaceAll(" ").trim();
    }

    private static Instant parseInstantOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value.trim());
        } catch (Exception ex) {
            return null;
        }
    }

    private record LiveCandidate(
            String provider,
            double score,
            String title,
            String snippet,
            String url,
            Instant publishedAt
    ) {
    }

    private record ProviderBatch(String provider, List<LiveCandidate> items) {
    }

    private record CachedSuggestions(List<DistributedSearchContracts.SuggestItem> items, Instant expiresAt) {
    }

    public record LiveDiscoveryOutcome(
            List<DistributedSearchContracts.CandidateHitDto> hits,
            List<String> providers
    ) {
        public static LiveDiscoveryOutcome empty() {
            return new LiveDiscoveryOutcome(List.of(), List.of());
        }
    }
}
