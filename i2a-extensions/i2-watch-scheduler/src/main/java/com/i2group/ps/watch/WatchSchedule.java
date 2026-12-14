package com.i2group.ps.watch;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * Works out when a watch next runs.
 */
public final class WatchSchedule {
    private static final DateTimeFormatter TIME_OF_DAY = DateTimeFormatter.ofPattern("HH:mm");

    private WatchSchedule() {
    }

    public static Instant nextRunAfter(final Watch watch, final Instant now) {
        return switch (watch.scheduleType()) {
            case INTERVAL -> now.plus(Duration.ofMinutes(watch.scheduleMinutes()));
            case DAILY -> nextDailyRun(parseTimeOfDay(watch.summaryTime()), parseZone(watch.timeZone()), now);
        };
    }

    /**
     * The first time after {@code now} at which the wall clock in {@code zone} reads {@code timeOfDay}. On days when
     * that time does not exist (a DST gap), the run happens at the first valid time after it.
     */
    static Instant nextDailyRun(final LocalTime timeOfDay, final ZoneId zone, final Instant now) {
        final ZonedDateTime localNow = now.atZone(zone);
        ZonedDateTime candidate = localNow.toLocalDate().atTime(timeOfDay).atZone(zone);
        if (!candidate.toInstant().isAfter(now)) {
            candidate = localNow.toLocalDate().plusDays(1).atTime(timeOfDay).atZone(zone);
        }
        return candidate.toInstant();
    }

    public static LocalTime parseTimeOfDay(final String value) {
        try {
            return LocalTime.parse(value == null ? "" : value.trim(), TIME_OF_DAY);
        } catch (final DateTimeParseException ex) {
            throw new IllegalArgumentException("The summary time must be in the format HH:mm.");
        }
    }

    public static ZoneId parseZone(final String value) {
        try {
            return ZoneId.of(value == null ? "" : value.trim());
        } catch (final DateTimeException ex) {
            throw new IllegalArgumentException("'" + value + "' is not a valid time zone.");
        }
    }
}
