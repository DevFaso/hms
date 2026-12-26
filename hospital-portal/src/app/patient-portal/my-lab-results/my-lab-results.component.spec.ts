import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { Observable, of, throwError } from 'rxjs';
import * as axe from 'axe-core';
import { MyLabResultsComponent } from './my-lab-results.component';
import {
  LabResultHistory,
  LabResultPage,
  LabResultSummary,
  PatientPortalService,
} from '../../services/patient-portal.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

function lab(overrides: Partial<LabResultSummary> = {}): LabResultSummary {
  return {
    id: 'l1',
    testName: 'Hemoglobin',
    result: '13.7',
    referenceRange: '12 - 15.5 g/dL',
    status: 'NORMAL',
    collectedDate: '2026-09-20T08:00:00',
    released: true,
    isPending: false,
    isAbnormal: false,
    unit: 'g/dL',
    orderedBy: 'Dr Diallo',
    category: 'HEMATOLOGY',
    resultedAt: '2026-09-20T09:00:00',
    ...overrides,
  };
}

const pending = () => lab({ isPending: true, released: false, status: 'PENDING', result: '' });

describe('MyLabResultsComponent', () => {
  let component: MyLabResultsComponent;
  let fixture: ComponentFixture<MyLabResultsComponent>;
  let results: LabResultSummary[] = [];

  /** One page of `results` (QA D1213: the page reads by offset; twenty at a time). */
  let pageFor: (offset: number) => Observable<LabResultPage> = (offset) =>
    of({ items: results.slice(offset, offset + 20), hasMore: results.length > offset + 20 });
  /** r95-m: the history a trend is drawn from; every result by default. */
  let historyFor: () => Observable<LabResultHistory> = () =>
    of({ items: results, truncated: false });
  let historyReads = 0;
  const mockPortalService = {
    getMyLabResultsPage: (offset: number) => pageFor(offset),
    getMyLabResultTotal: () => of(results.length),
    getAllMyLabResults: () => {
      historyReads++;
      return historyFor();
    },
  };

  async function render(rows: LabResultSummary[] = []): Promise<HTMLElement> {
    results = rows;
    await TestBed.configureTestingModule({
      imports: [MyLabResultsComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: PatientPortalService, useValue: mockPortalService }],
    }).compileComponents();

    fixture = TestBed.createComponent(MyLabResultsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  afterEach(() => TestBed.resetTestingModule());

  it('says an abnormal summary flag once and preserves a distinct high flag', async () => {
    const host = await render([
      lab({ status: 'ABNORMAL', isAbnormal: true }),
      lab({ id: 'high', status: 'HIGH', isAbnormal: true }),
    ]);
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      PORTAL: {
        LAB_RESULTS: { ABNORMAL: 'Anormal' },
        ENUM: { STATUS: { ABNORMAL: 'Anormal', HIGH: 'Élevé' } },
      },
    });
    translate.use('fr');
    fixture.detectChanges();
    const row = host.querySelector('[data-lab-id="l1"]')!;
    expect((row.textContent?.match(/Anormal/g) ?? []).length).toBe(1);
    const high = host.querySelector('[data-lab-id="high"]')!;
    expect(high.textContent).toContain('Élevé');
    expect(high.querySelector('.abnormal-badge')?.textContent).toContain('Anormal');
  });

  it('should create', async () => {
    await render();
    expect(component).toBeTruthy();
  });

  // QA R107-04: a patient seen at two hospitals sees which one resulted each test, as on visits.
  it('names the hospital that resulted each row, and in its detail', async () => {
    const host = await render([
      lab({ id: 'a', hospitalName: 'Test Hospital A' }),
      lab({ id: 'b', hospitalName: 'Test Hospital B' }),
      lab({ id: 'c', hospitalName: null }),
    ]);
    const labels = [...host.querySelectorAll('.portal-list-item .pli-hospital')].map((e) =>
      e.textContent?.trim(),
    );
    expect(labels).toEqual(['Test Hospital A', 'Test Hospital B']);
    expect(host.querySelector('[data-lab-id="c"] .pli-hospital')).toBeNull();

    component.toggleExpand('b');
    fixture.detectChanges();
    const values = [...host.querySelectorAll('.detail-panel .dv')].map((e) =>
      e.textContent?.trim(),
    );
    expect(values).toContain('Test Hospital B');
  });

  it('should show empty state when no results', async () => {
    await render();
    expect(component.results().length).toBe(0);
    expect(component.loading()).toBe(false);
  });

  it('should toggle expand', async () => {
    await render();
    component.toggleExpand('l1');
    expect(component.expandedId()).toBe('l1');
    component.toggleExpand('l1');
    expect(component.expandedId()).toBeNull();
  });

  /**
   * The defect this guards: an unreleased result carries no value, and the list
   * drew it with the same green "all clear" check as a normal one, beside an
   * empty value. Asserting through the DOM on purpose — reading the component's
   * helpers alone would stay green if the template stopped calling them.
   */
  it('draws a pending result as pending, never as an all-clear', async () => {
    const el = await render([pending()]);

    const icons = [...el.querySelectorAll('.pli-icon .material-symbols-outlined')].map((i) =>
      i.textContent?.trim(),
    );
    expect(icons).toEqual(['hourglass_top']);
    expect(el.querySelector('.pending-badge')).toBeTruthy();
    expect(el.querySelector('.abnormal-badge')).toBeFalsy();
    // The subtitle says a result is expected, rather than "Result:" with nothing after it.
    expect(el.querySelector('.pli-sub')?.textContent).toContain(
      'PORTAL.LAB_RESULTS.PENDING_RESULT',
    );
    expect(component.interpretation(component.results()[0])).toBe(
      'PORTAL.LAB_RESULTS.PENDING_INTERPRETATION',
    );
  });

  it('draws a released abnormal result with the warning icon and badge', async () => {
    const el = await render([lab({ isAbnormal: true, status: 'ABNORMAL_HIGH', result: '17.2' })]);

    expect(el.querySelector('.pli-icon .material-symbols-outlined')?.textContent?.trim()).toBe(
      'warning',
    );
    expect(el.querySelector('.abnormal-badge')).toBeTruthy();
    expect(el.querySelector('.pending-badge')).toBeFalsy();
    // QA D344: the French default writes the decimal with a comma.
    expect(el.querySelector('.pli-sub')?.textContent).toContain('17,2');
    expect(component.interpretation(component.results()[0])).toBe(
      'PORTAL.LAB_RESULTS.ABNORMAL_RESULT',
    );
  });

  it('draws a released normal result with the all-clear and its value', async () => {
    const el = await render([lab()]);

    expect(el.querySelector('.pli-icon .material-symbols-outlined')?.textContent?.trim()).toBe(
      'check_circle',
    );
    expect(el.querySelector('.pending-badge')).toBeFalsy();
    expect(el.querySelector('.pli-sub')?.textContent).toContain('13,7');
    expect(el.querySelector('.pli-sub')?.textContent).toContain('15,5');
    expect(component.interpretation(component.results()[0])).toBe(
      'PORTAL.LAB_RESULTS.NORMAL_RESULT',
    );
  });

  it('draws a released result nothing graded (units differ) without the all-clear', async () => {
    const el = await render([lab({ referenceRange: '', isUngraded: true })]);

    expect(el.querySelector('.pli-icon .material-symbols-outlined')?.textContent?.trim()).toBe(
      'info',
    );
    expect(el.querySelector('.abnormal-badge')).toBeFalsy();
    expect(component.interpretation(component.results()[0])).toBe(
      'PORTAL.LAB_RESULTS.NOT_GRADED_RESULT',
    );
  });

  it('shows the pending text in the detail panel instead of a blank result', async () => {
    const el = await render([pending()]);
    component.toggleExpand('l1');
    fixture.detectChanges();

    const detail = el.querySelector('.detail-panel');
    expect(detail?.textContent).toContain('PORTAL.LAB_RESULTS.PENDING_RESULT');
    expect(detail?.textContent).toContain('PORTAL.LAB_RESULTS.PENDING_INTERPRETATION');
    expect(detail?.textContent).not.toContain('PORTAL.LAB_RESULTS.NORMAL_RESULT');
  });

  /**
   * QA D1016 (D931 fixed on the doctor's side only): the patient saw a
   * corrected "Négatif" as a second, ordinary result. It is marked, in the
   * list and in the detail, and a first result is not.
   */
  it('QA D1016: marks a corrected result as corrected, in the list and the detail', async () => {
    const el = await render([lab({ id: 'c1', corrected: true }), lab({ id: 'n1' })]);
    const items = el.querySelectorAll('.portal-list-item');
    expect(items[0].querySelector('[data-testid="lab-correction-badge"]')).toBeTruthy();
    expect(items[1].querySelector('[data-testid="lab-correction-badge"]')).toBeFalsy();
    component.toggleExpand('c1');
    fixture.detectChanges();
    expect(el.querySelectorAll('.detail-grid [data-testid="lab-correction-badge"]').length).toBe(1);
    // r95-m: the range bar repeats the value, so it repeats the mark.
    expect(
      el.querySelectorAll('[data-testid="range-bar"] [data-testid="lab-correction-badge"]').length,
    ).toBe(1);
  });

  describe('QA D1213: every released result is reachable', () => {
    /** Twenty-one current results, newest first; the oldest is the critical K 6,8. */
    function history(): LabResultSummary[] {
      const rows = Array.from({ length: 20 }, (_, i) =>
        lab({ id: `l${i}`, testName: `Glycémie ${i}`, collectedDate: '2026-10-20T08:00:00' }),
      );
      rows.push(
        lab({
          id: 'k-critical',
          testName: 'Kaliémie',
          result: '6.8',
          unit: 'mmol/L',
          status: 'CRITICAL',
          isAbnormal: true,
          collectedDate: '2026-09-01T08:00:00',
        }),
      );
      return rows;
    }

    afterEach(() => {
      pageFor = (offset) =>
        of({ items: results.slice(offset, offset + 20), hasMore: results.length > offset + 20 });
    });

    it('shows twenty, then the older ones (the critical K 6,8 too) on "Afficher les résultats plus anciens"', async () => {
      const el = await render(history());
      expect(el.querySelectorAll('[data-lab-id]').length).toBe(20);
      expect(el.textContent).not.toContain('Kaliémie');
      const more = el.querySelector<HTMLButtonElement>('[data-testid="lab-load-more"]');
      expect(more).withContext('a way to the older results').not.toBeNull();

      more!.click();
      fixture.detectChanges();

      expect(el.querySelectorAll('[data-lab-id]').length).toBe(21);
      expect(el.querySelector('[data-lab-id="k-critical"]')?.textContent).toContain('Kaliémie');
      // Nothing older: the button goes, and the keyboard lands on the first row added.
      expect(el.querySelector('[data-testid="lab-load-more"]')).toBeNull();
      await new Promise((resolve) => setTimeout(resolve));
      expect(document.activeElement?.getAttribute('data-lab-id')).toBe('k-critical');
    });

    it('asks the next page from the offset of what is shown', async () => {
      const asked: number[] = [];
      pageFor = (offset) => {
        asked.push(offset);
        return of({
          items: history().slice(offset, offset + 20),
          hasMore: history().length > offset + 20,
        });
      };
      const el = await render(history());
      el.querySelector<HTMLButtonElement>('[data-testid="lab-load-more"]')!.click();
      expect(asked).toEqual([0, 20]);
    });

    it('never lists a row twice, and stops when a page adds nothing (a server that ignores the offset)', async () => {
      pageFor = () => of({ items: history().slice(0, 20), hasMore: true });
      const el = await render(history());
      el.querySelector<HTMLButtonElement>('[data-testid="lab-load-more"]')!.click();
      fixture.detectChanges();
      expect(el.querySelectorAll('[data-lab-id]').length).toBe(20);
      expect(el.querySelector('[data-testid="lab-load-more"]')).toBeNull();
      // The button went: the keyboard lands on the last row shown, not the page body.
      await new Promise((resolve) => setTimeout(resolve));
      expect(document.activeElement?.getAttribute('data-lab-id')).toBe('l19');
    });

    it('a failed first read says so, with the server reason, never "no results"', async () => {
      pageFor = () =>
        throwError(() => ({ status: 403, error: { message: 'Accès au portail suspendu.' } }));
      const el = await render();
      const failed = el.querySelector('[data-testid="lab-load-failed"]');
      expect(failed?.textContent).toContain('Accès au portail suspendu.');
      expect(el.textContent).not.toContain('PORTAL.LAB_RESULTS.EMPTY_TITLE');

      pageFor = (offset) => of({ items: history().slice(offset, offset + 20), hasMore: true });
      failed!.querySelector<HTMLButtonElement>('button')!.click();
      fixture.detectChanges();
      expect(el.querySelectorAll('[data-lab-id]').length).toBe(20);
    });

    it('a failed later page keeps the list and offers the older results again', async () => {
      const el = await render(history());
      pageFor = () =>
        throwError(() => ({ status: 500, error: { message: 'NullPointerException' } }));
      el.querySelector<HTMLButtonElement>('[data-testid="lab-load-more"]')!.click();
      fixture.detectChanges();
      expect(el.querySelectorAll('[data-lab-id]').length).toBe(20);
      const failed = el.querySelector('[data-testid="lab-load-more-failed"]');
      expect(failed?.textContent).toContain('PORTAL_PAGING.LAB_LOAD_MORE_FAILED');
      expect(failed?.textContent).not.toContain('NullPointerException');
      expect(el.querySelector('[data-testid="lab-load-more"]')).not.toBeNull();
    });
  });

  it('QA D1394: a value nothing graded never reads "Inconnu", in the row or its detail', async () => {
    const el = await render([lab({ id: 'u', status: 'UNKNOWN', isUngraded: true, result: '>1' })]);

    const row = el.querySelector('[data-testid="lab-not-graded-u"]');
    expect(row?.textContent).toContain('PORTAL.LAB_RESULTS.NOT_GRADED_STATUS');
    component.expandedId.set('u');
    fixture.detectChanges();
    expect(el.querySelector('.portal-status-chip')?.textContent).toContain(
      'PORTAL.LAB_RESULTS.NOT_GRADED_STATUS',
    );
    expect(component.interpretation(component.results()[0])).toBe(
      'PORTAL.LAB_RESULTS.NOT_GRADED_RESULT',
    );
  });

  describe('r95-m item 6: reference-range bar and trend', () => {
    const glucose = (id: string, day: number, overrides: Partial<LabResultSummary> = {}) =>
      lab({
        id,
        testCode: 'GLU',
        result: '5.2',
        unit: 'mmol/L',
        referenceRange: '3.9 - 6.1 mmol/L',
        collectedDate: `2026-11-${String(day).padStart(2, '0')}T08:00:00`,
        ...overrides,
      });

    function open(el: HTMLElement, id: string): void {
      (el.querySelector(`[data-lab-id="${id}"]`) as HTMLElement).click();
      fixture.detectChanges();
    }

    beforeEach(() => {
      historyReads = 0;
      historyFor = () => of({ items: results, truncated: false });
    });

    it('draws the bar with the server flag and the trend of the same test', async () => {
      const el = await render([
        glucose('new', 20, { result: '7.4', status: 'ABNORMAL_HIGH', isAbnormal: true }),
        glucose('old', 5),
        lab({ id: 'hb', testCode: 'HB' }),
      ]);
      expect(el.querySelector('[data-testid="range-bar"]')).toBeNull();

      open(el, 'new');

      const marker = el.querySelector('[data-testid="range-marker"]');
      expect(marker?.classList).toContain('high');
      expect(el.querySelector('[data-testid="range-flag"]')?.classList).toContain('high');
      expect(el.querySelectorAll('[data-testid="trend-point"]').length).toBe(2);
      expect(el.querySelector('[data-testid="trend-band"]')).not.toBeNull();
      const listed = el.querySelectorAll('[data-testid="trend-list"] li');
      expect(listed.length).toBe(2);
      expect(listed[1].textContent).toMatch(/7[.,]4 mmol\/L/);
      // The chart is described for a screen reader, and every point is in the list.
      expect(el.querySelector('[data-testid="lab-trend"] svg')?.getAttribute('role')).toBe('img');
      expect(el.querySelector('[data-testid="lab-trend"] svg')?.getAttribute('aria-label')).toBe(
        'PORTAL.LAB_RESULTS.TREND_CHART_LABEL',
      );
    });

    it('keeps the text range and draws no bar for a non-numeric result', async () => {
      const el = await render([
        lab({ id: 'rdt', testCode: 'RDT', result: 'Négatif', referenceRange: 'Négatif', unit: '' }),
      ]);

      open(el, 'rdt');

      expect(el.querySelector('[data-testid="range-bar"]')).toBeNull();
      expect(el.querySelector('[data-testid="lab-trend"]')).toBeNull();
      expect(el.querySelector('.detail-panel')?.textContent).toContain('Négatif');
    });

    it('draws a one-sided range half-open', async () => {
      const el = await render([glucose('one', 20, { referenceRange: '<= 6.1 mmol/L' })]);

      open(el, 'one');

      const band = el.querySelector('[data-testid="range-band"]');
      expect(band?.classList).toContain('open-start');
      expect(band?.classList).not.toContain('open-end');
    });

    it('hides the trend with a single point or another unit, and for a pending row', async () => {
      const el = await render([
        glucose('only', 20),
        glucose('other-unit', 5, { unit: 'g/L', result: '0.9', referenceRange: '0.7 - 1.1 g/L' }),
        pending(),
      ]);

      open(el, 'only');
      expect(el.querySelector('[data-testid="range-bar"]')).not.toBeNull();
      expect(el.querySelector('[data-testid="lab-trend"]')).toBeNull();

      open(el, 'l1');
      expect(el.querySelector('[data-testid="range-bar"]')).toBeNull();
      expect(el.querySelector('[data-testid="lab-trend"]')).toBeNull();
    });

    it('draws the trend from every page, read once, not from the rows shown', async () => {
      const shown = [glucose('new', 20)];
      const everything = [...shown, glucose('page-3', 2), glucose('page-2', 9)];
      historyFor = () => of({ items: everything, truncated: false });
      const el = await render(shown);
      expect(historyReads).toBe(0);

      open(el, 'new');
      open(el, 'new');
      open(el, 'new');

      expect(historyReads).toBe(1);
      expect(component.trend()?.points.map((p) => p.id)).toEqual(['page-3', 'page-2', 'new']);
    });

    it('a11y smoke: the open result with its bar and trend has no serious axe violation', async () => {
      const el = await render([
        glucose('new', 20, { result: '7.4', status: 'ABNORMAL_HIGH', isAbnormal: true }),
        glucose('old', 5),
      ]);
      open(el, 'new');
      (el.querySelector('[data-testid="lab-trend"] details') as HTMLDetailsElement).open = true;
      document.body.appendChild(el);
      try {
        const found = await axe.run(el, { resultTypes: ['violations'] });
        const serious = found.violations.filter(
          (v) => v.impact === 'serious' || v.impact === 'critical',
        );
        expect(serious.map((v) => `${v.id}: ${v.help}`)).toEqual([]);
      } finally {
        el.remove();
      }
    });

    it('says the trend cannot be shown when the history was cut before the open result', async () => {
      // The read stopped at its cap: the open result is older than every row it holds.
      historyFor = () => of({ items: [glucose('n1', 25), glucose('n2', 22)], truncated: true });
      const el = await render([glucose('ancient', 3), glucose('n1', 25)]);

      open(el, 'ancient');
      expect(el.querySelector('[data-testid="lab-trend"]')).toBeNull();
      expect(el.querySelector('[data-testid="trend-truncated"]')?.textContent).toContain(
        'PORTAL.LAB_RESULTS.TREND_TRUNCATED',
      );

      // A result inside what was read keeps its trend.
      open(el, 'n1');
      expect(el.querySelector('[data-testid="trend-truncated"]')).toBeNull();
      expect(el.querySelectorAll('[data-testid="trend-point"]').length).toBe(2);
    });

    it('falls back to the rows shown when the history cannot be read', async () => {
      historyFor = () => throwError(() => new Error('offline'));
      const el = await render([glucose('new', 20), glucose('old', 5)]);

      open(el, 'new');

      expect(el.querySelectorAll('[data-testid="trend-point"]').length).toBe(2);
    });
  });

  it('QA D1399: the page shows the server total of my results', async () => {
    const el = await render([lab({ id: 'a' }), lab({ id: 'b' })]);

    expect(el.querySelector('[data-testid="lab-count"]')).not.toBeNull();
    expect(component.labTotal()).toBe(2);
  });
});
