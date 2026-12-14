package com.i2group.ps.watch;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

/**
 * Reads and updates watches, baselines and run history in the IS_PS schema of the Information Store (SQL Server).
 * All times are stored as UTC.
 */
public final class WatchRepository {
    private static final int MAX_RECORD_ID_LENGTH = 400;
    private static final int MAX_ERROR_LENGTH = 2000;
    private static final int BATCH_SIZE = 1000;

    private static final String WATCH_COLUMNS = "w.id, w.name, w.owner_user_id, w.owner_principal, "
            + "w.owner_display_name, w.connector_id, w.connector_name, w.service_id, w.service_name, w.query_payload, "
            + "w.execution_mode, w.gateway_payload, w.query_summary, w.seed_records, w.schedule_type, w.schedule_minutes, "
            + "w.summary_time, w.time_zone, "
            + "w.count_new, w.count_changed, w.count_removed, w.stop_rule, w.status, w.expires_at, w.next_run_at, "
            + "w.last_run_at, w.last_success_at, w.last_error, w.created_date";
    private static final String RUN_COLUMNS = "started_at, finished_at, outcome, record_count, new_count, "
            + "changed_count, removed_count, error";
    private static final String DUE_CONDITION =
            "status = 'ACTIVE' AND execution_mode = 'ALWAYS' "
                    + "AND (next_run_at IS NULL OR next_run_at <= SYSUTCDATETIME())";

    private final DataSource dataSource;

    public WatchRepository(final DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public record UserInfo(String userId, String displayName) {
    }

    public record WatchSummary(Watch watch, WatchRun lastRun, long unseenAlertCount) {
    }

    public record SessionClaim(Watch watch, String leaseToken) {
    }

    public record AlertDelivery(String id, String ownerUserId, String title, String message) {
    }

    public record AlertDeliveryStatus(String status, String lastError) {
    }

    public static final class SessionLeaseException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        SessionLeaseException() {
            super("The session check lease is no longer valid.");
        }
    }

