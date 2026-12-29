import { TestBed } from '@angular/core/testing';

import { PartographChartComponent } from './partograph-chart.component';
import { PartographEntryResponse } from '../services/labor.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function point(
  hours: number | null,
  dilation: number | null,
  descent: number | null = null,
  fhr: number | null = null,
  contractions: number | null = null,
): PartographEntryResponse {
  return {
    id: 'pe-' + hours,
    episodeId: 'e1',
    patientId: 'p1',
    observationTime: '2026-08-20T08:00:00',
    documentedAt: '2026-08-20T08:00:00',
    lateEntry: false,
    recordedByStaffName: null,
    fetalHeartRateBpm: fhr,
    liquorColour: null,
    mouldingDegree: null,
    cervicalDilationCm: dilation,
    descentFifths: descent,
    contractionsPerTenMinutes: contractions,
    contractionDurationSeconds: null,
    oxytocinDropsPerMinute: null,
    drugsGiven: null,
    ivFluids: null,
    pulseBpm: null,
    systolicBpMmHg: null,
    diastolicBpMmHg: null,
    temperatureCelsius: null,
    urineOutputMl: null,
    urineProtein: null,
    urineAcetone: null,
    notes: null,
    alerts: [],
    hoursSinceActivePhaseStart: hours,
  };
}

