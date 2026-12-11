import { appointmentNeedsReview } from './work-ageing';

describe('appointment follow-up', () => {
  const now = new Date('2026-12-10T00:05:00Z');

  it('flags past scheduled and confirmed appointments using the Ouagadougou day', () => {
    expect(appointmentNeedsReview('SCHEDULED', '2026-12-09', now)).toBeTrue();
    expect(appointmentNeedsReview('CONFIRMED', '2026-12-09', now)).toBeTrue();
    expect(appointmentNeedsReview('SCHEDULED', '2026-12-10', now)).toBeFalse();
  });

  it('does not flag completed, future or invalid appointments', () => {
    expect(appointmentNeedsReview('COMPLETED', '2026-12-09', now)).toBeFalse();
    expect(appointmentNeedsReview('SCHEDULED', '2026-12-11', now)).toBeFalse();
    expect(appointmentNeedsReview('SCHEDULED', 'not-a-date', now)).toBeFalse();
    expect(appointmentNeedsReview('SCHEDULED', '2026-02-30', now)).toBeFalse();
  });
});
