import { TestBed } from '@angular/core/testing';

import { LOCAL_DAY_CHECK_MS, LocalDayService, shiftDay } from './local-day.service';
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
});
