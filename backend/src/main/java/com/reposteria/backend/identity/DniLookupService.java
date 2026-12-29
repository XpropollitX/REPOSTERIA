package com.reposteria.backend.identity;

import com.reposteria.backend.identity.DniLookupClient.DniLookupResult;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class DniLookupService {

    private final DniLookupClient client;
    private final DniLookupRateLimiter rateLimiter;

    public DniLookupService(DniLookupClient client, DniLookupRateLimiter rateLimiter) {
        this.client = client;
        this.rateLimiter = rateLimiter;
    }

    public AuthDtos.DniLookupResponse lookup(
            AuthDtos.DniLookupRequest request,
            String clientIp) {
        if (request == null || request.dni() == null || !request.dni().matches("[0-9]{8}")) {
            throw new IdentityException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_DNI_FORMAT",
                    "El DNI debe contener exactamente 8 dígitos.");
        }

        rateLimiter.checkAndRecord(clientIp, request.dni());
        DniLookupResult result = client.lookup(request.dni());

        return switch (result.status()) {
            case FOUND -> found(result);
            case NOT_FOUND -> throw new IdentityException(
                    HttpStatus.NOT_FOUND,
                    "DNI_NOT_FOUND",
                    "No encontramos datos para el DNI indicado.");
            case INCOMPLETE -> throw new IdentityException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "DNI_LOOKUP_INCOMPLETE",
                    "El proveedor no devolvió nombres completos. Puede ingresar los datos manualmente.");
            case INVALID_RESPONSE -> throw new IdentityException(
                    HttpStatus.BAD_GATEWAY,
                    "DNI_LOOKUP_INVALID_RESPONSE",
                    "La respuesta del proveedor no pudo verificarse. Puede ingresar los datos manualmente.");
            case UNAVAILABLE -> throw new IdentityException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "DNI_LOOKUP_UNAVAILABLE",
                    "La consulta automática no está disponible temporalmente. Puede ingresar los datos manualmente.");
            case INVALID_TOKEN -> throw new IdentityException(
                    HttpStatus.UNAUTHORIZED,
                    "DNI_LOOKUP_INVALID_TOKEN",
                    "La consulta automática no pudo autenticarse. Puede ingresar los datos manualmente.");
            case QUOTA_LIMITED -> throw new IdentityException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "DNI_LOOKUP_QUOTA_LIMITED",
                    "El proveedor alcanzó su límite de consultas. Puede ingresar los datos manualmente.");
            case TIMEOUT -> throw new IdentityException(
                    HttpStatus.GATEWAY_TIMEOUT,
                    "DNI_LOOKUP_TIMEOUT",
                    "El proveedor tardó demasiado en responder. Puede ingresar los datos manualmente.");
            case EXTERNAL_ERROR -> throw new IdentityException(
                    HttpStatus.BAD_GATEWAY,
                    "DNI_LOOKUP_EXTERNAL_ERROR",
                    "El proveedor no pudo atender la consulta. Puede ingresar los datos manualmente.");
        };
    }

    private AuthDtos.DniLookupResponse found(DniLookupResult result) {
        if (result.names() == null || result.names().isBlank()
                || result.surnames() == null || result.surnames().isBlank()) {
            throw new IdentityException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "DNI_LOOKUP_INCOMPLETE",
                    "El proveedor no devolvió nombres completos. Puede ingresar los datos manualmente.");
        }
        String names = result.names().trim();
        String surnames = result.surnames().trim();
        if (names.length() > 120 || surnames.length() > 120) {
            throw new IdentityException(
                    HttpStatus.BAD_GATEWAY,
                    "DNI_LOOKUP_INVALID_RESPONSE",
                    "La respuesta del proveedor no pudo verificarse. Puede ingresar los datos manualmente.");
        }
        return new AuthDtos.DniLookupResponse(names, surnames);
    }
}
