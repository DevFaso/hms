import { ChartReviewMedication } from '../../services/chart-review.service';
import { serverInstant } from '../../shared/date-utils';
import { displayTimeZone } from '../../shared/hospital-clock';

/**
 * Statuses of a prescription that is not in force: a proposal not yet signed, or one withdrawn or
 * refused. Mirrors `PrescriptionStatus.isInForce` on the server; every other status is a signed
 * prescription on its way to, or already with, the patient.
 */
const NOT_IN_FORCE: ReadonlySet<string> = new Set([
  'DRAFT',
  'PENDING_SIGNATURE',
  'CANCELLED',
  'DISCONTINUED',
  'PARTNER_REJECTED',
]);

const DAY_MS = 86_400_000;

/**
 * The calendar day an instant falls on in the hospital's zone, as a count of days (UTC midnights
 * of that day, so adding a duration is plain day arithmetic with no daylight-saving drift). The
 * reader's own zone plays no part: a prescription is judged on the hospital's calendar (#1615 review).
 */
export function hospitalDay(instant: Date, timeZone: string = displayTimeZone()): number {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(instant);
  const part = (type: string) => Number(parts.find((p) => p.type === type)?.value);
  return Date.UTC(part('year'), part('month') - 1, part('day')) / DAY_MS;
}

/** A duration the prescriber wrote as a count and a unit (« 5 jours », "2 weeks", « 1 mes »). */
const DURATION = /^(\d{1,4})\s*([a-zñíéû]+)\.?$/i;

const UNIT_DAYS: readonly [RegExp, number][] = [
  [/^(j|jour|jours|day|days|d|dia|dias|día|días)$/i, 1],
  [/^(sem|semaine|semaines|week|weeks|wk|wks|semana|semanas)$/i, 7],
  [/^(mois|month|months|mes|meses)$/i, 30],
  [/^(an|ans|year|years|año|años)$/i, 365],
];

/** The treatment's length in days, or null when the text is not a plain count and unit. */
export function durationDays(duration: string | null | undefined): number | null {
  const match = DURATION.exec((duration ?? '').trim());
  if (!match) return null;
  const unit = UNIT_DAYS.find(([words]) => words.test(match[2]));
  return unit ? Number(match[1]) * unit[1] : null;
}

/**
 * QA R96-N5: a medication the patient is on now. The prescription is in force (signed, not
 * cancelled, discontinued or refused) and its treatment has not run out: the day it was
 * prescribed plus its duration is today or later. A duration that is not a plain count and
 * unit (« en continu », free text) has no known end, so the medication stays listed.
 */
export function isActiveMedication(
  medication: Pick<ChartReviewMedication, 'status' | 'createdAt' | 'duration'>,
  now: Date = new Date(),
): boolean {
  const status = (medication.status ?? '').toUpperCase();
  if (!status || NOT_IN_FORCE.has(status)) return false;
  const days = durationDays(medication.duration);
  if (days === null || !medication.createdAt) return true;
  const start = serverInstant(medication.createdAt);
  if (Number.isNaN(start.getTime())) return true;
  return hospitalDay(start) + days >= hospitalDay(now);
}
