package com.i2group.ps.watch;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Runs one watch: re-runs its query as the owner, compares the results with the baseline, alerts the owner when
 * counted changes are found, and saves the new baseline and a run history entry.
 */
public final class WatchRunner {

    /**
     * Sends an alert to an i2 Analyze user.
     */
    @FunctionalInterface
    public interface AlertSender {
        /**
         * @return the number of users the alert was sent to
         */
        int send(String userId, String title, String message) throws SQLException;
    }

    /**
     * Logs messages from a run.
     */
    public interface Log {
        void info(String message);

        void warn(String message, Throwable cause);
    }

    private final WatchRepository repository;
    private final WatchSettings settings;
    private final Fingerprinter fingerprinter;
    private final AlertSender alertSender;
    private final Log log;

    public WatchRunner(final WatchRepository repository, final WatchSettings settings,
            final Fingerprinter fingerprinter, final AlertSender alertSender, final Log log) {
        this.repository = repository;
        this.settings = settings;
        this.fingerprinter = fingerprinter;
        this.alertSender = alertSender;
        this.log = log;
    }

    /**
     * Fetches the current fingerprints for a query, as its owner.
     */
    public Map<String, String> fetch(final ConnectorClient client, final Watch watch) throws Exception {
        final JsonNode response = client.acquire(watch);
        return fingerprinter.fingerprint(response, settings.excludedProperties(watch.connectorId()));
    }

    public WatchRun run(final Watch watch, final ConnectorClient client) {
        final Instant startedAt = Instant.now();
        if (watch.isExpired(startedAt)) {
            try {
                repository.markExpired(watch.id(), startedAt);
                log.info("Watch " + watch.id() + ": stopped because it expired.");
            } catch (final SQLException ex) {
                log.warn("Could not mark watch " + watch.id() + " as expired.", ex);
            }
            return WatchRun.expired(startedAt);
        }
        try {
            final Map<String, String> current = fetch(client, watch);

            if (watch.isFirstRun()) {
                final WatchRun run = WatchRun.baseline(startedAt, Instant.now(), current.size());
                repository.recordSuccess(watch.id(), current, false, run);
                log.info("Watch " + watch.id() + ": baseline recorded with " + current.size() + " record(s).");
                return run;
            }

            final WatchChanges changes = WatchChanges.compare(repository.loadBaseline(watch.id()), current);
            final boolean alert = changes.triggersAlert(watch);
            if (alert) {
                final int sentTo = alertSender.send(watch.ownerUserId(), WatchAlertText.title(watch, changes),
                        WatchAlertText.message(watch, startedAt));
                if (sentTo == 0) {
                    log.warn("Watch " + watch.id() + ": alert was not delivered. User ID '" + watch.ownerUserId()
                            + "' has not logged in to i2 Analyze or does not exist.", null);
                }
            }
            final WatchRun.Outcome outcome = changes.isEmpty()
                    ? WatchRun.Outcome.NO_CHANGES
                    : alert ? WatchRun.Outcome.CHANGES_ALERTED : WatchRun.Outcome.CHANGES_NOT_ALERTED;
            final boolean complete = alert && watch.scheduleType() == Watch.ScheduleType.INTERVAL
                    && watch.stopRule() == Watch.StopRule.UNTIL_CHANGE;
            final WatchRun run = WatchRun.compared(startedAt, Instant.now(), outcome, current.size(), changes);
            repository.recordSuccess(watch.id(), current, complete, run);
            log.info("Watch " + watch.id() + ": " + changes + (alert ? ", alert sent." : ", no alert."));
            return run;
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return recordFailure(watch, startedAt, ex);
        } catch (final Exception ex) {
            return recordFailure(watch, startedAt, ex);
        }
    }

    private WatchRun recordFailure(final Watch watch, final Instant startedAt, final Exception ex) {
        log.warn("Watch " + watch.id() + " failed: " + ex.getMessage(), ex);
        final WatchRun run = WatchRun.failed(startedAt, Instant.now(), describe(ex));
        try {
            repository.recordFailure(watch.id(), run);
        } catch (final SQLException sqlEx) {
            log.warn("Could not record the failure of watch " + watch.id() + ".", sqlEx);
        }
        return run;
    }

    public static String describe(final Exception ex) {
        return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
    }
}
