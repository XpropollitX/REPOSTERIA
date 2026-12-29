package com.reposteria.backend.api;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class ApiErrorFactory {

    public ApiErrorResponse create(
            HttpServletRequest request,
            HttpStatus status,
            String code,
            String message,
            List<ApiErrorResponse.ApiFieldError> fieldErrors) {
        return create(request, status, code, message, fieldErrors, Map.of());
    }

    public ApiErrorResponse create(
            HttpServletRequest request,
            HttpStatus status,
            String code,
            String message,
            List<ApiErrorResponse.ApiFieldError> fieldErrors,
            Map<String, Object> details) {
        Object correlationId = request.getAttribute(CorrelationIdFilter.ATTRIBUTE);
        return new ApiErrorResponse(
                Instant.now(),
                status.value(),
                code,
                message,
                request.getRequestURI(),
                correlationId == null ? "" : correlationId.toString(),
                fieldErrors,
                details);
    }
}
