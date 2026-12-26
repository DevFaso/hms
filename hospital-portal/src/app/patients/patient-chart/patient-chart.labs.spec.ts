import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { of, throwError } from 'rxjs';

import { PatientChartComponent } from './patient-chart.component';
import { PatientService, PatientLabResult } from '../../services/patient.service';
import { LabService, LabOrderResponse } from '../../services/lab.service';
import { ToastService } from '../../core/toast.service';
import { RoleContextService } from '../../core/role-context.service';
import { roleContextStub } from '../../testing/role-context.stub';
import { AuthService } from '../../auth/auth.service';
import { resetStoredLangForTests } from '../../shared/i18n/app-locale';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * B6 — the chart's Labs section. Wave 1 shipped the release ceremony; until
 * this section existed, `GET /patients/{id}/lab-results` had no caller on the
 * web, so a released result reached nobody.
 */
describe('PatientChartComponent — labs section', () => {
  let fixture: ComponentFixture<PatientChartComponent>;
  let component: PatientChartComponent;
  let patientService: jasmine.SpyObj<PatientService>;
  let labService: jasmine.SpyObj<LabService>;

  function released(overrides: Partial<PatientLabResult> = {}): PatientLabResult {
    return {
      id: 'r-1',
      testName: 'Hémoglobine',
      testCode: 'HGB',
      value: '9.2',
      unit: 'g/dL',
      referenceRange: '12 - 16 g/dL',
      status: 'ABNORMAL_LOW',
      released: true,
      resultedAt: '2026-09-20T09:30:00Z',
      orderedBy: 'Dr Sanou',
      performedBy: 'A. Kaboré',
      hospitalId: 'h-1',
      hospitalName: 'CHU Bogodogo',
      ...overrides,
    };
  }

  /** What the STAFF path returns for a row the lab has not released. */
  function unreleased(overrides: Partial<PatientLabResult> = {}): PatientLabResult {
    return {
      id: 'r-2',
      testName: 'Créatinine',
      // The staff endpoint does send the preliminary value and a grading; the
      // section must not render either until release.
      value: '150',
      unit: 'µmol/L',
      status: 'PENDING',
      released: false,
      hospitalId: 'h-1',
      hospitalName: 'CHU Bogodogo',
      ...overrides,
    };
  }

  function order(overrides: Partial<LabOrderResponse> = {}): LabOrderResponse {
    return {
      id: 'o-1',
      labOrderCode: 'LAB-0001',
      patientId: 'p-1',
      patientFullName: 'Awa Traoré',
      patientEmail: '',
      hospitalId: 'h-1',
      hospitalName: 'CHU Bogodogo',
      labTestName: 'Hémoglobine',
      labTestCode: 'HGB',
      orderDatetime: '2026-09-20T08:00:00Z',
      status: 'COMPLETED',
      clinicalIndication: '',
      medicalNecessityNote: '',
      notes: '',
      primaryDiagnosisCode: '',
      additionalDiagnosisCodes: [],
      orderChannel: '',
      createdAt: '2026-09-20T08:00:00Z',
      updatedAt: '2026-09-20T09:30:00Z',
      ...overrides,
    };
  }

  interface SetupOptions {
    roles?: string[];
    results?: PatientLabResult[];
    orders?: LabOrderResponse[];
    resultsFail?: boolean;
    ordersFail?: boolean;
    /** QA D504 — every chart list answers with X-Records-Withheld. */
    withheld?: boolean;
  }

  function setup(options: SetupOptions = {}): void {
    const roles = options.roles ?? ['ROLE_DOCTOR'];

    patientService = jasmine.createSpyObj<PatientService>('PatientService', [
      'getDoctorTimeline',
      'listAllergies',
      'listDiagnoses',
      'listChartUpdates',
      'listLabResults',
    ]);
    patientService.listAllergies.and.returnValue(of({ items: [], withheld: false }));
    const withheld = options.withheld ?? false;
    patientService.listDiagnoses.and.returnValue(of({ items: [], withheld }));
    patientService.listChartUpdates.and.returnValue(
      of({ items: { content: [], totalElements: 0 }, withheld }),
    );
    patientService.listLabResults.and.returnValue(
      options.resultsFail
        ? throwError(() => new Error('403'))
        : of({ items: options.results ?? [released()], withheld }),
    );

    labService = jasmine.createSpyObj<LabService>('LabService', ['listOrders']);
    labService.listOrders.and.returnValue(
      options.ordersFail ? throwError(() => new Error('403')) : of(options.orders ?? [order()]),
    );

    TestBed.configureTestingModule({
      imports: [PatientChartComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PatientService, useValue: patientService },
        { provide: LabService, useValue: labService },
        {
          provide: RoleContextService,
          useValue: roleContextStub({ superAdmin: false, hospitalId: 'h-1', roles }),
        },
        {
          provide: AuthService,
          useValue: {
            isAuthenticated: () => true,
            getRoles: () => roles,
            getHospitalId: () => 'h-1',
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });

    fixture = TestBed.createComponent(PatientChartComponent);
    component = fixture.componentInstance;
    component.patientId = 'p-1';
    fixture.detectChanges();
  }

  function openLabs(): void {
    component.setSection('labs');
    fixture.detectChanges();
  }

  function tabLabels(): string[] {
    return Array.from(fixture.nativeElement.querySelectorAll('.chart-tab') as NodeListOf<Element>)
      .map((el) => el.textContent?.trim() ?? '')
      .filter((label) => label.length > 0);
  }

  /* ── QA D504: an opt-out never makes a section read as the whole record ── */

  function note(testId: string): Element | null {
    return fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);
  }

  it('QA D504: problems, chart updates and labs each say the list is incomplete when rows are withheld', () => {
    setup({ withheld: true });

    component.setSection('problems');
    component.loadProblems();
    fixture.detectChanges();
    expect(note('problems-withheld')).not.toBeNull();

    component.setSection('updates');
    component.loadUpdates();
    fixture.detectChanges();
    expect(note('updates-withheld')).not.toBeNull();

    openLabs();
    expect(note('labs-withheld')).not.toBeNull();
  });

  it('QA D504: a complete list shows no withheld note', () => {
    setup();

    component.setSection('problems');
    component.loadProblems();
    fixture.detectChanges();
    expect(note('problems-withheld')).toBeNull();

    component.setSection('updates');
    component.loadUpdates();
    fixture.detectChanges();
    expect(note('updates-withheld')).toBeNull();

    openLabs();
    expect(note('labs-withheld')).toBeNull();
  });

  /* ── The gate ── */

  it('shows the Labs tab for a doctor and reads both lab endpoints', () => {
    setup({ roles: ['ROLE_DOCTOR'] });

    expect(tabLabels()).toContain('CHART.LABS');

    openLabs();

    expect(patientService.listLabResults).toHaveBeenCalledWith('p-1', {
      hospitalId: 'h-1',
      limit: 25,
    });
    expect(labService.listOrders).toHaveBeenCalledWith({ patientId: 'p-1', size: 25 });
  });

  it('hides the Labs tab from a role neither lab endpoint admits', () => {
    // A physiotherapist reaches the chart (CHART_REVIEW / allergies) but is on
    // neither PatientLabResultController's nor LabOrderController's list.
    setup({ roles: ['ROLE_PHYSIOTHERAPIST'] });

    expect(tabLabels()).not.toContain('CHART.LABS');
    expect(component.canViewLabs()).toBeFalse();

    openLabs();

    expect(patientService.listLabResults).not.toHaveBeenCalled();
    expect(labService.listOrders).not.toHaveBeenCalled();
    expect(fixture.nativeElement.querySelector('.labs-heading')).toBeNull();
  });

  it('shows the Labs tab to a surgeon, whom the backend expands into a doctor', () => {
    // hasAnyActiveRole compares raw strings and does not expand, so a list
    // naming only ROLE_DOCTOR is narrower than the endpoint it mirrors — and
    // B7's in-basket category links a surgeon straight here.
    setup({ roles: ['ROLE_SURGEON'] });

    expect(component.canViewLabs()).toBeTrue();
    expect(tabLabels()).toContain('CHART.LABS');

    openLabs();
    expect(patientService.listLabResults).toHaveBeenCalled();
    expect(labService.listOrders).toHaveBeenCalled();
  });

  it('shows the Labs tab to a physician', () => {
    setup({ roles: ['ROLE_PHYSICIAN'] });

    expect(tabLabels()).toContain('CHART.LABS');
  });

  it('reads results but never lab orders for a pharmacist', () => {
    // SecurityConfig's GET matcher for /lab-orders omits ROLE_PHARMACIST, so
    // that call is a guaranteed 403 — the section must not make it.
    setup({ roles: ['ROLE_PHARMACIST'] });
    openLabs();

    expect(patientService.listLabResults).toHaveBeenCalled();
    expect(labService.listOrders).not.toHaveBeenCalled();
  });

  /* ── Rendering ── */

  it('renders a released result with its value, unit and reference range', () => {
    // QA D1106 (round 19): in the reader's notation — "9,2" and "12 – 16 g/dL"
    // in French (this assertion read the raw "9.2" / "12 - 16 g/dL" before).
    const previousLang = localStorage.getItem('lang');
    localStorage.setItem('lang', 'fr');
    resetStoredLangForTests();
    try {
      setup({ roles: ['ROLE_DOCTOR'], results: [released({ referenceRange: '12 - 15.5 g/dL' })] });
      openLabs();

      const text = fixture.nativeElement.textContent as string;
      expect(text).toContain('9,2');
      expect(text).toContain('g/dL');
      expect(text).toContain('12 – 15,5 g/dL');
      expect(text).not.toContain('9.2');
      expect(text).toContain('CHART.LAB_STATUS_ABNORMAL_LOW');
    } finally {
      if (previousLang === null) localStorage.removeItem('lang');
      else localStorage.setItem('lang', previousLang);
      resetStoredLangForTests();
    }
  });

  it('separates the value, its unit and the correction badge with real spaces (round 19)', () => {
    // Angular drops whitespace-only text between elements: the cell read
    // "9,2g/dLCorrigé" before the spaces became text.
    setup({ roles: ['ROLE_DOCTOR'], results: [released({ corrected: true })] });
    openLabs();

    const cell = (fixture.nativeElement.querySelector('.lab-value') as HTMLElement).closest('td')!;
    const text = (cell.textContent ?? '').replaceAll(/\s+/g, ' ').trim();
    expect(text).toMatch(/^9[.,]2 g\/dL LAB_RESULTS\.CORRECTED$/);
  });

  it('renders an unreleased row as pending, with no value and no abnormal colouring', () => {
    setup({ roles: ['ROLE_DOCTOR'], results: [unreleased()] });
    openLabs();

    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('CHART.LAB_AWAITING_RELEASE');
    expect(text).toContain('CHART.LAB_STATUS_PENDING');
    // The preliminary value the staff endpoint sent is deliberately not drawn.
    expect(text).not.toContain('150');
    expect(fixture.nativeElement.querySelector('.lab-value')).toBeNull();
    expect(fixture.nativeElement.querySelector('.lab-abnormal')).toBeNull();
    expect(fixture.nativeElement.querySelector('.lab-normal')).toBeNull();
    expect(fixture.nativeElement.querySelector('tr.pending-row')).not.toBeNull();
  });

  it('labels a pending row PENDING even when the payload graded it NORMAL', () => {
    setup({ roles: ['ROLE_DOCTOR'], results: [unreleased({ status: 'NORMAL' })] });
    openLabs();

    expect(component.labStatusKey(unreleased({ status: 'NORMAL' }))).toBe(
      'CHART.LAB_STATUS_PENDING',
    );
    expect(component.labStatusClass(unreleased({ status: 'NORMAL' }))).toBe(
      'lab-badge lab-pending',
    );
  });

  it('labels a released row no range in its unit could grade "not graded: units differ", never Normal', () => {
    const ungraded = released({ status: 'NORMAL', referenceRange: undefined, unitMismatch: true });
    setup({ roles: ['ROLE_DOCTOR'], results: [ungraded] });
    openLabs();

    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('CHART.LAB_STATUS_NOT_GRADED_UNITS');
    expect(text).not.toContain('CHART.LAB_STATUS_NORMAL');
    expect(fixture.nativeElement.querySelector('.lab-ungraded')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.lab-normal')).toBeNull();
  });

  it('keeps an abnormal flag the analyser recorded on a row whose units differ', () => {
    const flagged = released({ status: 'ABNORMAL_HIGH', unitMismatch: true });

    setup({ roles: ['ROLE_DOCTOR'], results: [flagged] });
    expect(component.labStatusKey(flagged)).toBe('CHART.LAB_STATUS_ABNORMAL_HIGH');
    expect(component.labStatusClass(flagged)).toBe('lab-badge lab-abnormal');
  });

  it('renders the order status through the labOrderStatus enum vocabulary', () => {
    setup({ roles: ['ROLE_DOCTOR'], orders: [order({ status: 'RESULTED' })] });
    openLabs();

    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('LAB-0001');
    expect(text).toContain('Awaiting validation');
  });

  it('R116-P2-02: labels an order a reflex rule added, naming its parent by number and never by id', () => {
    const parentId = '0b6f2c1e-3d4a-4f5b-8c9d-0e1f2a3b4c5d';
    setup({
      roles: ['ROLE_DOCTOR'],
      orders: [
        order({ id: 'o-2', labOrderCode: 'LAB-0002' }),
        order({
          reflexOrder: true,
          reflexParentOrderId: parentId,
          reflexParentOrderCode: 'LAB-000037',
          reflexAfterValidatedResult: true,
        }),
        order({
          id: 'o-3',
          labOrderCode: 'LAB-0003',
          reflexOrder: true,
          reflexParentOrderCode: 'LAB-000020',
        }),
      ],
    });
    openLabs();

    const reflex = fixture.nativeElement.querySelector(
      '[data-testid="chart-lab-reflex-o-1"]',
    ) as HTMLElement;
    expect(reflex).withContext('the reflex order is labelled').not.toBeNull();
    expect(reflex.textContent).toContain('LAB.REFLEX_ORDER.AUTOMATIC');
    expect(reflex.textContent).toContain('LAB.REFLEX_ORDER.AFTER_ORDER');
    // R116 RT2-L1: an order added before the fix (it fired on a result only typed) never says « validé ».
    const legacy = fixture.nativeElement.querySelector(
      '[data-testid="chart-lab-reflex-o-3"]',
    ) as HTMLElement;
    expect(legacy.textContent).toContain('LAB.REFLEX_ORDER.FOLLOWS_ORDER');
    expect(legacy.textContent).not.toContain('LAB.REFLEX_ORDER.AFTER_ORDER');
    expect(fixture.nativeElement.querySelector('[data-testid="chart-lab-reflex-o-2"]'))
      .withContext('an order a person placed carries no reflex label')
      .toBeNull();
    expect(fixture.nativeElement.textContent as string).not.toContain(parentId);
  });

  it('says the orders block is scoped to this hospital, because the results block is not', () => {
    setup({ roles: ['ROLE_DOCTOR'] });
    openLabs();

    expect(fixture.nativeElement.textContent).toContain('CHART.LAB_ORDERS_SCOPE_HINT');
  });

  it('says the results block shows every stored row, superseded preliminaries included', () => {
    // The staff path returns BOTH rows of an analyzer's preliminary/final
    // pair, and the DTO carries no supersession marker — so the section says
    // so rather than guessing which row to hide.
    setup({ roles: ['ROLE_DOCTOR'] });
    openLabs();

    expect(fixture.nativeElement.textContent).toContain('CHART.LAB_RESULTS_SCOPE_HINT');
  });

  it('says so when a list came back capped, instead of reading as a full history', () => {
    const page = Array.from({ length: 25 }, (_, i) => released({ id: 'r-' + i }));
    setup({ roles: ['ROLE_DOCTOR'], results: page, orders: [order()] });
    openLabs();

    expect(component.labResultsTruncated()).toBeTrue();
    expect(component.labOrdersTruncated()).toBeFalse();
    expect(fixture.nativeElement.textContent).toContain('CHART.LAB_TRUNCATED');
  });

  it('shows no truncation hint on a short list', () => {
    setup({ roles: ['ROLE_DOCTOR'], results: [released()], orders: [order()] });
    openLabs();

    expect(component.labResultsTruncated()).toBeFalse();
    expect(fixture.nativeElement.textContent).not.toContain('CHART.LAB_TRUNCATED');
  });

  it('keeps the cross-hospital marker on a row that is both foreign and pending', () => {
    // Same specificity, later rule wins: without the combined selector the
    // pending border silently replaces the E8 #50 provenance border.
    setup({
      roles: ['ROLE_DOCTOR'],
      results: [unreleased({ hospitalId: 'h-2', hospitalName: 'CHU Yalgado' })],
    });
    openLabs();

    const row = fixture.nativeElement.querySelector('tr.pending-row');
    expect(row).not.toBeNull();
    expect(row.classList.contains('foreign-row')).toBeTrue();
  });

  it('marks a lab row foreign against the scope it was FETCHED under', () => {
    setup({
      roles: ['ROLE_DOCTOR'],
      results: [released({ hospitalId: 'h-1' }), released({ id: 'r-9', hospitalId: 'h-2' })],
    });
    openLabs();

    // h-1 is the scope the rows were fetched under, so only the h-2 row
    // carries the E8 #50 marker.
    expect(component.labsLoadedFor()).toBe('h-1');
    expect(component.isForeignLabRow({ hospitalId: 'h-1' })).toBeFalse();
    expect(component.isForeignLabRow({ hospitalId: 'h-2' })).toBeTrue();
    expect(component.isForeignLabRow({})).toBeFalse();
    expect(fixture.nativeElement.querySelectorAll('tr.foreign-row').length).toBe(1);
  });

  it('re-reads at once when the scope chip moves while the Labs tab is open', () => {
    // The REAL RoleContextService, because the watcher is an effect over its
    // signals and the stub's accessors are plain functions — under the stub
    // the effect never re-runs and deleting it would leave the suite green.
    patientService = jasmine.createSpyObj<PatientService>('PatientService', [
      'getDoctorTimeline',
      'listAllergies',
      'listDiagnoses',
      'listChartUpdates',
      'listLabResults',
    ]);
    patientService.listAllergies.and.returnValue(of({ items: [], withheld: false }));
    patientService.listDiagnoses.and.returnValue(of({ items: [], withheld: false }));
    patientService.listChartUpdates.and.returnValue(
      of({ items: { content: [], totalElements: 0 }, withheld: false }),
    );
    patientService.listLabResults.and.returnValue(of({ items: [released()], withheld: false }));
    labService = jasmine.createSpyObj<LabService>('LabService', ['listOrders']);
    labService.listOrders.and.returnValue(of([order()]));

    TestBed.configureTestingModule({
      imports: [PatientChartComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PatientService, useValue: patientService },
        { provide: LabService, useValue: labService },
        {
          provide: AuthService,
          useValue: {
            isAuthenticated: () => true,
            getRoles: () => ['ROLE_DOCTOR'],
            getHospitalId: () => null,
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    const roleContext = TestBed.inject(RoleContextService);
    roleContext.setRoles(['ROLE_DOCTOR']);
    roleContext.activeHospitalId = 'h-1';

    fixture = TestBed.createComponent(PatientChartComponent);
    component = fixture.componentInstance;
    component.patientId = 'p-1';
    fixture.detectChanges();

    openLabs();
    expect(patientService.listLabResults).toHaveBeenCalledTimes(1);
    expect(labService.listOrders).toHaveBeenCalledTimes(1);

    // No navigation, no tab switch: the chip alone.
    roleContext.activeHospitalId = 'h-2';
    fixture.detectChanges();

    expect(patientService.listLabResults).toHaveBeenCalledTimes(2);
    expect(labService.listOrders).toHaveBeenCalledTimes(2);
    expect(patientService.listLabResults.calls.mostRecent().args[1]).toEqual({
      hospitalId: 'h-2',
      limit: 25,
    });
  });

  it('refuses to read the labs with no hospital scope, and says so', () => {
    // Unscoped, both reads go out with no hospitalId and no X-Hospital-Id:
    // every tenant's rows, past readableHospitalIds, with no reach row
    // written. The section points at the chip instead.
    const state = {
      superAdmin: true,
      hospitalId: null as string | null,
      roles: ['ROLE_SUPER_ADMIN', 'ROLE_DOCTOR'],
    };
    patientService = jasmine.createSpyObj<PatientService>('PatientService', [
      'getDoctorTimeline',
      'listAllergies',
      'listDiagnoses',
      'listChartUpdates',
      'listLabResults',
    ]);
    patientService.listAllergies.and.returnValue(of({ items: [], withheld: false }));
    patientService.listDiagnoses.and.returnValue(of({ items: [], withheld: false }));
    patientService.listChartUpdates.and.returnValue(
      of({ items: { content: [], totalElements: 0 }, withheld: false }),
    );
    patientService.listLabResults.and.returnValue(of({ items: [released()], withheld: false }));
    labService = jasmine.createSpyObj<LabService>('LabService', ['listOrders']);
    labService.listOrders.and.returnValue(of([order()]));

    TestBed.configureTestingModule({
      imports: [PatientChartComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PatientService, useValue: patientService },
        { provide: LabService, useValue: labService },
        { provide: RoleContextService, useValue: roleContextStub(state) },
        {
          provide: AuthService,
          useValue: {
            isAuthenticated: () => true,
            getRoles: () => state.roles,
            getHospitalId: () => null,
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    fixture = TestBed.createComponent(PatientChartComponent);
    component = fixture.componentInstance;
    component.patientId = 'p-1';
    fixture.detectChanges();

    openLabs();

    expect(component.labsScoped()).toBeFalse();
    expect(patientService.listLabResults).not.toHaveBeenCalled();
    expect(labService.listOrders).not.toHaveBeenCalled();
    expect(fixture.nativeElement.querySelector('[data-testid="labs-no-hospital"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.data-table')).toBeNull();
  });

  it('reads as soon as a hospital is picked, having refused while there was none', () => {
    // The REAL service: the recovery runs through labScopeWatcher, an effect
    // over its signals, which the stub's plain accessors cannot drive. Without
    // this the Labs tab could stay on the hint for ever after a pick and the
    // suite would not notice.
    patientService = jasmine.createSpyObj<PatientService>('PatientService', [
      'getDoctorTimeline',
      'listAllergies',
      'listDiagnoses',
      'listChartUpdates',
      'listLabResults',
    ]);
    patientService.listAllergies.and.returnValue(of({ items: [], withheld: false }));
    patientService.listDiagnoses.and.returnValue(of({ items: [], withheld: false }));
    patientService.listChartUpdates.and.returnValue(
      of({ items: { content: [], totalElements: 0 }, withheld: false }),
    );
    patientService.listLabResults.and.returnValue(of({ items: [released()], withheld: false }));
    labService = jasmine.createSpyObj<LabService>('LabService', ['listOrders']);
    labService.listOrders.and.returnValue(of([order()]));

    TestBed.configureTestingModule({
      imports: [PatientChartComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PatientService, useValue: patientService },
        { provide: LabService, useValue: labService },
        {
          provide: AuthService,
          useValue: {
            isAuthenticated: () => true,
            getRoles: () => ['ROLE_DOCTOR'],
            getHospitalId: () => null,
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    const roleContext = TestBed.inject(RoleContextService);
    roleContext.setRoles(['ROLE_DOCTOR']);
    roleContext.activeHospitalId = null;

    fixture = TestBed.createComponent(PatientChartComponent);
    component = fixture.componentInstance;
    component.patientId = 'p-1';
    fixture.detectChanges();

    openLabs();
    expect(component.labsScoped()).toBeFalse();
    expect(patientService.listLabResults).not.toHaveBeenCalled();
    expect(labService.listOrders).not.toHaveBeenCalled();

    roleContext.activeHospitalId = 'h-1';
    fixture.detectChanges();

    expect(component.labsScoped()).toBeTrue();
    expect(patientService.listLabResults).toHaveBeenCalledTimes(1);
    expect(labService.listOrders).toHaveBeenCalledTimes(1);
    // The row is on screen (its value, in the reader's notation since D1106).
    expect(fixture.nativeElement.textContent).toMatch(/9[.,]2/);
  });

  /* ── Empty and error states ── */

  it('renders the empty state for both blocks when the patient has no labs', () => {
    setup({ roles: ['ROLE_DOCTOR'], results: [], orders: [] });
    openLabs();

    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('CHART.NO_LAB_RESULTS');
    expect(text).toContain('CHART.NO_LAB_ORDERS');
    expect(fixture.nativeElement.querySelector('.error-state')).toBeNull();
  });

  it('renders an error state — not an empty list — when the results read fails', () => {
    setup({ roles: ['ROLE_DOCTOR'], resultsFail: true });
    openLabs();

    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('CHART.LAB_RESULTS_LOAD_ERROR');
    expect(text).not.toContain('CHART.NO_LAB_RESULTS');
    expect(component.labResultsError()).toBeTrue();
    // The other block is unaffected.
    expect(component.labOrdersError()).toBeFalse();
  });

  it('renders an error state when the orders read fails', () => {
    setup({ roles: ['ROLE_DOCTOR'], ordersFail: true });
    openLabs();

    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('CHART.LAB_ORDERS_LOAD_ERROR');
    expect(text).not.toContain('CHART.NO_LAB_ORDERS');
  });

  it('keeps the rows on screen when a refresh over them fails', () => {
    setup({ roles: ['ROLE_DOCTOR'], results: [released()], orders: [order()] });
    openLabs();
    // The row is on screen (its value, in the reader's notation since D1106).
    expect(fixture.nativeElement.textContent).toMatch(/9[.,]2/);

    patientService.listLabResults.and.returnValue(throwError(() => new Error('502')));
    component.loadLabResults();
    fixture.detectChanges();

    // The rows the clinician was reading are still drawn, with the failure
    // stated above them rather than replacing them.
    expect(component.labResultsError()).toBeTrue();
    // The row is on screen (its value, in the reader's notation since D1106).
    expect(fixture.nativeElement.textContent).toMatch(/9[.,]2/);
    expect(fixture.nativeElement.querySelector('.stale-banner')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.error-state')).toBeNull();
  });

  it('retries only the block that failed, leaving the other one on screen', () => {
    setup({ roles: ['ROLE_DOCTOR'], resultsFail: true });
    openLabs();
    expect(patientService.listLabResults).toHaveBeenCalledTimes(1);
    expect(labService.listOrders).toHaveBeenCalledTimes(1);

    patientService.listLabResults.and.returnValue(of({ items: [released()], withheld: false }));
    component.loadLabResults();
    fixture.detectChanges();

    expect(patientService.listLabResults).toHaveBeenCalledTimes(2);
    // The orders table the clinician was reading is neither re-fetched nor
    // replaced by a spinner.
    expect(labService.listOrders).toHaveBeenCalledTimes(1);
    expect(component.labResultsError()).toBeFalse();
    // The row is on screen (its value, in the reader's notation since D1106).
    expect(fixture.nativeElement.textContent).toMatch(/9[.,]2/);
  });

  it('re-reads BOTH blocks when Retry is pressed after the scope moved', () => {
    // Otherwise the retried block renders the new hospital's rows directly
    // above the other block's rows from the old one, under one heading.
    const scope = roleContextStub({ superAdmin: false, hospitalId: 'h-1', roles: ['ROLE_DOCTOR'] });
    patientService = jasmine.createSpyObj<PatientService>('PatientService', [
      'getDoctorTimeline',
      'listAllergies',
      'listDiagnoses',
      'listChartUpdates',
      'listLabResults',
    ]);
    patientService.listAllergies.and.returnValue(of({ items: [], withheld: false }));
    patientService.listDiagnoses.and.returnValue(of({ items: [], withheld: false }));
    patientService.listChartUpdates.and.returnValue(
      of({ items: { content: [], totalElements: 0 }, withheld: false }),
    );
    patientService.listLabResults.and.returnValue(throwError(() => new Error('500')));
    labService = jasmine.createSpyObj<LabService>('LabService', ['listOrders']);
    labService.listOrders.and.returnValue(of([order()]));

    TestBed.configureTestingModule({
      imports: [PatientChartComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PatientService, useValue: patientService },
        { provide: LabService, useValue: labService },
        { provide: RoleContextService, useValue: scope },
        {
          provide: AuthService,
          useValue: {
            isAuthenticated: () => true,
            getRoles: () => scope.activeRoles,
            getHospitalId: () => scope.effectiveHospitalIdForRequest(),
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    fixture = TestBed.createComponent(PatientChartComponent);
    component = fixture.componentInstance;
    component.patientId = 'p-1';
    fixture.detectChanges();

    openLabs();
    expect(labService.listOrders).toHaveBeenCalledTimes(1);

    scope.set({ hospitalId: 'h-2' });
    patientService.listLabResults.and.returnValue(of({ items: [released()], withheld: false }));
    // Retry lands before change detection lets the scope watcher run: this
    // pins Retry's own guard. (Once the watcher runs it re-reads the section
    // for the new scope as well — that path has its own test below.)
    component.loadLabResults();

    // Both blocks re-read, under the new scope.
    expect(labService.listOrders).toHaveBeenCalledTimes(2);
    expect(patientService.listLabResults.calls.mostRecent().args[1]).toEqual({
      hospitalId: 'h-2',
      limit: 25,
    });
  });

  it('looks again on a revisit while the section has nothing to show', () => {
    // A result released while the chart is open must not be hidden behind a
    // cached empty list — the other three sections re-read the same way.
    setup({ roles: ['ROLE_DOCTOR'], results: [], orders: [] });
    openLabs();
    expect(patientService.listLabResults).toHaveBeenCalledTimes(1);

    patientService.listLabResults.and.returnValue(of({ items: [released()], withheld: false }));
    component.setSection('allergies');
    openLabs();

    expect(patientService.listLabResults).toHaveBeenCalledTimes(2);
    // The row is on screen (its value, in the reader's notation since D1106).
    expect(fixture.nativeElement.textContent).toMatch(/9[.,]2/);
  });

  it('keeps looking for results even when the ORDERS read failed', () => {
    // One section-wide "is it empty" flag froze the results block's re-read
    // as soon as the orders block errored, so a result released after that
    // failure never appeared however often the clinician came back.
    setup({ roles: ['ROLE_DOCTOR'], results: [], ordersFail: true });
    openLabs();
    expect(patientService.listLabResults).toHaveBeenCalledTimes(1);
    expect(component.labOrdersError()).toBeTrue();

    patientService.listLabResults.and.returnValue(of({ items: [released()], withheld: false }));
    component.setSection('allergies');
    openLabs();

    expect(patientService.listLabResults).toHaveBeenCalledTimes(2);
    // The row is on screen (its value, in the reader's notation since D1106).
    expect(fixture.nativeElement.textContent).toMatch(/9[.,]2/);
    // The failed block keeps its error card and is NOT retried silently.
    expect(labService.listOrders).toHaveBeenCalledTimes(1);
    expect(fixture.nativeElement.textContent).toContain('CHART.LAB_ORDERS_LOAD_ERROR');
  });

  it('does not re-read on a revisit once the section has rows', () => {
    setup({ roles: ['ROLE_DOCTOR'], results: [released()], orders: [order()] });
    openLabs();
    component.setSection('allergies');
    openLabs();

    expect(patientService.listLabResults).toHaveBeenCalledTimes(1);
    expect(labService.listOrders).toHaveBeenCalledTimes(1);
  });

  it('re-reads a populated section on demand from the Refresh control', () => {
    setup({ roles: ['ROLE_DOCTOR'], results: [released()], orders: [order()] });
    openLabs();

    const refresh = fixture.nativeElement.querySelector(
      '.section-toolbar button',
    ) as HTMLButtonElement;
    expect(refresh).not.toBeNull();
    refresh.click();
    fixture.detectChanges();

    expect(patientService.listLabResults).toHaveBeenCalledTimes(2);
    expect(labService.listOrders).toHaveBeenCalledTimes(2);
  });

  it('re-reads when the hospital the request is scoped to changes', () => {
    // Both lab reads are scoped, so rows from the previous scope must not
    // survive the change. The key is hospitalId() — the same value the
    // results request sends — not a "have we loaded" boolean.
    const scope = roleContextStub({ superAdmin: false, hospitalId: 'h-1', roles: ['ROLE_DOCTOR'] });
    patientService = jasmine.createSpyObj<PatientService>('PatientService', [
      'getDoctorTimeline',
      'listAllergies',
      'listDiagnoses',
      'listChartUpdates',
      'listLabResults',
    ]);
    patientService.listAllergies.and.returnValue(of({ items: [], withheld: false }));
    patientService.listDiagnoses.and.returnValue(of({ items: [], withheld: false }));
    patientService.listChartUpdates.and.returnValue(
      of({ items: { content: [], totalElements: 0 }, withheld: false }),
    );
    patientService.listLabResults.and.returnValue(of({ items: [released()], withheld: false }));
    labService = jasmine.createSpyObj<LabService>('LabService', ['listOrders']);
    labService.listOrders.and.returnValue(of([order()]));

    TestBed.configureTestingModule({
      imports: [PatientChartComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PatientService, useValue: patientService },
        { provide: LabService, useValue: labService },
        { provide: RoleContextService, useValue: scope },
        {
          provide: AuthService,
          useValue: {
            isAuthenticated: () => true,
            getRoles: () => scope.activeRoles,
            getHospitalId: () => scope.effectiveHospitalIdForRequest(),
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    fixture = TestBed.createComponent(PatientChartComponent);
    component = fixture.componentInstance;
    component.patientId = 'p-1';
    fixture.detectChanges();

    openLabs();
    expect(patientService.listLabResults).toHaveBeenCalledTimes(1);

    // The chip moves while another section is on screen; change detection
    // runs the scope watcher, which drops the cached rows without re-reading.
    component.setSection('allergies');
    scope.set({ hospitalId: 'h-2' });
    fixture.detectChanges();
    expect(patientService.listLabResults).toHaveBeenCalledTimes(1);
    openLabs();

    expect(patientService.listLabResults).toHaveBeenCalledTimes(2);
    expect(patientService.listLabResults.calls.mostRecent().args[1]).toEqual({
      hospitalId: 'h-2',
      limit: 25,
    });
  });
  it('QA D1016 (round 18): the chart Labs table marks a corrected released value, and only that one', () => {
    setup({
      results: [released({ id: 'r-c', corrected: true }), released({ id: 'r-n', testName: 'NFS' })],
    });
    openLabs();
    const rows = Array.from(
      fixture.nativeElement.querySelectorAll('tbody tr') as NodeListOf<HTMLElement>,
    ).filter((tr) => tr.querySelector('.lab-value'));
    expect(rows.length).toBe(2);
    expect(rows[0].querySelector('[data-testid="lab-correction-badge"]')).not.toBeNull();
    expect(rows[1].querySelector('[data-testid="lab-correction-badge"]')).toBeNull();
  });
});
