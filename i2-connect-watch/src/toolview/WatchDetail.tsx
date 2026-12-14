import { useCallback, useEffect, useRef, useState } from 'react';

import { gateway, watchApi } from './api';
import { useToolViewApi } from './App';
import {
  describeChanges,
  describeCounts,
  describeExecutionMode,
  describeOutcome,
  describeSchedule,
  formatDate,
  formatDateTime,
  plural,
  statusBadge,
} from './format';
import type { Watch } from './types';

interface Props {
  id: string;
  selectionVersion: number;
  onChanged: () => void;
  onEdit: (watch: Watch) => void;
  onDeleted: () => void;
}

export function WatchDetail({ id, selectionVersion, onChanged, onEdit, onDeleted }: Props) {
  const api = useToolViewApi();
  const [watch, setWatch] = useState<Watch>();
  const [error, setError] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [opening, setOpening] = useState(false);
  const [notice, setNotice] = useState<string>();
  const [confirmDelete, setConfirmDelete] = useState(false);
  const loadVersion = useRef(0);

  const load = useCallback(
    async (markSeen: boolean) => {
      const version = ++loadVersion.current;
      try {
        if (markSeen) {
          await watchApi.markAlertsSeen(id);
          if (version === loadVersion.current) {
            onChanged();
          }
        }
        const current = await watchApi.get(id);
        if (version === loadVersion.current) {
          setWatch(current);
          setError(undefined);
        }
      } catch (e) {
        if (version === loadVersion.current) {
          setError((e as Error).message);
        }
      }
    },
    [id, onChanged]
  );

  useEffect(() => {
    void load(true);
    return () => {
      loadVersion.current++;
    };
  }, [load, selectionVersion]);

  useEffect(() => {
    if (busy) {
      return;
    }
    let polling = false;
    const timer = window.setInterval(() => {
      if (!polling) {
        polling = true;
        void load(false).finally(() => {
          polling = false;
        });
      }
    }, 15_000);
    return () => window.clearInterval(timer);
  }, [busy, load]);

  if (!watch) {
    return <div className="tv-message">{error ?? 'Loading…'}</div>;
  }

  async function act(action: () => Promise<unknown>) {
    loadVersion.current++;
    setBusy(true);
    setNotice(undefined);
    try {
      await action();
      setError(undefined);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      loadVersion.current++;
      setBusy(false);
    }
  }

  async function openResults(current: Watch) {
    setOpening(true);
    setNotice(undefined);
    setError(undefined);
    try {
      const groupId = await gateway.openResults(
        current.connectorId,
        current.serviceId,
        current.gatewayPayload
      );
      await api.runTrackedMutations((_app, mutations) => {
        mutations.addRecordGroup(groupId, 'setSelectionToRecords');
        return { type: 'commit', actionDisplayName: `Add results of ${current.name}` };
      });
      setNotice('The current results are on the chart and selected.');
    } catch (e) {
      setError(`The results could not be opened: ${(e as Error).message}`);
    } finally {
      setOpening(false);
    }
  }

  const badge = statusBadge(watch);
  const lastChange = watch.runs?.find(
    (r) => r.outcome === 'CHANGES_ALERTED' || r.outcome === 'CHANGES_NOT_ALERTED'
  );
  const startingPoint = watch.runs
    ?.slice()
    .reverse()
    .find((r) => r.outcome === 'BASELINE');

  return (
    <section className="tv-detail">
      <header className="tv-detail-header">
        <h1>{watch.name}</h1>
        <span className={`tv-badge ${badge.tone}`}>{badge.label}</span>
      </header>

      <div className="tv-banner">
        <span>{bannerText(watch, lastChange)}</span>
        <span className="tv-banner-actions">
          <button
            type="button"
            className="tv-primary"
            disabled={opening}
            onClick={() => void openResults(watch)}
          >
            {opening ? 'Opening…' : 'Open results'}
          </button>
        </span>
      </div>
      <p className="tv-hint">
        Open results runs the query again as you through i2 Connect and adds the current results to
        the chart, so the records are audited like any other search.
      </p>
      {notice && <p className="tv-notice">{notice}</p>}
      {error && <p className="tv-error">{error}</p>}
      {watch.lastError && watch.lastRun?.outcome === 'FAILED' && (
        <p className="tv-error">The last run failed: {watch.lastError}</p>
      )}
      {watch.executionMode === 'SESSION' && watch.alertDeliveryStatus === 'PENDING' && (
        <p className={watch.alertDeliveryError ? 'tv-error' : 'tv-hint'}>
          {watch.alertDeliveryError
            ? `Alert delivery failed and will be retried: ${watch.alertDeliveryError}`
            : 'The latest alert is queued for delivery.'}
        </p>
      )}
      {watch.executionMode === 'SESSION' && watch.alertDeliveryStatus === 'SENDING' && (
        <p className="tv-hint">The latest alert is being delivered or will be retried.</p>
      )}
      {watch.executionMode === 'SESSION' && watch.alertDeliveryStatus === 'SENT' && (
        <p className="tv-hint">The latest alert was delivered.</p>
      )}

      <h3>Watch settings</h3>
      <dl className="tv-settings">
        <div>
          <dt>Connector</dt>
          <dd>{watch.connectorName}</dd>
        </div>
        <div>
          <dt>Service</dt>
          <dd>{watch.serviceName}</dd>
        </div>
        <div>
          <dt>Seeds</dt>
          <dd>
            {watch.seedRecords?.length ? watch.seedRecords.map((s) => s.label).join(', ') : 'None'}
          </dd>
        </div>
        <div className="tv-wide">
          <dt>Parameters</dt>
          <dd>{watch.querySummary || '–'}</dd>
        </div>
        <div>
          <dt>Monitoring</dt>
          <dd>{describeExecutionMode(watch)}</dd>
        </div>
        <div>
          <dt>Mode</dt>
          <dd>{capitalize(describeSchedule(watch))}</dd>
        </div>
        <div>
          <dt>Counts as a change</dt>
          <dd>{describeCounts(watch)}</dd>
        </div>
        <div>
          <dt>Stops</dt>
          <dd>{describeStop(watch)}</dd>
        </div>
        <div>
          <dt>Runs as</dt>
          <dd>
            {watch.executionMode === 'SESSION'
              ? 'You, through your signed-in web session'
              : `${watch.ownerPrincipal}, by impersonation`}
          </dd>
        </div>
        {watch.executionMode === 'SESSION' && (
          <div className="tv-wide">
            <dt>Availability</dt>
            <dd>
              Requires the web client to remain open with a signed-in session and a dedicated empty
              chart. Checks pause while the chart has records, or while the browser is closed,
              suspended, offline, or the session has expired.
            </dd>
          </div>
        )}
        <div>
          <dt>Starting point</dt>
          <dd>
            {startingPoint
              ? `${plural(startingPoint.recordCount ?? 0, 'result')} at ${formatDateTime(
                  startingPoint.startedAt
                )}`
              : '–'}
          </dd>
        </div>
        <div>
          <dt>Next run</dt>
          <dd>{watch.status === 'ACTIVE' ? formatDateTime(watch.nextRunAt) : '–'}</dd>
        </div>
      </dl>

      <div className="tv-actions">
        <button type="button" disabled={busy} onClick={() => onEdit(watch)}>
          Edit
        </button>
        {watch.status === 'ACTIVE' ? (
          <button
            type="button"
            disabled={busy}
            onClick={() =>
              void act(async () => {
                setWatch({ ...(await watchApi.update(watch.id, { status: 'PAUSED' })) });
                onChanged();
              })
            }
          >
            Pause
          </button>
        ) : (
          <button
            type="button"
            disabled={busy}
            onClick={() =>
              void act(async () => {
                setWatch({ ...(await watchApi.update(watch.id, { status: 'ACTIVE' })) });
                onChanged();
              })
            }
          >
            Resume
          </button>
        )}
        {confirmDelete ? (
          <>
            <span>Delete this watch and its history?</span>
            <button
              type="button"
              className="tv-danger"
              disabled={busy}
              onClick={() =>
                void act(async () => {
                  await watchApi.remove(watch.id);
                  onDeleted();
                })
              }
            >
              Delete
            </button>
            <button type="button" onClick={() => setConfirmDelete(false)}>
              Keep
            </button>
          </>
        ) : (
          <button type="button" disabled={busy} onClick={() => setConfirmDelete(true)}>
            Delete…
          </button>
        )}
        <button type="button" className="tv-link" disabled={busy} onClick={() => void load(true)}>
          Refresh
        </button>
      </div>

      <h3>Run history</h3>
      {watch.runs?.length ? (
        <table className="tv-table">
          <thead>
            <tr>
              <th>Run</th>
              <th>Outcome</th>
              <th className="tv-num">New</th>
              <th className="tv-num">Edited</th>
              <th className="tv-num">Removed</th>
            </tr>
          </thead>
          <tbody>
            {watch.runs.map((run, i) => (
              <tr key={`${run.startedAt}-${i}`}>
                <td>{formatDateTime(run.startedAt)}</td>
                <td>{describeOutcome(run, watch.executionMode)}</td>
                <td className="tv-num">{run.newCount ?? '–'}</td>
                <td className="tv-num">{run.changedCount ?? '–'}</td>
                <td className="tv-num">{run.removedCount ?? '–'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : (
        <p className="tv-hint">No runs yet.</p>
      )}
    </section>
  );
}

function bannerText(watch: Watch, lastChange: Watch['lastRun'] | undefined): string {
  const stopped =
    watch.status === 'COMPLETE'
      ? watch.lastRun?.outcome === 'EXPIRED'
        ? ' The watch has stopped because it reached its end date.'
        : ' The watch has stopped because it alerts once.'
      : watch.status === 'PAUSED'
      ? ' The watch is paused.'
      : '';
  if (!lastChange) {
    return `No changes since the starting point.${stopped}`;
  }
  const since = watch.runs?.find(
    (r) => r.startedAt < lastChange.startedAt && r.outcome !== 'FAILED'
  );
  const sinceText = since ? ` since ${formatDateTime(since.startedAt)}` : '';
  return `${capitalize(describeChanges(lastChange))}${sinceText}.${stopped}`;
}

function describeStop(watch: Watch): string {
  const once = watch.scheduleType === 'INTERVAL' && watch.stopRule === 'UNTIL_CHANGE';
  if (watch.expiresAt) {
    return `${formatDate(watch.expiresAt)}${once ? ', or after the first alert' : ''}`;
  }
  return once ? 'After the first alert' : 'When you delete or pause it';
}

function capitalize(text: string) {
  return text.charAt(0).toUpperCase() + text.slice(1);
}
