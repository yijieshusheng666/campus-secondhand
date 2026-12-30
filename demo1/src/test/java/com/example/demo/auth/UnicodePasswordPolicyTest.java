package com.example.demo.auth;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UnicodePasswordPolicyTest {
    @Test void unicodeLettersDecimalDigitsAndByteBoundaries() {
        for (String password : new String[] {
                "汉字学生测试密码甲乙丙1",
                "LongPassword１２",
                "𐐀Abcdefghi12",
                "Abcdefghij1😀",
                "汉".repeat(23) + "a12",
                "Aa1" + "x".repeat(61),
                "𐐀".repeat(5) + "1x"
        }) assertTrue(PasswordPolicy.isStrong(password), "valid Unicode/length password");
        for (String password : new String[] {
                "Admin12345678", "TEST12345678",
                "Abcdefghijk²", "😀".repeat(6) + "123",
                "汉".repeat(24) + "1",
                "Aa1" + "x".repeat(62),
                "Abcdefghi1😀" + (char) 0xD800,
                "Short123"
        }) assertFalse(PasswordPolicy.isStrong(password), "unsafe/invalid password");
    }
}
