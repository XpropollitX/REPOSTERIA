package com.reposteria.backend.identity;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.reposteria.backend.api.ApiErrorFactory;
import com.reposteria.backend.api.ApiExceptionHandler;
import com.reposteria.backend.api.CorrelationIdFilter;
import com.reposteria.backend.identity.AuthDtos.BusinessView;
import com.reposteria.backend.security.SecurityConfiguration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;

@WebMvcTest(controllers = BusinessLifecycleController.class)
@Import({
    SecurityConfiguration.class,
    ApiErrorFactory.class,
    ApiExceptionHandler.class,
    CorrelationIdFilter.class
})
class BusinessLifecycleControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private IdentityService identityService;

    @MockitoBean
    private JdbcClient jdbcClient;

    @MockitoBean
    private IdentityCrypto identityCrypto;

    @Test
    void pauseForwardsPrincipalReasonAndIdempotencyKey() throws Exception {
        IdentityPrincipal principal = new IdentityPrincipal(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        BusinessView paused = new BusinessView(
                principal.tenantId(), "Dulces", "PAUSADO", "America/Lima", "PEN", 1);
        when(identityService.pauseBusiness(eq(principal), any(), eq("pause-once"), any()))
                .thenReturn(paused);

        mockMvc.perform(post("/api/v1/business/pause")
                        .with(csrf())
                        .with(authentication(new TestingAuthenticationToken(principal, null, List.of())))
                        .header("Idempotency-Key", "pause-once")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Cierre temporal\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAUSADO"))
                .andExpect(jsonPath("$.version").value(1));

        verify(identityService).pauseBusiness(eq(principal), any(), eq("pause-once"), any());
    }

    @Test
    void reactivationRequiresConfirmationAndForwardsTheIdempotencyKey() throws Exception {
        IdentityPrincipal principal = new IdentityPrincipal(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        BusinessView active = new BusinessView(
                principal.tenantId(), "Dulces", "ACTIVO", "America/Lima", "PEN", 2);
        when(identityService.reactivateBusiness(eq(principal), any(), eq("resume-once"), any()))
                .thenReturn(active);

        mockMvc.perform(post("/api/v1/business/reactivate")
                        .with(csrf())
                        .with(authentication(new TestingAuthenticationToken(principal, null, List.of())))
                        .header("Idempotency-Key", "resume-once")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmation\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVO"))
                .andExpect(jsonPath("$.version").value(2));

        verify(identityService).reactivateBusiness(eq(principal), any(), eq("resume-once"), any());
    }
}
