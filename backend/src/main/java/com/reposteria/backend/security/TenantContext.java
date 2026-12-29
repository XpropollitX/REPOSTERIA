package com.reposteria.backend.security;

import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class TenantContext {

    public UUID tenantId() {
        TenantPrincipal principal = authenticatedPrincipal();
        return principal.tenantId();
    }

    public UUID userId() {
        TenantPrincipal principal = authenticatedPrincipal();
        return principal.userId();
    }

    private TenantPrincipal authenticatedPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof TenantPrincipal principal)
                || principal.tenantId() == null
                || principal.userId() == null) {
            throw new TenantContextUnavailableException();
        }
        return principal;
    }
}
