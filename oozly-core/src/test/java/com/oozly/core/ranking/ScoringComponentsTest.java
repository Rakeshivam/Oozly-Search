package com.oozly.core.ranking;

import com.oozly.core.model.IndexField;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class ScoringComponentsTest {

    @Test
    void shouldComputeTfIdfBm25AndBm25FIndependently() {
        GlobalCorpusStats corpus = new GlobalCorpusStats(
                100,
                Map.of(IndexField.TITLE, 4.0, IndexField.HEADINGS, 6.0, IndexField.BODY, 80.0),
                Map.of(
                        IndexField.TITLE, Map.of("crawler", 5),
                        IndexField.HEADINGS, Map.of("crawler", 8),
                        IndexField.BODY, Map.of("crawler", 20)
                ),
                Map.of("crawler", 22)
        );
        RankingProfile profile = RankingProfile.bm25fDefault();
        Map<IndexField, Integer> tfs = Map.of(IndexField.TITLE, 1, IndexField.HEADINGS, 1, IndexField.BODY, 2);
        Map<IndexField, Integer> lengths = Map.of(IndexField.TITLE, 4, IndexField.HEADINGS, 6, IndexField.BODY, 80);

        double tfidf = new TfIdfScorer().explainTermAcrossFields("crawler", tfs, lengths, corpus, profile).score();
        double bm25 = new BM25Scorer().explainTermAcrossFields("crawler", tfs, lengths, corpus, profile).score();
        double bm25f = new BM25FScorer().explainTerm("crawler", tfs, lengths, corpus, profile).score();

        assertThat(tfidf).isGreaterThan(0.0);
        assertThat(bm25).isGreaterThan(bm25f); // BM25F prevents triple saturation across fields
        assertThat(bm25f).isGreaterThan(0.0);
    }

    @Test
    void shouldFindMinimumSpanAndScorePhraseAndProximity() {
        OptionalInt span = PositionWindowFinder.findMinimumSpan(List.of(
                new int[]{1, 10, 25},
                new int[]{6, 11, 30},
                new int[]{13, 40}
        ));
        // Best window is [10, 11, 13] -> span = 13 - 10 + 1 = 4
        assertThat(span).isPresent().hasValue(4);

        PhraseAndProximityScorer scorer = new PhraseAndProximityScorer();
        RankingProfile profile = RankingProfile.bm25fWithPhraseAndProximity();

        double exactPhrase = scorer.evaluate(
                List.of("inverted", "index"),
                Map.of(IndexField.BODY, Map.of("inverted", new int[]{3}, "index", new int[]{4})),
                profile
        ).score();
        double nearProximity = scorer.evaluate(
                List.of("inverted", "index"),
                Map.of(IndexField.BODY, Map.of("inverted", new int[]{3}, "index", new int[]{6})),
                profile
        ).score();

        assertThat(exactPhrase).isGreaterThan(nearProximity);
        assertThat(nearProximity).isGreaterThan(0.0);
    }

    @Test
    void shouldScoreTitleAndHeadingMatches() {
        TitleAndHeadingMatchScorer scorer = new TitleAndHeadingMatchScorer();
        RankingProfile profile = RankingProfile.bm25fWithPhraseAndProximity();

        double titleAndHeading = scorer.evaluate(
                List.of("ssrf", "protection"),
                List.of("ssrf", "protection"),
                Map.of(
                        IndexField.TITLE, Map.of("ssrf", new int[]{0}, "protection", new int[]{1}),
                        IndexField.HEADINGS, Map.of("ssrf", new int[]{2})
                ),
                profile
        ).score();

        double bodyOnly = scorer.evaluate(
                List.of("ssrf", "protection"),
                List.of("ssrf", "protection"),
                Map.of(IndexField.BODY, Map.of("ssrf", new int[]{0}, "protection", new int[]{1})),
                profile
        ).score();

        assertThat(titleAndHeading).isGreaterThan(bodyOnly);
        assertThat(bodyOnly).isZero();
    }

    @Test
    void shouldDecayFreshnessByExactHalfLife() {
        FreshnessScorer scorer = new FreshnessScorer();
        RankingProfile profile = RankingProfile.fullComposite(); // halfLife=90d, weight=0.45
        Instant now = Instant.parse("2026-12-10T00:00:00Z");

        double brandNew = scorer.evaluate(now, now, profile).score();
        double oneHalfLife = scorer.evaluate(now.minus(Duration.ofDays(90)), now, profile).score();
        double missing = scorer.evaluate(null, now, profile).score();

        assertThat(brandNew).isCloseTo(0.45, within(1e-6));
        assertThat(oneHalfLife).isCloseTo(0.225, within(1e-6));
        assertThat(missing).isZero();
    }

    @Test
    void shouldComputeConvergentPageRankAndLinkAuthority() {
        PageRankAnalyzer analyzer = new PageRankAnalyzer();
        Set<String> nodes = Set.of("hub", "a", "b", "dangling");
        Map<String, List<String>> outlinks = Map.of(
                "a", List.of("hub", "hub"), // parallel duplicate edge must dedup
                "b", List.of("hub", "b"),   // self-loop ignored
                "hub", List.of("dangling")
        );

        PageRankAnalyzer.GraphAuthorityResult graph = analyzer.compute(nodes, outlinks, 0.85, 60, 1e-10);

        double sum = graph.pageRankScores().values().stream().mapToDouble(Double::doubleValue).sum();
        assertThat(sum).isCloseTo(1.0, within(1e-6));
        assertThat(graph.pageRankScores().get("hub")).isGreaterThan(graph.pageRankScores().get("a"));
        assertThat(graph.inDegrees().get("hub")).isEqualTo(2);

        LinkAuthorityScorer authScorer = new LinkAuthorityScorer();
        RankingProfile profile = RankingProfile.fullComposite();
        double hubAuth = authScorer.evaluate(4, graph.pageRankScores().get("hub"), 2, profile).score();
        double leafAuth = authScorer.evaluate(4, graph.pageRankScores().get("a"), 0, profile).score();
        assertThat(hubAuth).isGreaterThan(leafAuth);
    }
}
