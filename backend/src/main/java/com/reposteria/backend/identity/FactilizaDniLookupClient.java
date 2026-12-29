package com.reposteria.backend.identity;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class FactilizaDniLookupClient implements DniLookupClient {

    interface HttpTransport {
        HttpResult exchange(String url, String apiKey) throws IOException, InterruptedException;
    }

    record HttpResult(int statusCode, String body) {
    }

    private final String baseUrl;
    private final String apiKey;
    private final HttpTransport transport;
    private final ObjectMapper objectMapper;

    @Autowired
    public FactilizaDniLookupClient(
            @Value("${dni.lookup.base-url:https://api.factiliza.com}") String baseUrl,
            @Value("${dni.lookup.api-key:}") String apiKey,
            ObjectMapper objectMapper) {
        this(baseUrl, apiKey, objectMapper, new JavaHttpTransport());
    }

    FactilizaDniLookupClient(
            String baseUrl,
            String apiKey,
            ObjectMapper objectMapper,
            HttpTransport transport) {
        this.baseUrl = baseUrl == null ? "" : baseUrl.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.objectMapper = objectMapper;
        this.transport = transport;
    }

    @Override
    public DniLookupResult lookup(String dni) {
        if (apiKey.isBlank()) {
            return new DniLookupResult(DniLookupResult.Status.UNAVAILABLE, null, null);
        }

        HttpResult result;
        try {
            String url = baseUrl.replaceAll("/+$", "") + "/v1/dni/info/" + dni;
            result = transport.exchange(url, apiKey);
        } catch (HttpTimeoutException exception) {
            return new DniLookupResult(DniLookupResult.Status.TIMEOUT, null, null);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return new DniLookupResult(DniLookupResult.Status.UNAVAILABLE, null, null);
        } catch (IOException | RuntimeException exception) {
            return new DniLookupResult(DniLookupResult.Status.EXTERNAL_ERROR, null, null);
        }

        return mapResult(result);
    }

    private DniLookupResult mapResult(HttpResult result) {
        int statusCode = result.statusCode();
        if (statusCode == 401 || statusCode == 403) {
            return new DniLookupResult(DniLookupResult.Status.INVALID_TOKEN, null, null);
        }
        if (statusCode == 404) {
            return new DniLookupResult(DniLookupResult.Status.NOT_FOUND, null, null);
        }
        if (statusCode == 402 || statusCode == 429) {
            return new DniLookupResult(DniLookupResult.Status.QUOTA_LIMITED, null, null);
        }
        if (statusCode == 408 || statusCode == 504) {
            return new DniLookupResult(DniLookupResult.Status.TIMEOUT, null, null);
        }
        if (statusCode < 200 || statusCode >= 300) {
            return statusCode >= 500
                    ? new DniLookupResult(DniLookupResult.Status.EXTERNAL_ERROR, null, null)
                    : new DniLookupResult(DniLookupResult.Status.INVALID_RESPONSE, null, null);
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(result.body());
        } catch (RuntimeException exception) {
            return new DniLookupResult(DniLookupResult.Status.INVALID_RESPONSE, null, null);
        }
        if (root == null || !root.isObject()) {
            return new DniLookupResult(DniLookupResult.Status.INVALID_RESPONSE, null, null);
        }

        JsonNode success = root.path("success");
        if (success.isBoolean() && !success.booleanValue()) {
            return new DniLookupResult(DniLookupResult.Status.NOT_FOUND, null, null);
        }
        JsonNode data = root.path("data");
        if (!data.isObject()) {
            return new DniLookupResult(DniLookupResult.Status.INCOMPLETE, null, null);
        }

        String names = text(data, "nombres");
        String paternalSurname = text(data, "apellido_paterno");
        String maternalSurname = text(data, "apellido_materno");
        if (names.isBlank() || paternalSurname.isBlank() || maternalSurname.isBlank()) {
            return new DniLookupResult(DniLookupResult.Status.INCOMPLETE, null, null);
        }

        String surnames = (paternalSurname + " " + maternalSurname).trim();
        if (names.length() > 120 || surnames.length() > 240) {
            return new DniLookupResult(DniLookupResult.Status.INVALID_RESPONSE, null, null);
        }
        return new DniLookupResult(DniLookupResult.Status.FOUND, names, surnames);
    }

    private String text(JsonNode object, String field) {
        JsonNode value = object.path(field);
        return value.isTextual() ? value.textValue().trim() : "";
    }

    private static final class JavaHttpTransport implements HttpTransport {
        private final HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();

        @Override
        public HttpResult exchange(String url, String apiKey) throws IOException, InterruptedException {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(8))
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return new HttpResult(response.statusCode(), response.body());
        }
    }
}
