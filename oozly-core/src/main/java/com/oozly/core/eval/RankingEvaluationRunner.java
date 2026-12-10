package com.oozly.core.eval;

import com.oozly.core.index.InMemorySearchIndex;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.ranking.PageRankAnalyzer;
import com.oozly.core.ranking.RankedSearchEngine;
import com.oozly.core.ranking.RankingProfile;
import com.oozly.core.search.SearchHit;
import com.oozly.core.search.SearchResult;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Evaluates and compares multiple RankingProfile configurations over a RelevanceDataset
 * using Precision@10, Recall@10, MRR, and NDCG@10.
 */
public final class RankingEvaluationRunner {

    private static final int EVAL_CUTOFF = 10;
    private static final int BINARY_RELEVANCE_THRESHOLD = 1;

    public List<ProfileEvaluationResult> compareProfiles(
            RelevanceDataset dataset,
            List<RankingProfile> profiles
    ) {
        InMemorySearchIndex index = new InMemorySearchIndex();
        index.indexAll(dataset.documents());

        Set<String> allDocIds = new LinkedHashSet<>();
        for (SearchDocument doc : dataset.documents()) {
            allDocIds.add(doc.docId());
        }
        PageRankAnalyzer.GraphAuthorityResult authority = new PageRankAnalyzer()
                .compute(allDocIds, dataset.linkGraph(), 0.85, 50, 1e-9);

        Clock fixedClock = Clock.fixed(dataset.evaluationReferenceTime(), ZoneOffset.UTC);
        RankedSearchEngine engine = new RankedSearchEngine(List.of(index), index.analyzer(), authority, fixedClock);

        List<ProfileEvaluationResult> results = new ArrayList<>();
        for (RankingProfile profile : profiles) {
            results.add(evaluateSingleProfile(engine, dataset.queries(), profile));
        }
        return results;
    }

    private static ProfileEvaluationResult evaluateSingleProfile(
            RankedSearchEngine engine,
            List<JudgedQuery> queries,
            RankingProfile profile
    ) {
        if (queries.isEmpty()) {
            return new ProfileEvaluationResult(profile.name(), 0, 0.0, 0.0, 0.0, 0.0, 0L);
        }

        double sumP10 = 0.0;
        double sumR10 = 0.0;
        double sumRr = 0.0;
        double sumNdcg10 = 0.0;
        long totalLatencyNanos = 0L;

        for (JudgedQuery q : queries) {
            SearchResult res = engine.search(q.queryText(), EVAL_CUTOFF, profile);
            totalLatencyNanos += res.tookNanos();
            List<String> rankedIds = res.hits().stream().map(SearchHit::docId).toList();

            sumP10 += EvaluationMetrics.precisionAtK(rankedIds, q.gradedJudgments(), EVAL_CUTOFF, BINARY_RELEVANCE_THRESHOLD);
            sumR10 += EvaluationMetrics.recallAtK(rankedIds, q.gradedJudgments(), EVAL_CUTOFF, BINARY_RELEVANCE_THRESHOLD);
            sumRr += EvaluationMetrics.reciprocalRank(rankedIds, q.gradedJudgments(), BINARY_RELEVANCE_THRESHOLD);
            sumNdcg10 += EvaluationMetrics.ndcgAtK(rankedIds, q.gradedJudgments(), EVAL_CUTOFF);
        }

        int n = queries.size();
        return new ProfileEvaluationResult(
                profile.name(),
                n,
                sumP10 / n,
                sumR10 / n,
                sumRr / n,
                sumNdcg10 / n,
                totalLatencyNanos / n
        );
    }

    public static String formatComparisonTable(List<ProfileEvaluationResult> results) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT,
                "%-25s | %8s | %8s | %8s | %8s | %10s%n",
                "Profile", "P@10", "R@10", "MRR", "NDCG@10", "AvgLat(ms)"));
        sb.append("-".repeat(80)).append('\n');
        for (ProfileEvaluationResult r : results) {
            sb.append(String.format(Locale.ROOT,
                    "%-25s | %8.4f | %8.4f | %8.4f | %8.4f | %10.3f%n",
                    r.profileName(),
                    r.meanPrecisionAt10(),
                    r.meanRecallAt10(),
                    r.mrr(),
                    r.meanNdcgAt10(),
                    r.avgQueryLatencyNanos() / 1_000_000.0));
        }
        return sb.toString();
    }

    public static void main(String[] args) throws IOException {
        RelevanceDataset dataset = RelevanceDataset.loadFromClasspath(
                "relevance/corpus.tsv",
                "relevance/links.tsv",
                "relevance/qrels.tsv",
                Instant.parse("2026-12-10T00:00:00Z")
        );
        List<RankingProfile> profiles = List.of(
                RankingProfile.tfIdfDefault(),
                RankingProfile.bm25Default(),
                RankingProfile.bm25fDefault(),
                RankingProfile.bm25fWithPhraseAndProximity(),
                RankingProfile.fullComposite()
        );
        List<ProfileEvaluationResult> results = new RankingEvaluationRunner().compareProfiles(dataset, profiles);
        System.out.println(formatComparisonTable(results));
    }

    public record ProfileEvaluationResult(
            String profileName,
            int queryCount,
            double meanPrecisionAt10,
            double meanRecallAt10,
            double mrr,
            double meanNdcgAt10,
            long avgQueryLatencyNanos
    ) {
    }
}
