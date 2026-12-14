package com.i2group.ps.watch;

import java.time.Instant;

/**
 * One run of a watch, as shown in its run history. Counts are null when they do not apply.
 */
public record WatchRun(
        Instant startedAt,
        Instant finishedAt,
        Outcome outcome,
        Integer recordCount,
        Integer newCount,
        Integer changedCount,
        Integer removedCount,
        String error) {

    public enum Outcome {
        BASELINE,
        NO_CHANGES,
        CHANGES_ALERTED,
        CHANGES_NOT_ALERTED,
        FAILED,
        EXPIRED
    }

    public static WatchRun baseline(final Instant startedAt, final Instant finishedAt, final int recordCount) {
        return new WatchRun(startedAt, finishedAt, Outcome.BASELINE, recordCount, null, null, null, null);
    }

    public static WatchRun compared(final Instant startedAt, final Instant finishedAt, final Outcome outcome,
            final int recordCount, final WatchChanges changes) {
        return new WatchRun(startedAt, finishedAt, outcome, recordCount, changes.newCount(), changes.changedCount(),
                changes.removedCount(), null);
    }

    public static WatchRun failed(final Instant startedAt, final Instant finishedAt, final String error) {
        return new WatchRun(startedAt, finishedAt, Outcome.FAILED, null, null, null, null, error);
    }

    public static WatchRun expired(final Instant at) {
        return new WatchRun(at, at, Outcome.EXPIRED, null, null, null, null, null);
    }
}
