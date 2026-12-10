package com.oozly.core.ranking;

import com.oozly.core.model.IndexField;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Evaluates structural title and heading match signals (query term coverage and exact title phrase).
 */
public final class TitleAndHeadingMatchScorer {

    public SearchExplanation.SignalContribution evaluate(
            List<String> uniqueQueryTerms,
            List<String> orderedQueryTerms,
            Map<IndexField, Map<String, int[]>> fieldTermPositions,
            RankingProfile profile
    ) {
        if (uniqueQueryTerms == null || uniqueQueryTerms.isEmpty()) {
            return new SearchExplanation.SignalContribution("titleAndHeadingMatch", 0.0, "no query terms");
        }

        Map<String, int[]> titleMap = fieldTermPositions.getOrDefault(IndexField.TITLE, Map.of());
        Map<String, int[]> headingsMap = fieldTermPositions.getOrDefault(IndexField.HEADINGS, Map.of());

        int titleMatches = 0;
        int headingMatches = 0;
        for (String term : uniqueQueryTerms) {
            if (titleMap.containsKey(term)) {
                titleMatches++;
            }
            if (headingsMap.containsKey(term)) {
                headingMatches++;
            }
        }

        double titleCoverage = (double) titleMatches / uniqueQueryTerms.size();
        double headingCoverage = (double) headingMatches / uniqueQueryTerms.size();

        double titleScore = profile.titleCoverageWeight() * titleCoverage;
        double headingScore = profile.headingCoverageWeight() * headingCoverage;
        double titlePhraseBonus = 0.0;

        if (profile.titleExactPhraseBonus() > 0.0 && orderedQueryTerms.size() >= 2 && titleMatches == uniqueQueryTerms.size()) {
            List<int[]> orderedTitlePos = new ArrayList<>(orderedQueryTerms.size());
            boolean present = true;
            for (String term : orderedQueryTerms) {
                int[] pos = titleMap.get(term);
                if (pos == null) {
                    present = false;
                    break;
                }
                orderedTitlePos.add(pos);
            }
            if (present && PhraseAndProximityScorer.countAdjacentPhraseMatches(orderedTitlePos) > 0) {
                titlePhraseBonus = profile.titleExactPhraseBonus();
            }
        }

        double total = titleScore + headingScore + titlePhraseBonus;
        List<SearchExplanation.SignalContribution> details = List.of(
                new SearchExplanation.SignalContribution(
                        "titleMatch", titleScore + titlePhraseBonus,
                        String.format(Locale.ROOT, "coverage=%.2f (%d/%d), exactPhraseBonus=%.2f",
                                titleCoverage, titleMatches, uniqueQueryTerms.size(), titlePhraseBonus)),
                new SearchExplanation.SignalContribution(
                        "headingMatch", headingScore,
                        String.format(Locale.ROOT, "coverage=%.2f (%d/%d)",
                                headingCoverage, headingMatches, uniqueQueryTerms.size()))
        );
        return new SearchExplanation.SignalContribution(
                "titleAndHeadingMatch", total, "structural title and heading term coverage", details);
    }
}
