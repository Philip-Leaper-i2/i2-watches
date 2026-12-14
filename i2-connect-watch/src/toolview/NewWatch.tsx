import { useEffect, useMemo, useState } from 'react';

import { gateway, LAST_QUERY_MAX_AGE_MINUTES, watchApi } from './api';
import { collectSessionResults } from '../sessionResults';
import { useToolViewApi } from './App';
import {
  ConditionInput,
  FormValue,
  initialValue,
  toConditionValue,
  validateCondition,
} from './ConditionInput';
import { describeConditions, formatDateTime, formatInterval, plural, userTimeZone } from './format';
import type {
  Connector,
  ConnectorService,
  LastQuery,
  NewWatchRequest,
  PreviewResult,
  QueryPayload,
  SeedRecord,
  ServiceCondition,
  Watch,
  WatchConfig,
} from './types';

interface Props {
  config: WatchConfig;
  onCancel: () => void;
  onSaved: (watch: Watch) => void;
}

type Mode = 'once' | 'every' | 'daily';

interface Seed extends SeedRecord {
  connectorTypeId: string;
  sourceIds: { type: string; key: string[] }[];
}

interface ResolvedQuery {
  connectorId: string;
  connectorName: string;
  serviceId: string;
  serviceName: string;
  payload: QueryPayload;
  gatewayPayload: QueryPayload;
  summary: string;
  seedRecords: SeedRecord[] | null;
}

