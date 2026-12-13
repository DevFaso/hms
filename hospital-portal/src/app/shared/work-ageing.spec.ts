import {
  appointmentNeedsReview,
  elapsedWholeMinutes,
  labourNeedsReview,
  statResultNeedsReview,
  stockCountNeedsReview,
  visitNeedsReview,
} from './work-ageing';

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

describe('labour observation follow-up', () => {
  it('uses the latest documented observation and a provisional four-hour threshold', () => {
    const now = new Date('2026-12-10T12:00:00Z');
    expect(labourNeedsReview('2026-12-10T07:59:59', [], now)).toBeTrue();
    expect(labourNeedsReview('2026-12-10T08:00:00', [], now)).toBeFalse();
    expect(labourNeedsReview('2026-12-10T06:00:00', ['2026-12-10T10:00:00'], now)).toBeFalse();
    expect(labourNeedsReview('2026-12-10T06:00:00', ['invalid'], now)).toBeFalse();
  });
});

describe('queue age', () => {
  it('computes non-negative minutes from a server timestamp', () => {
    const now = new Date('2026-12-10T12:00:00Z');
    expect(elapsedWholeMinutes('2026-12-08T12:00:00', now)).toBe(2880);
    expect(elapsedWholeMinutes('2026-12-11T12:00:00Z', now)).toBeNull();
    expect(elapsedWholeMinutes('invalid', now)).toBeNull();
  });
});

describe('visit follow-up', () => {
  it('flags only visits older than 24 hours and treats server timestamps as UTC', () => {
    const now = new Date('2026-12-10T12:00:00Z');
    expect(visitNeedsReview('2026-12-09T11:59:59', now)).toBeTrue();
    expect(visitNeedsReview('2026-12-09T12:00:00', now)).toBeFalse();
    expect(visitNeedsReview('2026-12-10T14:00:00+02:00', now)).toBeFalse();
    expect(visitNeedsReview(null, now)).toBeFalse();
    expect(visitNeedsReview('invalid', now)).toBeFalse();
  });
});

describe('STAT result follow-up', () => {
  it('flags only STAT results older than one hour', () => {
    const now = new Date('2026-12-10T12:00:00Z');
    expect(statResultNeedsReview('STAT', '2026-12-10T10:59:59', now)).toBeTrue();
    expect(statResultNeedsReview('STAT', '2026-12-10T11:00:00', now)).toBeFalse();
    expect(statResultNeedsReview('URGENT', '2026-12-10T10:00:00Z', now)).toBeFalse();
    expect(statResultNeedsReview('STAT', null, now)).toBeFalse();
  });
});

describe('stock count follow-up', () => {
  it('flags pending counts older than seven days only', () => {
    const now = new Date('2026-12-10T12:00:00Z');
    expect(stockCountNeedsReview('PENDING', '2026-12-03T11:59:59', now)).toBeTrue();
    expect(stockCountNeedsReview('PENDING', '2026-12-03T12:00:00', now)).toBeFalse();
    expect(stockCountNeedsReview('APPLIED', '2026-12-01T12:00:00', now)).toBeFalse();
    expect(stockCountNeedsReview('PENDING', null, now)).toBeFalse();
  });
});
