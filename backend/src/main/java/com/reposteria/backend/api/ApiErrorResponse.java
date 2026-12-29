package com.reposteria.backend.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record ApiErrorResponse(
        Instant timestamp,
        int status,
        String code,
        String message,
        String path,
        String correlationId,
        List<ApiFieldError> fieldErrors,
        Map<String, Object> details) {

    public ApiErrorResponse {
        fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
        details = details == null ? Map.of() : Map.copyOf(details);
    }

    public record ApiFieldError(String field, String code, String message) {
    }
}
