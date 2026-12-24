import { beforeOrderReasonGiven, collectedBeforeOrder } from './before-order';
import { toLocalInputValue } from '../date-utils';

describe('collectedBeforeOrder', () => {
  const ordered = '2026-12-01T09:10:42';

  it('is true only for a time before the minute of the order', () => {
    expect(collectedBeforeOrder(toLocalInputValue('2026-12-01T09:09:00'), ordered)).toBeTrue();
    expect(collectedBeforeOrder(toLocalInputValue('2026-12-01T09:10:00'), ordered)).toBeFalse();
    expect(collectedBeforeOrder(toLocalInputValue('2026-12-01T10:00:00'), ordered)).toBeFalse();
  });

  it('asks nothing while a time is missing', () => {
    expect(collectedBeforeOrder('', ordered)).toBeFalse();
    expect(collectedBeforeOrder('2026-12-01T09:09', null)).toBeFalse();
  });

  it('takes a reason of 3 to 500 characters, trimmed', () => {
    expect(beforeOrderReasonGiven('  ab ')).toBeFalse();
    expect(beforeOrderReasonGiven('abc')).toBeTrue();
    expect(beforeOrderReasonGiven('x'.repeat(501))).toBeFalse();
  });
});
