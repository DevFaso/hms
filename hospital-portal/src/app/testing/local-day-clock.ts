import { localDateString } from '../shared/date-utils';

/**
 * r101 follow-up: a page left open overnight. These drive jasmine's mock clock so a spec can move
 * the reader's calendar past midnight WITHOUT recreating the component, then show that the
 * defaults and limits of its date fields followed (`LocalDayService`) while a day the reader
 * picked did not. Call `pinCalendar` before the component is created (the service reads the
 * clock when it is built) and `jasmine.clock().uninstall()` in `afterEach`.
 */

/** Jasmine's clock installed and set to `day` (`yyyy-MM-dd`) at the given local hour. */
export function pinCalendar(day: string, hour = 10): void {
  const [year, month, date] = day.split('-').map(Number);
  jasmine.clock().install();
  jasmine.clock().mockDate(new Date(year, month - 1, date, hour, 0, 0));
}

/** The mock clock (installed by `pinCalendar`, or `jasmine.clock().install()` once the component exists) set to the next local day, five past midnight. Returns that day. */
export function crossMidnight(): string {
  const now = new Date();
  const next = new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1, 0, 5, 0);
  jasmine.clock().mockDate(next);
  return localDateString(next);
}
