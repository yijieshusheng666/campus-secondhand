package com.example.demo.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Unique, Unicode-safe bounded bigrams for candidate generation and scoring. */
public final class KeywordUtil {
    private KeywordUtil() { }
    public static List<String> grams(String text, int limit) {
        if (text == null || text.isBlank() || limit <= 0) return List.of();
        String cleaned = text.replaceAll("[\\p{P}\\p{Z}\\s]", "").toLowerCase(Locale.ROOT);
        int[] cps = cleaned.codePoints().limit(500).toArray();
        LinkedHashSet<String> grams = new LinkedHashSet<>();
        for (int i = 0; i + 2 <= cps.length && grams.size() < limit; i++)
            grams.add(new String(cps, i, 2));
        return new ArrayList<>(grams);
    }
}
