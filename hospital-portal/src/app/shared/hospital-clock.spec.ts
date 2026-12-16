import { DEFAULT_HOSPITAL_TIME_ZONE, displayTimeZone, hospitalClock } from './hospital-clock';
import { hospitalDateTimeInput, hospitalDateTimeToServer } from './hospital-wall-time';

describe('hospital admission wall times', () => {
  it('uses the selected hospital zone regardless of the browser zone', () => {
    const instant = new Date('2026-12-12T14:15:00Z');
    expect(hospitalDateTimeInput(instant, 'Africa/Ouagadougou')).toBe('2026-12-12T14:15');
    expect(hospitalDateTimeInput(instant, 'America/New_York')).toBe('2026-12-12T09:15');
    expect(hospitalDateTimeToServer('2026-12-12T09:15', 'America/New_York')).toBe(
      '2026-12-12T14:15:00',
    );
  });

  it('rejects a daylight-saving gap rather than saving a different instant', () => {
    expect(() => hospitalDateTimeToServer('2026-03-08T02:30', 'America/New_York')).toThrow();
    expect(() => hospitalDateTimeToServer('2026-11-01T01:30', 'America/New_York')).toThrow();
  });
});

describe('hospitalClock (r100: the hospital clock, never the PC clock)', () => {
  afterEach(() => displayTimeZone.set(DEFAULT_HOSPITAL_TIME_ZONE));

  it('reads 01:15 UTC as 01:15 in Ouagadougou and 20:15 the day before in New York', () => {
    const instant = new Date('2026-12-14T01:15:00Z');
    displayTimeZone.set('Africa/Ouagadougou');
    expect(hospitalClock(instant)).toEqual({ hour: 1, minute: 15 });
    displayTimeZone.set('America/New_York');
    expect(hospitalClock(instant)).toEqual({ hour: 20, minute: 15 });
  });
});
