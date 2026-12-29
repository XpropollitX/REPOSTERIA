package com.reposteria.backend.identity;

import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RegisterRateLimiter {

    private final JdbcClient jdbc;
    private final IdentityCrypto crypto;

    public RegisterRateLimiter(JdbcClient jdbc, IdentityCrypto crypto) {
        this.jdbc = jdbc;
        this.crypto = crypto;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = IdentityException.class)
    public void checkAndRecord(String normalizedEmail, String clientIp) {
        byte[] emailHash = crypto.sha256(normalizedEmail);
        byte[] ipHash = clientIp == null || clientIp.isBlank() ? null : crypto.sha256(clientIp);
        List<String> lockKeys = new ArrayList<>();
        lockKeys.add(crypto.hex(emailHash));
        if (ipHash != null) {
            lockKeys.add(crypto.hex(ipHash));
        }
        lockKeys.sort(String::compareTo);
        for (String lockKey : lockKeys) {
            jdbc.sql("""
                    SELECT pg_advisory_xact_lock(hashtextextended(:lockKey, 0)) IS NULL
                    """)
                    .param("lockKey", lockKey)
                    .query(Boolean.class)
                    .single();
        }

        long recentEmailRequests = jdbc.sql("""
                SELECT count(*) FROM intentos_acceso
                WHERE identificador_hash = :emailHash
                  AND resultado = 'REGISTER_ATTEMPT'
                  AND ocurrido_at >= now() - interval '15 minutes'
                """)
                .param("emailHash", emailHash)
                .query(Long.class)
                .single();
        long recentIpRequests = ipHash == null ? 0 : jdbc.sql("""
                SELECT count(*) FROM intentos_acceso
                WHERE ip_hash = :ipHash
                  AND resultado = 'REGISTER_ATTEMPT'
                  AND ocurrido_at >= now() - interval '15 minutes'
                """)
                .param("ipHash", ipHash)
                .query(Long.class)
                .single();
        if (recentEmailRequests >= 5 || recentIpRequests >= 20) {
            throw new IdentityException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "REGISTER_RATE_LIMITED",
                    "Registration requests are temporarily limited");
        }

        jdbc.sql("""
                INSERT INTO intentos_acceso (id, identificador_hash, resultado, ip_hash)
                VALUES (:id, :emailHash, 'REGISTER_ATTEMPT', :ipHash)
                """)
                .param("id", crypto.uuid())
                .param("emailHash", emailHash)
                .param("ipHash", ipHash)
                .update();
    }
}
