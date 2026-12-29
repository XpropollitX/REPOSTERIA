package com.reposteria.backend.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.reposteria.backend.api.ApiErrorFactory;
import com.reposteria.backend.api.ApiExceptionHandler;
import com.reposteria.backend.api.CorrelationIdFilter;
import com.reposteria.backend.identity.IdentityCrypto;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(controllers = SecurityConfigurationTest.ProtectedTestController.class)
@Import({
    SecurityConfiguration.class,
    ApiErrorFactory.class,
    ApiExceptionHandler.class,
    CorrelationIdFilter.class
})
class SecurityConfigurationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JdbcClient jdbcClient;

    @MockitoBean
    private IdentityCrypto identityCrypto;

    @Test
    void protectedApiReturnsUniformUnauthorizedErrorAndCorrelationId() throws Exception {
        mockMvc.perform(get("/api/v1/protected-probe"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().exists(CorrelationIdFilter.HEADER))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value("Authentication is required"));
    }

    @RestController
    static class ProtectedTestController {
        @GetMapping("/api/v1/protected-probe")
        String probe() {
            return "should not be reachable";
        }
    }
}
