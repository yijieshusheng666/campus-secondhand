package com.example.demo.web;

import java.math.BigDecimal;
import java.util.Map;

/** Typed, bounded category write model. Optional emoji/ordering retain the previous
 * default/preserve semantics; malformed provided fields are never silently coerced. */
public record CategoryInput(String name, String emoji, Integer sortOrder) {
    public static final int NAME_MAX = 20;
    public static final int EMOJI_MAX = 8;
    public static final int SORT_MIN = 0;
    public static final int SORT_MAX = 999;

    public static CategoryInput parse(Map<String,Object> body) {
        if (body == null || !(body.get("name") instanceof String rawName)) {
            throw new IllegalArgumentException("请填写分类名称");
        }
        String name = UnicodeInput.trim(rawName);
        if (name.isEmpty()) throw new IllegalArgumentException("请填写分类名称");
        if (UnicodeInput.length(name) > NAME_MAX || UnicodeInput.hasUnsafeScalar(name)) {
            throw new IllegalArgumentException("分类名称须为1–20个有效字符");
        }

        Object rawEmoji = body.get("emoji");
        if (rawEmoji != null && !(rawEmoji instanceof String)) {
            throw new IllegalArgumentException("分类图标须为文本");
        }
        String emoji = rawEmoji == null ? "" : UnicodeInput.trim((String) rawEmoji);
        if (UnicodeInput.length(emoji) > EMOJI_MAX || UnicodeInput.hasUnsafeScalar(emoji)) {
            throw new IllegalArgumentException("分类图标不能超过8个有效字符");
        }

        Object rawSort = body.get("sortOrder");
        Integer sort = null;
        if (rawSort != null) {
            if (!(rawSort instanceof Number number)) throw invalidSort();
            try {
                sort = new BigDecimal(number.toString()).intValueExact();
                if (sort < SORT_MIN || sort > SORT_MAX) throw invalidSort();
            } catch (NumberFormatException | ArithmeticException ex) {
                throw invalidSort();
            }
        }
        return new CategoryInput(name, emoji.isEmpty() ? "📦" : emoji, sort);
    }

    private static IllegalArgumentException invalidSort() {
        return new IllegalArgumentException("排序须为0–999的整数");
    }
}
