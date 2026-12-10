package com.oozly.core.ranking;

import com.oozly.core.model.IndexField;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Field-independent Okapi BM25 scorer aggregated across fields using RankingProfile weights.
 */
public final class BM25Scorer {

    public double idf(int totalDocs, int df) {
        if (totalDocs <= 0 || df <= 0) {
            return 0.0;
        }
        return Math.log(1.0 + (totalDocs - df + 0.5) / (df + 0.5));
    }

    public double scoreFieldTerm(
            int tf,
            int docLength,
            double avgDocLength,
            int totalDocs,
            int df,
            double k1,
            double b,
            double fieldWeight
    ) {
        if (tf <= 0 || totalDocs <= 0 || df <= 0 || fieldWeight <= 0.0) {
            return 0.0;
        }
        double idfVal = idf(totalDocs, df);
        double safeAvg = avgDocLength > 0.0 ? avgDocLength : 1.0;
        double norm = 1.0 - b + b * (docLength / safeAvg);
        double denom = tf + k1 * norm;
        if (denom <= 0.0) {
            return 0.0;
        }
        return fieldWeight * idfVal * ((tf * (k1 + 1.0)) / denom);
    }

    public SearchExplanation.SignalContribution explainTermAcrossFields(
            String term,
            Map<IndexField, Integer> fieldTfs,
            Map<IndexField, Integer> fieldLengths,
            GlobalCorpusStats corpus,
            RankingProfile profile
    ) {
        double sum = 0.0;
        List<SearchExplanation.SignalContribution> details = new ArrayList<>();
        for (IndexField field : IndexField.values()) {
            int tf = fieldTfs.getOrDefault(field, 0);
            if (tf <= 0) {
                continue;
            }
            RankingProfile.FieldParameters fp = profile.parametersFor(field);
            int dl = fieldLengths.getOrDefault(field, 0);
            double avgDl = corpus.averageFieldLength(field);
            int df = corpus.docFreq(field, term);
            double s = scoreFieldTerm(tf, dl, avgDl, corpus.totalDocuments(), df, profile.k1(), fp.b(), fp.weight());
            sum += s;
            details.add(new SearchExplanation.SignalContribution(
                    "bm25(" + field.fieldName() + ":" + term + ")",
                    s,
                    String.format(Locale.ROOT, "tf=%d, dl=%d, avgdl=%.2f, df=%d, k1=%.2f, b=%.2f, weight=%.2f",
                            tf, dl, avgDl, df, profile.k1(), fp.b(), fp.weight())
            ));
        }
        return new SearchExplanation.SignalContribution(
                "term(" + term + ")", sum, "BM25 per-field sum", details);
    }
}
