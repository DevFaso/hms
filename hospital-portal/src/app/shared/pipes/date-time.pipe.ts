import { formatDate } from '@angular/common';
import { LOCALE_ID, Pipe, PipeTransform, inject } from '@angular/core';
import { serverInstant } from '../date-utils';
import { displayTimeZone, readsInHospitalZone } from '../hospital-clock';

const DISPLAY_FORMATS = {
  date: 'mediumDate',
  tableDate: 'dd/MM/yyyy',
  time: 'shortTime',
  fullDate: 'fullDate',
  longDate: 'longDate',
  month: 'MMM',
  day: 'd',
  monthYear: 'MMM yyyy',
  weekdayShort: 'EEE',
  weekday: 'EEEE',
} as const;
/**
 * `timeToday` (QA DF-01) is the time of a clinical value on a live card: the hour alone while the
 * value is of today at the hospital, and the whole date and time once it is of another day, so a
 * pulse charted five days ago never reads like this morning's.
 */
export type DisplayDateStyle = keyof typeof DISPLAY_FORMATS | 'dateTime' | 'timeToday';

/** Resolve an IANA zone at the instant displayed, including daylight-saving changes. */
function angularTimezone(value: Date | string | number, timezone?: string): string | undefined {
  if (!timezone || !timezone.includes('/')) return timezone;
  // A calendar date is not an instant and must not move to the previous day.
  if (typeof value === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(value)) return undefined;
  const date =
    value instanceof Date ? value : typeof value === 'string' ? serverInstant(value) : new Date(0);
  if (typeof value === 'number') date.setTime(value);
  const offset = new Intl.DateTimeFormat('en-US', {
    timeZone: timezone,
    timeZoneName: 'longOffset',
  })
    .formatToParts(date)
    .find((part) => part.type === 'timeZoneName')?.value;
  if (offset === 'GMT' || offset === 'UTC') return '+0000';
  const match = /^GMT([+-])(\d{2}):(\d{2})$/.exec(offset ?? '');
  if (!match) throw new RangeError('Unable to resolve hospital time zone');
  return `${match[1]}${match[2]}${match[3]}`;
}

/**
 * Display only: native date inputs and API dates keep their ISO values. No seconds.
 *
 * r96 (PR1/T3): with no `timezone`, an instant is read in the hospital's zone (`displayTimeZone`),
 * never the browser's. See `readsInHospitalZone` for what counts as an instant.
 */
export function displayDate(
  value: Date | string | number | null | undefined,
  locale: string,
  style: DisplayDateStyle = 'dateTime',
  timezone?: string,
): string {
  if (value === null || value === undefined || value === '') return '';
  if (!timezone && readsInHospitalZone(value)) {
    timezone = displayTimeZone();
  }
  try {
    const resolvedTimezone = angularTimezone(value, timezone);
    const formattedValue =
      timezone?.includes('/') && typeof value === 'string' && value.includes('T')
        ? serverInstant(value)
        : value;
    if (style === 'timeToday') {
      // The same calendar day, each instant read in the zone it is displayed in.
      const now = new Date();
      const sameDay =
        formatDate(formattedValue, 'yyyy-MM-dd', locale, resolvedTimezone) ===
        formatDate(now, 'yyyy-MM-dd', locale, angularTimezone(now, timezone));
      style = sameDay ? 'time' : 'dateTime';
    }
    const pattern =
      style === 'dateTime'
        ? 'mediumDate'
        : style === 'tableDate' && !/^fr(?:-|$)/i.test(locale)
          ? 'shortDate'
          : DISPLAY_FORMATS[style];
    if (!pattern) return '';
    let day = formatDate(formattedValue, pattern, locale, resolvedTimezone);
    // An ordinal belongs to a spelled date, never a numeric table date or calendar day cell.
    if (
      /^fr(?:-|$)/i.test(locale) &&
      ['dateTime', 'date', 'fullDate', 'longDate'].includes(style)
    ) {
      day = day.replace(/\b1(?= )/, '1er');
    }
    return style === 'dateTime'
      ? `${day}, ${formatDate(formattedValue, 'shortTime', locale, resolvedTimezone)}`
      : day;
  } catch {
    return '';
  }
}

/**
 * Impure, because the hospital zone is a signal that changes after the first render (the selected
 * hospital loads, the super-admin picks another one); the last answer is kept, so a change
 * detection pass costs a comparison, not a format.
 */
@Pipe({ name: 'dateTime', standalone: true, pure: false })
export class DateTimePipe implements PipeTransform {
  private readonly locale = inject(LOCALE_ID);
  private lastKey: readonly unknown[] = [];
  private last = '';

  transform(
    value: Date | string | number | null | undefined,
    style: DisplayDateStyle = 'dateTime',
    timezone?: string,
    locale?: string,
  ): string {
    const key = [
      value instanceof Date ? value.getTime() : value,
      style,
      timezone ?? displayTimeZone(),
      locale,
      // « Today » moves at midnight under a value that did not change: asked again every minute.
      style === 'timeToday' ? Math.floor(Date.now() / 60_000) : 0,
    ];
    if (key.length !== this.lastKey.length || key.some((part, i) => part !== this.lastKey[i])) {
      this.lastKey = key;
      this.last = displayDate(value, locale || this.locale, style, timezone);
    }
    return this.last;
  }
}
