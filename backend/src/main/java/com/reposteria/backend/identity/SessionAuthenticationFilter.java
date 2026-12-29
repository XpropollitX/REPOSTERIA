package com.reposteria.backend.identity;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

public class SessionAuthenticationFilter extends OncePerRequestFilter {

    public static final String COOKIE_NAME = "REPOSTERIA_SESSION";
    private final JdbcClient jdbc;
    private final IdentityCrypto crypto;

    public SessionAuthenticationFilter(JdbcClient jdbc, IdentityCrypto crypto) {
        this.jdbc = jdbc;
        this.crypto = crypto;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String token = sessionCookie(request);
        if (token != null) {
            byte[] tokenHash = crypto.sha256(token);
            List<SessionRow> rows = jdbc.sql("""
                    UPDATE sesiones_usuario
                    SET ultima_actividad_at = now()
                    WHERE token_hash = :tokenHash AND estado = 'ACTIVA'
                      AND expira_at > now()
                      AND ultima_actividad_at > now() - interval '7 days'
                    RETURNING sesiones_usuario.id, sesiones_usuario.tenant_id, sesiones_usuario.usuario_id,
                              sesiones_usuario.dispositivo_id
                    """)
                    .param("tokenHash", tokenHash)
                    .query((rs, rowNum) -> new SessionRow(
                            rs.getObject("id", UUID.class),
                            rs.getObject("tenant_id", UUID.class),
                            rs.getObject("usuario_id", UUID.class),
                            rs.getObject("dispositivo_id", UUID.class)))
                    .list();
            if (!rows.isEmpty()) {
                SessionRow session = rows.get(0);
                jdbc.sql("UPDATE dispositivos SET ultimo_acceso_at = now() WHERE id = :deviceId")
                        .param("deviceId", session.deviceId())
                        .update();
                IdentityPrincipal principal = new IdentityPrincipal(
                        session.userId(), session.tenantId(), session.id());
                SecurityContextHolder.getContext().setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                principal, null, AuthorityUtils.createAuthorityList("ROLE_PROPIETARIO")));
                request.setAttribute(IdentityPrincipal.class.getName(), principal);
            } else {
                List<UUID> expiredDevices = jdbc.sql("""
                        UPDATE sesiones_usuario
                        SET estado = 'EXPIRADA', revocada_at = now(), motivo_revocacion = 'EXPIRADA'
                        WHERE token_hash = :tokenHash AND estado = 'ACTIVA'
                          AND (expira_at <= now() OR ultima_actividad_at <= now() - interval '7 days')
                        RETURNING dispositivo_id
                        """)
                        .param("tokenHash", tokenHash)
                        .query(UUID.class)
                        .list();
                if (!expiredDevices.isEmpty()) {
                    jdbc.sql("""
                            UPDATE dispositivos SET revocado_at = now()
                            WHERE id IN (:deviceIds)
                            """)
                            .param("deviceIds", expiredDevices)
                            .update();
                }
            }
        }
        filterChain.doFilter(request, response);
    }

    private String sessionCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        return Arrays.stream(cookies)
                .filter(cookie -> COOKIE_NAME.equals(cookie.getName()))
                .map(Cookie::getValue)
                .filter(value -> value != null && !value.isBlank() && value.length() <= 128)
                .findFirst()
                .orElse(null);
    }

    private record SessionRow(UUID id, UUID tenantId, UUID userId, UUID deviceId) {
    }
}
