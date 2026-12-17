import { TestBed } from '@angular/core/testing';

import { DEFAULT_HOSPITAL_TIME_ZONE, displayTimeZone } from './hospital-clock';
import { HospitalDayService, hospitalCalendarDay } from './hospital-day.service';

describe('HospitalDayService (review of #1686)', () => {
  afterEach(() => {
    displayTimeZone.set(DEFAULT_HOSPITAL_TIME_ZONE);
    jasmine.clock().uninstall();
  });

  it("reads the day on the hospital's calendar, not the reader's", () => {
    const instant = new Date('2026-12-17T03:00:00Z');
    expect(hospitalCalendarDay(instant, 'UTC')).toBe('2026-12-17');
    expect(hospitalCalendarDay(instant, 'America/Los_Angeles')).toBe('2026-12-16');
  });

  it("moves at the hospital's midnight on the minute check, and at once with a new zone", () => {
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date('2026-12-16T23:59:30Z'));
    displayTimeZone.set('UTC');
    const day = TestBed.inject(HospitalDayService);
    expect(day.today()).toBe('2026-12-16');

    jasmine.clock().tick(60_000);
    expect(day.today()).toBe('2026-12-17');
    // A check within the same day changes nothing.
    expect(day.refresh()).toBeFalse();

    displayTimeZone.set('America/Los_Angeles');
    expect(day.today()).toBe('2026-12-16');
  });

  it('still moves at midnight after a late zone moved the day back (Rex on #1686)', () => {
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date('2026-12-17T07:59:30Z'));
    displayTimeZone.set('UTC');
    const day = TestBed.inject(HospitalDayService);
    expect(day.today()).toBe('2026-12-17');

    // The hospital's zone arrives: 23:59:30 on Dec 16 in Los Angeles.
    displayTimeZone.set('America/Los_Angeles');
    expect(day.today()).toBe('2026-12-16');

    // Its midnight passes on the next minute check: Dec 17 there.
    jasmine.clock().tick(60_000);
    expect(day.today()).toBe('2026-12-17');
  });
});
