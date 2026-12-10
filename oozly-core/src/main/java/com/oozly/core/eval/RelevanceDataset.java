package com.oozly.core.eval;

import com.oozly.core.model.SearchDocument;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads manually judged relevance corpus, link graph, and query judgments from classpath TSV fixtures.
 */
public record RelevanceDataset(
        List<SearchDocument> documents,
        Map<String, List<String>> linkGraph,
        List<JudgedQuery> queries,
        Instant evaluationReferenceTime
) {

    public static RelevanceDataset loadFromClasspath(
            String corpusResource,
            String linksResource,
            String qrelsResource,
            Instant referenceTime
    ) throws IOException {
        Map<String, List<String>> links = readLinks(linksResource);
        Map<String, Integer> inboundCounts = new HashMap<>();
        for (List<String> targets : links.values()) {
            for (String target : targets) {
                inboundCounts.merge(target, 1, Integer::sum);
            }
        }
        List<SearchDocument> docs = readCorpus(corpusResource, links, inboundCounts);
        List<JudgedQuery> queries = readQrels(qrelsResource);
        return new RelevanceDataset(docs, links, queries, referenceTime);
    }

    private static List<SearchDocument> readCorpus(
            String resource,
            Map<String, List<String>> links,
            Map<String, Integer> inboundCounts
    ) throws IOException {
        List<SearchDocument> docs = new ArrayList<>();
        for (String line : readNonCommentLines(resource)) {
            String[] parts = line.split("\\t", 6);
            if (parts.length < 6) {
                throw new IllegalArgumentException("Malformed corpus row: " + line);
            }
            String docId = parts[0].trim();
            String pubRaw = parts[1].trim();
            int explicitInLinks = Integer.parseInt(parts[2].trim());
            String title = parts[3].trim();
            String headings = parts[4].trim();
            String body = parts[5].trim();
            Instant publishedAt = pubRaw.isEmpty() || "-".equals(pubRaw) ? null : Instant.parse(pubRaw);
            int totalInbound = Math.max(explicitInLinks, inboundCounts.getOrDefault(docId, 0));
            docs.add(new SearchDocument(
                    docId, title, headings, body, publishedAt, links.getOrDefault(docId, List.of()), totalInbound));
        }
        return docs;
    }

    private static Map<String, List<String>> readLinks(String resource) throws IOException {
        Map<String, List<String>> graph = new LinkedHashMap<>();
        for (String line : readNonCommentLines(resource)) {
            String[] parts = line.split("\\t", 2);
            if (parts.length < 2) {
                continue;
            }
            String src = parts[0].trim();
            String dst = parts[1].trim();
            graph.computeIfAbsent(src, ignored -> new ArrayList<>()).add(dst);
        }
        return graph;
    }

    private static List<JudgedQuery> readQrels(String resource) throws IOException {
        Map<String, String> queryTexts = new LinkedHashMap<>();
        Map<String, Map<String, Integer>> judgments = new LinkedHashMap<>();

        for (String line : readNonCommentLines(resource)) {
            String[] parts = line.split("\\t", 4);
            if (parts.length < 4) {
                throw new IllegalArgumentException("Malformed qrels row: " + line);
            }
            String qId = parts[0].trim();
            String queryText = parts[1].trim();
            String docId = parts[2].trim();
            int grade = Integer.parseInt(parts[3].trim());
            queryTexts.putIfAbsent(qId, queryText);
            judgments.computeIfAbsent(qId, ignored -> new LinkedHashMap<>()).put(docId, grade);
        }

        List<JudgedQuery> queries = new ArrayList<>();
        for (Map.Entry<String, String> entry : queryTexts.entrySet()) {
            queries.add(new JudgedQuery(
                    entry.getKey(),
                    entry.getValue(),
                    judgments.getOrDefault(entry.getKey(), Map.of())
            ));
        }
        return queries;
    }

    private static List<String> readNonCommentLines(String resource) throws IOException {
        try (InputStream in = RelevanceDataset.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("Classpath resource not found: " + resource);
            }
            List<String> lines = new ArrayList<>();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                        lines.add(line);
                    }
                }
            }
            return lines;
        }
    }
}
