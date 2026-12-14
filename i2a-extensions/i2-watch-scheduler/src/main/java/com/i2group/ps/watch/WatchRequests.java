package com.i2group.ps.watch;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Validates requests from the web client plug-in and turns them into watches.
 * Invalid input causes an {@link IllegalArgumentException} whose message can be shown to the user.
 */
public final class WatchRequests {
    static final int MAX_NAME_LENGTH = 255;
    static final int MAX_STOP_AFTER_DAYS = 3650;
    static final int MAX_INTERVAL_MINUTES = 7 * 24 * 60;
    private static final int MAX_SUMMARY_LENGTH = 2000;

    private WatchRequests() {
    }

    public record Query(String connectorId, String serviceId, String payload) {
    }

    public static Query parseQuery(final JsonNode body, final WatchSettings settings, final ObjectMapper mapper) {
        final String connectorId = requiredText(body, "connectorId", "Connector");
        final String serviceId = requiredText(body, "serviceId", "Service");
        if (!settings.enabledConnectorIds().contains(connectorId)) {
            throw new IllegalArgumentException("Watches are not enabled for connector '" + connectorId + "'.");
        }
        final JsonNode payload = body.path("payload");
        if (!payload.isObject()) {
            throw new IllegalArgumentException("The query is missing.");
        }
        try {
            return new Query(connectorId, serviceId, mapper.writeValueAsString(payload));
        } catch (final Exception ex) {
            throw new IllegalArgumentException("The query is not valid.");
        }
    }

    public static Watch parseNewWatch(final JsonNode body, final WatchSettings settings, final ObjectMapper mapper,
            final String principal, final WatchRepository.UserInfo user, final Instant now) {
        final Query query = parseQuery(body, settings, mapper);
        final Watch.ExecutionMode executionMode = settings.executionMode(query.connectorId());
        final String name = requiredText(body, "name", "Watch name");
        if (name.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("The watch name must be " + MAX_NAME_LENGTH + " characters or fewer.");
        }

        final Watch.ScheduleType scheduleType = parseEnum(Watch.ScheduleType.class,
                body.path("scheduleType").asText("INTERVAL"), "Mode");
        int scheduleMinutes = 0;
        String summaryTime = null;
        final String timeZone = optionalText(body, "timeZone");
        Watch.StopRule stopRule = Watch.StopRule.CONTINUOUS;
        if (scheduleType == Watch.ScheduleType.INTERVAL) {
            scheduleMinutes = body.path("scheduleMinutes").asInt(0);
            if (scheduleMinutes < settings.minIntervalMinutes() || scheduleMinutes > MAX_INTERVAL_MINUTES) {
                throw new IllegalArgumentException("Check every must be between " + settings.minIntervalMinutes()
                        + " and " + MAX_INTERVAL_MINUTES + " minutes.");
            }
            stopRule = parseEnum(Watch.StopRule.class, body.path("stopRule").asText("UNTIL_CHANGE"), "Mode");
        } else {
            summaryTime = WatchSchedule.parseTimeOfDay(body.path("summaryTime").asText("")).toString();
            if (timeZone == null) {
                throw new IllegalArgumentException("A time zone is required for a daily summary.");
            }
            // Daily watches have no interval; the column requires a positive value.
            scheduleMinutes = 24 * 60;
        }
        if (timeZone != null) {
            WatchSchedule.parseZone(timeZone);
        }

        final boolean countNew = body.path("countNew").asBoolean(true);
        final boolean countChanged = body.path("countChanged").asBoolean(true);
        final boolean countRemoved = body.path("countRemoved").asBoolean(false);
        if (!countNew && !countChanged && !countRemoved) {
            throw new IllegalArgumentException("Choose at least one kind of change to count.");
        }

        Instant expiresAt = null;
        final JsonNode stopAfterDays = body.path("stopAfterDays");
        if (!stopAfterDays.isMissingNode() && !stopAfterDays.isNull()) {
            final int days = stopAfterDays.asInt(0);
            if (days < 1 || days > MAX_STOP_AFTER_DAYS) {
                throw new IllegalArgumentException("Stop after must be between 1 and " + MAX_STOP_AFTER_DAYS
                        + " days.");
            }
            expiresAt = now.plus(Duration.ofDays(days));
        }

        final JsonNode seedRecords = body.path("seedRecords");
        final JsonNode gatewayPayload = body.path("gatewayPayload");
        final String seedJson;
        final String gatewayJson;
        try {
            seedJson = seedRecords.isMissingNode() || seedRecords.isNull() ? null
                    : mapper.writeValueAsString(seedRecords);
            gatewayJson = gatewayPayload.isObject() ? mapper.writeValueAsString(gatewayPayload) : query.payload();
        } catch (final Exception ex) {
            throw new IllegalArgumentException("The seeds are not valid.");
        }

        final Watch draft = new Watch(UUID.randomUUID().toString(), name, user.userId(), principal,
                user.displayName(), query.connectorId(), executionMode,
                limit(optionalText(body, "connectorName"), MAX_NAME_LENGTH), query.serviceId(),
                limit(optionalText(body, "serviceName"), MAX_NAME_LENGTH), query.payload(),
                gatewayJson, limit(optionalText(body, "querySummary"), MAX_SUMMARY_LENGTH), seedJson, scheduleType,
                scheduleMinutes, summaryTime, timeZone, countNew, countChanged, countRemoved, stopRule,
                Watch.Status.ACTIVE, expiresAt, null, null, null, null, now);
        return withNextRun(draft, WatchSchedule.nextRunAfter(draft, now));
    }

