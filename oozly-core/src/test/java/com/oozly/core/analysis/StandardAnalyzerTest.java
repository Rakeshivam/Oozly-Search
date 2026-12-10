package com.oozly.core.analysis;

import com.oozly.core.model.IndexField;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StandardAnalyzerTest {

    @Test
    void shouldNormalizeUnicodeTokenizeFilterStopwordsAndPreservePositions() {
        StandardAnalyzer analyzer = StandardAnalyzer.defaultAnalyzer();

        // NFD "Cafe\u0301" -> NFC "Café", zero-width space stripped, stopwords "the" and "of" skipped preserving gaps.
        String input = "State of the\u200B art Cafe\u0301 indexing!";
        List<AnalyzedToken> tokens = analyzer.analyze(IndexField.BODY, input);

        assertThat(tokens).extracting(AnalyzedToken::term)
                .containsExactly("state", "art", "café", "index");
        assertThat(tokens).extracting(AnalyzedToken::position)
                .containsExactly(0, 3, 4, 5);
    }

    @Test
    void shouldAllowSwappingCustomStemmer() {
        StandardAnalyzer unstemmed = StandardAnalyzer.withoutStemming();
        List<AnalyzedToken> tokens = unstemmed.analyze("indexing runners quickly");

        assertThat(tokens).extracting(AnalyzedToken::term)
                .containsExactly("indexing", "runners", "quickly");
    }
}
