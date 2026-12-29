package com.reposteria.backend.identity;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PrehashedBcryptPasswordEncoderTest {

    private final PrehashedBcryptPasswordEncoder encoder = new PrehashedBcryptPasswordEncoder();

    @Test
    void supportsApprovedMaximumPasswordLengthAndRejectsDifferentValues() {
        String password = "a".repeat(128);
        String encoded = encoder.encode(password);

        assertTrue(encoder.matches(password, encoded));
        assertFalse(encoder.matches(password + "b", encoded));
    }
}
