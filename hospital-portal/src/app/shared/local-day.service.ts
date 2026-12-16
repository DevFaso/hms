import {
  DestroyRef,
  Injectable,
  NgZone,
  Signal,
  Injector,
  WritableSignal,
  afterNextRender,
  effect,
  inject,
  linkedSignal,
  signal,
  untracked,
} from '@angular/core';

import { localDateString } from './date-utils';
import { displayTimeZone, hospitalDateString } from './hospital-clock';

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
  private readonly utcDay = signal(utcDateString());
  private readonly hospitalDay = signal(hospitalDateString());

  /** Today (`yyyy-MM-dd`) in the reader's calendar; moves past midnight without a reload. */
  readonly today: Signal<string> = this.day.asReadonly();

  /**
   * Today (`yyyy-MM-dd`) in UTC, for a comparison the server makes on UTC days (a walk-in refused on
   * the same UTC day as an open visit). Moves at 00:00 UTC, on the same checks as {@link today}.
   */
  readonly utcToday: Signal<string> = this.utcDay.asReadonly();

  /**
   * Review of #1687: today (`yyyy-MM-dd`) at the hospital, the day the server judges a date by
   * (`HospitalCalendar.today`). Moves at the hospital's midnight, which need not be the reader's
   * or UTC's, on the same checks as {@link today}, and when the hospital's zone is known or changes.
   */
  readonly hospitalToday: Signal<string> = this.hospitalDay.asReadonly();

  constructor() {
    const check = (): void => {
      this.refresh();
    };
    effect(() => {
      const hospital = hospitalDateString(new Date(), displayTimeZone());
      untracked(() => this.hospitalDay.set(hospital));
    });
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
    const utc = utcDateString();
    if (utc !== this.utcDay()) this.zone.run(() => this.utcDay.set(utc));
    const hospital = hospitalDateString();
    if (hospital !== untracked(this.hospitalDay))
      this.zone.run(() => this.hospitalDay.set(hospital));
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

/** Today (`yyyy-MM-dd`) in UTC. */
export function utcDateString(now = new Date()): string {
  // Deliberately the UTC calendar day (the server's day for the walk-in rule), built from its parts.
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${now.getUTCFullYear()}-${pad(now.getUTCMonth() + 1)}-${pad(now.getUTCDate())}`;
}

/**
 * The day a page shows (a desk's day, a till's day, a form's default date): today, following the
 * calendar past midnight while the reader has not picked another, then the day the reader picked.
 * Read from the clock now when the page is built, so a page opened just after midnight never starts
 * on yesterday. Call it in a field initializer (an injection context). With `onNewDay`, the page
 * is told when the day it shows moved by itself (to read the new day's rows); a day the reader
 * picks goes through the page's own handler, as before. A period (two bounds) is `followingPeriod`.
 */
export function followingToday(onNewDay?: (day: string) => void): WritableSignal<string> {
  const clock = inject(LocalDayService);
  const injector = inject(Injector);
  clock.refresh();
  const followed = clock.today;
  // Review of #1687: whether the reader picked the day is recorded when the day is written, never
  // inferred from the values on a later tick (a day picked ahead was taken for "following" once
  // the calendar reached it, and moved on the next midnight). Writing today itself follows again.
  let picked = false;
  const day = linkedSignal<string, string>({
    source: followed,
    computation: (today, previous) => (previous && picked ? previous.value : today),
  });
  pickedOnWrite(
    day,
    (value) => value !== untracked(followed),
    (next) => (picked = next),
  );
  if (onNewDay) {
    let seen = untracked(followed);
    effect(() => {
      const next = followed();
      if (next === seen) return;
      seen = next;
      if (!picked) whenShown(injector, () => onNewDay(next));
    });
  }
  return day;
}

/**
 * The writes of a following signal (the reader's pick, through `set` or `update`) record whether
 * the value written is a pick (`isPick`) before it is stored.
 */
function pickedOnWrite<T>(
  target: WritableSignal<T>,
  isPick: (value: T) => boolean,
  record: (picked: boolean) => void,
): void {
  const store = target.set.bind(target);
  target.set = (value: T) => {
    record(isPick(value));
    store(value);
  };
  target.update = (fn: (value: T) => T) => target.set(fn(untracked(target)));
}

/** `iso` (`yyyy-MM-dd`) moved by `days` calendar days in the reader's calendar. */
export function shiftDay(iso: string, days: number): string {
  const [year, month, day] = iso.split('-').map(Number);
  const date = new Date(year, month - 1, day);
  date.setDate(date.getDate() + days);
  return localDateString(date);
}

/** A report period: its first and last days (`yyyy-MM-dd`). */
export interface DayPeriod {
  start: string;
  end: string;
}

/**
 * Review of #1687: the default period of a report (the last `spanDays` days and today), following
 * the calendar past midnight as ONE period. Two bounds followed apart could not tell a period the
 * reader chose: with only its end moved (a one-day report on the period's first day), the start
 * moved on at midnight past that end. Here a period with either bound changed is the reader's and
 * is kept whole; only the untouched default moves. `onNewDay` is told when it moved by itself.
 * Call it in a field initializer (an injection context).
 */
export function followingPeriod(
  spanDays: number,
  onNewDay?: (period: DayPeriod) => void,
): WritableSignal<DayPeriod> {
  const clock = inject(LocalDayService);
  const injector = inject(Injector);
  clock.refresh();
  const byDefault = (today: string): DayPeriod => ({
    start: shiftDay(today, -spanDays),
    end: today,
  });
  const isDefault = (period: DayPeriod, today: string): boolean => {
    const fresh = byDefault(today);
    return period.start === fresh.start && period.end === fresh.end;
  };
  // As for followingToday: a period the reader wrote (either end) is theirs, recorded at the write.
  let picked = false;
  const period = linkedSignal<string, DayPeriod>({
    source: clock.today,
    computation: (today, previous) => (previous && picked ? previous.value : byDefault(today)),
  });
  pickedOnWrite(
    period,
    (value) => !isDefault(value, untracked(clock.today)),
    (next) => (picked = next),
  );
  if (onNewDay) {
    let seen = untracked(clock.today);
    effect(() => {
      const next = clock.today();
      if (next === seen) return;
      seen = next;
      if (!picked) whenShown(injector, () => onNewDay(untracked(period)));
    });
  }
  return period;
}

/**
 * Review of #1687: the page is told of a new day once the page shows it. Its read checks the date
 * fields on screen (a refused draft holds it); run at once, it found the draft the new day was
 * about to replace, refused, and the new day then showed over the previous day's rows.
 */
function whenShown(injector: Injector, run: () => void): void {
  afterNextRender(run, { injector });
}
