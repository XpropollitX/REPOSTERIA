package com.reposteria.backend.identity;

import static com.reposteria.backend.identity.AuthDtos.*;

import com.reposteria.backend.api.CorrelationIdFilter;
import com.reposteria.backend.identity.persistence.Configuracion2faEntity;
import com.reposteria.backend.identity.persistence.Configuracion2faRepository;
import com.reposteria.backend.identity.persistence.NegocioEntity;
import com.reposteria.backend.identity.persistence.NegocioRepository;
import com.reposteria.backend.identity.persistence.UsuarioEntity;
import com.reposteria.backend.identity.persistence.UsuarioRepository;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.HttpServletRequest;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.time.ZoneId;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Service
public class IdentityService {

    private static final Duration CHALLENGE_TTL = Duration.ofMinutes(5);
    private static final Duration RESET_TTL = Duration.ofMinutes(15);
    private static final Duration IDLE_SESSION_TTL = Duration.ofDays(7);
    private static final Duration ABSOLUTE_SESSION_TTL = Duration.ofDays(30);
    private static final Duration ATTEMPT_WINDOW = Duration.ofMinutes(15);
    private static final Pattern RESPONSE_FIELD_PATTERN = Pattern.compile(
            "\\\"%s\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"");

    private final JdbcClient jdbc;
    private final EntityManager entityManager;
    private final UsuarioRepository usuarioRepository;
    private final NegocioRepository negocioRepository;
    private final Configuracion2faRepository configuracion2faRepository;
    private final PasswordEncoder passwordEncoder;
    private final IdentityCrypto crypto;
    private final EncryptedNotificationOutbox outbox;
    private final RegisterRateLimiter registerRateLimiter;
    private final ObjectMapper objectMapper;

    public IdentityService(
            JdbcClient jdbc,
            EntityManager entityManager,
            UsuarioRepository usuarioRepository,
            NegocioRepository negocioRepository,
            Configuracion2faRepository configuracion2faRepository,
            PasswordEncoder passwordEncoder,
            IdentityCrypto crypto,
            EncryptedNotificationOutbox outbox,
            RegisterRateLimiter registerRateLimiter,
            ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.entityManager = entityManager;
        this.usuarioRepository = usuarioRepository;
        this.negocioRepository = negocioRepository;
        this.configuracion2faRepository = configuracion2faRepository;
        this.passwordEncoder = passwordEncoder;
        this.crypto = crypto;
        this.outbox = outbox;
        this.registerRateLimiter = registerRateLimiter;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public RegisterResponse register(RegisterRequest request, String idempotencyKey, UUID correlationId) {
        return register(request, idempotencyKey, null, correlationId);
    }

    @Transactional
    public RegisterResponse register(
            RegisterRequest request, String idempotencyKey, String clientIp, UUID correlationId) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 200) {
            throw new IdentityException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key is required");
        }
        String normalizedEmail = normalizeEmail(request.email());
        byte[] scopeHash = crypto.sha256(normalizedEmail);
        byte[] keyHash = crypto.sha256(idempotencyKey);
        String canonicalPayload = String.join("\u0000",
                request.names(), request.surnames(), normalizedEmail, request.password(), request.businessName());
        String payloadDigest = crypto.hex(crypto.sha256(canonicalPayload));
        byte[] payloadHash = passwordEncoder.encode(payloadDigest).getBytes(StandardCharsets.UTF_8);
        int createdIdempotencyRow = jdbc.sql("""
                INSERT INTO claves_idempotencia_registro
                    (id, scope_hash, key_hash, payload_hash, response_json, expires_at)
                VALUES (:id, :scopeHash, :keyHash, :payloadHash, NULL, :expiresAt)
                ON CONFLICT (scope_hash, key_hash) DO NOTHING
                """)
                .param("id", crypto.uuid())
                .param("scopeHash", scopeHash)
                .param("keyHash", keyHash)
                .param("payloadHash", payloadHash)
                .param("expiresAt", Timestamp.from(Instant.now().plus(Duration.ofDays(30))))
                .update();

        List<IdempotencyRow> existingRows = jdbc.sql("""
                SELECT payload_hash, response_json::text AS response_json, expires_at
                FROM claves_idempotencia_registro
                WHERE scope_hash = :scopeHash AND key_hash = :keyHash
                FOR UPDATE
                """)
                .param("scopeHash", scopeHash)
                .param("keyHash", keyHash)
                .query((rs, rowNum) -> new IdempotencyRow(
                        rs.getBytes("payload_hash"),
                        rs.getString("response_json"),
                        rs.getTimestamp("expires_at").toInstant()))
                .list();
        if (!existingRows.isEmpty()) {
            IdempotencyRow existing = existingRows.get(0);
            if (!passwordEncoder.matches(payloadDigest, new String(existing.payloadHash(), StandardCharsets.UTF_8))) {
                throw new IdentityException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED", "Idempotency-Key was used with a different request");
            }
            if (createdIdempotencyRow == 0
                    && (existing.responseJson() == null || !existing.expiresAt().isAfter(Instant.now()))) {
                throw new IdentityException(HttpStatus.CONFLICT, "IDEMPOTENCY_RESULT_EXPIRED", "The operation cannot be replayed");
            }
            if (createdIdempotencyRow == 0) {
                return parseRegisterResponse(existing.responseJson());
            }
        }

        registerRateLimiter.checkAndRecord(normalizedEmail, clientIp);

        boolean emailExists = usuarioRepository.findByEmailNormalized(normalizedEmail).isPresent();
        if (emailExists) {
            throw new IdentityException(HttpStatus.CONFLICT, "EMAIL_ALREADY_REGISTERED", "Email is already registered");
        }

        UUID userId = crypto.uuid();
        UUID tenantId = crypto.uuid();
        Instant now = Instant.now();
        try {
            usuarioRepository.saveAndFlush(new UsuarioEntity(
                    userId,
                    request.names().trim(),
                    request.surnames().trim(),
                    request.email().trim(),
                    normalizedEmail,
                    passwordEncoder.encode(request.password()),
                    "PENDIENTE_VERIFICACION",
                    now));
        } catch (DataIntegrityViolationException exception) {
            throw new IdentityException(HttpStatus.CONFLICT, "EMAIL_ALREADY_REGISTERED", "Email is already registered");
        }
        entityManager.persist(new Configuracion2faEntity(userId, now));
        entityManager.persist(new NegocioEntity(tenantId, userId, request.businessName().trim(), now));
        entityManager.flush();
        jdbc.sql("""
                INSERT INTO miembros_negocio (tenant_id, usuario_id)
                VALUES (:tenantId, :userId)
                """)
                .param("tenantId", tenantId)
                .param("userId", userId)
                .update();

        createChallenge(userId, tenantId, "EMAIL_VERIFY", request.email().trim(), null, null, now, correlationId);
        audit(tenantId, userId, "OWNER_REGISTERED", "SUCCESS", correlationId);

        RegisterResponse response = new RegisterResponse(userId, tenantId, "PENDIENTE_VERIFICACION", true);
        String responseJson = registerResponseJson(response);
        jdbc.sql("""
                UPDATE claves_idempotencia_registro
                SET response_json = CAST(:responseJson AS jsonb)
                WHERE scope_hash = :scopeHash AND key_hash = :keyHash
                """)
                .param("scopeHash", scopeHash)
                .param("keyHash", keyHash)
                .param("responseJson", responseJson)
                .update();
        return response;
    }

