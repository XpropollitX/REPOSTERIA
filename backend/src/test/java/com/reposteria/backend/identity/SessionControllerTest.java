package com.reposteria.backend.identity;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.reposteria.backend.api.ApiErrorFactory;
import com.reposteria.backend.api.ApiExceptionHandler;
import com.reposteria.backend.api.CorrelationIdFilter;
import com.reposteria.backend.identity.AuthDtos.PageResponse;
import com.reposteria.backend.identity.AuthDtos.SessionView;
import com.reposteria.backend.security.SecurityConfiguration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = SessionController.class)
@Import({
    SecurityConfiguration.class,
    ApiErrorFactory.class,
    ApiExceptionHandler.class,
    CorrelationIdFilter.class
})
class SessionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private IdentityService identityService;

    @MockitoBean
    private JdbcClient jdbcClient;

    @MockitoBean
    private IdentityCrypto identityCrypto;

    @Test
    void sessionListUsesAuthenticatedPrincipalAndContractPageShape() throws Exception {
        IdentityPrincipal principal = new IdentityPrincipal(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        SessionView session = new SessionView(
                principal.sessionId(), "Laptop", Instant.now(), Instant.now(), Instant.now().plusSeconds(3600), true);
        when(identityService.listSessions(principal, 0, 25, "createdAt,desc"))
                .thenReturn(new PageResponse<>(List.of(session), 0, 25, 1, 1, "createdAt,desc"));
        UsernamePasswordAuthenticationToken authentication = UsernamePasswordAuthenticationToken.authenticated(
                principal, null, AuthorityUtils.createAuthorityList("ROLE_PROPIETARIO"));

        mockMvc.perform(get("/api/v1/sessions").with(authentication(authentication)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sessionId").value(principal.sessionId().toString()))
                .andExpect(jsonPath("$.items[0].current").value(true))
                .andExpect(jsonPath("$.totalItems").value(1));

        verify(identityService).listSessions(principal, 0, 25, "createdAt,desc");
    }
}
