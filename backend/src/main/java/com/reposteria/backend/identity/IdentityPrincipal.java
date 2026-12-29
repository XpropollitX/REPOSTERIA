package com.reposteria.backend.identity;

import com.reposteria.backend.security.TenantPrincipal;
import java.util.UUID;

public record IdentityPrincipal(UUID userId, UUID tenantId, UUID sessionId) implements TenantPrincipal {
}
