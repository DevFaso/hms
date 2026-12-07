import { formatDate } from '@angular/common';
import { LOCALE_ID, Pipe, PipeTransform, inject } from '@angular/core';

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

/** Display only: native date inputs and API dates keep their ISO values. No seconds. */
export function displayDate(
  value: Date | string | number | null | undefined,
  locale: string,
  style: DisplayDateStyle = 'dateTime',
  timezone?: string,
): string {
  if (value === null || value === undefined || value === '') return '';
  try {
    const pattern =
      style === 'dateTime'
        ? 'mediumDate'
        : style === 'tableDate' && !/^fr(?:-|$)/i.test(locale)
          ? 'shortDate'
          : DISPLAY_FORMATS[style];
    if (!pattern) return '';
    let day = formatDate(value, pattern, locale, timezone);
    // An ordinal belongs to a spelled date, never a numeric table date or calendar day cell.
    if (
      /^fr(?:-|$)/i.test(locale) &&
      ['dateTime', 'date', 'fullDate', 'longDate'].includes(style)
    ) {
      day = day.replace(/\b1(?= )/, '1er');
    }
    return style === 'dateTime'
      ? `${day}, ${formatDate(value, 'shortTime', locale, timezone)}`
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
