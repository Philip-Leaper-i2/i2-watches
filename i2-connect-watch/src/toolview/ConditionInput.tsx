import type { ServiceCondition } from './types';

/** Logical types that the form can collect values for. */
const SUPPORTED_TYPES = new Set([
  'SINGLE_LINE_STRING',
  'MULTIPLE_LINE_STRING',
  'SELECTED_FROM',
  'SUGGESTED_FROM',
  'BOOLEAN',
  'INTEGER',
  'DOUBLE',
  'DECIMAL',
  'DATE',
  'TIME',
]);

export function isSupportedCondition(condition: ServiceCondition) {
  return SUPPORTED_TYPES.has(condition.logicalType);
}

export type FormValue = string | boolean;

export function initialValue(condition: ServiceCondition): FormValue {
  if (condition.logicalType === 'BOOLEAN') {
    return condition.defaultValue === undefined ? false : Boolean(condition.defaultValue);
  }
  return condition.defaultValue === undefined || condition.defaultValue === null
    ? ''
    : String(condition.defaultValue);
}

/** Converts a form value to the value that i2 Connect expects, or undefined if it is empty. */
export function toConditionValue(condition: ServiceCondition, value: FormValue): unknown {
  if (condition.logicalType === 'BOOLEAN') {
    return Boolean(value);
  }
  const text = String(value).trim();
  if (text === '') {
    return undefined;
  }
  switch (condition.logicalType) {
    case 'INTEGER':
      return Number.parseInt(text, 10);
    case 'DOUBLE':
      return Number.parseFloat(text);
    case 'TIME':
      return text.length === 5 ? `${text}:00` : text;
    default:
      return text;
  }
}

/** Returns a problem with the value, or undefined if it is valid. */
export function validateCondition(
  condition: ServiceCondition,
  value: FormValue
): string | undefined {
  if (!isSupportedCondition(condition)) {
    return condition.mandatory ? `${condition.label} cannot be set in a watch.` : undefined;
  }
  const converted = toConditionValue(condition, value);
  if (converted === undefined) {
    return condition.mandatory ? `${condition.label} is required.` : undefined;
  }
  if (condition.logicalType === 'INTEGER' || condition.logicalType === 'DOUBLE') {
    const n = converted as number;
    if (Number.isNaN(n)) {
      return `${condition.label} must be a number.`;
    }
    if (condition.minValue !== undefined && n < condition.minValue) {
      return `${condition.label} must be at least ${condition.minValue}.`;
    }
    if (condition.maxValue !== undefined && n > condition.maxValue) {
      return `${condition.label} must be at most ${condition.maxValue}.`;
    }
  }
  return undefined;
}

interface Props {
  condition: ServiceCondition;
  value: FormValue;
  onChange: (value: FormValue) => void;
}

export function ConditionInput({ condition, value, onChange }: Props) {
  const id = `condition-${condition.id}`;
  const label = (
    <label htmlFor={id}>
      {condition.label}
      {condition.mandatory && <span className="tv-required"> *</span>}
    </label>
  );
  const title = condition.description;

  if (!isSupportedCondition(condition)) {
    return (
      <div className="tv-field">
        {label}
        <p className="tv-hint">This kind of value cannot be set in a watch.</p>
      </div>
    );
  }

  switch (condition.logicalType) {
    case 'BOOLEAN':
      return (
        <div className="tv-field tv-check">
          <input
            id={id}
            type="checkbox"
            checked={Boolean(value)}
            onChange={(e) => onChange(e.target.checked)}
          />
          {label}
        </div>
      );
    case 'SELECTED_FROM':
      return (
        <div className="tv-field">
          {label}
          <select
            id={id}
            title={title}
            value={String(value)}
            onChange={(e) => onChange(e.target.value)}
          >
            {!condition.mandatory && <option value="">–</option>}
            {condition.mandatory && value === '' && <option value="">Choose…</option>}
            {condition.possibleValues?.map((p) => (
              <option key={p.value} value={p.value}>
                {p.displayName ?? p.value}
              </option>
            ))}
          </select>
        </div>
      );
    case 'MULTIPLE_LINE_STRING':
      return (
        <div className="tv-field tv-wide">
          {label}
          <textarea
            id={id}
            title={title}
            rows={3}
            value={String(value)}
            onChange={(e) => onChange(e.target.value)}
          />
        </div>
      );
    default: {
      const listId = condition.logicalType === 'SUGGESTED_FROM' ? `${id}-list` : undefined;
      return (
        <div className="tv-field">
          {label}
          <input
            id={id}
            title={title}
            list={listId}
            type={inputType(condition.logicalType)}
            step={
              condition.logicalType === 'DOUBLE' || condition.logicalType === 'DECIMAL'
                ? 'any'
                : undefined
            }
            min={condition.minValue}
            max={condition.maxValue}
            value={String(value)}
            onChange={(e) => onChange(e.target.value)}
          />
          {listId && (
            <datalist id={listId}>
              {condition.possibleValues?.map((p) => (
                <option key={p.value} value={p.value}>
                  {p.displayName}
                </option>
              ))}
            </datalist>
          )}
        </div>
      );
    }
  }
}

function inputType(logicalType: string) {
  switch (logicalType) {
    case 'INTEGER':
    case 'DOUBLE':
      return 'number';
    case 'DATE':
      return 'date';
    case 'TIME':
      return 'time';
    default:
      return 'text';
  }
}
