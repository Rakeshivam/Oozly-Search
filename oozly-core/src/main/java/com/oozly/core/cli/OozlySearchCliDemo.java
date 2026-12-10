package com.oozly.core.cli;

import com.oozly.core.index.InMemorySearchIndex;
import com.oozly.core.model.IndexField;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.search.QueryExecutor;
import com.oozly.core.search.SearchHit;
import com.oozly.core.search.SearchResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Standalone CLI demo indexing sample Oozly Search documents and executing term, phrase, and Boolean queries.
 */
public final class OozlySearchCliDemo {

    private final InMemorySearchIndex index;
    private final QueryExecutor executor;

    public OozlySearchCliDemo() {
        this.index = new InMemorySearchIndex();
        this.index.indexAll(sampleDocuments());
        this.index.trimToSize();
        this.executor = new QueryExecutor(this.index);
    }

    public static List<SearchDocument> sampleDocuments() {
        return List.of(
                new SearchDocument(
                        "oozly-1",
                        "Oozly Search Inverted Index Architecture",
                        "Oozly Search builds an inverted index from scratch in Java 21 using sorted term dictionaries and positional postings lists."
                ),
                new SearchDocument(
                        "oozly-2",
                        "Distributed Web Crawler Design",
                        "Our crawler enforces robots compliance, SSRF protection, DNS pinning, and domain politeness before publishing fetched pages."
                ),
                new SearchDocument(
                        "oozly-3",
                        "Okapi BM25 Ranked Retrieval",
                        "BM25 combines term frequency saturation and document length normalization across title and body fields for ranked search retrieval."
                ),
                new SearchDocument(
                        "oozly-4",
                        "Phrase Queries with Positional Postings",
                        "Positional postings record token offsets so phrase queries verify exact adjacency without consulting external search clusters."
                ),
                new SearchDocument(
                        "oozly-5",
                        "Document Processing and SimHash Fingerprinting",
                        "HTML normalization removes navigation boilerplate while preserving headings, main body text, and near-duplicate SimHash fingerprints."
                )
        );
    }

    public void runDemo(PrintStream out) {
        out.println("=== Oozly Search Local Engine Demo ===");
        out.printf(
                "Indexed %d documents | titleVocab=%d | bodyVocab=%d | avgTitleLen=%.2f | avgBodyLen=%.2f%n%n",
                index.liveDocCount(),
                index.fieldIndex(IndexField.TITLE).termDictionary().vocabularySize(),
                index.fieldIndex(IndexField.BODY).termDictionary().vocabularySize(),
                index.fieldIndex(IndexField.TITLE).lengthStats().averageLength(),
                index.fieldIndex(IndexField.BODY).lengthStats().averageLength()
        );

        List<String> demoQueries = List.of(
                "crawler",
                "\"inverted index\"",
                "title:bm25 OR (postings AND positional)",
                "search NOT crawler"
        );

        for (String query : demoQueries) {
            printResults(query, executor.search(query, 5), out);
        }
    }

    public void runInteractive(BufferedReader in, PrintStream out) throws IOException {
        out.println("Enter a query (examples: crawler, \"inverted index\", title:bm25 AND retrieval, or 'exit'):");
        String line;
        while ((line = in.readLine()) != null) {
            String trimmed = line.trim();
            if ("exit".equalsIgnoreCase(trimmed) || "quit".equalsIgnoreCase(trimmed)) {
                break;
            }
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                printResults(trimmed, executor.search(trimmed, 5), out);
            } catch (Exception ex) {
                out.println("Query error: " + ex.getMessage());
            }
        }
    }

    private static void printResults(String query, SearchResult result, PrintStream out) {
        out.printf("Query: [%s] -> %d hit(s) in %.3f ms%n",
                query, result.totalHits(), result.tookNanos() / 1_000_000.0);
        for (int i = 0; i < result.hits().size(); i++) {
            SearchHit hit = result.hits().get(i);
            out.printf("  %d. [%s] score=%.4f | %s%n     %s%n",
                    i + 1, hit.docId(), hit.score(), hit.title(), hit.snippet());
        }
        out.println();
    }

    public static void main(String[] args) throws IOException {
        OozlySearchCliDemo demo = new OozlySearchCliDemo();
        demo.runDemo(System.out);
        for (String arg : args) {
            if ("--interactive".equals(arg)) {
                demo.runInteractive(
                        new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)),
                        System.out
                );
            }
        }
    }
}
