import { serverInstant } from './date-utils';

/** The appointment date is a calendar day in Ouagadougou (UTC), not the viewer's day. */
export function appointmentNeedsReview(
  status: string,
  appointmentDate: string,
  now = new Date(),
): boolean {
  if (!['SCHEDULED', 'CONFIRMED'].includes(status)) return false;
  if (!/^\d{4}-\d{2}-\d{2}$/.test(appointmentDate) || Number.isNaN(now.getTime())) return false;
  const [year, month, day] = appointmentDate.split('-').map(Number);
  const parsed = new Date(`${appointmentDate}T00:00:00Z`);
  if (
    Number.isNaN(parsed.getTime()) ||
    parsed.getUTCFullYear() !== year ||
    parsed.getUTCMonth() !== month - 1 ||
    parsed.getUTCDate() !== day
  )
    return false;
  return parsed.getTime() < Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate());
}
export const WORK_AGEING = {
  visitHours: 24,
  daysDisplayHours: 48,
  statResultMinutes: 60,
  stockCountDays: 7,
  labourObservationHours: 4,
} as const;

/** Only report a missing observation when the available history is complete. */
export function labourNeedsReview(
  admittedAt: string,
  observations: readonly string[],
  now = new Date(),
): boolean {
  if (Number.isNaN(now.getTime())) return false;
  const times = [admittedAt, ...observations].map((value) => serverInstant(value).getTime());
  if (times.some((time) => !Number.isFinite(time))) return false;
  return now.getTime() - Math.max(...times) > WORK_AGEING.labourObservationHours * 60 * 60 * 1000;
}

export function elapsedWholeMinutes(since: string | null, now = new Date()): number | null {
  if (!since || Number.isNaN(now.getTime())) return null;
  const elapsed = now.getTime() - serverInstant(since).getTime();
  return Number.isFinite(elapsed) && elapsed >= 0 ? Math.floor(elapsed / 60000) : null;
}

export function stockCountNeedsReview(
  status: string,
  recordedAt: string | null,
  now = new Date(),
): boolean {
  if (status !== 'PENDING' || !recordedAt || Number.isNaN(now.getTime())) return false;
  const elapsed = now.getTime() - serverInstant(recordedAt).getTime();
  return Number.isFinite(elapsed) && elapsed > WORK_AGEING.stockCountDays * 24 * 60 * 60 * 1000;
}

/** Provisional display threshold; the result's release state is unchanged. */
export function statResultNeedsReview(
  priority: string | null | undefined,
  createdAt: string | null | undefined,
  now = new Date(),
): boolean {
  if (priority !== 'STAT' || !createdAt || Number.isNaN(now.getTime())) return false;
  const elapsed = now.getTime() - serverInstant(createdAt).getTime();
  return Number.isFinite(elapsed) && elapsed > WORK_AGEING.statResultMinutes * 60 * 1000;
}

/** Older open visits need review; the indicator does not close the encounter. */
export function visitNeedsReview(arrival: string | null, now = new Date()): boolean {
  if (!arrival || Number.isNaN(now.getTime())) return false;
  const elapsed = now.getTime() - serverInstant(arrival).getTime();
  return Number.isFinite(elapsed) && elapsed > WORK_AGEING.visitHours * 60 * 60 * 1000;
}
