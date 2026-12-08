import { LabResultSummary } from '../../services/patient-portal.service';
import {
  comparableLabRange,
  fallbackTrendAxis,
  labTrendAxis,
  labTrendBeyondHistory,
  exactLabNumber,
  labFlagTone,
  labRangeBar,
  labTrend,
  parseLabReferenceRange,
} from './lab-range-trend';

function lab(overrides: Partial<LabResultSummary> = {}): LabResultSummary {
  return {
    id: 'r',
    testName: 'Glycémie',
    testCode: 'GLU',
    result: '5.2',
    referenceRange: '3.9 - 6.1 mmol/L',
    status: 'NORMAL',
    collectedDate: '2026-11-20T08:00:00',
    released: true,
    isPending: false,
    isAbnormal: false,
    unit: 'mmol/L',
    orderedBy: '',
    performedBy: '',
    category: '',
    notes: '',
    resultedAt: '2026-11-20T09:00:00',
    ...overrides,
  };
}

/** An earlier result of the same test, `day` of November. */
const earlier = (id: string, day: number, overrides: Partial<LabResultSummary> = {}) =>
  lab({ id, collectedDate: `2026-11-${String(day).padStart(2, '0')}T08:00:00`, ...overrides });

describe('exactLabNumber', () => {
  it('reads one number with a dot or a comma', () => {
    expect(exactLabNumber('7.9')).toBe(7.9);
    expect(exactLabNumber(' 7,9 ')).toBe(7.9);
    expect(exactLabNumber('-2')).toBe(-2);
  });

  it('reads nothing from a comparator, a word, a ratio or an empty value', () => {
    for (const value of ['<0.5', '> 1', 'Négatif', '1/64', '1 200', '', null, undefined]) {
      expect(exactLabNumber(value)).withContext(String(value)).toBeNull();
    }
  });
});

describe('parseLabReferenceRange', () => {
  it('reads the two limits and the unit the server wrote', () => {
    expect(parseLabReferenceRange('12 - 15.5 g/dL')).toEqual({ low: 12, high: 15.5, unit: 'g/dL' });
    expect(parseLabReferenceRange('0.7 - 1.1')).toEqual({ low: 0.7, high: 1.1, unit: '' });
    expect(parseLabReferenceRange('-5 - -2 mV')).toEqual({ low: -5, high: -2, unit: 'mV' });
  });

  it('reads a one-sided range as half-open', () => {
    expect(parseLabReferenceRange('<= 5 mmol/L')).toEqual({ low: null, high: 5, unit: 'mmol/L' });
    expect(parseLabReferenceRange('< 5')).toEqual({ low: null, high: 5, unit: '' });
    expect(parseLabReferenceRange('>= 4 g/L')).toEqual({ low: 4, high: null, unit: 'g/L' });
    expect(parseLabReferenceRange('≥ 4')).toEqual({ low: 4, high: null, unit: '' });
  });

  it('reads no range from an expected answer, an empty text or reversed limits', () => {
    for (const text of ['Négatif', '', null, undefined, '6 - 4', '5 - 5', '1-2-3']) {
      expect(parseLabReferenceRange(text)).withContext(String(text)).toBeNull();
    }
  });
});

describe('comparableLabRange', () => {
  it('refuses a range in another unit, a result the server did not compare, a pending row', () => {
    expect(comparableLabRange(lab({ unit: 'g/L' }))).toBeNull();
    expect(comparableLabRange(lab({ rangeNotComparable: true }))).toBeNull();
    expect(comparableLabRange(lab({ isPending: true, released: false }))).toBeNull();
  });

  it('accepts the same unit in another case, and a range or a result that states no unit', () => {
    expect(comparableLabRange(lab({ unit: 'MMOL/L' }))?.high).toBe(6.1);
    expect(comparableLabRange(lab({ referenceRange: '3.9 - 6.1' }))?.high).toBe(6.1);
    expect(comparableLabRange(lab({ unit: '' }))?.high).toBe(6.1);
  });
});

describe('labFlagTone', () => {
  it('maps the status the server sent, and nothing else', () => {
    expect(labFlagTone('NORMAL')).toBe('normal');
    expect(labFlagTone('ABNORMAL_LOW')).toBe('low');
    expect(labFlagTone('ABNORMAL_HIGH')).toBe('high');
    // The server can also send the bare direction.
    expect(labFlagTone('LOW')).toBe('low');
    expect(labFlagTone('HIGH')).toBe('high');
    expect(labFlagTone('ABNORMAL')).toBe('abnormal');
    expect(labFlagTone('CRITICAL')).toBe('critical');
    for (const status of ['UNKNOWN', 'QUALITATIVE', 'PENDING', '', null, undefined]) {
      expect(labFlagTone(status)).withContext(String(status)).toBe('none');
    }
  });
});

