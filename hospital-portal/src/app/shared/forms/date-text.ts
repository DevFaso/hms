import type { ValidationErrors } from '@angular/forms';
import { pairHalfMissing } from './date-time-pair';

/**
 * Parse what a reader typed into a calendar day, as `yyyy-MM-dd`. Day first, as the French page
 * reads it (`14/12/2026`, `1/2/2026`, `14-12-2026`, `14.12.2026`); an ISO `2026-12-14` is accepted
 * too (a paste). Returns null for anything that is not a real day (`31/02/2026`, `14/12`).
 */
export function parseTypedDate(text: string): string | null {
  const value = text.trim();
  let day: number;
  let month: number;
  let year: number;
  const iso = /^(\d{4})-(\d{1,2})-(\d{1,2})$/.exec(value);
  const dmy = /^(\d{1,2})[/.\-\s](\d{1,2})[/.\-\s](\d{4})$/.exec(value);
  if (iso) [year, month, day] = [Number(iso[1]), Number(iso[2]), Number(iso[3])];
  else if (dmy) [day, month, year] = [Number(dmy[1]), Number(dmy[2]), Number(dmy[3])];
  else return null;
  const leap = (year % 4 === 0 && year % 100 !== 0) || year % 400 === 0;
  const daysInMonth = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][month - 1];
  if (!daysInMonth || day < 1 || day > daysInMonth) return null;
  return `${String(year).padStart(4, '0')}-${String(month).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
}

/**
 * Why a date field's text is refused: not a day (`date`), before `min`, after `max`; else null.
 * `checkRange` false reads only whether the text is a real day. An empty field is never refused here (whether it is required is the form's rule).
 */
export function dateFieldProblem(
  input: HTMLInputElement,
  checkRange = true,
): ValidationErrors | null {
  const typed = input.value.trim();
  if (typed === '') return pairHalfMissing(input) ? { missing: true } : null;
  const iso = parseTypedDate(typed);
  if (!iso) return { date: true };
  if (!checkRange) return null;
  const min = input.getAttribute('min');
  const max = input.getAttribute('max');
  if (min && /^\d{4}-\d{2}-\d{2}$/.test(min) && iso < min) return { min: { min, actual: iso } };
  if (max && /^\d{4}-\d{2}-\d{2}$/.test(max) && iso > max) return { max: { max, actual: iso } };
  return null;
}

/**
 * Follow-up to #1674: a day bounded by the other end of a range (« Au » after « Du », marked
 * `data-range-bound` on the field or on its date-and-time pair) has its bound checked whether it
 * was typed or stored. Otherwise moving « Du » past an untouched « Au » read, or saved, a period
 * that ends before it starts. Any other stored day under a bound stays exempt.
 */
export function rangeBound(input: HTMLInputElement): boolean {
  return input.closest('[data-range-bound]') !== null;
}

/** `2026-12-14` as the reader types and reads it: `14/12/2026`. Anything else is returned as is. */
export function showDate(iso: string | null | undefined): string {
  const match = /^(\d{4})-(\d{2})-(\d{2})/.exec(iso ?? '');
  return match ? `${match[3]}/${match[2]}/${match[1]}` : (iso ?? '');
}
