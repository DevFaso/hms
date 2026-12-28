import { formatDate } from '@angular/common';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { Observable, Subject, of, throwError } from 'rxjs';

import { ChartReviewComponent } from './chart-review.component';
import { ChartReview, ChartReviewService } from '../../services/chart-review.service';
import { RoleContextService } from '../../core/role-context.service';
import en from '../../../assets/i18n/en.json';
import es from '../../../assets/i18n/es.json';
import fr from '../../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('ChartReviewComponent', () => {
  let fixture: ComponentFixture<ChartReviewComponent>;
  let chartSpy: jasmine.SpyObj<ChartReviewService>;

  beforeEach(async () => {
    chartSpy = jasmine.createSpyObj<ChartReviewService>('ChartReviewService', ['getChartReview']);

    await TestBed.configureTestingModule({
      imports: [ChartReviewComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: ChartReviewService, useValue: chartSpy }],
    }).compileComponents();

    fixture = TestBed.createComponent(ChartReviewComponent);
  });

  function setPatient(id: string | null | undefined, hospitalId?: string | null): void {
    fixture.componentRef.setInput('patientId', id);
    if (hospitalId !== undefined) {
      fixture.componentRef.setInput('hospitalId', hospitalId);
    }
    fixture.detectChanges();
  }

  function rootEl(): HTMLElement | null {
    return fixture.nativeElement.querySelector('[data-testid="chart-review"]');
  }

  it('carries the selected hospital when opening an imaging order', () => {
    const context = TestBed.inject(RoleContextService);
    spyOn(context, 'isSuperAdmin').and.returnValue(true);
    spyOn(context, 'effectiveHospitalIdForRequest').and.returnValue(
      '11111111-1111-4111-8111-111111111111',
    );
    const navigate = jasmine.createSpy('navigate').and.resolveTo(true);
    Object.defineProperty(fixture.componentInstance, 'router', { value: { navigate } });
    (fixture.componentInstance as any).openImagingOrder('order-1');
    expect(navigate).toHaveBeenCalledOnceWith(['/imaging'], {
      queryParams: { order: 'order-1', hospitalId: '11111111-1111-4111-8111-111111111111' },
    });
  });

  it('hides the viewer entirely when patientId is missing', () => {
    setPatient(null);
    expect(rootEl()).toBeNull();
    expect(chartSpy.getChartReview).not.toHaveBeenCalled();
  });

  it('renders the timeline panel by default when data arrives', () => {
    chartSpy.getChartReview.and.returnValue(of(populatedChart()));

    setPatient('p-1');

    expect(chartSpy.getChartReview).toHaveBeenCalledOnceWith('p-1', undefined, undefined);
    expect(rootEl()?.dataset['state']).toBe('ready');
    expect(
      fixture.nativeElement.querySelector('[data-testid="chart-review-panel-timeline"]'),
    ).not.toBeNull();
  });

  describe('QA r125: every row names its hospital when the reader needs it', () => {
    function chips(): string[] {
      return Array.from(
        fixture.nativeElement.querySelectorAll(
          '[data-testid="chart-review-panel-timeline"] [data-testid="source-hospital-chip"]',
        ) as NodeListOf<HTMLElement>,
      ).map((el) => el.textContent ?? '');
    }

    function chartOf(readerHospitalId: string | null, rowHospitals: string[]): ChartReview {
      const base = populatedChart();
      const event = base.timeline[0];
      return {
        ...base,
        hospitalId: readerHospitalId,
        timeline: rowHospitals.map((h, i) => ({
          ...event,
          id: `t-${i}`,
          hospitalId: h,
          hospitalName: `Clinique ${h}`,
        })),
      };
    }

    it('read at no single hospital (platform view), every row is named', () => {
      chartSpy.getChartReview.and.returnValue(of(chartOf(null, ['A', 'B'])));
      setPatient('p-1');
      expect(chips().length).toBe(2);
      expect(chips()[0]).toContain('Clinique A');
      expect(chips()[1]).toContain('Clinique B');
    });

    it('in a chart that mixes hospitals, the reader’s own rows are named too', () => {
      chartSpy.getChartReview.and.returnValue(of(chartOf('A', ['A', 'B'])));
      setPatient('p-1');
      expect(chips().length).toBe(2);
    });

    it('a chart of the reader’s hospital alone carries no hospital', () => {
      const own = chartOf('A', ['A', 'A']);
      chartSpy.getChartReview.and.returnValue(
        of({
          ...own,
          encounters: [],
          notes: [],
          results: [],
          medications: [],
          imaging: [],
          procedures: [],
        }),
      );
      setPatient('p-1');
      expect(chips().length).toBe(0);
    });
  });

  it('uses the available width for a single imaging report', () => {
    chartSpy.getChartReview.and.returnValue(of(populatedChart()));
    const wrapper = document.createElement('div');
    wrapper.style.width = '1200px';
    wrapper.appendChild(fixture.nativeElement);
    document.body.appendChild(wrapper);
    try {
      setPatient('p-1');
      (
        fixture.nativeElement.querySelector(
          '[data-testid="chart-review-tab-imaging"]',
        ) as HTMLButtonElement
      ).click();
      fixture.detectChanges();
      const panel = fixture.nativeElement.querySelector(
        '[data-testid="chart-review-panel-imaging"]',
      ) as HTMLElement;
      const list = panel.querySelector('.chart-review__cards')!;
      const card = list.querySelector('.chart-review__card')!;
      expect(card.getBoundingClientRect().width).toBeCloseTo(list.getBoundingClientRect().width, 0);
    } finally {
      wrapper.remove();
    }
  });

  describe('every row of a tab is reachable (QA D1380)', () => {
    function pagedChart(): ChartReview {
      const c = populatedChart();
      return {
        ...c,
        limit: 20,
        totals: {
          timeline: 700,
          encounters: 5,
          notes: 1,
          results: 42,
          medications: 667,
          imaging: 27,
          procedures: 1,
        },
      };
    }

    it('badges each tab with the server total, not the page length', () => {
      chartSpy.getChartReview.and.returnValue(of(pagedChart()));
      setPatient('p-1');
      const badge = (tab: string) =>
        (
          fixture.nativeElement.querySelector(
            `[data-testid="chart-review-tab-${tab}"] .chart-review__tab-count`,
          ) as HTMLElement
        ).textContent?.trim();
      expect(badge('medications')).toBe('667');
      expect(badge('timeline')).toBe('700');
      expect(badge('results')).toBe('42');
    });

    it('reads the next page of the active tab only, and puts it in place', () => {
      chartSpy.getChartReview.and.returnValue(of(pagedChart()));
      setPatient('p-1');
      (
        fixture.nativeElement.querySelector(
          '[data-testid="chart-review-tab-medications"]',
        ) as HTMLButtonElement
      ).click();
      fixture.detectChanges();

      const next = { ...pagedChart(), page: 1, section: 'MEDICATIONS' as const };
      next.medications = [{ ...populatedChart().medications[0], id: 'm-page-2' }];
      chartSpy.getChartReview.and.returnValue(of(next));
      (
        fixture.nativeElement.querySelector(
          '[data-testid="chart-review-pager-next"]',
        ) as HTMLButtonElement
      ).click();
      fixture.detectChanges();

      expect(chartSpy.getChartReview).toHaveBeenCalledWith('p-1', undefined, 20, 'MEDICATIONS', 1);
      expect(
        fixture.nativeElement.querySelector('[data-testid="chart-review-pager"]'),
      ).not.toBeNull();
      expect(
        (fixture.componentInstance as unknown as { chart: () => ChartReview }).chart()
          .medications[0].id,
      ).toBe('m-page-2');
      // The other tabs keep their first page.
      expect(
        (fixture.componentInstance as unknown as { chart: () => ChartReview }).chart().encounters
          .length,
      ).toBe(populatedChart().encounters.length);
    });
  });

  it('forwards the hospital scope when supplied', () => {
    chartSpy.getChartReview.and.returnValue(of(emptyChart()));
    setPatient('p-2', 'h-77');
    expect(chartSpy.getChartReview).toHaveBeenCalledOnceWith('p-2', 'h-77', undefined);
  });

  it('explains an administratively withheld result without displaying its value', () => {
    const chart = populatedChart();
    chart.results[0].valueWithheld = true;
    chart.results[0].resultValue = 'SHOULD_NOT_DISPLAY';
    chartSpy.getChartReview.and.returnValue(of(chart));
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    setPatient('p-3');
    (
      fixture.nativeElement.querySelector(
        '[data-testid="chart-review-tab-results"]',
      ) as HTMLButtonElement
    ).click();
    fixture.detectChanges();
    const cell = fixture.nativeElement.querySelector('[data-testid="chart-result-withheld"]');
    expect(cell.textContent).toContain('personnel clinique autorisé');
    expect(fixture.nativeElement.textContent).not.toContain('SHOULD_NOT_DISPLAY');
  });

  it('switches panels when a different tab is clicked', () => {
    chartSpy.getChartReview.and.returnValue(of(populatedChart()));
    setPatient('p-3');

    const resultsTab = fixture.nativeElement.querySelector(
      '[data-testid="chart-review-tab-results"]',
    ) as HTMLButtonElement;
    expect(resultsTab).not.toBeNull();
    resultsTab.click();
    fixture.detectChanges();

    expect(
      fixture.nativeElement.querySelector('[data-testid="chart-review-panel-results"]'),
    ).not.toBeNull();
    expect(
      fixture.nativeElement.querySelector('[data-testid="chart-review-panel-timeline"]'),
    ).toBeNull();
  });

  it('shows the empty state when the aggregate is empty across every section', () => {
    chartSpy.getChartReview.and.returnValue(of(emptyChart()));
    setPatient('p-empty');
    expect(rootEl()?.dataset['state']).toBe('empty');
    expect(
      fixture.nativeElement.querySelector('[data-testid="chart-review-empty"]'),
    ).not.toBeNull();
  });

  it('shows the error state without throwing when the service fails', () => {
    chartSpy.getChartReview.and.returnValue(
      throwError(() => new Error('network')) as Observable<ChartReview>,
    );
    setPatient('p-err');
    expect(rootEl()?.dataset['state']).toBe('error');
    expect(
      fixture.nativeElement.querySelector('[data-testid="chart-review-error"]'),
    ).not.toBeNull();
  });

  it('cancels the previous request when patientId changes mid-flight (clinical-safety)', () => {
    const firstStream = new Subject<ChartReview>();
    chartSpy.getChartReview.and.returnValue(firstStream.asObservable());
    setPatient('p-slow');
    expect(firstStream.observed).toBeTrue();

    const secondChart = populatedChart('p-fast');
    chartSpy.getChartReview.and.returnValue(of(secondChart));
    setPatient('p-fast');

    firstStream.next(populatedChart('p-slow'));
    firstStream.complete();
    fixture.detectChanges();

    expect(firstStream.observed).toBeFalse();
    expect(rootEl()?.dataset['state']).toBe('ready');
    // Timeline rendered against the second (current) patient's payload
    const timelineTitles = fixture.nativeElement.querySelectorAll('.chart-review__timeline-title');
    expect(timelineTitles.length).toBeGreaterThan(0);
  });

  it('resolves each tab status through its own domain, not one shared pool', () => {
    // ChartReviewServiceImpl fills these four from four different entities —
    // Encounter, Prescription, ImagingOrder, ProcedureOrder — so they are four
    // vocabularies that happen to share a field name. Piping them all through
    // one domain would Title-Case whichever values that domain does not hold,
    // and the enum-coverage gate would still read green because the domain it
    // was given IS fully keyed. Each sentinel below is reachable only from its
    // own PORTAL.ENUM group.
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      PORTAL: {
        ENUM: {
          ENCOUNTER_STATUS: { IN_PROGRESS: 'consultation-en-cours' },
          PRESCRIPTION_STATUS: { SIGNED: 'ordonnance-signee' },
          IMAGING_ORDER_STATUS: { ORDERED: 'imagerie-demandee' },
          PROCEDURE_ORDER_STATUS: { SCHEDULED: 'intervention-planifiee' },
        },
      },
    });
    chartSpy.getChartReview.and.returnValue(of(populatedChart()));
    setPatient('p-9');

    const cases: [string, string, string][] = [
      ['encounters', 'consultation-en-cours', 'IN_PROGRESS'],
      ['medications', 'ordonnance-signee', 'SIGNED'],
      ['imaging', 'imagerie-demandee', 'ORDERED'],
      ['procedures', 'intervention-planifiee', 'SCHEDULED'],
    ];
    for (const [tab, expected, wire] of cases) {
      (
        fixture.nativeElement.querySelector(
          `[data-testid="chart-review-tab-${tab}"]`,
        ) as HTMLButtonElement
      ).click();
      fixture.detectChanges();
      const pills = Array.from(
        fixture.nativeElement.querySelectorAll(
          `[data-testid="chart-review-panel-${tab}"] .chart-review__pill`,
        ) as NodeListOf<HTMLElement>,
      ).map((el) => (el.textContent ?? '').trim());
      expect(pills).withContext(`${tab} pill`).toContain(expected);
      expect(pills).withContext(`${tab} still raw`).not.toContain(wire);
    }
  });

  it('D61: imaging modality and procedure urgency are labels, not wire tokens', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      PORTAL: {
        ENUM: {
          IMAGING_MODALITY: { XRAY: 'Radiographie' },
          PROCEDURE_URGENCY: { URGENT: 'Urgent-fr' },
        },
      },
    });
    chartSpy.getChartReview.and.returnValue(of(populatedChart()));
    setPatient('p-9');

    const panelText = (tab: string): string => {
      (
        fixture.nativeElement.querySelector(
          `[data-testid="chart-review-tab-${tab}"]`,
        ) as HTMLButtonElement
      ).click();
      fixture.detectChanges();
      return (
        (
          fixture.nativeElement.querySelector(
            `[data-testid="chart-review-panel-${tab}"]`,
          ) as HTMLElement
        ).textContent ?? ''
      );
    };
    const imaging = panelText('imaging');
    expect(imaging).toContain('Radiographie');
    expect(imaging).not.toContain('XRAY');
    const procedures = panelText('procedures');
    expect(procedures).toContain('Urgent-fr');
    expect(procedures).not.toContain('URGENT');
  });

  it('translates the timeline pill for every section, not just the tabs', () => {
    // One badge, six emitters: the timeline pill carries Encounter status, a
    // note's SIGNED/DRAFT, AbnormalFlag, Prescription status, an imaging
    // report-or-order status and ProcedureOrder status. It resolves through the
    // shared `status` pool, which was missing 27 of those values — so the same
    // record read French in the tab and English in the timeline above it.
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      PORTAL: {
        ENUM: {
          STATUS: {
            READY_FOR_DISCHARGE: 'pret-pour-la-sortie',
            RESULTS_AVAILABLE: 'resultats-disponibles',
            POSTPONED: 'reporte',
          },
        },
      },
    });
    const chart = populatedChart();
    chart.timeline = [
      {
        id: 'e-9',
        section: 'ENCOUNTER',
        occurredAt: '2026-04-29T10:00:00',
        title: 'A',
        status: 'READY_FOR_DISCHARGE',
      },
      {
        id: 'i-9',
        section: 'IMAGING',
        occurredAt: '2026-04-28T10:00:00',
        title: 'B',
        status: 'RESULTS_AVAILABLE',
      },
      {
        id: 'p-9',
        section: 'PROCEDURE',
        occurredAt: '2026-04-27T10:00:00',
        title: 'C',
        status: 'POSTPONED',
      },
    ];
    chartSpy.getChartReview.and.returnValue(of(chart));

    setPatient('p-10');

    const pills = Array.from(
      fixture.nativeElement.querySelectorAll(
        '[data-testid="chart-review-panel-timeline"] .chart-review__pill',
      ) as NodeListOf<HTMLElement>,
    ).map((el) => (el.textContent ?? '').trim());
    // The positive assertion is the whole test: an unkeyed value falls to the
    // English LABELS net ("Ready for Discharge") before the Title-Case
    // prettifier, and either way it is not the French key asserted here.
    for (const expected of ['pret-pour-la-sortie', 'resultats-disponibles', 'reporte']) {
      expect(pills).withContext(`timeline pill ${expected}`).toContain(expected);
    }
  });

  /** The timeline pills, section then status, as rendered. */
  function timelinePills(): string[] {
    return Array.from(
      fixture.nativeElement.querySelectorAll(
        '[data-testid="chart-review-panel-timeline"] .chart-review__timeline-head',
      ) as NodeListOf<HTMLElement>,
    ).map((el) => (el.textContent ?? '').replace(/\s+/g, ' ').trim());
  }

  function d897Chart(): ChartReview {
    const chart = populatedChart();
    chart.timeline = [
      {
        id: 'n-1',
        section: 'NOTE',
        occurredAt: '2026-10-26T10:00:00',
        title: 'SOAP',
        status: 'SIGNED',
      },
      {
        id: 'e-1',
        section: 'ENCOUNTER',
        occurredAt: '2026-10-26T09:00:00',
        title: 'A',
        status: 'COMPLETED',
      },
      {
        id: 'i-1',
        section: 'IMAGING',
        occurredAt: '2026-10-26T08:00:00',
        title: 'B',
        status: 'FINAL',
      },
      {
        id: 'p-1',
        section: 'PROCEDURE',
        occurredAt: '2026-10-26T07:00:00',
        title: 'C',
        status: 'COMPLETED',
      },
      {
        id: 'm-1',
        section: 'MEDICATION',
        occurredAt: '2026-10-26T06:00:00',
        title: 'D',
        status: 'SIGNED',
      },
    ];
    return chart;
  }

  it('QA D897: French timeline statuses agree with their section ("Note Signée", "Consultation Terminée")', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    chartSpy.getChartReview.and.returnValue(of(d897Chart()));

    setPatient('p-897');

    expect(timelinePills()).toEqual([
      'Note Signée',
      'Consultation Terminée',
      'Imagerie Finale',
      'Procédure Terminée',
      // A masculine noun keeps the shared label.
      'Médicament Signé',
    ]);
  });

  it('QA D897: Spanish agrees too, and its procedimiento is masculine', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('es', es);
    translate.use('es');
    chartSpy.getChartReview.and.returnValue(of(d897Chart()));

    setPatient('p-897');

    expect(timelinePills()).toEqual([
      'Nota Firmada',
      'Consulta Completada',
      'Imagen Definitiva',
      'Procedimiento Completado',
      'Medicamento Firmado',
    ]);
  });

  it('QA D897: English is unchanged, and a status with no agreed label keeps the shared one', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', en);
    translate.use('en');
    const chart = d897Chart();
    chart.timeline = [
      ...(chart.timeline ?? []),
      {
        id: 'r-1',
        section: 'RESULT',
        occurredAt: '2026-10-26T05:00:00',
        title: 'E',
        status: 'HIGH',
      },
    ];
    chartSpy.getChartReview.and.returnValue(of(chart));

    setPatient('p-897');

    const pills = timelinePills();
    expect(pills.slice(0, 5)).toEqual([
      'Note Signed',
      'Encounter Completed',
      'Imaging Final',
      'Procedure Completed',
      'Medication Signed',
    ]);
    expect(pills[5]).not.toContain('TIMELINE_STATUS');
  });

  it('QA D897: every agreed label exists in all three languages for the same statuses', () => {
    const trees = [en, fr, es].map(
      (d) =>
        (
          d as unknown as {
            CHART_REVIEW: { TIMELINE_STATUS: Record<string, Record<string, string>> };
          }
        ).CHART_REVIEW.TIMELINE_STATUS,
    );
    const shape = (t: Record<string, Record<string, string>>): string[] =>
      Object.entries(t).flatMap(([section, labels]) =>
        Object.keys(labels).map((s) => `${section}.${s}`),
      );
    expect(shape(trees[1]).sort()).toEqual(shape(trees[0]).sort());
    expect(shape(trees[2]).sort()).toEqual(shape(trees[0]).sort());
  });

  for (const [lang, label] of [
    ['en', 'Inpatient-en'],
    ['es', 'Hospitalizado-es'],
    ['fr', 'Hospitalisé-fr'],
  ] as const) {
    it(`QA D829: labels the timeline encounter type in ${lang}, never the raw code`, () => {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation(lang, {
        PORTAL: { ENUM: { ENCOUNTER_TYPE: { INPATIENT: label } } },
      });
      translate.use(lang);
      chartSpy.getChartReview.and.returnValue(of(populatedChart()));

      setPatient('p-829');

      const title = (
        fixture.nativeElement.querySelector('[data-testid="timeline-encounter-title"]')
          ?.textContent ?? ''
      ).replace(/\s+/g, ' ');
      expect(title).toContain(`${label} — Internal Medicine`);
      expect(title).not.toContain('INPATIENT');
    });
  }

  it('QA D1016 (round 18): the Chronologie marks a corrected result, and only that one', () => {
    const chart = populatedChart();
    chart.timeline = [
      {
        id: 'r-1',
        section: 'RESULT',
        occurredAt: '2026-10-30T12:58:00',
        title: 'TDR paludisme Négatif',
        corrected: true,
      },
      {
        id: 'r-2',
        section: 'RESULT',
        occurredAt: '2026-10-30T12:00:00',
        title: 'NFS 12 g/dL',
        corrected: false,
      },
    ];
    chartSpy.getChartReview.and.returnValue(of(chart));
    setPatient('p-1');
    const rows = Array.from(
      fixture.nativeElement.querySelectorAll(
        '.chart-review__timeline-item',
      ) as NodeListOf<HTMLElement>,
    );
    expect(rows.length).toBe(2);
    expect(rows[0].querySelector('[data-testid="lab-correction-badge"]')).not.toBeNull();
    expect(rows[1].querySelector('[data-testid="lab-correction-badge"]')).toBeNull();
  });

  it('QA D1076: a nursing note is listed, says it is a nursing note, its template by name', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    const chart = populatedChart();
    chart.notes = [
      ...chart.notes,
      {
        id: 'nn-1',
        template: 'DAR',
        source: 'NURSING',
        authorName: 'Inf. Kaboré',
        documentedAt: '2026-10-30T09:00:00',
        signedAt: '2026-10-30T09:00:00',
        signed: true,
        lateEntry: false,
        preview: 'Patient calme.',
      },
    ];
    chart.timeline = [
      {
        id: 'nn-1',
        section: 'NOTE',
        occurredAt: '2026-10-30T09:00:00',
        title: 'DAR — Inf. Kaboré',
        status: 'SIGNED',
      },
    ];
    chartSpy.getChartReview.and.returnValue(of(chart));
    setPatient('p-1');
    const title = (
      fixture.nativeElement.querySelector('[data-testid="timeline-note-title"]') as HTMLElement
    ).textContent!.replace(/\s+/g, ' ');
    expect(title).toContain('Note infirmière');
    expect(title).toContain('Note DAR');
    expect(title.trim().startsWith('DAR')).toBeFalse();
    const notesTab = Array.from(
      fixture.nativeElement.querySelectorAll('[role="tab"]') as NodeListOf<HTMLElement>,
    ).find((t) => t.id.includes('notes'))!;
    notesTab.click();
    fixture.detectChanges();
    const panel = fixture.nativeElement.querySelector(
      '[data-testid="chart-review-panel-notes"]',
    ) as HTMLElement;
    expect(panel.querySelectorAll('[data-testid="note-source-nursing"]').length).toBe(1);
    expect(panel.textContent).toContain('Note SOAP');
    expect(panel.textContent).toContain('Note DAR');
  });

  // QA D1107 (NOT_FIXED r19, r20): the Chronologie row dropped the nursing
  // note's title. QA D1136: the author's job title read "Nurse" in French, with
  // a stray space before the comma. QA D1137: "6,8 [Corrigé] g/dL".
  it('QA D1107 / D1136 / D1137: title in the Chronologie, job title in French, badge after the unit', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    const chart = populatedChart();
    chart.notes = [
      {
        id: 'nn-2',
        template: 'DAR',
        source: 'NURSING',
        title: 'Surveillance post-opératoire',
        authorName: 'Roger Bationo',
        authorCredentials: 'NURSE',
        documentedAt: '2026-10-30T09:00:00',
        signedAt: '2026-10-30T09:00:00',
        signed: true,
        lateEntry: false,
        preview: 'Patient calme.',
      },
    ];
    chart.timeline = [
      {
        id: 'nn-2',
        section: 'NOTE',
        occurredAt: '2026-10-30T09:00:00',
        title: 'x',
        status: 'SIGNED',
      },
    ];
    chart.results = [{ ...chart.results[0], resultValue: '6.8', corrected: true }];
    chartSpy.getChartReview.and.returnValue(of(chart));
    setPatient('p-1');

    const title = (
      fixture.nativeElement.querySelector('[data-testid="timeline-note-title"]') as HTMLElement
    ).textContent!.replace(/\s+/g, ' ');
    expect(title).toContain('Surveillance post-opératoire');

    const tab = (id: string) =>
      Array.from(fixture.nativeElement.querySelectorAll('[role="tab"]') as NodeListOf<HTMLElement>)
        .find((t) => t.id.includes(id))!
        .click();
    tab('notes');
    fixture.detectChanges();
    const notes = (
      fixture.nativeElement.querySelector('[data-testid="chart-review-panel-notes"]') as HTMLElement
    ).textContent!.replace(/\s+/g, ' ');
    expect(notes).toContain('Roger Bationo, Infirmier(ère)');
    expect(notes).not.toContain('NURSE');
    expect(notes).not.toContain('Bationo ,');

    tab('results');
    fixture.detectChanges();
    const cell = Array.from(
      (
        fixture.nativeElement.querySelector(
          '[data-testid="chart-review-panel-results"]',
        ) as HTMLElement
      ).querySelectorAll('td'),
    )
      .map((td) => td.textContent!.replace(/\s+/g, ' ').trim())
      .find((t) => t.startsWith('6,8'))!;
    expect(cell.startsWith('6,8 g/dL')).withContext(cell).toBeTrue();
  });

  it('QA D777: shows the zone-less UTC server time in the reader zone, like every other screen', () => {
    const chart = populatedChart();
    chart.timeline = [
      { id: 'e-7', section: 'ENCOUNTER', occurredAt: '2026-10-24T15:41:00', title: 'Vitals' },
    ];
    chartSpy.getChartReview.and.returnValue(of(chart));

    setPatient('p-777');

    const text = (
      fixture.nativeElement.querySelector('[data-testid="chart-review-panel-timeline"]')
        ?.textContent ?? ''
    ).replace(/\s+/g, ' ');
    expect(text).toContain(
      formatDate('2026-10-24T15:41:00Z', 'shortTime', 'en-US', '+0000').replace(/\s+/g, ' '),
    );
  });
});

