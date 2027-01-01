import { resetStoredLangForTests } from '../shared/i18n/app-locale';
import { TestBed, ComponentFixture } from '@angular/core/testing';
import { ActivatedRoute, Router, provideRouter } from '@angular/router';
import { HttpErrorResponse, provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, throwError } from 'rxjs';
import { PatientDetailComponent } from './patient-detail';
import { PatientService } from '../services/patient.service';
import { VitalSignService, VitalSignResponse } from '../services/vital-sign.service';
import { EncounterService } from '../services/encounter.service';
import { AppointmentService } from '../services/appointment.service';
import { ToastService } from '../core/toast.service';
import { PermissionService } from '../core/permission.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { BpaService } from '../services/bpa.service';
import { CdsAcknowledgementService } from '../services/cds-acknowledgement.service';
import { StoryboardService } from '../services/storyboard.service';
import {
  CHART_REVIEW_VIEW_ROLES,
  STORYBOARD_VIEW_ROLES,
  VOIDED_CLOSURES_VIEW_ROLES,
} from './patient-chart/chart-access';
import { BreakGlassService } from '../services/break-glass.service';
import {
  expectEmptySubmitRefusal,
  expectFieldsMarked,
  fieldErrorsResponse,
} from '../testing/form-refusal-behaviour';
import { AuthService } from '../auth/auth.service';
import { FluidBalanceService } from '../services/fluid-balance.service';
import { MicroService } from '../services/micro.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('PatientDetailComponent', () => {
  let component: PatientDetailComponent;
  let fixture: ComponentFixture<PatientDetailComponent>;
  let patientServiceSpy: jasmine.SpyObj<PatientService>;
  let vitalServiceSpy: jasmine.SpyObj<VitalSignService>;
  let encounterServiceSpy: jasmine.SpyObj<EncounterService>;
  let appointmentServiceSpy: jasmine.SpyObj<AppointmentService>;
  let toastSpy: jasmine.SpyObj<ToastService>;
  let permissionSpy: jasmine.SpyObj<PermissionService>;
  let roleContextSpy: jasmine.SpyObj<RoleContextService>;
  let bpaServiceSpy: jasmine.SpyObj<BpaService>;
  let storyboardServiceSpy: jasmine.SpyObj<StoryboardService>;

  const mockPatient = {
    id: 'p1',
    firstName: 'John',
    lastName: 'Doe',
    dateOfBirth: '1998-01-01',
    gender: 'MALE',
    medicalHistorySummary: null,
  } as any;

  beforeEach(async () => {
    patientServiceSpy = jasmine.createSpyObj('PatientService', [
      'getById',
      'addressHistory',
      'downloadRecordPdf',
      // QA D4712: the portal-activation card reads its SMS state when it renders.
      'getPortalActivationState',
    ]);
    patientServiceSpy.getPortalActivationState.and.returnValue(of({ invitation: 'NONE' }));
    vitalServiceSpy = jasmine.createSpyObj('VitalSignService', ['getRecent', 'getGrowthChart']);
    encounterServiceSpy = jasmine.createSpyObj('EncounterService', ['list', 'listForPatient']);
    appointmentServiceSpy = jasmine.createSpyObj('AppointmentService', ['list']);
    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error', 'info', 'warn']);
    permissionSpy = jasmine.createSpyObj('PermissionService', [
      'hasPermission',
      'hasAnyPermission',
    ]);
    roleContextSpy = jasmine.createSpyObj(
      'RoleContextService',
      ['isSuperAdmin', 'hasAnyActiveRole', 'effectiveHospitalIdForRequest', 'scopeToHospital'],
      {
        activeHospitalId: 'h1',
        activeRole: null,
        activeRoles: [] as string[],
      },
    );
    // The scope the page's requests actually carry. On the real service this is
    // a computed that returns null for a super-admin in global view and the
    // active hospital otherwise; the page reads it instead of activeHospitalId,
    // which is the JWT primary and stays non-null even when the chip says "All".
    roleContextSpy.effectiveHospitalIdForRequest.and.returnValue('h1');
    roleContextSpy.hasAnyActiveRole.and.returnValue(false);
    bpaServiceSpy = jasmine.createSpyObj('BpaService', ['evaluate']);
    const cdsAckSpy = jasmine.createSpyObj<CdsAcknowledgementService>('CdsAcknowledgementService', [
      'record',
      'active',
    ]);
    cdsAckSpy.active.and.returnValue(of([]));
    storyboardServiceSpy = jasmine.createSpyObj('StoryboardService', ['getStoryboard']);
    const breakGlassSpy = jasmine.createSpyObj<BreakGlassService>('BreakGlassService', [
      'declare',
      'revoke',
      'findMyLiveSession',
      'listLiveForPatient',
      'listForHospital',
    ]);
    breakGlassSpy.findMyLiveSession.and.returnValue(of(null));
    const authSpy = jasmine.createSpyObj<AuthService>('AuthService', ['getRoles']);
    authSpy.getRoles.and.returnValue([]);
    const fluidSpy = jasmine.createSpyObj<FluidBalanceService>('FluidBalanceService', [
      'record',
      'getSummary',
    ]);
    fluidSpy.getSummary.and.returnValue(
      of({
        patientId: 'p1',
        windowFrom: '2026-08-21T08:00:00',
        windowTo: '2026-08-22T08:00:00',
        totalIntakeMl: 0,
        totalOutputMl: 0,
        balanceMl: 0,
        entries: [],
      }),
    );
    const microSpy = jasmine.createSpyObj<MicroService>('MicroService', ['listForPatient']);
    microSpy.listForPatient.and.returnValue(of([]));

    patientServiceSpy.getById.and.returnValue(of(mockPatient));
    vitalServiceSpy.getRecent.and.returnValue(of({ items: [], withheld: false }));
    vitalServiceSpy.getGrowthChart.and.returnValue(
      of({ patientId: 'p1', dateOfBirth: '1998-01-01', gender: 'MALE', points: [] }),
    );
    encounterServiceSpy.list.and.returnValue(of([] as any));
    encounterServiceSpy.listForPatient.and.returnValue(of({ items: [], withheld: false }));
    appointmentServiceSpy.list.and.returnValue(of([] as any));
    permissionSpy.hasPermission.and.returnValue(true);
    permissionSpy.hasAnyPermission.and.returnValue(true);
    roleContextSpy.isSuperAdmin.and.returnValue(false);
    bpaServiceSpy.evaluate.and.returnValue(of([]));
    storyboardServiceSpy.getStoryboard.and.returnValue(
      of({
        patient: { id: 'p1' },
        allergies: [],
        problems: [],
        activeEncounter: null,
        codeStatus: null,
        hasHighSeverityAllergy: false,
        hasChronicProblem: false,
      }),
    );

    await TestBed.configureTestingModule({
      imports: [PatientDetailComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { paramMap: { get: () => 'p1' } } },
        },
        { provide: PatientService, useValue: patientServiceSpy },
        { provide: VitalSignService, useValue: vitalServiceSpy },
        { provide: EncounterService, useValue: encounterServiceSpy },
        { provide: AppointmentService, useValue: appointmentServiceSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: PermissionService, useValue: permissionSpy },
        { provide: RoleContextService, useValue: roleContextSpy },
        // The hospital's write capabilities are open; these specs test the per-role rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: BpaService, useValue: bpaServiceSpy },
        { provide: CdsAcknowledgementService, useValue: cdsAckSpy },
        { provide: StoryboardService, useValue: storyboardServiceSpy },
        { provide: BreakGlassService, useValue: breakGlassSpy },
        { provide: AuthService, useValue: authSpy },
        { provide: FluidBalanceService, useValue: fluidSpy },
        { provide: MicroService, useValue: microSpy },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(PatientDetailComponent);
    component = fixture.componentInstance;
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('applies a super-admin record link hospital before requesting the patient', () => {
    const hospitalId = '11111111-1111-4111-8111-111111111111';
    const route = TestBed.inject(ActivatedRoute);
    Object.assign(route.snapshot, { queryParamMap: { get: () => hospitalId } });
    roleContextSpy.isSuperAdmin.and.returnValue(true);
    roleContextSpy.scopeToHospital.and.callFake(() =>
      roleContextSpy.effectiveHospitalIdForRequest.and.returnValue(hospitalId),
    );
    patientServiceSpy.getById.and.returnValue(of(mockPatient));
    component.ngOnInit();
    expect(roleContextSpy.scopeToHospital).toHaveBeenCalledOnceWith(hospitalId);
    expect(patientServiceSpy.getById).toHaveBeenCalledOnceWith('p1', hospitalId);
  });

  it('defaults a direct global-view record to its registering hospital and reloads it scoped', () => {
    const hospitalId = '11111111-1111-4111-8111-111111111111';
    roleContextSpy.isSuperAdmin.and.returnValue(true);
    roleContextSpy.effectiveHospitalIdForRequest.and.returnValue(null);
    roleContextSpy.scopeToHospital.and.callFake(() =>
      roleContextSpy.effectiveHospitalIdForRequest.and.returnValue(hospitalId),
    );
    patientServiceSpy.getById.and.returnValue(of({ ...mockPatient, hospitalId }));
    component.ngOnInit();
    expect(roleContextSpy.scopeToHospital).toHaveBeenCalledOnceWith(hospitalId);
    expect(patientServiceSpy.getById.calls.allArgs()).toEqual([
      ['p1', undefined],
      ['p1', hospitalId],
    ]);
  });

  it('does not overwrite a scope choice made while the patient request is pending', () => {
    const response = new Subject<any>();
    roleContextSpy.isSuperAdmin.and.returnValue(true);
    roleContextSpy.effectiveHospitalIdForRequest.and.returnValue(null);
    patientServiceSpy.getById.and.returnValue(response);
    component.ngOnInit();
    Object.defineProperty(roleContextSpy, 'scopeRevision', { value: 1, configurable: true });
    response.next({ ...mockPatient, hospitalId: '11111111-1111-4111-8111-111111111111' });
    expect(roleContextSpy.scopeToHospital).not.toHaveBeenCalled();
  });

  it('loads the requested vitals tab after a delayed default hospital is resolved', () => {
    const hospitalId = '11111111-1111-4111-8111-111111111111';
    const response = new Subject<any>();
    const route = TestBed.inject(ActivatedRoute);
    Object.assign(route.snapshot, {
      queryParamMap: { get: (key: string) => (key === 'tab' ? 'vitals' : null) },
    });
    roleContextSpy.isSuperAdmin.and.returnValue(true);
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    roleContextSpy.effectiveHospitalIdForRequest.and.returnValue(null);
    roleContextSpy.scopeToHospital.and.callFake(() =>
      roleContextSpy.effectiveHospitalIdForRequest.and.returnValue(hospitalId),
    );
    patientServiceSpy.getById.and.returnValues(response, of({ ...mockPatient, hospitalId }));
    component.ngOnInit();
    expect(vitalServiceSpy.getRecent).not.toHaveBeenCalled();
    response.next({ ...mockPatient, hospitalId });
    expect(vitalServiceSpy.getRecent).toHaveBeenCalledOnceWith('p1');
  });

  it('arrives at the recipient-verification card from /patient-notifications (focus + channel)', () => {
    const query: Record<string, string> = {
      tab: 'administration',
      focus: 'verify',
      channel: 'SMS',
    };
    const route = TestBed.inject(ActivatedRoute);
    Object.assign(route.snapshot, { queryParamMap: { get: (key: string) => query[key] ?? null } });
    component.ngOnInit();
    expect(component.activeTab()).toBe('administration');
    expect(component.verifyOnArrival()).toBeTrue();
    expect(component.verifyChannel()).toBe('SMS');

    // Leaving the tab drops the arrival, so coming back does not jump to the card again.
    component.setTab('overview');
    expect(component.verifyOnArrival()).toBeFalse();
    expect(component.verifyChannel()).toBeNull();
  });

  it('ignores an unknown verification channel and a plain administration link', () => {
    const query: Record<string, string> = {
      tab: 'administration',
      focus: 'verify',
      channel: 'FAX',
    };
    const route = TestBed.inject(ActivatedRoute);
    Object.assign(route.snapshot, { queryParamMap: { get: (key: string) => query[key] ?? null } });
    component.ngOnInit();
    expect(component.verifyOnArrival()).toBeTrue();
    expect(component.verifyChannel()).toBeNull();

    delete query['focus'];
    component.verifyOnArrival.set(false);
    component.ngOnInit();
    expect(component.verifyOnArrival()).toBeFalse();
  });

  it('keeps the selected hospital on the directory and nurse-station return links', () => {
    const hospitalId = '11111111-1111-4111-8111-111111111111';
    roleContextSpy.isSuperAdmin.and.returnValue(true);
    roleContextSpy.effectiveHospitalIdForRequest.and.returnValue(hospitalId);
    component.ngOnInit();
    expect(component.recordHospitalQuery()).toEqual({ hospitalId });
    expect(component.nurseStationQuery('vitals', 'vitals')).toEqual({
      record: 'vitals',
      patientId: 'p1',
      returnTo: `/patients/p1?tab=vitals&hospitalId=${hospitalId}`,
      hospitalId,
    });
  });

  it('waits for the default hospital before loading a direct encounters tab', () => {
    const hospitalId = '11111111-1111-4111-8111-111111111111';
    const response = new Subject<any>();
    const route = TestBed.inject(ActivatedRoute);
    Object.assign(route.snapshot, {
      queryParamMap: { get: (key: string) => (key === 'tab' ? 'encounters' : null) },
    });
    roleContextSpy.isSuperAdmin.and.returnValue(true);
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    roleContextSpy.effectiveHospitalIdForRequest.and.returnValue(null);
    roleContextSpy.scopeToHospital.and.callFake(() =>
      roleContextSpy.effectiveHospitalIdForRequest.and.returnValue(hospitalId),
    );
    patientServiceSpy.getById.and.returnValues(response, of({ ...mockPatient, hospitalId }));
    encounterServiceSpy.listForPatient.and.callFake(() => {
      expect(roleContextSpy.effectiveHospitalIdForRequest()).toBe(hospitalId);
      return of({ items: [], withheld: false } as any);
    });
    component.ngOnInit();
    expect(encounterServiceSpy.listForPatient).not.toHaveBeenCalled();
    response.next({ ...mockPatient, hospitalId });
    expect(encounterServiceSpy.listForPatient).toHaveBeenCalledOnceWith('p1');
  });

  it('QA D998: a chart that does not open here is explained on the page, not a toast and a bounce to the list', () => {
    patientServiceSpy.getById.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 404, statusText: 'Not Found' })),
    );
    const router = TestBed.inject(Router);
    spyOn(router, 'navigate');

    fixture.detectChanges();

    const el = fixture.nativeElement as HTMLElement;
    expect(component.unavailable()).toBeTrue();
    expect(el.querySelector('[data-testid="chart-unavailable"]')?.textContent).toContain(
      'REFERRALS.CHART_UNAVAILABLE',
    );
    expect(router.navigate).not.toHaveBeenCalled();
    expect(toastSpy.error).not.toHaveBeenCalled();
  });

  describe('QA r121 S-1: a chart that failed to load is not "register the patient at the front desk"', () => {
    const failures: [string, HttpErrorResponse][] = [
      [
        'a dropped connection',
        new HttpErrorResponse({ status: 0, error: new ProgressEvent('error') }),
      ],
      ['a 503', new HttpErrorResponse({ status: 503, statusText: 'Service Unavailable' })],
      ['a 500', new HttpErrorResponse({ status: 500, statusText: 'Server Error' })],
      ['a gateway timeout', new HttpErrorResponse({ status: 504, statusText: 'Gateway Timeout' })],
      [
        'a refusal that is not the restricted chart',
        new HttpErrorResponse({ status: 403, error: { code: 'hospital_scope_refused' } }),
      ],
    ];

    for (const [name, failure] of failures) {
      it(`${name} shows "could not load" with a retry, and no word on registering`, () => {
        patientServiceSpy.getById.and.returnValue(throwError(() => failure));

        fixture.detectChanges();

        const el = fixture.nativeElement as HTMLElement;
        expect(component.loadFailed()).toBeTrue();
        expect(component.unavailable()).toBeFalse();
        expect(el.querySelector('[data-testid="chart-unavailable"]')).toBeNull();
        expect(el.textContent).not.toContain('REFERRALS.CHART_UNAVAILABLE');
        expect(el.textContent).not.toContain('PATIENTS.CHART_UNAVAILABLE_TITLE');
        const state = el.querySelector('[data-testid="chart-load-failed"]');
        expect(state?.textContent).toContain('PATIENTS.CHART_LOAD_FAILED_TITLE');
        expect(state?.textContent).toContain('PATIENTS.CHART_LOAD_FAILED_BODY');
        expect(el.querySelector('[data-testid="chart-load-retry"]')).not.toBeNull();
      });
    }

    it('the retry button reads the chart again and opens it', () => {
      patientServiceSpy.getById.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 503 })),
      );
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      patientServiceSpy.getById.calls.reset();
      patientServiceSpy.getById.and.returnValue(of(mockPatient));

      (el.querySelector('[data-testid="chart-load-retry"]') as HTMLButtonElement).click();
      fixture.detectChanges();

      expect(patientServiceSpy.getById).toHaveBeenCalledTimes(1);
      expect(component.loadFailed()).toBeFalse();
      expect(component.patient()).toEqual(mockPatient);
      expect(el.querySelector('[data-testid="chart-load-failed"]')).toBeNull();
    });

    it('a reload that fails hides the chart read earlier, and the retry brings it back', () => {
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      const loaded = el.textContent ?? '';
      expect(loaded).toContain(mockPatient.lastName);
      patientServiceSpy.getById.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 503 })),
      );

      component.loadPatient('p1');
      fixture.detectChanges();

      expect(el.querySelector('[data-testid="chart-load-failed"]')).not.toBeNull();
      expect(el.textContent).not.toContain(mockPatient.lastName);
      patientServiceSpy.getById.and.returnValue(of(mockPatient));
      (el.querySelector('[data-testid="chart-load-retry"]') as HTMLButtonElement).click();
      fixture.detectChanges();
      expect(el.textContent).toContain(mockPatient.lastName);
    });

    it('review of #1857: loaded, then a failed refresh, then a retry answered 404: the earlier chart stays hidden', () => {
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      expect(el.textContent).toContain(mockPatient.lastName);
      patientServiceSpy.getById.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 503 })),
      );
      component.loadPatient('p1');
      fixture.detectChanges();
      patientServiceSpy.getById.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 404 })),
      );

      (el.querySelector('[data-testid="chart-load-retry"]') as HTMLButtonElement).click();
      fixture.detectChanges();

      expect(component.unavailable()).toBeTrue();
      expect(el.querySelector('[data-testid="chart-unavailable"]')).not.toBeNull();
      expect(el.querySelector('[data-testid="chart-load-failed"]')).toBeNull();
      expect(el.textContent).not.toContain(mockPatient.lastName);
    });

    it('review of #1857: a refusal that carries the server reason shows it, not "check the connection"', () => {
      patientServiceSpy.getById.and.returnValue(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 400,
              error: { message: 'Choisissez un hôpital pour ouvrir ce dossier.' },
            }),
        ),
      );

      fixture.detectChanges();

      const reason = (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="chart-load-failed-reason"]',
      );
      expect(reason?.textContent).toContain('Choisissez un hôpital pour ouvrir ce dossier.');
      expect(reason?.textContent).not.toContain('PATIENTS.CHART_LOAD_FAILED_BODY');
    });

    it('only the 404 is "not available at this hospital", with no retry state', () => {
      patientServiceSpy.getById.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 404, statusText: 'Not Found' })),
      );

      fixture.detectChanges();

      const el = fixture.nativeElement as HTMLElement;
      expect(component.unavailable()).toBeTrue();
      expect(component.loadFailed()).toBeFalse();
      expect(el.querySelector('[data-testid="chart-load-failed"]')).toBeNull();
    });
  });

  it('D61: the age reads in the active language, not a hard-coded "years"', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation(
      'fr',
      { PATIENTS: { AGE_YEARS: '{{count}} ans', AGE_YEAR: '{{count}} an' } },
      true,
    );
    translate.use('fr');
    const dob = new Date();
    dob.setFullYear(dob.getFullYear() - 41);
    dob.setDate(dob.getDate() - 1);

    expect(component.getAge(dob.toISOString().slice(0, 10))).toBe('41 ans');
  });

  it('QA r81 D4114: a newborn reads in days and a baby in months, never « 0 ans »', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation(
      'fr',
      {
        PATIENTS: {
          AGE_YEARS: '{{count}} ans',
          AGE_YEAR: '{{count}} an',
          AGE_DAY: '{{count}} jour',
          AGE_DAYS: '{{count}} jours',
          AGE_MONTH: '{{count}} mois',
          AGE_MONTHS: '{{count}} mois',
        },
      },
      true,
    );
    translate.use('fr');
    const now = new Date(2026, 10, 27, 12, 0);

    expect(component.getAge('2026-11-27', now)).toBe('0 jour');
    expect(component.getAge('2026-11-20', now)).toBe('7 jours');
    expect(component.getAge('2026-02-10', now)).toBe('9 mois');
    expect(component.getAge('2023-11-01', now)).toBe('3 ans');
  });

  /** Pin the caller's roles on the spy (a single role becomes the active role, as the real service does). */
  function holdRoles(roles: string[]): void {
    (
      Object.getOwnPropertyDescriptor(roleContextSpy, 'activeRoles')!.get as jasmine.Spy
    ).and.returnValue(roles);
    (
      Object.getOwnPropertyDescriptor(roleContextSpy, 'activeRole')!.get as jasmine.Spy
    ).and.returnValue(roles.length === 1 ? roles[0] : null);
    // QA D1524: the role-list gates read the same roles (was left false, which no gate before needed).
    roleContextSpy.hasAnyActiveRole.and.callFake((asked: string[]) =>
      asked.some((role) => roles.includes(role)),
    );
  }

  describe('Best-Practice Advisory panel (POST /cds-services is clinicians only)', () => {
    it('a receptionist opens the chart with no panel and no CDS request', () => {
      holdRoles(['ROLE_RECEPTIONIST']);
      fixture.detectChanges();

      expect(component.patient()).toEqual(mockPatient);
      expect(fixture.nativeElement.querySelector('app-bpa-panel')).toBeNull();
      expect(bpaServiceSpy.evaluate).not.toHaveBeenCalled();
    });

    it('a doctor gets the panel, which evaluates the patient', () => {
      holdRoles(['ROLE_DOCTOR']);
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('app-bpa-panel')).not.toBeNull();
      expect(bpaServiceSpy.evaluate).toHaveBeenCalledOnceWith('p1', undefined);
    });

    // QA D1516: what a death entered in error had closed is on a clinician's chart, beside the advisories.
    it("a doctor's chart carries the notice of what a voided death closed", () => {
      holdRoles(['ROLE_DOCTOR']);
      fixture.detectChanges();
      expect(
        fixture.nativeElement.querySelector('app-voided-death-closures-banner'),
      ).not.toBeNull();
    });

    it('reception gets no notice of what a voided death closed', () => {
      holdRoles(['ROLE_RECEPTIONIST']);
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('app-voided-death-closures-banner')).toBeNull();
    });

    // QA D1524: the pharmacist keeps the advisories, but GET .../voided-closures refuses the role,
    // so the notice is neither rendered nor asked for, and its 403 can never take the chart.
    it("the pharmacist's chart has the advisories and no voided-death notice", () => {
      holdRoles(['ROLE_PHARMACIST']);
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('app-bpa-panel')).not.toBeNull();
      expect(fixture.nativeElement.querySelector('app-voided-death-closures-banner')).toBeNull();
    });

    it('every side panel renders only for the roles its endpoint admits', () => {
      for (const role of ['ROLE_PHARMACIST', 'ROLE_RECEPTIONIST', 'ROLE_BILLING_SPECIALIST']) {
        expect(VOIDED_CLOSURES_VIEW_ROLES).withContext(role).not.toContain(role);
      }
      expect(STORYBOARD_VIEW_ROLES).not.toContain('ROLE_HOSPITAL_ADMIN');
      expect(VOIDED_CLOSURES_VIEW_ROLES).toContain('ROLE_HOSPITAL_ADMIN');
      holdRoles(['ROLE_HOSPITAL_ADMIN']);
      fixture.detectChanges();
      const page = fixture.nativeElement as HTMLElement;
      expect(page.querySelector('app-storyboard-banner')).toBeNull();
      expect(page.querySelector('app-voided-death-closures-banner')).not.toBeNull();
    });

    it('a multi-role user pinned to reception gets no panel', () => {
      (
        Object.getOwnPropertyDescriptor(roleContextSpy, 'activeRoles')!.get as jasmine.Spy
      ).and.returnValue(['ROLE_RECEPTIONIST', 'ROLE_NURSE']);
      (
        Object.getOwnPropertyDescriptor(roleContextSpy, 'activeRole')!.get as jasmine.Spy
      ).and.returnValue('ROLE_RECEPTIONIST');
      fixture.detectChanges();

      expect(fixture.nativeElement.querySelector('app-bpa-panel')).toBeNull();
      expect(bpaServiceSpy.evaluate).not.toHaveBeenCalled();
    });
  });

  it('groups navigation without fetching clinical lists on overview', () => {
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelectorAll('.section-tab').length).toBe(5);
    expect(vitalServiceSpy.getRecent).not.toHaveBeenCalled();
    expect(encounterServiceSpy.list).not.toHaveBeenCalled();
    expect(appointmentServiceSpy.list).not.toHaveBeenCalled();

    fixture.nativeElement.querySelector('[data-testid="clinical-section-button"]').click();
    fixture.detectChanges();
    expect(component.activeTab()).toBe('medical');
    expect(fixture.nativeElement.querySelector('[data-testid="vitals-tab-button"]')).toBeTruthy();
  });

  it('keeps restriction controls in Administration and out of the summary', () => {
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="restriction-card"]')).toBeNull();
    component.setSection('administration');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="restriction-card"]')).toBeTruthy();
    // QA D1124: the button stays pressable; the guard says why it refuses.
    const apply = fixture.nativeElement.querySelector('[data-testid="apply-restriction"]');
    expect(apply.disabled).toBeFalse();
  });

  it('QA D1245 / D1272: an empty restriction reason is refused on the field, and nothing is sent', () => {
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    const send = jasmine.createSpy('setChartRestriction');
    (patientServiceSpy as unknown as Record<string, unknown>)['setChartRestriction'] = send;
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    component.setSection('administration');
    fixture.detectChanges();

    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="apply-restriction"]',
      sent: send,
    });

    expect(marked).toEqual(['restriction-reason']);
    (fixture.nativeElement as HTMLElement).remove();
  });

  it('marks the reason with the reason a 400 gives for it', () => {
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    (patientServiceSpy as unknown as Record<string, unknown>)['setChartRestriction'] = jasmine
      .createSpy('setChartRestriction')
      .and.returnValue(
        throwError(() => fieldErrorsResponse({ reason: 'Le motif est trop court.' })),
      );
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    component.setSection('administration');
    fixture.detectChanges();
    component.restrictionReason.set('Motif documenté');
    fixture.detectChanges();
    component.setChartRestriction(true);
    fixture.detectChanges();

    expectFieldsMarked(fixture, { 'restriction-reason': 'Le motif est trop court.' });
    (fixture.nativeElement as HTMLElement).remove();
  });

  it('r96: without the patient-record capability the record is read; no edit, photo or restriction', () => {
    // Every per-role rule says yes: only the hospital's answer withholds the writes.
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    const send = jasmine.createSpy('setChartRestriction');
    (patientServiceSpy as unknown as Record<string, unknown>)['setChartRestriction'] = send;
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(component.canEditDemographics()).toBeFalse();
    expect(component.canEditPhoto()).toBeFalse();
    expect(component.canChangeRestriction()).toBeFalse();
    // The administrator still reads that a restriction exists.
    expect(component.canManageRestriction()).toBeTrue();
    expect(el.querySelector('[data-testid="edit-demographics"]')).toBeNull();
    expect(el.querySelector('[data-testid="edit-medical-history"]')).toBeNull();
    expect(el.querySelector('.bg-banner')).toBeNull();

    component.setSection('administration');
    fixture.detectChanges();
    expect(el.querySelector('[data-testid="restriction-card"]')).toBeNull();
    component.openDemographicsEdit();
    expect(component.editingDemographics()).toBeFalse();
    component.restrictionReason.set('Motif suffisant');
    component.setChartRestriction(true);
    expect(send).not.toHaveBeenCalled();
  });

  it('on a record held by another organisation, the restriction is neither applied nor lifted here', () => {
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    const send = jasmine.createSpy('setChartRestriction');
    (patientServiceSpy as unknown as Record<string, unknown>)['setChartRestriction'] = send;
    fixture.detectChanges();
    component.patient.set({ ...mockPatient, demographicsEditable: false });
    expect(component.canChangeRestriction()).toBeFalse();
    component.setSection('administration');
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="restriction-card"]'),
    ).toBeNull();
    component.restrictionReason.set('Motif suffisant');
    component.setChartRestriction(true);
    expect(send).not.toHaveBeenCalled();

    component.patient.set({ ...mockPatient, demographicsEditable: true });
    expect(component.canChangeRestriction()).toBeTrue();
  });

  it('on a record held by another organisation, the photo is not changed here', () => {
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    fixture.detectChanges();
    component.patient.set({ ...mockPatient, demographicsEditable: false });
    expect(component.canEditPhoto()).toBeFalse();
    component.patient.set({ ...mockPatient, demographicsEditable: true });
    expect(component.canEditPhoto()).toBeTrue();
  });

  it('r96: with the patient-record capability the edit opens', () => {
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    fixture.detectChanges();
    expect(component.canEditDemographics()).toBeTrue();
    expect(component.canEditPhoto()).toBeTrue();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="edit-demographics"]'),
    ).not.toBeNull();
    component.openDemographicsEdit();
    expect(component.editingDemographics()).toBeTrue();
  });

  it('keeps restriction controls hidden for a non-manager in summary and Administration', () => {
    fixture.detectChanges();
    expect(component.canManageRestriction()).toBeFalse();
    const privacy = fixture.nativeElement.querySelector('.privacy-card');
    expect(privacy).toBeTruthy();
    expect(privacy.querySelector('button')).toBeNull();

    component.setSection('administration');
    fixture.detectChanges();
    expect(component.activeTab()).toBe('administration');
    expect(fixture.nativeElement.querySelector('[data-testid="restriction-card"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="apply-restriction"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="lift-restriction"]')).toBeNull();
  });

  it('does not expose restricted clinical subtabs through grouped navigation', () => {
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="care-section-button"]')).toBeNull();
    component.setSection('clinical');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="vitals-tab-button"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="micro-tab-button"]')).toBeNull();
    component.setSection('care');
    expect(component.activeTab()).toBe('medical');
    component.setTab('appointments');
    expect(appointmentServiceSpy.list).not.toHaveBeenCalled();
  });

  it('displays guardian details and treats missing contact information as undocumented', () => {
    patientServiceSpy.getById.and.returnValue(
      of({
        ...mockPatient,
        emergencyContactName: 'Cdx Guardian',
        emergencyContactRelationship: 'Parent',
        emergencyContactPhone: '+22600000000',
      }),
    );
    fixture.detectChanges();
    const contact = fixture.nativeElement.querySelector('.contact-card');
    expect(contact.textContent).toContain('Cdx Guardian');
    expect(contact.querySelector('a').getAttribute('href')).toBe('tel:+22600000000');
    component.patient.set({ ...mockPatient });
    fixture.detectChanges();
    // QA D926: no guardian at all reads as one "none recorded" line, not three blanks.
    expect(contact.textContent).toContain('PATIENTS.EC_NONE');
    expect(contact.querySelector('a')).toBeNull();
    component.patient.set({ ...mockPatient, emergencyContactName: 'Cdx Guardian' });
    fixture.detectChanges();
    expect(contact.textContent).toContain('PATIENTS.NOT_DOCUMENTED');
    expect(contact.querySelector('a')).toBeNull();
  });

  it('explains narrowed records without hiding the documented global history summary', () => {
    patientServiceSpy.getById.and.returnValue(
      of({
        ...mockPatient,
        recordsWithheld: true,
        allergiesWithheld: true,
        allergies: '',
        medicalHistorySummary: 'Documented history',
      }),
    );
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="overview-records-withheld"]').textContent,
    ).toContain('CHART.LIST_WITHHELD');
    expect(fixture.nativeElement.querySelector('.essentials-card').textContent).toContain(
      'Documented history',
    );
    component.setTab('medical');
    fixture.detectChanges();
    const medical = fixture.nativeElement.querySelector('.info-grid');
    expect(medical.textContent).toContain('CHART.ALLERGIES_WITHHELD');
    expect(medical.textContent).not.toContain('PATIENTS.NOT_DOCUMENTED');
  });

  it('should load patient on init', () => {
    fixture.detectChanges();
    expect(patientServiceSpy.getById).toHaveBeenCalledWith('p1', 'h1');
    expect(component.patient()).toEqual(mockPatient);
  });

  it('hides previously loaded identity when a reload reports a restricted chart', () => {
    fixture.detectChanges();
    patientServiceSpy.getById.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 403,
            error: { code: 'CHART_RESTRICTED' },
          }),
      ),
    );
    component.loadPatient('p1');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="restricted-chart"]')).toBeTruthy();
    expect(fixture.nativeElement.querySelector('.detail-header')).toBeNull();
    expect(fixture.nativeElement.querySelector('.patient-navigation')).toBeNull();
  });

  it('should switch to vitals tab and load vitals', () => {
    // The vitals gate is now the controller's READ role list, not the
    // 'Update Vital Signs' write permission it used to check.
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    fixture.detectChanges();
    component.setTab('vitals');
    expect(component.activeTab()).toBe('vitals');
    expect(vitalServiceSpy.getRecent).toHaveBeenCalledWith('p1');
  });

  it('QA D504: says the vitals and encounters lists are incomplete when the opt-out withholds rows', () => {
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    vitalServiceSpy.getRecent.and.returnValue(of({ items: [], withheld: true }));
    encounterServiceSpy.listForPatient.and.returnValue(of({ items: [], withheld: true }));
    fixture.detectChanges();

    component.setTab('vitals');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="vitals-withheld"]')).not.toBeNull();

    component.setTab('encounters');
    fixture.detectChanges();
    expect(encounterServiceSpy.listForPatient).toHaveBeenCalledWith('p1');
    expect(
      fixture.nativeElement.querySelector('[data-testid="encounters-withheld"]'),
    ).not.toBeNull();
  });

  it('QA D927: the chart shows the nursing care notes to the roles that may read them', () => {
    roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) => roles.includes('ROLE_NURSE'));
    // QA r96: the panel sits under consultations that exist.
    encounterServiceSpy.listForPatient.and.returnValue(
      of({ items: [{ id: 'e1', encounterDate: '2026-12-01T09:00:00' } as any], withheld: false }),
    );
    fixture.detectChanges();
    component.setTab('encounters');
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="nursing-notes-panel"]'),
    ).not.toBeNull();
  });

  it('QA D927: a radiologist (encounters yes, GET /nurse/notes no) gets no nursing notes panel', () => {
    roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
      roles.includes('ROLE_RADIOLOGIST'),
    );
    encounterServiceSpy.listForPatient.and.returnValue(
      of({ items: [{ id: 'e1', encounterDate: '2026-12-01T09:00:00' } as any], withheld: false }),
    );
    fixture.detectChanges();
    component.setTab('encounters');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="nursing-notes-panel"]')).toBeNull();
  });

  it('QA D504: a complete vitals or encounters list shows no withheld note', () => {
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    fixture.detectChanges();
    component.setTab('vitals');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="vitals-withheld"]')).toBeNull();
    component.setTab('encounters');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="encounters-withheld"]')).toBeNull();
  });

  it('does not read vitals without a hospital scope, and says why', () => {
    // A super-admin in global view: the staff vitals read now refuses an
    // unscoped request instead of answering across every tenant.
    roleContextSpy.hasAnyActiveRole.and.returnValue(true);
    roleContextSpy.effectiveHospitalIdForRequest.and.returnValue(null);
    fixture.detectChanges();

    component.setTab('vitals');
    fixture.detectChanges();

    expect(vitalServiceSpy.getRecent).not.toHaveBeenCalled();
    const hint = fixture.nativeElement.querySelector('[data-testid="vitals-no-hospital"]');
    expect(hint).not.toBeNull();
  });

  // ── Read tabs must not be gated on write permissions (audit D5/D6/D7) ──

  it('shows vitals to a read-only role the backend admits', () => {
    // canViewVitals used to check hasPermission('Update Vital Signs') — a
    // WRITE permission — so every read-only role lost the tab even though the
    // read endpoints admit them. The gate is now the controller's read list.
    roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
      roles.includes('ROLE_ANESTHESIOLOGIST'),
    );
    permissionSpy.hasPermission.and.returnValue(false);
    fixture.detectChanges();

    expect(component.canViewVitals()).toBeTrue();
  });

  it('gives Chart Review its own, broader gate than Encounters', () => {
    // ChartReviewController admits the lab and pharmacy roles; EncounterController
    // does not. Sharing one flag hid that difference and, for a radiologist,
    // hid the very surface D5/D6 route them to for labs and imaging.
    roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
      roles.includes('ROLE_LAB_SCIENTIST'),
    );
    fixture.detectChanges();

    expect(component.canViewChartReview()).toBeTrue();
    expect(component.canViewEncounters()).toBeFalse();
  });

  it('gates the Appointments tab on the per-patient appointment read roles', () => {
    // E9 #69: the pharmacist reaches the chart now but AppointmentController's
    // per-patient read does not admit them (nor the lab roles); the tab used
    // to be unconditional and clicked into a 403 card.
    roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
      roles.includes('ROLE_PHARMACIST'),
    );
    expect(component.canViewAppointments()).toBeFalse();
    expect(component.canViewChartReview()).toBeTrue();

    roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
      roles.includes('ROLE_RECEPTIONIST'),
    );
    expect(component.canViewAppointments()).toBeTrue();
  });

  it('shows a recorded postcode but hides the empty optional row in every country', () => {
    fixture.detectChanges();
    component.activeTab.set('overview');
    for (const country of ['BF', 'FR']) {
      component.patient.set({ ...mockPatient, country, zipCode: '75001' });
      fixture.detectChanges();
      expect(
        fixture.nativeElement.querySelector('[data-testid="recorded-postcode"]')?.textContent,
      ).toContain('75001');
      component.patient.set({ ...mockPatient, country, zipCode: ' ' });
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('[data-testid="recorded-postcode"]')).toBeNull();
    }
  });

  it('explains appointment-only scope to the front desk without reading clinical encounters', () => {
    roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
      roles.includes('ROLE_RECEPTIONIST'),
    );
    fixture.detectChanges();
    component.setTab('appointments');
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="appointment-history-scope"]')?.textContent,
    ).toContain('PATIENTS.APPOINTMENT_HISTORY_SCOPE');
    expect(encounterServiceSpy.listForPatient).not.toHaveBeenCalled();
  });

  it('r94: the empty medical-details card explains the existing front-desk restriction', () => {
    roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
      roles.includes('ROLE_RECEPTIONIST'),
    );
    fixture.detectChanges();
    component.activeTab.set('medical');
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="medical-details-withheld"]')?.textContent).toContain(
      'PATIENTS.CLINICAL_DETAILS_WITHHELD',
    );
    expect(host.querySelector('[data-testid="details-blood-group"]')).toBeNull();
  });

  it('RCPT-CLIN: the front desk has no chart review and no clinical summary, and the storyboard is not asked for', () => {
    roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
      roles.includes('ROLE_RECEPTIONIST'),
    );
    expect(component.canViewChartReview()).toBeFalse();
    expect(component.isFrontDeskOnly()).toBeTrue();
    expect(CHART_REVIEW_VIEW_ROLES).not.toContain('ROLE_RECEPTIONIST');
    fixture.detectChanges();
    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelector('app-storyboard-banner')).toBeNull();
    // The redesigned summary's clinical essentials (blood type, history) are clinical too.
    expect(page.querySelector('.essentials-card')).toBeNull();
    expect(page.querySelector('[data-testid="guardian-card"]')).not.toBeNull();

    // A second clinical or administrative role lifts it, as on the server.
    for (const role of ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_HOSPITAL_ADMIN']) {
      roleContextSpy.hasAnyActiveRole.and.callFake(
        (roles: string[]) => roles.includes('ROLE_RECEPTIONIST') || roles.includes(role),
      );
      expect(component.isFrontDeskOnly()).withContext(role).toBeFalse();
    }
  });

  it('hides the Documents tab from the pharmacy, and gives the front desk the insurance-only view (QA D112, D1599)', () => {
    roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
      roles.includes('ROLE_PHARMACIST'),
    );
    expect(component.canViewDocuments()).toBeFalse();
    for (const role of ['ROLE_RECEPTIONIST']) {
      roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) => roles.includes(role));
      expect(component.canViewDocuments()).withContext(role).toBeTrue();
      expect(component.documentsInsuranceOnly()).withContext(role).toBeTrue();
    }
    roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
      roles.includes('ROLE_DOCTOR'),
    );
    expect(component.canViewDocuments()).toBeTrue();
    expect(component.documentsInsuranceOnly()).toBeFalse();
  });

  it('routes consulting clinicians to Chart Review for labs and imaging', () => {
    // The D5/D6 resolution: they read results and imaging from the patient's
    // record, not from /lab and /imaging, which are order-entry workbenches.
    for (const role of ['ROLE_RADIOLOGIST', 'ROLE_ANESTHESIOLOGIST', 'ROLE_PHYSIOTHERAPIST']) {
      roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) => roles.includes(role));
      expect(component.canViewChartReview())
        .withContext(`${role} must reach Chart Review`)
        .toBeTrue();
    }
  });

  it('keeps Chart and Chart Review as two distinct tabs', () => {
    // Both the Chart Review button and its panel were bound to the 'chart'
    // key, so selecting either lit BOTH tabs and stacked BOTH panels — which
    // read as one duplicated tab. They are different views: Chart is the
    // structured summary (allergies, problems, chart updates), Chart Review is
    // the longitudinal record (encounters, notes, results, meds, imaging).
    fixture.detectChanges();

    component.setTab('chart');
    expect(component.activeTab()).toBe('chart');

    component.setTab('chart-review');
    expect(component.activeTab()).toBe('chart-review');
    expect(component.activeTab()).not.toBe('chart');
  });

  describe('Vitals tab — no-metrics placeholder', () => {
    // canViewVitals mirrors PatientVitalSignController's read list now, so the
    // tab needs a role rather than the old write permission.
    beforeEach(() => roleContextSpy.hasAnyActiveRole.and.returnValue(true));

    // These fixtures use the BACKEND DTO field names. The old spec mocked a
    // portal-invented shape (heartRate/temperature/height/painLevel) that the
    // wire never carried, which kept the tests green while the tab rendered
    // nothing in production.
    const emptyVital: VitalSignResponse = {
      id: 'v0',
      patientId: 'p1',
      registrationId: null,
      hospitalId: 'h1',
      hospitalName: null,
      recordedByStaffId: 's1',
      recordedByAssignmentId: null,
      recordedByName: 'Nurse A',
      source: 'NURSE_STATION',
      temperatureCelsius: null,
      heartRateBpm: null,
      respiratoryRateBpm: null,
      systolicBpMmHg: null,
      diastolicBpMmHg: null,
      spo2Percent: null,
      bloodGlucoseMgDl: null,
      weightKg: null,
      heightCm: null,
      headCircumferenceCm: null,
      bodyPosition: null,
      notes: null,
      clinicallySignificant: false,
      onOxygen: null,
      consciousnessLevel: null,
      newsScore: null,
      newsRiskBand: null,
      newsComplete: null,
      newsMissing: null,
      recordedAt: '2026-04-15T00:42:15',
      createdAt: '2026-04-15T00:42:15',
      updatedAt: null,
    };

    const vitalWithOnlyNotes: VitalSignResponse = {
      ...emptyVital,
      id: 'v1',
      notes: 'twisted',
    };

    const vitalWithMetrics: VitalSignResponse = {
      ...emptyVital,
      id: 'v2',
      heartRateBpm: 72,
      systolicBpMmHg: 120,
      diastolicBpMmHg: 80,
      temperatureCelsius: 36.5,
      respiratoryRateBpm: 16,
      spo2Percent: 98,
      weightKg: 70,
      heightCm: 175,
      headCircumferenceCm: null,
      notes: 'Normal vitals',
      recordedAt: '2026-04-15T01:00:00',
      createdAt: '2026-04-15T01:00:00',
    };

    it('shows the recording hospital on the vitals card', () => {
      vitalServiceSpy.getRecent.and.returnValue(
        of({ items: [{ ...vitalWithMetrics, hospitalName: 'Site B' }], withheld: false }),
      );
      fixture.detectChanges();
      component.setTab('vitals');
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('.vital-card strong')?.textContent).toBe('Site B');
    });

    it('policy 2026-11-20: shows the maternal score, marked provisional, in place of « NEWS2 non validé »', () => {
      const maternal: VitalSignResponse = {
        ...vitalWithMetrics,
        id: 'v-mews',
        newsNotValidated: 'OBSTETRIC',
        mewsScore: 4,
        mewsTier: 'HIGH',
        mewsComplete: false,
        mewsMissing: ['SPO2'],
        mewsConcerns: ['VAGINAL_BLEEDING'],
        mewsAlerts: ['SEVERE_HYPERTENSION', 'SHOCK'],
        mewsReviewWithinMinutes: 0,
      };
      // A set with nothing to score (a weight alone) has no maternal score: the older text stays.
      const weightOnly: VitalSignResponse = {
        ...emptyVital,
        id: 'v-weight',
        weightKg: 61,
        newsNotValidated: 'OBSTETRIC',
      };
      vitalServiceSpy.getRecent.and.returnValue(
        of({ items: [maternal, weightOnly], withheld: false }),
      );
      fixture.detectChanges();
      component.setTab('vitals');
      fixture.detectChanges();

      const cards = fixture.nativeElement.querySelectorAll('.vital-card');
      const chip: HTMLElement = cards[0].querySelector('[data-testid="mews-chip"]');
      expect(chip).toBeTruthy();
      expect(chip.classList).toContain('news-high');
      expect(chip.textContent).toContain('MEWS');
      expect(chip.querySelector('.news-value')?.textContent?.trim()).toBe('4');
      expect(chip.textContent).toContain('PATIENTS.MEWS_TIER_HIGH');
      expect(chip.textContent).toContain('PATIENTS.MEWS_REVIEW_IMMEDIATE');
      expect(chip.textContent).toContain('PATIENTS.MEWS_ALERT_SEVERE_HYPERTENSION');
      expect(chip.textContent).toContain('PATIENTS.MEWS_ALERT_SHOCK');
      expect(chip.textContent).toContain('PATIENTS.MEWS_CONCERNS');
      expect(chip.textContent).toContain('PATIENTS.MEWS_INCOMPLETE');
      expect(chip.querySelector('[data-testid="mews-provisional"]')?.textContent).toContain(
        'PATIENTS.MEWS_PROVISIONAL',
      );
      // Never a NEWS2 chip beside it, neither a score nor the « non validé » text.
      expect(cards[0].querySelector('[data-testid="news-not-validated"]')).toBeNull();
      expect(cards[0].querySelectorAll('.news-chip').length).toBe(1);
      // The chip wraps inside a narrow card (a 390 px phone) instead of pushing it wider.
      const card = cards[0] as HTMLElement;
      card.style.width = '280px';
      card.style.boxSizing = 'border-box';
      expect(chip.getBoundingClientRect().width)
        .withContext('the maternal chip fits a narrow card')
        .toBeLessThanOrEqual(card.getBoundingClientRect().width + 1);

      expect(cards[1].querySelector('[data-testid="mews-chip"]')).toBeNull();
      expect(cards[1].querySelector('[data-testid="news-not-validated"]')).toBeTruthy();
    });

    it('should show no-metrics placeholder when vital has only notes', () => {
      vitalServiceSpy.getRecent.and.returnValue(
        of({ items: [vitalWithOnlyNotes], withheld: false }),
      );
      fixture.detectChanges();
      component.setTab('vitals');
      fixture.detectChanges();

      const card = fixture.nativeElement.querySelector('.vital-card');
      expect(card).toBeTruthy();

      const noMetrics = card.querySelector('.no-metrics');
      expect(noMetrics).toBeTruthy();

      // Notes should still be displayed
      const notes = card.querySelector('.vital-notes:not(.no-metrics)');
      expect(notes).toBeTruthy();
      expect(notes.textContent).toContain('twisted');
    });

    it('should NOT show no-metrics placeholder when vital has numeric metrics', () => {
      vitalServiceSpy.getRecent.and.returnValue(of({ items: [vitalWithMetrics], withheld: false }));
      fixture.detectChanges();
      component.setTab('vitals');
      fixture.detectChanges();

      const card = fixture.nativeElement.querySelector('.vital-card');
      expect(card).toBeTruthy();

      const noMetrics = card.querySelector('.no-metrics');
      expect(noMetrics).toBeNull();

      // Metrics should exist
      const metrics = card.querySelectorAll('.vital-metric');
      expect(metrics.length).toBeGreaterThan(0);
    });

    // QA D1166 (round 21): the chart showed SpO2 "97%" in French and Spanish.
    for (const [lang, expected] of [
      ['fr', '98 %'],
      ['es', '98 %'],
      ['en', '98%'],
    ]) {
      it(`shows SpO2 with the ${lang} percent spacing ("${expected}")`, () => {
        const saved = localStorage.getItem('lang');
        localStorage.setItem('lang', lang);
        resetStoredLangForTests();
        try {
          vitalServiceSpy.getRecent.and.returnValue(
            of({ items: [vitalWithMetrics], withheld: false }),
          );
          fixture.detectChanges();
          component.setTab('vitals');
          fixture.detectChanges();
          const strongs = Array.from(
            (fixture.nativeElement as HTMLElement).querySelectorAll('.vital-metric strong'),
          ).map((s) => s.textContent!.replace(/\s+/g, ' ').trim());
          expect(strongs).toContain(expected);
        } finally {
          if (saved === null) localStorage.removeItem('lang');
          else localStorage.setItem('lang', saved);
          resetStoredLangForTests();
        }
      });
    }

    it('should show empty state when no vitals exist', () => {
      vitalServiceSpy.getRecent.and.returnValue(of({ items: [], withheld: false }));
      fixture.detectChanges();
      component.setTab('vitals');
      fixture.detectChanges();

      const empty = fixture.nativeElement.querySelector('.empty-state');
      expect(empty).toBeTruthy();
    });
  });

  describe('Growth tab', () => {
    const clinicalRoles = ['ROLE_NURSE'];

    function grantClinicalRole(): void {
      roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
        roles.some((r) => clinicalRoles.includes(r)),
      );
    }

    it('hides the tab for an adult patient even with a clinical role', () => {
      grantClinicalRole();
      fixture.detectChanges(); // mockPatient is born 1998 — an adult

      expect(component.showGrowthTab()).toBeFalse();
      const btn = fixture.nativeElement.querySelector('[data-testid="growth-tab-button"]');
      expect(btn).toBeNull();
    });

    it('shows the tab for a pediatric patient and renders the chart component', () => {
      grantClinicalRole();
      const child = { ...mockPatient, dateOfBirth: '2024-06-01' };
      patientServiceSpy.getById.and.returnValue(of(child));
      fixture.detectChanges();

      expect(component.showGrowthTab()).toBeTrue();
      component.setSection('clinical');
      fixture.detectChanges();
      const btn = fixture.nativeElement.querySelector('[data-testid="growth-tab-button"]');
      expect(btn).toBeTruthy();

      component.setTab('growth');
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('app-growth-chart-tab')).toBeTruthy();
      expect(vitalServiceSpy.getGrowthChart).toHaveBeenCalledWith('p1');
    });

    it('stays hidden for a pediatric patient without a backend-authorized role', () => {
      // canViewGrowth mirrors GrowthChartController's @PreAuthorize list, not
      // the 'Update Vital Signs' write permission the vitals tab uses.
      roleContextSpy.hasAnyActiveRole.and.returnValue(false);
      const child = { ...mockPatient, dateOfBirth: '2024-06-01' };
      patientServiceSpy.getById.and.returnValue(of(child));
      fixture.detectChanges();

      expect(component.showGrowthTab()).toBeFalse();
    });
  });

  describe('Fluid balance tab', () => {
    it('shows for clinical roles at any patient age and renders the tab component', () => {
      roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
        roles.includes('ROLE_NURSE'),
      );
      fixture.detectChanges(); // mockPatient is an adult — no age gate here
      component.setSection('clinical');
      fixture.detectChanges();

      const btn = fixture.nativeElement.querySelector('[data-testid="fluid-balance-tab-button"]');
      expect(btn).toBeTruthy();

      component.setTab('fluid-balance');
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('app-fluid-balance-tab')).toBeTruthy();
    });

    it('is hidden without a backend-authorized role', () => {
      roleContextSpy.hasAnyActiveRole.and.returnValue(false);
      fixture.detectChanges();

      expect(component.canViewFluidBalance()).toBeFalse();
      expect(
        fixture.nativeElement.querySelector('[data-testid="fluid-balance-tab-button"]'),
      ).toBeNull();
    });
  });

  describe('Microbiology tab', () => {
    it('shows for lab roles and renders the tab component', () => {
      // canViewMicro mirrors PatientMicroCultureController's @PreAuthorize —
      // lab roles read cultures even though they hold no clinical role.
      roleContextSpy.hasAnyActiveRole.and.callFake((roles: string[]) =>
        roles.includes('ROLE_LAB_SCIENTIST'),
      );
      fixture.detectChanges();

      component.setSection('clinical');
      fixture.detectChanges();
      const btn = fixture.nativeElement.querySelector('[data-testid="micro-tab-button"]');
      expect(btn).toBeTruthy();

      component.setTab('micro');
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('app-micro-tab')).toBeTruthy();
    });

    it('is hidden without a backend-authorized role', () => {
      roleContextSpy.hasAnyActiveRole.and.returnValue(false);
      fixture.detectChanges();

      expect(component.canViewMicro()).toBeFalse();
      expect(fixture.nativeElement.querySelector('[data-testid="micro-tab-button"]')).toBeNull();
    });
  });

  describe('address history (Tier 2 #38)', () => {
    it('lazily loads and renders the superseded addresses', () => {
      patientServiceSpy.addressHistory.and.returnValue(
        of([
          {
            id: 'h1',
            address: 'Ancien quartier, Ouahigouya',
            city: 'Ouahigouya',
            replacedAt: '2026-08-01T10:00:00',
          },
        ]),
      );

      component.loadAddressHistory();

      expect(patientServiceSpy.addressHistory).toHaveBeenCalled();
      expect(component.addressHistoryLoaded()).toBeTrue();
      expect(component.addressHistory().length).toBe(1);
    });

    it('an empty history marks loaded so the empty state renders (not the button again)', () => {
      patientServiceSpy.addressHistory.and.returnValue(of([]));

      component.loadAddressHistory();

      expect(component.addressHistoryLoaded()).toBeTrue();
      expect(component.addressHistory().length).toBe(0);
    });

    it('a load failure keeps the button (retry possible) and reports the error', () => {
      patientServiceSpy.addressHistory.and.returnValue(throwError(() => new Error('boom')));

      component.loadAddressHistory();

      expect(component.addressHistoryLoaded()).toBeFalse();
      expect(toastSpy.error).toHaveBeenCalled();
    });
  });

  describe('record download failure reporting', () => {
    // The request is responseType: 'blob', so an error body arrives as a Blob
    // and err.error.message is always undefined. Before this, every cause —
    // wrong hospital scope, expired session, backend down — produced the same
    // "could not be downloaded" toast.
    // Blob.text() is a real async read, so a single macrotask tick is not
    // enough and a fixed delay would be flaky. Spin until the toast fires.
    const settle = async () => {
      for (let i = 0; i < 50 && !toastSpy.error.calls.any(); i++) {
        await new Promise((res) => setTimeout(res, 0));
      }
    };

    const errorOf = (status: number, body: unknown) =>
      new HttpErrorResponse({
        status,
        error: new Blob([typeof body === 'string' ? body : JSON.stringify(body)], {
          type: 'application/json',
        }),
      });

    it("shows the server's own wording, which names the remedy", async () => {
      patientServiceSpy.downloadRecordPdf.and.returnValue(
        throwError(() =>
          errorOf(404, {
            message: 'Patient/p1 is not registered at your active hospital.',
          }),
        ),
      );

      component.downloadRecord();
      await settle();

      expect(toastSpy.error).toHaveBeenCalledWith(
        'Patient/p1 is not registered at your active hospital.',
      );
      expect(component.recordDownloadLoading()).toBeFalse();
    });

    it('falls back to the wrong-hospital key when the 404 body is unparseable', async () => {
      patientServiceSpy.downloadRecordPdf.and.returnValue(
        throwError(() => errorOf(404, '<html>gateway</html>')),
      );

      component.downloadRecord();
      await settle();

      expect(toastSpy.error).toHaveBeenCalledWith('PATIENTS.DOWNLOAD_RECORD_WRONG_HOSPITAL');
    });

    it('keeps the generic message for a non-404, so a 500 is not blamed on scope', async () => {
      patientServiceSpy.downloadRecordPdf.and.returnValue(
        throwError(() => errorOf(500, 'not json')),
      );

      component.downloadRecord();
      await settle();

      expect(toastSpy.error).toHaveBeenCalledWith('PATIENTS.DOWNLOAD_RECORD_FAILED');
    });

    it('handles an error with no Blob body at all (network failure)', async () => {
      patientServiceSpy.downloadRecordPdf.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 0, error: new ProgressEvent('error') })),
      );

      component.downloadRecord();
      await settle();

      expect(toastSpy.error).toHaveBeenCalledWith('PATIENTS.DOWNLOAD_RECORD_FAILED');
      expect(component.recordDownloadLoading()).toBeFalse();
    });

    it('clears the loading flag so the button is not stuck after a failure', async () => {
      patientServiceSpy.downloadRecordPdf.and.returnValue(
        throwError(() => errorOf(404, { message: 'nope' })),
      );

      component.downloadRecord();
      await settle();

      expect(component.recordDownloadLoading()).toBeFalse();
    });
  });
});