export function NewWatch({ config, onCancel, onSaved }: Props) {
  const api = useToolViewApi();
  const [source, setSource] = useState<'last' | 'new'>('last');
  const [connectors, setConnectors] = useState<Connector[]>();
  const [connectorsError, setConnectorsError] = useState<string>();

  const [lastQuery, setLastQuery] = useState<LastQuery | null>();
  const [lastQueryError, setLastQueryError] = useState<string>();

  const [connectorId, setConnectorId] = useState('');
  const [serviceId, setServiceId] = useState('');
  const [values, setValues] = useState<Record<string, FormValue>>({});
  const [seeds, setSeeds] = useState<Seed[]>([]);
  const [seedMessage, setSeedMessage] = useState<string>();

  const [preview, setPreview] = useState<PreviewResult>();
  const [previewError, setPreviewError] = useState<string>();
  const [previewing, setPreviewing] = useState(false);

  const [name, setName] = useState('');
  const [nameTouched, setNameTouched] = useState(false);
  const [mode, setMode] = useState<Mode>('once');
  const [intervalMinutes, setIntervalMinutes] = useState(
    String(Math.max(15, config.minIntervalMinutes))
  );
  const [summaryTime, setSummaryTime] = useState('08:00');
  const [countNew, setCountNew] = useState(true);
  const [countChanged, setCountChanged] = useState(true);
  const [countRemoved, setCountRemoved] = useState(false);
  const [stopAfterDays, setStopAfterDays] = useState('30');
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<string>();

  useEffect(() => {
    gateway.connectors().then(
      (all) =>
        setConnectors(all.filter((c) => c.valid !== false && config.connectorIds.includes(c.id))),
      (e: Error) => setConnectorsError(e.message)
    );
    void loadLastQuery();
  }, []);

  async function loadLastQuery() {
    setLastQuery(undefined);
    setLastQueryError(undefined);
    try {
      setLastQuery((await gateway.lastQuery()) ?? null);
    } catch (e) {
      setLastQueryError((e as Error).message);
      setLastQuery(null);
    }
  }

  const connector = connectors?.find((c) => c.id === connectorId);
  const services = useMemo(
    () => (connector?.services ?? []).filter(isWatchableService),
    [connector]
  );
  const service = services.find((s) => s.id === serviceId);
  const conditions = useMemo(
    () => service?.config?.sections?.flatMap((s) => s.conditions) ?? [],
    [service]
  );

  function chooseService(id: string) {
    setServiceId(id);
    const chosen = services.find((s) => s.id === id);
    const next: Record<string, FormValue> = {};
    for (const condition of chosen?.config?.sections?.flatMap((s) => s.conditions) ?? []) {
      next[condition.id] = initialValue(condition);
    }
    setValues(next);
    setSeeds([]);
    setSeedMessage(undefined);
  }

  const lastQueryUsable =
    lastQuery && config.connectorIds.includes(lastQuery.connectorId) ? lastQuery : undefined;

  // The query that would be saved, or the reason it cannot be.
  const resolved = useMemo((): { query?: ResolvedQuery; problem?: string } => {
    if (source === 'last') {
      if (!lastQueryUsable) {
        return { problem: 'There is no recent query to watch.' };
      }
      const lastConnector = connectors?.find((c) => c.id === lastQueryUsable.connectorId);
      const lastService = lastConnector?.services.find((s) => s.id === lastQueryUsable.serviceId);
      return {
        query: {
          connectorId: lastQueryUsable.connectorId,
          connectorName: lastConnector?.name ?? lastQueryUsable.connectorId,
          serviceId: lastQueryUsable.serviceId,
          serviceName: lastService?.name ?? lastQueryUsable.label,
          payload: lastQueryUsable.payload,
          gatewayPayload: lastQueryUsable.gatewayPayload,
          summary: lastQueryUsable.isVisualQuery
            ? lastQueryUsable.summary
            : describeConditions(lastQueryUsable.payload, lastService) || lastQueryUsable.summary,
          seedRecords: null,
        },
      };
    }
    if (!connector || !service) {
      return { problem: 'Choose a connector and a service.' };
    }
    for (const condition of conditions) {
      const problem = validateCondition(condition, values[condition.id] ?? initialValue(condition));
      if (problem) {
        return { problem };
      }
    }
    const min = service.seedConstraints?.min ?? 0;
    const max = service.seedConstraints?.max;
    if (seeds.length < min || (max !== undefined && seeds.length > max)) {
      return { problem: `This service needs ${describeSeedRange(service)}.` };
    }
    const conditionValues = conditions
      .map((c) => ({ id: c.id, value: toConditionValue(c, values[c.id] ?? initialValue(c)) }))
      .filter((c) => c.value !== undefined);
    const payload: QueryPayload = { conditions: conditionValues };
    const gatewayPayload: QueryPayload = { conditions: conditionValues };
    if (seeds.length) {
      // The connector identifies types by its own IDs; the gateway by the chart's item type IDs.
      payload.seeds = { entities: seeds.map((s) => seedDto(s, s.connectorTypeId)), links: [] };
      gatewayPayload.seeds = { entities: seeds.map((s) => seedDto(s, s.typeId)), links: [] };
    }
    return {
      query: {
        connectorId: connector.id,
        connectorName: connector.name,
        serviceId: service.id,
        serviceName: service.name ?? service.id,
        payload,
        gatewayPayload,
        summary: describeConditions(payload, service),
        seedRecords: seeds.length
          ? seeds.map(({ id, label, typeId }) => ({ id, label, typeId }))
          : null,
      },
    };
  }, [source, lastQueryUsable, connectors, connector, service, conditions, values, seeds]);

  const query = resolved.query;
  const queryKey = query ? JSON.stringify([query.connectorId, query.serviceId, query.payload]) : '';

  useEffect(() => {
    setPreview(undefined);
    setPreviewError(undefined);
  }, [queryKey]);

  useEffect(() => {
    if (!nameTouched) {
      setName(query ? defaultName(query) : '');
    }
  }, [query?.serviceName, query?.summary, nameTouched]);

  function addSelectedSeeds() {
    const selected = [...api.chart.selection.records];
    const added: Seed[] = [];
    let skipped = 0;
    for (const record of selected) {
      const sourceId = [...record.sourceIdentifiers].find(
        (s) => s.type === 'OI.DAOD' && s.key[0] === connectorId
      );
      if (!record.isEntity() || !sourceId) {
        skipped++;
        continue;
      }
      if (!seeds.some((s) => s.id === record.id) && !added.some((s) => s.id === record.id)) {
        added.push({
          id: record.id,
          label: record.labelOrFallback,
          typeId: record.itemType.analyzeId ?? sourceId.key[1],
          connectorTypeId: sourceId.key[1],
          sourceIds: [...record.sourceIdentifiers].map((s) => ({ type: s.type, key: [...s.key] })),
        });
      }
    }
    setSeeds([...seeds, ...added]);
    setSeedMessage(
      selected.length === 0
        ? 'Select entities on the chart first.'
        : skipped
        ? `${plural(skipped, 'selected item')} did not come from ${
            connector?.name ?? 'this connector'
          } and could not be added.`
        : undefined
    );
  }

  async function runPreview() {
    if (!query) {
      return;
    }
    setPreviewing(true);
    setPreviewError(undefined);
    try {
      const sessionResults =
        config.connectorModes[query.connectorId] === 'SESSION'
          ? await collectSessionResults(api, query.connectorId, query.serviceId, query.gatewayPayload)
          : undefined;
      setPreview(
        await watchApi.preview({
          connectorId: query.connectorId,
          serviceId: query.serviceId,
          payload: query.payload,
          sessionResults,
        })
      );
    } catch (e) {
      setPreviewError((e as Error).message);
    } finally {
      setPreviewing(false);
    }
  }

  const interval = Number.parseInt(intervalMinutes, 10);
  const stopDays = stopAfterDays.trim() === '' ? null : Number.parseInt(stopAfterDays, 10);
  const scheduleProblem =
    mode !== 'daily' && (Number.isNaN(interval) || interval < config.minIntervalMinutes)
      ? `Check every must be at least ${plural(config.minIntervalMinutes, 'minute')}.`
      : mode === 'daily' && !/^\d{2}:\d{2}$/.test(summaryTime)
      ? 'Choose a summary time.'
      : !countNew && !countChanged && !countRemoved
      ? 'Choose at least one kind of change.'
      : stopDays !== null && (Number.isNaN(stopDays) || stopDays < 1)
      ? 'Stop after must be a number of days, or empty.'
      : !name.trim()
      ? 'Enter a watch name.'
      : undefined;
  const problem = resolved.problem ?? scheduleProblem;

  async function save() {
    if (!query || problem) {
      return;
    }
    setSaving(true);
    setSaveError(undefined);
    try {
      const sessionResults =
        config.connectorModes[query.connectorId] === 'SESSION'
          ? await collectSessionResults(
              api,
              query.connectorId,
              query.serviceId,
              query.gatewayPayload
            )
          : undefined;
      const request: NewWatchRequest = {
        name: name.trim(),
        connectorId: query.connectorId,
        connectorName: query.connectorName,
        serviceId: query.serviceId,
        serviceName: query.serviceName,
        payload: query.payload,
        gatewayPayload: query.gatewayPayload,
        querySummary: query.summary,
        seedRecords: query.seedRecords,
        scheduleType: mode === 'daily' ? 'DAILY' : 'INTERVAL',
        scheduleMinutes: mode === 'daily' ? undefined : interval,
        summaryTime: mode === 'daily' ? summaryTime : undefined,
        timeZone: userTimeZone,
        countNew,
        countChanged,
        countRemoved,
        stopRule: mode === 'once' ? 'UNTIL_CHANGE' : 'CONTINUOUS',
        stopAfterDays: stopDays,
        sessionResults,
      };
      onSaved(await watchApi.create(request));
    } catch (e) {
      setSaveError((e as Error).message);
      setSaving(false);
    }
  }

  return (
    <section className="tv-new">
      <header className="tv-detail-header">
        <h1>New watch</h1>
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
            {saving ? 'Saving…' : 'Save watch'}
          </button>
        </span>
      </header>
      {saveError && <p className="tv-error">{saveError}</p>}
      {query && config.connectorModes[query.connectorId] === 'SESSION' && (
        <p className="tv-hint">
          Monitored while the web client is open. Keep a dedicated empty chart open; the web client
          temporarily adds and removes query results to compare them. Monitoring pauses when the
          chart has records, the browser is closed or suspended, or your session expires.
        </p>
      )}

      <div className="tv-columns">
        <div className="tv-panel">
          <h2>1. Query</h2>
          <div className="tv-segmented" role="radiogroup" aria-label="Start from">
            <button
              type="button"
              aria-pressed={source === 'last'}
              onClick={() => setSource('last')}
            >
              Your last query
            </button>
            <button type="button" aria-pressed={source === 'new'} onClick={() => setSource('new')}>
              A new query
            </button>
          </div>

          {source === 'last' && (
            <LastQueryPanel
              lastQuery={lastQuery}
              usable={lastQueryUsable}
              error={lastQueryError}
              resolved={resolved.query}
              onRefresh={() => void loadLastQuery()}
            />
          )}

          {source === 'new' && (
            <>
              {connectorsError && <p className="tv-error">{connectorsError}</p>}
              <div className="tv-grid">
                <div className="tv-field">
                  <label htmlFor="connector">Connector</label>
                  <select
                    id="connector"
                    value={connectorId}
                    onChange={(e) => {
                      setConnectorId(e.target.value);
                      chooseService('');
                    }}
                  >
                    <option value="">{connectors ? 'Choose…' : 'Loading…'}</option>
                    {connectors?.map((c) => (
                      <option key={c.id} value={c.id}>
                        {c.name}
                      </option>
                    ))}
                  </select>
                </div>
                <div className="tv-field">
                  <label htmlFor="service">Service</label>
                  <select
                    id="service"
                    value={serviceId}
                    disabled={!connector}
                    onChange={(e) => chooseService(e.target.value)}
                  >
                    <option value="">Choose…</option>
                    {services.map((s) => (
                      <option key={s.id} value={s.id}>
                        {s.name ?? s.id}
                      </option>
                    ))}
                  </select>
                </div>
              </div>
              {connectors?.length === 0 && (
                <p className="tv-hint">
                  No connectors are enabled for watches. Ask an administrator.
                </p>
              )}

              {service?.seedConstraints && (
                <div className="tv-seeds">
                  <p>
                    <strong>Seeds</strong> This service needs {describeSeedRange(service)}.
                  </p>
                  <div className="tv-chips">
                    {seeds.map((s) => (
                      <span key={s.id} className="tv-chip">
                        {s.label}
                        <button
                          type="button"
                          aria-label={`Remove ${s.label}`}
                          onClick={() => setSeeds(seeds.filter((x) => x.id !== s.id))}
                        >
                          ×
                        </button>
                      </span>
                    ))}
                    <button type="button" className="tv-link" onClick={addSelectedSeeds}>
                      Add selected chart items
                    </button>
                  </div>
                  {seedMessage && <p className="tv-hint">{seedMessage}</p>}
                  <p className="tv-hint">
                    Seeds are stored with the watch by record identifier and sent with every run.
                    Their property values are not sent.
                  </p>
                </div>
              )}

              {conditions.length > 0 && (
                <>
                  <h3>Parameters</h3>
                  <div className="tv-grid">
                    {conditions.map((condition: ServiceCondition) => (
                      <ConditionInput
                        key={condition.id}
                        condition={condition}
                        value={values[condition.id] ?? initialValue(condition)}
                        onChange={(value) => setValues({ ...values, [condition.id]: value })}
                      />
                    ))}
                  </div>
                </>
              )}
            </>
          )}

          <div className="tv-preview">
            <button type="button" onClick={() => void runPreview()} disabled={!query || previewing}>
              {previewing ? 'Running…' : 'Run preview'}
            </button>
            {preview && (
              <span>
                <span className="tv-pill">{preview.recordCount}</span> results at{' '}
                {formatDateTime(preview.at).split(' ').pop()}. The results when you save become the
                starting point.
              </span>
            )}
            {previewError && <span className="tv-error">{previewError}</span>}
          </div>
        </div>

        <div className="tv-side">
          <div className="tv-panel">
            <h2>2. Schedule and alerts</h2>
            <div className="tv-field">
              <label htmlFor="watch-name">
                Watch name<span className="tv-required"> *</span>
              </label>
              <input
                id="watch-name"
                maxLength={255}
                value={name}
                onChange={(e) => {
                  setName(e.target.value);
                  setNameTouched(true);
                }}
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
                  <label htmlFor="interval">Check every (minutes)</label>
                  <input
                    id="interval"
                    type="number"
                    min={config.minIntervalMinutes}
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
                  <label htmlFor="summary-time">Summary time</label>
                  <input
                    id="summary-time"
                    type="time"
                    value={summaryTime}
                    onChange={(e) => setSummaryTime(e.target.value)}
                  />
                  <span className="tv-hint">Your time zone: {userTimeZone}</span>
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
              <label htmlFor="stop-after">Stop after (days)</label>
              <input
                id="stop-after"
                type="number"
                min={1}
                placeholder="Never"
                value={stopAfterDays}
                onChange={(e) => setStopAfterDays(e.target.value)}
              />
            </div>

            <p className="tv-runs-as">
              Runs as
              <br />
              <strong>You ({api.user.principalName}), by impersonation</strong>
            </p>
          </div>

          <div className="tv-panel">
            <h2>Summary</h2>
            {query ? (
              summarySentences({
                query,
                mode,
                interval,
                summaryTime,
                stopDays,
                countNew,
                countChanged,
                countRemoved,
                preview,
              }).map((s) => <p key={s}>{s}</p>)
            ) : (
              <p className="tv-hint">{resolved.problem}</p>
            )}
            {query && problem && <p className="tv-hint">{problem}</p>}
          </div>
        </div>
      </div>
    </section>
  );
}

