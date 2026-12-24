import { exactDecimal, wholeContainers, wholeFrancs } from './decimal-quantity';

describe('decimal quantities (review of #1798)', () => {
  it('counts whole containers as decimal arithmetic does', () => {
    // Math.ceil(2.1 / 0.3) is 8: the quotient is 7.000000000000001 in floating point.
    expect(wholeContainers(2.1, 0.3)).toBe(7);
    expect(wholeContainers(0.3, 0.1)).toBe(3);
    expect(wholeContainers(1.2, 0.4)).toBe(3);
    expect(wholeContainers(150, 100)).toBe(2);
    expect(wholeContainers(100, 100)).toBe(1);
    expect(wholeContainers(100.01, 100)).toBe(2);
    expect(wholeContainers(0.7, 0.1)).toBe(7);
    expect(wholeContainers(4.35, 0.15)).toBe(29);
  });

  it('leaves no residue on a product, and rounds francs half up', () => {
    expect(exactDecimal(0.3 * 10)).toBe(3);
    expect(exactDecimal(0.1 + 0.2)).toBe(0.3);
    // 1.005 * 100 is 100.49999999999999 in floating point: 100 where the server rounds 100.5 up to 101.
    expect(wholeFrancs(1.005, 100)).toBe(101);
    expect(wholeFrancs(141.67, 12)).toBe(1700);
    expect(wholeFrancs(900, 2)).toBe(1800);
  });
});