    static Watch parseWatchUpdate(final JsonNode body, final Watch existing, final WatchSettings settings,
            final Instant now) {
        String name = existing.name();
        if (body.hasNonNull("name")) {
            if (!body.path("name").isTextual()) {
                throw new IllegalArgumentException("The watch name must be text.");
            }
            name = body.path("name").asText().trim();
            if (name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
                throw new IllegalArgumentException(
                        "The watch name must be 1 to " + MAX_NAME_LENGTH + " characters.");
            }
        }

        final Watch.ScheduleType scheduleType = body.hasNonNull("scheduleType")
                ? parseEnum(Watch.ScheduleType.class, body.path("scheduleType").asText(), "Schedule type")
                : existing.scheduleType();
        final int scheduleMinutes;
        final String summaryTime;
        final String timeZone;
        final Watch.StopRule stopRule;
        if (scheduleType == Watch.ScheduleType.INTERVAL) {
            final int defaultMinutes = existing.scheduleType() == Watch.ScheduleType.INTERVAL
                    ? existing.scheduleMinutes() : settings.minIntervalMinutes();
            scheduleMinutes = optionalInt(body, "scheduleMinutes", defaultMinutes);
            if (scheduleMinutes < settings.minIntervalMinutes() || scheduleMinutes > MAX_INTERVAL_MINUTES) {
                throw new IllegalArgumentException("Check every must be between " + settings.minIntervalMinutes()
                        + " and " + MAX_INTERVAL_MINUTES + " minutes.");
            }
            summaryTime = null;
            timeZone = body.hasNonNull("timeZone")
                    ? requiredText(body, "timeZone", "Time zone") : existing.timeZone();
            stopRule = body.hasNonNull("stopRule")
                    ? parseEnum(Watch.StopRule.class, body.path("stopRule").asText(), "Stop rule")
                    : existing.scheduleType() == Watch.ScheduleType.INTERVAL ? existing.stopRule()
                            : Watch.StopRule.CONTINUOUS;
        } else {
            final String requestedTime = body.hasNonNull("summaryTime")
                    ? requiredText(body, "summaryTime", "Summary time") : existing.summaryTime();
            summaryTime = WatchSchedule.parseTimeOfDay(requestedTime).toString();
            timeZone = body.hasNonNull("timeZone")
                    ? requiredText(body, "timeZone", "Time zone") : existing.timeZone();
            if (timeZone == null) {
                throw new IllegalArgumentException("A time zone is required for a daily summary.");
            }
            scheduleMinutes = 24 * 60;
            stopRule = Watch.StopRule.CONTINUOUS;
        }
        if (timeZone != null) {
            WatchSchedule.parseZone(timeZone);
        }

        final boolean countNew = optionalBoolean(body, "countNew", existing.countNew());
        final boolean countChanged = optionalBoolean(body, "countChanged", existing.countChanged());
        final boolean countRemoved = optionalBoolean(body, "countRemoved", existing.countRemoved());
        if (!countNew && !countChanged && !countRemoved) {
            throw new IllegalArgumentException("Choose at least one kind of change to count.");
        }

        Instant expiresAt = existing.expiresAt();
        if (body.has("expiresAt")) {
            final JsonNode expiry = body.path("expiresAt");
            if (expiry.isNull()) {
                expiresAt = null;
            } else {
                if (!expiry.isTextual()) {
                    throw new IllegalArgumentException("The end date must be an ISO-8601 timestamp, or empty.");
                }
                try {
                    expiresAt = Instant.parse(expiry.asText());
                } catch (final DateTimeParseException ex) {
                    throw new IllegalArgumentException("The end date must be a valid ISO-8601 timestamp.");
                }
                if (!expiresAt.isAfter(now) || expiresAt.isAfter(now.plus(Duration.ofDays(MAX_STOP_AFTER_DAYS)))) {
                    throw new IllegalArgumentException(
                            "The end date must be in the future and within " + MAX_STOP_AFTER_DAYS + " days.");
                }
            }
        }

        Watch.Status status = existing.status();
        if (body.hasNonNull("status")) {
            final String value = body.path("status").asText();
            if ("PAUSED".equals(value)) {
                status = Watch.Status.PAUSED;
            } else if ("ACTIVE".equals(value)) {
                status = Watch.Status.ACTIVE;
            } else {
                throw new IllegalArgumentException("Status must be ACTIVE or PAUSED.");
            }
        }

        return new Watch(existing.id(), name, existing.ownerUserId(), existing.ownerPrincipal(),
                existing.ownerDisplayName(), existing.connectorId(), existing.executionMode(), existing.connectorName(),
                existing.serviceId(), existing.serviceName(), existing.queryPayload(), existing.gatewayPayload(),
                existing.querySummary(), existing.seedRecords(), scheduleType, scheduleMinutes, summaryTime, timeZone,
                countNew, countChanged, countRemoved, stopRule, status, expiresAt, existing.nextRunAt(),
                existing.lastRunAt(), existing.lastSuccessAt(), existing.lastError(), existing.createdAt());
    }

