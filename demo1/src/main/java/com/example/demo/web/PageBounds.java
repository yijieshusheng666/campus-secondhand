package com.example.demo.web;

/** Consistent bounded page parameters; client pages are one based. */
public record PageBounds(int page, int size, long offset) {
    public static PageBounds of(int page, int size) {
        int p = Math.max(1, Math.min(page, 10000));
        int n = Math.max(1, Math.min(size, 100));
        return new PageBounds(p, n, (long)(p - 1) * n);
    }
    public static String keyword(String input) {
        if (input == null) return "";
        String trimmed = input.trim();
        return trimmed.substring(0, Math.min(100, trimmed.length()));
    }
}
