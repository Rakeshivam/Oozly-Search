package com.oozly.core.eval;

import com.oozly.core.ranking.RankingProfile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class RelevanceEvaluationTest {

    @Test
    void shouldCalculatePrecisionRecallMrrAndNdcgAccurately() {
        List<String> ranked = List.of("d1", "d2", "d3", "d4");
        Map<String, Integer> qrels = Map.of("d1", 0, "d2", 3, "d3", 1, "d5", 2);

        // Top 4 has 2 relevant (d2, d3) out of 3 total relevant (d2, d3, d5)
        assertThat(EvaluationMetrics.precisionAtK(ranked, qrels, 4, 1)).isCloseTo(0.5, within(1e-6));
        assertThat(EvaluationMetrics.recallAtK(ranked, qrels, 4, 1)).isCloseTo(2.0 / 3.0, within(1e-6));
        // First relevant is d2 at rank 2 -> RR = 0.5
        assertThat(EvaluationMetrics.reciprocalRank(ranked, qrels, 1)).isCloseTo(0.5, within(1e-6));

        double ndcg = EvaluationMetrics.ndcgAtK(ranked, qrels, 4);
        assertThat(ndcg).isBetween(0.0, 1.0);
        // Ideal ordering [d2(3), d5(2), d3(1)] yields NDCG=1.0
        assertThat(EvaluationMetrics.ndcgAtK(List.of("d2", "d5", "d3"), qrels, 4))
                .isCloseTo(1.0, within(1e-6));
    }

    @Test
    void shouldCompareAllRankingProfilesOverManuallyJudgedDataset() throws IOException {
        RelevanceDataset dataset = RelevanceDataset.loadFromClasspath(
                "relevance/corpus.tsv",
                "relevance/links.tsv",
                "relevance/qrels.tsv",
                Instant.parse("2026-12-10T00:00:00Z")
        );

        assertThat(dataset.documents()).hasSize(20);
        assertThat(dataset.queries()).hasSize(8);

        List<RankingProfile> profiles = List.of(
                RankingProfile.tfIdfDefault(),
                RankingProfile.bm25Default(),
                RankingProfile.bm25fDefault(),
                RankingProfile.bm25fWithPhraseAndProximity(),
                RankingProfile.fullComposite()
        );

        List<RankingEvaluationRunner.ProfileEvaluationResult> results =
                new RankingEvaluationRunner().compareProfiles(dataset, profiles);

        assertThat(results).hasSize(5);
        for (RankingEvaluationRunner.ProfileEvaluationResult r : results) {
            assertThat(r.meanPrecisionAt10()).isBetween(0.0, 1.0);
            assertThat(r.meanRecallAt10()).isBetween(0.0, 1.0);
            assertThat(r.mrr()).isBetween(0.0, 1.0);
            assertThat(r.meanNdcgAt10()).isBetween(0.0, 1.0);
        }

        // Composite profile combining BM25F + phrase/proximity + title/heading + freshness + PageRank
        // should score high MRR and NDCG@10 on the judged benchmark queries.
        RankingEvaluationRunner.ProfileEvaluationResult composite = results.get(4);
        RankingEvaluationRunner.ProfileEvaluationResult tfidf = results.get(0);
        assertThat(composite.meanNdcgAt10()).isGreaterThanOrEqualTo(tfidf.meanNdcgAt10());
        assertThat(composite.mrr()).isGreaterThan(0.8);
    }
}
