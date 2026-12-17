import { earliestPeriodStart, latestPeriodEnd } from './date-rules';

describe('period length bounds (QA R105-06)', () => {
  it('« Au » at most maxDays − 1 days after « Du », both ends counted', () => {
    expect(latestPeriodEnd('2026-01-01', 366)).toBe('2027-01-01');
    expect(latestPeriodEnd('2024-03-01', 366)).toBe('2025-03-01');
    expect(latestPeriodEnd('2026-12-01', 92)).toBe('2027-03-02');
    expect(latestPeriodEnd('2026-03-29', 2)).toBe('2026-03-30');
  });

  it('« Du » at most maxDays − 1 days before « Au »', () => {
    expect(earliestPeriodStart('2027-01-01', 366)).toBe('2026-01-01');
    expect(earliestPeriodStart('2026-10-26', 1)).toBe('2026-10-26');
  });

  it('gives no bound without a whole day on the other end', () => {
    expect(latestPeriodEnd('', 366)).toBeNull();
    expect(latestPeriodEnd(null, 366)).toBeNull();
    expect(earliestPeriodStart('2026-02', 366)).toBeNull();
  });
});