    /**
     * Claims up to {@code limit} due watches by moving their next run time forward. A watch is returned only if this
     * call moved it, so two overlapping runs (or server nodes) do not both run the same watch.
     */
    public List<Watch> claimDueWatches(final int limit, final Instant now) throws SQLException {
        final List<Watch> claimed = new ArrayList<>();
        try (Connection connection = dataSource.getConnection()) {
            final List<Watch> candidates = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement("SELECT TOP (?) " + WATCH_COLUMNS
                    + " FROM IS_PS.Watch w WHERE " + DUE_CONDITION + " ORDER BY next_run_at")) {
                select.setInt(1, limit);
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        candidates.add(toWatch(rs));
                    }
                }
            }
            try (PreparedStatement claim = connection.prepareStatement(
                    "UPDATE IS_PS.Watch SET next_run_at = ? WHERE id = ? AND " + DUE_CONDITION)) {
                for (final Watch watch : candidates) {
                    final Instant next;
                    try {
                        next = WatchSchedule.nextRunAfter(watch, now);
                    } catch (final IllegalArgumentException ex) {
                        recordFailure(watch.id(), WatchRun.failed(now, now, ex.getMessage()));
                        setStatus(connection, watch.id(), Watch.Status.SUSPENDED);
                        continue;
                    }
                    claim.setTimestamp(1, toTimestamp(next));
                    claim.setString(2, watch.id());
                    if (claim.executeUpdate() == 1) {
                        claimed.add(watch);
                    }
                }
            }
        }
        return claimed;
    }

    public SessionClaim claimSessionWatch(final String principal, final Instant now) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                expireSessionWatches(connection, principal, now);
                final Watch watch;
                try (PreparedStatement select = connection.prepareStatement("SELECT TOP (1) " + WATCH_COLUMNS
                        + " FROM IS_PS.Watch w WITH (UPDLOCK, READPAST, ROWLOCK) "
                        + "WHERE w.owner_principal = ? AND w.status = 'ACTIVE' AND w.execution_mode = 'SESSION' "
                        + "AND (w.next_run_at IS NULL OR w.next_run_at <= ?) "
                        + "AND (w.session_lease_expires IS NULL OR w.session_lease_expires <= ?) "
                        + "ORDER BY w.next_run_at")) {
                    select.setString(1, principal);
                    select.setTimestamp(2, toTimestamp(now));
                    select.setTimestamp(3, toTimestamp(now));
                    try (ResultSet rs = select.executeQuery()) {
                        if (!rs.next()) {
                            connection.commit();
                            return null;
                        }
                        watch = toWatch(rs);
                    }
                }
                final String token = UUID.randomUUID().toString();
                final Instant nextRun = WatchSchedule.nextRunAfter(watch, now);
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE IS_PS.Watch SET next_run_at = ?, session_lease_token = ?, "
                                + "session_lease_expires = ? WHERE id = ?")) {
                    update.setTimestamp(1, toTimestamp(nextRun));
                    update.setString(2, token);
                    update.setTimestamp(3, toTimestamp(now.plusSeconds(300)));
                    update.setString(4, watch.id());
                    update.executeUpdate();
                }
                connection.commit();
                return new SessionClaim(watch, token);
            } catch (final SQLException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    private void expireSessionWatches(final Connection connection, final String principal, final Instant now)
            throws SQLException {
        final List<String> expiredIds = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT w.id FROM IS_PS.Watch w WITH (UPDLOCK, READPAST, ROWLOCK) "
                        + "WHERE w.owner_principal = ? AND w.status = 'ACTIVE' AND w.execution_mode = 'SESSION' "
                        + "AND w.expires_at <= ? AND (w.session_lease_expires IS NULL OR w.session_lease_expires <= ?)")) {
            select.setString(1, principal);
            select.setTimestamp(2, toTimestamp(now));
            select.setTimestamp(3, toTimestamp(now));
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    expiredIds.add(rs.getString(1));
                }
            }
        }
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE IS_PS.Watch SET status = 'COMPLETE', last_run_at = ?, last_error = NULL, "
                        + "session_lease_token = NULL, session_lease_expires = NULL, "
                        + "modified_date = SYSUTCDATETIME() WHERE id = ? AND status = 'ACTIVE'")) {
            for (final String watchId : expiredIds) {
                update.setTimestamp(1, toTimestamp(now));
                update.setString(2, watchId);
                if (update.executeUpdate() == 1) {
                    insertRun(connection, watchId, WatchRun.expired(now));
                }
            }
        }
    }

    public WatchRun completeSessionCheck(final String watchId, final String principal, final String leaseToken,
            final Map<String, String> fingerprints, final Instant now) throws SQLException {
        validateFingerprints(fingerprints);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                final Watch watch = findLeasedSessionWatch(connection, watchId, principal, leaseToken, now);
                final Map<String, String> previous = loadBaseline(connection, watchId);
                final WatchChanges changes = WatchChanges.compare(previous, fingerprints);
                final boolean alert = changes.triggersAlert(watch);
                final WatchRun.Outcome outcome = changes.isEmpty() ? WatchRun.Outcome.NO_CHANGES
                        : alert ? WatchRun.Outcome.CHANGES_ALERTED : WatchRun.Outcome.CHANGES_NOT_ALERTED;
                final boolean complete = alert && watch.scheduleType() == Watch.ScheduleType.INTERVAL
                        && watch.stopRule() == Watch.StopRule.UNTIL_CHANGE;
                final WatchRun run = WatchRun.compared(now, now, outcome, fingerprints.size(), changes);
                replaceBaseline(connection, watchId, fingerprints);
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE IS_PS.Watch SET last_run_at = ?, last_success_at = ?, last_error = NULL, "
                                + "modified_date = SYSUTCDATETIME(), "
                                + "status = CASE WHEN ? = 1 AND status = 'ACTIVE' "
                                + "AND schedule_type = 'INTERVAL' AND stop_rule = 'UNTIL_CHANGE' "
                                + "THEN 'COMPLETE' ELSE status END, "
                                + "session_lease_token = NULL, session_lease_expires = NULL "
                                + "WHERE id = ? AND owner_principal = ? AND session_lease_token = ?")) {
                    update.setTimestamp(1, toTimestamp(now));
                    update.setTimestamp(2, toTimestamp(now));
                    update.setInt(3, complete ? 1 : 0);
                    update.setString(4, watchId);
                    update.setString(5, principal);
                    update.setString(6, leaseToken);
                    if (update.executeUpdate() != 1) {
                        throw new SessionLeaseException();
                    }
                }
                insertRun(connection, watchId, run);
                if (alert) {
                    insertAlert(connection, watch, changes, now);
                }
                connection.commit();
                return run;
            } catch (final SQLException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    public void failSessionCheck(final String watchId, final String principal, final String leaseToken,
            final String message, final Instant now) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                findLeasedSessionWatch(connection, watchId, principal, leaseToken, now);
                final WatchRun run = WatchRun.failed(now, now, truncate(message));
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE IS_PS.Watch SET last_run_at = ?, last_error = ?, modified_date = SYSUTCDATETIME(), "
                                + "session_lease_token = NULL, session_lease_expires = NULL "
                                + "WHERE id = ? AND owner_principal = ? AND session_lease_token = ?")) {
                    update.setTimestamp(1, toTimestamp(now));
                    update.setString(2, truncate(message));
                    update.setString(3, watchId);
                    update.setString(4, principal);
                    update.setString(5, leaseToken);
                    if (update.executeUpdate() != 1) {
                        throw new SessionLeaseException();
                    }
                }
                insertRun(connection, watchId, run);
                connection.commit();
            } catch (final SQLException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    public AlertDelivery claimAlertDelivery(final Instant now) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                final AlertDelivery delivery;
                try (PreparedStatement select = connection.prepareStatement(
                        "SELECT TOP (1) id, owner_user_id, title, message FROM IS_PS.Watch_Alert_Outbox "
                                + "WITH (UPDLOCK, READPAST, ROWLOCK) WHERE "
                                + "(status = 'PENDING' AND next_attempt_at <= ?) "
                                + "OR (status = 'SENDING' AND lease_expires <= ?) ORDER BY created_at")) {
                    select.setTimestamp(1, toTimestamp(now));
                    select.setTimestamp(2, toTimestamp(now));
                    try (ResultSet rs = select.executeQuery()) {
                        if (!rs.next()) {
                            connection.commit();
                            return null;
                        }
                        delivery = new AlertDelivery(rs.getString("id"), rs.getString("owner_user_id"),
                                rs.getString("title"), rs.getString("message"));
                    }
                }
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE IS_PS.Watch_Alert_Outbox SET status = 'SENDING', lease_expires = ? WHERE id = ?")) {
                    update.setTimestamp(1, toTimestamp(now.plusSeconds(300)));
                    update.setString(2, delivery.id());
                    update.executeUpdate();
                }
                connection.commit();
                return delivery;
            } catch (final SQLException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    public void markAlertSent(final String id) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement update = connection.prepareStatement(
                        "UPDATE IS_PS.Watch_Alert_Outbox SET status = 'SENT', lease_expires = NULL, "
                                + "last_error = NULL WHERE id = ? AND status = 'SENDING'")) {
            update.setString(1, id);
            update.executeUpdate();
        }
    }

    public void markAlertFailed(final String id, final String message, final Instant now) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement update = connection.prepareStatement(
                        "UPDATE IS_PS.Watch_Alert_Outbox SET status = 'PENDING', attempts = attempts + 1, "
                                + "next_attempt_at = ?, lease_expires = NULL, last_error = ? "
                                + "WHERE id = ? AND status = 'SENDING'")) {
            update.setTimestamp(1, toTimestamp(now.plusSeconds(60)));
            update.setString(2, truncate(message));
            update.setString(3, id);
            update.executeUpdate();
        }
    }

    public Optional<AlertDeliveryStatus> latestAlertDelivery(final String watchId) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement select = connection.prepareStatement(
                        "SELECT TOP (1) status, last_error FROM IS_PS.Watch_Alert_Outbox "
                                + "WHERE watch_id = ? ORDER BY created_at DESC, id DESC")) {
            select.setString(1, watchId);
            try (ResultSet rs = select.executeQuery()) {
                return rs.next()
                        ? Optional.of(new AlertDeliveryStatus(rs.getString("status"), rs.getString("last_error")))
                        : Optional.empty();
            }
        }
    }

    public Map<String, String> loadBaseline(final String watchId) throws SQLException {
        final Map<String, String> baseline = new HashMap<>();
        try (Connection connection = dataSource.getConnection();
                PreparedStatement select = connection.prepareStatement(
                        "SELECT record_id, content_hash FROM IS_PS.Watch_Baseline WHERE watch_id = ?")) {
            select.setString(1, watchId);
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    baseline.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        return baseline;
    }

    /**
     * Replaces the baseline, records a successful run and adds it to the run history, in one transaction.
     */
    public void recordSuccess(final String watchId, final Map<String, String> fingerprints, final boolean complete,
            final WatchRun run) throws SQLException {
        for (final String recordId : fingerprints.keySet()) {
            if (recordId.length() > MAX_RECORD_ID_LENGTH) {
                throw new IllegalArgumentException("A record ID is longer than " + MAX_RECORD_ID_LENGTH
                        + " characters and cannot be stored in the baseline.");
            }
        }
        inTransaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM IS_PS.Watch_Baseline WHERE watch_id = ?")) {
                delete.setString(1, watchId);
                delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO IS_PS.Watch_Baseline (watch_id, record_id, content_hash) VALUES (?, ?, ?)")) {
                int pending = 0;
                for (final Map.Entry<String, String> entry : fingerprints.entrySet()) {
                    insert.setString(1, watchId);
                    insert.setString(2, entry.getKey());
                    insert.setString(3, entry.getValue());
                    insert.addBatch();
                    if (++pending == BATCH_SIZE) {
                        insert.executeBatch();
                        pending = 0;
                    }
                }
                if (pending > 0) {
                    insert.executeBatch();
                }
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE IS_PS.Watch SET last_run_at = ?, last_success_at = ?, last_error = NULL, "
                            + "modified_date = SYSUTCDATETIME(), "
                            + "status = CASE WHEN ? = 1 AND status = 'ACTIVE' "
                            + "AND schedule_type = 'INTERVAL' AND stop_rule = 'UNTIL_CHANGE' "
                            + "THEN 'COMPLETE' ELSE status END WHERE id = ?")) {
                update.setTimestamp(1, toTimestamp(run.finishedAt()));
                update.setTimestamp(2, toTimestamp(run.startedAt()));
                update.setInt(3, complete ? 1 : 0);
                update.setString(4, watchId);
                update.executeUpdate();
            }
            insertRun(connection, watchId, run);
        });
    }

    public void recordFailure(final String watchId, final WatchRun run) throws SQLException {
        inTransaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE IS_PS.Watch SET last_run_at = ?, last_error = ?, modified_date = SYSUTCDATETIME() "
                            + "WHERE id = ?")) {
                update.setTimestamp(1, toTimestamp(run.finishedAt()));
                update.setString(2, truncate(run.error()));
                update.setString(3, watchId);
                update.executeUpdate();
            }
            insertRun(connection, watchId, run);
        });
    }

    public void markExpired(final String watchId, final Instant now) throws SQLException {
        inTransaction(connection -> {
            setStatus(connection, watchId, Watch.Status.COMPLETE);
            insertRun(connection, watchId, WatchRun.expired(now));
        });
    }

    public Optional<UserInfo> findUser(final String principal) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement select = connection.prepareStatement(
                        "SELECT user_id, display_name FROM IS_Core.Users WHERE user_name = ? AND is_deleted = 'N'")) {
            select.setString(1, principal);
            try (ResultSet rs = select.executeQuery()) {
                return rs.next() ? Optional.of(new UserInfo(rs.getString(1), rs.getString(2))) : Optional.empty();
            }
        }
    }

    public List<WatchSummary> listForOwner(final String principal) throws SQLException {
        final List<WatchSummary> result = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
                PreparedStatement select = connection.prepareStatement("SELECT " + WATCH_COLUMNS
                        + ", r.started_at AS r_started_at, r.finished_at AS r_finished_at, r.outcome AS r_outcome, "
                        + "r.record_count AS r_record_count, r.new_count AS r_new_count, "
                        + "r.changed_count AS r_changed_count, r.removed_count AS r_removed_count, r.error AS r_error, "
                        + "unread.unseen_alert_count "
                        + "FROM IS_PS.Watch w OUTER APPLY (SELECT TOP 1 * FROM IS_PS.Watch_Run x "
                        + "WHERE x.watch_id = w.id ORDER BY x.started_at DESC, x.id DESC) r "
                        + "OUTER APPLY (SELECT COUNT_BIG(*) AS unseen_alert_count FROM IS_PS.Watch_Run x "
                        + "WHERE x.watch_id = w.id AND x.outcome = 'CHANGES_ALERTED' AND x.alert_seen_at IS NULL) "
                        + "unread "
                        + "WHERE w.owner_principal = ? ORDER BY w.created_date DESC")) {
            select.setString(1, principal);
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    final WatchRun lastRun = rs.getString("r_outcome") == null ? null : toRun(rs, "r_");
                    result.add(new WatchSummary(toWatch(rs), lastRun, rs.getLong("unseen_alert_count")));
                }
            }
        }
        return result;
    }

    public long unseenAlertCount(final String principal) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement select = connection.prepareStatement(
                        "SELECT COUNT_BIG(*) FROM IS_PS.Watch_Run r "
                                + "JOIN IS_PS.Watch w ON w.id = r.watch_id "
                                + "WHERE w.owner_principal = ? AND r.outcome = 'CHANGES_ALERTED' "
                                + "AND r.alert_seen_at IS NULL")) {
            select.setString(1, principal);
            try (ResultSet rs = select.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    public int markAlertsSeen(final String watchId, final String principal, final Instant seenAt)
            throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement update = connection.prepareStatement(
                        "UPDATE r SET alert_seen_at = ? FROM IS_PS.Watch_Run r "
                                + "WHERE r.watch_id = ? AND r.outcome = 'CHANGES_ALERTED' "
                                + "AND r.alert_seen_at IS NULL AND EXISTS (SELECT 1 FROM IS_PS.Watch w "
                                + "WHERE w.id = r.watch_id AND w.owner_principal = ?)")) {
            update.setTimestamp(1, toTimestamp(seenAt));
            update.setString(2, watchId);
            update.setString(3, principal);
            return update.executeUpdate();
        }
    }

    public Optional<Watch> findForOwner(final String watchId, final String principal) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement select = connection.prepareStatement("SELECT " + WATCH_COLUMNS
                        + " FROM IS_PS.Watch w WHERE w.id = ? AND w.owner_principal = ?")) {
            select.setString(1, watchId);
            select.setString(2, principal);
            try (ResultSet rs = select.executeQuery()) {
                return rs.next() ? Optional.of(toWatch(rs)) : Optional.empty();
            }
        }
    }

    public List<WatchRun> recentRuns(final String watchId, final int limit) throws SQLException {
        final List<WatchRun> runs = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
                PreparedStatement select = connection.prepareStatement("SELECT TOP (?) " + RUN_COLUMNS
                        + " FROM IS_PS.Watch_Run WHERE watch_id = ? ORDER BY started_at DESC, id DESC")) {
            select.setInt(1, limit);
            select.setString(2, watchId);
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    runs.add(toRun(rs, ""));
                }
            }
        }
        return runs;
    }

    public void insert(final Watch watch) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement insert = connection.prepareStatement("INSERT INTO IS_PS.Watch (id, name, "
                        + "owner_user_id, owner_principal, owner_display_name, connector_id, connector_name, "
                        + "execution_mode, service_id, service_name, query_payload, gateway_payload, query_summary, seed_records, "
                        + "schedule_type, schedule_minutes, summary_time, time_zone, count_new, count_changed, "
                        + "count_removed, change_type, stop_rule, status, expires_at, next_run_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            int i = 1;
            insert.setString(i++, watch.id());
            insert.setString(i++, watch.name());
            insert.setString(i++, watch.ownerUserId());
            insert.setString(i++, watch.ownerPrincipal());
            insert.setString(i++, watch.ownerDisplayName());
            insert.setString(i++, watch.connectorId());
            insert.setString(i++, watch.connectorName());
            insert.setString(i++, watch.executionMode().name());
            insert.setString(i++, watch.serviceId());
            insert.setString(i++, watch.serviceName());
            insert.setString(i++, watch.queryPayload());
            insert.setString(i++, watch.gatewayPayload());
            insert.setString(i++, watch.querySummary());
            insert.setString(i++, watch.seedRecords());
            insert.setString(i++, watch.scheduleType().name());
            insert.setInt(i++, watch.scheduleMinutes());
            insert.setString(i++, watch.summaryTime());
            insert.setString(i++, watch.timeZone());
            insert.setBoolean(i++, watch.countNew());
            insert.setBoolean(i++, watch.countChanged());
            insert.setBoolean(i++, watch.countRemoved());
            // Kept for the v1 column; the count_* flags are what the task uses.
            insert.setString(i++, watch.countChanged() ? "NEW_AND_CHANGED" : "NEW_ONLY");
            insert.setString(i++, watch.stopRule().name());
            insert.setString(i++, watch.status().name());
            setNullableTimestamp(insert, i++, watch.expiresAt());
            setNullableTimestamp(insert, i, watch.nextRunAt());
            insert.executeUpdate();
        }
    }

    /**
     * Saves editable settings for a watch that the principal owns.
     *
     * @return false if the principal owns no watch with that ID
     */
    public boolean update(final String watchId, final String principal, final Watch watch) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement update = connection.prepareStatement("UPDATE IS_PS.Watch SET "
                        + "name = ?, schedule_type = ?, schedule_minutes = ?, summary_time = ?, time_zone = ?, "
                        + "count_new = ?, count_changed = ?, count_removed = ?, stop_rule = ?, status = ?, "
                        + "expires_at = ?, next_run_at = ?, modified_date = SYSUTCDATETIME() "
                        + "WHERE id = ? AND owner_principal = ?")) {
            update.setString(1, watch.name());
            update.setString(2, watch.scheduleType().name());
            update.setInt(3, watch.scheduleMinutes());
            update.setString(4, watch.summaryTime());
            update.setString(5, watch.timeZone());
            update.setBoolean(6, watch.countNew());
            update.setBoolean(7, watch.countChanged());
            update.setBoolean(8, watch.countRemoved());
            update.setString(9, watch.stopRule().name());
            update.setString(10, watch.status().name());
            setNullableTimestamp(update, 11, watch.expiresAt());
            setNullableTimestamp(update, 12, watch.nextRunAt());
            update.setString(13, watchId);
            update.setString(14, principal);
            return update.executeUpdate() == 1;
        }
    }

    public boolean delete(final String watchId, final String principal) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM IS_PS.Watch WHERE id = ? AND owner_principal = ?")) {
            delete.setString(1, watchId);
            delete.setString(2, principal);
            return delete.executeUpdate() == 1;
        }
    }

    @FunctionalInterface
    private interface SqlWork {
        void run(Connection connection) throws SQLException;
    }

    private void inTransaction(final SqlWork work) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            final boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                work.run(connection);
                connection.commit();
            } catch (final SQLException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        }
    }

    private static void setStatus(final Connection connection, final String watchId, final Watch.Status status)
            throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE IS_PS.Watch SET status = ?, modified_date = SYSUTCDATETIME() WHERE id = ?")) {
            update.setString(1, status.name());
            update.setString(2, watchId);
            update.executeUpdate();
        }
    }

    private Watch findLeasedSessionWatch(final Connection connection, final String watchId, final String principal,
            final String leaseToken, final Instant now) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement("SELECT " + WATCH_COLUMNS
                + " FROM IS_PS.Watch w WITH (UPDLOCK, ROWLOCK) WHERE w.id = ? AND w.owner_principal = ? "
                + "AND w.execution_mode = 'SESSION' AND w.status = 'ACTIVE' AND w.session_lease_token = ? "
                + "AND w.session_lease_expires > ?")) {
            select.setString(1, watchId);
            select.setString(2, principal);
            select.setString(3, leaseToken);
            select.setTimestamp(4, toTimestamp(now));
            try (ResultSet rs = select.executeQuery()) {
                if (!rs.next()) {
                    throw new SessionLeaseException();
                }
                return toWatch(rs);
            }
        }
    }

    private Map<String, String> loadBaseline(final Connection connection, final String watchId) throws SQLException {
        final Map<String, String> baseline = new HashMap<>();
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT record_id, content_hash FROM IS_PS.Watch_Baseline WHERE watch_id = ?")) {
            select.setString(1, watchId);
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    baseline.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        return baseline;
    }

    private static void replaceBaseline(final Connection connection, final String watchId,
            final Map<String, String> fingerprints) throws SQLException {
        try (PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM IS_PS.Watch_Baseline WHERE watch_id = ?")) {
            delete.setString(1, watchId);
            delete.executeUpdate();
        }
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO IS_PS.Watch_Baseline (watch_id, record_id, content_hash) VALUES (?, ?, ?)")) {
            int pending = 0;
            for (final Map.Entry<String, String> entry : fingerprints.entrySet()) {
                insert.setString(1, watchId);
                insert.setString(2, entry.getKey());
                insert.setString(3, entry.getValue());
                insert.addBatch();
                if (++pending == BATCH_SIZE) {
                    insert.executeBatch();
                    pending = 0;
                }
            }
            if (pending > 0) {
                insert.executeBatch();
            }
        }
    }

    private static void validateFingerprints(final Map<String, String> fingerprints) {
        for (final Map.Entry<String, String> entry : fingerprints.entrySet()) {
            if (entry.getKey().isEmpty() || entry.getKey().length() > MAX_RECORD_ID_LENGTH) {
                throw new IllegalArgumentException("A record ID is empty or longer than "
                        + MAX_RECORD_ID_LENGTH + " characters.");
            }
            if (entry.getValue() == null || !entry.getValue().matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("A record fingerprint is invalid.");
            }
        }
    }

    private static void insertAlert(final Connection connection, final Watch watch, final WatchChanges changes,
            final Instant now) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO IS_PS.Watch_Alert_Outbox (id, watch_id, owner_user_id, title, message, "
                        + "next_attempt_at, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            insert.setString(1, UUID.randomUUID().toString());
            insert.setString(2, watch.id());
            insert.setString(3, watch.ownerUserId());
            insert.setString(4, WatchAlertText.title(watch, changes));
            insert.setString(5, WatchAlertText.message(watch, now));
            insert.setTimestamp(6, toTimestamp(now));
            insert.setTimestamp(7, toTimestamp(now));
            insert.executeUpdate();
        }
    }

    private static void insertRun(final Connection connection, final String watchId, final WatchRun run)
            throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO IS_PS.Watch_Run (watch_id, "
                + RUN_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            insert.setString(1, watchId);
            insert.setTimestamp(2, toTimestamp(run.startedAt()));
            insert.setTimestamp(3, toTimestamp(run.finishedAt()));
            insert.setString(4, run.outcome().name());
            setNullableInt(insert, 5, run.recordCount());
            setNullableInt(insert, 6, run.newCount());
            setNullableInt(insert, 7, run.changedCount());
            setNullableInt(insert, 8, run.removedCount());
            insert.setString(9, truncate(run.error()));
            insert.executeUpdate();
        }
    }

    private static Watch toWatch(final ResultSet rs) throws SQLException {
        return new Watch(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("owner_user_id"),
                rs.getString("owner_principal"),
                rs.getString("owner_display_name"),
                rs.getString("connector_id"),
                Watch.ExecutionMode.valueOf(rs.getString("execution_mode")),
                rs.getString("connector_name"),
                rs.getString("service_id"),
                rs.getString("service_name"),
                rs.getString("query_payload"),
                rs.getString("gateway_payload"),
                rs.getString("query_summary"),
                rs.getString("seed_records"),
                Watch.ScheduleType.valueOf(rs.getString("schedule_type")),
                rs.getInt("schedule_minutes"),
                rs.getString("summary_time"),
                rs.getString("time_zone"),
                rs.getBoolean("count_new"),
                rs.getBoolean("count_changed"),
                rs.getBoolean("count_removed"),
                Watch.StopRule.valueOf(rs.getString("stop_rule")),
                Watch.Status.valueOf(rs.getString("status")),
                toInstant(rs.getTimestamp("expires_at")),
                toInstant(rs.getTimestamp("next_run_at")),
                toInstant(rs.getTimestamp("last_run_at")),
                toInstant(rs.getTimestamp("last_success_at")),
                rs.getString("last_error"),
                toInstant(rs.getTimestamp("created_date")));
    }

    private static WatchRun toRun(final ResultSet rs, final String prefix) throws SQLException {
        return new WatchRun(
                toInstant(rs.getTimestamp(prefix + "started_at")),
                toInstant(rs.getTimestamp(prefix + "finished_at")),
                WatchRun.Outcome.valueOf(rs.getString(prefix + "outcome")),
                nullableInt(rs, prefix + "record_count"),
                nullableInt(rs, prefix + "new_count"),
                nullableInt(rs, prefix + "changed_count"),
                nullableInt(rs, prefix + "removed_count"),
                rs.getString(prefix + "error"));
    }

    private static Integer nullableInt(final ResultSet rs, final String column) throws SQLException {
        final int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static void setNullableInt(final PreparedStatement statement, final int index, final Integer value)
            throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setInt(index, value);
        }
    }

    private static void setNullableTimestamp(final PreparedStatement statement, final int index, final Instant value)
            throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.TIMESTAMP);
        } else {
            statement.setTimestamp(index, toTimestamp(value));
        }
    }

    // DATETIME2 has no zone. Values are UTC, so convert through LocalDateTime rather than the JVM's default zone.
    private static Timestamp toTimestamp(final Instant instant) {
        return Timestamp.valueOf(LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
    }

    private static Instant toInstant(final Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }

    private static String truncate(final String message) {
        if (message == null) {
            return null;
        }
        return message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) : message;
    }
}
