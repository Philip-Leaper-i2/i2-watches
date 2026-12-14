package com.i2group.ps.watch;

import java.time.Instant;

/**
 * A saved connector query that is re-run on a schedule. Times are UTC.
 *
 * @param queryPayload the i2 Connect request "payload" object (conditions, seeds or visualQuery) as JSON, with the
 *        connector's own type IDs
 * @param gatewayPayload the same payload with the gateway's type IDs, for running the query in the web client
 * @param seedRecords JSON describing the chart records used as seeds, for display and re-running; may be null
 * @param summaryTime local time of day (HH:mm) in {@code timeZone}, for DAILY watches
 * @param lastSuccessAt null until the first successful run has recorded a baseline
 */
public record Watch(
        String id,
        String name,
        String ownerUserId,
        String ownerPrincipal,
        String ownerDisplayName,
        String connectorId,
        ExecutionMode executionMode,
        String connectorName,
        String serviceId,
        String serviceName,
        String queryPayload,
        String gatewayPayload,
        String querySummary,
        String seedRecords,
        ScheduleType scheduleType,
        int scheduleMinutes,
        String summaryTime,
        String timeZone,
        boolean countNew,
        boolean countChanged,
        boolean countRemoved,
        StopRule stopRule,
        Status status,
        Instant expiresAt,
        Instant nextRunAt,
        Instant lastRunAt,
        Instant lastSuccessAt,
        String lastError,
        Instant createdAt) {

    public enum ScheduleType {
        INTERVAL,
        DAILY
    }

    public enum ExecutionMode {
        ALWAYS,
        SESSION
    }

    public enum StopRule {
        UNTIL_CHANGE,
        CONTINUOUS
    }

    public enum Status {
        ACTIVE,
        PAUSED,
        SUSPENDED,
        COMPLETE
    }

    public boolean isFirstRun() {
        return lastSuccessAt == null;
    }

    public boolean isExpired(final Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }

    public String shortId() {
        return id.length() > 8 ? id.substring(0, 8) : id;
    }

    public String connectorDisplayName() {
        return connectorName == null || connectorName.isBlank() ? connectorId : connectorName;
    }

    public String serviceDisplayName() {
        return serviceName == null || serviceName.isBlank() ? serviceId : serviceName;
    }
}
