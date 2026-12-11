import { formatDate } from '@angular/common';
import { LOCALE_ID, Pipe, PipeTransform, inject } from '@angular/core';
import { serverInstant } from '../date-utils';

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
export type DisplayDateStyle = keyof typeof DISPLAY_FORMATS | 'dateTime';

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

/** Display only: native date inputs and API dates keep their ISO values. No seconds. */
export function displayDate(
  value: Date | string | number | null | undefined,
  locale: string,
  style: DisplayDateStyle = 'dateTime',
  timezone?: string,
): string {
  if (value === null || value === undefined || value === '') return '';
  try {
    const resolvedTimezone = angularTimezone(value, timezone);
    const formattedValue =
      timezone?.includes('/') && typeof value === 'string' && value.includes('T')
        ? serverInstant(value)
        : value;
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

@Pipe({ name: 'dateTime', standalone: true })
export class DateTimePipe implements PipeTransform {
  private readonly locale = inject(LOCALE_ID);
  transform(
    value: Date | string | number | null | undefined,
    style: DisplayDateStyle = 'dateTime',
    timezone?: string,
    locale?: string,
  ): string {
    return displayDate(value, locale || this.locale, style, timezone);
  }
}
