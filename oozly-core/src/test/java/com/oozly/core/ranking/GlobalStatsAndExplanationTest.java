package com.oozly.core.ranking;

import com.oozly.core.index.InMemorySearchIndex;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.search.SearchHit;
import com.oozly.core.search.SearchResult;
import com.oozly.core.storage.engine.PersistentSearchEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class GlobalStatsAndExplanationTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldProduceIdenticalScoresAcrossDistributedShardsUsingGlobalCorpusStats() {
        Instant now = Instant.parse("2026-12-10T00:00:00Z");
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);

        SearchDocument d1 = new SearchDocument("d1", "Crawler Security", "SSRF Defense",
                "Validate DNS resolution and pin IP addresses before connecting",
                now.minusSeconds(86400), List.of(), 5);
        SearchDocument d2 = new SearchDocument("d2", "Search Core", "Inverted Index",
                "Postings lists store token positions for phrase queries",
                now.minusSeconds(172800), List.of(), 2);
        SearchDocument d3 = new SearchDocument("d3", "Network Proxy", "DNS Notes",
                "DNS caching reduces latency for outbound proxy requests",
                now.minusSeconds(259200), List.of(), 1);

        // Single combined corpus
        InMemorySearchIndex combined = new InMemorySearchIndex();
        combined.indexAll(List.of(d1, d2, d3));
        RankedSearchEngine singleEngine = new RankedSearchEngine(
                List.of(combined), combined.analyzer(), null, fixedClock);

        // Two isolated shards exchanging ShardCorpusStats -> merged GlobalCorpusStats
        InMemorySearchIndex shard0 = new InMemorySearchIndex();
        shard0.indexAll(List.of(d1, d2));
        InMemorySearchIndex shard1 = new InMemorySearchIndex();
        shard1.indexDocument(d3);

        Set<String> analyzedTerms = combined.analyzer().analyze("dns security").stream()
                .map(com.oozly.core.analysis.AnalyzedToken::term)
                .collect(java.util.stream.Collectors.toSet());
        GlobalCorpusStats globalStats = GlobalCorpusStats.merge(List.of(
                GlobalCorpusStats.collectShardStats(List.of(shard0), analyzedTerms),
                GlobalCorpusStats.collectShardStats(List.of(shard1), analyzedTerms)
        ));

        RankedSearchEngine shard0Engine = new RankedSearchEngine(List.of(shard0), shard0.analyzer(), null, fixedClock);
        RankedSearchEngine shard1Engine = new RankedSearchEngine(List.of(shard1), shard1.analyzer(), null, fixedClock);

        RankingProfile profile = RankingProfile.fullComposite();
        SearchResult expected = singleEngine.searchWithExplanations("dns security", 10, profile);
        SearchResult s0 = shard0Engine.search("dns security", 10, profile, true, globalStats);
        SearchResult s1 = shard1Engine.search("dns security", 10, profile, true, globalStats);

        SearchHit singleD1 = expected.hits().stream().filter(h -> h.docId().equals("d1")).findFirst().orElseThrow();
        SearchHit shardedD1 = s0.hits().stream().filter(h -> h.docId().equals("d1")).findFirst().orElseThrow();
        SearchHit singleD3 = expected.hits().stream().filter(h -> h.docId().equals("d3")).findFirst().orElseThrow();
        SearchHit shardedD3 = s1.hits().stream().filter(h -> h.docId().equals("d3")).findFirst().orElseThrow();

        assertThat(shardedD1.score()).isCloseTo(singleD1.score(), within(1e-9));
        assertThat(shardedD3.score()).isCloseTo(singleD3.score(), within(1e-9));
    }

    @Test
    void shouldReturnConsistentSearchExplanationsAndSupportPersistentHeadingsField() throws IOException {
        Instant now = Instant.parse("2026-12-10T00:00:00Z");
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);

        Path indexDir = tempDir.resolve("ranked-persistent");
        try (PersistentSearchEngine engine = PersistentSearchEngine.open(indexDir)) {
            engine.indexDocument(new SearchDocument(
                    "doc-headings",
                    "Oozly Storage",
                    "Immutable Segment Merging and Compaction",
                    "Segments are written once with checksums",
                    now.minusSeconds(3600),
                    List.of(),
                    4
            ));
            engine.commit();

            try (var lease = engine.acquireCommittedLease()) {
                // Verify headings field query parses and matches persistent stored norms
                assertThat(lease.search("headings:compaction", 5).hits())
                        .extracting(SearchHit::docId)
                        .containsExactly("doc-headings");
            }
        }

        // Verify SearchExplanation components sum exactly to SearchHit.score()
        InMemorySearchIndex idx = new InMemorySearchIndex();
        idx.indexDocument(new SearchDocument(
                "doc-1", "Immutable Index Segments", "Atomic Manifests",
                "Immutable index segments prevent partial reads during crash recovery",
                now, List.of(), 3));
        RankedSearchEngine ranked = new RankedSearchEngine(List.of(idx), idx.analyzer(), null, fixedClock);

        SearchResult result = ranked.searchWithExplanations("immutable segments", 5, RankingProfile.fullComposite());
        assertThat(result.hits()).hasSize(1);
        SearchHit hit = result.hits().get(0);
        SearchExplanation exp = hit.explanation();
        assertThat(exp).isNotNull();

        double componentSum = exp.components().stream()
                .mapToDouble(SearchExplanation.SignalContribution::score)
                .sum();
        assertThat(componentSum).isCloseTo(hit.score(), within(1e-9));
        assertThat(exp.totalScore()).isCloseTo(hit.score(), within(1e-9));
        assertThat(exp.toPrettyString()).contains("textRelevance(BM25F)", "phraseAndProximity", "freshness");
        assertThat(ranked.explain("immutable segments", "doc-1", RankingProfile.fullComposite()))
                .isPresent()
                .get()
                .extracting(SearchExplanation::totalScore)
                .isEqualTo(hit.score());
    }
}