    static boolean shouldReactivateAfterEdit(final Watch existing, final Watch updated, final WatchRun latestRun,
            final Instant now) {
        return existing.status() == Watch.Status.COMPLETE
                && existing.scheduleType() == Watch.ScheduleType.INTERVAL
                && existing.stopRule() == Watch.StopRule.UNTIL_CHANGE
                && updated.stopRule() == Watch.StopRule.CONTINUOUS
                && latestRun != null && latestRun.outcome() == WatchRun.Outcome.CHANGES_ALERTED
                && !updated.isExpired(now);
    }

    static Watch withNextRun(final Watch w, final Instant nextRunAt) {
        return new Watch(w.id(), w.name(), w.ownerUserId(), w.ownerPrincipal(), w.ownerDisplayName(),
                w.connectorId(), w.executionMode(), w.connectorName(), w.serviceId(), w.serviceName(), w.queryPayload(),
                w.gatewayPayload(), w.querySummary(), w.seedRecords(), w.scheduleType(), w.scheduleMinutes(),
                w.summaryTime(),
                w.timeZone(), w.countNew(), w.countChanged(), w.countRemoved(), w.stopRule(), w.status(),
                w.expiresAt(), nextRunAt, w.lastRunAt(), w.lastSuccessAt(), w.lastError(), w.createdAt());
    }

    static Watch withStatusAndNextRun(final Watch w, final Watch.Status status, final Instant nextRunAt) {
        return new Watch(w.id(), w.name(), w.ownerUserId(), w.ownerPrincipal(), w.ownerDisplayName(),
                w.connectorId(), w.executionMode(), w.connectorName(), w.serviceId(), w.serviceName(), w.queryPayload(),
                w.gatewayPayload(), w.querySummary(), w.seedRecords(), w.scheduleType(), w.scheduleMinutes(),
                w.summaryTime(), w.timeZone(), w.countNew(), w.countChanged(), w.countRemoved(), w.stopRule(), status,
                w.expiresAt(), nextRunAt, w.lastRunAt(), w.lastSuccessAt(), w.lastError(), w.createdAt());
    }

    static String requiredText(final JsonNode body, final String field, final String label) {
        final String value = optionalText(body, field);
        if (value == null) {
            throw new IllegalArgumentException(label + " is required.");
        }
        return value;
    }

    private static String optionalText(final JsonNode body, final String field) {
        final JsonNode node = body.path(field);
        if (!node.isTextual()) {
            return null;
        }
        final String value = node.asText().trim();
        return value.isEmpty() ? null : value;
    }

    private static int optionalInt(final JsonNode body, final String field, final int defaultValue) {
        if (!body.hasNonNull(field)) {
            return defaultValue;
        }
        final JsonNode node = body.path(field);
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new IllegalArgumentException(field + " must be a whole number.");
        }
        return node.asInt();
    }

    private static boolean optionalBoolean(final JsonNode body, final String field, final boolean defaultValue) {
        if (!body.hasNonNull(field)) {
            return defaultValue;
        }
        final JsonNode node = body.path(field);
        if (!node.isBoolean()) {
            throw new IllegalArgumentException(field + " must be true or false.");
        }
        return node.asBoolean();
    }

    private static String limit(final String value, final int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    private static <E extends Enum<E>> E parseEnum(final Class<E> type, final String value, final String label) {
        try {
            return Enum.valueOf(type, value);
        } catch (final IllegalArgumentException ex) {
            throw new IllegalArgumentException(label + " '" + value + "' is not valid.");
        }
    }
}
