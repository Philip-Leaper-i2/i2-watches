package com.i2group.ps.watch;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Settings read from {@code watch-scheduler.properties} on the server classpath.
 *
 * <pre>
 * connector.&lt;connectorId&gt;.baseUrl=http://host:port
 * connector.&lt;connectorId&gt;.executionMode=ALWAYS|SESSION
 * connector.&lt;connectorId&gt;.excludedProperties=PT1,PT2
 * maxRecords=10000
 * requestTimeoutSeconds=60
 * maxWatchesPerRun=50
 * minIntervalMinutes=1
 * </pre>
 */
public final class WatchSettings {
    public static final String RESOURCE_NAME = "watch-scheduler.properties";

    private final Properties properties;

    WatchSettings(final Properties properties) {
        this.properties = properties;
    }

    public static WatchSettings load() {
        final Properties properties = new Properties();
        try (InputStream in = WatchSettings.class.getClassLoader().getResourceAsStream(RESOURCE_NAME)) {
            if (in == null) {
                throw new IllegalStateException(RESOURCE_NAME + " was not found on the classpath.");
            }
            properties.load(in);
        } catch (final IOException ex) {
            throw new IllegalStateException("Failed to read " + RESOURCE_NAME, ex);
        }
        return new WatchSettings(properties);
    }

    public URI connectorBaseUrl(final String connectorId) {
        final String value = properties.getProperty("connector." + connectorId + ".baseUrl", "").trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException(
                    "No baseUrl is configured for connector '" + connectorId + "' in " + RESOURCE_NAME + ".");
        }
        return URI.create(value.endsWith("/") ? value.substring(0, value.length() - 1) : value);
    }

    public Watch.ExecutionMode executionMode(final String connectorId) {
        final String key = "connector." + connectorId + ".executionMode";
        final String configured = properties.getProperty(key, "").trim();
        final Watch.ExecutionMode mode;
        if (configured.isEmpty()) {
            if (properties.getProperty("connector." + connectorId + ".baseUrl", "").isBlank()) {
                throw new IllegalArgumentException("No executionMode is configured for connector '" + connectorId
                        + "' in " + RESOURCE_NAME + ".");
            }
            mode = Watch.ExecutionMode.ALWAYS;
        } else {
            try {
                mode = Watch.ExecutionMode.valueOf(configured.toUpperCase(java.util.Locale.ROOT));
            } catch (final IllegalArgumentException ex) {
                throw new IllegalArgumentException("Invalid executionMode for connector '" + connectorId
                        + "'. Use ALWAYS or SESSION.");
            }
        }
        if (mode == Watch.ExecutionMode.ALWAYS
                && properties.getProperty("connector." + connectorId + ".baseUrl", "").isBlank()) {
            throw new IllegalArgumentException("Connector '" + connectorId
                    + "' requires a baseUrl for ALWAYS execution.");
        }
        return mode;
    }

    public Map<String, Watch.ExecutionMode> connectorExecutionModes() {
        return enabledConnectorIds().stream()
                .collect(Collectors.toUnmodifiableMap(id -> id, this::executionMode));
    }

    public Set<String> excludedProperties(final String connectorId) {
        final String value = properties.getProperty("connector." + connectorId + ".excludedProperties", "");
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    public int maxRecords() {
        return intValue("maxRecords", 10000);
    }

    public Duration requestTimeout() {
        return Duration.ofSeconds(intValue("requestTimeoutSeconds", 60));
    }

    public int maxWatchesPerRun() {
        return intValue("maxWatchesPerRun", 50);
    }

    public int minIntervalMinutes() {
        return Math.max(1, intValue("minIntervalMinutes", 1));
    }

    /**
     * The connectors that watches can use: those with a configured baseUrl.
     */
    public Set<String> enabledConnectorIds() {
        return properties.stringPropertyNames().stream()
                .filter(key -> key.startsWith("connector.")
                        && (key.endsWith(".baseUrl") || key.endsWith(".executionMode")))
                .map(key -> key.substring("connector.".length(), key.lastIndexOf('.')))
                .filter(id -> hasConfiguredConnector(id))
                .collect(Collectors.toUnmodifiableSet());
    }

    private boolean hasConfiguredConnector(final String connectorId) {
        executionMode(connectorId);
        return true;
    }

    private int intValue(final String key, final int defaultValue) {
        final String value = properties.getProperty(key);
        return value == null || value.isBlank() ? defaultValue : Integer.parseInt(value.trim());
    }
}
