package com.reposteria.backend.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.reposteria.backend.identity.AuthDtos.DniLookupRequest;
import com.reposteria.backend.identity.AuthDtos.DniLookupResponse;
import com.reposteria.backend.identity.DniLookupClient.DniLookupResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class DniLookupServiceTest {

    private DniLookupRateLimiter rateLimiter;

    @BeforeEach
    void setUp() {
        rateLimiter = new DniLookupRateLimiter();
    }

    @Test
    void returnsNamesForFoundDni() {
        DniLookupService service = service(new DniLookupResult(
                DniLookupResult.Status.FOUND, "Ana María", "Dulce Pérez"));

        DniLookupResponse response = service.lookup(new DniLookupRequest("12345678"), "192.0.2.10");

        assertEquals("Ana María", response.names());
        assertEquals("Dulce Pérez", response.surnames());
    }

    @Test
    void rejectsInvalidFormatBeforeCallingProvider() {
        DniLookupService service = service(new DniLookupResult(
                DniLookupResult.Status.FOUND, "Ana", "Dulce"));

        IdentityException exception = assertThrows(
                IdentityException.class,
                () -> service.lookup(new DniLookupRequest("1234A678"), "192.0.2.11"));

        assertEquals(HttpStatus.BAD_REQUEST, exception.status());
        assertEquals("INVALID_DNI_FORMAT", exception.code());
    }

    @Test
    void exposesNotFoundAsUnderstandableError() {
        DniLookupService service = service(new DniLookupResult(
                DniLookupResult.Status.NOT_FOUND, null, null));

        IdentityException exception = assertThrows(
                IdentityException.class,
                () -> service.lookup(new DniLookupRequest("87654321"), "192.0.2.12"));

        assertEquals(HttpStatus.NOT_FOUND, exception.status());
        assertEquals("DNI_NOT_FOUND", exception.code());
    }

    @Test
    void exposesIncompleteDataAsManualFallback() {
        DniLookupService service = service(new DniLookupResult(
                DniLookupResult.Status.INCOMPLETE, "Ana", null));

        IdentityException exception = assertThrows(
                IdentityException.class,
                () -> service.lookup(new DniLookupRequest("87654321"), "192.0.2.13"));

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, exception.status());
        assertEquals("DNI_LOOKUP_INCOMPLETE", exception.code());
    }

    @Test
    void exposesUnavailableProviderAsManualFallback() {
        DniLookupService service = service(new DniLookupResult(
                DniLookupResult.Status.UNAVAILABLE, null, null));

        IdentityException exception = assertThrows(
                IdentityException.class,
                () -> service.lookup(new DniLookupRequest("87654321"), "192.0.2.14"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.status());
        assertEquals("DNI_LOOKUP_UNAVAILABLE", exception.code());
    }

    @Test
    void exposesInvalidResponseAsManualFallback() {
        DniLookupService service = service(new DniLookupResult(
                DniLookupResult.Status.INVALID_RESPONSE, null, null));

        IdentityException exception = assertThrows(
                IdentityException.class,
                () -> service.lookup(new DniLookupRequest("87654321"), "192.0.2.15"));

        assertEquals(HttpStatus.BAD_GATEWAY, exception.status());
        assertEquals("DNI_LOOKUP_INVALID_RESPONSE", exception.code());
    }

    @Test
    void limitsTenLookupsPerIpAndDniWithinFifteenMinutes() {
        DniLookupService service = service(new DniLookupResult(
                DniLookupResult.Status.FOUND, "Ana", "Dulce"));

        for (int i = 0; i < 10; i++) {
            service.lookup(new DniLookupRequest("12345678"), "192.0.2.16");
        }

        IdentityException exception = assertThrows(
                IdentityException.class,
                () -> service.lookup(new DniLookupRequest("12345678"), "192.0.2.16"));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, exception.status());
        assertEquals("DNI_LOOKUP_RATE_LIMITED", exception.code());
    }

    @Test
    void mapsProviderAuthenticationAndQuotaErrors() {
        DniLookupService invalidToken = service(new DniLookupResult(
                DniLookupResult.Status.INVALID_TOKEN, null, null));
        DniLookupService quota = service(new DniLookupResult(
                DniLookupResult.Status.QUOTA_LIMITED, null, null));

        IdentityException tokenException = assertThrows(
                IdentityException.class,
                () -> invalidToken.lookup(new DniLookupRequest("12345678"), "192.0.2.17"));
        IdentityException quotaException = assertThrows(
                IdentityException.class,
                () -> quota.lookup(new DniLookupRequest("12345678"), "192.0.2.18"));

        assertEquals(HttpStatus.UNAUTHORIZED, tokenException.status());
        assertEquals("DNI_LOOKUP_INVALID_TOKEN", tokenException.code());
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, quotaException.status());
        assertEquals("DNI_LOOKUP_QUOTA_LIMITED", quotaException.code());
    }

    @Test
    void mapsProviderTimeoutAndExternalError() {
        DniLookupService timeout = service(new DniLookupResult(
                DniLookupResult.Status.TIMEOUT, null, null));
        DniLookupService external = service(new DniLookupResult(
                DniLookupResult.Status.EXTERNAL_ERROR, null, null));

        IdentityException timeoutException = assertThrows(
                IdentityException.class,
                () -> timeout.lookup(new DniLookupRequest("12345678"), "192.0.2.19"));
        IdentityException externalException = assertThrows(
                IdentityException.class,
                () -> external.lookup(new DniLookupRequest("12345678"), "192.0.2.20"));

        assertEquals(HttpStatus.GATEWAY_TIMEOUT, timeoutException.status());
        assertEquals("DNI_LOOKUP_TIMEOUT", timeoutException.code());
        assertEquals(HttpStatus.BAD_GATEWAY, externalException.status());
        assertEquals("DNI_LOOKUP_EXTERNAL_ERROR", externalException.code());
    }

    private DniLookupService service(DniLookupResult result) {
        return new DniLookupService(dni -> result, rateLimiter);
    }
}
