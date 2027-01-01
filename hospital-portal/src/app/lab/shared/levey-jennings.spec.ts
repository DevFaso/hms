import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { LabQcEvent } from '../../services/lab.service';
import { buildLeveyJenningsGroups, LjGroup } from './levey-jennings';
import { LeveyJenningsChartComponent } from './levey-jennings-chart.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

function run(measuredValue: number, recordedAt: string, target = true): LabQcEvent {
  return {
    qcLevel: 'LOW_CONTROL',
    measuredValue,
    recordedAt,
    targetMean: target ? 4 : null,
    targetSd: target ? 0.1 : null,
  } as LabQcEvent;
}

describe('Levey-Jennings geometry (r96 QC3)', () => {
  it('keeps rejected points visible outside the baseline', () => {
    const [group] = buildLeveyJenningsGroups(
      [3, 4, 5, 4.1].map((value, i) => ({
        ...run(value, `2026-01-0${i + 1}T00:00:00`, false),
        passed: i !== 3,
      })),
    );
    expect(group.mean).toBe(4);
    expect(group.points[3].zone).toBe('fail');
  });
  it('keeps a run far outside ±3 SD, and every limit line, inside the plot with a margin', () => {
    // Target 4.0 ± 0.1: 4.9 is nine SD above the mean. It used to be drawn above the plot.
    const [group] = buildLeveyJenningsGroups([
      run(4.02, '2026-11-27T05:52:00'),
      run(4.9, '2026-11-27T05:53:00'),
      run(3.2, '2026-11-28T16:59:00'),
    ]);

    const marks = [...group.points.map((p) => p.y), ...group.lines.map((l) => l.y)];
    expect(marks.length).toBe(3 + 7);
    for (const y of marks) {
      expect(y).toBeGreaterThan(2);
      expect(y).toBeLessThan(98);
    }
    for (const p of group.points) {
      expect(p.x).toBeGreaterThan(0);
      expect(p.x).toBeLessThan(100);
    }
    // The bands tile the plot from top to bottom with no gap.
    expect(group.bands[0].y).toBe(0);
    const last = group.bands[group.bands.length - 1];
    expect(last.y + last.height).toBeCloseTo(100, 6);
    expect(group.bands.every((b) => b.height > 0)).toBeTrue();
  });

  it('classifies points by their distance from the mean in SD', () => {
    const [group] = buildLeveyJenningsGroups([
      run(4.05, '2026-11-27T05:52:00'),
      run(4.15, '2026-11-27T06:52:00'),
      run(4.35, '2026-11-27T07:52:00'),
    ]);
    expect(group.points.map((p) => p.zone)).toEqual(['ok', 'warn', 'fail']);
    expect(group.segments.length).toBe(2);
  });

  it('labels runs of distinct days by their day', () => {
    const [group] = buildLeveyJenningsGroups([
      run(4, '2026-11-26T08:00:00'),
      run(4.1, '2026-11-27T08:00:00'),
      run(3.9, '2026-11-28T08:00:00'),
    ]);
    const labels = group.xAxisLabels.map((l) => l.label);
    expect(labels.length).toBe(3);
    expect(new Set(labels).size).toBe(3);
    expect(labels.some((l) => l.includes(':'))).toBeFalse();
    expect(group.xAxisLabels.map((l) => l.anchor)).toEqual(['start', 'middle', 'end']);
  });

  it('names a day once and shows the time of a later run of that day', () => {
    const [group] = buildLeveyJenningsGroups([
      run(4, '2026-11-27T05:52:00'),
      run(4.1, '2026-11-28T09:10:00'),
      run(3.9, '2026-11-28T16:59:00'),
    ]);
    const labels = group.xAxisLabels.map((l) => l.label);
    expect(labels.length).toBe(3);
    expect(new Set(labels).size).toBe(3);
    expect(labels.map((l) => l.includes(':'))).toEqual([false, false, true]);
    expect(labels[2]).toContain('59');
  });

  it('never prints the same X label twice (runs recorded in the same minute)', () => {
    // The QA data: six runs at 05:52 on the 27th, six at 16:59 on the 28th.
    const events = [
      ...Array.from({ length: 6 }, () => run(4.02, '2026-11-27T05:52:00')),
      ...Array.from({ length: 6 }, () => run(4.03, '2026-11-28T16:59:00')),
    ];
    const [group] = buildLeveyJenningsGroups(events);
    const labels = group.xAxisLabels.map((l) => l.label);
    expect(labels.length).toBe(2);
    expect(new Set(labels).size).toBe(2);
  });

  it('labels only the lines that are far enough apart to read', () => {
    const [near] = buildLeveyJenningsGroups([
      run(4, '2026-11-26T08:00:00'),
      run(4.1, '2026-11-27T08:00:00'),
      run(3.9, '2026-11-28T08:00:00'),
    ]);
    expect(near.yAxisLabels.length).toBe(7);

    // A run 200 SD away leaves about one pixel per SD: only the mean is labelled.
    const [far] = buildLeveyJenningsGroups([
      run(4, '2026-11-26T08:00:00'),
      run(24, '2026-11-27T08:00:00'),
      run(3.9, '2026-11-28T08:00:00'),
    ]);
    expect(far.yAxisLabels.length).toBe(1);
    expect(far.points.every((p) => p.y > 2 && p.y < 98)).toBeTrue();
  });

  it('needs three runs when the director set no target', () => {
    const [group] = buildLeveyJenningsGroups([
      run(4, '2026-11-26T08:00:00', false),
      run(4.1, '2026-11-27T08:00:00', false),
    ]);
    expect(group.insufficient).toBeTrue();
  });
});

