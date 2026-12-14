import type { ConnectorService, QueryPayload, Watch, WatchRun } from './types';

export const userTimeZone = Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';

const dateTimeFormat = new Intl.DateTimeFormat('en-GB', {
  day: '2-digit',
  month: 'short',
  year: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  timeZone: userTimeZone,
});

const dateFormat = new Intl.DateTimeFormat('en-GB', {
  day: '2-digit',
  month: 'short',
  year: 'numeric',
  timeZone: userTimeZone,
});

/** For example "07 Dec 2026 17:45", in the user's time zone. */
export function formatDateTime(iso: string | null | undefined): string {
  if (!iso) {
    return '–';
  }
  return dateTimeFormat.format(new Date(iso)).replace(',', '');
}

export function formatDate(iso: string | null | undefined): string {
  return iso ? dateFormat.format(new Date(iso)) : '–';
}

export function formatInterval(minutes: number): string {
  if (minutes % (24 * 60) === 0) {
    const days = minutes / (24 * 60);
    return days === 1 ? 'every day' : `every ${days} days`;
  }
  if (minutes % 60 === 0) {
    const hours = minutes / 60;
    return hours === 1 ? 'every hour' : `every ${hours} hours`;
  }
  return minutes === 1 ? 'every minute' : `every ${minutes} minutes`;
}

/** For example "alert once · every 15 minutes" or "daily summary at 08:00". */
export function describeSchedule(
  watch: Pick<Watch, 'scheduleType' | 'scheduleMinutes' | 'summaryTime' | 'stopRule'>
) {
  if (watch.scheduleType === 'DAILY') {
    return `daily summary at ${watch.summaryTime}`;
  }
  const mode = watch.stopRule === 'UNTIL_CHANGE' ? 'alert once' : 'alert on every change';
  return `${mode} · ${formatInterval(watch.scheduleMinutes)}`;
}

export function describeExecutionMode(watch: Pick<Watch, 'executionMode'>) {
  return watch.executionMode === 'SESSION'
    ? 'Monitored while the web client is open'
    : 'Always monitored';
}

export function describeCounts(watch: Pick<Watch, 'countNew' | 'countChanged' | 'countRemoved'>) {
  const kinds = [
    watch.countNew && 'new',
    watch.countChanged && 'edited',
    watch.countRemoved && 'removed',
  ].filter(Boolean) as string[];
  if (kinds.length === 0) {
    return 'Nothing';
  }
  const text =
    kinds.length === 1
      ? kinds[0]
      : `${kinds.slice(0, -1).join(', ')} and ${kinds[kinds.length - 1]}`;
  return `${text.charAt(0).toUpperCase()}${text.slice(1)} records`;
}

export function describeChanges(run: WatchRun): string {
  const parts: string[] = [];
  if (run.newCount) {
    parts.push(`${run.newCount} new`);
  }
  if (run.changedCount) {
    parts.push(`${run.changedCount} edited`);
  }
  if (run.removedCount) {
    parts.push(`${run.removedCount} removed`);
  }
  return parts.length ? parts.join(', ') : 'no changes';
}

export function describeOutcome(run: WatchRun, executionMode?: Watch['executionMode']): string {
  switch (run.outcome) {
    case 'BASELINE':
      return `Starting point · ${plural(run.recordCount ?? 0, 'result')}`;
    case 'NO_CHANGES':
      return 'No changes';
    case 'CHANGES_ALERTED':
      return executionMode === 'SESSION' ? 'Changes found · alert queued' : 'Changes found · alert sent';
    case 'CHANGES_NOT_ALERTED':
      return 'Changes not counted · no alert';
    case 'FAILED':
      return `Failed · ${run.error ?? 'unknown error'}`;
    case 'EXPIRED':
      return 'Stopped · reached its end date';
  }
}

/** The line under a watch in the list, for example "Last run 07 Dec 2026 17:45 · 3 new, 1 edited". */
export function describeLastRun(watch: Watch): string {
  const run = watch.lastRun;
  if (!run) {
    return 'Not run yet';
  }
  const when = `Last run ${formatDateTime(run.startedAt)}`;
  switch (run.outcome) {
    case 'BASELINE':
      return `${when} · starting point, ${plural(run.recordCount ?? 0, 'result')}`;
    case 'FAILED':
      return `${when} · failed: ${run.error ?? 'unknown error'}`;
    case 'EXPIRED':
      return `Stopped ${formatDateTime(run.startedAt)} · reached its end date`;
    default:
      return `${when} · ${describeChanges(run)}`;
  }
}

export type StatusBadge = {
  label: string;
  tone: 'changed' | 'active' | 'paused' | 'stopped' | 'error';
};

export function statusBadge(watch: Watch): StatusBadge {
  if (watch.lastRun?.outcome === 'CHANGES_ALERTED') {
    return { label: 'Changed', tone: 'changed' };
  }
  switch (watch.status) {
    case 'ACTIVE':
      return watch.lastRun?.outcome === 'FAILED'
        ? { label: 'Failing', tone: 'error' }
        : { label: 'Active', tone: 'active' };
    case 'PAUSED':
      return { label: 'Paused', tone: 'paused' };
    case 'SUSPENDED':
      return { label: 'Suspended', tone: 'error' };
    case 'COMPLETE':
      return { label: 'Stopped', tone: 'stopped' };
  }
}

/** Describes form conditions using the service's labels, for example "First Name - Starts with: A". */
export function describeConditions(
  payload: QueryPayload,
  service: ConnectorService | undefined
): string {
  const conditions = Array.isArray(payload.conditions)
    ? (payload.conditions as { id: string; value: unknown }[])
    : [];
  const labels = new Map<string, string>();
  for (const section of service?.config?.sections ?? []) {
    for (const condition of section.conditions) {
      labels.set(condition.id, condition.label);
    }
  }
  return conditions
    .filter((c) => c.value !== undefined && c.value !== null && c.value !== '')
    .map((c) => `${labels.get(c.id) ?? c.id}: ${String(c.value)}`)
    .join(' · ');
}

export function plural(count: number, singular: string, pluralForm = `${singular}s`) {
  return `${count} ${count === 1 ? singular : pluralForm}`;
}
