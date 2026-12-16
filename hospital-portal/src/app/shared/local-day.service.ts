import { DestroyRef, Injectable, NgZone, Signal, inject, signal } from '@angular/core';

import { localDateString } from './date-utils';

/** How often the clock is re-read while the page sits open, besides each interaction with it. */
export const LOCAL_DAY_CHECK_MS = 60_000;

/**
 * r101 follow-up: a page read « today » once, when it opened (`readonly today = localDateString()`),
 * and bound it to its date fields: the day an emptied picker takes back (`[emptyDefault]`) and the
 * limits (`[min]` / `[max]`). Left open overnight, clearing the picker brought back yesterday, the
 * cash journal was exported for yesterday, and a day typed for today was refused as « too early ».
 *
 * Every such page reads today from here instead. The day is a signal: it moves when the reader's
 * calendar does (checked every minute, when the tab is shown or focused again, and when a date
 * field is touched: `DateFieldDirective` calls {@link refresh}), so a template bound to it is
 * re-rendered with the new day. A day the reader picked is never touched: only the defaults and
 * the limits follow the clock.
 */
@Injectable({ providedIn: 'root' })
export class LocalDayService {
  private readonly zone = inject(NgZone);
  private readonly day = signal(localDateString());

  /** Today (`yyyy-MM-dd`) in the reader's calendar; moves past midnight without a reload. */
  readonly today: Signal<string> = this.day.asReadonly();

  constructor() {
    const check = (): void => {
      this.refresh();
    };
    // Outside the zone: a minute tick must not run change detection on every page for nothing;
    // a real change of day is set inside it (see `refresh`).
    const timer = this.zone.runOutsideAngular(() => setInterval(check, LOCAL_DAY_CHECK_MS));
    const target = typeof document === 'undefined' ? null : document;
    target?.addEventListener('visibilitychange', check);
    target?.defaultView?.addEventListener('focus', check);
    inject(DestroyRef).onDestroy(() => {
      clearInterval(timer);
      target?.removeEventListener('visibilitychange', check);
      target?.defaultView?.removeEventListener('focus', check);
    });
  }

  /** Re-reads the clock now. True when the day moved (the signal is then set, inside the zone). */
  refresh(): boolean {
    const now = localDateString();
    if (now === this.day()) return false;
    this.zone.run(() => this.day.set(now));
    return true;
  }

  /**
   * Today read from the clock NOW, for a page seeding its own selection (the day a desk opens on,
   * the end of a report's period) as it is built: the signal alone could still hold yesterday for
   * up to a minute when another page built this service before midnight. Not for a template
   * binding (that reads {@link today}; a refresh during rendering is not allowed).
   */
  freshToday(): string {
    this.refresh();
    return this.today();
  }

  /** The day `days` days before today (`0` is today), live like {@link today}. */
  daysAgo(days: number): string {
    return shiftDay(this.today(), -days);
  }

  /** Today as a `Date` at local midnight, for the helpers that take one (a birth-date limit). */
  todayDate(): Date {
    const [year, month, day] = this.today().split('-').map(Number);
    return new Date(year, month - 1, day);
  }
}

/** `iso` (`yyyy-MM-dd`) moved by `days` calendar days in the reader's calendar. */
export function shiftDay(iso: string, days: number): string {
  const [year, month, day] = iso.split('-').map(Number);
  const date = new Date(year, month - 1, day);
  date.setDate(date.getDate() + days);
  return localDateString(date);
}