@Component({
  imports: [LeveyJenningsChartComponent],
  template: `<app-levey-jennings-chart [group]="group" />`,
})
class HostComponent {
  group!: LjGroup;
}

describe('LeveyJenningsChartComponent (r96 QC3)', () => {
  it('draws a full-width plot with the legend and the axis labels outside it', () => {
    TestBed.configureTestingModule({ imports: [HostComponent, TranslateTestingModule.forRoot()] });
    const fixture = TestBed.createComponent(HostComponent);
    fixture.componentInstance.group = buildLeveyJenningsGroups([
      run(4.02, '2026-11-27T05:52:00'),
      run(4.9, '2026-11-27T05:53:00'),
      run(4.03, '2026-11-28T16:59:00'),
    ])[0];
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    el.style.display = 'block';
    el.style.width = '900px';

    const svg = el.querySelector('svg.lj-chart') as SVGSVGElement;
    // No viewBox: nothing is scaled, the plot simply takes the width it is given.
    expect(svg.hasAttribute('viewBox')).toBeFalse();
    expect(svg.querySelectorAll('circle.lj-point').length).toBe(3);
    expect(svg.querySelectorAll('text').length).toBe(0);

    const plot = svg.getBoundingClientRect();
    expect(plot.width).toBeGreaterThan(700);
    for (const point of Array.from(svg.querySelectorAll('circle.lj-point'))) {
      const box = point.getBoundingClientRect();
      expect(box.top).toBeGreaterThanOrEqual(plot.top);
      expect(box.bottom).toBeLessThanOrEqual(plot.bottom);
    }

    const legend = el.querySelector('.lj-legend') as HTMLElement;
    expect(legend.children.length).toBe(3);
    expect(legend.getBoundingClientRect().top).toBeGreaterThanOrEqual(plot.bottom);
    for (const label of Array.from(el.querySelectorAll('.lj-y span'))) {
      expect(label.getBoundingClientRect().right).toBeLessThanOrEqual(plot.left);
    }
    for (const label of Array.from(el.querySelectorAll('.lj-x span'))) {
      expect(label.getBoundingClientRect().top).toBeGreaterThanOrEqual(plot.bottom);
    }
  });
});
