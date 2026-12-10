package com.oozly.core.ranking;

import java.util.Locale;

/**
 * Combines normalized PageRank lift and inbound link count into an explainable authority prior.
 */
public final class LinkAuthorityScorer {

    public SearchExplanation.SignalContribution evaluate(
            int totalCorpusDocs,
            double pageRankScore,
            int inboundLinks,
            RankingProfile profile
    ) {
        if (profile.pageRankWeight() <= 0.0 && profile.inDegreeWeight() <= 0.0) {
            return new SearchExplanation.SignalContribution("linkAuthority", 0.0, "disabled in profile");
        }

        double prComponent = 0.0;
        if (profile.pageRankWeight() > 0.0 && totalCorpusDocs > 0 && pageRankScore > 0.0) {
            // Normalize PageRank relative to uniform 1/N baseline using log1p(pageRank * N) for smooth scaling.
            prComponent = profile.pageRankWeight() * Math.log1p(pageRankScore * totalCorpusDocs);
        }

        double inDegreeComponent = 0.0;
        if (profile.inDegreeWeight() > 0.0 && inboundLinks > 0) {
            inDegreeComponent = profile.inDegreeWeight() * Math.log1p(inboundLinks);
        }

        double total = prComponent + inDegreeComponent;
        return new SearchExplanation.SignalContribution(
                "linkAuthority",
                total,
                String.format(Locale.ROOT, "pageRank=%.6f (contrib=%.4f), inDegree=%d (contrib=%.4f)",
                        pageRankScore, prComponent, inboundLinks, inDegreeComponent)
        );
    }
}
