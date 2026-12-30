package com.example.demo.web;

import java.util.regex.Pattern;

/** Shared server-side text semantics for identity and category forms. */
public final class UnicodeInput {
    private static final Pattern OUTER_SPACE = Pattern.compile(
            "^[\\s\\p{Zs}\\u2028\\u2029\\uFEFF]+|[\\s\\p{Zs}\\u2028\\u2029\\uFEFF]+$");
    private UnicodeInput() {}

    public static String trim(String value) {
        return OUTER_SPACE.matcher(value).replaceAll("");
    }

    public static int length(String value) {
        return value.codePointCount(0, value.length());
    }

    /** Lone surrogate code units are not Unicode scalar values and cannot be stored as UTF-8. */
    public static boolean hasUnsafeScalar(String value) {
        return value.codePoints().anyMatch(cp -> Character.isISOControl(cp) || cp >= 0xD800 && cp <= 0xDFFF);
    }
}
