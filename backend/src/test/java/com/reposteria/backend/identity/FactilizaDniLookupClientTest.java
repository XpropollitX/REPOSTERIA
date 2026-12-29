package com.reposteria.backend.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class FactilizaDniLookupClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void mapsSuccessResponseToNamesAndSurnames() {
        FactilizaDniLookupClient client = client(200, """
                {
                  "status": 200,
                  "success": true,
                  "message": "Exito",
                  "data": {
                    "numero": "27427864",
                    "nombres": "JOSE PEDRO",
                    "apellido_paterno": "CASTILLO",
                    "apellido_materno": "TERRONES",
                    "nombre_completo": "CASTILLO TERRONES, JOSE PEDRO"
                  }
                }
                """);

        DniLookupClient.DniLookupResult result = client.lookup("27427864");

        assertEquals(DniLookupClient.DniLookupResult.Status.FOUND, result.status());
        assertEquals("JOSE PEDRO", result.names());
        assertEquals("CASTILLO TERRONES", result.surnames());
    }

    @Test
    void mapsMissingTokenToUnavailableWithoutCallingTransport() {
        FactilizaDniLookupClient client = new FactilizaDniLookupClient(
                "https://api.factiliza.com",
                "",
                objectMapper,
                (url, apiKey) -> {
                    throw new AssertionError("The provider must not be called without a token");
                });

        DniLookupClient.DniLookupResult result = client.lookup("27427864");

        assertEquals(DniLookupClient.DniLookupResult.Status.UNAVAILABLE, result.status());
        assertNull(result.names());
    }

    @Test
    void mapsNotFoundResponse() {
        DniLookupClient.DniLookupResult result = client(404, """
                {"status":404,"success":false,"message":"Not Found"}
                """).lookup("27427864");

        assertEquals(DniLookupClient.DniLookupResult.Status.NOT_FOUND, result.status());
    }

    @Test
    void mapsIncompleteAndMalformedResponses() {
        DniLookupClient.DniLookupResult incomplete = client(200, """
                {"status":200,"success":true,"data":{"nombres":"JOSE"}}
                """).lookup("27427864");
        DniLookupClient.DniLookupResult malformed = client(200, "not-json").lookup("27427864");

        assertEquals(DniLookupClient.DniLookupResult.Status.INCOMPLETE, incomplete.status());
        assertEquals(DniLookupClient.DniLookupResult.Status.INVALID_RESPONSE, malformed.status());
    }

    @Test
    void mapsInvalidTokenAndQuotaResponsesWithoutProviderBody() {
        DniLookupClient.DniLookupResult invalidToken = client(
                401,
                "{\"message\":\"fake-secret-do-not-log\",\"data\":{\"dni\":\"27427864\"}}")
                .lookup("27427864");
        DniLookupClient.DniLookupResult quota = client(
                429,
                "{\"message\":\"quota reached\"}")
                .lookup("27427864");

        assertEquals(DniLookupClient.DniLookupResult.Status.INVALID_TOKEN, invalidToken.status());
        assertEquals(DniLookupClient.DniLookupResult.Status.QUOTA_LIMITED, quota.status());
    }

    @Test
    void mapsTimeoutAndExternalError() {
        FactilizaDniLookupClient timeoutClient = new FactilizaDniLookupClient(
                "https://api.factiliza.com",
                "not-a-real-token",
                objectMapper,
                (url, apiKey) -> {
                    throw new HttpTimeoutException("timeout");
                });
        DniLookupClient.DniLookupResult timeout = timeoutClient.lookup("27427864");

        DniLookupClient.DniLookupResult external = client(503, "{\"message\":\"down\"}")
                .lookup("27427864");

        assertEquals(DniLookupClient.DniLookupResult.Status.TIMEOUT, timeout.status());
        assertEquals(DniLookupClient.DniLookupResult.Status.EXTERNAL_ERROR, external.status());
    }

    @Test
    void mapsTransportFailureToExternalError() {
        FactilizaDniLookupClient client = new FactilizaDniLookupClient(
                "https://api.factiliza.com",
                "not-a-real-token",
                objectMapper,
                (url, apiKey) -> {
                    throw new IOException("provider-token=not-a-real-token");
                });

        DniLookupClient.DniLookupResult result = client.lookup("27427864");

        assertEquals(DniLookupClient.DniLookupResult.Status.EXTERNAL_ERROR, result.status());
        assertNull(result.names());
        assertNull(result.surnames());
    }

    private FactilizaDniLookupClient client(int statusCode, String body) {
        return new FactilizaDniLookupClient(
                "https://api.factiliza.com",
                "not-a-real-token",
                objectMapper,
                (url, apiKey) -> new FactilizaDniLookupClient.HttpResult(statusCode, body));
    }
}
