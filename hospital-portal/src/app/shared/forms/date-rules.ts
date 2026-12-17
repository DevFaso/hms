import { localDateString } from '../date-utils';
import { shiftDay } from '../local-day.service';

/**
 * QA D1215 (round 23): the reception waitlist saved a window from 20/11 to
 * 10/11, and a recall due on 01/01/2020. A date picker is bounded by the
 * template (`[min]` / `[max]`, see `scripts/lib/date-range-bounds.test.mjs`),
 * but a typed date slips past the native picker, so the submit checks too and
 * refuses on the field (`refuseFields`) with `DATE_RULES.*`.
 *
 * Both take `yyyy-MM-dd` strings (what `<input type="date">` gives); an empty
 * value is never refused here (whether it is required is the caller's rule).
 */

/** The range's end is before its start (both given). Equal dates are a one-day range. */
export function endsBeforeStart(
  start: string | null | undefined,
  end: string | null | undefined,
): boolean {
  return !!start && !!end && end < start;
}

/** The date is before today on the reader's calendar. */
export function isBeforeToday(date: string | null | undefined, today = localDateString()): boolean {
  return !!date && date < today;
}

/**
 * QA R105-06: a report the server reads for at most `maxDays` days (both ends counted) is refused
 * in the form, on the field, like any other out-of-bounds day: « Au » may be no later than this
 * (bind it as « Au »'s `max`), and « Du » no earlier than `earliestPeriodStart` (its `min`). The
 * consumption report sent a 400-day period, and the server's refusal replaced the report.
 */
export function latestPeriodEnd(start: string | null | undefined, maxDays: number): string | null {
  return start && /^\d{4}-\d{2}-\d{2}$/.test(start) ? shiftDay(start, maxDays - 1) : null;
}

/** The earliest « Du » for an « Au » of `end`, for a period of at most `maxDays` days. */
export function earliestPeriodStart(
  end: string | null | undefined,
  maxDays: number,
): string | null {
  return end && /^\d{4}-\d{2}-\d{2}$/.test(end) ? shiftDay(end, -(maxDays - 1)) : null;
}
