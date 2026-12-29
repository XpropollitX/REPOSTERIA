package com.reposteria.backend.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import jakarta.servlet.http.HttpServletRequest;
import com.reposteria.backend.inventory.InventoryException;
import java.util.Map;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class ApiExceptionHandlerTest {

    @Test
    void unexpectedErrorDoesNotExposeExceptionMessageOrQueryString(CapturedOutput output) {
        ApiExceptionHandler handler = new ApiExceptionHandler(new ApiErrorFactory());
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/resource");
        request.setQueryString("token=private-value");
        request.setAttribute(CorrelationIdFilter.ATTRIBUTE, "corr-123");

        var response = handler.handleUnexpected(
                new IllegalStateException("password=private-value"), request);
        ApiErrorResponse body = response.getBody();

        assertEquals(500, response.getStatusCode().value());
        assertEquals("INTERNAL_ERROR", body.code());
        assertEquals("An unexpected error occurred", body.message());
        assertEquals("/api/v1/resource", body.path());
        assertEquals("corr-123", body.correlationId());
        assertFalse(body.toString().contains("private-value"));
        assertFalse(output.getAll().contains("private-value"));
    }

    @Test
    void errorFactoryUsesOnlyPathWithoutQueryParameters() {
        ApiErrorFactory factory = new ApiErrorFactory();
        HttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/auth");
        ((MockHttpServletRequest) request).setQueryString("code=secret");

        ApiErrorResponse error = factory.create(
                request,
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                null);

        assertEquals("/api/v1/auth", error.path());
        assertEquals("", error.correlationId());
    }

    @Test
    void inventoryErrorUsesTheUniformContractEnvelope() {
        ApiExceptionHandler handler = new ApiExceptionHandler(new ApiErrorFactory());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/inventory/adjustments");

        var response = handler.handleInventoryException(
                new InventoryException(
                        HttpStatus.CONFLICT,
                        "INSUFFICIENT_STOCK",
                        "Available ingredient stock is insufficient",
                        Map.of("ingredientId", "item-1")),
                request);

        assertEquals(409, response.getStatusCode().value());
        assertEquals("INSUFFICIENT_STOCK", response.getBody().code());
        assertEquals("/api/v1/inventory/adjustments", response.getBody().path());
        assertEquals("item-1", response.getBody().details().get("ingredientId"));
    }
}
