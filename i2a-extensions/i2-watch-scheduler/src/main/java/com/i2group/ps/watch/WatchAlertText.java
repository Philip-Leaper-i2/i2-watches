package com.i2group.ps.watch;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Builds alert text that stands on its own, because an alert cannot open the web client at a specific watch.
 */
public final class WatchAlertText {
    private static final int MAX_NAME_LENGTH = 100;
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm", Locale.UK);

    private WatchAlertText() {
    }

    public static String title(final Watch watch, final WatchChanges changes) {
        final List<String> parts = new ArrayList<>();
        if (watch.countNew() || changes.newCount() > 0) {
            parts.add(changes.newCount() + " new");
        }
        if (watch.countChanged()) {
            parts.add(changes.changedCount() + " edited");
        }
        if (watch.countRemoved() || changes.removedCount() > 0) {
            parts.add(changes.removedCount() + " removed");
        }
        return truncate(watch.name()) + ": " + String.join(", ", parts);
    }

    public static String message(final Watch watch, final Instant runAt) {
        final ZoneId zone = zoneOf(watch);
        final String end = TIME_FORMAT.withZone(zone).format(runAt);
        final String window = watch.lastSuccessAt() == null
                ? "changes up to " + end
                : "changes between " + TIME_FORMAT.withZone(zone).format(watch.lastSuccessAt()) + " and " + end;
        final String zoneSuffix = zone.equals(ZoneOffset.UTC) ? " UTC" : " (" + zone.getId() + ")";
        return watch.connectorDisplayName() + " · " + watch.serviceDisplayName() + " · watch " + watch.shortId()
                + " · " + window + zoneSuffix + ".\n"
                + "Open Watches in the web client to view the results.";
    }

    private static ZoneId zoneOf(final Watch watch) {
        try {
            return watch.timeZone() == null || watch.timeZone().isBlank()
                    ? ZoneOffset.UTC
                    : ZoneId.of(watch.timeZone());
        } catch (final RuntimeException ex) {
            return ZoneOffset.UTC;
        }
    }

    private static String truncate(final String name) {
        return name.length() <= MAX_NAME_LENGTH ? name : name.substring(0, MAX_NAME_LENGTH - 1) + "…";
    }
}
