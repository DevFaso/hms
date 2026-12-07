/** Only this server-owned self-read shape is rephrased; every row remains in the activity trail. */
export function isPatientImagingSelfRead(description: string | null | undefined): boolean {
  return /^Imaging reports of patient [0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12} read on the patient portal \(\d+ studies\)$/.test(
    description ?? '',
  );
}

interface ActivityShape {
  eventDescription?: string | null;
  eventType?: string | null;
  entityType?: string | null;
  status?: string | null;
  hospitalName?: string | null;
  ipAddress?: string | null;
  details?: string | null;
}
/** Consecutive identical self-read events can share a disclosure; every original row remains reachable. */
export function patientActivityGroups<T extends ActivityShape>(
  rows: readonly T[],
  patientOnly: boolean,
): { event: T; repeats: T[] }[] {
  const groups: { event: T; repeats: T[] }[] = [];
  const key = (row: T): string | null =>
    patientOnly &&
    row.eventType === 'DATA_ACCESS' &&
    row.entityType === 'IMAGING_REPORT' &&
    isPatientImagingSelfRead(row.eventDescription)
      ? JSON.stringify([
          row.eventDescription,
          row.status,
          row.hospitalName,
          row.ipAddress,
          row.details,
        ])
      : null;
  let previous: string | null = null;
  for (const row of rows) {
    const current = key(row);
    if (current !== null && current === previous) groups[groups.length - 1].repeats.push(row);
    else groups.push({ event: row, repeats: [] });
    previous = current;
  }
  return groups;
}
