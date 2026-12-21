package dev.sqlpilot;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigTest {
    @Test
    void safeDefaults() {
        Config c = Config.from(Map.of());
        assertEquals("127.0.0.1", c.httpHost(), "écoute locale par défaut");
        assertEquals(Set.of("analytics"), c.allowedSchemas());
        assertEquals(200, c.maxRows());
        assertTrue(c.maskedColumns().contains("email"));
        assertTrue(c.allowedOrigins().isEmpty());
    }

    @Test
    void rowCapCannotExceedHardLimit() {
        assertEquals(Config.HARD_MAX_ROWS, Config.from(Map.of("MAX_ROWS", "999999")).maxRows());
    }

    @Test
    void listsAreTrimmedAndLowercased() {
        Config c = Config.from(Map.of("ALLOWED_SCHEMAS", " Analytics , Reporting ,", "MASKED_COLUMNS", "Email, IBAN"));
        assertEquals(Set.of("analytics", "reporting"), c.allowedSchemas());
        assertEquals(Set.of("email", "iban"), c.maskedColumns());
    }
}
