package com.oozly.core.ranking;

import com.oozly.core.model.IndexField;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Field-aware BM25F scorer (Robertson/Zaragoza): normalizes and weights term frequencies across
 * fields first into a combined pseudo-TF, then applies one non-linear BM25 saturation step.
 */
public final class BM25FScorer {

    public SearchExplanation.SignalContribution explainTerm(
            String term,
            Map<IndexField, Integer> fieldTfs,
            Map<IndexField, Integer> fieldLengths,
            GlobalCorpusStats corpus,
            RankingProfile profile
    ) {
        int dfAny = corpus.anyFieldDocFreq(term);
        int totalDocs = corpus.totalDocuments();
        if (dfAny <= 0 || totalDocs <= 0) {
            return new SearchExplanation.SignalContribution("bm25f(" + term + ")", 0.0, "term absent in corpus");
        }

        double pseudoTf = 0.0;
        List<SearchExplanation.SignalContribution> fieldDetails = new ArrayList<>();
        for (IndexField field : IndexField.values()) {
            int tf = fieldTfs.getOrDefault(field, 0);
            if (tf <= 0) {
                continue;
            }
            RankingProfile.FieldParameters fp = profile.parametersFor(field);
            int dl = fieldLengths.getOrDefault(field, 0);
            double avgDl = corpus.averageFieldLength(field);
            double safeAvg = avgDl > 0.0 ? avgDl : 1.0;
            double bNorm = 1.0 - fp.b() + fp.b() * (dl / safeAvg);
            double weightedNormTf = fp.weight() * (tf / Math.max(0.01, bNorm));
            pseudoTf += weightedNormTf;

            fieldDetails.add(new SearchExplanation.SignalContribution(
                    field.fieldName(),
                    weightedNormTf,
                    String.format(Locale.ROOT, "tf=%d, dl=%d, avgdl=%.2f, weight=%.2f, b=%.2f -> pseudoTf=%.4f",
                            tf, dl, avgDl, fp.weight(), fp.b(), weightedNormTf)
            ));
        }

        if (pseudoTf <= 0.0) {
            return new SearchExplanation.SignalContribution("bm25f(" + term + ")", 0.0, "zero pseudo-tf");
        }

        double idf = Math.log(1.0 + (totalDocs - dfAny + 0.5) / (dfAny + 0.5));
        double k1 = profile.k1();
        double saturated = (pseudoTf * (k1 + 1.0)) / (pseudoTf + k1);
        double score = idf * saturated;

        return new SearchExplanation.SignalContribution(
                "bm25f(" + term + ")",
                score,
                String.format(Locale.ROOT, "N=%d, dfAny=%d, idf=%.4f, pseudoTf=%.4f, k1=%.2f",
                        totalDocs, dfAny, idf, pseudoTf, k1),
                fieldDetails
        );
    }
}
