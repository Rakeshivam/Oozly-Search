package com.oozly.core.analysis;

import com.oozly.core.model.IndexField;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Standard analysis pipeline: Unicode NFC normalization -> tokenization -> lowercasing ->
 * stopword filtering -> stemming. Preserves original token positions across filtered stopwords
 * so phrase queries enforce accurate adjacency gaps.
 */
public final class StandardAnalyzer implements TextAnalyzer {

    private final Tokenizer tokenizer;
    private final StopwordFilter stopwordFilter;
    private final Stemmer stemmer;

    public StandardAnalyzer(Tokenizer tokenizer, StopwordFilter stopwordFilter, Stemmer stemmer) {
        this.tokenizer = Objects.requireNonNull(tokenizer, "tokenizer must not be null");
        this.stopwordFilter = Objects.requireNonNull(stopwordFilter, "stopwordFilter must not be null");
        this.stemmer = Objects.requireNonNull(stemmer, "stemmer must not be null");
    }

    public static StandardAnalyzer defaultAnalyzer() {
        return new StandardAnalyzer(
                new StandardTokenizer(),
                StopwordFilter.defaultEnglish(),
                new BasicEnglishStemmer()
        );
    }

    public static StandardAnalyzer withoutStemming() {
        return new StandardAnalyzer(
                new StandardTokenizer(),
                StopwordFilter.defaultEnglish(),
                Stemmer.identity()
        );
    }

    @Override
    public List<AnalyzedToken> analyze(IndexField field, String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        String normalized = UnicodeNormalizer.normalize(text);
        List<AnalyzedToken> rawTokens = tokenizer.tokenize(normalized);
        if (rawTokens.isEmpty()) {
            return List.of();
        }

        List<AnalyzedToken> result = new ArrayList<>(rawTokens.size());
        for (AnalyzedToken raw : rawTokens) {
            String lower = raw.term().toLowerCase(Locale.ROOT);
            if (stopwordFilter.isStopword(lower)) {
                continue;
            }
            String stemmed = stemmer.stem(lower);
            if (!stemmed.isEmpty()) {
                result.add(new AnalyzedToken(stemmed, raw.position(), raw.startOffset(), raw.endOffset()));
            }
        }
        return result;
    }
}
