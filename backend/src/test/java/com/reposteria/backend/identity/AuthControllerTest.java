package com.reposteria.backend.identity;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.reposteria.backend.api.ApiErrorFactory;
import com.reposteria.backend.api.ApiExceptionHandler;
import com.reposteria.backend.api.CorrelationIdFilter;
import com.reposteria.backend.security.SecurityConfiguration;
import org.springframework.jdbc.core.simple.JdbcClient;
import com.reposteria.backend.identity.IdentityCrypto;
import com.reposteria.backend.identity.AuthDtos.LoginRequest;
import com.reposteria.backend.identity.AuthDtos.LoginResponse;
import com.reposteria.backend.identity.AuthDtos.RegisterRequest;
import com.reposteria.backend.identity.AuthDtos.RegisterResponse;
import com.reposteria.backend.identity.AuthDtos.SessionCookie;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = AuthController.class)
@Import({
    SecurityConfiguration.class,
    ApiErrorFactory.class,
    ApiExceptionHandler.class,
    CorrelationIdFilter.class
})
class AuthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private IdentityService identityService;

    @MockitoBean
    private JdbcClient jdbcClient;

    @MockitoBean
    private IdentityCrypto identityCrypto;

    @MockitoBean
    private DniLookupService dniLookupService;

    @Test
    void dniLookupIsPublicAndReturnsOnlyNames() throws Exception {
        when(dniLookupService.lookup(
                any(AuthDtos.DniLookupRequest.class), any()))
                .thenReturn(new AuthDtos.DniLookupResponse("Ana María", "Dulce Pérez"));

        mockMvc.perform(post("/api/v1/auth/dni/lookup")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"dni":"12345678"}
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.names").value("Ana María"))
                .andExpect(jsonPath("$.surnames").value("Dulce Pérez"))
                .andExpect(jsonPath("$.dni").doesNotExist());
    }

    @Test
    void registrationForwardsIdempotencyKeyAndReturnsOnlyItsDto() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        when(identityService.register(
                any(RegisterRequest.class), eq("request-once"), anyString(), any()))
                .thenReturn(new RegisterResponse(userId, tenantId, "PENDIENTE_VERIFICACION", true));

        mockMvc.perform(post("/api/v1/auth/register")
                        .with(csrf())
                        .header("Idempotency-Key", "request-once")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "names":"Ana",
                                  "surnames":"Dulce",
                                  "email":"ana@example.test",
                                  "password":"correct horse battery staple",
                                  "businessName":"Dulces"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userId").value(userId.toString()))
                .andExpect(jsonPath("$.businessId").value(tenantId.toString()))
                .andExpect(jsonPath("$.password").doesNotExist());

        verify(identityService).register(any(RegisterRequest.class), eq("request-once"), anyString(), any());
    }

    @Test
    void successfulLoginSetsOpaqueHttpOnlySecureSameSiteCookie() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        String rawSession = "opaque-session-token";
        SessionCookie cookie = new SessionCookie(rawSession, Instant.now().plusSeconds(3600));
        LoginResponse response = new LoginResponse(
                new AuthDtos.UserView(userId, "Ana", "Dulce", "ana@example.test"),
                new AuthDtos.BusinessView(tenantId, "Dulces", "ACTIVO", "America/Lima", "PEN", 0),
                new AuthDtos.SessionView(sessionId, "Laptop", Instant.now(), Instant.now(),
                        Instant.now().plusSeconds(3600), true),
                true,
                false,
                null);
        when(identityService.login(any(LoginRequest.class), any(), any()))
                .thenReturn(new IdentityService.AuthResult(response, cookie));

        mockMvc.perform(post("/api/v1/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email":"ana@example.test",
                                  "password":"correct horse battery staple",
                                  "deviceLabel":"Laptop"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie",
                        org.hamcrest.Matchers.allOf(
                                org.hamcrest.Matchers.containsString("REPOSTERIA_SESSION=" + rawSession),
                                org.hamcrest.Matchers.containsString("HttpOnly"),
                                org.hamcrest.Matchers.containsString("Secure"),
                                org.hamcrest.Matchers.containsString("SameSite=Lax"))))
                .andExpect(jsonPath("$.cookie").doesNotExist());
    }
}