function LastQueryPanel(props: {
  lastQuery: LastQuery | null | undefined;
  usable: LastQuery | undefined;
  error: string | undefined;
  resolved: ResolvedQuery | undefined;
  onRefresh: () => void;
}) {
  const { lastQuery, usable, error, resolved, onRefresh } = props;
  if (lastQuery === undefined) {
    return <p className="tv-hint">Looking for your last query…</p>;
  }
  if (!usable || !resolved) {
    return (
      <div className="tv-empty">
        {error && <p className="tv-error">{error}</p>}
        <p>
          {lastQuery
            ? 'Your last query used a connector that is not enabled for watches.'
            : `No query in the last ${LAST_QUERY_MAX_AGE_MINUTES} minutes.`}{' '}
          Run the query you want to watch in i2, then try again, or start from a new query.
        </p>
        <button type="button" onClick={onRefresh}>
          Look again
        </button>
      </div>
    );
  }
  return (
    <>
      <table className="tv-table">
        <thead>
          <tr>
            <th>Service</th>
            <th>Connector</th>
            <th>Parameters</th>
            <th>Run</th>
            <th className="tv-num">Results</th>
          </tr>
        </thead>
        <tbody>
          <tr className="selected">
            <td>{resolved.serviceName}</td>
            <td>{resolved.connectorName}</td>
            <td>{resolved.summary || '–'}</td>
            <td>{formatDateTime(usable.ranAt)}</td>
            <td className="tv-num">{usable.resultCount ?? '–'}</td>
          </tr>
        </tbody>
      </table>
      <p className="tv-hint">
        The watch re-runs this query exactly as you ran it.{' '}
        {usable.isVisualQuery && 'Visual queries cannot be changed here. '}
        <button type="button" className="tv-link" onClick={onRefresh}>
          Look again
        </button>
      </p>
    </>
  );
}

