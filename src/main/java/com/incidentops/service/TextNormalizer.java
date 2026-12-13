package com.incidentops.service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class TextNormalizer {

    private static final Pattern ACTION_PUNCTUATION = Pattern.compile("[.,;:!?'\"()\\[\\]{}\\-_/\\\\]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^\\p{L}\\p{Nd}]+");

    private TextNormalizer() {
    }

    /**
     * Deterministic normalization for diagnostic actionTaken comparison:
     * trim -> lowercase (Locale.ROOT) -> replace basic punctuation with space -> collapse whitespace -> trim.
     */
    public static String normalizeAction(String actionTaken) {
        if (actionTaken == null) {
            return "";
        }
        String lower = actionTaken.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) {
            return "";
        }
        String withoutPunctuation = ACTION_PUNCTUATION.matcher(lower).replaceAll(" ");
        return WHITESPACE.matcher(withoutPunctuation).replaceAll(" ").trim();
    }

    /**
     * Deterministic tokenization for search queries:
     * lowercase (Locale.ROOT), treat non-alphanumeric (including hyphen/underscore) as separators,
     * discard tokens shorter than 2 characters, deduplicate preserving encounter order.
     */
    public static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        String[] parts = NON_ALPHANUMERIC.split(lower);
        Set<String> tokens = new LinkedHashSet<>();
        for (String part : parts) {
            if (part.length() >= 2) {
                tokens.add(part);
            }
        }
        return List.copyOf(tokens);
    }

    public static String normalizeFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim().toLowerCase(Locale.ROOT);
    }
}
