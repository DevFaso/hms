import { LabQcEvent } from '../../services/lab.service';
import { serverInstant } from '../../shared/date-utils';
import { inHospitalZone } from '../../shared/hospital-clock';
import { currentLocale, formatDecimal, frenchFirst } from '../../shared/i18n/app-locale';

/**
 * r96 (QC3): the Levey-Jennings geometry, shared by the QC dashboard and the approval queue.
 *
 * Every coordinate is a percentage of the plot area (0 = left/top, 100 = right/bottom), so the
 * chart fills whatever width its card has while its text keeps its real size. The Y domain is
 * taken from the control limits AND the runs, with a margin: a run far outside ±3 SD is still
 * inside the plot, and neither a limit line nor a point is cut at the edge.
 */

/** The plot's height on screen, in CSS pixels (the width is the card's). */
export const LJ_PLOT_HEIGHT_PX = 220;

/** Share of the Y range left free above the highest and below the lowest mark. */
const Y_MARGIN = 0.08;
/** Points keep clear of the left and right edges of the plot. */
const X_INSET = 4;
/** Two Y labels closer than this (CSS pixels) would overlap. */
const MIN_LABEL_GAP_PX = 14;

export type LjZone = 'ok' | 'warn' | 'fail';
export type LjBandZone = 'ok' | 'near' | 'warn' | 'reject';
export type LjLineKind = 'mean' | 'sd1' | 'sd2' | 'sd3';
export type LjAnchor = 'start' | 'middle' | 'end';

export interface LjPoint {
  x: number;
  y: number;
  zone: LjZone;
  title: string;
}

export interface LjBand {
  y: number;
  height: number;
  zone: LjBandZone;
}

export interface LjLine {
  y: number;
  kind: LjLineKind;
}

export interface LjSegment {
  x1: number;
  y1: number;
  x2: number;
  y2: number;
}

export interface LjGroup {
  level: string;
  mean: number;
  sd: number;
  points: LjPoint[];
  segments: LjSegment[];
  lines: LjLine[];
  bands: LjBand[];
  yAxisLabels: { y: number; label: string }[];
  xAxisLabels: { x: number; label: string; anchor: LjAnchor }[];
  insufficient: boolean;
}

function insufficientGroup(level: string): LjGroup {
  return {
    level,
    mean: 0,
    sd: 0,
    points: [],
    segments: [],
    lines: [],
    bands: [],
    yAxisLabels: [],
    xAxisLabels: [],
    insufficient: true,
  };
}

function classifyZone(deviation: number): LjZone {
  if (deviation > 2) return 'fail';
  if (deviation > 1) return 'warn';
  return 'ok';
}

function sdPrecision(sd: number): number {
  if (sd < 1) return 3;
  if (sd < 10) return 2;
  return 1;
}

/**
 * The X labels: the first, middle and last run. A day is named once, on its first labelled run;
 * a later labelled run of the same day shows its time instead (« 28 nov. » … « 16:59 »), and one
 * recorded in the same minute as the label before it shows nothing: no label is printed twice.
 */
function xLabels(
  events: LabQcEvent[],
  xOf: (index: number) => number,
): { x: number; label: string; anchor: LjAnchor }[] {
  const n = events.length;
  const picks = [...new Set([0, Math.floor(n / 2), n - 1])];
  const at = (index: number) => serverInstant(events[index].recordedAt);
  const day = (index: number) =>
    frenchFirst(
      at(index).toLocaleDateString(
        currentLocale(),
        inHospitalZone({ month: 'short', day: 'numeric' }),
      ),
      currentLocale(),
    );
  const time = (index: number) =>
    at(index).toLocaleTimeString(
      currentLocale(),
      inHospitalZone({ hour: '2-digit', minute: '2-digit' }),
    );
  const anchorOf = (index: number): LjAnchor => {
    if (n === 1) return 'middle';
    if (index === 0) return 'start';
    return index === n - 1 ? 'end' : 'middle';
  };

  const labels: { x: number; label: string; anchor: LjAnchor }[] = [];
  let lastDay: string | null = null;
  let lastTime: string | null = null;
  for (const index of picks) {
    const itsDay = day(index);
    const itsTime = time(index);
    if (itsDay !== lastDay) {
      labels.push({ x: xOf(index), label: itsDay, anchor: anchorOf(index) });
    } else if (itsTime !== lastTime) {
      labels.push({ x: xOf(index), label: itsTime, anchor: anchorOf(index) });
    }
    lastDay = itsDay;
    lastTime = itsTime;
  }
  return labels;
}

