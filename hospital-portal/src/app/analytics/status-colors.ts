/**
 * The colour of each status in the analytics breakdowns. One legend never gives two statuses the
 * same colour, or two that read alike: « Arrivé(e) » and « En attente » were both grey, « Terminé »
 * and « Planifié » two greens. A status missing here falls back to `UNLISTED_STATUS_COLOR`, which no
 * listed status uses; scripts/lib/analytics-status-colors.test.mjs keeps every server status listed.
 */
const hue = {
  teal: 'var(--primary)',
  red: 'var(--danger)',
  amber: 'var(--warning-text)',
  violet: 'var(--accent-violet)',
  blue: 'var(--info-text)',
  slate: 'var(--text-muted)',
  ink: 'var(--text-primary)',
  cyan: '#06b6d4',
  yellow: '#eab308',
  lime: '#65a30d',
  pink: '#db2777',
  rose: '#fda4af',
} as const;

/** A status the page has no colour for: a pale grey that no listed status uses. */
export const UNLISTED_STATUS_COLOR = '#cbd5e1';

export const STATUS_COLORS = {
  appointment: {
    SCHEDULED: hue.blue,
    CONFIRMED: hue.violet,
    CHECKED_IN: hue.cyan,
    IN_PROGRESS: hue.yellow,
    COMPLETED: hue.teal,
    CANCELLED: hue.red,
    NO_SHOW: hue.amber,
    PENDING: hue.slate,
    RESCHEDULED: hue.pink,
    FAILED: hue.rose,
    UNKNOWN: hue.ink,
  },
  encounter: {
    SCHEDULED: hue.blue,
    ARRIVED: hue.cyan,
    TRIAGE: hue.pink,
    WAITING_FOR_PHYSICIAN: hue.amber,
    IN_PROGRESS: hue.yellow,
    AWAITING_RESULTS: hue.violet,
    READY_FOR_DISCHARGE: hue.lime,
    COMPLETED: hue.teal,
    CANCELLED: hue.red,
    LEFT_WITHOUT_BEING_SEEN: hue.slate,
  },
  invoice: {
    DRAFT: hue.slate,
    SENT: hue.blue,
    PARTIALLY_PAID: hue.amber,
    PAID: hue.teal,
    CANCELLED: hue.red,
  },
} as const satisfies Record<string, Record<string, string>>;

export type StatusDomain = keyof typeof STATUS_COLORS;

export function statusColor(domain: StatusDomain, status: string): string {
  const colors: Record<string, string> = STATUS_COLORS[domain];
  return colors[status] ?? UNLISTED_STATUS_COLOR;
}