function isWatchableService(service: ConnectorService) {
  if (service.valid === false) {
    return false;
  }
  return (
    service.clientConfigType === 'FORM' ||
    (service.clientConfigType === 'NONE' && !!service.seedConstraints)
  );
}

function seedDto(seed: Seed, typeId: string) {
  return { seedId: seed.id, typeId, label: seed.label, properties: {}, sourceIds: seed.sourceIds };
}

function describeSeedRange(service: ConnectorService) {
  const min = service.seedConstraints?.min ?? 0;
  const max = service.seedConstraints?.max;
  if (max === undefined) {
    return min > 0 ? `at least ${plural(min, 'seed')}` : 'any number of seeds';
  }
  return min === max ? plural(min, 'seed') : `${min} to ${max} seeds`;
}

function defaultName(query: ResolvedQuery) {
  const text = query.summary ? `${query.serviceName}: ${query.summary}` : query.serviceName;
  return text.length > 100 ? `${text.slice(0, 99)}…` : text;
}

function summarySentences(input: {
  query: ResolvedQuery;
  mode: Mode;
  interval: number;
  summaryTime: string;
  stopDays: number | null;
  countNew: boolean;
  countChanged: boolean;
  countRemoved: boolean;
  preview: PreviewResult | undefined;
}): string[] {
  const { query, mode, interval, summaryTime, stopDays, preview } = input;
  const schedule =
    mode === 'daily'
      ? `every day at ${summaryTime} (${userTimeZone})`
      : Number.isNaN(interval)
      ? ''
      : formatInterval(interval);
  const duration = stopDays ? ` for ${plural(stopDays, 'day')}` : '';
  const seeds = query.seedRecords?.length
    ? `, with ${plural(query.seedRecords.length, 'seed')}`
    : '';
  const kinds = [
    input.countNew && 'new',
    input.countChanged && 'edited',
    input.countRemoved && 'removed',
  ]
    .filter(Boolean)
    .join(' or ');
  const alert =
    mode === 'once'
      ? `You get one alert when ${kinds} records appear. The watch then stops.`
      : mode === 'every'
      ? `You get an alert each time ${kinds} records appear.`
      : `You get a summary on days when ${kinds} records appear.`;
  return [
    `Runs ${query.serviceName} on ${query.connectorName} ${schedule}${duration}${seeds}.`,
    kinds ? alert : '',
    preview
      ? `The current results (${preview.recordCount} in the preview) are saved as the starting point.`
      : 'The results when you save are saved as the starting point.',
  ].filter(Boolean);
}
