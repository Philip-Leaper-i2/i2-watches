export type ScheduleType = 'INTERVAL' | 'DAILY';
export type ExecutionMode = 'ALWAYS' | 'SESSION';
export type StopRule = 'UNTIL_CHANGE' | 'CONTINUOUS';
export type WatchStatus = 'ACTIVE' | 'PAUSED' | 'SUSPENDED' | 'COMPLETE';
export type RunOutcome =
  | 'BASELINE'
  | 'NO_CHANGES'
  | 'CHANGES_ALERTED'
  | 'CHANGES_NOT_ALERTED'
  | 'FAILED'
  | 'EXPIRED';

export interface WatchRun {
  startedAt: string;
  finishedAt: string;
  outcome: RunOutcome;
  recordCount: number | null;
  newCount: number | null;
  changedCount: number | null;
  removedCount: number | null;
  error: string | null;
}

export interface SeedRecord {
  id: string;
  label: string;
  typeId: string;
}

/** An i2 Connect request payload: form conditions, seeds or a visual query. */
export type QueryPayload = Record<string, unknown>;

export interface Watch {
  id: string;
  name: string;
  ownerPrincipal: string;
  connectorId: string;
  executionMode: ExecutionMode;
  connectorName: string;
  serviceId: string;
  serviceName: string;
  payload: QueryPayload;
  gatewayPayload: QueryPayload;
  querySummary: string | null;
  seedRecords: SeedRecord[] | null;
  scheduleType: ScheduleType;
  scheduleMinutes: number;
  summaryTime: string | null;
  timeZone: string | null;
  countNew: boolean;
  countChanged: boolean;
  countRemoved: boolean;
  stopRule: StopRule;
  status: WatchStatus;
  expiresAt: string | null;
  nextRunAt: string | null;
  lastRunAt: string | null;
  lastSuccessAt: string | null;
  lastError: string | null;
  alertDeliveryStatus?: 'PENDING' | 'SENDING' | 'SENT' | null;
  alertDeliveryError?: string | null;
  unseenAlertCount?: number;
  createdAt: string;
  lastRun: WatchRun | null;
  runs?: WatchRun[];
}

export interface WatchConfig {
  connectorIds: string[];
  connectorModes: Record<string, ExecutionMode>;
  minIntervalMinutes: number;
  maxRecords: number;
}

export interface QueryRequest {
  connectorId: string;
  serviceId: string;
  payload: QueryPayload;
  sessionResults?: SessionResults;
}

export interface SessionResults {
  entities: Record<string, unknown>[];
  links: Record<string, unknown>[];
}

export interface NewWatchRequest extends QueryRequest {
  name: string;
  connectorName: string;
  serviceName: string;
  gatewayPayload: QueryPayload;
  querySummary: string;
  seedRecords: SeedRecord[] | null;
  scheduleType: ScheduleType;
  scheduleMinutes?: number;
  summaryTime?: string;
  timeZone: string;
  countNew: boolean;
  countChanged: boolean;
  countRemoved: boolean;
  stopRule: StopRule;
  stopAfterDays: number | null;
}

export interface WatchUpdateRequest {
  name?: string;
  status?: WatchStatus;
  scheduleType?: ScheduleType;
  scheduleMinutes?: number;
  summaryTime?: string;
  timeZone?: string;
  countNew?: boolean;
  countChanged?: boolean;
  countRemoved?: boolean;
  stopRule?: StopRule;
  expiresAt?: string | null;
}

export interface SessionClaim {
  watch: Watch;
  leaseToken: string;
}

export interface PreviewResult {
  recordCount: number;
  entityCount: number;
  linkCount: number;
  at: string;
}

export interface PossibleValue {
  value: string;
  displayName?: string;
}

export interface ServiceCondition {
  id: string;
  label: string;
  description?: string;
  mandatory: boolean;
  logicalType: string;
  possibleValues?: PossibleValue[];
  defaultValue?: unknown;
  minValue?: number;
  maxValue?: number;
}

export interface SeedConstraints {
  min?: number;
  max?: number;
}

export interface ConnectorService {
  id: string;
  name?: string;
  description?: string;
  clientConfigType: string;
  valid?: boolean;
  config?: { sections?: { title?: string; conditions: ServiceCondition[] }[] };
  seedConstraints?: SeedConstraints;
}

export interface Connector {
  id: string;
  name: string;
  valid?: boolean;
  services: ConnectorService[];
}

/** The most recent connector query that the user ran, taken from their i2 Connect jobs. */
export interface LastQuery {
  connectorId: string;
  serviceId: string;
  label: string;
  payload: QueryPayload;
  gatewayPayload: QueryPayload;
  summary: string;
  isVisualQuery: boolean;
  resultCount: number | null;
  ranAt: string;
}
