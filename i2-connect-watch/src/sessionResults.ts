import type { app } from '@i2analyze/notebook-sdk';

import { gateway } from './toolview/api';
import type { QueryPayload, SessionResults } from './toolview/types';

type NotebookApplication = app.IApplication & app.IApplicationContents;

const SESSION_CHART_LOCK_KEY = 'i2-connect-watch:session-chart-lock';
const SESSION_CHART_LOCK_MS = 5 * 60_000;

export function tryAcquireSessionChartLock(): (() => void) | undefined {
  const now = Date.now();
  const token = `${now}-${Math.random()}`;
  const existing = sessionStorage.getItem(SESSION_CHART_LOCK_KEY);
  if (existing) {
    try {
      const current = JSON.parse(existing) as { token?: unknown; expiresAt?: unknown };
      if (typeof current.expiresAt === 'number' && current.expiresAt > now) {
        return undefined;
      }
    } catch {
      // Replace an invalid stale lock value.
    }
  }
  sessionStorage.setItem(
    SESSION_CHART_LOCK_KEY,
    JSON.stringify({ token, expiresAt: now + SESSION_CHART_LOCK_MS })
  );
  return () => {
    try {
      const current = JSON.parse(sessionStorage.getItem(SESSION_CHART_LOCK_KEY) ?? '{}') as {
        token?: unknown;
      };
      if (current.token === token) {
        sessionStorage.removeItem(SESSION_CHART_LOCK_KEY);
      }
    } catch (error) {
      console.error('Watched Queries could not release the session chart lock.', error);
    }
  };
}

export async function collectSessionResults(
  api: NotebookApplication,
  connectorId: string,
  serviceId: string,
  payload: QueryPayload
): Promise<SessionResults> {
  const releaseLock = tryAcquireSessionChartLock();
  if (!releaseLock) {
    throw new Error('Another session check is using the monitoring chart. Try again shortly.');
  }
  try {
    return await collectSessionResultsLocked(api, connectorId, serviceId, payload);
  } finally {
    releaseLock();
  }
}

export async function collectSessionResultsLocked(
  api: NotebookApplication,
  connectorId: string,
  serviceId: string,
  payload: QueryPayload
): Promise<SessionResults> {
  if (api.chart.records.size !== 0) {
    throw new Error('Session monitoring requires a dedicated empty chart.');
  }

  const groupId = await gateway.openResults(connectorId, serviceId, payload);
  let imported = false;
  let operationResult: SessionResults | undefined;
  let operationFailed = false;
  let operationError: unknown;
  let importedIds: string[] = [];
  try {
    imported = true;
    await api.runTrackedMutations((_application, mutations) => {
      mutations.addRecordGroup(groupId, 'setSelectionToRecords');
      return { type: 'commit', actionDisplayName: 'Check watched query' };
    });

    const records = api.chart.records.toArray();
    importedIds = records.map((record) => record.id);
    const selected = api.chart.selection.records.toArray();
    if (
      records.length !== selected.length ||
      records.some((record) => !selected.some((item) => item.id === record.id))
    ) {
      throw new Error('The chart changed while session results were being added.');
    }
    const entities: Record<string, unknown>[] = [];
    const links: Record<string, unknown>[] = [];
    for (const record of selected) {
      await api.chart.ensurePropertiesFetched(record, record.itemType.propertyTypes.toArray());
      const properties: Record<string, unknown> = {};
      for (const propertyType of record.itemType.propertyTypes) {
        const value = record.getProperty(propertyType);
        if (record.isValueUnfetched(value)) {
          throw new Error('A record property could not be fetched for monitoring.');
        }
        if (value !== undefined) {
          if (!propertyType.analyzeId) {
            throw new Error('A record property has no stable identifier.');
          }
          properties[propertyType.analyzeId] = toJsonValue(value);
        }
      }
      if (!record.itemType.analyzeId) {
        throw new Error('A record type has no stable identifier.');
      }
      const value: Record<string, unknown> = {
        id: record.id,
        typeId: record.itemType.analyzeId,
        properties,
      };
      if (record.isLink()) {
        links.push({
          ...value,
          fromEndId: record.fromEnd.id,
          toEndId: record.toEnd.id,
          linkDirection: record.linkDirection,
        });
      } else {
        entities.push(value);
      }
    }
    operationResult = { entities, links };
  } catch (error) {
    operationFailed = true;
    operationError = error;
  }

  let cleanupFailed = false;
  let cleanupError: unknown;
  try {
    await cleanupImportedRecords();
  } catch (error) {
    cleanupFailed = true;
    cleanupError = error;
  }
  if (operationFailed) {
    if (cleanupFailed) {
      console.error('Watched Queries could not clean up imported chart records.', cleanupError);
    }
    throw operationError;
  }
  if (cleanupFailed) {
    throw cleanupError;
  }
  if (!operationResult) {
    throw new Error('The session check returned no results.');
  }
  return operationResult;

  async function cleanupImportedRecords() {
    if (imported && importedIds.length > 0 && api.chart.records.size > 0) {
      const currentIds = new Set(api.chart.records.toArray().map((record) => record.id));
      const idsToRemove = importedIds.filter((id) => currentIds.has(id));
      if (idsToRemove.length > 0) {
        await api.runTrackedMutations((_application, mutations) => {
          mutations.removeRecords(idsToRemove);
          return { type: 'commit', actionDisplayName: 'Clean up watched query check' };
        });
      }
    }
    if (imported && api.chart.records.size !== 0) {
      throw new Error(
        'The monitoring chart is no longer empty; remove its records before another check.'
      );
    }
  }
}

function toJsonValue(value: unknown): unknown {
  const serialized = JSON.stringify(value);
  if (serialized === undefined) {
    throw new Error('A record property has an unsupported value.');
  }
  return JSON.parse(serialized) as unknown;
}
