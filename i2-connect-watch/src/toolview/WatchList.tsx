import { useMemo, useState } from 'react';

import { describeExecutionMode, describeLastRun, describeSchedule, statusBadge } from './format';
import type { Watch } from './types';

interface Props {
  watches: Watch[] | undefined;
  error: string | undefined;
  selectedId: string | undefined;
  onSelect: (id: string) => void;
  onNew: () => void;
  onRefresh: () => void;
}

export function WatchList({ watches, error, selectedId, onSelect, onNew, onRefresh }: Props) {
  const [filter, setFilter] = useState('');

  const visible = useMemo(() => {
    const text = filter.trim().toLowerCase();
    if (!watches || !text) {
      return watches;
    }
    return watches.filter((w) =>
      [w.name, w.connectorName, w.serviceName, w.querySummary ?? ''].some((v) =>
        v.toLowerCase().includes(text)
      )
    );
  }, [watches, filter]);

  return (
    <aside className="tv-list">
      <div className="tv-list-header">
        <h2>
          Watches <span className="tv-count">{watches?.length ?? 0}</span>
        </h2>
        <div>
          <button type="button" className="tv-link" onClick={onRefresh} title="Refresh the list">
            Refresh
          </button>
          <button type="button" className="tv-link" onClick={onNew}>
            New watch
          </button>
        </div>
      </div>
      <input
        className="tv-filter"
        type="search"
        placeholder="Filter watches"
        aria-label="Filter watches"
        value={filter}
        onChange={(e) => setFilter(e.target.value)}
      />
      {error && <p className="tv-error">{error}</p>}
      {!watches && !error && <p className="tv-hint">Loading…</p>}
      {watches?.length === 0 && <p className="tv-hint">You have no watches yet.</p>}
      <ul>
        {visible?.map((watch) => {
          const badge = statusBadge(watch);
          return (
            <li key={watch.id}>
              <button
                type="button"
                className={`tv-list-item${watch.id === selectedId ? ' selected' : ''}`}
                onClick={() => onSelect(watch.id)}
              >
                <span className="tv-list-title">
                  <strong>{watch.name}</strong>
                  <span className={`tv-badge ${badge.tone}`}>{badge.label}</span>
                  {!!watch.unseenAlertCount && (
                    <span className="tv-badge changed">New alert</span>
                  )}
                </span>
                <span>
                  {watch.connectorName} · {describeExecutionMode(watch)} · {describeSchedule(watch)}
                </span>
                <span className="tv-muted">{describeLastRun(watch)}</span>
              </button>
            </li>
          );
        })}
      </ul>
    </aside>
  );
}
