package com.i2group.ps.watch;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Calls a connector's synchronous acquire endpoint directly, in the same way as the i2 Connect gateway, with the
 * watch owner's identity in the {@code I2-Principal} and {@code I2-Display-Name} headers.
 *
 * <p>Create one instance per scheduled run; service acquire URLs are cached for the life of the instance.
 */
public final class ConnectorClient {
    private static final int MAX_ERROR_BODY_LENGTH = 500;

    private final WatchSettings settings;
    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private final Map<String, JsonNode> connectorConfigs = new HashMap<>();

    public ConnectorClient(final WatchSettings settings, final ObjectMapper mapper, final HttpClient httpClient) {
        this.settings = settings;
        this.mapper = mapper;
        this.httpClient = httpClient;
    }

    public JsonNode acquire(final Watch watch) throws IOException, InterruptedException {
        return acquire(watch.connectorId(), watch.serviceId(), watch.queryPayload(), watch.ownerPrincipal(),
                watch.ownerDisplayName());
    }

    public JsonNode acquire(final String connectorId, final String serviceId, final String queryPayload,
            final String principal, final String displayName) throws IOException, InterruptedException {
        final URI baseUrl = settings.connectorBaseUrl(connectorId);
        final String acquireUrl = acquireUrl(connectorId, serviceId, baseUrl);

        final ObjectNode body = mapper.createObjectNode();
        body.set("payload", mapper.readTree(queryPayload));
        final String sentDisplayName = displayName == null || displayName.isBlank() ? principal : displayName;

        final HttpRequest request = HttpRequest.newBuilder(resolve(baseUrl, acquireUrl))
                .timeout(settings.requestTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("I2-Principal", principal)
                .header("I2-Display-Name", sentDisplayName)
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        final JsonNode response = send(request, "Query");

        final int recordCount = Fingerprinter.recordCount(response);
        if (recordCount > settings.maxRecords()) {
            throw new IllegalStateException("The query returned " + recordCount
                    + " records, which is more than the watch limit of " + settings.maxRecords()
                    + ". Narrow the query.");
        }
        return response;
    }

    private String acquireUrl(final String connectorId, final String serviceId, final URI baseUrl)
            throws IOException, InterruptedException {
        JsonNode config = connectorConfigs.get(connectorId);
        if (config == null) {
            final HttpRequest request = HttpRequest.newBuilder(resolve(baseUrl, "/config"))
                    .timeout(settings.requestTimeout())
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            config = send(request, "Connector configuration request");
            connectorConfigs.put(connectorId, config);
        }
        for (final JsonNode service : config.path("services")) {
            if (serviceId.equals(service.path("id").asText())) {
                final String acquireUrl = service.path("acquireUrl").asText("");
                if (acquireUrl.isEmpty()) {
                    throw new IllegalStateException("Service '" + serviceId
                            + "' is not synchronous. Only services with an acquireUrl can be watched.");
                }
                return acquireUrl;
            }
        }
        throw new IllegalStateException(
                "Connector '" + connectorId + "' has no service '" + serviceId + "'.");
    }

    private JsonNode send(final HttpRequest request, final String description)
            throws IOException, InterruptedException {
        final HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() / 100 != 2) {
            final String body = response.body() == null ? "" : response.body();
            throw new IOException(description + " to " + request.uri() + " failed with HTTP "
                    + response.statusCode() + ": "
                    + (body.length() > MAX_ERROR_BODY_LENGTH ? body.substring(0, MAX_ERROR_BODY_LENGTH) : body));
        }
        return mapper.readTree(response.body());
    }

    private static URI resolve(final URI baseUrl, final String path) {
        return URI.create(baseUrl.toString() + (path.startsWith("/") ? path : "/" + path));
    }
}
