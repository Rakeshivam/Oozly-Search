package com.oozly.core.ranking;

import com.oozly.core.model.IndexField;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Sublinear TF-IDF scorer with cosine-style field length normalization.
 */
public final class TfIdfScorer {

    public double scoreFieldTerm(int tf, int docLength, int totalDocs, int df, double fieldWeight) {
        if (tf <= 0 || totalDocs <= 0 || df <= 0 || fieldWeight <= 0.0) {
            return 0.0;
        }
        double sublinearTf = 1.0 + Math.log(tf);
        double idf = Math.log(1.0 + (double) totalDocs / (df + 1.0));
        double lengthNorm = 1.0 / Math.sqrt(Math.max(1, docLength));
        return fieldWeight * sublinearTf * idf * lengthNorm;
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
            int dl = fieldLengths.getOrDefault(field, 0);
            int df = corpus.docFreq(field, term);
            double weight = profile.parametersFor(field).weight();
            double s = scoreFieldTerm(tf, dl, corpus.totalDocuments(), df, weight);
            sum += s;
            details.add(new SearchExplanation.SignalContribution(
                    "tfIdf(" + field.fieldName() + ":" + term + ")",
                    s,
                    String.format(Locale.ROOT, "tf=%d, dl=%d, df=%d, N=%d, weight=%.2f",
                            tf, dl, df, corpus.totalDocuments(), weight)
            ));
        }
        return new SearchExplanation.SignalContribution(
                "term(" + term + ")", sum, "TF-IDF multi-field sum", details);
    }
}
