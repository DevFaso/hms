import { LabResultSummary } from '../../services/patient-portal.service';
import { niceAxis } from '../../lab/shared/result-evolution';
import { serverInstant } from '../../shared/date-utils';

/**
 * The reference-range bar and the trend of a patient's lab result (r95-m item 6).
 * The rule is written once here; the iOS and Android apps follow the same text
 * (the PR that added this file carries the spec). Nothing here grades a value:
 * the colour of a marker or a point is the server's `status`, read as is.
 */

/** How a marker or a point is coloured: the server's flag, never the position. */
export type LabFlagTone = 'normal' | 'low' | 'high' | 'abnormal' | 'critical' | 'none';

const TONES: Record<string, LabFlagTone> = {
  NORMAL: 'normal',
  ABNORMAL_LOW: 'low',
  LOW: 'low',
  ABNORMAL_HIGH: 'high',
  HIGH: 'high',
  ABNORMAL: 'abnormal',
  CRITICAL: 'critical',
};

/** The tone of the server's status; anything that is not a grade (UNKNOWN, QUALITATIVE…) is neutral. */
export function labFlagTone(status: string | null | undefined): LabFlagTone {
  return TONES[(status ?? '').trim().toUpperCase()] ?? 'none';
}

/** A result nothing graded is neutral, whatever its status says (a NORMAL that was never compared). */
function toneOf(lab: LabResultSummary): LabFlagTone {
  return lab.isUngraded ? 'none' : labFlagTone(lab.status);
}

const NUMBER = String.raw`[-+]?\d+(?:[.,]\d+)?`;
const EXACT_NUMBER = new RegExp(`^${NUMBER}$`);
/** `12 - 15.5 g/dL`: the server writes the two limits with a spaced hyphen. */
const TWO_SIDED = new RegExp(String.raw`^(${NUMBER})\s+[-–]\s+(${NUMBER})(?:\s+(\S.*))?$`);
/** `<= 5 mmol/L`, `>= 4`, and the forms a hospital may have typed: `< 5`, `≥ 4`. */
const ONE_SIDED = new RegExp(String.raw`^(<=|>=|<|>|≤|≥)\s*(${NUMBER})(?:\s+(\S.*))?$`);

const toNumber = (text: string) => Number(text.replace(',', '.'));

/**
 * One exact number, with a dot or a comma as its decimal mark. A comparator
 * (`<0.5`), a word (`Négatif`), a ratio (`1/64`) or grouped digits are not one:
 * nothing is plotted from a value that had to be interpreted.
 */
export function exactLabNumber(value: string | null | undefined): number | null {
  const raw = (value ?? '').trim();
  return EXACT_NUMBER.test(raw) ? toNumber(raw) : null;
}

/** A numeric reference range: both limits, or only one (a half-open range). */
export interface LabNumericRange {
  low: number | null;
  high: number | null;
  /** The unit written after the limits, or '' when the range states none. */
  unit: string;
}

/**
 * The limits written in the server's reference text, or null when the text is
 * not a numeric range (an expected answer such as « Négatif », or nothing).
 */
export function parseLabReferenceRange(text: string | null | undefined): LabNumericRange | null {
  const raw = (text ?? '').trim();
  const both = TWO_SIDED.exec(raw);
  if (both) {
    const low = toNumber(both[1]);
    const high = toNumber(both[2]);
    return high > low ? { low, high, unit: (both[3] ?? '').trim() } : null;
  }
  const one = ONE_SIDED.exec(raw);
  if (!one) return null;
  const bound = toNumber(one[2]);
  const unit = (one[3] ?? '').trim();
  return one[1].startsWith('<') || one[1] === '≤'
    ? { low: null, high: bound, unit }
    : { low: bound, high: null, unit };
}

/**
 * The numeric range a released result can be drawn against: the one the server
 * sent, unless the server says the value was not compared with it, or the range
 * and the result each state a unit and the two differ.
 */
export function comparableLabRange(lab: LabResultSummary): LabNumericRange | null {
  if (lab.isPending || lab.rangeNotComparable) return null;
  const range = parseLabReferenceRange(lab.referenceRange);
  if (!range) return null;
  const unit = (lab.unit ?? '').trim();
  if (range.unit && unit && range.unit.toLowerCase() !== unit.toLowerCase()) return null;
  return range;
}

const clamp = (fraction: number) => Math.min(1, Math.max(0, fraction));

export interface LabRangeBar {
  low: number | null;
  high: number | null;
  /** Where the value sits on the track, 0 (left edge) to 1 (right edge). */
  position: number;
  /** The shaded in-range part of the track, as fractions of its width. */
  bandStart: number;
  bandEnd: number;
  /** The value is beyond the track: the marker sits at the edge. */
  clipped: boolean;
  tone: LabFlagTone;
}

/**
 * The bar of a released result with one exact number and a numeric range, else
 * null (the text range stays, no bar).
 *
 * Two limits: the track is three equal thirds, one range-width below the low
 * limit, the range, one range-width above the high limit; the range is the
 * middle third. One limit: the limit is the centre of the track and half the
 * track is the size of the limit (1 when the limit is 0); the in-range half is
 * shaded and stays open at its outer end.
 */
