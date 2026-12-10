package com.oozly.core.ranking;

import com.oozly.core.model.IndexField;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Explicit, immutable ranking configuration containing all weights and hyperparameters.
 * Avoids hidden hardcoded constants inside scoring components.
 */
public record RankingProfile(
        String name,
        TextModel textModel,
        double k1,
        Map<IndexField, FieldParameters> fieldParameters,
        double phraseWeight,
        double proximityWeight,
        int maxProximityWindow,
        double titleCoverageWeight,
        double headingCoverageWeight,
        double titleExactPhraseBonus,
        double freshnessWeight,
        Duration freshnessHalfLife,
        double missingPublishedAtScore,
        double pageRankWeight,
        double inDegreeWeight
) {

    public RankingProfile {
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(textModel, "textModel must not be null");
        if (k1 < 0.0) {
            throw new IllegalArgumentException("k1 must be >= 0");
        }
        fieldParameters = fieldParameters == null ? Map.of() : Map.copyOf(fieldParameters);
        if (maxProximityWindow < 2) {
            throw new IllegalArgumentException("maxProximityWindow must be >= 2");
        }
        freshnessHalfLife = freshnessHalfLife == null ? Duration.ofDays(30) : freshnessHalfLife;
    }

    public FieldParameters parametersFor(IndexField field) {
        return fieldParameters.getOrDefault(field, new FieldParameters(field.defaultBoost(), 0.75));
    }

    public static Map<IndexField, FieldParameters> defaultFieldParameters() {
        Map<IndexField, FieldParameters> map = new EnumMap<>(IndexField.class);
        map.put(IndexField.TITLE, new FieldParameters(2.5, 0.40));
        map.put(IndexField.HEADINGS, new FieldParameters(1.75, 0.50));
        map.put(IndexField.BODY, new FieldParameters(1.0, 0.75));
        return map;
    }

    public static RankingProfile tfIdfDefault() {
        return new RankingProfile(
                "TF_IDF",
                TextModel.TF_IDF,
                1.2,
                defaultFieldParameters(),
                0.0, 0.0, 12,
                0.0, 0.0, 0.0,
                0.0, Duration.ofDays(30), 0.0,
                0.0, 0.0
        );
    }

    public static RankingProfile bm25Default() {
        return new RankingProfile(
                "BM25",
                TextModel.BM25,
                1.2,
                defaultFieldParameters(),
                0.0, 0.0, 12,
                0.0, 0.0, 0.0,
                0.0, Duration.ofDays(30), 0.0,
                0.0, 0.0
        );
    }

    public static RankingProfile bm25fDefault() {
        return new RankingProfile(
                "BM25F",
                TextModel.BM25F,
                1.2,
                defaultFieldParameters(),
                0.0, 0.0, 12,
                0.0, 0.0, 0.0,
                0.0, Duration.ofDays(30), 0.0,
                0.0, 0.0
        );
    }

    public static RankingProfile bm25fWithPhraseAndProximity() {
        return new RankingProfile(
                "BM25F_PHRASE_PROXIMITY",
                TextModel.BM25F,
                1.2,
                defaultFieldParameters(),
                1.20, 0.80, 12,
                0.60, 0.35, 1.00,
                0.0, Duration.ofDays(30), 0.0,
                0.0, 0.0
        );
    }

    public static RankingProfile fullComposite() {
        return new RankingProfile(
                "FULL_COMPOSITE",
                TextModel.BM25F,
                1.2,
                defaultFieldParameters(),
                1.20, 0.80, 12,
                0.60, 0.35, 1.00,
                0.45, Duration.ofDays(90), 0.0,
                0.55, 0.25
        );
    }

    public enum TextModel {
        TF_IDF,
        BM25,
        BM25F
    }

    public record FieldParameters(double weight, double b) {
        public FieldParameters {
            if (weight < 0.0) {
                throw new IllegalArgumentException("weight must be >= 0");
            }
            if (b < 0.0 || b > 1.0) {
                throw new IllegalArgumentException("b must be in [0, 1]");
            }
        }
    }
}
