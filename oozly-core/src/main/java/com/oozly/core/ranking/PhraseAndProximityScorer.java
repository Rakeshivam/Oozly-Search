package com.oozly.core.ranking;

import com.oozly.core.model.IndexField;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;

/**
 * Evaluates contiguous phrase matches and minimum-span proximity closeness across fields.
 */
public final class PhraseAndProximityScorer {

    public SearchExplanation.SignalContribution evaluate(
            List<String> orderedQueryTerms,
            Map<IndexField, Map<String, int[]>> fieldTermPositions,
            RankingProfile profile
    ) {
        if (orderedQueryTerms == null || orderedQueryTerms.size() < 2) {
            return new SearchExplanation.SignalContribution("phraseAndProximity", 0.0, "requires >= 2 terms");
        }
        if (profile.phraseWeight() <= 0.0 && profile.proximityWeight() <= 0.0) {
            return new SearchExplanation.SignalContribution("phraseAndProximity", 0.0, "disabled in profile");
        }

        double bestPhraseScore = 0.0;
        String phraseDesc = "no exact ordered phrase match";
        double bestProxScore = 0.0;
        String proxDesc = "terms did not co-occur within window";

        int termCount = orderedQueryTerms.size();

        for (IndexField field : IndexField.values()) {
            Map<String, int[]> termPosMap = fieldTermPositions.getOrDefault(field, Map.of());
            List<int[]> orderedArrays = new ArrayList<>(termCount);
            boolean allPresent = true;
            for (String term : orderedQueryTerms) {
                int[] pos = termPosMap.get(term);
                if (pos == null || pos.length == 0) {
                    allPresent = false;
                    break;
                }
                orderedArrays.add(pos);
            }
            if (!allPresent) {
                continue;
            }

            if (profile.phraseWeight() > 0.0) {
                int exactMatches = countAdjacentPhraseMatches(orderedArrays);
                if (exactMatches > 0) {
                    double fieldScale = Math.min(1.5, profile.parametersFor(field).weight());
                    double candidate = profile.phraseWeight() * fieldScale * Math.log(1.0 + exactMatches);
                    if (candidate > bestPhraseScore) {
                        bestPhraseScore = candidate;
                        phraseDesc = String.format(Locale.ROOT, "%d exact match(es) in %s", exactMatches, field.fieldName());
                    }
                }
            }

            if (profile.proximityWeight() > 0.0) {
                OptionalInt minSpanOpt = PositionWindowFinder.findMinimumSpan(orderedArrays);
                if (minSpanOpt.isPresent()) {
                    int minSpan = minSpanOpt.getAsInt();
                    int extraGap = Math.max(0, minSpan - termCount);
                    if (minSpan <= profile.maxProximityWindow()) {
                        double decay = 1.0 / (1.0 + extraGap);
                        double candidate = profile.proximityWeight() * decay;
                        if (candidate > bestProxScore) {
                            bestProxScore = candidate;
                            proxDesc = String.format(Locale.ROOT,
                                    "minSpan=%d across %d terms in %s (extraGap=%d)",
                                    minSpan, termCount, field.fieldName(), extraGap);
                        }
                    }
                }
            }
        }

        double total = bestPhraseScore + bestProxScore;
        List<SearchExplanation.SignalContribution> details = List.of(
                new SearchExplanation.SignalContribution("phraseMatch", bestPhraseScore, phraseDesc),
                new SearchExplanation.SignalContribution("proximity", bestProxScore, proxDesc)
        );
        return new SearchExplanation.SignalContribution(
                "phraseAndProximity", total, "best positional phrase and proximity match across fields", details);
    }

    public static int countAdjacentPhraseMatches(List<int[]> orderedArrays) {
        if (orderedArrays.size() < 2) {
            return 0;
        }
        int m = orderedArrays.size();
        int[] indices = new int[m];
        int[] first = orderedArrays.get(0);
        int matches = 0;

        for (int p0 : first) {
            boolean allMatched = true;
            for (int k = 1; k < m; k++) {
                int target = p0 + k;
                int[] arr = orderedArrays.get(k);
                int idx = indices[k];
                while (idx < arr.length && arr[idx] < target) {
                    idx++;
                }
                indices[k] = idx;
                if (idx >= arr.length) {
                    return matches;
                }
                if (arr[idx] != target) {
                    allMatched = false;
                    break;
                }
            }
            if (allMatched) {
                matches++;
            }
        }
        return matches;
    }
}
