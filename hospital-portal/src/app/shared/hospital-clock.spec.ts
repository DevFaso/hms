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
  });
});