export function labRangeBar(lab: LabResultSummary): LabRangeBar | null {
  const value = exactLabNumber(lab.result);
  const range = comparableLabRange(lab);
  if (value === null || !range) return null;
  const tone = toneOf(lab);
  const { low, high } = range;
  let raw: number;
  let bandStart: number;
  let bandEnd: number;
  if (low !== null && high !== null) {
    raw = ((value - low) / (high - low) + 1) / 3;
    bandStart = 1 / 3;
    bandEnd = 2 / 3;
  } else {
    const bound = (low ?? high) as number;
    raw = 0.5 + (value - bound) / (2 * (Math.abs(bound) || 1));
    bandStart = high === null ? 0.5 : 0;
    bandEnd = high === null ? 1 : 0.5;
  }
  if (!Number.isFinite(raw)) return null;
  return {
    low,
    high,
    position: clamp(raw),
    bandStart,
    bandEnd,
    clipped: raw < 0 || raw > 1,
    tone,
  };
}

/** The most points one trend shows: the selected result and the nine before it. */
export const LAB_TREND_MAX_POINTS = 10;

export interface LabTrendPoint {
  id: string;
  value: number;
  /** The value as the laboratory recorded it, for display. */
  result: string;
  /** The date the point is placed and labelled with, as the server sent it. */
  date: string;
  time: number;
  status: string;
  /** Released but graded by nothing: labelled « to discuss », never with a grade. */
  ungraded: boolean;
  /** QA D1016: the laboratory corrected this result after releasing it. */
  corrected: boolean;
  tone: LabFlagTone;
}

export interface LabTrend {
  /** Oldest first; the selected result is the last one. */
  points: LabTrendPoint[];
  unit: string;
  /** The selected result's own range, shaded behind the points; null when it has none. */
  band: { low: number | null; high: number | null } | null;
}

/** The date a result is placed with: when it was collected, else when it was resulted. */
function trendDate(lab: LabResultSummary): string {
  return lab.collectedDate || lab.resultedAt || '';
}

function trendPoint(lab: LabResultSummary): LabTrendPoint | null {
  if (lab.isPending) return null;
  const value = exactLabNumber(lab.result);
  const date = trendDate(lab);
  const time = date ? serverInstant(date).getTime() : NaN;
  if (value === null || !Number.isFinite(time)) return null;
  return {
    id: lab.id,
    value,
    result: lab.result,
    date,
    time,
    status: lab.status,
    ungraded: lab.isUngraded === true,
    corrected: lab.corrected === true,
    tone: toneOf(lab),
  };
}

const trimmed = (text: string | null | undefined) => (text ?? '').trim();

/**
 * The history was cut short (older results exist that were not read) and the
 * selected result is dated at or before the oldest one read: its earlier
 * results are missing, so no trend is drawn from what is left.
 */
export function labTrendBeyondHistory(
  selected: LabResultSummary,
  history: { items: LabResultSummary[]; truncated: boolean },
): boolean {
  if (!history.truncated) return false;
  const date = trendDate(selected);
  const time = date ? serverInstant(date).getTime() : NaN;
  if (!Number.isFinite(time)) return false;
  let oldest = Infinity;
  for (const row of history.items) {
    if (row.id === selected.id) continue;
    const rowDate = trendDate(row);
    const rowTime = rowDate ? serverInstant(rowDate).getTime() : NaN;
    if (Number.isFinite(rowTime) && rowTime < oldest) oldest = rowTime;
  }
  return time <= oldest;
}

export interface LabTrendAxis {
  min: number;
  max: number;
  decimals: number;
  ticks: number[];
}

/**
 * An axis built around the values themselves, for when no round one exists:
 * equal values get a margin of a tenth of the value (1 when the value is 0),
 * so a point is never drawn off the chart.
 */
export function fallbackTrendAxis(values: number[]): LabTrendAxis {
  let min = Math.min(...values);
  let max = Math.max(...values);
  if (!(max > min)) {
    const pad = Math.abs(min) * 0.1 || 1;
    max = min + pad;
    min -= pad;
  }
  return { min, max, decimals: 2, ticks: [min, max] };
}

/** The value axis of a trend: round ticks covering the points and the limits of the shaded range. */
export function labTrendAxis(trend: LabTrend, round: typeof niceAxis = niceAxis): LabTrendAxis {
  const values = trend.points.map((p) => p.value);
  if (trend.band?.low != null) values.push(trend.band.low);
  if (trend.band?.high != null) values.push(trend.band.high);
  return round(Math.min(...values), Math.max(...values)) ?? fallbackTrendAxis(values);
}

/**
 * The trend that ends at `selected`: the patient's released results with the
 * same test code and the same unit, each one exact number with a date, dated
 * at or before the selected one; oldest first, the last ten. Null when the
 * selected result cannot be a point itself, has no test code, or fewer than
 * two points remain.
 *
 * `visible` is every result the patient can see (all pages). A result in
 * another unit is left out: two units are never drawn on one chart.
 */
export function labTrend(selected: LabResultSummary, visible: LabResultSummary[]): LabTrend | null {
  const code = trimmed(selected.testCode);
  const last = trendPoint(selected);
  if (!code || !last) return null;
  const unit = trimmed(selected.unit);
  const seen = new Set<string>([selected.id]);
  const earlier: LabTrendPoint[] = [];
  for (const row of visible) {
    if (seen.has(row.id) || trimmed(row.testCode) !== code || trimmed(row.unit) !== unit) continue;
    seen.add(row.id);
    const point = trendPoint(row);
    if (point && point.time <= last.time) earlier.push(point);
  }
  earlier.sort((a, b) => a.time - b.time || a.id.localeCompare(b.id));
  const points = [...earlier, last].slice(-LAB_TREND_MAX_POINTS);
  if (points.length < 2) return null;
  const range = comparableLabRange(selected);
  return { points, unit, band: range ? { low: range.low, high: range.high } : null };
}
