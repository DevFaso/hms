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
} as const;

/** Older open visits need review; the indicator does not close the encounter. */
export function visitNeedsReview(arrival: string | null, now = new Date()): boolean {
  if (!arrival || Number.isNaN(now.getTime())) return false;
  const elapsed = now.getTime() - serverInstant(arrival).getTime();
  return Number.isFinite(elapsed) && elapsed > WORK_AGEING.visitHours * 60 * 60 * 1000;
}
