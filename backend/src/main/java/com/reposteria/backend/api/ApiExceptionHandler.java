package com.reposteria.backend.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import com.reposteria.backend.security.TenantContextUnavailableException;
import com.reposteria.backend.identity.IdentityException;
import com.reposteria.backend.inventory.InventoryException;
import com.reposteria.backend.production.ProductionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(ApiExceptionHandler.class);
    private final ApiErrorFactory errorFactory;

    public ApiExceptionHandler(ApiErrorFactory errorFactory) {
        this.errorFactory = errorFactory;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(
            MethodArgumentNotValidException exception,
            HttpServletRequest request) {
        List<ApiErrorResponse.ApiFieldError> errors = exception.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(error -> new ApiErrorResponse.ApiFieldError(
                        error.getField(),
                        error.getCode() == null ? "INVALID" : error.getCode(),
                        error.getDefaultMessage() == null ? "Invalid value" : error.getDefaultMessage()))
                .toList();
        return response(request, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed", errors);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> handleUnreadableBody(HttpServletRequest request) {
        return response(request, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request body is invalid", List.of());
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleConstraintViolation(HttpServletRequest request) {
        return response(request, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed", List.of());
    }

    @ExceptionHandler(TenantContextUnavailableException.class)
    public ResponseEntity<ApiErrorResponse> handleMissingTenant(HttpServletRequest request) {
        return response(request, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required", List.of());
    }

    @ExceptionHandler(IdentityException.class)
    public ResponseEntity<ApiErrorResponse> handleIdentityException(
            IdentityException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(exception.status())
                .body(errorFactory.create(
                        request,
                        exception.status(),
                        exception.code(),
                        exception.getMessage(),
                        List.of(),
                        exception.details()));
    }

    @ExceptionHandler(InventoryException.class)
    public ResponseEntity<ApiErrorResponse> handleInventoryException(
            InventoryException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(exception.status())
                .body(errorFactory.create(
                        request,
                        exception.status(),
                        exception.code(),
                        exception.getMessage(),
                        List.of(),
                        exception.details()));
    }

    @ExceptionHandler(ProductionException.class)
    public ResponseEntity<ApiErrorResponse> handleProductionException(
            ProductionException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(exception.status())
                .body(errorFactory.create(
                        request,
                        exception.status(),
                        exception.code(),
                        exception.getMessage(),
                        List.of(),
                        exception.details()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(
            Exception exception,
            HttpServletRequest request) {
        Object correlationId = request.getAttribute(CorrelationIdFilter.ATTRIBUTE);
        LOGGER.error(
                "Unhandled API error correlationId={} exceptionType={}",
                correlationId == null ? "" : correlationId,
                exception.getClass().getName());
        return response(request, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An unexpected error occurred", List.of());
    }

    private ResponseEntity<ApiErrorResponse> response(
            HttpServletRequest request,
            HttpStatus status,
            String code,
            String message,
            List<ApiErrorResponse.ApiFieldError> fieldErrors) {
        return ResponseEntity.status(status)
                .body(errorFactory.create(request, status, code, message, fieldErrors));
    }
}
