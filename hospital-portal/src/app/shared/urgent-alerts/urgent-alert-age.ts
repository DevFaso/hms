import { displayDate } from '../pipes/date-time.pipe';
import { currentLocale } from '../i18n/app-locale';
import { serverInstant } from '../date-utils';

/** The roles an urgent alert of the escalation ladder is filed to (GET /urgent-alerts/mine and /patients). */
export const URGENT_ALERT_READER_ROLES = [
  'ROLE_DOCTOR',
  'ROLE_PHYSICIAN',
  'ROLE_SURGEON',
  'ROLE_NURSE',
  'ROLE_MIDWIFE',
  'ROLE_LAB_DIRECTOR',
];

/**
 * QA R117-I-03: who may have an urgent alert of their own (GET /urgent-alerts/mine). The blood bank reads the
 * emergency blood requests filed to it; the marks on other lists (/patients) stay with the clinicians.
 */
export const OWN_URGENT_ALERT_ROLES = [
  ...URGENT_ALERT_READER_ROLES,
  'ROLE_LAB_SCIENTIST',
  'ROLE_LAB_TECHNICIAN',
  'ROLE_LAB_MANAGER',
];

/** How long an alert has waited, as a translation key and its parameters. */
export interface UrgentAlertAge {
  key: string;
  params: { minutes: number; hours: number; days?: number; date?: string };
}

/**
 * QA D4101 (r81): the age of the oldest unacknowledged alert, from the server's zone-less UTC time. Under an hour
 * it is given in minutes, then in hours and minutes; null when there is no time to read.
 */
export function urgentAlertAge(
  raisedAt: string | null | undefined,
  now: Date,
): UrgentAlertAge | null {
  if (!raisedAt) return null;
  const raised = serverInstant(raisedAt);
  if (Number.isNaN(raised.getTime())) return null;
  const total = Math.max(0, Math.floor((now.getTime() - raised.getTime()) / 60000));
  if (total >= 48 * 60) {
    return {
      key: 'URGENT_ALERTS.AGE_DAYS',
      params: {
        days: Math.floor(total / 1440),
        hours: Math.floor((total % 1440) / 60),
        minutes: total % 60,
        date: displayDate(raised, currentLocale()),
      },
    };
  }
  const hours = Math.floor(total / 60);
  const minutes = total % 60;
  return {
    key: hours > 0 ? 'URGENT_ALERTS.AGE_HOURS' : 'URGENT_ALERTS.AGE_MINUTES',
    params: { minutes, hours },
  };
}
