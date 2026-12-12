import { Temporal } from 'temporal-polyfill';
import { signal } from '@angular/core';

import { isMarkedInstant, markInstant } from './date-utils';

export { markInstant } from './date-utils';

/** The platform default, used in the all-hospitals view and until a hospital's own zone is known. */
export const DEFAULT_HOSPITAL_TIME_ZONE = 'Africa/Ouagadougou';

/**
 * r96 (PR1/T3): the zone every displayed time is read in. Times on screen are the hospital's, not
 * the reader's: a prescription signed at 18:58 in Ouagadougou reads 18:58 from a browser in New
 * York. `ActingCapabilitiesService`, which the shell starts, keeps this signal on the zone of the
 * hospital the session acts at (GET /me/hospital, open to every role); with no hospital selected
 * (the platform view) it is the platform default.
 *
 * A plain signal with no dependency, so the date pipe and the formatting helpers read it without
 * pulling a service (and its HTTP client) into every component test.
 */
export const displayTimeZone = signal<string>(DEFAULT_HOSPITAL_TIME_ZONE);

/**
 * `Intl` options for an INSTANT (a server timestamp, "now") shown in the hospital's zone:
 *
 *     serverInstant(row.signedAt).toLocaleTimeString(locale, inHospitalZone({ hour: '2-digit' }))
 *
 * Not for a calendar date built at local midnight (`new Date(2026, 11, 11)`, a day cell of a
 * calendar): that one is already the day meant, and moving it to another zone can change the day.
 */
export function inHospitalZone(
  options: Intl.DateTimeFormatOptions = {},
): Intl.DateTimeFormatOptions {
  return { ...options, timeZone: displayTimeZone() };
}

/** "Now", as an instant displayed in the hospital's zone (an "updated at" stamp). */
export function hospitalNow(): Date {
  return markInstant(new Date());
}

/** A value that names an instant: a number, or a string that carries its own zone. */
const ZONED = /T\d{2}:\d{2}.*(?:Z|[+-]\d{2}:?\d{2})$/;

/**
 * Whether a displayed value is an instant to read in the hospital's zone when the caller names no
 * zone. A zone-less string keeps the wall time the server sent, and a bare date its day. A `Date`
 * is an instant only when it was read from a server time or stamped by `hospitalNow`
 * (`markInstant`); any other `Date` keeps the reader's clock, as before.
 */
export function readsInHospitalZone(value: unknown): boolean {
  if (typeof value === 'number') return true;
  if (value instanceof Date) return isMarkedInstant(value);
  return typeof value === 'string' && ZONED.test(value);
}

/** An instant as a datetime-local value on the selected hospital's wall clock. */
export function hospitalDateTimeInput(now: Date, timeZone: string): string {
  return Temporal.Instant.fromEpochMilliseconds(now.getTime())
    .toZonedDateTimeISO(timeZone)
    .toPlainDateTime()
    .toString({ smallestUnit: 'minute' });
}

/** Convert a hospital wall clock value to the UTC, zone-less representation used by the API. */
export function hospitalDateTimeToServer(value: string, timeZone: string): string {
  return Temporal.PlainDateTime.from(value)
    .toZonedDateTime(timeZone, { disambiguation: 'reject' })
    .toInstant()
    .toString({ smallestUnit: 'second' })
    .replace(/Z$/, '');
}
