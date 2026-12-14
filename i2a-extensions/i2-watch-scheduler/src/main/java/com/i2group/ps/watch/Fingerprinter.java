package com.i2group.ps.watch;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Turns an i2 Connect acquire response into per-record fingerprints: record ID to a SHA-256 hash of the record's
 * normalised content.
 *
 * <p>Only the record type, the properties (minus excluded property types) and, for links, the ends and direction
 * are hashed. Source references and other presentation fields are ignored. Object keys are sorted so that the
 * order in which a connector writes properties does not matter.
 */
public final class Fingerprinter {
    private static final List<String> LINK_FIELDS = List.of("fromEndId", "toEndId", "linkDirection");

    private final ObjectMapper mapper;

    public Fingerprinter(final ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public Map<String, String> fingerprint(final JsonNode response, final Set<String> excludedProperties) {
        final Map<String, String> fingerprints = new HashMap<>();
        addRecords(response.path("entities"), false, excludedProperties, fingerprints);
        addRecords(response.path("links"), true, excludedProperties, fingerprints);
        return fingerprints;
    }

    public static int recordCount(final JsonNode response) {
        return response.path("entities").size() + response.path("links").size();
    }

    private void addRecords(final JsonNode records, final boolean isLink, final Set<String> excludedProperties,
            final Map<String, String> fingerprints) {
        for (final JsonNode record : records) {
            final String id = record.path("id").asText("");
            if (id.isEmpty()) {
                throw new IllegalArgumentException("The connector returned a record without an id.");
            }
            final ObjectNode content = mapper.createObjectNode();
            content.put("typeId", record.path("typeId").asText(""));
            final ObjectNode properties = content.putObject("properties");
            record.path("properties").fields().forEachRemaining(entry -> {
                if (!excludedProperties.contains(entry.getKey())) {
                    properties.set(entry.getKey(), entry.getValue());
                }
            });
            if (isLink) {
                for (final String field : LINK_FIELDS) {
                    content.set(field, record.path(field));
                }
            }
            fingerprints.put(id, sha256(canonicalJson(content)));
        }
    }

    private String canonicalJson(final JsonNode node) {
        try {
            return mapper.writeValueAsString(sorted(node));
        } catch (final JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialise record content.", ex);
        }
    }

    private JsonNode sorted(final JsonNode node) {
        if (node.isObject()) {
            final List<String> names = new ArrayList<>();
            node.fieldNames().forEachRemaining(names::add);
            Collections.sort(names);
            final ObjectNode result = mapper.createObjectNode();
            for (final String name : names) {
                result.set(name, sorted(node.get(name)));
            }
            return result;
        }
        if (node.isArray()) {
            final ArrayNode result = mapper.createArrayNode();
            node.forEach(child -> result.add(sorted(child)));
            return result;
        }
        return node;
    }

    private static String sha256(final String value) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
