package com.reposteria.backend.identity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class NotificationOutboxProcessor {

    private static final Logger LOGGER = LoggerFactory.getLogger(NotificationOutboxProcessor.class);

    private final JdbcClient jdbc;
    private final EncryptedNotificationOutbox outbox;
    private final JavaMailSender mailSender;
    private final String senderAddress;
    private final boolean mailConfigured;

    public NotificationOutboxProcessor(
            JdbcClient jdbc,
            EncryptedNotificationOutbox outbox,
            JavaMailSender mailSender,
            @Value("${app.mail.from:}") String senderAddress,
            @Value("${spring.mail.host:}") String mailHost) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.mailSender = mailSender;
        this.senderAddress = senderAddress;
        this.mailConfigured = !senderAddress.isBlank() && !mailHost.isBlank();
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:5000}")
    @Transactional
    public void processPending() {
        jdbc.sql("""
                UPDATE outbox_notificaciones
                SET estado = 'EXPIRADO',
                    codigo_error = 'NOTICE_EXPIRED',
                    payload_cifrado = decode('', 'hex'),
                    nonce = decode('', 'hex')
                WHERE estado = 'PENDIENTE' AND expira_at <= now()
                """)
                .update();
        if (mailConfigured) {
            deliverBatch();
        }
    }

    private void deliverBatch() {
        List<Notice> notices = jdbc.sql("""
                SELECT id, payload_cifrado, nonce, expira_at, intentos, correlation_id
                FROM outbox_notificaciones
                WHERE estado = 'PENDIENTE'
                  AND proximo_intento_at <= now()
                ORDER BY proximo_intento_at
                LIMIT 10
                FOR UPDATE SKIP LOCKED
                """)
                .query((rs, rowNum) -> new Notice(
                        rs.getObject("id", UUID.class),
                        rs.getBytes("payload_cifrado"),
                        rs.getBytes("nonce"),
                        rs.getTimestamp("expira_at").toInstant(),
                        rs.getInt("intentos"),
                        rs.getObject("correlation_id", UUID.class)))
                .list();

        for (Notice notice : notices) {
            deliver(notice);
        }
    }

    private void deliver(Notice notice) {
        if (!notice.expiresAt().isAfter(Instant.now())) {
            erase(notice.id(), "EXPIRADO", "NOTICE_EXPIRED");
            return;
        }
        try {
            String[] parts = EncryptedNotificationOutbox.decodeMessage(
                    outbox.decrypt(notice.id(), notice.nonce(), notice.encryptedPayload()));
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(senderAddress);
            message.setTo(parts[0]);
            message.setSubject(parts[1]);
            message.setText(parts[2]);
            mailSender.send(message);
            erase(notice.id(), "ENVIADO", null);
        } catch (RuntimeException exception) {
            int attempts = notice.attempts() + 1;
            if (attempts >= 5 || !notice.expiresAt().isAfter(Instant.now())) {
                erase(notice.id(), "FALLIDO", exception.getClass().getSimpleName());
            } else {
                long delaySeconds = Math.min(60, 5L << Math.min(attempts - 1, 4));
                jdbc.sql("""
                        UPDATE outbox_notificaciones
                        SET intentos = :attempts,
                            proximo_intento_at = now() + (:delaySeconds * interval '1 second'),
                            codigo_error = :errorCode
                        WHERE id = :id
                        """)
                        .param("attempts", attempts)
                        .param("delaySeconds", delaySeconds)
                        .param("errorCode", exception.getClass().getSimpleName())
                        .param("id", notice.id())
                        .update();
            }
            LOGGER.warn("Identity notification delivery failed correlationId={} errorType={}",
                    notice.correlationId(), exception.getClass().getName());
        }
    }

    private void erase(UUID id, String state, String errorCode) {
        jdbc.sql("""
                UPDATE outbox_notificaciones
                SET estado = :state,
                    enviado_at = CASE WHEN :state = 'ENVIADO' THEN now() ELSE NULL END,
                    codigo_error = :errorCode,
                    payload_cifrado = decode('', 'hex'),
                    nonce = decode('', 'hex')
                WHERE id = :id
                """)
                .param("state", state)
                .param("errorCode", errorCode)
                .param("id", id)
                .update();
    }

    private record Notice(UUID id, byte[] encryptedPayload, byte[] nonce, Instant expiresAt, int attempts, UUID correlationId) {
    }
}
