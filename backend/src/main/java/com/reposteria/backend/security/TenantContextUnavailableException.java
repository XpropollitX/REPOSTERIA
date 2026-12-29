package com.reposteria.backend.security;

public class TenantContextUnavailableException extends RuntimeException {

    public TenantContextUnavailableException() {
        super("An authenticated tenant principal is required");
    }
}
