package com.oozly.core.ranking;

import java.util.List;
import java.util.Locale;

/**
 * Structured, human-inspectable explanation detailing why a document received its ranking score.
 */
public record SearchExplanation(
        String docId,
        double totalScore,
        String rankingProfileName,
        List<SignalContribution> components
) {

    public SearchExplanation {
        components = components == null ? List.of() : List.copyOf(components);
    }

    public String toPrettyString() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "docId=%s | totalScore=%.4f | profile=%s%n",
                docId, totalScore, rankingProfileName));
        for (SignalContribution component : components) {
            appendComponent(sb, component, 1);
        }
        return sb.toString();
    }

    private static void appendComponent(StringBuilder sb, SignalContribution c, int depth) {
        sb.append("  ".repeat(depth));
        sb.append(String.format(Locale.ROOT, "- %s: %.4f (%s)%n", c.signal(), c.score(), c.description()));
        for (SignalContribution child : c.details()) {
            appendComponent(sb, child, depth + 1);
        }
    }

    public record SignalContribution(
            String signal,
            double score,
            String description,
            List<SignalContribution> details
    ) {

        public SignalContribution(String signal, double score, String description) {
            this(signal, score, description, List.of());
        }

        public SignalContribution {
            details = details == null ? List.of() : List.copyOf(details);
        }
    }
}
