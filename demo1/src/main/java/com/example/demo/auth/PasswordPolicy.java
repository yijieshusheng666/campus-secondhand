package com.example.demo.auth;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/** BCrypt has a 72-byte input limit; reject longer passwords instead of silently truncating. */
public final class PasswordPolicy {
    private static final Set<String> DEFAULTS = Set.of(
            "admin123", "test123", "123456", "12345678", "123456789", "password",
            "password123", "123456789012", "admin12345678", "test12345678");
    private PasswordPolicy() {}
    public static boolean isKnownUnsafe(String raw) {
        return raw != null && DEFAULTS.contains(raw.toLowerCase(Locale.ROOT));
    }
    public static boolean isValidInput(String raw) {
        return raw != null && !raw.isBlank() && raw.length() <= 72
                && raw.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
    public static boolean isStrong(String raw) {
        return isValidInput(raw) && raw.length() >= 12 && raw.length() <= 64
                && !isKnownUnsafe(raw)
                // Reject unpaired surrogates: Java and JS encoders replace these differently.
                && raw.codePoints().noneMatch(cp -> cp >= 0xD800 && cp <= 0xDFFF)
                && raw.codePoints().anyMatch(Character::isLetter)
                && raw.codePoints().anyMatch(Character::isDigit);
    }
    public static final String STRENGTH_MESSAGE =
            "密码需为12-64个字符，包含字母和数字，UTF-8编码不超过72字节，不能使用常见默认密码";
}
