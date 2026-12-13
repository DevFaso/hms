import { Temporal } from 'temporal-polyfill';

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
