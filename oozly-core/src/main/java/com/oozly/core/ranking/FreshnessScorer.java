package com.oozly.core.ranking;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * Exponential time-decay freshness scorer parameterized by half-life and weight.
 */
public final class FreshnessScorer {

    private static final double LN_2 = Math.log(2.0);

    public SearchExplanation.SignalContribution evaluate(
            Instant publishedAt,
            Instant referenceNow,
            RankingProfile profile
    ) {
        if (profile.freshnessWeight() <= 0.0) {
            return new SearchExplanation.SignalContribution("freshness", 0.0, "disabled in profile");
        }
        if (publishedAt == null || referenceNow == null) {
            return new SearchExplanation.SignalContribution(
                    "freshness",
                    profile.missingPublishedAtScore(),
                    "missing publication timestamp; using neutral baseline"
            );
        }

        Duration age = Duration.between(publishedAt, referenceNow);
        double ageDays = Math.max(0.0, age.toMillis() / 86_400_000.0);
        double halfLifeDays = Math.max(1.0, profile.freshnessHalfLife().toMillis() / 86_400_000.0);
        double decay = Math.exp(-LN_2 * (ageDays / halfLifeDays));
        double score = profile.freshnessWeight() * decay;

        return new SearchExplanation.SignalContribution(
                "freshness",
                score,
                String.format(Locale.ROOT, "ageDays=%.1f, halfLifeDays=%.1f, decay=%.4f, weight=%.2f",
                        ageDays, halfLifeDays, decay, profile.freshnessWeight())
        );
    }
}
