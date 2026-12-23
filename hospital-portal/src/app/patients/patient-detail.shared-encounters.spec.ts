import { ChartReview } from '../services/chart-review.service';
import { sharedEncounterCount } from './patient-detail';

/** QA R116-P5-10 (Rex review of #1778): the « visits at other hospitals » count is the server's, not the page's. */
describe('sharedEncounterCount', () => {
  const visit = (i: number, hospitalId: string | null) => ({ id: `e-${i}`, hospitalId }) as never;

  function chart(rows: ReturnType<typeof visit>[], total?: number): ChartReview {
    return {
      patientId: 'p-1',
      hospitalId: 'h-here',
      encounters: rows,
      totals: total === undefined ? null : { encounters: total },
    } as unknown as ChartReview;
  }

  it('counts every visit of another hospital past the first page', () => {
    const page = Array.from({ length: 100 }, (_, i) => visit(i, 'h-other'));
    expect(sharedEncounterCount(chart(page, 101))).toBe(101);
  });

  it('never counts the reader’s own visits or a visit naming no hospital', () => {
    expect(
      sharedEncounterCount(chart([visit(1, 'h-other'), visit(2, 'h-here'), visit(3, null)], 3)),
    ).toBe(1);
  });

  it('falls back to the page when the server sends no total', () => {
    expect(sharedEncounterCount(chart([visit(1, 'h-other'), visit(2, 'h-here')]))).toBe(1);
  });

  it('is zero without a reading hospital', () => {
    expect(sharedEncounterCount(null)).toBe(0);
  });
});