describe('PartographChartComponent', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [PartographChartComponent, TranslateTestingModule.forRoot()],
    }).compileComponents();
  });

  function create(entries: PartographEntryResponse[]) {
    const fixture = TestBed.createComponent(PartographChartComponent);
    fixture.componentRef.setInput('entries', entries);
    fixture.detectChanges();
    return fixture;
  }

  it('plots only entries with an active-phase offset and a value', () => {
    const fixture = create([
      point(0, 4),
      point(2, 6),
      point(null, 3), // latent phase — excluded
      point(4, null), // no dilation — excluded from dilation series
    ]);
    expect(fixture.componentInstance.dilationPointsAttr().length).toBe(2);
  });

  it('sorts points by hours for the polyline', () => {
    const fixture = create([point(3, 7), point(1, 5)]);
    const points = fixture.componentInstance.dilationPointsAttr();
    expect(points[0].hours).toBe(1);
    expect(points[1].hours).toBe(3);
  });

  it('maps dilation onto the inverted y axis (10 cm at the top)', () => {
    const fixture = create([point(0, 10), point(0, 0)]);
    const [top, bottom] = fixture.componentInstance.dilationPointsAttr();
    expect(top.y).toBeLessThan(bottom.y);
  });

  it('keeps the action line 4 hours right of the alert line', () => {
    const chart = create([]).componentInstance;
    expect(chart.actionLine().x1).toBeGreaterThan(chart.alertLine().x1);
    expect(chart.actionLine().y1).toBe(chart.alertLine().y1); // both start at 4 cm
  });

  it('QA D811: draws the action-line label right of the line, never across it', () => {
    const fixture = create([]);
    const chart = fixture.componentInstance;
    const label = (fixture.nativeElement as HTMLElement).querySelector('text.action-label');
    expect(label?.getAttribute('text-anchor')).toBe('start');
    const x = Number(label?.getAttribute('x'));
    // Starting right of the line's top end, the text never meets the line,
    // which only runs down and to the left of that point.
    expect(x).toBeGreaterThan(chart.actionLine().x2);
    // and the label (about 70 px at 8 px for the longest language) stays inside the chart.
    expect(x + 70).toBeLessThanOrEqual(chart.width);
  });

  describe('QA DV-01: no entry is left off the chart for its hour', () => {
    it('keeps the standard 12 h sheet, hour by hour, while the labour fits in it', () => {
      const fixture = create([point(0, 4), point(12, 9)]);
      const chart = fixture.componentInstance;
      expect(chart.maxHours()).toBe(12);
      expect(chart.hourGrid().map((line) => line.hour)).toEqual([
        0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12,
      ]);
      expect(chart.dilationPointsAttr().length).toBe(2);
      expect(
        (fixture.nativeElement as HTMLElement).querySelector(
          '[data-testid="partograph-axis-extended"]',
        ),
      ).toBeNull();
    });

    it('stretches the time axis to the latest entry and draws it inside the frame', () => {
      const fixture = create([point(0, 4, 4, 140, 3), point(54, 9, 1, 172, 4)]);
      const chart = fixture.componentInstance;
      const host = fixture.nativeElement as HTMLElement;

      expect(chart.maxHours()).toBeGreaterThanOrEqual(54);
      for (const series of [
        chart.fhrPointsAttr(),
        chart.dilationPointsAttr(),
        chart.descentPointsAttr(),
        chart.contractionPointsAttr(),
      ]) {
        expect(series.length).toBe(2);
        for (const p of series) {
          expect(p.x).toBeGreaterThanOrEqual(chart.padLeft);
          expect(p.x).toBeLessThanOrEqual(chart.width - chart.padRight);
        }
      }
      expect(host.querySelectorAll('circle.fhr-point').length).toBe(2);
      // At most twelve intervals, so the hour labels never run into each other.
      expect(chart.hourGrid().length).toBeLessThanOrEqual(13);
      expect(chart.hourGrid().at(-1)!.hour).toBe(chart.maxHours());
      expect(host.querySelector('[data-testid="partograph-axis-extended"]')).not.toBeNull();
    });

    it('never drops an entry however long the labour (every hour from 0 to 400)', () => {
      for (const hours of [12.1, 13, 24, 25, 47.9, 72, 116.5, 400]) {
        const chart = create([point(1, 5), point(hours, 8)]).componentInstance;
        const points = chart.dilationPointsAttr();
        expect(points.length).withContext(`${hours} h`).toBe(2);
        expect(points[1].x)
          .withContext(`${hours} h`)
          .toBeLessThanOrEqual(chart.width - chart.padRight);
        expect(chart.hourGrid().length).withContext(`${hours} h`).toBeLessThanOrEqual(13);
      }
    });

    it('keeps the alert and action lines on their hours when the axis is stretched', () => {
      const chart = create([point(0, 4), point(48, 9)]).componentInstance;
      const hourWidth = (chart.width - chart.padLeft - chart.padRight) / chart.maxHours();
      // Alert line from 0 h to 6 h, action line from 4 h to 10 h: the origin has not moved.
      expect(chart.alertLine().x1).toBeCloseTo(chart.padLeft, 5);
      expect(chart.alertLine().x2).toBeCloseTo(chart.padLeft + 6 * hourWidth, 5);
      expect(chart.actionLine().x1).toBeCloseTo(chart.padLeft + 4 * hourWidth, 5);
      expect(chart.actionLine().x2).toBeCloseTo(chart.padLeft + 10 * hourWidth, 5);
      // A dilation charted at 6 h and 10 cm sits on the alert line's end, as on the 12 h sheet.
      const onLine = create([point(6, 10), point(48, 9)]).componentInstance;
      expect(onLine.dilationPointsAttr()[0].x).toBeCloseTo(onLine.alertLine().x2, 5);
      expect(onLine.dilationPointsAttr()[0].y).toBeCloseTo(onLine.alertLine().y2, 5);
    });

    it('keeps both line labels inside the frame and apart on a stretched axis', () => {
      const fixture = create([point(0, 4), point(116, 9)]);
      const chart = fixture.componentInstance;
      const host = fixture.nativeElement as HTMLElement;
      const alert = host.querySelector('text.alert-label')!;
      const action = host.querySelector('text.action-label')!;

      expect(alert.getAttribute('text-anchor')).toBe('start');
      expect(Number(alert.getAttribute('x'))).toBeGreaterThanOrEqual(chart.padLeft);
      expect(Number(action.getAttribute('x')) + 70).toBeLessThanOrEqual(chart.width);
      // 8 px text: more than a line apart.
      expect(
        Number(action.getAttribute('y')) - Number(alert.getAttribute('y')),
      ).toBeGreaterThanOrEqual(10);
    });

    it('QA DV-05: on a stretched axis the dilation title is out of the path of the lines and labels', () => {
      for (const hours of [13, 30, 54, 72.5, 125, 400]) {
        const fixture = create([point(0, 4), point(hours, 9)]);
        const chart = fixture.componentInstance;
        const host = fixture.nativeElement as HTMLElement;
        const title = host.querySelector('text.dilation-title')!;
        const alert = host.querySelector('text.alert-label')!;

        // Above the frame (the lines live inside it), ending at its right edge.
        expect(Number(title.getAttribute('y')))
          .withContext(`${hours} h`)
          .toBeLessThan(chart.padTop);
        expect(title.getAttribute('text-anchor')).toBe('end');
        expect(Number(title.getAttribute('x'))).toBe(chart.width - chart.padRight);
        // The alert label shares that line: it starts at the left and, about 60 px long, ends well
        // before the title begins (about 90 px for the longest language).
        expect(Number(alert.getAttribute('x')) + 60)
          .withContext(`${hours} h`)
          .toBeLessThan(chart.width - chart.padRight - 90);
        // The action label is inside the frame, a line lower.
        expect(Number(host.querySelector('text.action-label')!.getAttribute('y'))).toBeGreaterThan(
          chart.padTop,
        );
      }
    });

    it('the standard sheet keeps its title in the top-left corner of the frame', () => {
      const fixture = create([point(0, 4), point(11, 9)]);
      const chart = fixture.componentInstance;
      const title = (fixture.nativeElement as HTMLElement).querySelector('text.dilation-title')!;
      expect(title.getAttribute('text-anchor')).toBe('start');
      expect(Number(title.getAttribute('y'))).toBeGreaterThan(chart.padTop);
    });

    it('an entry with nothing to plot does not stretch the axis', () => {
      // A pulse, a blood pressure or a note at 30 h: in the table, not on the chart.
      const chart = create([point(1, 5, 4, 140, 3), point(30, null)]).componentInstance;
      expect(chart.maxHours()).toBe(12);
      expect(chart.axisExtended()).toBeFalse();
      // Any one plotted value at that hour does.
      for (const late of [point(30, 8), point(30, null, 2), point(30, null, null, 150)]) {
        expect(create([point(1, 5), late]).componentInstance.maxHours()).toBeGreaterThanOrEqual(30);
      }
      expect(
        create([point(1, 5), point(30, null, null, null, 0)]).componentInstance.maxHours(),
      ).toBeGreaterThanOrEqual(30);
    });

    it('a value beyond the scale is drawn at its edge, not outside the frame', () => {
      const chart = create([point(1, 11, 6)]).componentInstance;
      expect(chart.dilationPointsAttr()[0].y).toBe(chart.padTop);
      expect(chart.descentPointsAttr()[0].y).toBeGreaterThanOrEqual(chart.padTop);
    });
  });

  it('renders descent as a separate series', () => {
    const fixture = create([point(1, 6, 3)]);
    expect(fixture.componentInstance.descentPointsAttr().length).toBe(1);
    expect(fixture.componentInstance.descentPointsAttr()[0].value).toBe(3);
  });

  it('QA D6101: with nothing to plot, the frame, the WHO lines and a hint are drawn', () => {
    const fixture = create([point(null, 3, null, 140, 2)]); // latent phase only
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('svg')).not.toBeNull();
    expect(host.querySelector('text.alert-label')).not.toBeNull();
    expect(host.querySelector('text.action-label')).not.toBeNull();
    expect(host.querySelector('rect.fhr-band')).not.toBeNull();
    expect(host.querySelector('[data-testid="partograph-empty"]')).not.toBeNull();
    expect(fixture.componentInstance.isEmpty()).toBeTrue();
  });

  it('a recorded zero contractions is drawn, not left blank', () => {
    const fixture = create([point(1, 5, 4, 150, 0)]);
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelectorAll('line.contraction-zero').length).toBe(1);
  });

  it('QA D6101: plots the fetal heart rate and the contractions on their own strips', () => {
    const fixture = create([point(1, 5, 4, 150, 3), point(2, 6, 3, 100, 4)]);
    const chart = fixture.componentInstance;
    const host = fixture.nativeElement as HTMLElement;
    expect(chart.fhrPointsAttr().length).toBe(2);
    expect(chart.contractionPointsAttr().length).toBe(2);
    expect(host.querySelectorAll('circle.fhr-point').length).toBe(2);
    expect(host.querySelectorAll('rect.contraction-bar').length).toBe(2);
    expect(host.querySelector('[data-testid="partograph-empty"]')).toBeNull();
    // The heart-rate strip sits above the cervicogram, the contractions below it.
    for (const p of chart.fhrPointsAttr()) {
      expect(p.y).toBeGreaterThanOrEqual(chart.fhrTop);
      expect(p.y).toBeLessThanOrEqual(chart.fhrTop + chart.fhrHeight);
    }
    for (const p of chart.contractionPointsAttr()) {
      expect(p.y).toBeGreaterThanOrEqual(chart.contractionTop);
    }
    // A bradycardia reads below the normal band.
    const slow = chart.fhrPointsAttr().find((p) => p.value === 100);
    expect(slow!.y).toBeGreaterThan(chart.fhrYFor(chart.fhrNormalLow));
  });

  it('QA D6101: a heart rate off the strip is drawn at its edge, never outside the frame', () => {
    const chart = create([]).componentInstance;
    expect(chart.fhrYFor(300)).toBe(chart.fhrTop);
    expect(chart.fhrYFor(20)).toBe(chart.fhrTop + chart.fhrHeight);
  });
});
