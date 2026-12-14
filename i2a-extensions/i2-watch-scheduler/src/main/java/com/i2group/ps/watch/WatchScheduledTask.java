package com.i2group.ps.watch;

import java.net.http.HttpClient;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.i2group.disco.alerts.AlertIcon;
import com.i2group.disco.alerts.IAlertManager;
import com.i2group.disco.alerts.SendTo;
import com.i2group.disco.task.spi.CustomTaskFailedException;
import com.i2group.disco.task.spi.IScheduledTask;
import com.i2group.tracing.ITracer;

/**
 * Runs due watches: re-runs each watch's connector query as its owner, compares the results with the baseline,
 * alerts the owner when they change, and saves the new baseline.
 *
 * <p>Configure with {@code CustomTaskScheduler.WatchRunner.Class=com.i2group.ps.watch.WatchScheduledTask} and
 * {@code CustomTaskScheduler.WatchRunner.Expression=* * * * *}.
 */
public final class WatchScheduledTask implements IScheduledTask {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicBoolean running = new AtomicBoolean();

    private ITracer tracer;
    private WatchRepository repository;
    private WatchSettings settings;
    private WatchRunner runner;
    private HttpClient httpClient;
    private IAlertManager alertManager;

    @Override
    public void onStartup(final IScheduledTaskObjects objects) {
        tracer = objects.getTracerFactory().getTracer(getClass());
        alertManager = objects.getAlertManager();
        try {
            settings = WatchSettings.load();
            repository = new WatchRepository(InfoStore.lookupDataSource());
        } catch (final RuntimeException ex) {
            tracer.error("The watch scheduler could not start.", ex);
            throw CustomTaskFailedException.cancel("The watch scheduler could not start: " + ex.getMessage());
        }
        httpClient = WatchHttp.newClient(settings);
        runner = new WatchRunner(repository, settings, new Fingerprinter(mapper),
                (userId, title, message) -> alertManager.createAlert(
                        SendTo.createWithUserIds(userId), title, AlertIcon.INFORMATION, message, null)
                        .getSentToCount(),
                new WatchRunner.Log() {
                    @Override
                    public void info(final String message) {
                        tracer.info(message);
                    }

                    @Override
                    public void warn(final String message, final Throwable cause) {
                        if (cause == null) {
                            tracer.warn(message);
                        } else {
                            tracer.warn(message, cause);
                        }
                    }
                });
    }

    @Override
    public void run() {
        // The scheduler can start a new run before a slow one finishes; skip rather than overlap.
        if (!running.compareAndSet(false, true)) {
            tracer.info("Previous watch run is still in progress; skipping this run.");
            return;
        }
        try {
            final List<Watch> watches;
            try {
                // The task fires on whole minutes, slightly late. Scheduling from the minute boundary stops an
                // every-minute watch landing just after the next run and so only running every other minute.
                watches = repository.claimDueWatches(settings.maxWatchesPerRun(),
                        Instant.now().truncatedTo(ChronoUnit.MINUTES));
            } catch (final SQLException ex) {
                tracer.warn("Could not read due watches.", ex);
                throw CustomTaskFailedException.reschedule("Could not read due watches. Will try again later.");
            }
            final ConnectorClient client = new ConnectorClient(settings, mapper, httpClient);
            for (final Watch watch : watches) {
                runner.run(watch, client);
            }
            if (!watches.isEmpty()) {
                tracer.info("Ran " + watches.size() + " watch(es).");
            }
            deliverPendingAlerts();
        } finally {
            running.set(false);
        }
    }

    private void deliverPendingAlerts() {
        for (int i = 0; i < settings.maxWatchesPerRun(); i++) {
            WatchRepository.AlertDelivery delivery = null;
            try {
                delivery = repository.claimAlertDelivery(Instant.now());
                if (delivery == null) {
                    return;
                }
                final int sentTo = alertManager.createAlert(SendTo.createWithUserIds(delivery.ownerUserId()),
                        delivery.title(), AlertIcon.INFORMATION, delivery.message(), null).getSentToCount();
                if (sentTo == 0) {
                    throw new IllegalStateException("The alert was not delivered to its owner.");
                }
                repository.markAlertSent(delivery.id());
            } catch (final SQLException | RuntimeException ex) {
                tracer.warn("A queued watch alert could not be delivered.", ex);
                if (delivery == null) {
                    return;
                }
                try {
                    repository.markAlertFailed(delivery.id(), WatchRunner.describe(ex), Instant.now());
                } catch (final SQLException markEx) {
                    tracer.warn("Could not record a queued watch alert failure.", markEx);
                }
            }
        }
    }
}