describe('labRangeBar', () => {
  it('puts the range in the middle third and the value where it falls', () => {
    const bar = labRangeBar(lab({ result: '5', referenceRange: '4 - 6 mmol/L' }));
    expect(bar).toEqual({
      low: 4,
      high: 6,
      position: 0.5,
      bandStart: 1 / 3,
      bandEnd: 2 / 3,
      clipped: false,
      tone: 'normal',
    });
    expect(labRangeBar(lab({ result: '4', referenceRange: '4 - 6' }))?.position).toBeCloseTo(1 / 3);
    expect(labRangeBar(lab({ result: '8', referenceRange: '4 - 6' }))?.position).toBe(1);
  });

  it('keeps the marker on the track and says so when the value is beyond it', () => {
    const bar = labRangeBar(lab({ result: '20', referenceRange: '4 - 6 mmol/L' }));
    expect(bar?.position).toBe(1);
    expect(bar?.clipped).toBeTrue();
    expect(labRangeBar(lab({ result: '0', referenceRange: '4 - 6' }))?.clipped).toBeTrue();
    expect(labRangeBar(lab({ result: '2', referenceRange: '4 - 6' }))?.clipped).toBeFalse();
  });

  it('colours the marker with the flag the server sent, never with its position', () => {
    // In range by the numbers, flagged high by the analyser: the server's word stands.
    const flagged = lab({ result: '5', referenceRange: '4 - 6', status: 'ABNORMAL_HIGH' });
    expect(labRangeBar(flagged)?.tone).toBe('high');
    // Out of range by the numbers, sent NORMAL: not re-graded here either.
    expect(labRangeBar(lab({ result: '9', referenceRange: '4 - 6' }))?.tone).toBe('normal');
    expect(labRangeBar(lab({ status: 'CRITICAL' }))?.tone).toBe('critical');
    expect(labRangeBar(lab({ status: 'NORMAL', isUngraded: true }))?.tone).toBe('none');
  });

  it('draws a one-sided range half-open, its limit at the centre', () => {
    const upper = labRangeBar(lab({ result: '2.5', referenceRange: '<= 5 mmol/L' }));
    expect(upper).toEqual({
      low: null,
      high: 5,
      position: 0.25,
      bandStart: 0,
      bandEnd: 0.5,
      clipped: false,
      tone: 'normal',
    });
    const lower = labRangeBar(lab({ result: '6', referenceRange: '>= 4' }));
    expect(lower?.bandStart).toBe(0.5);
    expect(lower?.bandEnd).toBe(1);
    expect(lower?.position).toBe(0.75);
    expect(labRangeBar(lab({ result: '5', referenceRange: '<= 5' }))?.position).toBe(0.5);
    expect(labRangeBar(lab({ result: '11', referenceRange: '<= 5' }))?.clipped).toBeTrue();
    // A limit of zero: half the track is one unit.
    expect(labRangeBar(lab({ result: '0.5', referenceRange: '<= 0' }))?.position).toBe(0.75);
  });

  it('draws no bar for a non-numeric result, a text range, a pending or uncompared result', () => {
    expect(labRangeBar(lab({ result: 'Négatif', referenceRange: 'Négatif', unit: '' }))).toBeNull();
    expect(labRangeBar(lab({ result: '<0.5' }))).toBeNull();
    expect(labRangeBar(lab({ referenceRange: 'Négatif' }))).toBeNull();
    expect(labRangeBar(lab({ referenceRange: '' }))).toBeNull();
    expect(labRangeBar(lab({ isPending: true, released: false, result: '' }))).toBeNull();
    expect(labRangeBar(lab({ rangeNotComparable: true }))).toBeNull();
    expect(labRangeBar(lab({ unit: 'g/L' }))).toBeNull();
  });
});

