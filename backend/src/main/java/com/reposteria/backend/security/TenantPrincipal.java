package com.reposteria.backend.security;

import java.util.UUID;

public interface TenantPrincipal {

    UUID userId();

    UUID tenantId();
}
