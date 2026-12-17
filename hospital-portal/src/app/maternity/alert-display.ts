/**
 * QA R105-05: how a maternity row shows its alerts. The partograph showed one « Progression »
 * badge per alert, so a row with the alert line and the action line crossed carried two identical
 * badges, and what each one meant (« dilatation 5 cm, 2 h derrière la ligne d'alerte ») was only in
 * a tooltip, which a phone or a keyboard never shows. The postpartum observations did the same.
 * Now, as the newborn assessments already did (QA D2581): one chip per kind of alert at its most
 * severe level, then every alert's own sentence as text, most severe first.
 */
export interface DisplayableAlert {
  type: string;
  severity: string;
  message?: string | null;
}

const RANK: Record<string, number> = { URGENT: 0, CAUTION: 1, INFO: 2 };

function rank(severity: string): number {
  return RANK[severity] ?? 3;
}

/** One chip per alert type, at that type's most severe alert; most severe first. */
export function alertChips(
  alerts: readonly DisplayableAlert[] | null | undefined,
): { type: string; severity: string }[] {
  const byType = new Map<string, string>();
  for (const alert of alerts ?? []) {
    if (!alert.type) continue;
    const current = byType.get(alert.type);
    if (!current || rank(alert.severity) < rank(current)) byType.set(alert.type, alert.severity);
  }
  return [...byType.entries()]
    .map(([type, severity]) => ({ type, severity }))
    .sort((x, y) => rank(x.severity) - rank(y.severity));
}

/** Every alert that has a sentence, most severe first (the server's order kept within a level). */
export function alertsToRead<T extends DisplayableAlert>(
  alerts: readonly T[] | null | undefined,
): T[] {
  return (alerts ?? [])
    .filter((alert) => !!alert.message?.trim())
    .map((alert, index) => ({ alert, index }))
    .sort((x, y) => rank(x.alert.severity) - rank(y.alert.severity) || x.index - y.index)
    .map(({ alert }) => alert);
}

/** The colour of a chip or sentence: red for urgent, amber for caution, plain otherwise. */
export function alertSeverityClass(severity: string): string {
  if (severity === 'URGENT') return 'risk-badge risk-high';
  if (severity === 'CAUTION') return 'risk-badge risk-moderate';
  return 'risk-badge risk-low';
}
