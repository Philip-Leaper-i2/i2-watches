package com.i2group.ps.watch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.Test;

class WatchChangesTest {

    static Watch watch(final boolean countNew, final boolean countChanged, final boolean countRemoved) {
        return new Watch("0123456789", "Vessel watch", "u", "p", null, "c", Watch.ExecutionMode.ALWAYS,
                "Vessel Tracking", "s",
                "Find vessel port calls", "{}", null, null, null, Watch.ScheduleType.INTERVAL, 15, null, null,
                countNew,
                countChanged, countRemoved, Watch.StopRule.UNTIL_CHANGE, Watch.Status.ACTIVE, null, null, null,
                Instant.parse("2026-12-07T14:00:00Z"), null, null);
    }

    @Test
    void countsNewChangedAndRemovedRecords() {
        final WatchChanges changes = WatchChanges.compare(
                Map.of("same", "h1", "edited", "h2", "gone", "h3"),
                Map.of("same", "h1", "edited", "h2b", "added", "h4"));
        assertEquals(new WatchChanges(1, 1, 1), changes);
    }

    @Test
    void alertsOnlyForCountedKindsOfChange() {
        final WatchChanges editedOnly = new WatchChanges(0, 2, 0);
        assertFalse(editedOnly.triggersAlert(watch(true, false, false)));
        assertTrue(editedOnly.triggersAlert(watch(true, true, false)));

        final WatchChanges removedOnly = new WatchChanges(0, 0, 3);
        assertFalse(removedOnly.triggersAlert(watch(true, true, false)));
        assertTrue(removedOnly.triggersAlert(watch(false, false, true)));
    }

    @Test
    void alertTextMatchesTheDesign() {
        final Watch watch = watch(true, true, false);
        assertEquals("Vessel watch: 3 new, 1 edited", WatchAlertText.title(watch, new WatchChanges(3, 1, 0)));
        assertEquals("Vessel watch: 3 new, 1 edited, 2 removed",
                WatchAlertText.title(watch, new WatchChanges(3, 1, 2)));
        assertEquals("Vessel Tracking · Find vessel port calls · watch 01234567 · changes between "
                + "07 Dec 2026 14:00 and 07 Dec 2026 17:45 UTC.\nOpen Watches in the web client to view the results.",
                WatchAlertText.message(watch, Instant.parse("2026-12-07T17:45:00Z")));
    }
}
