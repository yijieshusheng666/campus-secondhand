package com.example.demo.web;

/** Shared public catalog query boundary; never silently trim the query to an older 100-char cap. */
public final class CatalogSearchQuery {
    public static final int MAX_CODE_POINTS = 500;
    public static final String INVALID_MESSAGE = "搜索关键词最多500个字符，且不能包含空字符";

    private CatalogSearchQuery() { }

    public static String normalize(String raw) {
        if (raw == null) return "";
        if (raw.codePointCount(0, raw.length()) > MAX_CODE_POINTS || raw.indexOf('\0') >= 0)
            throw new IllegalArgumentException(INVALID_MESSAGE);
        return raw.strip();
    }
}
