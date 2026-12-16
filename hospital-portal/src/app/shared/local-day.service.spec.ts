import { TestBed } from '@angular/core/testing';

import {
  LOCAL_DAY_CHECK_MS,
  LocalDayService,
  followingPeriod,
  followingToday,
  shiftDay,
  utcDateString,
} from './local-day.service';
import { crossMidnight, pinCalendar } from '../testing/local-day-clock';

/** r101 follow-up: « today » for a page's date fields follows the reader's calendar past midnight. */
describe('LocalDayService (r101 follow-up)', () => {
  afterEach(() => jasmine.clock().uninstall());

  function build(): LocalDayService {
    TestBed.configureTestingModule({});
    return TestBed.inject(LocalDayService);
  }

  it('reads today when built, and moves on its own once the local day changes', () => {
    pinCalendar('2026-12-15', 23);
    const clock = build();
    expect(clock.today()).toBe('2026-12-15');
    jasmine.clock().tick(LOCAL_DAY_CHECK_MS);
    expect(clock.today()).toBe('2026-12-15');
    expect(crossMidnight()).toBe('2026-12-16');
    // Not yet looked at: the signal only moves when the clock is read.
    expect(clock.today()).toBe('2026-12-15');
    jasmine.clock().tick(LOCAL_DAY_CHECK_MS);
    expect(clock.today()).toBe('2026-12-16');
    expect(clock.refresh()).toBeFalse();
  });

  it('moves when the tab is shown again, and when asked (a date field being touched)', () => {
    pinCalendar('2026-12-31', 23);
    const clock = build();
    crossMidnight();
    document.dispatchEvent(new Event('visibilitychange'));
    expect(clock.today()).toBe('2027-01-01');
    crossMidnight();
    expect(clock.refresh()).toBeTrue();
    expect(clock.today()).toBe('2027-01-02');
  });

  it('r101 review: a page seeding its selection reads the clock now, not the last tick', () => {
    pinCalendar('2026-12-15', 23);
    const clock = build();
    crossMidnight();
    expect(clock.today()).toBe('2026-12-15');
    expect(clock.freshToday()).toBe('2026-12-16');
    expect(clock.today()).toBe('2026-12-16');
  });

  it('derives the earlier days and the midnight Date from the live day', () => {
    pinCalendar('2026-03-01');
    const clock = build();
    expect(clock.daysAgo(0)).toBe('2026-03-01');
    expect(clock.daysAgo(29)).toBe('2026-01-31');
    expect(clock.todayDate().getTime()).toBe(new Date(2026, 2, 1).getTime());
    crossMidnight();
    clock.refresh();
    expect(clock.daysAgo(1)).toBe('2026-03-01');
    expect(shiftDay('2026-12-31', 1)).toBe('2027-01-01');
    expect(shiftDay('2024-03-01', -1)).toBe('2024-02-29');
  });

  it('stops watching the clock once destroyed', () => {
    pinCalendar('2026-12-15', 23);
    const clock = build();
    TestBed.resetTestingModule();
    crossMidnight();
    jasmine.clock().tick(LOCAL_DAY_CHECK_MS);
    document.dispatchEvent(new Event('visibilitychange'));
    expect(clock.today()).toBe('2026-12-15');
  });

  describe('followingToday: a page opened before midnight', () => {
    function follow() {
      TestBed.configureTestingModule({});
      const days: string[] = [];
      const day = TestBed.runInInjectionContext(() => followingToday((d) => days.push(d)));
      TestBed.tick();
      return { day, days, clock: TestBed.inject(LocalDayService) };
    }

    it('shows the new day after midnight while the reader has not picked one, and reloads once', () => {
      pinCalendar('2026-12-15', 23);
      const { day, days, clock } = follow();
      expect(day()).toBe('2026-12-15');
      crossMidnight();
      clock.refresh();
      TestBed.tick();
      expect(day()).toBe('2026-12-16');
      expect(days).toEqual(['2026-12-16']);
      TestBed.tick();
      expect(days).toEqual(['2026-12-16']);
    });

    it('keeps a day the reader picked, and does not reload it', () => {
      pinCalendar('2026-12-15', 23);
      const { day, days, clock } = follow();
      day.set('2026-12-01');
      crossMidnight();
      clock.refresh();
      TestBed.tick();
      expect(day()).toBe('2026-12-01');
      expect(days).toEqual([]);
    });

    it('review of #1687: a day picked ahead stays picked when the calendar reaches it, and past it', () => {
      pinCalendar('2026-12-15', 23);
      const { day, days, clock } = follow();
      day.set('2026-12-16');
      crossMidnight();
      clock.refresh();
      TestBed.tick();
      expect(day()).toBe('2026-12-16');
      crossMidnight();
      clock.refresh();
      TestBed.tick();
      expect(day()).toBe('2026-12-16');
      expect(days).toEqual([]);
    });

    it('a reader who picked today again follows the next midnight', () => {
      pinCalendar('2026-12-15', 23);
      const { day, clock } = follow();
      day.set('2026-12-15');
      crossMidnight();
      clock.refresh();
      TestBed.tick();
      expect(day()).toBe('2026-12-16');
    });

    it('a page opened just after midnight seeds with the live day, not the last tick', () => {
      pinCalendar('2026-12-15', 23);
      TestBed.configureTestingModule({});
      const clock = TestBed.inject(LocalDayService);
      crossMidnight();
      const day = TestBed.runInInjectionContext(() => followingToday());
      expect(day()).toBe('2026-12-16');
      expect(clock.today()).toBe('2026-12-16');
    });
  });

  describe('followingPeriod (review of #1687): a report period follows midnight as one', () => {
    function period() {
      TestBed.configureTestingModule({});
      const moves: string[] = [];
      const p = TestBed.runInInjectionContext(() =>
        followingPeriod(30, (next) => moves.push(`${next.start}..${next.end}`)),
      );
      TestBed.tick();
      return { p, moves, clock: TestBed.inject(LocalDayService) };
    }
    function pastMidnight(clock: LocalDayService): void {
      crossMidnight();
      clock.refresh();
      TestBed.tick();
    }

    it('the untouched default moves both ends at midnight and is told once', () => {
      pinCalendar('2026-12-15', 23);
      const { p, moves, clock } = period();
      expect(p()).toEqual({ start: '2026-11-15', end: '2026-12-15' });
      pastMidnight(clock);
      expect(p()).toEqual({ start: '2026-11-16', end: '2026-12-16' });
      expect(moves).toEqual(['2026-11-16..2026-12-16']);
    });

    it('only the end changed (a one-day report): the period is kept whole, never reversed', () => {
      pinCalendar('2026-12-15', 23);
      const { p, moves, clock } = period();
      p.update((x) => ({ ...x, end: '2026-11-15' }));
      pastMidnight(clock);
      expect(p()).toEqual({ start: '2026-11-15', end: '2026-11-15' });
      expect(moves).toEqual([]);
    });

    it('review of #1687: a period picked ahead stays picked when the calendar makes it the default', () => {
      pinCalendar('2026-12-15', 23);
      const { p, moves, clock } = period();
      p.set({ start: '2026-11-16', end: '2026-12-16' });
      pastMidnight(clock);
      expect(p()).toEqual({ start: '2026-11-16', end: '2026-12-16' });
      pastMidnight(clock);
      expect(p()).toEqual({ start: '2026-11-16', end: '2026-12-16' });
      expect(moves).toEqual([]);
    });

    it('only the start changed: the period is kept whole', () => {
      pinCalendar('2026-12-15', 23);
      const { p, clock } = period();
      p.update((x) => ({ ...x, start: '2026-12-01' }));
      pastMidnight(clock);
      expect(p()).toEqual({ start: '2026-12-01', end: '2026-12-15' });
    });
  });

  it('utcToday moves at 00:00 UTC, which is not the local midnight everywhere', () => {
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date(Date.UTC(2026, 11, 15, 23, 58)));
    const clock = build();
    expect(clock.utcToday()).toBe('2026-12-15');
    jasmine.clock().mockDate(new Date(Date.UTC(2026, 11, 16, 0, 2)));
    jasmine.clock().tick(LOCAL_DAY_CHECK_MS);
    expect(clock.utcToday()).toBe('2026-12-16');
    expect(utcDateString(new Date(Date.UTC(2026, 0, 1, 0, 0)))).toBe('2026-01-01');
  });
});
