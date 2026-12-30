package com.example.demo.service;

import java.util.Locale;
import java.util.regex.Pattern;
import com.example.demo.web.UnicodeInput;

/** Identity claim and review-reference contract. Evidence references are identifiers,
 * never arbitrary identity evidence. Frontend validation mirrors this policy; the
 * server enforces it before any claim or audit mutation. */
public final class IdentityInput {
    public static final int NAME_MIN = 2;
    public static final int NAME_MAX = 10;
    public static final int REFERENCE_MAX = 120;
    public static final String NAME_ERROR = "请填写2–10个中文字符的真实姓名；间隔点（·或・）只能分隔姓名";
    public static final String REFERENCE_ERROR = "请输入1–120位校方记录编号（字母、数字或编号符号），不得填写链接、联系方式或原始证件资料";

    private static final Pattern NAME = Pattern.compile("\\p{IsHan}+(?:[·・]\\p{IsHan}+)*");
    private static final Pattern REFERENCE = Pattern.compile("[\\p{L}\\p{N}_.:/#-]+");
    private static final Pattern IDENTIFIER_CONTENT = Pattern.compile("[\\p{L}\\p{N}]");
    private static final Pattern URL_SCHEME = Pattern.compile("^(?:https?|ftp|file|mailto|data|javascript|tel|sms):");
    private static final Pattern NUMBER_SHAPE = Pattern.compile(
            "^(?:\\p{Nd}{11}|\\p{Nd}{15}|\\p{Nd}{17}[\\p{Nd}Xx])$");

    private IdentityInput() {}

    public static String realName(Object raw) {
        if (!(raw instanceof String input)) return null;
        String name = UnicodeInput.trim(input);
        int length = UnicodeInput.length(name);
        return length >= NAME_MIN && length <= NAME_MAX && NAME.matcher(name).matches() ? name : null;
    }

    public static String evidenceReference(Object raw) {
        if (!(raw instanceof String input) || UnicodeInput.hasUnsafeScalar(input)) return null;
        String ref = UnicodeInput.trim(input);
        int length = UnicodeInput.length(ref);
        if (length < 1 || length > REFERENCE_MAX || !REFERENCE.matcher(ref).matches()
                || !IDENTIFIER_CONTENT.matcher(ref).find()) return null;
        String lower = ref.toLowerCase(Locale.ROOT);
        if (ref.contains("://") || lower.startsWith("www.") || ref.startsWith("//")
                || URL_SCHEME.matcher(lower).find()) return null;
        // Reject numeric private-data shapes even with Unicode decimal digits and
        // cosmetic identifier separators. A legitimate record ID can use a school prefix.
        String compact = ref.replaceAll("[_.:/#-]", "");
        return NUMBER_SHAPE.matcher(compact).matches() ? null : ref;
    }
}