describe('labTrend', () => {
  it('orders the same test oldest to newest and ends at the selected result', () => {
    const selected = lab();
    const trend = labTrend(selected, [
      selected,
      earlier('b', 10, { result: '6.4', status: 'ABNORMAL_HIGH' }),
      earlier('a', 2, { result: '4,8' }),
    ]);
    expect(trend?.points.map((p) => p.id)).toEqual(['a', 'b', 'r']);
    expect(trend?.points.map((p) => p.value)).toEqual([4.8, 6.4, 5.2]);
    expect(trend?.points.map((p) => p.tone)).toEqual(['normal', 'high', 'normal']);
    expect(trend?.unit).toBe('mmol/L');
    expect(trend?.band).toEqual({ low: 3.9, high: 6.1 });
  });

  it('never mixes another unit, another test, a pending or a non-numeric result', () => {
    const trend = labTrend(lab(), [
      earlier('same', 1),
      earlier('other-unit', 2, { unit: 'g/L', result: '0.9' }),
      earlier('other-case', 3, { unit: 'MMOL/L' }),
      earlier('other-test', 4, { testCode: 'HBA1C' }),
      earlier('pending', 5, { isPending: true, released: false, result: '', status: 'PENDING' }),
      earlier('text', 6, { result: '<3' }),
      earlier('undated', 7, { collectedDate: '', resultedAt: '' }),
    ]);
    expect(trend?.points.map((p) => p.id)).toEqual(['same', 'r']);
  });

  it('is hidden with fewer than two points', () => {
    expect(labTrend(lab(), [lab()])).toBeNull();
    expect(labTrend(lab(), [])).toBeNull();
    expect(labTrend(lab(), [earlier('g', 3, { unit: 'g/L' })])).toBeNull();
  });

  it('is hidden when the selected result cannot be a point or has no test code', () => {
    const others = [earlier('a', 1), earlier('b', 2)];
    expect(labTrend(lab({ result: 'Négatif' }), others)).toBeNull();
    expect(
      labTrend(
        lab({ testCode: '' }),
        others.map((o) => ({ ...o, testCode: '' })),
      ),
    ).toBeNull();
    expect(labTrend(lab({ isPending: true, released: false }), others)).toBeNull();
  });

  it('leaves out results dated after the selected one', () => {
    const selected = earlier('sel', 10);
    const trend = labTrend(selected, [earlier('later', 15), selected, earlier('before', 5)]);
    expect(trend?.points.map((p) => p.id)).toEqual(['before', 'sel']);
  });

  it('keeps the last ten: the selected result and the nine before it', () => {
    const rows = Array.from({ length: 14 }, (_, i) => earlier(`e${i + 1}`, i + 1));
    const trend = labTrend(lab(), rows);
    expect(trend?.points.length).toBe(10);
    expect(trend?.points[0].id).toBe('e6');
    expect(trend?.points.at(-1)?.id).toBe('r');
  });

  it('counts a result once, and uses the result date when no collection date is known', () => {
    const selected = lab();
    const a = earlier('a', 1, { collectedDate: '', resultedAt: '2026-11-01T10:00:00' });
    const trend = labTrend(selected, [a, a, selected]);
    expect(trend?.points.map((p) => p.id)).toEqual(['a', 'r']);
    expect(trend?.points[0].date).toBe('2026-11-01T10:00:00');
  });

  it('shades the selected result’s own range, half-open or none', () => {
    const others = [earlier('a', 1)];
    expect(labTrend(lab({ referenceRange: '<= 6.1 mmol/L' }), others)?.band).toEqual({
      low: null,
      high: 6.1,
    });
    expect(labTrend(lab({ referenceRange: '' }), others)?.band).toBeNull();
    expect(labTrend(lab({ referenceRange: '70 - 110 mg/dL' }), others)?.band).toBeNull();
  });
});

describe('labTrendAxis', () => {
  const hba1c = (id: string, day: number) =>
    earlier(id, day, { testCode: 'HBA1C', result: '6.5', unit: '%', referenceRange: '' });

  it('all-equal values with no band stay inside the axis, with or without a round one', () => {
    const trend = labTrend(hba1c('b', 20), [hba1c('a', 5)]);
    expect(trend?.band).toBeNull();
    for (const axis of [labTrendAxis(trend!), labTrendAxis(trend!, () => null)]) {
      expect(axis.min).toBeLessThan(6.5);
      expect(axis.max).toBeGreaterThan(6.5);
    }
    const fallback = labTrendAxis(trend!, () => null);
    expect(fallback.min).toBeCloseTo(5.85);
    expect(fallback.max).toBeCloseTo(7.15);
  });

  it('the fallback pads a zero by one and keeps distinct values as they are', () => {
    expect(fallbackTrendAxis([0, 0])).toEqual({ min: -1, max: 1, decimals: 2, ticks: [-1, 1] });
    expect(fallbackTrendAxis([2, 8, 5])).toEqual({ min: 2, max: 8, decimals: 2, ticks: [2, 8] });
    const negative = fallbackTrendAxis([-4]);
    expect(negative.min).toBeCloseTo(-4.4);
    expect(negative.max).toBeCloseTo(-3.6);
  });
});

describe('labTrendBeyondHistory', () => {
  const read = [earlier('n1', 25), earlier('n2', 22)];

  it('is true only when the history was cut and the result is at or before its oldest row', () => {
    expect(labTrendBeyondHistory(earlier('old', 3), { items: read, truncated: true })).toBeTrue();
    expect(labTrendBeyondHistory(earlier('edge', 22), { items: read, truncated: true })).toBeTrue();
    expect(labTrendBeyondHistory(earlier('new', 24), { items: read, truncated: true })).toBeFalse();
    expect(labTrendBeyondHistory(earlier('old', 3), { items: read, truncated: false })).toBeFalse();
  });

  it('the oldest row read is itself at the edge of a cut history', () => {
    expect(labTrendBeyondHistory(read[1], { items: read, truncated: true })).toBeTrue();
    expect(labTrendBeyondHistory(read[0], { items: read, truncated: true })).toBeFalse();
  });
});
