package com.reposteria.backend.production;

import java.util.Map;
import org.springframework.http.HttpStatus;

public class ProductionException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> details;

    public ProductionException(HttpStatus status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public ProductionException(
            HttpStatus status,
            String code,
            String message,
            Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    private ProductionException(HttpStatus status, String code, String message, int ignored) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = Map.of();
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, Object> details() {
        return details;
    }
}
