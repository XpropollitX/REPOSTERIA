package com.reposteria.backend.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.reposteria.backend.identity.AuthDtos.LoginRequest;
import com.reposteria.backend.identity.AuthDtos.LoginResponse;
import com.reposteria.backend.identity.AuthDtos.PageResponse;
import com.reposteria.backend.identity.AuthDtos.RegisterRequest;
import com.reposteria.backend.identity.AuthDtos.RegisterResponse;
import com.reposteria.backend.identity.AuthDtos.SecondFactorEnrollmentConfirmRequest;
import com.reposteria.backend.identity.AuthDtos.SecondFactorDisableChallengeRequest;
import com.reposteria.backend.identity.AuthDtos.SecondFactorDisableRequest;
import com.reposteria.backend.identity.AuthDtos.SecondFactorEnrollmentView;
import com.reposteria.backend.identity.AuthDtos.VerificationRequest;
import com.reposteria.backend.identity.AuthDtos.VerificationResponse;
import com.reposteria.backend.identity.AuthDtos.PasswordRecoveryRequest;
import com.reposteria.backend.identity.AuthDtos.PasswordResetRequest;
import com.reposteria.backend.identity.AuthDtos.BusinessUpdateRequest;
import com.reposteria.backend.identity.AuthDtos.BusinessPauseRequest;
import com.reposteria.backend.identity.AuthDtos.BusinessReactivateRequest;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class IdentityIntegrationTest {

    private static final String TEST_KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private static final String PASSWORD = "correct horse battery staple";

    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
        registry.add("app.outbox.encryption-key", () -> TEST_KEY);
        registry.add("spring.mail.host", () -> "");
        registry.add("app.mail.from", () -> "");
        registry.add("app.outbox.poll-interval-ms", () -> "3600000");
    }

    @Autowired
    private IdentityService identityService;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private EncryptedNotificationOutbox outbox;

    @Autowired
    private RegisterRateLimiter registerRateLimiter;

    @BeforeEach
    void clearIdentityData() {
        jdbc.sql("DELETE FROM claves_idempotencia_negocio").update();
        jdbc.sql("DELETE FROM claves_idempotencia_registro").update();
        jdbc.sql("DELETE FROM registros_auditoria_identidad").update();
        jdbc.sql("DELETE FROM outbox_notificaciones").update();
        jdbc.sql("DELETE FROM tokens_restauracion_password").update();
        jdbc.sql("DELETE FROM verificaciones_cuenta").update();
        jdbc.sql("DELETE FROM sesiones_usuario").update();
        jdbc.sql("DELETE FROM dispositivos").update();
        jdbc.sql("DELETE FROM intentos_acceso").update();
        jdbc.sql("DELETE FROM miembros_negocio").update();
        jdbc.sql("DELETE FROM negocios").update();
        jdbc.sql("DELETE FROM configuracion_2fa").update();
        jdbc.sql("DELETE FROM usuarios").update();
    }

    @Test
    void registerVerificationLoginAndIdempotentReplayWork() {
        RegisterRequest request = request("owner@example.test", PASSWORD);
        RegisterResponse first = identityService.register(request, "register-key-1", UUID.randomUUID());
        RegisterResponse replay = identityService.register(request, "register-key-1", UUID.randomUUID());

        assertEquals(first, replay);
        assertEquals(1L, count("SELECT count(*) FROM usuarios"));
        assertEquals(1L, count("SELECT count(*) FROM outbox_notificaciones"));

        VerificationRequest verification = new VerificationRequest(challengeFor(request.email()), otpFromLatestNotice());
        VerificationResponse verified = identityService.verifyEmail(verification, UUID.randomUUID());
        assertEquals(true, verified.verified());
        assertThrows(IdentityException.class,
                () -> identityService.verifyEmail(verification, UUID.randomUUID()));

        IdentityService.AuthResult login = identityService.login(
                new LoginRequest(request.email(), PASSWORD, "Equipo local", null),
                "127.0.0.1",
                UUID.randomUUID());
        assertNotNull(login.cookie());
        assertNotNull(login.response().session());
        assertEquals(first.businessId(), login.response().business().id());
    }

    @Test
    void loginBlocksAfterFiveFailuresAndPersistsAttemptCounters() {
        RegisterResponse account = registerVerified("locked@example.test");
        LoginRequest wrongPassword = new LoginRequest("locked@example.test", "wrong password here", "Device", null);

        for (int attempt = 1; attempt <= 4; attempt++) {
            IdentityException failure = assertThrows(
                    IdentityException.class,
                    () -> identityService.login(wrongPassword, "192.0.2.1", UUID.randomUUID()));
            assertEquals("INVALID_CREDENTIALS", failure.code());
        }
        IdentityException blocked = assertThrows(
                IdentityException.class,
                () -> identityService.login(wrongPassword, "192.0.2.1", UUID.randomUUID()));
        assertEquals("LOGIN_TEMPORARILY_BLOCKED", blocked.code());
        assertEquals(5L, count("SELECT count(*) FROM intentos_acceso WHERE resultado = 'LOGIN_FAILED'"));
        assertEquals(1L, count("SELECT count(*) FROM negocios WHERE id = '" + account.businessId() + "'"));

        jdbc.sql("""
                UPDATE intentos_acceso
                SET ocurrido_at = now() - interval '16 minutes'
                WHERE resultado = 'LOGIN_FAILED'
                """)
                .update();
        IdentityException afterExpiry = assertThrows(
                IdentityException.class,
                () -> identityService.login(wrongPassword, "192.0.2.1", UUID.randomUUID()));
        assertEquals("INVALID_CREDENTIALS", afterExpiry.code());
    }

    @Test
    void registrationRateLimitAllowsFiveRequestsPerEmailAndRejectsTheNext() {
        RegisterRequest request = request("register-limits@example.test", PASSWORD);
        identityService.register(request, "register-limit-0", UUID.randomUUID());
        for (int attempt = 1; attempt < 5; attempt++) {
            String idempotencyKey = "register-limit-" + attempt;
            IdentityException duplicate = assertThrows(
                    IdentityException.class,
                    () -> identityService.register(
                            request,
                            idempotencyKey,
                            UUID.randomUUID()));
            assertEquals("EMAIL_ALREADY_REGISTERED", duplicate.code());
        }

        IdentityException limited = assertThrows(
                IdentityException.class,
                () -> identityService.register(request, "register-limit-5", UUID.randomUUID()));
        assertEquals("REGISTER_RATE_LIMITED", limited.code());
        assertEquals(5L, count("SELECT count(*) FROM intentos_acceso WHERE resultado = 'REGISTER_ATTEMPT'"));
    }

    @Test
    void registrationRateLimitAllowsTwentyRequestsPerIpAndRejectsTheNext() {
        for (int attempt = 0; attempt < 20; attempt++) {
            registerRateLimiter.checkAndRecord(
                    "signup-" + attempt + "@example.test",
                    "192.0.2.20");
        }

        IdentityException limited = assertThrows(
                IdentityException.class,
                () -> registerRateLimiter.checkAndRecord("signup-next@example.test", "192.0.2.20"));
        assertEquals("REGISTER_RATE_LIMITED", limited.code());
        assertEquals(20L, count("SELECT count(*) FROM intentos_acceso WHERE resultado = 'REGISTER_ATTEMPT'"));
    }

    @Test
    void sessionLimitRequiresOwnerSelectionAndRevokesAtomically() {
        registerVerified("devices@example.test");
        LoginRequest firstRequest = new LoginRequest("devices@example.test", PASSWORD, "Laptop", null);
        IdentityService.AuthResult first = identityService.login(firstRequest, "192.0.2.2", UUID.randomUUID());
        IdentityService.AuthResult second = identityService.login(
                new LoginRequest(firstRequest.email(), PASSWORD, "Tablet", null), "192.0.2.2", UUID.randomUUID());

        IdentityException required = assertThrows(
                IdentityException.class,
                () -> identityService.login(
                        new LoginRequest(firstRequest.email(), PASSWORD, "Phone", null),
                        "192.0.2.2",
                        UUID.randomUUID()));
        assertEquals("DEVICE_LIMIT_SELECTION_REQUIRED", required.code());
        assertEquals(2, ((java.util.List<?>) required.details().get("eligibleSessions")).size());

        IdentityService.AuthResult third = identityService.login(
                new LoginRequest(firstRequest.email(), PASSWORD, "Phone", first.response().session().sessionId()),
                "192.0.2.2",
                UUID.randomUUID());
        assertNotNull(third.cookie());
        assertEquals(1L, count("SELECT count(*) FROM sesiones_usuario WHERE estado = 'REVOCADA'"));
        assertEquals(2L, count("SELECT count(*) FROM sesiones_usuario WHERE estado = 'ACTIVA'"));
        assertNotNull(second.cookie());
    }

    @Test
    void sessionListAndRevocationStayWithinTheAuthenticatedOwner() {
        registerVerified("session-management@example.test");
        IdentityService.AuthResult current = identityService.login(
                new LoginRequest("session-management@example.test", PASSWORD, "Laptop", null),
                "192.0.2.7",
                UUID.randomUUID());
        IdentityService.AuthResult other = identityService.login(
                new LoginRequest("session-management@example.test", PASSWORD, "Tablet", null),
                "192.0.2.7",
                UUID.randomUUID());
        IdentityPrincipal principal = new IdentityPrincipal(
                current.response().user().id(),
                current.response().business().id(),
                current.response().session().sessionId());

        PageResponse<AuthDtos.SessionView> page = identityService.listSessions(principal, 0, 25, "createdAt,desc");
        assertEquals(2L, page.totalItems());
        assertEquals(1L, page.items().stream().filter(AuthDtos.SessionView::current).count());

        identityService.closeOtherSessions(principal);
        assertEquals(1L, count("SELECT count(*) FROM sesiones_usuario WHERE estado = 'ACTIVA'"));
        assertEquals(1L, count("SELECT count(*) FROM dispositivos WHERE revocado_at IS NOT NULL"));

        IdentityService.AuthResult next = identityService.login(
                new LoginRequest("session-management@example.test", PASSWORD, "Phone", null),
                "192.0.2.7",
                UUID.randomUUID());
        identityService.revokeSession(principal, next.response().session().sessionId());
        assertEquals(2L, count("SELECT count(*) FROM dispositivos WHERE revocado_at IS NOT NULL"));
        identityService.revokeSession(principal, principal.sessionId());
        assertEquals(0L, count("SELECT count(*) FROM sesiones_usuario WHERE estado = 'ACTIVA'"));
    }

    @Test
    void twoFactorEnrollmentLoginAndDisableRequireOneUseOtp() {
        registerVerified("twofactor@example.test");
        IdentityService.AuthResult initialLogin = identityService.login(
                new LoginRequest("twofactor@example.test", PASSWORD, "Laptop", null),
                "192.0.2.3",
                UUID.randomUUID());
        IdentityPrincipal principal = new IdentityPrincipal(
                initialLogin.response().user().id(),
                initialLogin.response().business().id(),
                initialLogin.response().session().sessionId());

        SecondFactorEnrollmentView enrollment = identityService.startTwoFactorEnrollment(principal, UUID.randomUUID());
        identityService.confirmTwoFactorEnrollment(
                principal,
                new SecondFactorEnrollmentConfirmRequest(enrollment.challengeId(), otpFromLatestNotice()),
                UUID.randomUUID());
        jdbc.sql("UPDATE verificaciones_cuenta SET created_at = now() - interval '61 seconds' WHERE proposito = 'ENROLL_2FA'")
                .update();

        IdentityService.AuthResult challenge = identityService.login(
                new LoginRequest("twofactor@example.test", PASSWORD, "Phone", null),
                "192.0.2.3",
                UUID.randomUUID());
        assertEquals(true, challenge.response().secondFactorRequired());
        IdentityService.SecondFactorAuthResult completed = identityService.verifySecondFactor(
                new SecondFactorEnrollmentConfirmRequest(
                        challenge.response().challengeId(),
                        otpFromLatestNotice()),
                UUID.randomUUID());
        assertNotNull(completed.cookie());

        IdentityPrincipal secondFactorPrincipal = new IdentityPrincipal(
                completed.response().user().id(),
                completed.response().business().id(),
                completed.response().session().sessionId());
        jdbc.sql("UPDATE verificaciones_cuenta SET created_at = now() - interval '61 seconds' WHERE user_id = :userId")
                .param("userId", secondFactorPrincipal.userId())
                .update();
        SecondFactorEnrollmentView disable = identityService.startTwoFactorDisable(
                secondFactorPrincipal,
                new SecondFactorDisableChallengeRequest(PASSWORD),
                UUID.randomUUID());
        identityService.disableTwoFactor(
                secondFactorPrincipal,
                new SecondFactorDisableRequest(disable.challengeId(), otpFromLatestNotice()),
                UUID.randomUUID());
        assertEquals(false, jdbc.sql("""
                        SELECT c.habilitado
                        FROM configuracion_2fa c
                        JOIN usuarios u ON u.id = c.user_id
                        WHERE u.email_normalized = 'twofactor@example.test'
                        """)
                .query(Boolean.class)
                .single());
    }

    @Test
    void passwordRecoveryUsesOneTimeTokenAndRevokesAllSessions() {
        registerVerified("reset@example.test");
        IdentityService.AuthResult login = identityService.login(
                new LoginRequest("reset@example.test", PASSWORD, "Laptop", null),
                "192.0.2.6",
                UUID.randomUUID());
        identityService.requestPasswordRecovery(
                new PasswordRecoveryRequest("reset@example.test"),
                "192.0.2.6",
                UUID.randomUUID());
        String resetToken = otpFromLatestNotice();

        identityService.resetPassword(
                new PasswordResetRequest(resetToken, "different but secure password"),
                UUID.randomUUID());

        assertEquals(1L, count("SELECT count(*) FROM sesiones_usuario WHERE estado = 'REVOCADA' AND motivo_revocacion = 'PASSWORD_RESET'"));
        IdentityException reused = assertThrows(
                IdentityException.class,
                () -> identityService.resetPassword(
                        new PasswordResetRequest(resetToken, "another secure password"),
                        UUID.randomUUID()));
        assertEquals("RESET_TOKEN_INVALID", reused.code());
        assertThrows(IdentityException.class,
                () -> identityService.login(
                        new LoginRequest("reset@example.test", PASSWORD, "Laptop", null),
                        "192.0.2.6",
                        UUID.randomUUID()));
        assertNotNull(identityService.login(
                new LoginRequest("reset@example.test", "different but secure password", "Laptop", null),
                "192.0.2.6",
                UUID.randomUUID()).cookie());
        assertNotNull(login.cookie());
    }

    @Test
    void tenantContextCannotReadOrModifyAnotherOwnersBusiness() {
        RegisterResponse accountA = registerVerified("tenant-a@example.test");
        RegisterResponse accountB = registerVerified("tenant-b@example.test");
        IdentityService.AuthResult loginA = identityService.login(
                new LoginRequest("tenant-a@example.test", PASSWORD, "A", null),
                "192.0.2.4",
                UUID.randomUUID());
        IdentityPrincipal principalA = new IdentityPrincipal(
                loginA.response().user().id(),
                loginA.response().business().id(),
                loginA.response().session().sessionId());

        assertEquals(accountA.businessId(), identityService.getBusiness(principalA).id());
        AuthDtos.BusinessView changed = identityService.updateBusiness(
                principalA,
                new BusinessUpdateRequest("Tenant A Updated", "America/Lima", null, "#791B35", 0L),
                UUID.randomUUID());
        assertEquals(1L, changed.version());
        assertEquals("Tenant A Updated", changed.name());
        IdentityException readDenied = assertThrows(
                IdentityException.class,
                () -> identityService.updateBusiness(
                        new IdentityPrincipal(principalA.userId(), accountB.businessId(), principalA.sessionId()),
                        new BusinessUpdateRequest("Intrusion", null, null, null, 1L),
                        UUID.randomUUID()));
        assertEquals("BUSINESS_NOT_FOUND", readDenied.code());
        IdentityService.AuthResult loginB = identityService.login(
                new LoginRequest("tenant-b@example.test", PASSWORD, "B", null),
                "192.0.2.5",
                UUID.randomUUID());
        assertEquals("Tenant B", identityService.getBusiness(new IdentityPrincipal(
                loginB.response().user().id(),
                loginB.response().business().id(),
                loginB.response().session().sessionId())).name());
    }

    @Test
    void pausedBusinessOwnerCanAuthenticateButCannotChangeBusinessProfile() {
        RegisterResponse account = registerVerified("paused@example.test");
        jdbc.sql("UPDATE negocios SET estado = 'PAUSADO' WHERE id = :tenantId")
                .param("tenantId", account.businessId())
                .update();

        IdentityService.AuthResult login = identityService.login(
                new LoginRequest("paused@example.test", PASSWORD, "Laptop", null),
                "192.0.2.8",
                UUID.randomUUID());
        assertNotNull(login.cookie());
        assertEquals("PAUSADO", login.response().business().status());

        IdentityException failure = assertThrows(
                IdentityException.class,
                () -> identityService.updateBusiness(
                        new IdentityPrincipal(
                                login.response().user().id(),
                                account.businessId(),
                                login.response().session().sessionId()),
                        new BusinessUpdateRequest("Not allowed", null, null, null, 0L),
                        UUID.randomUUID()));
        assertEquals("BUSINESS_NOT_ACTIVE", failure.code());
    }

    @Test
    void businessPauseAndReactivationAreAuditedAndIdempotent() {
        RegisterResponse account = registerVerified("lifecycle@example.test");
        IdentityService.AuthResult login = identityService.login(
                new LoginRequest("lifecycle@example.test", PASSWORD, "Laptop", null),
                "192.0.2.9",
                UUID.randomUUID());
        IdentityPrincipal principal = new IdentityPrincipal(
                login.response().user().id(),
                account.businessId(),
                login.response().session().sessionId());

        AuthDtos.BusinessView paused = identityService.pauseBusiness(
                principal,
                new BusinessPauseRequest("Pausa temporal"),
                "pause-key-1",
                UUID.randomUUID());
        assertEquals("PAUSADO", paused.status());
        assertEquals(1L, paused.version());
        assertEquals(paused, identityService.pauseBusiness(
                principal,
                new BusinessPauseRequest("Pausa temporal"),
                "pause-key-1",
                UUID.randomUUID()));

        IdentityException reusedKey = assertThrows(
                IdentityException.class,
                () -> identityService.pauseBusiness(
                        principal,
                        new BusinessPauseRequest("Motivo distinto"),
                        "pause-key-1",
                        UUID.randomUUID()));
        assertEquals("IDEMPOTENCY_KEY_REUSED", reusedKey.code());

        IdentityException missingConfirmation = assertThrows(
                IdentityException.class,
                () -> identityService.reactivateBusiness(
                        principal,
                        new BusinessReactivateRequest(false),
                        "reactivate-key-1",
                        UUID.randomUUID()));
        assertEquals("REACTIVATION_CONFIRMATION_REQUIRED", missingConfirmation.code());

        AuthDtos.BusinessView reactivated = identityService.reactivateBusiness(
                principal,
                new BusinessReactivateRequest(true),
                "reactivate-key-1",
                UUID.randomUUID());
        assertEquals("ACTIVO", reactivated.status());
        assertEquals(2L, reactivated.version());
        assertEquals(2L, count("SELECT count(*) FROM registros_auditoria_identidad WHERE accion IN ('BUSINESS_PAUSED', 'BUSINESS_REACTIVATED')"));
    }

    @Test
    void failedOtpAttemptsPersistAndExpireByChallengePolicy() {
        RegisterResponse account = identityService.register(
                request("otp@example.test", PASSWORD), "otp-register-key", UUID.randomUUID());
        UUID challengeId = challengeFor("otp@example.test");
        String actualCode = otpFromLatestNotice();
        String wrongCode = "000000".equals(actualCode) ? "000001" : "000000";
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThrows(IdentityException.class, () -> identityService.verifyEmail(
                    new VerificationRequest(challengeId, wrongCode), UUID.randomUUID()));
        }
        assertEquals(5, jdbc.sql("SELECT intentos FROM verificaciones_cuenta WHERE id = :id")
                .param("id", challengeId)
                .query(Integer.class)
                .single());
        assertEquals("BLOQUEADA", jdbc.sql("SELECT estado FROM verificaciones_cuenta WHERE id = :id")
                .param("id", challengeId)
                .query(String.class)
                .single());
        assertEquals(0L, count("SELECT count(*) FROM registros_auditoria_identidad WHERE tenant_id = '" + account.businessId() + "' AND accion='EMAIL_VERIFIED'"));
    }

    private RegisterResponse registerVerified(String email) {
        RegisterResponse account = identityService.register(request(email, PASSWORD), "reg-" + email, UUID.randomUUID());
        identityService.verifyEmail(
                new VerificationRequest(challengeFor(email), otpFromLatestNotice()), UUID.randomUUID());
        return account;
    }

    private RegisterRequest request(String email, String password) {
        return new RegisterRequest("Test", "Owner", email, password, "Tenant B");
    }

    private UUID challengeFor(String email) {
        return jdbc.sql("""
                SELECT c.id
                FROM verificaciones_cuenta c
                JOIN usuarios u ON u.id = c.user_id
                WHERE u.email_normalized = :email AND c.proposito = 'EMAIL_VERIFY'
                ORDER BY c.created_at
                LIMIT 1
                """)
                .param("email", email.toLowerCase(java.util.Locale.ROOT))
                .query(UUID.class)
                .single();
    }

    private String otpFromLatestNotice() {
        Notice notice = jdbc.sql("""
                SELECT id, payload_cifrado, nonce
                FROM outbox_notificaciones
                ORDER BY created_at DESC
                LIMIT 1
                """)
                .query((rs, rowNum) -> new Notice(
                        rs.getObject("id", UUID.class),
                        rs.getBytes("payload_cifrado"),
                        rs.getBytes("nonce")))
                .single();
        String[] parts = EncryptedNotificationOutbox.decodeMessage(
                outbox.decrypt(notice.id(), notice.nonce(), notice.encryptedPayload()));
        Matcher token = Pattern.compile("token de un solo uso para restablecer tu contraseña: (\\S+)").matcher(parts[2]);
        if (token.find()) {
            return token.group(1);
        }
        Matcher otp = Pattern.compile("\\b(\\d{6})\\b").matcher(parts[2]);
        if (otp.find()) {
            return otp.group(1);
        }
        throw new AssertionError("Expected verification material in encrypted outbox message");
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private record Notice(UUID id, byte[] encryptedPayload, byte[] nonce) {
    }
}
