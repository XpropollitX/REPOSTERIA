package com.reposteria.backend.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

class TenantContextTest {

    private final TenantContext tenantContext = new TenantContext();

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void readsTenantOnlyFromAuthenticatedPrincipal() {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        new TestPrincipal(userId, tenantId),
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_PROPIETARIO"))));

        assertEquals(tenantId, tenantContext.tenantId());
        assertEquals(userId, tenantContext.userId());
    }

    @Test
    void rejectsMissingPrincipalInsteadOfAcceptingClientTenant() {
        assertThrows(TenantContextUnavailableException.class, tenantContext::tenantId);
    }

    @Test
    void tenantChangesWithAuthenticatedPrincipalAcrossUsers() {
        UUID firstTenant = UUID.randomUUID();
        UUID secondTenant = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        new TestPrincipal(UUID.randomUUID(), firstTenant),
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_PROPIETARIO"))));
        assertEquals(firstTenant, tenantContext.tenantId());

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        new TestPrincipal(UUID.randomUUID(), secondTenant),
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_PROPIETARIO"))));
        assertEquals(secondTenant, tenantContext.tenantId());
    }

    private record TestPrincipal(UUID userId, UUID tenantId) implements TenantPrincipal {
    }
}
