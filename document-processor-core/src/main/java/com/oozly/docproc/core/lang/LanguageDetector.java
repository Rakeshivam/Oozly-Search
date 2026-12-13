package com.oozly.docproc.core.lang;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects document language from HTML metadata with a deterministic script and stopword fallback.
 */
public final class LanguageDetector {

    private static final Pattern WORD_PATTERN = Pattern.compile("[\\p{L}]+");

    private static final Map<String, Set<String>> LATIN_STOPWORDS = Map.of(
            "en", Set.of("the", "and", "of", "to", "in", "is", "for", "with", "that", "on", "this", "are"),
            "es", Set.of("el", "la", "los", "las", "de", "del", "en", "y", "que", "por", "para", "con", "una"),
            "fr", Set.of("le", "la", "les", "de", "des", "du", "et", "en", "est", "pour", "dans", "une", "que"),
            "de", Set.of("der", "die", "das", "und", "in", "den", "von", "zu", "mit", "für", "ist", "auf", "ein")
    );

    private LanguageDetector() {
    }

    public static String detect(Document doc, String extractedText) {
        if (doc != null) {
            Element htmlEl = doc.selectFirst("html[lang]");
            if (htmlEl != null) {
                String tag = normalizeLanguageTag(htmlEl.attr("lang"));
                if (!tag.isEmpty()) {
                    return tag;
                }
            }
            for (Element meta : doc.select("meta[content]")) {
                if ("content-language".equalsIgnoreCase(meta.attr("http-equiv").trim())) {
                    String tag = normalizeLanguageTag(meta.attr("content"));
                    if (!tag.isEmpty()) {
                        return tag;
                    }
                }
            }
            for (Element meta : doc.select("meta[content]")) {
                if ("og:locale".equalsIgnoreCase(meta.attr("property").trim())) {
                    String tag = normalizeLanguageTag(meta.attr("content"));
                    if (!tag.isEmpty()) {
                        return tag;
                    }
                }
            }
        }

        return detectFromText(extractedText);
    }

    public static String detectFromText(String text) {
        if (text == null || text.isBlank()) {
            return "und";
        }
        int devanagari = 0;
        int kana = 0;
        int cjk = 0;
        int hangul = 0;
        int cyrillic = 0;
        int arabic = 0;
        int latin = 0;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            Character.UnicodeScript script = Character.UnicodeScript.of(c);
            switch (script) {
                case DEVANAGARI -> devanagari++;
                case HIRAGANA, KATAKANA -> kana++;
                case HAN -> cjk++;
                case HANGUL -> hangul++;
                case CYRILLIC -> cyrillic++;
                case ARABIC -> arabic++;
                case LATIN -> latin++;
                default -> {
                    // ignore punctuation/digits
                }
            }
        }

        if (kana >= 3 || (kana > 0 && cjk > 0)) {
            return "ja";
        }
        if (hangul >= 3) {
            return "ko";
        }
        if (devanagari >= 3) {
            return "hi";
        }
        if (cjk >= 4) {
            return "zh";
        }
        if (cyrillic >= 4) {
            return "ru";
        }
        if (arabic >= 4) {
            return "ar";
        }
        if (latin > 0) {
            return detectLatinLanguage(text);
        }
        return "und";
    }

    private static String detectLatinLanguage(String text) {
        Matcher matcher = WORD_PATTERN.matcher(text.toLowerCase(Locale.ROOT));
        String bestLang = "und";
        int bestScore = 0;
        Map<String, Integer> scores = new java.util.HashMap<>();

        while (matcher.find()) {
            String word = matcher.group();
            for (Map.Entry<String, Set<String>> entry : LATIN_STOPWORDS.entrySet()) {
                if (entry.getValue().contains(word)) {
                    scores.merge(entry.getKey(), 1, Integer::sum);
                }
            }
        }

        for (Map.Entry<String, Integer> score : scores.entrySet()) {
            if (score.getValue() > bestScore) {
                bestScore = score.getValue();
                bestLang = score.getKey();
            }
        }
        return bestScore >= 2 ? bestLang : "und";
    }

    private static String normalizeLanguageTag(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String first = raw.split("[,;]")[0].trim().replace('_', '-').toLowerCase(Locale.ROOT);
        int dash = first.indexOf('-');
        String primary = dash > 0 ? first.substring(0, dash) : first;
        if (primary.length() < 2 || primary.length() > 3 || "und".equals(primary)) {
            return "";
        }
        for (int i = 0; i < primary.length(); i++) {
            if (!Character.isLetter(primary.charAt(i))) {
                return "";
            }
        }
        return primary;
    }
}