    @Transactional(noRollbackFor = IdentityException.class)
    public AuthResult login(LoginRequest request, String clientIp, UUID correlationId) {
        String normalizedEmail = normalizeEmail(request.email());
        byte[] identifierHash = crypto.sha256(normalizedEmail);
        lockLoginAttempts(identifierHash);
        if (isLoginBlocked(identifierHash)) {
            throw new IdentityException(HttpStatus.LOCKED, "LOGIN_TEMPORARILY_BLOCKED", "Login is temporarily blocked");
        }

        UserRow user = findUserByEmail(normalizedEmail);
        if (user == null || !passwordEncoder.matches(request.password(), user.passwordHash())
                || !"ACTIVO".equals(user.userStatus())
                || !List.of("ACTIVO", "PAUSADO").contains(user.businessStatus())) {
            recordAccessAttempt(identifierHash, user == null ? null : user.userId(), clientIp, "LOGIN_FAILED");
            audit(user == null ? null : user.tenantId(), user == null ? null : user.userId(),
                    "LOGIN_FAILED", "FAILURE", correlationId);
            if (isLoginBlocked(identifierHash)) {
                throw new IdentityException(HttpStatus.LOCKED, "LOGIN_TEMPORARILY_BLOCKED", "Login is temporarily blocked");
            }
            throw new IdentityException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Email or password is invalid");
        }
        recordAccessAttempt(identifierHash, user.userId(), clientIp, "LOGIN_SUCCEEDED");

        jdbc.sql("SELECT id FROM usuarios WHERE id = :id FOR UPDATE")
                .param("id", user.userId())
                .query(UUID.class)
                .single();

        if (user.twoFactorEnabled()) {
            List<SessionView> sessions = activeSessions(user);
            validateDeviceSelection(user, request.sessionToRevokeId(), sessions);
            UUID challengeId = createChallenge(
                    user.userId(), user.tenantId(), "LOGIN_2FA", user.email(),
                    request.sessionToRevokeId(), request.deviceLabel(), Instant.now(), correlationId).id();
            LoginResponse response = new LoginResponse(
                    user.view(), user.businessView(), null, false, true, challengeId);
            audit(user.tenantId(), user.userId(), "LOGIN_2FA_CHALLENGE_CREATED", "SUCCESS", correlationId);
            return new AuthResult(response, null);
        }
        SessionCookie cookie = createSession(user, request.deviceLabel(), request.sessionToRevokeId());
        LoginResponse response = new LoginResponse(
                user.view(), user.businessView(), sessionView(cookie), true, false, null);
        audit(user.tenantId(), user.userId(), "LOGIN_SUCCEEDED", "SUCCESS", correlationId);
        return new AuthResult(response, cookie);
    }

    @Transactional
    public void logout(IdentityPrincipal principal) {
        jdbc.sql("""
                UPDATE dispositivos
                SET revocado_at = now()
                WHERE id = (
                    SELECT dispositivo_id FROM sesiones_usuario
                    WHERE id = :sessionId AND tenant_id = :tenantId AND usuario_id = :userId
                )
                """)
                .param("sessionId", principal.sessionId())
                .param("tenantId", principal.tenantId())
                .param("userId", principal.userId())
                .update();
        jdbc.sql("""
                UPDATE sesiones_usuario
                SET estado = 'REVOCADA', revocada_at = now(), motivo_revocacion = 'LOGOUT'
                WHERE id = :sessionId AND tenant_id = :tenantId AND usuario_id = :userId AND estado = 'ACTIVA'
                """)
                .param("sessionId", principal.sessionId())
                .param("tenantId", principal.tenantId())
                .param("userId", principal.userId())
                .update();
        audit(principal.tenantId(), principal.userId(), "LOGOUT", "SUCCESS", UUID.randomUUID());
    }