/** One chart per control level that has runs, low control first. */
export function buildLeveyJenningsGroups(events: LabQcEvent[]): LjGroup[] {
  const groups: LjGroup[] = [];

  for (const level of ['LOW_CONTROL', 'HIGH_CONTROL'] as const) {
    const levelEvents = events
      .filter((e) => e.qcLevel === level)
      .sort(
        (a, b) => serverInstant(a.recordedAt).getTime() - serverInstant(b.recordedAt).getTime(),
      );
    if (levelEvents.length === 0) continue;

    // r63 D2304: the director's target (snapshotted on the latest run) is the chart's centre and
    // spread when set; otherwise the runs' own statistics.
    const latest = levelEvents[levelEvents.length - 1];
    const hasTarget = latest.targetMean != null && (latest.targetSd ?? 0) > 0;
    const rejected = (run: LabQcEvent) => run.passed === false && run.evaluable !== false;
    const sample = levelEvents.filter((run) => !rejected(run)).map((run) => run.measuredValue);
    if (!hasTarget && sample.length < 3) {
      groups.push(insufficientGroup(level));
      continue;
    }

    const values = levelEvents.map((e) => e.measuredValue);
    const ownMean = hasTarget ? 0 : sample.reduce((a, b) => a + b, 0) / sample.length;
    const variance = hasTarget
      ? 0
      : sample.reduce((a, v) => a + (v - ownMean) ** 2, 0) / sample.length;
    const mean = hasTarget ? (latest.targetMean as number) : ownMean;
    const sd = hasTarget ? (latest.targetSd as number) : Math.sqrt(variance);
    if (sd === 0) {
      groups.push(insufficientGroup(level));
      continue;
    }

    const n = levelEvents.length;
    const lowest = Math.min(mean - 3 * sd, ...values);
    const highest = Math.max(mean + 3 * sd, ...values);
    const margin = (highest - lowest) * Y_MARGIN;
    const top = highest + margin;
    const span = highest - lowest + 2 * margin;
    const yOf = (value: number) => ((top - value) / span) * 100;
    const xOf = (index: number) => (n > 1 ? X_INSET + (index / (n - 1)) * (100 - 2 * X_INSET) : 50);

    const limit = (k: number) => yOf(mean + k * sd);
    const edges = [0, limit(3), limit(2), limit(1), limit(-1), limit(-2), limit(-3), 100];
    const zones: LjBandZone[] = ['reject', 'warn', 'near', 'ok', 'near', 'warn', 'reject'];
    const bands: LjBand[] = zones.map((zone, i) => ({
      y: edges[i],
      height: edges[i + 1] - edges[i],
      zone,
    }));

    const lines: LjLine[] = [
      { y: limit(0), kind: 'mean' },
      { y: limit(1), kind: 'sd1' },
      { y: limit(-1), kind: 'sd1' },
      { y: limit(2), kind: 'sd2' },
      { y: limit(-2), kind: 'sd2' },
      { y: limit(3), kind: 'sd3' },
      { y: limit(-3), kind: 'sd3' },
    ];

    const points: LjPoint[] = levelEvents.map((e, i) => {
      const when = frenchFirst(
        serverInstant(e.recordedAt).toLocaleString(
          currentLocale(),
          inHospitalZone({
            month: 'short',
            day: 'numeric',
            year: 'numeric',
            hour: '2-digit',
            minute: '2-digit',
          }),
        ),
        currentLocale(),
      );
      return {
        x: xOf(i),
        y: yOf(e.measuredValue),
        zone: rejected(e) ? 'fail' : classifyZone(Math.abs(e.measuredValue - mean) / sd),
        title: `${when} | ${formatDecimal(e.measuredValue, 3)}`,
      };
    });

    const segments: LjSegment[] = points
      .slice(1)
      .map((p, i) => ({ x1: points[i].x, y1: points[i].y, x2: p.x, y2: p.y }));

    // A run far outside the limits squeezes the ±SD lines together: label only the lines that
    // are far enough apart to be read.
    const f = (value: number) => formatDecimal(value, sdPrecision(sd));
    const sdGapPx = ((limit(0) - limit(1)) / 100) * LJ_PLOT_HEIGHT_PX;
    const yAxisLabels = [{ y: limit(0), label: `X̅ ${f(mean)}` }];
    if (3 * sdGapPx >= MIN_LABEL_GAP_PX) {
      yAxisLabels.push(
        { y: limit(3), label: `+3s (${f(mean + 3 * sd)})` },
        { y: limit(-3), label: `-3s (${f(mean - 3 * sd)})` },
      );
    }
    if (sdGapPx >= MIN_LABEL_GAP_PX) {
      yAxisLabels.push(
        { y: limit(2), label: '+2s' },
        { y: limit(1), label: '+1s' },
        { y: limit(-1), label: '-1s' },
        { y: limit(-2), label: '-2s' },
      );
    }

    groups.push({
      level,
      mean,
      sd,
      points,
      segments,
      lines,
      bands,
      yAxisLabels,
      xAxisLabels: xLabels(levelEvents, xOf),
      insufficient: false,
    });
  }

  return groups;
}
