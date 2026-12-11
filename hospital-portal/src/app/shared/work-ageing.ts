/** The appointment date is a calendar day in Ouagadougou (UTC), not the viewer's day. */
export function appointmentNeedsReview(
  status: string,
  appointmentDate: string,
  now = new Date(),
): boolean {
  if (!['SCHEDULED', 'CONFIRMED'].includes(status)) return false;
  if (!/^\d{4}-\d{2}-\d{2}$/.test(appointmentDate) || Number.isNaN(now.getTime())) return false;
  const parsed = new Date(`${appointmentDate}T00:00:00Z`);
  if (Number.isNaN(parsed.getTime()) || parsed.toISOString().slice(0, 10) !== appointmentDate)
    return false;
  return appointmentDate < now.toISOString().slice(0, 10);
}
