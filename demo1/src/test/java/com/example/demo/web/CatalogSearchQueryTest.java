package com.example.demo.web;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CatalogSearchQueryTest {
    @Test void acceptsFull500CodePointsWithoutLegacyTruncation() {
        String longQuery = "汉".repeat(499) + "😀";
        assertEquals(longQuery, CatalogSearchQuery.normalize(longQuery));
        assertEquals("课程号", CatalogSearchQuery.normalize(" 课程号 "));
        assertEquals("", CatalogSearchQuery.normalize(null));
        assertThrows(IllegalArgumentException.class, () -> CatalogSearchQuery.normalize(longQuery + "字"));
        assertThrows(IllegalArgumentException.class, () -> CatalogSearchQuery.normalize("bad" + (char)0));
    }
}
