import type { ValidationErrors } from '@angular/forms';
import { pairHalfMissing } from './date-time-pair';

/**
 * QA R101-06: `<input type="time">` is drawn by the browser in ITS language, so a French page on an
 * English browser shows « 07:30 PM ». A time of the portal is a 24-hour text field (`HH:mm`,
 * `appTimeField`), with the SAME model value as the native input gave: `HH:mm` (`HH:mm:ss` when the
 * field takes seconds), `''` when empty or incomplete.
 */

/**
 * Parse what a reader typed into a 24-hour time: `9:30`, `09:30`, `9h30`, `0930`, `930`; with
 * `seconds`, also `09:30:15` and `093015`. Null for anything that is not a time of day.
 */
export function parseTypedTime(text: string, seconds = false): string | null {
  const value = text.trim();
  let m = /^(\d{1,2})\s*[:hH.]\s*(\d{2})(?:\s*[:.]\s*(\d{2}))?$/.exec(value);
  if (!m) {
    const digits = /^(\d{3,4})(\d{2})?$/.exec(value);
    if (!digits) return null;
    const hm = digits[1].padStart(4, '0');
    m = [value, hm.slice(0, 2), hm.slice(2), digits[2]] as unknown as RegExpExecArray;
  }
  const hours = Number(m[1]);
  const minutes = Number(m[2]);
  const secs = m[3] === undefined ? null : Number(m[3]);
  if (hours > 23 || minutes > 59 || (secs !== null && secs > 59)) return null;
  // Review of #1674: a minute field reads a whole-minute stored time (`17:30:00`, as the API sends a
  // start time) as `17:30`; other seconds are not a minute time.
  if (secs !== null && !seconds && secs !== 0) return null;
  const pad = (n: number): string => String(n).padStart(2, '0');
  return `${pad(hours)}:${pad(minutes)}${seconds && secs !== null ? `:${pad(secs)}` : ''}`;
}

/**
 * Why a time field's text is refused: not a time (`time`), before `min`, after `max`; else null.
 * An empty field is never refused here (whether it is required is the form's rule).
 */
export function timeFieldProblem(input: HTMLInputElement): ValidationErrors | null {
  const typed = input.value.trim();
  // An empty field is refused only as the missing half of a date-and-time pair.
  if (typed === '') return pairHalfMissing(input) ? { missing: true } : null;
  const iso = parseTypedTime(typed, input.hasAttribute('data-time-seconds'));
  if (!iso) return { time: true };
  const min = input.getAttribute('min');
  const max = input.getAttribute('max');
  if (min && /^\d{2}:\d{2}/.test(min) && iso < min) return { min: { min, actual: iso } };
  if (max && /^\d{2}:\d{2}/.test(max) && iso > max) return { max: { max, actual: iso } };
  return null;
}

/** `09:30` as the reader reads it (what the model holds is already how it is shown). */
export function showTime(value: string | null | undefined): string {
  return /^\d{2}:\d{2}(:\d{2})?/.test(value ?? '') ? (value as string) : (value ?? '');
}
