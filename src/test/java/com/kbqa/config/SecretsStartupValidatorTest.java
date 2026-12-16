package com.kbqa.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretsStartupValidatorTest {

    private SecretsStartupValidator validator;

    @BeforeEach
    void setUp() {
        validator = new SecretsStartupValidator();
    }

    @Test
    void defaultSecretsOnlyWarnWhenNotEnforced() {
        configure(SecretsStartupValidator.DEFAULT_API_KEY,
                SecretsStartupValidator.DEFAULT_JWT_SECRET, false);
        assertDoesNotThrow(validator::validate);
    }

    @Test
    void defaultSecretsFailWhenEnforced() {
        configure(SecretsStartupValidator.DEFAULT_API_KEY,
                SecretsStartupValidator.DEFAULT_JWT_SECRET, true);
        IllegalStateException ex = assertThrows(IllegalStateException.class, validator::validate);
        assertTrue(ex.getMessage().contains("AGENT_API_KEY"));
        assertTrue(ex.getMessage().contains("JWT_SECRET"));
    }

    @Test
    void strongSecretsPassEvenWhenEnforced() {
        configure("a-very-long-platform-key-123456",
                "a-very-long-jwt-secret-1234567890-abcdef", true);
        assertDoesNotThrow(validator::validate);
    }

    @Test
    void shortSecretsFailWhenEnforced() {
        configure("short-key", "short-jwt", true);
        assertThrows(IllegalStateException.class, validator::validate);
    }

    @Test
    void blankSecretsFailWhenEnforced() {
        configure("   ", "   ", true);
        assertThrows(IllegalStateException.class, validator::validate);
    }

    private void configure(String apiKey, String jwtSecret, boolean enforce) {
        ReflectionTestUtils.setField(validator, "apiKey", apiKey);
        ReflectionTestUtils.setField(validator, "jwtSecret", jwtSecret);
        ReflectionTestUtils.setField(validator, "enforceStrongSecrets", enforce);
    }
}
