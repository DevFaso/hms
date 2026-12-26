/**
 * Per-channel outcome of an activation email/SMS attempt, reported by the
 * backend on registration and resend responses. Before this existed a dead
 * mail/SMS transport looked exactly like a successful registration.
 */
export interface NotificationDeliveryStatus {
  channel: 'EMAIL' | 'SMS';
  purpose?: 'ACTIVATION' | 'CREDENTIALS' | 'WELCOME' | 'EMAIL_CHANGE_CODE' | 'EMAIL_CHANGE_NOTICE';
  /**
   * QUEUED: an email accepted into the outbox, which the server sends within
   * seconds and retries; mail is never sent on the request itself. SENT: an
   * SMS handed to the carrier.
   */
  outcome:
    | 'SENT'
    | 'QUEUED'
    | 'FAILED'
    | 'NOT_CONFIGURED'
    | 'MOCKED'
    | 'NO_CONTACT'
    // QA r117: SMS only — the provider gave no usable answer; the message may or may not have left.
    | 'UNKNOWN'
    // QA D1842: SMS only — this environment's recipient allowlist (dev, uat)
    // does not list the number. Not a transport failure.
    | 'RECIPIENT_NOT_ALLOWED';
  target?: string;
  detail?: string;
}

/**
 * NO_CONTACT is informational (a phone-first patient simply has no email);
 * only these mean an activation message someone expected went nowhere.
 */
const PROBLEM_OUTCOMES: readonly string[] = [
  'FAILED',
  'NOT_CONFIGURED',
  'MOCKED',
  'RECIPIENT_NOT_ALLOWED',
  'UNKNOWN',
];

/** i18n keys (deduplicated) for every message that did NOT reach the person. */
export function deliveryWarningKeys(
  report: NotificationDeliveryStatus[] | null | undefined,
): string[] {
  if (!report?.length) return [];
  const keys = new Set<string>();
  // Tracked separately from `keys`: a CREDENTIALS or WELCOME problem says
  // nothing about whether the activation itself has a route, and using an
  // empty key set as the trigger let exactly those keys mask the case below.
  let activationProblemReported = false;
  for (const r of report) {
    if (!PROBLEM_OUTCOMES.includes(r.outcome)) continue;
    if ((r.purpose ?? 'ACTIVATION') === 'ACTIVATION') activationProblemReported = true;
    // Purpose-specific wording: a failed WELCOME mail next to a delivered
    // activation email must not read as "activation email failed".
    if (r.purpose === 'WELCOME') {
      keys.add('DELIVERY.WELCOME_EMAIL_FAILED');
    } else if (r.purpose === 'CREDENTIALS') {
      keys.add('DELIVERY.CREDENTIALS_NOT_DELIVERED');
    } else if (r.channel === 'EMAIL') {
      keys.add(r.outcome === 'FAILED' ? 'DELIVERY.EMAIL_FAILED' : 'DELIVERY.EMAIL_NOT_CONFIGURED');
    } else {
      keys.add(smsWarningKey(r.outcome));
    }
  }
  // A report made entirely of NO_CONTACT rows produces no key above — each
  // row is individually unremarkable ("this patient has no email") while
  // together they mean the account has no way in at all: created inactive,
  // confirmation code sitting in the database. Warn whenever nothing proves
  // an activation went out and nothing already said why.
  //
  // The message states only that, never a cause: a swallowed
  // sendNotifications failure leaves a report with no ACTIVATION row at all,
  // so "this account has no email or phone" would be wrong for an account
  // that has both.
  if (!activationProblemReported && !hasActivationSent(report)) {
    keys.add('DELIVERY.NO_ACTIVATION_CHANNEL');
  }
  return [...keys];
}

/** QA D1842: a number this environment may not text is not "the SMS failed". */
function smsWarningKey(outcome: NotificationDeliveryStatus['outcome']): string {
  if (outcome === 'FAILED') return 'DELIVERY.SMS_FAILED';
  if (outcome === 'RECIPIENT_NOT_ALLOWED') return 'DELIVERY.SMS_RECIPIENT_NOT_ALLOWED';
  // QA r117: neither « sent » nor « failed »: the registrar is told the send is not confirmed.
  if (outcome === 'UNKNOWN') return 'DELIVERY.SMS_UNCONFIRMED';
  return 'DELIVERY.SMS_NOT_CONFIGURED';
}

/** Outcomes that mean the message is on its way: sent (SMS) or queued (email). */
const ON_ITS_WAY: readonly string[] = ['SENT', 'QUEUED'];

/**
 * True only when the report proves an ACTIVATION message went out on the given
 * channel (any channel when omitted): sent, or queued for the mail sweep. An
 * empty report means nothing was attempted — success toasts must not treat
 * that as delivered.
 */
export function hasActivationSent(
  report: NotificationDeliveryStatus[] | null | undefined,
  channel?: 'EMAIL' | 'SMS',
): boolean {
  return !!report?.some(
    (r) =>
      ON_ITS_WAY.includes(r.outcome) &&
      (r.purpose ?? 'ACTIVATION') === 'ACTIVATION' &&
      (!channel || r.channel === channel),
  );
}
