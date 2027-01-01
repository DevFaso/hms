import { DayMonthPipe } from './day-month.pipe';

/** QA D1140: "oct. 31" in French was the English order; the reader's order now. */
describe('DayMonthPipe (QA D1140)', () => {
  const pipe = new DayMonthPipe();
  const local = new Date(2026, 9, 31, 12, 0);

  it('writes the day first in French and Spanish, the month first in English', () => {
    expect(pipe.transform(local, 'fr-BF')).toMatch(/^31 oct/);
    expect(pipe.transform(local, 'es-ES')).toMatch(/^31 oct/);
    expect(pipe.transform(local, 'en-US')).toBe('Oct 31');
  });

  // QA r129 B-02: the insurer pages (batches, payments, receivables) wrote « 1 janv. 2027 ».
  it('writes the French first of a month "1er", and only the first', () => {
    expect(pipe.transform('2027-01-01', 'fr-BF', true)).toBe('1er janv. 2027');
    expect(pipe.transform('2027-01-01', 'fr-BF')).toBe('1er janv.');
    expect(pipe.transform('2027-01-21', 'fr-BF', true)).toBe('21 janv. 2027');
    expect(pipe.transform('2027-01-31', 'fr-BF', true)).toBe('31 janv. 2027');
    expect(pipe.transform('2027-01-01', 'en-US', true)).toBe('Jan 1, 2027');
    expect(pipe.transform('2027-01-01', 'es-ES', true)).toBe('1 ene 2027');
  });

  it('includes an explicitly requested year in each supported locale', () => {
    for (const locale of ['en-US', 'fr-BF', 'es-ES']) {
      expect(pipe.transform(new Date(2024, 10, 12, 12), locale, true)).toContain('2024');
      expect(pipe.transform(local, locale)).not.toContain('2026');
    }
  });

  it('reads a zone-less server time as the same instant as its UTC form', () => {
    expect(pipe.transform('2026-11-12T23:30:00', 'en-US')).toBe(
      pipe.transform(new Date('2026-11-12T23:30:00Z'), 'en-US'),
    );
  });
  it('reads a bare calendar date as that local day, and nothing as nothing', () => {
    expect(pipe.transform('2026-10-31', 'fr-BF')).toMatch(/^31 oct/);
    expect(pipe.transform(null)).toBe('');
    expect(pipe.transform('not a date')).toBe('');
  });
});
