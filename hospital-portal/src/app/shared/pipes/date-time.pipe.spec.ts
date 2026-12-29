import { registerLocaleData } from '@angular/common';
import localeEs from '@angular/common/locales/es';
import localeFr from '@angular/common/locales/fr';
import { LOCALE_ID } from '@angular/core';
import { TestBed } from '@angular/core/testing';

import { serverInstant } from '../date-utils';
import { DEFAULT_HOSPITAL_TIME_ZONE, displayTimeZone, markInstant } from '../hospital-clock';
import { DateTimePipe, displayDate } from './date-time.pipe';

registerLocaleData(localeFr);
registerLocaleData(localeEs);

describe('DateTimePipe (QA D1340: no seconds in a displayed date-time)', () => {
  function pipeFor(locale: string): DateTimePipe {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [{ provide: LOCALE_ID, useValue: locale }] });
    return TestBed.runInInjectionContext(() => new DateTimePipe());
  }

  const at = new Date(2026, 10, 2, 15, 0, 37);

  it('French: "2 nov. 2026, 15:00", the seconds dropped', () => {
    expect(pipeFor('fr').transform(at)).toBe('2 nov. 2026, 15:00');
  });

  it('Spanish: "2 nov 2026, 15:00"', () => {
    expect(pipeFor('es').transform(at)).toBe('2 nov 2026, 15:00');
  });

  it('English: the medium date and short time, in English order', () => {
    // CLDR puts a narrow no-break space before "PM".
    expect(pipeFor('en-US').transform(at).replace(/\s/g, ' ')).toBe('Nov 2, 2026, 3:00 PM');
  });

  it('reads a string as the date pipe does, and gives "" for nothing or garbage', () => {
    const pipe = pipeFor('fr');
    expect(pipe.transform('2026-11-02T15:00:37')).toBe('2 nov. 2026, 15:00');
    expect(pipe.transform(null)).toBe('');
    expect(pipe.transform(undefined)).toBe('');
    expect(pipe.transform('')).toBe('');
    expect(pipe.transform('not a date')).toBe('');
  });
  it('displays a date-only medication field without inventing a midnight time', () => {
    expect(pipeFor('fr').transform('2026-11-02', 'date')).toBe('2 nov. 2026');
    expect(pipeFor('en-US').transform('2026-11-02', 'date')).toBe('Nov 2, 2026');
    expect(pipeFor('es').transform('2026-11-02', 'date')).toBe('2 nov 2026');
  });
});

describe('r96 (PR1/T3): times follow the hospital, not the browser', () => {
  afterEach(() => displayTimeZone.set(DEFAULT_HOSPITAL_TIME_ZONE));

  it('reads an instant in the hospital zone when the template names none', () => {
    displayTimeZone.set('Asia/Tokyo');
    expect(displayDate('2026-12-01T00:30:00Z', 'fr')).toBe('1er déc. 2026, 09:30');
    expect(displayDate('2026-12-01T00:30:00+00:00', 'fr', 'time')).toBe('09:30');
    expect(displayDate(markInstant(new Date(Date.UTC(2026, 11, 1, 0, 30))), 'fr')).toBe(
      '1er déc. 2026, 09:30',
    );
    expect(displayDate(serverInstant('2026-12-01T00:30:00'), 'fr')).toBe('1er déc. 2026, 09:30');
    expect(displayDate(Date.UTC(2026, 11, 1, 20, 0), 'fr', 'date')).toBe('2 déc. 2026');
  });

  it('keeps the wall time of a zone-less value and the day of a bare date', () => {
    displayTimeZone.set('Asia/Tokyo');
    expect(displayDate('2026-12-01T00:30:00', 'fr')).toBe('1er déc. 2026, 00:30');
    expect(displayDate('2026-12-01', 'fr', 'date')).toBe('1er déc. 2026');
    // A Date a component built from local parts (an appointment at 09:30) is a wall time too.
    expect(displayDate(new Date(2026, 11, 1, 9, 30), 'fr')).toBe('1er déc. 2026, 09:30');
  });

  it('the pipe answers again when the hospital zone changes', () => {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [{ provide: LOCALE_ID, useValue: 'fr' }] });
    const pipe = TestBed.runInInjectionContext(() => new DateTimePipe());
    expect(pipe.transform('2026-12-01T00:30:00Z')).toBe('1er déc. 2026, 00:30');
    displayTimeZone.set('Asia/Tokyo');
    expect(pipe.transform('2026-12-01T00:30:00Z')).toBe('1er déc. 2026, 09:30');
  });

  it('an explicit zone still wins', () => {
    displayTimeZone.set('Asia/Tokyo');
    expect(displayDate('2026-12-01T00:30:00Z', 'fr', 'dateTime', 'Africa/Ouagadougou')).toBe(
      '1er déc. 2026, 00:30',
    );
  });
});

describe('r94 display date family', () => {
  it('formats an instant in the supplied hospital IANA zone rather than the browser zone', () => {
    expect(displayDate('2026-12-01T00:30:00Z', 'fr', 'dateTime', 'Africa/Ouagadougou')).toBe(
      '1er déc. 2026, 00:30',
    );
    expect(displayDate('2026-12-01T00:30:00', 'fr', 'dateTime', 'Africa/Ouagadougou')).toBe(
      '1er déc. 2026, 00:30',
    );
    expect(displayDate('2026-12-01T00:30:00Z', 'fr', 'dateTime', 'America/New_York')).toBe(
      '30 nov. 2026, 19:30',
    );
    expect(displayDate('2026-07-01T00:30:00Z', 'fr', 'dateTime', 'America/New_York')).toBe(
      '30 juin 2026, 20:30',
    );
    expect(displayDate('2026-12-01', 'fr', 'date', 'America/New_York')).toBe('1er déc. 2026');
  });
  it('uses 1er only for spelled French days, preserving dates and calendar parts', () => {
    const at = new Date(2026, 10, 1, 15, 4);
    expect(displayDate(at, 'fr')).toBe('1er nov. 2026, 15:04');
    expect(displayDate(at, 'fr', 'date')).toBe('1er nov. 2026');
    expect(displayDate(at, 'fr', 'tableDate')).toBe('01/11/2026');
    expect(displayDate(at, 'fr', 'day')).toBe('1');
    expect(displayDate(at, 'fr', 'time')).toBe('15:04');
    expect(displayDate(at, 'fr', 'monthYear')).toBe('nov. 2026');
    expect(displayDate('2026-11-01T23:30:00Z', 'fr', 'date', '+0200')).toBe('2 nov. 2026');
    expect(displayDate('2026-11-01', 'fr', 'date', 'UTC')).toBe('1er nov. 2026');
    expect(displayDate(at, 'en-US', 'date')).toBe('Nov 1, 2026');
    expect(displayDate(at, 'es', 'date')).toBe('1 nov 2026');
  });
});
