import type {
  Connector,
  LastQuery,
  NewWatchRequest,
  PreviewResult,
  QueryPayload,
  QueryRequest,
  SessionClaim,
  SessionResults,
  Watch,
  WatchRun,
  WatchConfig,
  WatchUpdateRequest,
} from './types';

/** How recent a query must be to offer it as the last query. */
export const LAST_QUERY_MAX_AGE_MINUTES = 10;

// The tool view is served from /opal/plugins/<plugin>/, so the i2 Analyze API is two levels up.
const apiRoot = new URL(
  window.location.pathname.includes('/plugins/') ? '../../api/' : 'api/',
  window.location.href
);

async function request<T>(
  path: string,
  init: { method?: string; body?: unknown } = {}
): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' };
  if (init.body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }
  const response = await fetch(new URL(path, apiRoot), {
    method: init.method ?? 'GET',
    credentials: 'same-origin',
    headers,
    body: init.body === undefined ? undefined : JSON.stringify(init.body),
  });
  if (response.status === 204) {
    return undefined as T;
  }
  const text = await response.text();
  const data = text ? JSON.parse(text) : undefined;
  if (!response.ok) {
    const message =
      data?.message ?? data?.detail ?? data?.title ?? `Request failed (${response.status}).`;
    throw new Error(message);
  }
  return data as T;
}

export const watchApi = {
  config: () => request<WatchConfig>('services/watch/config'),
  list: async () => (await request<{ watches: Watch[] }>('services/watch/watches')).watches,
  unseenAlertCount: async () =>
    (await request<{ count: number }>('services/watch/alerts/unseen')).count,
  get: (id: string) => request<Watch>(`services/watch/watches/${encodeURIComponent(id)}`),
  markAlertsSeen: (id: string) =>
    request<void>(`services/watch/watches/${encodeURIComponent(id)}/seen`, {
      method: 'POST',
      body: {},
    }),
  preview: (query: QueryRequest) =>
    request<PreviewResult>('services/watch/preview', { method: 'POST', body: query }),
  create: (watch: NewWatchRequest) =>
    request<Watch>('services/watch/watches', { method: 'POST', body: watch }),
  update: (id: string, changes: WatchUpdateRequest) =>
    request<Watch>(`services/watch/watches/${encodeURIComponent(id)}`, {
      method: 'PATCH',
      body: changes,
    }),
  remove: (id: string) =>
    request<void>(`services/watch/watches/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  claimSession: () =>
    request<SessionClaim | undefined>('services/watch/session/claim', {
      method: 'POST',
      body: {},
    }),
  completeSession: (watchId: string, leaseToken: string, sessionResults: SessionResults) =>
    request<WatchRun>('services/watch/session/complete', {
      method: 'POST',
      body: { watchId, leaseToken, sessionResults },
    }),
  failSession: (watchId: string, leaseToken: string, error: string) =>
    request<void>('services/watch/session/fail', {
      method: 'POST',
      body: { watchId, leaseToken, error },
    }),
};

// The calls below use i2 Analyze endpoints that the web client itself uses. They are not part of the documented
// REST API and might change between i2 Analyze versions.

export const gateway = {
  async connectors(): Promise<Connector[]> {
    return (await request<{ connectors: Connector[] }>('v1/connectors')).connectors;
  },

  /** Runs a query through the i2 Connect gateway as the user, and returns a record group of all the results. */
  async openResults(
    connectorId: string,
    serviceId: string,
    payload: QueryPayload
  ): Promise<string> {
    const base = `v1/connectors/${encodeURIComponent(connectorId)}/services/${encodeURIComponent(
      serviceId
    )}`;
    const { resultSetId } = await request<{ resultSetId: string }>(`${base}/resultset`, {
      method: 'POST',
      body: { payload },
    });
    const group = await request<{ recordGroupId?: string; id: string }>(
      `v1/resultsets/${encodeURIComponent(resultSetId)}/markbyquery`,
      { method: 'POST', body: { conditions: [], addContext: false } }
    );
    return group.recordGroupId ?? group.id;
  },

  async lastQuery(now = Date.now()): Promise<LastQuery | undefined> {
    const jobs = await request<Job[]>('v1/jobs');
    const recent = jobs
      .filter((job) => job.status?.state === 'SUCCEEDED')
      .map((job) => ({ job, created: Date.parse(job.status?.createdAtUtc ?? '') }))
      .filter(
        ({ job, created }) =>
          job.extensions?.connectorId &&
          job.extensions?.serviceId &&
          job.extensions?.daodRequest?.payload &&
          now - created <= LAST_QUERY_MAX_AGE_MINUTES * 60_000
      )
      .sort((a, b) => b.created - a.created);
    return recent.length ? toLastQuery(recent[0].job) : undefined;
  },
};

interface Job {
  label?: string;
  status?: {
    state?: string;
    createdAtUtc?: string;
    outcome?: { finishedAtUtc?: string };
  };
  results?: { result?: { dataResult?: { counts?: { total?: number } } } };
  extensions?: {
    connectorId?: string;
    serviceId?: string;
    daodRequest?: { payload?: QueryPayload };
    'i2-Analyze-visualquery-mementos'?: { networkSearchStructureMemento?: VisualQueryItem[] };
  };
}

interface VisualQueryItem {
  label?: string;
  type?: string;
  conditions?: { operator?: string; values?: unknown[] }[];
}

function toLastQuery(job: Job): LastQuery {
  const extensions = job.extensions ?? {};
  const payload = extensions.daodRequest?.payload ?? {};
  const memento = extensions['i2-Analyze-visualquery-mementos']?.networkSearchStructureMemento;
  const isVisualQuery = Array.isArray(memento) && 'visualQuery' in payload;
  return {
    connectorId: extensions.connectorId ?? '',
    serviceId: extensions.serviceId ?? '',
    label: job.label ?? extensions.serviceId ?? '',
    payload,
    // The job's payload uses the connector's type IDs; the gateway needs its own, which the memento keeps.
    gatewayPayload: isVisualQuery ? { visualQuery: memento } : payload,
    summary: isVisualQuery ? summarizeVisualQuery(memento) : summarizeConditions(payload),
    isVisualQuery,
    resultCount: job.results?.result?.dataResult?.counts?.total ?? null,
    ranAt: job.status?.outcome?.finishedAtUtc ?? job.status?.createdAtUtc ?? '',
  };
}

function summarizeVisualQuery(items: VisualQueryItem[]): string {
  return items
    .filter((item) => item.type !== 'QUERY_LINK' || item.conditions?.length)
    .map((item) => {
      const itemName = (item.label ?? 'Item').split(' - ')[0];
      const conditions = (item.conditions ?? []).map(
        (c) =>
          `${(c.operator ?? '').toLowerCase().replace(/_/g, ' ')} ${(c.values ?? []).join(', ')}`
      );
      return conditions.length ? `${itemName}: ${conditions.join('; ')}` : itemName;
    })
    .join(' · ');
}

function summarizeConditions(payload: QueryPayload): string {
  const conditions = Array.isArray(payload.conditions)
    ? (payload.conditions as { id: string; value: unknown }[])
    : [];
  return conditions.map((c) => `${c.id}: ${String(c.value)}`).join(' · ');
}
