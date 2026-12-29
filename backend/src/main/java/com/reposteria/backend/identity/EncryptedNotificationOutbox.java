package com.reposteria.backend.identity;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class EncryptedNotificationOutbox {

    private static final int NONCE_LENGTH = 12;

    private final JdbcClient jdbc;
    private final IdentityCrypto crypto;
    private final byte[] encryptionKey;

    public EncryptedNotificationOutbox(
            JdbcClient jdbc,
            IdentityCrypto crypto,
            @Value("${app.outbox.encryption-key:}") String configuredKey) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.encryptionKey = decodeKey(configuredKey);
    }

    public void enqueue(
            UUID tenantId,
            UUID userId,
            String type,
            String recipient,
            String subject,
            String body,
            Instant expiresAt,
            UUID correlationId) {
        if (encryptionKey == null) {
            throw new IdentityException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "IDENTITY_DELIVERY_UNAVAILABLE",
                    "Email delivery is not configured");
        }
        UUID id = crypto.uuid();
        byte[] nonce = crypto.randomBytes(NONCE_LENGTH);
        byte[] plaintext = (recipient + "\n" + subject + "\n" + body).getBytes(StandardCharsets.UTF_8);
        byte[] ciphertext = encrypt(id, nonce, plaintext);
        jdbc.sql("""
                INSERT INTO outbox_notificaciones
                    (id, tenant_id, user_id, tipo, payload_cifrado, nonce, expira_at, correlation_id)
                VALUES (:id, :tenantId, :userId, :type, :payload, :nonce, :expiresAt, :correlationId)
                """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("userId", userId)
                .param("type", type)
                .param("payload", ciphertext)
                .param("nonce", nonce)
                .param("expiresAt", Timestamp.from(expiresAt))
                .param("correlationId", correlationId)
                .update();
    }

    byte[] decrypt(UUID id, byte[] nonce, byte[] ciphertext) {
        return cipher(Cipher.DECRYPT_MODE, id, nonce, ciphertext);
    }

    private byte[] encrypt(UUID id, byte[] nonce, byte[] plaintext) {
        return cipher(Cipher.ENCRYPT_MODE, id, nonce, plaintext);
    }

    private byte[] cipher(int mode, UUID id, byte[] nonce, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(encryptionKey, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(id.toString().getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(input);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Notification encryption failed", exception);
        }
    }

    private byte[] decodeKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(value);
            if (decoded.length != 32) {
                throw new IllegalArgumentException("Expected 32-byte key");
            }
            return decoded;
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("OUTBOX_ENCRYPTION_KEY must be Base64 for 32 bytes");
        }
    }

    static String[] decodeMessage(byte[] plaintext) {
        String[] parts = new String(plaintext, StandardCharsets.UTF_8).split("\n", 3);
        if (parts.length != 3) {
            throw new IllegalStateException("Invalid notification payload");
        }
        return parts;
    }
}
