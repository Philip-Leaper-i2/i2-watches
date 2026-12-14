package com.i2group.ps.watch;

import java.util.Map;

/**
 * The differences between a watch's baseline and the fingerprints from its latest run.
 */
public record WatchChanges(int newCount, int changedCount, int removedCount) {

    public static WatchChanges compare(final Map<String, String> baseline, final Map<String, String> current) {
        int newCount = 0;
        int changedCount = 0;
        for (final Map.Entry<String, String> entry : current.entrySet()) {
            final String previousHash = baseline.get(entry.getKey());
            if (previousHash == null) {
                newCount++;
            } else if (!previousHash.equals(entry.getValue())) {
                changedCount++;
            }
        }
        int removedCount = 0;
        for (final String recordId : baseline.keySet()) {
            if (!current.containsKey(recordId)) {
                removedCount++;
            }
        }
        return new WatchChanges(newCount, changedCount, removedCount);
    }

    public boolean isEmpty() {
        return newCount == 0 && changedCount == 0 && removedCount == 0;
    }

    /**
     * Whether the changes include a kind of change that the watch counts.
     */
    public boolean triggersAlert(final Watch watch) {
        return (watch.countNew() && newCount > 0)
                || (watch.countChanged() && changedCount > 0)
                || (watch.countRemoved() && removedCount > 0);
    }
}