    @Transactional(readOnly = true)
    public PageResponse<SessionView> listSessions(
            IdentityPrincipal principal, int page, int size, String sort) {
        if (page < 0 || !List.of(10, 25, 50, 100).contains(size)) {
            throw new IdentityException(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION", "Page or size is invalid");
        }
        String orderBy = switch (sort) {
            case "createdAt,asc" -> "creada_at ASC";
            case "createdAt,desc" -> "creada_at DESC";
            case "lastActivityAt,asc" -> "ultima_actividad_at ASC";
            case "lastActivityAt,desc" -> "ultima_actividad_at DESC";
            default -> throw new IdentityException(HttpStatus.BAD_REQUEST, "INVALID_SORT", "Session sort is invalid");
        };
        long totalItems = jdbc.sql("""
                SELECT count(*) FROM sesiones_usuario
                WHERE tenant_id = :tenantId AND usuario_id = :userId AND estado = 'ACTIVA'
                  AND expira_at > now() AND ultima_actividad_at > now() - interval '7 days'
                """)
                .param("tenantId", principal.tenantId())
                .param("userId", principal.userId())
                .query(Long.class)
                .single();
        List<SessionView> sessions = jdbc.sql("""
                SELECT id, device_label, creada_at, ultima_actividad_at, expira_at
                FROM sesiones_usuario
                WHERE tenant_id = :tenantId AND usuario_id = :userId AND estado = 'ACTIVA'
                  AND expira_at > now() AND ultima_actividad_at > now() - interval '7 days'
                ORDER BY %s
                LIMIT :limit OFFSET :offset
                """.formatted(orderBy))
                .param("tenantId", principal.tenantId())
                .param("userId", principal.userId())
                .param("limit", size)
                .param("offset", (long) page * size)
                .query((rs, rowNum) -> new SessionView(
                        rs.getObject("id", UUID.class),
                        rs.getString("device_label"),
                        rs.getTimestamp("creada_at").toInstant(),
                        rs.getTimestamp("ultima_actividad_at").toInstant(),
                        rs.getTimestamp("expira_at").toInstant(),
                        principal.sessionId().equals(rs.getObject("id", UUID.class))))
                .list();
        int totalPages = totalItems == 0 ? 0 : (int) ((totalItems + size - 1) / size);
        return new PageResponse<>(sessions, page, size, totalItems, totalPages, sort);
    }

    @Transactional
    public void revokeSession(IdentityPrincipal principal, UUID sessionId) {
        List<RevocableSession> rows = jdbc.sql("""
                SELECT dispositivo_id, estado
                FROM sesiones_usuario
                WHERE id = :sessionId AND tenant_id = :tenantId AND usuario_id = :userId
                FOR UPDATE
                """)
                .param("sessionId", sessionId)
                .param("tenantId", principal.tenantId())
                .param("userId", principal.userId())
                .query((rs, rowNum) -> new RevocableSession(
                        rs.getObject("dispositivo_id", UUID.class), rs.getString("estado")))
                .list();
        if (rows.isEmpty()) {
            throw new IdentityException(HttpStatus.NOT_FOUND, "SESSION_NOT_FOUND", "Session was not found");
        }
        RevocableSession session = rows.get(0);
        if ("ACTIVA".equals(session.state())) {
            jdbc.sql("""
                    UPDATE sesiones_usuario
                    SET estado = 'REVOCADA', revocada_at = now(), motivo_revocacion = 'OWNER_REQUEST'
                    WHERE id = :sessionId AND tenant_id = :tenantId AND usuario_id = :userId AND estado = 'ACTIVA'
                    """)
                    .param("sessionId", sessionId)
                    .param("tenantId", principal.tenantId())
                    .param("userId", principal.userId())
                    .update();
            jdbc.sql("UPDATE dispositivos SET revocado_at = now() WHERE id = :deviceId")
                    .param("deviceId", session.deviceId())
                    .update();
            audit(principal.tenantId(), principal.userId(), "SESSION_REVOKED", "SUCCESS", UUID.randomUUID());
        }
    }

    @Transactional
    public void closeOtherSessions(IdentityPrincipal principal) {
        int revoked = jdbc.sql("""
                UPDATE sesiones_usuario
                SET estado = 'REVOCADA', revocada_at = now(), motivo_revocacion = 'CLOSE_OTHERS'
                WHERE tenant_id = :tenantId AND usuario_id = :userId
                  AND id <> :currentSessionId AND estado = 'ACTIVA'
                """)
                .param("tenantId", principal.tenantId())
                .param("userId", principal.userId())
                .param("currentSessionId", principal.sessionId())
                .update();
        jdbc.sql("""
                UPDATE dispositivos d
                SET revocado_at = now()
                FROM sesiones_usuario s
                WHERE d.id = s.dispositivo_id AND s.tenant_id = :tenantId AND s.usuario_id = :userId
                  AND s.id <> :currentSessionId AND s.motivo_revocacion = 'CLOSE_OTHERS'
                  AND d.revocado_at IS NULL
                """)
                .param("tenantId", principal.tenantId())
                .param("userId", principal.userId())
                .param("currentSessionId", principal.sessionId())
                .update();
        if (revoked > 0) {
            audit(principal.tenantId(), principal.userId(), "OTHER_SESSIONS_REVOKED", "SUCCESS", UUID.randomUUID());
        }
    }

    public BusinessView getBusiness(IdentityPrincipal principal) {
        return negocioRepository.findByIdAndPropietarioUsuarioId(
                        principal.tenantId(), principal.userId())
                .map(IdentityService::businessView)
                .orElseThrow(() -> new IdentityException(HttpStatus.NOT_FOUND, "BUSINESS_NOT_FOUND", "Business was not found"));
    }

    @Transactional
    public BusinessView updateBusiness(
            IdentityPrincipal principal, BusinessUpdateRequest request, UUID correlationId) {
        NegocioEntity business = negocioRepository.findOwnedForUpdate(
                        principal.tenantId(), principal.userId())
                .orElseThrow(() -> new IdentityException(HttpStatus.NOT_FOUND, "BUSINESS_NOT_FOUND", "Business was not found"));
        BusinessView current = businessView(business);
        if (current.version() != request.version()) {
            throw new IdentityException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "Business was changed by another request");
        }
        if (!"ACTIVO".equals(current.status())) {
            throw new IdentityException(HttpStatus.CONFLICT, "BUSINESS_NOT_ACTIVE", "Business cannot be changed in its current state");
        }
        if (request.name() == null && request.timeZone() == null
                && request.color() == null && request.logoFileId() == null) {
            throw new IdentityException(HttpStatus.BAD_REQUEST, "EMPTY_UPDATE", "At least one business field is required");
        }
        if (request.name() != null && request.name().isBlank()) {
            throw new IdentityException(HttpStatus.BAD_REQUEST, "INVALID_BUSINESS_NAME", "Business name cannot be blank");
        }
        if (request.logoFileId() != null) {
            throw new IdentityException(HttpStatus.UNPROCESSABLE_ENTITY, "FILE_RESOURCE_UNAVAILABLE", "Logo files are not available in this stage");
        }
        String timeZone = current.timeZone();
        if (request.timeZone() != null) {
            try {
                timeZone = ZoneId.of(request.timeZone()).getId();
            } catch (java.time.DateTimeException exception) {
                throw new IdentityException(HttpStatus.BAD_REQUEST, "INVALID_TIME_ZONE", "Time zone must be a valid IANA zone");
            }
        }
        String name = request.name() == null ? current.name() : request.name().trim();
        business.update(name, timeZone, request.color(), Instant.now());
        entityManager.flush();
        audit(principal.tenantId(), principal.userId(), "BUSINESS_UPDATED", "SUCCESS", correlationId);
        return businessView(business);
    }

    @Transactional
    public BusinessView pauseBusiness(
            IdentityPrincipal principal, BusinessPauseRequest request, String idempotencyKey, UUID correlationId) {
        String path = "/api/v1/business/pause";
        String responseJson = beginBusinessIdempotency(
                principal, "POST", path, idempotencyKey, "reason\u0000" + request.reason().trim());
        if (responseJson != null) {
            return parseBusinessView(responseJson);
        }

        BusinessView before = getBusinessForUpdate(principal);
        if (!"ACTIVO".equals(before.status())) {
            throw new IdentityException(HttpStatus.CONFLICT, "INVALID_BUSINESS_TRANSITION", "Only an active business can be paused");
        }
        NegocioEntity business = requireBusinessForUpdate(principal);
        business.pause(Instant.now());
        entityManager.flush();
        BusinessView after = businessView(business);
        auditBusinessTransition(
                principal, "BUSINESS_PAUSED", request.reason().trim(), before, after, correlationId);
        completeBusinessIdempotency(principal, "POST", path, idempotencyKey, after);
        return after;
    }

    @Transactional
    public BusinessView reactivateBusiness(
            IdentityPrincipal principal,
            BusinessReactivateRequest request,
            String idempotencyKey,
            UUID correlationId) {
        if (!Boolean.TRUE.equals(request.confirmation())) {
            throw new IdentityException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "REACTIVATION_CONFIRMATION_REQUIRED",
                    "Explicit confirmation is required");
        }
        String path = "/api/v1/business/reactivate";
        String responseJson = beginBusinessIdempotency(
                principal, "POST", path, idempotencyKey, "confirmation\u0000true");
        if (responseJson != null) {
            return parseBusinessView(responseJson);
        }

