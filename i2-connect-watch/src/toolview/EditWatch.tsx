import { useState } from 'react';

import { watchApi } from './api';
import { formatDateTime, plural, userTimeZone } from './format';
import type { Watch, WatchConfig, WatchUpdateRequest } from './types';

interface Props {
  watch: Watch;
  config: WatchConfig;
  onCancel: () => void;
  onSaved: (watch: Watch) => void;
}

type Mode = 'once' | 'every' | 'daily';

const MAX_INTERVAL_MINUTES = 7 * 24 * 60;
const MAX_STOP_AFTER_DAYS = 3650;

export function EditWatch({ watch, config, onCancel, onSaved }: Props) {
  const [name, setName] = useState(watch.name);
  const [mode, setMode] = useState<Mode>(
    watch.scheduleType === 'DAILY' ? 'daily' : watch.stopRule === 'UNTIL_CHANGE' ? 'once' : 'every'
  );
  const [intervalMinutes, setIntervalMinutes] = useState(String(watch.scheduleMinutes));
  const [summaryTime, setSummaryTime] = useState(watch.summaryTime ?? '08:00');
  const [countNew, setCountNew] = useState(watch.countNew);
  const [countChanged, setCountChanged] = useState(watch.countChanged);
  const [countRemoved, setCountRemoved] = useState(watch.countRemoved);
  const [expiresAt, setExpiresAt] = useState(toLocalDateTime(watch.expiresAt));
  const [expiryTouched, setExpiryTouched] = useState(false);
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<string>();

  const interval = Number(intervalMinutes);
  const expiryTime = expiresAt ? new Date(expiresAt).getTime() : undefined;
  const problem = !name.trim()
    ? 'Enter a watch name.'
    : mode !== 'daily' &&
      (!Number.isInteger(interval) ||
        interval < config.minIntervalMinutes ||
        interval > MAX_INTERVAL_MINUTES)
    ? `Check every must be between ${config.minIntervalMinutes} and ${MAX_INTERVAL_MINUTES} minutes.`
    : mode === 'daily' && !isTimeOfDay(summaryTime)
    ? 'Choose a valid summary time.'
    : !countNew && !countChanged && !countRemoved
    ? 'Choose at least one kind of change.'
    : expiryTouched &&
      expiresAt &&
      (expiryTime === undefined ||
        !Number.isFinite(expiryTime) ||
        expiryTime <= Date.now() ||
        expiryTime > Date.now() + MAX_STOP_AFTER_DAYS * 24 * 60 * 60 * 1000)
    ? `The end date must be in the future and within ${MAX_STOP_AFTER_DAYS} days.`
    : undefined;

  async function save() {
    if (problem) {
      return;
    }
    setSaving(true);
    setSaveError(undefined);
    const request: WatchUpdateRequest = {
      name: name.trim(),
      scheduleType: mode === 'daily' ? 'DAILY' : 'INTERVAL',
      scheduleMinutes: mode === 'daily' ? undefined : interval,
      summaryTime: mode === 'daily' ? summaryTime : undefined,
      timeZone: watch.timeZone ?? userTimeZone,
      countNew,
      countChanged,
      countRemoved,
      stopRule: mode === 'once' ? 'UNTIL_CHANGE' : 'CONTINUOUS',
      ...(expiryTouched ? { expiresAt: expiresAt ? new Date(expiresAt).toISOString() : null } : {}),
    };
    try {
      onSaved(await watchApi.update(watch.id, request));
    } catch (e) {
      setSaveError((e as Error).message);
      setSaving(false);
    }
  }

  return (
    <section className="tv-new">
      <header className="tv-detail-header">
        <h1>Edit watch</h1>
        <span className="tv-header-actions">
          <button type="button" className="tv-link" onClick={onCancel} disabled={saving}>
            Cancel
          </button>
          <button
            type="button"
            className="tv-primary"
            onClick={() => void save()}
            disabled={saving || !!problem}
            title={problem}
          >
            {saving ? 'Saving…' : 'Save changes'}
          </button>
        </span>
      </header>
      {saveError && <p className="tv-error">{saveError}</p>}

      <div className="tv-columns">
        <div className="tv-panel">
          <h2>Saved query</h2>
          <dl className="tv-settings">
            <div>
              <dt>Connector</dt>
              <dd>{watch.connectorName}</dd>
            </div>
            <div>
              <dt>Service</dt>
              <dd>{watch.serviceName}</dd>
            </div>
            <div className="tv-wide">
              <dt>Parameters</dt>
              <dd>{watch.querySummary || '–'}</dd>
            </div>
            <div className="tv-wide">
              <dt>Seeds</dt>
              <dd>
                {watch.seedRecords?.length
                  ? watch.seedRecords.map((seed) => seed.label).join(', ')
                  : 'None'}
              </dd>
            </div>
          </dl>
          <p className="tv-hint">
            The saved connector, service, query, and seeds cannot be changed here.
          </p>
        </div>

        <div className="tv-side">
          <div className="tv-panel">
            <h2>Watch settings</h2>
            <div className="tv-field">
              <label htmlFor="edit-watch-name">Watch name</label>
              <input
                id="edit-watch-name"
                maxLength={255}
                value={name}
                onChange={(e) => setName(e.target.value)}
              />
            </div>

            <fieldset>
              <legend>Mode</legend>
              <label className="tv-radio">
                <input type="radio" checked={mode === 'once'} onChange={() => setMode('once')} />
                Alert me once when the results change, then stop
              </label>
              <label className="tv-radio">
                <input type="radio" checked={mode === 'every'} onChange={() => setMode('every')} />
                Alert me each time the results change
              </label>
              {mode !== 'daily' && (
                <div className="tv-field tv-indent">
                  <label htmlFor="edit-watch-interval">Check every (minutes)</label>
                  <input
                    id="edit-watch-interval"
                    type="number"
                    min={config.minIntervalMinutes}
                    max={MAX_INTERVAL_MINUTES}
                    value={intervalMinutes}
                    onChange={(e) => setIntervalMinutes(e.target.value)}
                  />
                  <span className="tv-hint">
                    Minimum: {plural(config.minIntervalMinutes, 'minute')}
                  </span>
                </div>
              )}
              <label className="tv-radio">
                <input type="radio" checked={mode === 'daily'} onChange={() => setMode('daily')} />
                Send me a daily summary of changes
              </label>
              {mode === 'daily' && (
                <div className="tv-field tv-indent">
                  <label htmlFor="edit-watch-summary-time">Summary time</label>
                  <input
                    id="edit-watch-summary-time"
                    type="time"
                    value={summaryTime}
                    onChange={(e) => setSummaryTime(e.target.value)}
                  />
                  <span className="tv-hint">Watch time zone: {watch.timeZone ?? userTimeZone}</span>
                </div>
              )}
            </fieldset>

            <fieldset>
              <legend>Counts as a change</legend>
              <label className="tv-check">
                <input
                  type="checkbox"
                  checked={countNew}
                  onChange={(e) => setCountNew(e.target.checked)}
                />
                New records
              </label>
              <label className="tv-check">
                <input
                  type="checkbox"
                  checked={countChanged}
                  onChange={(e) => setCountChanged(e.target.checked)}
                />
                Edited records
              </label>
              <label className="tv-check">
                <input
                  type="checkbox"
                  checked={countRemoved}
                  onChange={(e) => setCountRemoved(e.target.checked)}
                />
                Removed records
              </label>
            </fieldset>

            <div className="tv-field">
              <label htmlFor="edit-watch-expires">Stop after (local date and time)</label>
              <input
                id="edit-watch-expires"
                type="datetime-local"
                value={expiresAt}
                onChange={(e) => {
                  setExpiresAt(e.target.value);
                  setExpiryTouched(true);
                }}
              />
              <span className="tv-hint">
                Leave empty for no end date. Time zone: {userTimeZone}
                {watch.expiresAt && !expiryTouched
                  ? ` · Current end date: ${formatDateTime(watch.expiresAt)}`
                  : ''}
              </span>
            </div>
          </div>
          {problem && <p className="tv-hint">{problem}</p>}
        </div>
      </div>
    </section>
  );
}

function toLocalDateTime(iso: string | null): string {
  if (!iso) {
    return '';
  }
  const date = new Date(iso);
  const pad = (value: number) => String(value).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(
    date.getHours()
  )}:${pad(date.getMinutes())}`;
}

function isTimeOfDay(value: string) {
  if (!/^\d{2}:\d{2}$/.test(value)) {
    return false;
  }
  const [hour, minute] = value.split(':').map(Number);
  return hour >= 0 && hour <= 23 && minute >= 0 && minute <= 59;
}
