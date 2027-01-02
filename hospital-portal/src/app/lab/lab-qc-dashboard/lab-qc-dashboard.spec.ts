import { ComponentFixture, TestBed } from '@angular/core/testing';
import { LabQcDashboardComponent } from './lab-qc-dashboard';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { resetStoredLangForTests } from '../../shared/i18n/app-locale';
import {
  LabService,
  LabQcSummary,
  LabValidationSummary,
  LabQcEvent,
} from '../../services/lab.service';
import { ToastService } from '../../core/toast.service';
import { RoleContextService } from '../../core/role-context.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { of, throwError } from 'rxjs';
import { expectEmptySubmitRefusal } from '../../testing/form-refusal-behaviour';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('LabQcDashboardComponent', () => {
  let component: LabQcDashboardComponent;
  let fixture: ComponentFixture<LabQcDashboardComponent>;

  const qcSummaryData: LabQcSummary[] = [
    {
      testDefinitionId: 'def-1',
      testName: 'CBC',
      totalEvents: 50,
      passedEvents: 48,
      failedEvents: 2,
      passRate: 96,
      lastEventDate: '2026-04-01T10:00:00',
    },
    {
      testDefinitionId: 'def-2',
      testName: 'BMP',
      totalEvents: 30,
      passedEvents: 30,
      failedEvents: 0,
      passRate: 100,
      lastEventDate: '2026-03-28T09:00:00',
    },
  ];

  const validationData: LabValidationSummary[] = [
    {
      testDefinitionId: 'def-1',
      testName: 'CBC',
      testCode: 'CBC',
      totalStudies: 10,
      passedStudies: 9,
      failedStudies: 1,
      passRate: 90,
      lastStudyDate: '2026-04-15',
    },
  ];

  const mockLabService = {
    getQcSummary: jasmine.createSpy('getQcSummary').and.returnValue(of(qcSummaryData)),
    getValidationSummary: jasmine
      .createSpy('getValidationSummary')
      .and.returnValue(of(validationData)),
    getQcEventsByDefinition: jasmine.createSpy('getQcEventsByDefinition').and.returnValue(of([])),
  };

  const mockToastService = {
    success: jasmine.createSpy('success'),
    error: jasmine.createSpy('error'),
    warning: jasmine.createSpy('warning'),
  };

  /** r63 D2304: the reader's active roles, changed per test. */
  let activeRoles: string[] = ['ROLE_LAB_DIRECTOR'];
  const mockRoleContext = {
    hasAnyActiveRole: (roles: string[]) => roles.some((r) => activeRoles.includes(r)),
    hasAnyActiveRoleExactly: (roles: string[]) => roles.some((r) => activeRoles.includes(r)),
    effectiveHospitalIdForRequest: () => 'h-1',
  };

  beforeEach(async () => {
    mockLabService.getQcSummary.and.returnValue(of(qcSummaryData));
    mockLabService.getValidationSummary.and.returnValue(of(validationData));
    mockLabService.getQcEventsByDefinition.and.returnValue(of([]));
    mockToastService.error.calls.reset();
    activeRoles = ['ROLE_LAB_DIRECTOR'];

    await TestBed.configureTestingModule({
      imports: [LabQcDashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: LabService, useValue: mockLabService },
        { provide: ToastService, useValue: mockToastService },
        { provide: RoleContextService, useValue: mockRoleContext },
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(LabQcDashboardComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('should load QC and validation data on init', () => {
    expect(component.loading()).toBeFalse();
    expect(component.qcSummary()).toEqual(qcSummaryData);
    expect(component.validationSummary()).toEqual(validationData);
  });

  describe('QA r117: the failure rate is over the controls that could be judged', () => {
    const row = (over: Partial<LabQcSummary>): LabQcSummary => ({
      testDefinitionId: 'def-r',
      testName: 'ALT',
      totalEvents: 10,
      passedEvents: 0,
      failedEvents: 0,
      passRate: 0,
      lastEventDate: '2026-04-01T10:00:00',
      ...over,
    });
    const badge = (): HTMLElement =>
      fixture.nativeElement.querySelector('[data-testid="qc-failure-rate-def-r"]');
    const show = (summary: LabQcSummary): void => {
      component.qcSummary.set([summary]);
      fixture.detectChanges();
    };

    it('one rejection and nine non-evaluable runs is 100 %, not 10 %', () => {
      const summary = row({ failedEvents: 1, notEvaluableEvents: 9 });
      expect(component.qcFailureRate(summary)).toBe(100);
      show(summary);
      expect(badge().textContent).toContain('100');
      expect(badge().classList).toContain('fail');
    });

    it('QA r127 B-03: the controls that could not be judged are counted beside the rate, with a note', () => {
      show(row({ totalEvents: 4, passedEvents: 1, failedEvents: 1, notEvaluableEvents: 2 }));
      const host = fixture.nativeElement as HTMLElement;
      const cell = host.querySelector('[data-testid="qc-not-evaluable-def-r"]');
      expect(cell?.textContent?.trim()).toBe('2');
      expect(badge().textContent).toContain('50');
      expect(host.querySelector('[data-testid="qc-failure-rate-note"]')).not.toBeNull();
      // An older server that does not send the count: zero, never a blank.
      show(row({ totalEvents: 4, failedEvents: 1 }));
      expect(
        host.querySelector('[data-testid="qc-not-evaluable-def-r"]')?.textContent?.trim(),
      ).toBe('0');
    });

    it('a set that is entirely non-evaluable shows a dash, neither green nor red', () => {
      const summary = row({ notEvaluableEvents: 10 });
      expect(component.qcFailureRate(summary)).toBeNull();
      show(summary);
      expect(badge().textContent?.trim()).toBe('—');
      expect(badge().classList).not.toContain('pass');
      expect(badge().classList).not.toContain('fail');
    });

    it('the ordinary case is unchanged', () => {
      expect(component.qcFailureRate(qcSummaryData[0])).toBe(4); // 2 of 50
      expect(component.qcFailureRate(qcSummaryData[1])).toBe(0);
      show(row({ totalEvents: 30, passedEvents: 30 }));
      expect(badge().classList).toContain('pass');
      expect(component.qcFailureRate(row({ totalEvents: 0 }))).toBeNull();
    });
  });

  it('should compute totalQcEvents', () => {
    expect(component.totalQcEvents()).toBe(80); // 50 + 30
  });

  it('should compute totalQcFailures', () => {
    expect(component.totalQcFailures()).toBe(2); // 2 + 0
  });

  it('should compute totalValidationStudies', () => {
    expect(component.totalValidationStudies()).toBe(10);
  });

  it('should compute overallPassRate', () => {
    expect(component.overallPassRate()).toBe(90); // 9/10 * 100
  });

  it('shows no rate when there are no validation studies', () => {
    component.validationSummary.set([]);
    fixture.detectChanges();
    const rate: HTMLElement = fixture.nativeElement.querySelector(
      '[data-testid="validation-pass-rate"]',
    );
    expect(rate.textContent?.trim()).toBe('—');
  });

  it('QA r129 B-05: every tile icon has a background, with or without validation studies', () => {
    const bare = (): string[] =>
      Array.from<HTMLElement>(fixture.nativeElement.querySelectorAll('.summary-card .icon-box'))
        .filter((box) => getComputedStyle(box).backgroundImage === 'none')
        .map((box) => box.className);
    expect(bare()).toEqual([]);
    component.validationSummary.set([]);
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelectorAll('.summary-card .icon-box').length,
    ).toBeGreaterThanOrEqual(4);
    expect(bare()).toEqual([]);
  });

  it('should show toast on load error', () => {
    mockLabService.getQcSummary.and.returnValue(throwError(() => new Error('fail')));
    const newFixture = TestBed.createComponent(LabQcDashboardComponent);
    newFixture.detectChanges();

    expect(mockToastService.error).toHaveBeenCalledWith('LAB_QC.TOAST.LOAD_FAILED');
  });

  // ── drill-down ──────────────────────────────────────────────────────────

  it('should expand chart on toggleChart', () => {
    component.toggleChart('def-1');
    expect(component.expandedDefinitionId()).toBe('def-1');
    expect(mockLabService.getQcEventsByDefinition).toHaveBeenCalledWith('def-1');
  });

  it('should collapse chart when same definition toggled', () => {
    component.toggleChart('def-1');
    component.toggleChart('def-1');
    expect(component.expandedDefinitionId()).toBeNull();
    expect(component.qcEvents()).toEqual([]);
  });

  it('should switch to different definition on toggle', () => {
    component.toggleChart('def-1');
    component.toggleChart('def-2');
    expect(component.expandedDefinitionId()).toBe('def-2');
  });

  it('should compute qcChartGroups as empty when no events', () => {
    component.qcEvents.set([]);
    expect(component.qcChartGroups()).toEqual([]);
  });

  it('should compute qcChartGroups with insufficient data', () => {
    const events: LabQcEvent[] = [
      {
        id: '1',
        qcLevel: 'LOW_CONTROL',
        measuredValue: 100,
        recordedAt: '2026-04-01T10:00:00',
      } as LabQcEvent,
      {
        id: '2',
        qcLevel: 'LOW_CONTROL',
        measuredValue: 102,
        recordedAt: '2026-04-02T10:00:00',
      } as LabQcEvent,
    ];
    component.qcEvents.set(events);
    const groups = component.qcChartGroups();
    expect(groups.length).toBe(1);
    expect(groups[0].level).toBe('LOW_CONTROL');
    expect(groups[0].insufficient).toBeTrue();
  });

  it('should compute full chart group with 3+ events', () => {
    const events: LabQcEvent[] = [
      {
        id: '1',
        qcLevel: 'HIGH_CONTROL',
        measuredValue: 100,
        recordedAt: '2026-04-01T10:00:00',
      } as LabQcEvent,
      {
        id: '2',
        qcLevel: 'HIGH_CONTROL',
        measuredValue: 102,
        recordedAt: '2026-04-02T10:00:00',
      } as LabQcEvent,
      {
        id: '3',
        qcLevel: 'HIGH_CONTROL',
        measuredValue: 98,
        recordedAt: '2026-04-03T10:00:00',
      } as LabQcEvent,
    ];
    component.qcEvents.set(events);
    const groups = component.qcChartGroups();
    expect(groups.length).toBe(1);
    expect(groups[0].insufficient).toBeFalse();
    expect(groups[0].points.length).toBe(3);
    expect(groups[0].mean).toBe(100);
    expect(groups[0].sd).toBeGreaterThan(0);
  });

  it('should show toast on chart load error', () => {
    mockLabService.getQcEventsByDefinition.and.returnValue(
      throwError(() => new Error('chart fail')),
    );
    component.toggleChart('def-1');
    expect(mockToastService.error).toHaveBeenCalledWith('LAB_QC.TOAST.CHART_LOAD_FAILED');
  });
  it('names the Westgard rule a run broke, as laboratories write it', () => {
    expect(component.westgardName('1_3S')).toBe('1-3s');
    expect(component.westgardName('2_2S')).toBe('2-2s');
    expect(component.westgardName('R_4S')).toBe('R-4s');
    expect(component.westgardName('4_1S')).toBe('4-1s');
    expect(component.westgardName('1_2S')).toBe('1-2s');
  });

  it('shows the rule of each recent run: a rejection, a warning, or none', () => {
    const run = (id: string, westgardRule: LabQcEvent['westgardRule'], passed: boolean) =>
      ({
        id,
        qcLevel: 'LOW_CONTROL',
        measuredValue: 4.25,
        recordedAt: `2026-04-0${id}T10:00:00`,
        passed,
        westgardRule,
      }) as LabQcEvent;
    mockLabService.getQcEventsByDefinition.and.returnValue(
      of([run('1', '1_2S', true), run('2', '2_2S', false), run('3', null, true)]),
    );
    component.toggleChart('def-1');
    fixture.detectChanges();

    const cells = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('[data-testid="qc-run-rule"]'),
    ).map((cell) => cell.textContent!.trim());
    // Newest first.
    expect(cells).toEqual(['—', 'LAB_QC.RUNS.RULE_REJECTS', 'LAB_QC.RUNS.RULE_WARNING']);
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="qc-rules-hint"]'),
    ).not.toBeNull();
  });

  it('QA r117: a run that could not be judged reads « non évaluable », and a lot other than the target’s is flagged', () => {
    const run = (id: string, extra: Partial<LabQcEvent>) =>
      ({
        id,
        qcLevel: 'LOW_CONTROL',
        measuredValue: 90,
        recordedAt: `2026-04-0${id}T10:00:00`,
        passed: false,
        ...extra,
      }) as LabQcEvent;
    mockLabService.getQcEventsByDefinition.and.returnValue(
      of([
        run('1', { evaluable: false }),
        run('2', { evaluable: true, passed: true, lotMismatch: true, targetLotNumber: 'L-1' }),
      ]),
    );
    component.toggleChart('def-1');
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    const notEvaluable = host.querySelectorAll('[data-testid="qc-run-not-evaluable"]');
    expect(notEvaluable.length).toBe(1);
    expect(notEvaluable[0].textContent).toContain('LAB_QC.RUNS.NOT_EVALUABLE');
    // Neither accepted nor rejected: the badge carries neither colour.
    expect(notEvaluable[0].classList.contains('pass')).toBeFalse();
    expect(notEvaluable[0].classList.contains('fail')).toBeFalse();
    expect(host.querySelectorAll('[data-testid="qc-run-lot-differs"]').length).toBe(1);
  });

  // ── r63 D2304: recording QC runs and the director's targets ──

  describe('QC entry (r63 D2304)', () => {
    const target = {
      id: 't-1',
      testDefinitionId: 'def-1',
      testDefinitionName: 'Kaliemie',
      qcLevel: 'LOW_CONTROL' as const,
      targetMean: 5,
      targetSd: 0.2,
      lotNumber: 'L-1',
      approvedByDisplay: 'Dir',
      approvedAt: '2026-11-19T08:00:00',
    };
    let lab: {
      listTestDefinitions: jasmine.Spy;
      getQcTargets: jasmine.Spy;
      recordQcEvent: jasmine.Spy;
      saveQcTarget: jasmine.Spy;
    };

    beforeEach(() => {
      lab = mockLabService as unknown as typeof lab;
      lab.listTestDefinitions = jasmine
        .createSpy('listTestDefinitions')
        .and.returnValue(
          of([{ id: 'def-1', testName: 'Kaliemie', testCode: 'K', isActive: true }]),
        );
      lab.getQcTargets = jasmine.createSpy('getQcTargets').and.returnValue(of([target]));
      lab.recordQcEvent = jasmine.createSpy('recordQcEvent').and.returnValue(of({}));
      lab.saveQcTarget = jasmine.createSpy('saveQcTarget').and.returnValue(of(target));
    });

    it('offers quantitative tests only and never selects a qualitative or culture test', () => {
      lab.listTestDefinitions.and.returnValue(
        of([
          { id: 'numeric', testName: 'Potassium', isActive: true },
          { id: 'qualitative', testName: 'Rapid test', isActive: true, expectedResult: 'Negative' },
          { id: 'culture', testName: 'Culture', isActive: true, culture: true },
          { id: 'retired', testName: 'Old test', isActive: false },
        ]),
      );
      component.openRecordForm('culture');
      expect(component.tests().map((item) => item.id)).toEqual(['numeric']);
      expect(component.qcTestId()).toBe('');
      expect(lab.getQcTargets).not.toHaveBeenCalled();
      component.openRecordForm('numeric');
      expect(component.qcTestId()).toBe('numeric');
    });

    it('lets the technician in: no validation-study read, the run form, no target editing', () => {
      activeRoles = ['ROLE_LAB_TECHNICIAN'];
      mockLabService.getValidationSummary.calls.reset();
      const techFixture = TestBed.createComponent(LabQcDashboardComponent);
      techFixture.detectChanges();
      const tech = techFixture.componentInstance;
      expect(mockLabService.getValidationSummary).not.toHaveBeenCalled();
      expect(tech.canRecord()).toBeTrue();
      expect(tech.canSetTargets()).toBeFalse();
      expect(
        techFixture.nativeElement.querySelector('[data-testid="qc-record-open"]'),
      ).not.toBeNull();
    });

    it('r96: without the lab-quality capability the dashboard is read; no run is recorded', () => {
      spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
      activeRoles = ['ROLE_SUPER_ADMIN'];
      const closed = TestBed.createComponent(LabQcDashboardComponent);
      closed.detectChanges();
      const reader = closed.componentInstance;
      expect(reader.canRecord()).toBeFalse();
      expect(closed.nativeElement.querySelector('[data-testid="qc-record-open"]')).toBeNull();
      reader.openRecordForm();
      closed.detectChanges();
      expect(reader.showRecordForm()).toBeFalse();
      expect(closed.nativeElement.querySelector('[data-testid="qc-record-form"]')).toBeNull();
      reader.recordRun();
      expect(lab.recordQcEvent).not.toHaveBeenCalled();
    });

    it('records a rejected run with its lot, sending the target mean as the expected value', () => {
      component.openRecordForm('def-1');
      component.qcMeasured.set('5,7');
      component.qcLot.set(' LOT-9 ');
      component.qcAccepted.set(false);
      expect(component.recordIncomplete()).toBeFalse();
      component.recordRun();
      expect(lab.recordQcEvent).toHaveBeenCalledWith(
        jasmine.objectContaining({
          hospitalId: 'h-1',
          testDefinitionId: 'def-1',
          qcLevel: 'LOW_CONTROL',
          measuredValue: 5.7,
          lotNumber: 'LOT-9',
          accepted: false,
        }),
      );
      expect(lab.recordQcEvent.calls.mostRecent().args[0].expectedValue).toBe(5);
    });

    it('needs an expected value and a decision when no target is set', () => {
      lab.getQcTargets.and.returnValue(of([]));
      component.openRecordForm('def-1');
      component.qcMeasured.set('5');
      expect(component.recordIncomplete()).toBeTrue();
      component.qcExpected.set('5');
      expect(component.recordIncomplete()).toBeTrue();
      component.qcAccepted.set(true);
      expect(component.recordIncomplete()).toBeFalse();
      expect(component.liveFlag()).toBeNull();
    });

    it('QA r117: with no target the form warns that the control cannot be judged, and says so once saved', () => {
      lab.getQcTargets.and.returnValue(of([]));
      lab.recordQcEvent.and.returnValue(of({ evaluable: false, passed: false }));
      mockToastService.success.calls.reset();
      mockToastService.warning.calls.reset();
      component.openRecordForm('def-1');
      fixture.detectChanges();

      const warning = (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="qc-not-evaluable-warning"]',
      );
      expect(warning?.getAttribute('role')).toBe('alert');
      expect(component.notEvaluable()).toBeTrue();

      component.qcMeasured.set('90');
      component.qcExpected.set('40');
      component.qcAccepted.set(true);
      component.recordRun();

      expect(mockToastService.warning).toHaveBeenCalledWith('LAB_QC.RECORD.SAVED_NOT_EVALUABLE');
      expect(mockToastService.success).not.toHaveBeenCalled();
    });

    it('QA r117: with a target the form does not warn, and an accepted run is said accepted', () => {
      lab.recordQcEvent.and.returnValue(of({ evaluable: true, passed: true }));
      mockToastService.success.calls.reset();
      mockToastService.warning.calls.reset();
      component.openRecordForm('def-1');
      fixture.detectChanges();

      expect(
        (fixture.nativeElement as HTMLElement).querySelector(
          '[data-testid="qc-not-evaluable-warning"]',
        ),
      ).toBeNull();
      component.qcMeasured.set('5.1');
      component.qcAccepted.set(true);
      component.recordRun();

      expect(mockToastService.success).toHaveBeenCalledWith('LAB_QC.RECORD.SAVED_ACCEPTED');
      expect(mockToastService.warning).not.toHaveBeenCalled();
    });

    it('QA r117: a lot other than the target’s is warned about, never blocked', () => {
      component.openRecordForm('def-1');
      component.qcMeasured.set('5.1');
      component.qcAccepted.set(true);
      component.qcLot.set(' l-1 ');
      fixture.detectChanges();
      const mismatch = () =>
        (fixture.nativeElement as HTMLElement).querySelector('[data-testid="qc-lot-mismatch"]');
      expect(component.lotMismatch()).toBeNull();
      expect(mismatch()).toBeNull();

      component.qcLot.set('LOT-OTHER');
      fixture.detectChanges();
      expect(component.lotMismatch()).toEqual({ lot: 'LOT-OTHER', target: 'L-1' });
      expect(mismatch()).not.toBeNull();
      expect(component.recordIncomplete()).toBeFalse();
      component.recordRun();
      expect(lab.recordQcEvent).toHaveBeenCalledWith(
        jasmine.objectContaining({ lotNumber: 'LOT-OTHER' }),
      );
    });

    it('shows the value against the target in SDs, only when a target is set', () => {
      component.openRecordForm('def-1');
      component.qcMeasured.set('5.5');
      expect(component.liveFlag()).toBe('OUTSIDE_2SD');
      component.qcMeasured.set('5.7');
      expect(component.liveFlag()).toBe('OUTSIDE_3SD');
      component.qcMeasured.set('5.1');
      expect(component.liveFlag()).toBe('WITHIN_2SD');
    });

    it('D2616: the target readout uses French decimals', () => {
      const previous = localStorage.getItem('lang');
      try {
        localStorage.setItem('lang', 'fr');
        resetStoredLangForTests();
        const translate = TestBed.inject(TranslateService);
        translate.setTranslation(
          'fr',
          { LAB_QC: { TARGET: { CURRENT: '{{mean}} / {{sd}}' } } },
          true,
        );
        translate.use('fr');
        component.openRecordForm('def-1');
        fixture.detectChanges();
        expect(
          fixture.nativeElement.querySelector('[data-testid="qc-target-readout"]').textContent,
        ).toContain('5 / 0,2');
      } finally {
        if (previous === null) localStorage.removeItem('lang');
        else localStorage.setItem('lang', previous);
        resetStoredLangForTests();
      }
    });

    it('lets the lab director set and approve a target', () => {
      component.openRecordForm('def-1');
      expect(component.canSetTargets()).toBeTrue();
      component.targetMean.set('4.8');
      component.targetSd.set('0.25');
      component.saveTarget();
      expect(lab.saveQcTarget).toHaveBeenCalledWith(
        jasmine.objectContaining({ testDefinitionId: 'def-1', targetMean: 4.8, targetSd: 0.25 }),
      );
    });

    it('QA D1124: an empty run is refused field by field, never sent', () => {
      component.openRecordForm();
      fixture.detectChanges();
      const marked = expectEmptySubmitRefusal(fixture, {
        button: '[data-testid="qc-record-submit"]',
        sent: lab.recordQcEvent,
      });
      expect(marked).toContain('qc-test');
    });

    it('QA D1124: an empty target is refused field by field, never sent', () => {
      lab.getQcTargets.and.returnValue(of([]));
      component.openRecordForm('def-1');
      fixture.detectChanges();
      const marked = expectEmptySubmitRefusal(fixture, {
        button: '[data-testid="qc-target-save"]',
        sent: lab.saveQcTarget,
      });
      expect(marked).toEqual(jasmine.arrayContaining(['qc-target-mean', 'qc-target-sd']));
    });

    it('fits a phone screen (390 px) without a sideways scroll', () => {
      component.openRecordForm('def-1');
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      host.style.display = 'block';
      host.style.width = '390px';
      const form = host.querySelector<HTMLElement>('[data-testid="qc-record-form"]')!;
      expect(form).not.toBeNull();
      expect(form.scrollWidth).toBeLessThanOrEqual(form.clientWidth + 1);
    });
  });
});