function populatedChart(patientId = 'p-1'): ChartReview {
  return {
    patientId,
    limit: 20,
    encounters: [
      {
        id: 'e-1',
        encounterType: 'INPATIENT',
        status: 'IN_PROGRESS',
        encounterDate: '2026-04-29T10:30:00',
        staffFullName: 'Dr Compaoré',
        departmentName: 'Internal Medicine',
        chiefComplaint: 'Persistent fever',
      },
    ],
    notes: [
      {
        id: 'n-1',
        encounterId: 'e-1',
        template: 'SOAP',
        authorName: 'Dr Compaoré',
        documentedAt: '2026-04-29T11:00:00',
        signedAt: '2026-04-29T11:05:00',
        signed: true,
        lateEntry: false,
        preview: 'Patient stable. Continue antimalarial protocol.',
      },
    ],
    results: [
      {
        id: 'r-1',
        testName: 'Hemoglobin',
        testCode: '718-7',
        resultValue: '9.4',
        resultUnit: 'g/dL',
        abnormalFlag: 'ABNORMAL',
        resultDate: '2026-04-29T08:00:00',
        acknowledged: false,
        released: true,
      },
    ],
    medications: [
      {
        id: 'm-1',
        medicationName: 'Amoxicillin',
        dosage: '500 mg',
        route: 'PO',
        frequency: 'TID',
        duration: '7 days',
        status: 'SIGNED',
        createdAt: '2026-04-28T09:00:00',
        prescriberName: 'Dr Traoré',
        controlledSubstance: false,
        inpatientOrder: false,
      },
    ],
    imaging: [
      {
        id: 'i-1',
        modality: 'XRAY',
        studyType: 'Chest XR',
        bodyRegion: 'Chest',
        priority: 'ROUTINE',
        status: 'ORDERED',
        orderedAt: '2026-04-27T08:00:00',
        clinicalQuestion: 'Rule out pneumonia',
        reportImpression: 'No acute cardiopulmonary findings.',
        reportStatus: 'FINAL',
      },
    ],
    procedures: [
      {
        id: 'pr-1',
        procedureName: 'Lumbar puncture',
        urgency: 'URGENT',
        status: 'SCHEDULED',
        orderedAt: '2026-04-26T10:00:00',
        orderingProviderName: 'Dr Ouedraogo',
        indication: 'Suspected meningitis',
        consentObtained: true,
      },
    ],
    timeline: [
      {
        id: 'n-1',
        section: 'NOTE',
        occurredAt: '2026-04-29T11:00:00',
        title: 'SOAP — Dr Compaoré',
        summary: 'Patient stable.',
        status: 'SIGNED',
      },
      {
        id: 'e-1',
        section: 'ENCOUNTER',
        occurredAt: '2026-04-29T10:30:00',
        title: 'INPATIENT — Internal Medicine',
        summary: 'Persistent fever',
        status: 'IN_PROGRESS',
      },
    ],
  };
}

function emptyChart(): ChartReview {
  return {
    patientId: 'p-blank',
    limit: 20,
    encounters: [],
    notes: [],
    results: [],
    medications: [],
    imaging: [],
    procedures: [],
    timeline: [],
  };
}
