import { Pipe, PipeTransform } from '@angular/core';

import { currentLocale, frenchFirst } from '../i18n/app-locale';
import { serverDateOrInstant } from '../date-utils';
import { inHospitalZone } from '../hospital-clock';

/**
 * QA D1140: a day and a month with no year, in the reader's order — "31 oct."
 * in French, "31 oct" in Spanish, "Oct 31" in English. The portal dashboard's
 * lab card wrote `date: 'MMM d'`, a pattern that fixes the ENGLISH order in
 * every language ("oct. 31"). Angular's date pipe has no locale-ordered
 * day-month format, so this asks `Intl` for one.
 *
 * Pass withYear for clinical history whose recency must remain unambiguous.
 * Pure: the language is fixed for the page's life (a switch reloads it).
 */
@Pipe({ name: 'dayMonth', standalone: true })
export class DayMonthPipe implements PipeTransform {
  transform(
    value: Date | string | null | undefined,
    locale = currentLocale(),
    withYear = false,
  ): string {
    if (value === null || value === undefined || value === '') return '';
    // A bare calendar date is that local day; a server time is read as UTC
    // (serverDateOrInstant), like every other date on screen.
    const date = value instanceof Date ? value : serverDateOrInstant(value);
    if (Number.isNaN(date.getTime())) return '';
    // r96 (PR1/T3): the day of a server time is the hospital's day, not the reader's.
    const instant = typeof value === 'string' && value.includes('T');
    const year: Intl.DateTimeFormatOptions = withYear ? { year: 'numeric' } : {};
    // QA r129 B-02: "1er janv." on the first of a month in French.
    return frenchFirst(
      new Intl.DateTimeFormat(locale, {
        day: 'numeric',
        month: 'short',
        ...year,
        ...(instant ? inHospitalZone() : {}),
      }).format(date),
      locale,
    );
  }
}
