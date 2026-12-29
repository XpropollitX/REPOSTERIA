package com.reposteria.backend.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class IdentityCrypto {

    private final SecureRandom random = new SecureRandom();

    public byte[] randomBytes(int size) {
        byte[] value = new byte[size];
        random.nextBytes(value);
        return value;
    }

    public String randomToken(int size) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(size));
    }

    public String otp() {
        return String.format("%06d", random.nextInt(1_000_000));
    }

    public byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public String hex(byte[] value) {
        return HexFormat.of().formatHex(value);
    }

    public UUID uuid() {
        return UUID.randomUUID();
    }
}
