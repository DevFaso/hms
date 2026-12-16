import {
  DestroyRef,
  Injectable,
  NgZone,
  Signal,
  computed,
  inject,
  signal,
  untracked,
} from '@angular/core';

import { displayTimeZone } from './hospital-clock';
import { LOCAL_DAY_CHECK_MS } from './local-day.service';

/** Today's calendar day (`yyyy-MM-dd`) at the hospital: in `timeZone`, never the reader's. */
export function hospitalCalendarDay(now: Date, timeZone: string): string {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(now);
  const part = (type: string) => parts.find((p) => p.type === type)?.value ?? '';
  return `${part('year')}-${part('month')}-${part('day')}`;
}

/**
 * Review of #1686: a value judged on the hospital's calendar (a treatment still running, a visit
 * still upcoming) and held in a `computed` was re-judged when its list or the hospital's zone
 * changed, never when the hospital's day did: a chart left open overnight kept yesterday's verdict.
 *
 * `today` is the hospital's day as a signal. It moves at the hospital's midnight (checked every
 * minute, and when the tab is shown or focused again) and at once when the hospital's zone arrives.
 * A `computed` that judges against "now" reads it, so it is re-judged on the new day. The minute
 * check runs outside Angular and sets the signal only when the day really moved, so an open page
 * is not re-rendered every minute for nothing (as `LocalDayService`, for the reader's own day).
 */
@Injectable({ providedIn: 'root' })
export class HospitalDayService {
  private readonly zone = inject(NgZone);
  /** Bumped when the hospital's day moved by the clock (not by the zone, which `today` reads). */
  private readonly moved = signal(0);

  /** Today (`yyyy-MM-dd`) on the hospital's calendar; follows its midnight and its zone. */
  readonly today: Signal<string> = computed(() => {
    this.moved();
    return hospitalCalendarDay(new Date(), displayTimeZone());
  });

  constructor() {
    const check = (): void => {
      this.refresh();
    };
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

  /** Re-reads the clock now. True when the hospital's day moved (`today` then follows). */
  refresh(): boolean {
    // Compared with `today` itself, not a day of its own: a zone that arrives late moves `today`
    // (back a day, say), and a separate copy would then match the next midnight's day and miss it
    // (Rex on #1686: a late Los Angeles zone left the lists on yesterday for a whole day).
    const now = hospitalCalendarDay(new Date(), displayTimeZone());
    if (now === untracked(() => this.today())) return false;
    this.zone.run(() => this.moved.update((n) => n + 1));
    return true;
  }
}