        BusinessView before = getBusinessForUpdate(principal);
        if (!"PAUSADO".equals(before.status())) {
            throw new IdentityException(
                    HttpStatus.CONFLICT,
                    "INVALID_BUSINESS_TRANSITION",
                    "Only a paused business can be reactivated");
        }
        NegocioEntity business = requireBusinessForUpdate(principal);
        business.reactivate(Instant.now());
        entityManager.flush();
        BusinessView after = businessView(business);
        auditBusinessTransition(principal, "BUSINESS_REACTIVATED", null, before, after, correlationId);
        completeBusinessIdempotency(principal, "POST", path, idempotencyKey, after);
        return after;
    }

    private BusinessView getBusinessForUpdate(IdentityPrincipal principal) {
        return businessView(requireBusinessForUpdate(principal));
    }

    private NegocioEntity requireBusinessForUpdate(IdentityPrincipal principal) {
        return negocioRepository.findOwnedForUpdate(principal.tenantId(), principal.userId())
                .orElseThrow(() -> new IdentityException(
                        HttpStatus.NOT_FOUND, "BUSINESS_NOT_FOUND", "Business was not found"));
    }

    private String beginBusinessIdempotency(
            IdentityPrincipal principal, String method, String path, String key, String payload) {
        if (key == null || key.isBlank() || key.length() > 200) {
            throw new IdentityException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key is required");
        }
        byte[] keyHash = crypto.sha256(key);
        byte[] payloadHash = crypto.sha256(payload);
        int inserted = jdbc.sql("""
                INSERT INTO claves_idempotencia_negocio
                    (id, tenant_id, usuario_id, metodo, ruta, key_hash, payload_hash, expires_at)
                VALUES (:id, :tenantId, :userId, :method, :path, :keyHash, :payloadHash, :expiresAt)
                ON CONFLICT (tenant_id, usuario_id, metodo, ruta, key_hash) DO NOTHING
                """)
                .param("id", crypto.uuid())
                .param("tenantId", principal.tenantId())
                .param("userId", principal.userId())
                .param("method", method)
                .param("path", path)
                .param("keyHash", keyHash)
                .param("payloadHash", payloadHash)
                .param("expiresAt", Timestamp.from(Instant.now().plus(Duration.ofDays(30))))
                .update();
        BusinessIdempotencyRow existing = jdbc.sql("""
                SELECT payload_hash, response_json::text AS response_json, expires_at
                FROM claves_idempotencia_negocio
                WHERE tenant_id = :tenantId AND usuario_id = :userId
                  AND metodo = :method AND ruta = :path AND key_hash = :keyHash
                FOR UPDATE
                """)
                .param("tenantId", principal.tenantId())
                .param("userId", principal.userId())
                .param("method", method)
                .param("path", path)
                .param("keyHash", keyHash)
                .query((rs, rowNum) -> new BusinessIdempotencyRow(
                        rs.getBytes("payload_hash"),
                        rs.getString("response_json"),
                        rs.getTimestamp("expires_at").toInstant()))
                .single();
        if (!MessageDigest.isEqual(payloadHash, existing.payloadHash())) {
            throw new IdentityException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED", "Idempotency-Key was used with a different request");
        }
        if (inserted == 0) {
            if (existing.responseJson() == null || !existing.expiresAt().isAfter(Instant.now())) {
                throw new IdentityException(HttpStatus.CONFLICT, "IDEMPOTENCY_RESULT_EXPIRED", "The operation cannot be replayed");
            }
            return existing.responseJson();
        }
        return null;
    }

    private void completeBusinessIdempotency(
            IdentityPrincipal principal, String method, String path, String key, BusinessView response) {
        jdbc.sql("""
                UPDATE claves_idempotencia_negocio
                SET response_status = 200, response_json = CAST(:responseJson AS jsonb)
                WHERE tenant_id = :tenantId AND usuario_id = :userId
                  AND metodo = :method AND ruta = :path AND key_hash = :keyHash
                """)
                .param("responseJson", writeBusinessView(response))
                .param("tenantId", principal.tenantId())
                .param("userId", principal.userId())
                .param("method", method)
                .param("path", path)
                .param("keyHash", crypto.sha256(key))
                .update();
    }

    private void auditBusinessTransition(
            IdentityPrincipal principal,
            String action,
            String reason,
            BusinessView before,
            BusinessView after,
            UUID correlationId) {
        jdbc.sql("""
                INSERT INTO registros_auditoria_identidad
                    (id, tenant_id, user_id, accion, resultado, correlation_id,
                     datos_antes, datos_despues, motivo)
                VALUES (:id, :tenantId, :userId, :action, 'SUCCESS', :correlationId,
                        CAST(:before AS jsonb), CAST(:after AS jsonb), :reason)
                """)
                .param("id", crypto.uuid())
                .param("tenantId", principal.tenantId())
                .param("userId", principal.userId())
                .param("action", action)
                .param("correlationId", correlationId == null ? UUID.randomUUID() : correlationId)
                .param("before", writeBusinessView(before))
                .param("after", writeBusinessView(after))
                .param("reason", reason)
                .update();
    }

    private String writeBusinessView(BusinessView business) {
        try {
            return objectMapper.writeValueAsString(business);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Business response serialization failed", exception);
        }
    }

    private BusinessView parseBusinessView(String json) {
        try {
            return objectMapper.readValue(json, BusinessView.class);
        } catch (JacksonException exception) {
            throw new IdentityException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "IDEMPOTENCY_RESULT_INVALID",
                    "Stored operation result is invalid");
        }
    }

    @Transactional(noRollbackFor = IdentityException.class)
    public VerificationResponse verifyEmail(VerificationRequest request, UUID correlationId) {
        ChallengeRow challenge = loadChallenge(request.challengeId(), "EMAIL_VERIFY", null);
        verifyChallengeCode(challenge, request.code());
        UsuarioEntity user = usuarioRepository.findById(challenge.userId())
                .orElseThrow(() -> new IdentityException(
                        HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User was not found"));
        if ("PENDIENTE_VERIFICACION".equals(user.getEstado())) {
            user.verifyEmail(Instant.now());
        }
        markChallengeUsed(challenge.id());
        audit(challenge.tenantId(), challenge.userId(), "EMAIL_VERIFIED", "SUCCESS", correlationId);
        return new VerificationResponse(true);
    }

    @Transactional(noRollbackFor = IdentityException.class)
    public void resendEmailVerification(String email, String clientIp, UUID correlationId) {
        String normalizedEmail = normalizeEmail(email);
        byte[] identifierHash = crypto.sha256(normalizedEmail);
        long requests = accessCount(identifierHash, "VERIFICATION_RESEND", ATTEMPT_WINDOW);
        if (requests >= 5 || accessCount(identifierHash, "VERIFICATION_RESEND", Duration.ofSeconds(60)) >= 1) {
            throw new IdentityException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "VERIFICATION_RATE_LIMITED",
                    "Verification requests are temporarily limited");
        }
        recordAccessAttempt(identifierHash, null, clientIp, "VERIFICATION_RESEND");
        UserRow user = findUserByEmail(normalizedEmail);
        if (user != null && user.emailVerifiedAt() == null && "PENDIENTE_VERIFICACION".equals(user.userStatus())) {
            createChallenge(
                    user.userId(), user.tenantId(), "EMAIL_VERIFY", user.email(),
                    null, null, Instant.now(), correlationId);
            audit(user.tenantId(), user.userId(), "EMAIL_VERIFICATION_RESENT", "SUCCESS", correlationId);
        }
    }

    @Transactional
    public void requestPasswordRecovery(PasswordRecoveryRequest request, String clientIp, UUID correlationId) {
        String normalizedEmail = normalizeEmail(request.email());
        byte[] identifierHash = crypto.sha256(normalizedEmail);
        long requests = accessCount(identifierHash, "RECOVERY_REQUEST", ATTEMPT_WINDOW);
        if (requests >= 5) {
            throw new IdentityException(HttpStatus.TOO_MANY_REQUESTS, "RECOVERY_RATE_LIMITED", "Recovery requests are temporarily limited");
        }
        recordAccessAttempt(identifierHash, null, clientIp, "RECOVERY_REQUEST");
        UserRow user = findUserByEmail(normalizedEmail);
        if (user != null && user.emailVerifiedAt() != null && "ACTIVO".equals(user.userStatus())) {
            String token = crypto.randomToken(32);
            UUID tokenId = crypto.uuid();
            Instant expiresAt = Instant.now().plus(RESET_TTL);
            jdbc.sql("""
                    INSERT INTO tokens_restauracion_password (id, user_id, token_hash, expira_at, correlation_id)
                    VALUES (:id, :userId, :tokenHash, :expiresAt, :correlationId)
                    """)
                    .param("id", tokenId)
                    .param("userId", user.userId())
                    .param("tokenHash", crypto.sha256(token))
                    .param("expiresAt", Timestamp.from(expiresAt))
                    .param("correlationId", correlationId)
                    .update();
            outbox.enqueue(
                    user.tenantId(), user.userId(), "PASSWORD_RESET", user.email(),
                    "Restablecimiento de contraseña",
                    "Usa este token de un solo uso para restablecer tu contraseña: " + token,
                    expiresAt, correlationId);
            audit(user.tenantId(), user.userId(), "PASSWORD_RECOVERY_REQUESTED", "SUCCESS", correlationId);
        }
    }

    @Transactional
    public void resetPassword(PasswordResetRequest request, UUID correlationId) {
        byte[] tokenHash = crypto.sha256(request.token());
        List<ResetRow> rows = jdbc.sql("""
                SELECT id, user_id, expira_at, usado_at, revocado_at
                FROM tokens_restauracion_password
                WHERE token_hash = :tokenHash
                FOR UPDATE
                """)
                .param("tokenHash", tokenHash)
                .query((rs, rowNum) -> new ResetRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getTimestamp("expira_at").toInstant(),
                        rs.getTimestamp("usado_at") == null ? null : rs.getTimestamp("usado_at").toInstant(),
                        rs.getTimestamp("revocado_at") == null ? null : rs.getTimestamp("revocado_at").toInstant()))
                .list();
        if (rows.isEmpty() || rows.get(0).usedAt() != null || rows.get(0).revokedAt() != null) {
            throw new IdentityException(HttpStatus.UNPROCESSABLE_ENTITY, "RESET_TOKEN_INVALID", "Reset token is invalid");
        }
        ResetRow token = rows.get(0);
        if (!token.expiresAt().isAfter(Instant.now())) {
            throw new IdentityException(HttpStatus.GONE, "RESET_TOKEN_EXPIRED", "Reset token has expired");
        }
        UsuarioEntity userAccount = usuarioRepository.findById(token.userId())
                .orElseThrow(() -> new IdentityException(
                        HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User was not found"));
        userAccount.changePassword(passwordEncoder.encode(request.newPassword()), Instant.now());
        jdbc.sql("UPDATE tokens_restauracion_password SET usado_at = now() WHERE id = :id")
                .param("id", token.id())
                .update();
        jdbc.sql("""
                UPDATE dispositivos
                SET revocado_at = now()
                WHERE id IN (SELECT dispositivo_id FROM sesiones_usuario WHERE usuario_id = :userId AND estado = 'ACTIVA')
                """)
                .param("userId", token.userId())
                .update();
        jdbc.sql("""
                UPDATE sesiones_usuario
                SET estado = 'REVOCADA', revocada_at = now(), motivo_revocacion = 'PASSWORD_RESET'
                WHERE usuario_id = :userId AND estado = 'ACTIVA'
                """)
                .param("userId", token.userId())
                .update();
        UserRow user = findUserById(token.userId());
        audit(user.tenantId(), user.userId(), "PASSWORD_RESET", "SUCCESS", correlationId);
    }

    @Transactional(noRollbackFor = IdentityException.class)
    public SecondFactorAuthResult verifySecondFactor(SecondFactorEnrollmentConfirmRequest request, UUID correlationId) {
        ChallengeRow challenge = loadChallenge(request.challengeId(), "LOGIN_2FA", null);
        verifyChallengeCode(challenge, request.code());
        UserRow user = findUserById(challenge.userId());
        SessionCookie cookie = createSession(user, challenge.deviceLabel(), challenge.sessionToRevokeId());
        markChallengeUsed(challenge.id());
        audit(user.tenantId(), user.userId(), "LOGIN_2FA_SUCCEEDED", "SUCCESS", correlationId);
        return new SecondFactorAuthResult(
                new SecondFactorResponse(true, user.view(), user.businessView(), sessionView(cookie), true),
                cookie);
    }

    @Transactional
    public SecondFactorEnrollmentView startTwoFactorEnrollment(IdentityPrincipal principal, UUID correlationId) {
        UserRow user = findUserById(principal.userId());
        if (user.emailVerifiedAt() == null) {
            throw new IdentityException(HttpStatus.FORBIDDEN, "EMAIL_VERIFICATION_REQUIRED", "A verified email is required");
        }
        ChallengeCreated challenge = createChallenge(
                user.userId(), user.tenantId(), "ENROLL_2FA", user.email(), null, null, Instant.now(), correlationId);
        return new SecondFactorEnrollmentView(challenge.id(), challenge.expiresAt());
    }

    @Transactional(noRollbackFor = IdentityException.class)
    public SecondFactorView confirmTwoFactorEnrollment(
            IdentityPrincipal principal, SecondFactorEnrollmentConfirmRequest request, UUID correlationId) {
        ChallengeRow challenge = loadChallenge(request.challengeId(), "ENROLL_2FA", principal.userId());
        verifyChallengeCode(challenge, request.code());
        markChallengeUsed(challenge.id());
        Instant now = Instant.now();
        requireTwoFactorConfig(principal.userId()).enable(now);
        audit(principal.tenantId(), principal.userId(), "TWO_FACTOR_ENABLED", "SUCCESS", correlationId);
        return new SecondFactorView(true, now);
    }

    @Transactional(noRollbackFor = IdentityException.class)
    public SecondFactorEnrollmentView startTwoFactorDisable(
            IdentityPrincipal principal, SecondFactorDisableChallengeRequest request, UUID correlationId) {
        UserRow user = findUserById(principal.userId());
        if (!passwordEncoder.matches(request.password(), user.passwordHash())) {
            audit(user.tenantId(), user.userId(), "TWO_FACTOR_DISABLE_AUTH_FAILED", "FAILURE", correlationId);
            throw new IdentityException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Password is invalid");
        }
        if (!user.twoFactorEnabled()) {
            throw new IdentityException(HttpStatus.CONFLICT, "TWO_FACTOR_NOT_ENABLED", "Two-factor authentication is not enabled");
        }
        ChallengeCreated challenge = createChallenge(
                user.userId(), user.tenantId(), "DISABLE_2FA", user.email(), null, null, Instant.now(), correlationId);
        return new SecondFactorEnrollmentView(challenge.id(), challenge.expiresAt());
    }

    @Transactional(noRollbackFor = IdentityException.class)
    public void disableTwoFactor(IdentityPrincipal principal, SecondFactorDisableRequest request, UUID correlationId) {
        ChallengeRow challenge = loadChallenge(request.challengeId(), "DISABLE_2FA", principal.userId());
        verifyChallengeCode(challenge, request.code());
        markChallengeUsed(challenge.id());
        requireTwoFactorConfig(principal.userId()).disable(Instant.now());
        audit(principal.tenantId(), principal.userId(), "TWO_FACTOR_DISABLED", "SUCCESS", correlationId);
    }

    public SessionView activeSession(UUID sessionId, UUID tenantId) {
        return jdbc.sql("""
                SELECT id, device_label, creada_at, ultima_actividad_at, expira_at
                FROM sesiones_usuario
                WHERE id = :id AND tenant_id = :tenantId AND estado = 'ACTIVA'
                """)
                .param("id", sessionId)
                .param("tenantId", tenantId)
                .query((rs, rowNum) -> new SessionView(
                        rs.getObject("id", UUID.class),
                        rs.getString("device_label"),
                        rs.getTimestamp("creada_at").toInstant(),
                        rs.getTimestamp("ultima_actividad_at").toInstant(),
                        rs.getTimestamp("expira_at").toInstant(),
                        true))
                .list()
                .stream()
                .findFirst()
                .orElse(null);
    }

    private ChallengeCreated createChallenge(
            UUID userId,
            UUID tenantId,
            String purpose,
            String email,
            UUID sessionToRevokeId,
            String deviceLabel,
            Instant now,
            UUID correlationId) {
        long recentRequests = jdbc.sql("""
                SELECT count(*) FROM verificaciones_cuenta
                WHERE user_id = :userId AND created_at >= :since
                """)
                .param("userId", userId)
                .param("since", Timestamp.from(now.minus(ATTEMPT_WINDOW)))
                .query(Long.class)
                .single();
        if (recentRequests >= 5) {
            throw new IdentityException(HttpStatus.TOO_MANY_REQUESTS, "VERIFICATION_RATE_LIMITED", "Verification requests are temporarily limited");
        }
        boolean cooldown = !jdbc.sql("""
                SELECT id FROM verificaciones_cuenta
                WHERE user_id = :userId AND proposito = :purpose
                  AND created_at >= :cooldownSince
                LIMIT 1
                """)
                .param("userId", userId)
                .param("purpose", purpose)
                .param("cooldownSince", Timestamp.from(now.minusSeconds(60)))
                .query(UUID.class)
                .list()
                .isEmpty();
        if (cooldown) {
            throw new IdentityException(HttpStatus.TOO_MANY_REQUESTS, "VERIFICATION_COOLDOWN", "Wait before requesting another verification code");
        }
        jdbc.sql("""
                UPDATE verificaciones_cuenta
                SET estado = 'REVOCADA'
                WHERE user_id = :userId AND proposito = :purpose AND estado = 'PENDIENTE'
                """)
                .param("userId", userId)
                .param("purpose", purpose)
                .update();

        UUID challengeId = crypto.uuid();
        String code = crypto.otp();
        Instant expiresAt = now.plus(CHALLENGE_TTL);
        jdbc.sql("""
                INSERT INTO verificaciones_cuenta
                    (id, user_id, tenant_id, proposito, destino_hash, codigo_hash,
                     session_to_revoke_id, device_label, expira_at)
                VALUES (:id, :userId, :tenantId, :purpose, :destinationHash, :codeHash,
                        :sessionToRevokeId, :deviceLabel, :expiresAt)
                """)
                .param("id", challengeId)
                .param("userId", userId)
                .param("tenantId", tenantId)
                .param("purpose", purpose)
                .param("destinationHash", crypto.sha256(normalizeEmail(email)))
                .param("codeHash", passwordEncoder.encode(code))
                .param("sessionToRevokeId", sessionToRevokeId)
                .param("deviceLabel", deviceLabel)
                .param("expiresAt", Timestamp.from(expiresAt))
                .update();
        outbox.enqueue(
                tenantId, userId, purpose, email,
                purpose.equals("EMAIL_VERIFY") ? "Verifica tu correo" : "Código de seguridad",
                "Tu código es " + code + ". Vence en 5 minutos.",
                expiresAt, correlationId);
        return new ChallengeCreated(challengeId, expiresAt);
    }

    private ChallengeRow loadChallenge(UUID challengeId, String purpose, UUID userId) {
        String query = """
                SELECT id, user_id, tenant_id, proposito, codigo_hash, session_to_revoke_id,
                       device_label, expira_at, intentos, estado
                FROM verificaciones_cuenta
                WHERE id = :id AND proposito = :purpose
                """ + (userId == null ? "" : " AND user_id = :userId ") + " FOR UPDATE";
        JdbcClient.StatementSpec statement = jdbc.sql(query)
                .param("id", challengeId)
                .param("purpose", purpose);
        if (userId != null) {
            statement.param("userId", userId);
        }
        List<ChallengeRow> rows = statement
                .query((rs, rowNum) -> new ChallengeRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("tenant_id", UUID.class),
                        rs.getString("proposito"),
                        rs.getString("codigo_hash"),
                        rs.getObject("session_to_revoke_id", UUID.class),
                        rs.getString("device_label"),
                        rs.getTimestamp("expira_at").toInstant(),
                        rs.getInt("intentos"),
                        rs.getString("estado")))
                .list();
        if (rows.isEmpty()) {
            throw new IdentityException(HttpStatus.NOT_FOUND, "CHALLENGE_NOT_FOUND", "Verification challenge was not found");
        }
        ChallengeRow challenge = rows.get(0);
        if (!"PENDIENTE".equals(challenge.state()) || challenge.attempts() >= 5) {
            throw new IdentityException(HttpStatus.UNPROCESSABLE_ENTITY, "CHALLENGE_INVALID", "Verification challenge is invalid");
        }
        if (!challenge.expiresAt().isAfter(Instant.now())) {
            jdbc.sql("UPDATE verificaciones_cuenta SET estado = 'EXPIRADA' WHERE id = :id")
                    .param("id", challenge.id())
                    .update();
            throw new IdentityException(HttpStatus.GONE, "VERIFICATION_EXPIRED", "Verification challenge has expired");
        }
        return challenge;
    }

    private void verifyChallengeCode(ChallengeRow challenge, String code) {
        if (!passwordEncoder.matches(code, challenge.codeHash())) {
            int attempts = challenge.attempts() + 1;
            jdbc.sql("""
                    UPDATE verificaciones_cuenta
                    SET intentos = :attempts,
                        estado = CASE WHEN :attempts >= 5 THEN 'BLOQUEADA' ELSE estado END
                    WHERE id = :id
                    """)
                    .param("attempts", attempts)
                    .param("id", challenge.id())
                    .update();
            audit(
                    challenge.tenantId(),
                    challenge.userId(),
                    challenge.purpose() + "_CODE_REJECTED",
                    "FAILURE",
                    UUID.randomUUID());
            throw new IdentityException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_VERIFICATION_CODE", "Verification code is invalid");
        }
    }

    private void markChallengeUsed(UUID id) {
        jdbc.sql("UPDATE verificaciones_cuenta SET estado = 'USADA', usado_at = now() WHERE id = :id")
                .param("id", id)
                .update();
    }

    private SessionCookie createSession(UserRow user, String deviceLabel, UUID sessionToRevokeId) {
        jdbc.sql("SELECT id FROM usuarios WHERE id = :id FOR UPDATE")
                .param("id", user.userId())
                .query(UUID.class)
                .single();
        List<SessionView> sessions = activeSessions(user);
        validateDeviceSelection(user, sessionToRevokeId, sessions);
        if (sessionToRevokeId != null) {
            int revoked = jdbc.sql("""
                    UPDATE sesiones_usuario
                    SET estado = 'REVOCADA', revocada_at = now(), motivo_revocacion = 'DEVICE_LIMIT'
                    WHERE id = :sessionId AND tenant_id = :tenantId AND usuario_id = :userId AND estado = 'ACTIVA'
                    """)
                    .param("sessionId", sessionToRevokeId)
                    .param("tenantId", user.tenantId())
                    .param("userId", user.userId())
                    .update();
            if (revoked != 1) {
                throw new IdentityException(HttpStatus.CONFLICT, "SESSION_NOT_REVOCABLE", "The selected session is no longer active");
            }
            jdbc.sql("""
                    UPDATE dispositivos
                    SET revocado_at = now()
                    WHERE id = (SELECT dispositivo_id FROM sesiones_usuario WHERE id = :sessionId)
                    """)
                    .param("sessionId", sessionToRevokeId)
                    .update();
        }
        String rawToken = crypto.randomToken(32);
        UUID sessionId = crypto.uuid();
        UUID deviceId = crypto.uuid();
        Instant now = Instant.now();
        Instant absoluteExpiry = now.plus(ABSOLUTE_SESSION_TTL);
        String label = deviceLabel == null || deviceLabel.isBlank() ? "Dispositivo" : deviceLabel.trim();
        jdbc.sql("""
                INSERT INTO dispositivos (id, tenant_id, usuario_id, identificador_hash, nombre, ultimo_acceso_at)
                VALUES (:id, :tenantId, :userId, :identifierHash, :label, :lastAccess)
                """)
                .param("id", deviceId)
                .param("tenantId", user.tenantId())
                .param("userId", user.userId())
                .param("identifierHash", crypto.sha256(rawToken))
                .param("label", label)
                .param("lastAccess", Timestamp.from(now))
                .update();
        jdbc.sql("""
                INSERT INTO sesiones_usuario (id, tenant_id, usuario_id, dispositivo_id, token_hash, device_label, expira_at)
                VALUES (:id, :tenantId, :userId, :deviceId, :tokenHash, :deviceLabel, :expiresAt)
                """)
                .param("id", sessionId)
                .param("tenantId", user.tenantId())
                .param("userId", user.userId())
                .param("deviceId", deviceId)
                .param("tokenHash", crypto.sha256(rawToken))
                .param("deviceLabel", label)
                .param("expiresAt", Timestamp.from(absoluteExpiry))
                .update();
        return new SessionCookie(rawToken, absoluteExpiry);
    }

    private void validateDeviceSelection(UserRow user, UUID selectedSessionId, List<SessionView> sessions) {
        if (sessions.size() < 2) {
            if (selectedSessionId != null && sessions.stream().noneMatch(s -> s.sessionId().equals(selectedSessionId))) {
                throw new IdentityException(HttpStatus.NOT_FOUND, "SESSION_NOT_FOUND", "Session was not found");
            }
            return;
        }
        if (selectedSessionId == null) {
            throw new IdentityException(
                    HttpStatus.PRECONDITION_REQUIRED,
                    "DEVICE_LIMIT_SELECTION_REQUIRED",
                    "Choose a session to revoke",
                    Map.of("eligibleSessions", sessions));
        }
        if (sessions.stream().noneMatch(s -> s.sessionId().equals(selectedSessionId))) {
            throw new IdentityException(HttpStatus.NOT_FOUND, "SESSION_NOT_FOUND", "Session was not found");
        }
    }

    private List<SessionView> activeSessions(UserRow user) {
        Instant idleCutoff = Instant.now().minus(IDLE_SESSION_TTL);
        return jdbc.sql("""
                SELECT id, device_label, creada_at, ultima_actividad_at, expira_at
                FROM sesiones_usuario
                WHERE tenant_id = :tenantId AND usuario_id = :userId
                  AND estado = 'ACTIVA' AND expira_at > now() AND ultima_actividad_at > :idleCutoff
                ORDER BY ultima_actividad_at
                """)
                .param("tenantId", user.tenantId())
                .param("userId", user.userId())
                .param("idleCutoff", Timestamp.from(idleCutoff))
                .query((rs, rowNum) -> new SessionView(
                        rs.getObject("id", UUID.class),
                        rs.getString("device_label"),
                        rs.getTimestamp("creada_at").toInstant(),
                        rs.getTimestamp("ultima_actividad_at").toInstant(),
                        rs.getTimestamp("expira_at").toInstant(),
                        false))
                .list();
    }

    private SessionView sessionView(SessionCookie cookie) {
        return jdbc.sql("""
                SELECT id, device_label, creada_at, ultima_actividad_at, expira_at
                FROM sesiones_usuario WHERE token_hash = :tokenHash
                """)
                .param("tokenHash", crypto.sha256(cookie.value()))
                .query((rs, rowNum) -> new SessionView(
                        rs.getObject("id", UUID.class),
                        rs.getString("device_label"),
                        rs.getTimestamp("creada_at").toInstant(),
                        rs.getTimestamp("ultima_actividad_at").toInstant(),
                        rs.getTimestamp("expira_at").toInstant(),
                        true))
                .single();
    }

    private boolean isLoginBlocked(byte[] identifierHash) {
        Long count = jdbc.sql("""
                SELECT count(*) FROM intentos_acceso
                WHERE identificador_hash = :identifierHash
                  AND resultado = 'LOGIN_FAILED'
                  AND ocurrido_at >= now() - interval '15 minutes'
                  AND ocurrido_at > COALESCE((
                      SELECT max(ocurrido_at) FROM intentos_acceso
                      WHERE identificador_hash = :identifierHash AND resultado = 'LOGIN_SUCCEEDED'
                  ), '-infinity'::timestamptz)
                """)
                .param("identifierHash", identifierHash)
                .query(Long.class)
                .single();
        if (count < 5) {
            return false;
        }
        return jdbc.sql("""
                SELECT COALESCE(max(ocurrido_at) + interval '15 minutes' > now(), FALSE)
                FROM intentos_acceso
                WHERE identificador_hash = :identifierHash AND resultado = 'LOGIN_FAILED'
                  AND ocurrido_at >= now() - interval '15 minutes'
                  AND ocurrido_at > COALESCE((
                      SELECT max(ocurrido_at) FROM intentos_acceso
                      WHERE identificador_hash = :identifierHash AND resultado = 'LOGIN_SUCCEEDED'
                  ), '-infinity'::timestamptz)
                """)
                .param("identifierHash", identifierHash)
                .query(Boolean.class)
                .single();
    }

    private void lockLoginAttempts(byte[] identifierHash) {
        jdbc.sql("""
                SELECT pg_advisory_xact_lock(hashtextextended(encode(:identifierHash, 'hex'), 0)) IS NULL
                """)
                .param("identifierHash", identifierHash)
                .query(Boolean.class)
                .single();
    }

    private long accessCount(byte[] identifierHash, String result, Duration window) {
        return jdbc.sql("""
                SELECT count(*) FROM intentos_acceso
                WHERE identificador_hash = :identifierHash
                  AND resultado = :result AND ocurrido_at >= :since
                """)
                .param("identifierHash", identifierHash)
                .param("result", result)
                .param("since", Timestamp.from(Instant.now().minus(window)))
                .query(Long.class)
                .single();
    }

    private void recordAccessAttempt(byte[] identifierHash, UUID userId, String clientIp, String result) {
        jdbc.sql("""
                INSERT INTO intentos_acceso (id, identificador_hash, usuario_id, resultado, ip_hash)
                VALUES (:id, :identifierHash, :userId, :result, :ipHash)
                """)
                .param("id", crypto.uuid())
                .param("identifierHash", identifierHash)
                .param("userId", userId)
                .param("result", result)
                .param("ipHash", clientIp == null ? null : crypto.sha256(clientIp))
                .update();
    }

    private void audit(UUID tenantId, UUID userId, String action, String result, UUID correlationId) {
        jdbc.sql("""
                INSERT INTO registros_auditoria_identidad (id, tenant_id, user_id, accion, resultado, correlation_id)
                VALUES (:id, :tenantId, :userId, :action, :result, :correlationId)
                """)
                .param("id", crypto.uuid())
                .param("tenantId", tenantId)
                .param("userId", userId)
                .param("action", action)
                .param("result", result)
                .param("correlationId", correlationId == null ? UUID.randomUUID() : correlationId)
                .update();
    }

    private UserRow findUserByEmail(String normalizedEmail) {
        return usuarioRepository.findByEmailNormalized(normalizedEmail)
                .map(this::userRow)
                .orElse(null);
    }

    private UserRow findUserById(UUID userId) {
        return usuarioRepository.findById(userId)
                .map(this::userRow)
                .orElseThrow(() -> new IdentityException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User was not found"));
    }

    private UserRow userRow(UsuarioEntity user) {
        NegocioEntity business = negocioRepository.findByPropietarioUsuarioId(user.getId())
                .orElseThrow(() -> new IdentityException(
                        HttpStatus.NOT_FOUND, "BUSINESS_NOT_FOUND", "Business was not found"));
        boolean twoFactorEnabled = configuracion2faRepository.findById(user.getId())
                .map(Configuracion2faEntity::isHabilitado)
                .orElse(false);
        return new UserRow(
                user.getId(),
                user.getNombres(),
                user.getApellidos(),
                user.getEmail(),
                user.getPasswordHash(),
                user.getEstado(),
                user.getEmailVerificadoAt(),
                twoFactorEnabled,
                business.getId(),
                business.getNombreComercial(),
                business.getEstado(),
                business.getZonaHoraria(),
                business.getMoneda(),
                business.getVersion());
    }

    private Configuracion2faEntity requireTwoFactorConfig(UUID userId) {
        return configuracion2faRepository.findById(userId)
                .orElseThrow(() -> new IllegalStateException(
                        "Two-factor configuration is missing for an existing user"));
    }

    private static BusinessView businessView(NegocioEntity business) {
        return new BusinessView(
                business.getId(),
                business.getNombreComercial(),
                business.getEstado(),
                business.getZonaHoraria(),
                business.getMoneda(),
                business.getVersion());
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private String registerResponseJson(RegisterResponse response) {
        return "{\"userId\":\"" + response.userId() + "\",\"businessId\":\"" + response.businessId()
                + "\",\"status\":\"" + response.status() + "\",\"verificationRequired\":"
                + response.verificationRequired() + "}";
    }

    @org.springframework.scheduling.annotation.Scheduled(cron = "0 0 * * * *")
    @Transactional
    public void expireRegistrationResponses() {
        jdbc.sql("""
                UPDATE claves_idempotencia_registro
                SET response_json = NULL
                WHERE expires_at <= now() AND response_json IS NOT NULL
                """)
                .update();
        jdbc.sql("""
                UPDATE claves_idempotencia_negocio
                SET response_json = NULL, response_status = NULL
                WHERE expires_at <= now() AND response_json IS NOT NULL
                """)
                .update();
    }

    private RegisterResponse parseRegisterResponse(String json) {
        String userId = responseField(json, "userId");
        String businessId = responseField(json, "businessId");
        String status = responseField(json, "status");
        Matcher verificationMatcher = Pattern.compile(
                "\\\"verificationRequired\\\"\\s*:\\s*(true|false)").matcher(json);
        if (userId == null || businessId == null || status == null || !verificationMatcher.find()) {
            throw new IdentityException(HttpStatus.INTERNAL_SERVER_ERROR, "IDEMPOTENCY_RESULT_INVALID", "Stored operation result is invalid");
        }
        return new RegisterResponse(
                UUID.fromString(userId),
                UUID.fromString(businessId),
                status,
                Boolean.parseBoolean(verificationMatcher.group(1)));
    }

    private String responseField(String json, String field) {
        Matcher matcher = Pattern.compile(RESPONSE_FIELD_PATTERN.pattern().formatted(field)).matcher(json);
        return matcher.find() ? matcher.group(1) : null;
    }

    private record IdempotencyRow(byte[] payloadHash, String responseJson, Instant expiresAt) {
    }

    private record BusinessIdempotencyRow(byte[] payloadHash, String responseJson, Instant expiresAt) {
    }

    private record ChallengeCreated(UUID id, Instant expiresAt) {
    }

    private record ChallengeRow(
            UUID id,
            UUID userId,
            UUID tenantId,
            String purpose,
            String codeHash,
            UUID sessionToRevokeId,
            String deviceLabel,
            Instant expiresAt,
            int attempts,
            String state) {
    }

    private record ResetRow(UUID id, UUID userId, Instant expiresAt, Instant usedAt, Instant revokedAt) {
    }

    private record RevocableSession(UUID deviceId, String state) {
    }

    private record UserRow(
            UUID userId,
            String names,
            String surnames,
            String email,
            String passwordHash,
            String userStatus,
            Instant emailVerifiedAt,
            boolean twoFactorEnabled,
            UUID tenantId,
            String businessName,
            String businessStatus,
            String timeZone,
            String currency,
            long version) {

        UserView view() {
            return new UserView(userId, names, surnames, email);
        }

        BusinessView businessView() {
            return new BusinessView(tenantId, businessName, businessStatus, timeZone, currency, version);
        }
    }

    public record AuthResult(LoginResponse response, SessionCookie cookie) {
    }

    public record SecondFactorAuthResult(SecondFactorResponse response, SessionCookie cookie) {
    }
}
