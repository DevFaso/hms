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
    expect(chart.actionLine.x1).toBeGreaterThan(chart.alertLine.x1);
    expect(chart.actionLine.y1).toBe(chart.alertLine.y1); // both start at 4 cm
  });

  it('QA D811: draws the action-line label right of the line, never across it', () => {
    const fixture = create([]);
    const chart = fixture.componentInstance;
    const label = (fixture.nativeElement as HTMLElement).querySelector('text.action-label');
    expect(label?.getAttribute('text-anchor')).toBe('start');
    const x = Number(label?.getAttribute('x'));
    // Starting right of the line's top end, the text never meets the line,
    // which only runs down and to the left of that point.
    expect(x).toBeGreaterThan(chart.actionLine.x2);
    // and the label (about 70 px at 8 px for the longest language) stays inside the chart.
    expect(x + 70).toBeLessThanOrEqual(chart.width);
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
