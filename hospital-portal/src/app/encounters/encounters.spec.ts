import { SensitivityTag } from '../shared/sensitivity/sensitivity-category';
import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { Subject, of, throwError } from 'rxjs';

import { EncountersComponent } from './encounters';
import {
  EXPECTED_PICKER_SUBLINES,
  renderPickerSublines,
} from '../testing/patient-subline.fixtures';
import {
  EncounterService,
  EncounterResponse,
  EncounterNoteResponse,
  EncounterNoteAddendumResponse,
  AfterVisitSummary,
} from '../services/encounter.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { StaffService, StaffResponse } from '../services/staff.service';
import { DepartmentLookupService } from '../services/department-lookup.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import { ToastService } from '../core/toast.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { expandRoleEquivalents } from '../core/role-equivalence';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function mockEncounter(overrides: Partial<EncounterResponse> = {}): EncounterResponse {
  return {
    id: 'e1',
    patientId: 'p1',
    patientName: 'John Doe',
    staffId: 'st1',
    staffName: 'Dr Smith',
    hospitalId: 'h1',
    encounterType: 'OUTPATIENT',
    encounterDate: '2026-08-18T09:00:00',
    status: 'IN_PROGRESS',
    ...overrides,
  } as EncounterResponse;
}

/** QA D2730: a visit with no sensitive category, as GET /encounters/{id}/sensitivity answers. */
const untagged: SensitivityTag = {
  id: 'e1',
  explicitCategory: null,
  effectiveCategory: null,
  departmentDefault: null,
  travelsCrossHospital: true,
};

describe('EncountersComponent', () => {
  let deptLookupSpy: jasmine.SpyObj<DepartmentLookupService>;
  let component: EncountersComponent;
  let encounterSpy: jasmine.SpyObj<EncounterService>;
  let hospitalSpy: jasmine.SpyObj<HospitalService>;
  let toastSpy: jasmine.SpyObj<ToastService>;
  let roleCtx: {
    isSuperAdmin: () => boolean;
    globalView: () => boolean;
    activeHospitalId: string | null;
    permittedHospitalIds: string[];
    effectiveHospitalIdForRequest: () => string | null;
    hasAnyActiveRole: (roles: string[]) => boolean;
  };
  let activeRoles: string[];

  beforeEach(async () => {
    encounterSpy = jasmine.createSpyObj('EncounterService', [
      'list',
      'create',
      'update',
      'delete',
      'addNote',
      'getNoteHistory',
      'addAddendum',
      'completeExamination',
      'markReadyForDischarge',
      'getAvs',
      'signNote',
      'cosignNote',
      'getById',
      'startEncounter',
      'getSensitivity',
      'setSensitivity',
    ]);
    encounterSpy.list.and.returnValue(
      of([
        mockEncounter(),
        mockEncounter({ id: 'e2', status: 'COMPLETED' }),
        mockEncounter({ id: 'e3', status: 'SCHEDULED' }),
      ]),
    );
    encounterSpy.getNoteHistory.and.returnValue(of([]));
    encounterSpy.getSensitivity.and.returnValue(of(untagged));
    hospitalSpy = jasmine.createSpyObj('HospitalService', ['list', 'getMyHospitalAsResponse']);
    hospitalSpy.getMyHospitalAsResponse.and.returnValue(
      of({ id: 'h1', name: 'City Hospital' } as HospitalResponse),
    );
    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error']);
    const staffSpy = jasmine.createSpyObj('StaffService', ['list']);
    deptLookupSpy = jasmine.createSpyObj('DepartmentLookupService', ['getActiveDepartments']);
    deptLookupSpy.getActiveDepartments.and.returnValue(of([]));
    staffSpy.list.and.returnValue(
      of([
        {
          id: 'st1',
          name: 'Dr Smith',
          email: 'smith@x.test',
          hospitalId: 'h1',
          departmentId: 'd1',
          departmentName: 'ER',
        } as StaffResponse,
        {
          id: 'st2',
          name: 'Dr Jones',
          email: 'jones@x.test',
          hospitalId: 'h1',
          departmentId: 'd1',
          departmentName: 'ER',
        } as StaffResponse,
        {
          id: 'st3',
          name: 'Dr Roe',
          email: 'roe@x.test',
          hospitalId: 'h2',
          departmentId: 'd9',
          departmentName: 'ICU',
        } as StaffResponse,
      ]),
    );
    const patientSpy = jasmine.createSpyObj('PatientService', ['list']);
    patientSpy.list.and.returnValue(of([]));
    const authSpy = jasmine.createSpyObj('AuthService', [
      'hasAnyRole',
      'getHospitalId',
      'getUserId',
      'getUserProfile',
    ]);
    authSpy.getUserId.and.returnValue(null);
    authSpy.getUserProfile.and.returnValue(null);
    authSpy.hasAnyRole.and.returnValue(false);
    const scopeUrlSpy = jasmine.createSpyObj('HospitalScopeUrlService', ['applyUrlScopeSync']);
    activeRoles = ['ROLE_DOCTOR'];
    roleCtx = {
      isSuperAdmin: () => false,
      globalView: () => false,
      activeHospitalId: 'h1',
      permittedHospitalIds: ['h1'],
      effectiveHospitalIdForRequest: () => 'h1',
      hasAnyActiveRole: (roles: string[]) => roles.some((r) => activeRoles.includes(r)),
    };

    await TestBed.configureTestingModule({
      imports: [EncountersComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: EncounterService, useValue: encounterSpy },
        { provide: HospitalService, useValue: hospitalSpy },
        { provide: StaffService, useValue: staffSpy },
        { provide: DepartmentLookupService, useValue: deptLookupSpy },
        { provide: PatientService, useValue: patientSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: AuthService, useValue: authSpy },
        { provide: RoleContextService, useValue: roleCtx as unknown as RoleContextService },
        { provide: HospitalScopeUrlService, useValue: scopeUrlSpy },
        { provide: ActivatedRoute, useValue: { snapshot: { queryParamMap: new Map() } } },
      ],
    }).compileComponents();

    component = TestBed.createComponent(EncountersComponent).componentInstance;
  });

  // QA D912 (#967 review): the row carries no MRN, but its contact details do;
  it('r101 follow-up: Refresh never re-reads the list while the form shows a day the field refuses; a re-read after a change still does', () => {
    const fixture = TestBed.createComponent(EncountersComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.openCreate();
    fixture.detectChanges();
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      '#enc-date',
    )!;
    const type = (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    type(input, '31/02/2026');
    const before = encounterSpy.list.calls.count();
    c.loadEncounters();
    expect(encounterSpy.list.calls.count()).toBe(before);
    expect(input.getAttribute('aria-invalid')).toBe('true');
    c.reloadEncountersAfterChange();
    expect(encounterSpy.list.calls.count()).toBe(before + 1);
    type(input, '01/02/2026');
    c.loadEncounters();
    expect(encounterSpy.list.calls.count()).toBe(before + 2);
  });

  it('re-asks for the write capabilities when the list loads or is refreshed', () => {
    const refresh = spyOn(TestBed.inject(ActingCapabilitiesService), 'refresh');
    component.loadEncounters();
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('offers the eligibility check only once the server says a check can be run', () => {
    const fixture = TestBed.createComponent(EncountersComponent);
    const c = fixture.componentInstance;
    c.selectedEncounter.set(mockEncounter());
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const button = () => host.querySelector('[data-testid="open-eligibility-check"]');

    // Until the server answers, and when no insurer is connected: no button, no dialog.
    expect(button()).toBeNull();
    c.openEligibilityDialog();
    expect(c.showEligibilityDialog()).toBeFalse();

    TestBed.inject(HttpTestingController)
      .expectOne('/eligibility/availability')
      .flush({ available: false, simulated: true });
    fixture.detectChanges();
    expect(button()).toBeNull();
    c.openEligibilityDialog();
    expect(c.showEligibilityDialog()).toBeFalse();
    expect(host.querySelector('.elig-dialog__panel')).toBeNull();

    // Available but closed: the dialog is not created, so it reads no saved result in the background.
    const http = TestBed.inject(HttpTestingController);
    const dialog = () => host.querySelector('app-eligibility-check-dialog');
    const latestReads = () => http.match((req) => req.url.includes('/eligibility/patient/'));
    c.eligibilityAvailability.set({ available: true, simulated: true });
    fixture.detectChanges();
    expect(button()).not.toBeNull();
    expect(dialog()).toBeNull();
    expect(latestReads().length).toBe(0);

    c.openEligibilityDialog();
    expect(c.showEligibilityDialog()).toBeTrue();
    fixture.detectChanges();
    expect(dialog()).not.toBeNull();
    const reads = latestReads();
    expect(reads.length).toBe(1);
    expect(reads[0].request.url).toContain(`/eligibility/patient/${mockEncounter().patientId}/`);

    // Closed again: gone, with whatever it showed; the next visit starts from nothing.
    c.closeEligibilityDialog();
    fixture.detectChanges();
    expect(dialog()).toBeNull();
    c.selectedEncounter.set(mockEncounter({ id: 'e-next', patientId: 'p-next' }));
    fixture.detectChanges();
    expect(dialog()).toBeNull();
    expect(latestReads().length).toBe(0);
  });

  it('hides encounter note and sensitivity writes when the hospital capability is absent', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    const fixture = TestBed.createComponent(EncountersComponent);
    fixture.componentInstance.selectedEncounter.set(mockEncounter());
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="encounter-sensitivity"]')).toBeNull();
    expect(host.querySelector('[data-testid="addendum-current-entry"]')).toBeNull();
    expect(host.querySelector('[title="ENCOUNTERS.ADD_NOTE"]')).toBeNull();
    fixture.componentInstance.openAddendumForm(null);
    expect(fixture.componentInstance.showAddendumForm()).toBeFalse();
  });

  // the reopened chip passed an empty email and showed nothing under the name.
  it('r94: every consultation status contributes exactly once to the overview', () => {
    component.encounters.set(
      component.statusOptions.map((status, i) => mockEncounter({ id: `r94-${i}`, status })),
    );
    const metrics = component.summaryMetrics();
    expect(new Set(metrics.map((m) => m.status)).size).toBe(component.statusOptions.length);
    expect(metrics.map((m) => m.status).sort()).toEqual([...component.statusOptions].sort());
    expect(metrics.reduce((sum, m) => sum + m.count, 0)).toBe(component.encounters().length);
    for (const metric of metrics) {
      component.toggleMetric(metric.status);
      expect(component.filtered().every((e) => e.status === metric.status)).toBeTrue();
      component.resetFilters();
    }
  });
  it('QA Low 2026-12-16: « Consultations » leaves inpatient stays out of the list, its counts and its pages', () => {
    encounterSpy.list.and.returnValue(
      of([
        mockEncounter({ id: 'visit-1' }),
        mockEncounter({ id: 'visit-2', status: 'COMPLETED', encounterType: 'CONSULTATION' }),
        mockEncounter({ id: 'stay-type', encounterType: 'INPATIENT' }),
        // The encounter of an admission is a stay whatever type it carries.
        mockEncounter({ id: 'stay-admission', encounterType: 'SURGERY', admissionId: 'adm-1' }),
      ]),
    );
    component.pageSize.set(1);
    component.reloadEncountersAfterChange();

    expect(component.encounters().map((e) => e.id)).toEqual(['visit-1', 'visit-2']);
    expect(component.filtered().length).toBe(2);
    expect(component.totalPages()).toBe(2);
    expect(component.summaryMetrics().reduce((sum, m) => sum + m.count, 0)).toBe(2);
    expect(component.countByStatus('IN_PROGRESS')).toBe(1);
    expect(component.listEncounterTypes).not.toContain('INPATIENT');
  });

  it('QA Low 2026-12-16: the form offers INPATIENT only to keep the type of a stay being edited', () => {
    component.openCreate();
    expect(component.formEncounterTypes()).not.toContain('INPATIENT');
    component.openEdit(mockEncounter({ encounterType: 'INPATIENT', admissionId: 'adm-1' }));
    expect(component.formEncounterTypes()).toContain('INPATIENT');
  });

  it('falls back to the row phone on a reopened encounter chip (QA D912)', () => {
    const fixture = TestBed.createComponent(EncountersComponent);
    fixture.detectChanges();
    fixture.componentInstance.openEdit(
      mockEncounter({
        patientName: 'Fatimata Zongo',
        patientEmail: '',
        patientPhoneNumber: '70001003',
      }),
    );
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('.picker-chip .chip-sub')?.textContent?.trim()).toBe('70001003');
  });

  // QA D903/D912: the chip showed the email, or an empty line for a
  // phone-only patient, instead of this hospital's MRN.
  it('names the patient by MRN in the chip and the options (QA D912)', () => {
    const fixture = TestBed.createComponent(EncountersComponent);
    fixture.detectChanges();
    fixture.componentInstance.openCreate();
    fixture.detectChanges();
    expect(renderPickerSublines(fixture, fixture.componentInstance)).toEqual(
      EXPECTED_PICKER_SUBLINES,
    );
  });

  it("opens a super-admin's new visit, and its patient search, at the chip's hospital (QA D912)", fakeAsync(() => {
    roleCtx.isSuperAdmin = () => true;
    roleCtx.effectiveHospitalIdForRequest = () => 'hB';
    // A super-admin's hospital is not locked; the search starts with the page.
    component.initPatientSearch();
    deptLookupSpy.getActiveDepartments.calls.reset();
    component.openCreate();
    expect(component.form.hospitalId).toBe('hB');
    // The prefill fires no (change), so the form loads hB's departments itself.
    expect(deptLookupSpy.getActiveDepartments).toHaveBeenCalledWith('hB');

    const patients = TestBed.inject(PatientService) as jasmine.SpyObj<PatientService>;
    patients.list.calls.reset();
    component.onPatientQueryChange('kab');
    tick(250);
    expect(patients.list).toHaveBeenCalledWith('hB', 'kab');
  }));

  describe('super-admin scoped to hospital B (QA D912, D918)', () => {
    let staff: jasmine.SpyObj<StaffService>;

    beforeEach(() => {
      roleCtx.isSuperAdmin = () => true;
      roleCtx.effectiveHospitalIdForRequest = () => 'hB';
      (TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>).hasAnyRole.and.returnValue(true);
      hospitalSpy.list.and.returnValue(
        of([
          { id: 'h1', name: 'Hôpital A' },
          { id: 'hB', name: 'Clinique B' },
        ] as HospitalResponse[]),
      );
      staff = TestBed.inject(StaffService) as jasmine.SpyObj<StaffService>;
      staff.list.calls.reset();
    });

    function openNewVisit() {
      const fixture = TestBed.createComponent(EncountersComponent);
      fixture.detectChanges();
      fixture.componentInstance.openCreate();
      fixture.detectChanges();
      return fixture;
    }

    it('shows hospital B as selected in the new-visit form', () => {
      const fixture = openNewVisit();
      const select = (fixture.nativeElement as HTMLElement).querySelector(
        '#enc-hospitalId',
      ) as HTMLSelectElement;
      expect(select.value).toBe('hB');
      expect(select.selectedOptions[0]?.textContent?.trim()).toBe('Clinique B');
    });

    it("offers hospital B's clinicians, and another hospital's after a change", () => {
      const fixture = openNewVisit();
      expect(staff.list).toHaveBeenCalledWith('hB');
      expect(staff.list).not.toHaveBeenCalledWith('h1');

      fixture.componentInstance.form.staffId = 'st-b';
      fixture.componentInstance.onHospitalChange('h1');
      expect(staff.list).toHaveBeenCalledWith('h1');
      expect(fixture.componentInstance.form.staffId).toBe('');
    });

    it("offers no clinician of the previous hospital while the next hospital's load", () => {
      const doctor = (id: string, hospitalId: string) =>
        ({ id, name: id, email: '', hospitalId, roleCode: 'ROLE_DOCTOR' }) as StaffResponse;
      staff.list.and.returnValue(of([doctor('st-b', 'hB')]));
      const fixture = openNewVisit();
      const cmp = fixture.componentInstance;
      expect(cmp.staffMembers().map((s) => s.id)).toEqual(['st-b']);

      const pending = new Subject<StaffResponse[]>();
      staff.list.and.returnValue(pending);
      cmp.onHospitalChange('h1');
      expect(cmp.staffMembers()).toEqual([]);

      pending.next([doctor('st-a', 'h1')]);
      expect(cmp.staffMembers().map((s) => s.id)).toEqual(['st-a']);
    });

    it("shows the server's reason when the visit is refused", () => {
      const fixture = openNewVisit();
      encounterSpy.create.and.returnValue(
        throwError(() => ({
          status: 400,
          error: {
            message:
              'El miembro del personal seleccionado no pertenece al hospital de la consulta.',
          },
        })),
      );
      fixture.componentInstance.submitForm();
      expect(toastSpy.error).toHaveBeenCalledWith(
        'El miembro del personal seleccionado no pertenece al hospital de la consulta.',
      );
    });
  });

  it('QA D427: a pharmacist reading encounters is offered no New, Edit or Delete', () => {
    activeRoles = ['ROLE_PHARMACIST'];
    const fixture = TestBed.createComponent(EncountersComponent);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('.page-actions .btn-primary')).toBeNull();
    const cmp = fixture.componentInstance;
    expect(cmp['canEditEncounter']()).toBeFalse();
    expect(cmp['canDeleteEncounter']()).toBeFalse();
    activeRoles = ['ROLE_NURSE'];
    const nurseView = TestBed.createComponent(EncountersComponent).componentInstance;
    expect(nurseView['canCreateEncounter']()).toBeTrue();
    expect(nurseView['canEditEncounter']()).toBeTrue();
  });

  it('opens the encounter named by an /encounters/:id deep link (D96)', () => {
    const route = TestBed.inject(ActivatedRoute) as unknown as {
      snapshot: { paramMap?: ReturnType<typeof convertToParamMap> };
    };
    route.snapshot.paramMap = convertToParamMap({ id: 'e9' });
    const enc = { id: 'e9', status: 'WAITING_FOR_PHYSICIAN' } as EncounterResponse;
    encounterSpy.getById.and.returnValue(of(enc));
    encounterSpy.getNoteHistory.and.returnValue(of([]));
    component.ngOnInit();
    expect(encounterSpy.getById).toHaveBeenCalledWith('e9');
    expect(component.selectedEncounter()?.id).toBe('e9');
  });

  it('QA r121 S-1: a deep link that failed to load is not « encounter not found »; only the 404 is', () => {
    const route = TestBed.inject(ActivatedRoute) as unknown as {
      snapshot: { paramMap?: ReturnType<typeof convertToParamMap> };
    };
    route.snapshot.paramMap = convertToParamMap({ id: 'e9' });
    for (const status of [0, 500, 503]) {
      toastSpy.error.calls.reset();
      encounterSpy.getById.and.returnValue(throwError(() => ({ status })));
      component.ngOnInit();
      expect(toastSpy.error)
        .withContext(`${status}`)
        .toHaveBeenCalledWith('COMMON.RECORD_LOAD_FAILED');
      expect(toastSpy.error).not.toHaveBeenCalledWith('ENCOUNTERS.NOT_FOUND');
    }
    toastSpy.error.calls.reset();
    encounterSpy.getById.and.returnValue(throwError(() => ({ status: 404 })));
    component.ngOnInit();
    expect(toastSpy.error).toHaveBeenCalledWith('ENCOUNTERS.NOT_FOUND');
  });

  // QA D1085: Démarrer is offered per visit on the server's rule.
  it('D1085: offers Start only to the clinician the visit is assigned to; a midwife never on an unassigned one', () => {
    const auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
    auth.getUserId.and.returnValue('u-midwife');
    const held = new Set(['ROLE_MIDWIFE']);
    auth.hasAnyRole.and.callFake((roles: string[]) => roles.some((r) => held.has(r)));
    const waiting = { id: 'e9', status: 'WAITING_FOR_PHYSICIAN' } as EncounterResponse;
    expect(component.canStartEncounter({ ...waiting, staffUserId: 'u-doctor' })).toBeFalse();
    expect(component.canStartEncounter({ ...waiting, staffUserId: null })).toBeFalse();
    expect(component.canStartEncounter({ ...waiting, staffUserId: 'u-midwife' })).toBeTrue();
    held.clear();
    held.add('ROLE_DOCTOR');
    auth.getUserId.and.returnValue('u-doctor');
    expect(component.canStartEncounter({ ...waiting, staffUserId: null })).toBeTrue();
    expect(component.canStartEncounter({ ...waiting, staffUserId: 'u-other' })).toBeFalse();
  });

  it('QA r118 (M-4): a doctor starts a walk-in nobody triaged, once they confirm it has no triage', async () => {
    const auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
    auth.hasAnyRole.and.returnValue(true);
    const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
    for (const status of ['ARRIVED', 'TRIAGE'] as const) {
      const walkIn = { id: 'e9', status } as EncounterResponse;
      expect(component.canStartEncounter(walkIn)).withContext(status).toBeTrue();
      encounterSpy.startEncounter.calls.reset();
      encounterSpy.startEncounter.and.returnValue(
        of({ ...walkIn, status: 'IN_PROGRESS' } as EncounterResponse),
      );

      component.startEncounter(walkIn);
      expect(encounterSpy.startEncounter)
        .withContext('not before the answer')
        .not.toHaveBeenCalled();
      await Promise.resolve();
      await Promise.resolve();

      expect(encounterSpy.startEncounter).toHaveBeenCalledOnceWith('e9');
      expect(component.selectedEncounter()?.status).toBe('IN_PROGRESS');
    }
    expect(ask).toHaveBeenCalledTimes(2);
    expect(
      component.canStartEncounter({ id: 'e9', status: 'SCHEDULED' } as EncounterResponse),
    ).toBeFalse();
  });

  it('QA r118 (M-4): declining the question starts nothing', async () => {
    const auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
    auth.hasAnyRole.and.returnValue(true);
    spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
    encounterSpy.startEncounter.calls.reset();

    component.startEncounter({ id: 'e9', status: 'ARRIVED' } as EncounterResponse);
    await Promise.resolve();
    await Promise.resolve();

    expect(encounterSpy.startEncounter).not.toHaveBeenCalled();
  });

  it('lets a doctor start a waiting encounter (D96)', () => {
    const auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
    auth.hasAnyRole.and.returnValue(true);
    const waiting = { id: 'e9', status: 'WAITING_FOR_PHYSICIAN' } as EncounterResponse;
    expect(component.canStartEncounter(waiting)).toBeTrue();
    encounterSpy.startEncounter.and.returnValue(
      of({ ...waiting, status: 'IN_PROGRESS' } as EncounterResponse),
    );
    component.startEncounter(waiting);
    expect(component.selectedEncounter()?.status).toBe('IN_PROGRESS');
    expect(
      component.canCheckOut({ ...waiting, status: 'READY_FOR_DISCHARGE' } as EncounterResponse),
    ).toBeTrue();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('filters a status metric without changing the loaded totals or fetching again', () => {
    component.loadEncounters();
    encounterSpy.list.calls.reset();
    component.toggleMetric('COMPLETED');
    expect(component.filtered().map((e) => e.id)).toEqual(['e2']);
    expect(component.encounters().length).toBe(3);
    expect(component.countByStatus('IN_PROGRESS')).toBe(1);
    expect(encounterSpy.list).not.toHaveBeenCalled();
    component.toggleMetric('COMPLETED');
    expect(component.filtered().length).toBe(3);
    component.setTab('open');
    expect(component.filtered().length).toBe(2);
  });

  it('combines type, department and code search and resets pagination when filters change', () => {
    component.encounters.set(
      Array.from({ length: 26 }, (_, index) =>
        mockEncounter({
          id: `e${index}`,
          code: `CDX-${index}`,
          departmentName: index === 25 ? 'Cdx Surgery' : 'Cdx Clinic',
          encounterType: index === 25 ? 'SURGERY' : 'OUTPATIENT',
        }),
      ),
    );
    component.applyFilter();
    expect(component.totalPages()).toBe(3);
    component.setPage(2);
    expect(component.pagedEncounters().length).toBe(6);
    component.typeFilter.set('SURGERY');
    component.departmentFilter.set('Cdx Surgery');
    component.searchTerm = 'CDX-25';
    component.applyFilter();
    expect(component.currentPage()).toBe(0);
    expect(component.filtered().map((e) => e.id)).toEqual(['e25']);
    component.resetFilters();
    expect(component.filtered().length).toBe(26);
  });

  it('does not let an older hospital response replace a newer scoped list', () => {
    const first = new Subject<EncounterResponse[]>();
    const second = new Subject<EncounterResponse[]>();
    encounterSpy.list.and.returnValues(first, second);
    component.loadEncounters();
    roleCtx.effectiveHospitalIdForRequest = () => 'h2';
    component.onScopeChange('h2');
    second.next([mockEncounter({ id: 'new', hospitalId: 'h2' })]);
    first.next([mockEncounter({ id: 'old', hospitalId: 'h1' })]);
    expect(component.encounters().map((e) => e.id)).toEqual(['new']);
    expect(component.loading()).toBeFalse();
    first.error(new Error('stale error'));
    expect(component.loadError()).toBeFalse();
  });

  it('clears previous hospital data when the current scoped reload fails', () => {
    component.loadEncounters();
    component.selectedEncounter.set(mockEncounter());
    encounterSpy.list.and.returnValue(throwError(() => new Error('offline')));
    component.onScopeChange('h2');
    expect(component.encounters()).toEqual([]);
    expect(component.filtered()).toEqual([]);
    expect(component.selectedEncounter()).toBeNull();
    expect(component.loadError()).toBeTrue();
  });

  it('loads encounters scoped to the effective hospital on init', () => {
    component.ngOnInit();
    expect(encounterSpy.list).toHaveBeenCalledWith({ hospitalId: 'h1' });
    expect(component.encounters().length).toBe(3);
    expect(component.loading()).toBeFalse();
  });

  it('locks non-admin staff to their own hospital', () => {
    component.ngOnInit();
    expect(hospitalSpy.getMyHospitalAsResponse).toHaveBeenCalled();
    expect(hospitalSpy.list).not.toHaveBeenCalled();
    expect(component.lockedHospitalId).toBe('h1');
    expect(component.lockedHospitalName).toBe('City Hospital');
  });

  it('loads departments from the departments endpoint, not from the staff list', () => {
    // THE REGRESSION, and the spec that used to guard it read "derives unique
    // departments for a hospital from the staff list" — it asserted the
    // broken behaviour as correct. Deriving from staff means a department
    // with nobody assigned to it is invisible, so a real active department
    // could be edited in the admin screens and still be unselectable here.
    // The nurse then had nothing to pick, left the field empty, and the API
    // rejected the encounter with departmentId: must not be null.
    deptLookupSpy.getActiveDepartments.and.returnValue(
      of([
        { id: 'd9', name: 'General Practices' },
        { id: 'd1', name: 'ER' },
      ]),
    );
    component.ngOnInit();
    component.loadDepartmentsFor('h1');

    expect(deptLookupSpy.getActiveDepartments).toHaveBeenCalledWith('h1');
    // d9 has no staff assigned; the old staff-derived list could never
    // produce it.
    expect(component.departments().map((d) => d.id)).toEqual(['d9', 'd1']);
  });

  it('does not call the endpoint until a hospital is chosen', () => {
    component.ngOnInit();
    deptLookupSpy.getActiveDepartments.calls.reset();
    component.loadDepartmentsFor('');
    expect(deptLookupSpy.getActiveDepartments).not.toHaveBeenCalled();
    expect(component.departments()).toEqual([]);
    expect(component.departmentsFailed()).toBeFalse();
  });

  it('distinguishes a failed lookup from a hospital with no departments', () => {
    // An empty dropdown and a failed request look identical to the user but
    // mean opposite things — one says "there are none", the other says "we
    // could not ask". Only one of those is the user's problem to solve.
    deptLookupSpy.getActiveDepartments.and.returnValue(throwError(() => new Error('500')));
    component.ngOnInit();
    component.loadDepartmentsFor('h1');

    expect(component.departmentsFailed()).toBeTrue();
    expect(component.departments()).toEqual([]);

    deptLookupSpy.getActiveDepartments.and.returnValue(of([]));
    component.loadDepartmentsFor('h1');
    expect(component.departmentsFailed()).toBeFalse();
    expect(component.departments()).toEqual([]);
  });

  it('tab filters split open and completed encounters', () => {
    component.ngOnInit();
    component.setTab('open');
    expect(component.filtered().map((e) => e.id)).toEqual(['e1', 'e3']);
    component.setTab('completed');
    expect(component.filtered().map((e) => e.id)).toEqual(['e2']);
  });

  it('search filter matches patient, staff, and department', () => {
    component.ngOnInit();
    component.searchTerm = 'smith';
    component.applyFilter();
    expect(component.filtered().length).toBe(3);
    component.searchTerm = 'nobody';
    component.applyFilter();
    expect(component.filtered().length).toBe(0);
  });

  it('QA R104-01: finds a department typed without its accents or case', () => {
    component.encounters.set([
      mockEncounter({ id: 'ped', departmentName: 'Pédiatrie' }),
      mockEncounter({ id: 'card', departmentName: 'Cardiologie' }),
    ]);
    component.searchTerm = 'PEDIATRIE';
    component.applyFilter();
    expect(component.filtered().map((e) => e.id)).toEqual(['ped']);
  });

  it('selectEncounter loads the note history', () => {
    encounterSpy.getNoteHistory.and.returnValue(of([{ id: 'n1' } as never]));
    component.selectEncounter(mockEncounter());
    expect(encounterSpy.getNoteHistory).toHaveBeenCalledWith('e1');
    expect(component.noteHistory().length).toBe(1);
    component.closeDetail();
    expect(component.selectedEncounter()).toBeNull();
    expect(component.noteHistory().length).toBe(0);
  });

  it('sends the chosen department, never an empty string', () => {
    // The payload used to carry departmentId: "" because the picker's empty
    // option was selectable and nothing stopped submission. Jackson read that
    // as null and the DTO's @NotNull rejected the whole request with a field
    // error the form never surfaced — the user just saw a failure.
    deptLookupSpy.getActiveDepartments.and.returnValue(
      of([{ id: 'd9', name: 'General Practices' }]),
    );
    component.ngOnInit();
    encounterSpy.create.and.returnValue(of(mockEncounter()));
    component.openCreate();
    component.form.encounterDate = '2026-08-18';
    component.form.departmentId = 'd9';

    component.submitForm();

    const payload = encounterSpy.create.calls.mostRecent().args[0];
    expect(payload.departmentId).toBe('d9');
    expect(payload.departmentId).not.toBe('');
  });

  // #948 review: the list reads encounterDate through serverTime (UTC), so
  // the picked day must be sent as the reader's local midnight on the UTC
  // clock. Sent as '2026-10-24T00:00:00', a 24 October visit created in New
  // York was listed as 'Oct 23, 8:00 PM'. Expectations are built from local
  // Date constructors, so the specs hold in any workstation zone.
  it('submitForm sends local midnight of the picked day on the UTC clock', () => {
    component.ngOnInit();
    encounterSpy.create.and.returnValue(of(mockEncounter()));
    component.openCreate();
    component.form.encounterDate = '2026-10-24';
    component.submitForm();
    const payload = encounterSpy.create.calls.mostRecent().args[0];
    const localMidnight = new Date(2026, 9, 24);
    expect(payload.encounterDate).toBe(localMidnight.toISOString().slice(0, 19));
    expect(new Date(`${payload.encounterDate}Z`).getTime()).toBe(localMidnight.getTime());
    expect(component.showModal()).toBeFalse();
  });

  it('openEdit pre-fills the reader day of the stored time, not its UTC day', () => {
    // 21:00 on 24 October in the reader's zone, as the API stores it (UTC).
    const stored = new Date(2026, 9, 24, 21, 0).toISOString().slice(0, 19);
    component.openEdit(mockEncounter({ encounterDate: stored }));
    expect(component.form.encounterDate).toBe('2026-10-24');
  });

  it('an edit that keeps the day sends the stored time back unchanged', () => {
    encounterSpy.update.and.returnValue(of(mockEncounter()));
    const stored = new Date(2026, 9, 24, 21, 0).toISOString().slice(0, 19);
    component.openEdit(mockEncounter({ encounterDate: stored }));
    component.form.notes = 'edited';
    component.submitForm();
    expect(encounterSpy.update.calls.mostRecent().args[1].encounterDate).toBe(stored);
  });

  it('an edit that changes the day sends local midnight of the new day', () => {
    encounterSpy.update.and.returnValue(of(mockEncounter()));
    const stored = new Date(2026, 9, 24, 21, 0).toISOString().slice(0, 19);
    component.openEdit(mockEncounter({ encounterDate: stored }));
    component.form.encounterDate = '2026-10-26';
    component.submitForm();
    expect(encounterSpy.update.calls.mostRecent().args[1].encounterDate).toBe(
      new Date(2026, 9, 26).toISOString().slice(0, 19),
    );
  });

  it('openCreate pre-fills and locks the hospital, and loads its departments', () => {
    deptLookupSpy.getActiveDepartments.and.returnValue(
      of([{ id: 'd9', name: 'General Practices' }]),
    );
    component.ngOnInit();
    deptLookupSpy.getActiveDepartments.calls.reset();

    component.openCreate();

    expect(component.form.hospitalId).toBe('h1');
    // Asserting the LOOKUP happened for the locked hospital, not a count that
    // happened to fall out of the staff list.
    expect(deptLookupSpy.getActiveDepartments).toHaveBeenCalledWith('h1');
    expect(component.departments().map((d) => d.id)).toEqual(['d9']);
  });

  it('executeDelete deletes and reloads', () => {
    component.ngOnInit();
    encounterSpy.delete.and.returnValue(of(void 0));
    encounterSpy.list.calls.reset();
    component.confirmDelete(component.encounters()[0]);
    component.executeDelete();
    expect(encounterSpy.delete).toHaveBeenCalledWith('e1');
    expect(encounterSpy.list).toHaveBeenCalled();
    expect(component.showDeleteConfirm()).toBeFalse();
  });

  it('QA D954: a nurse closes an arrived visit nobody saw from its detail', () => {
    activeRoles = ['ROLE_NURSE'];
    const fixture = TestBed.createComponent(EncountersComponent);
    component = fixture.componentInstance;
    component.selectedEncounter.set(mockEncounter({ status: 'ARRIVED' }));
    fixture.detectChanges();
    const btn = fixture.nativeElement.querySelector(
      '[data-testid="encounter-lwbs"]',
    ) as HTMLButtonElement;
    expect(btn).withContext('LWBS action in the visit detail').toBeTruthy();
    btn.click();
    fixture.detectChanges();
    expect(component.closeUnseenEncounter()?.id).toBe('e1');
    expect(fixture.nativeElement.querySelector('app-close-unseen-dialog')).toBeTruthy();
    // QA D1024: the drawer is closed, so the dialog is the only modal (not under it).
    expect(component.selectedEncounter()).toBeNull();
    expect(fixture.nativeElement.querySelector('.detail-overlay')).toBeNull();
  });

  it('QA D954: a visit already seen offers no LWBS action', () => {
    activeRoles = ['ROLE_NURSE'];
    const fixture = TestBed.createComponent(EncountersComponent);
    component = fixture.componentInstance;
    component.selectedEncounter.set(mockEncounter({ status: 'IN_PROGRESS' }));
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="encounter-lwbs"]')).toBeNull();
  });

  it('addAddendum requires content', () => {
    component.selectedEncounter.set(mockEncounter());
    component.addendumContent = '   ';
    component.addAddendum();
    expect(encounterSpy.addAddendum).not.toHaveBeenCalled();
  });

  it('addAddendum records the addendum and refreshes history', () => {
    encounterSpy.addAddendum.and.returnValue(of({ id: 'a1' } as EncounterNoteAddendumResponse));
    component.selectedEncounter.set(mockEncounter());
    component.addendumContent = ' late note ';
    component.addendumAttest.set(true);
    component.addAddendum();
    const [id, payload] = encounterSpy.addAddendum.calls.mostRecent().args;
    expect(id).toBe('e1');
    expect(payload.content).toBe('late note');
    expect(payload.attestAccuracy).toBeTrue();
    expect(component.addendumContent).toBe('');
    expect(encounterSpy.getNoteHistory).toHaveBeenCalledWith('e1');
  });

  it('QA D2551: the addendum is attested only when the author ticks the box (unticked by default)', () => {
    encounterSpy.addAddendum.and.returnValue(of({ id: 'a1' } as EncounterNoteAddendumResponse));
    component.selectedEncounter.set(mockEncounter());
    component.openAddendumForm(null);
    expect(component.addendumAttest()).toBeFalse();
    component.addendumContent = 'Brouillon interne';
    component.addAddendum();
    expect(encounterSpy.addAddendum.calls.mostRecent().args[1].attestAccuracy).toBeFalse();
  });

  it('QA D2260: a saved addendum shows under the signed note at once, and the note renders it', () => {
    const signedNote = {
      id: 'n-signed',
      encounterId: 'e1',
      content: '',
      authorName: 'Dr A',
      createdAt: '2026-11-19T04:00:00',
      signedAt: '2026-11-19T04:13:00',
      assessment: 'Pneumonie',
    } as EncounterNoteResponse;
    encounterSpy.addAddendum.and.returnValue(
      of({
        id: 'a1',
        content: 'CRP à 85 mg/L, confirme l’infection.',
        authorName: 'Dr A',
        signedAt: '2026-11-19T04:20:00',
        createdAt: '2026-11-19T04:20:00',
      } as EncounterNoteAddendumResponse),
    );
    component.selectedEncounter.set(mockEncounter());
    component.noteState.set(signedNote);
    component.addendumContent = 'CRP à 85 mg/L, confirme l’infection.';
    component.addAddendum();
    expect(component.noteState()?.addenda?.map((a) => a.content)).toEqual([
      'CRP à 85 mg/L, confirme l’infection.',
    ]);
  });

  it('QA D2265: a visit created today is dated now, not at a fake midnight', () => {
    component.ngOnInit();
    encounterSpy.create.and.returnValue(of(mockEncounter()));
    component.openCreate();
    const now = new Date();
    const pad = (n: number): string => String(n).padStart(2, '0');
    component.form.encounterDate = `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
    component.submitForm();
    const sent = new Date(`${encounterSpy.create.calls.mostRecent().args[0].encounterDate}Z`);
    expect(Math.abs(sent.getTime() - now.getTime())).toBeLessThan(2 * 60 * 1000);
  });

  it('saveStructuredNote saves against the selected encounter', () => {
    encounterSpy.addNote.and.returnValue(of({ id: 'n2' } as EncounterNoteResponse));
    component.selectedEncounter.set(mockEncounter());
    component.saveStructuredNote({ chiefComplaint: 'Cough' } as never);
    expect(encounterSpy.addNote).toHaveBeenCalledWith('e1', jasmine.anything());
    expect(component.showNoteForm()).toBeFalse();
  });

  /* ── QA D831: one note entry per author on a stay ── */

  const draftA = {
    id: 'note-a',
    authorName: 'Abdoulaye Ouédraogo',
    documentedAt: '2026-10-25T08:00:00',
    signedAt: null,
  } as unknown as EncounterNoteResponse;
  const entryB = {
    id: 'note-b',
    authorName: 'Issouf Compaoré',
    documentedAt: '2026-10-26T08:00:00',
    signedAt: null,
  } as unknown as EncounterNoteResponse;

  it('QA D995: a draft is offered for signature to its author only, and co-signature to others', () => {
    const auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
    auth.getUserId.and.returnValue('user-2');
    const theirs = { ...entryB, authorUserId: 'user-1' } as EncounterNoteResponse;
    const fixture = TestBed.createComponent(EncountersComponent);
    fixture.componentInstance.selectEncounter(
      mockEncounter({ note: theirs, noteEntries: [theirs] }),
    );
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="sign-note"]')).toBeNull();
    expect(host.querySelector('[data-testid="sign-note-author-only"]')).not.toBeNull();

    auth.getUserId.and.returnValue('user-1');
    const signedOwn = {
      ...theirs,
      signedAt: '2026-10-26T09:00:00',
      requiresCosign: true,
      cosignedAt: null,
    } as unknown as EncounterNoteResponse;
    expect(fixture.componentInstance.isNoteAuthor(theirs)).toBeTrue();
    expect(fixture.componentInstance.isOtherClinicianNote(signedOwn)).toBeFalse();
  });

  it("QA D831: the first doctor's draft is listed as its own entry beside the second doctor's", () => {
    component.selectEncounter(mockEncounter({ note: entryB, noteEntries: [draftA, entryB] }));

    expect(component.noteState()?.id).toBe('note-b');
    expect(component.earlierNoteEntries().map((e) => e.id)).toEqual(['note-a']);
  });

  it('QA D831: an earlier entry is signed by its id, and only that entry changes', () => {
    encounterSpy.signNote.and.returnValue(
      of({ ...draftA, signedAt: '2026-10-26T09:00:00' } as EncounterNoteResponse),
    );
    component.selectEncounter(mockEncounter({ note: entryB, noteEntries: [draftA, entryB] }));

    component.signNoteEntry(draftA);

    expect(encounterSpy.signNote).toHaveBeenCalledWith('e1', 'note-a');
    expect(component.earlierNoteEntries()[0].signedAt).toBe('2026-10-26T09:00:00');
    expect(component.noteState()?.id).toBe('note-b');
    expect(component.noteState()?.signedAt).toBeNull();
  });

  for (const [label, admissionId, offered] of [
    ['a stay', 'adm-1', true],
    ['a visit', null, false],
  ] as const) {
    it(`QA D831: after the current entry is signed, ${label} ${offered ? 'still offers' : 'no longer offers'} a new note`, () => {
      const fixture = TestBed.createComponent(EncountersComponent);
      const page = fixture.componentInstance;
      page.selectEncounter(
        mockEncounter({
          admissionId,
          note: { ...draftA, signedAt: '2026-10-25T09:00:00' } as EncounterNoteResponse,
        }),
      );
      fixture.detectChanges();

      const addNote = (fixture.nativeElement as HTMLElement).querySelector(
        'button[title="ENCOUNTERS.ADD_NOTE"]',
      );
      expect(!!addNote).toBe(offered);
    });
  }

  it("#965 review (k5.js replay): Sign under DOCTOR2_A's J1 names J1, never DOCTOR_A's J0", () => {
    encounterSpy.signNote.and.returnValue(
      throwError(() => ({
        status: 400,
        error: { message: "Only the note's author can sign it." },
      })),
    );
    component.selectEncounter(mockEncounter({ note: entryB, noteEntries: [draftA, entryB] }));

    component.signNote();

    expect(encounterSpy.signNote).toHaveBeenCalledWith('e1', 'note-b');
    expect(component.noteState()?.id).toBe('note-b');
    expect(toastSpy.error).toHaveBeenCalledWith("Only the note's author can sign it.");
  });

  it('#965 review: an earlier entry shows its text, and one awaiting co-signature is co-signed by its id', () => {
    const signedA = {
      ...draftA,
      subjective: 'QA R13 J0 toux fébrile',
      assessment: 'Pneumopathie',
      signedAt: '2026-10-25T09:00:00',
      requiresCosign: true,
      cosignedAt: null,
    } as unknown as EncounterNoteResponse;
    encounterSpy.cosignNote.and.returnValue(
      of({ ...signedA, cosignedAt: '2026-10-26T10:00:00' } as EncounterNoteResponse),
    );
    const fixture = TestBed.createComponent(EncountersComponent);
    const page = fixture.componentInstance;
    page.selectEncounter(mockEncounter({ note: entryB, noteEntries: [signedA, entryB] }));
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const sections = Array.from(host.querySelectorAll('[data-testid="note-entry-section"]')).map(
      (el) => el.textContent ?? '',
    );
    expect(sections.some((t) => t.includes('QA R13 J0 toux fébrile'))).toBeTrue();
    expect(sections.some((t) => t.includes('Pneumopathie'))).toBeTrue();
    const cosign = host.querySelector<HTMLButtonElement>('[data-testid="cosign-note-entry"]');
    expect(cosign).not.toBeNull();

    cosign!.click();

    expect(encounterSpy.cosignNote).toHaveBeenCalledWith('e1', 'note-a');
    expect(page.earlierNoteEntries()[0].cosignedAt).toBe('2026-10-26T10:00:00');
    expect(page.noteState()?.id).toBe('note-b');
  });

  it("#965 review (k5.js replay): an addendum opened on DOCTOR_A's signed J0 is filed under J0, not J1", () => {
    const signedA = { ...draftA, signedAt: '2026-10-25T09:00:00' } as EncounterNoteResponse;
    encounterSpy.addAddendum.and.returnValue(of({ id: 'a1' } as EncounterNoteAddendumResponse));
    const fixture = TestBed.createComponent(EncountersComponent);
    const page = fixture.componentInstance;
    page.selectEncounter(mockEncounter({ note: entryB, noteEntries: [signedA, entryB] }));
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    host.querySelector<HTMLButtonElement>('[data-testid="addendum-note-entry"]')!.click();
    fixture.detectChanges();

    // The form opens under J0, the entry it corrects.
    expect(host.querySelector('[data-testid="note-entry-addendum-form"]')).not.toBeNull();
    page.addendumContent = 'Correction J0 : T 38.4, non 39.4';
    page.addAddendum();

    const [id, payload, noteId] = encounterSpy.addAddendum.calls.mostRecent().args;
    expect(id).toBe('e1');
    expect(payload.content).toBe('Correction J0 : T 38.4, non 39.4');
    expect(noteId).toBe('note-a');
    expect(page.showAddendumForm()).toBeFalse();
    expect(page.addendumTargetId()).toBeNull();
  });

  it('QA D831: the addendum button under the current entry names the current entry', () => {
    encounterSpy.addAddendum.and.returnValue(of({ id: 'a1' } as EncounterNoteAddendumResponse));
    const fixture = TestBed.createComponent(EncountersComponent);
    const page = fixture.componentInstance;
    page.selectEncounter(mockEncounter({ note: entryB, noteEntries: [draftA, entryB] }));
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    host.querySelector<HTMLButtonElement>('[data-testid="addendum-current-entry"]')!.click();
    fixture.detectChanges();

    expect(host.querySelector('[data-testid="note-entry-addendum-form"]')).toBeNull();
    expect(host.querySelector('[data-testid="addendum-content"]')).not.toBeNull();
    page.addendumContent = 'Ajout';
    page.addAddendum();

    expect(encounterSpy.addAddendum.calls.mostRecent().args[2]).toBe('note-b');
  });

  it('QA D2730: a clinician reads the sensitive category of a visit in its detail and sets it', () => {
    encounterSpy.getSensitivity.and.returnValue(
      of({
        ...untagged,
        effectiveCategory: 'BEHAVIOURAL_HEALTH',
        departmentDefault: 'BEHAVIOURAL_HEALTH',
      }),
    );
    encounterSpy.setSensitivity.and.returnValue(
      of({
        ...untagged,
        explicitCategory: 'HIV',
        effectiveCategory: 'HIV',
        travelsCrossHospital: false,
      }),
    );
    const fixture = TestBed.createComponent(EncountersComponent);
    const page = fixture.componentInstance;
    page.selectEncounter(mockEncounter());
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const inherited = '[data-testid="encounter-sensitivity-select-inherited"]';

    const select = host.querySelector<HTMLSelectElement>('#encounter-sensitivity-select')!;
    expect(select).not.toBeNull();
    expect(select.value).toBe('');
    // The department's default applies while the visit has no tag of its own.
    expect(host.querySelector(inherited)).not.toBeNull();
    select.value = 'HIV';
    select.dispatchEvent(new Event('change'));
    fixture.detectChanges();

    expect(encounterSpy.setSensitivity).toHaveBeenCalledOnceWith(mockEncounter().id, 'HIV');
    expect(page.encounterSensitivity()?.explicitCategory).toBe('HIV');
    expect(toastSpy.success).toHaveBeenCalled();
    expect(host.querySelector(inherited)).toBeNull();
  });

  it('QA D2730: a refused category is put back, and the desk is offered no control', () => {
    encounterSpy.setSensitivity.and.returnValue(throwError(() => ({ status: 403 })));
    const fixture = TestBed.createComponent(EncountersComponent);
    const page = fixture.componentInstance;
    page.selectEncounter(mockEncounter());
    page.setEncounterSensitivity('HIV');
    expect(page.encounterSensitivity()?.explicitCategory).toBeNull();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(page.sensitivitySaving()).toBeFalse();

    activeRoles = ['ROLE_RECEPTIONIST'];
    encounterSpy.getSensitivity.calls.reset();
    const desk = TestBed.createComponent(EncountersComponent);
    desk.componentInstance.selectEncounter(mockEncounter());
    desk.detectChanges();
    expect(encounterSpy.getSensitivity).not.toHaveBeenCalled();
    expect(
      (desk.nativeElement as HTMLElement).querySelector('[data-testid="encounter-sensitivity"]'),
    ).toBeNull();
  });

  it('QA D2551: the addendum form has an unticked attestation box saying it reaches the patient', () => {
    encounterSpy.addAddendum.and.returnValue(of({ id: 'a1' } as EncounterNoteAddendumResponse));
    const fixture = TestBed.createComponent(EncountersComponent);
    const page = fixture.componentInstance;
    page.selectEncounter(mockEncounter({ note: entryB, noteEntries: [draftA, entryB] }));
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    host.querySelector<HTMLButtonElement>('[data-testid="addendum-current-entry"]')!.click();
    fixture.detectChanges();

    const box = host.querySelector<HTMLInputElement>('[data-testid="addendum-attest"]')!;
    expect(box).not.toBeNull();
    expect(box.checked).toBeFalse();
    expect(host.querySelector('[data-testid="addendum-attest-hint"]')).not.toBeNull();
    box.checked = true;
    box.dispatchEvent(new Event('change'));
    page.addendumContent = 'Correction attestée';
    page.addAddendum();

    expect(encounterSpy.addAddendum.calls.mostRecent().args[1].attestAccuracy).toBeTrue();
  });

  it('QA D1131: the addendum takes focus, Escape closes only it and never drops typed text unasked', fakeAsync(() => {
    const fixture = TestBed.createComponent(EncountersComponent);
    const page = fixture.componentInstance;
    page.selectEncounter(mockEncounter({ note: entryB, noteEntries: [draftA, entryB] }));
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    document.body.appendChild(host);
    const escape = (target: Element) => {
      target.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
      fixture.detectChanges();
      tick();
      fixture.detectChanges();
    };
    try {
      host.querySelector<HTMLButtonElement>('[data-testid="addendum-current-entry"]')!.click();
      fixture.detectChanges();
      tick();
      const box = host.querySelector<HTMLTextAreaElement>('[data-testid="addendum-content"]')!;
      // Focus moves into the addendum, not to the page body.
      expect(document.activeElement).toBe(box);

      // Typed text: Escape asks, the panel stays open, the text is kept.
      page.addendumContent = 'Correction : T 38.4';
      fixture.detectChanges();
      escape(box);
      expect(page.selectedEncounter()).not.toBeNull();
      expect(page.showAddendumForm()).toBeTrue();
      expect(page.addendumContent).toBe('Correction : T 38.4');
      expect(host.querySelector('[data-testid="addendum-discard-ask"]')).not.toBeNull();
      expect(document.activeElement).toBe(host.querySelector('[data-testid="addendum-keep"]'));

      // Escape on the question goes back to the text, intact.
      escape(document.activeElement!);
      expect(host.querySelector('[data-testid="addendum-discard-ask"]')).toBeNull();
      expect(page.addendumContent).toBe('Correction : T 38.4');
      expect(document.activeElement).toBe(host.querySelector('[data-testid="addendum-content"]'));

      // Discarding is a deliberate click; the keyboard returns to the opener.
      escape(document.activeElement!);
      host.querySelector<HTMLButtonElement>('[data-testid="addendum-discard"]')!.click();
      fixture.detectChanges();
      tick();
      expect(page.showAddendumForm()).toBeFalse();
      expect(page.selectedEncounter()).not.toBeNull();
      expect(document.activeElement).toBe(
        host.querySelector('[data-testid="addendum-current-entry"]'),
      );

      // An empty addendum: Escape closes the addendum alone.
      host.querySelector<HTMLButtonElement>('[data-testid="addendum-current-entry"]')!.click();
      fixture.detectChanges();
      tick();
      escape(host.querySelector('[data-testid="addendum-content"]')!);
      expect(page.showAddendumForm()).toBeFalse();
      expect(page.selectedEncounter()).not.toBeNull();
    } finally {
      host.remove();
    }
  }));

  it('QA D831: a save that starts a new stay entry keeps the previous one listed', () => {
    encounterSpy.addNote.and.returnValue(of(entryB));
    component.selectEncounter(mockEncounter({ note: draftA }));

    component.saveStructuredNote({ subjective: 'QA R13 J1 apyrétique' } as never);

    expect(component.noteState()?.id).toBe('note-b');
    expect(component.earlierNoteEntries().map((e) => e.id)).toEqual(['note-a']);
  });

  it('status transition guards follow the encounter lifecycle', () => {
    // QA D1099: the caller is the visit's examining clinician.
    (TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>).getUserId.and.returnValue('u-doc');
    expect(
      component.canCompleteExamination(
        mockEncounter({ status: 'IN_PROGRESS', staffUserId: 'u-doc' }),
      ),
    ).toBeTrue();
    expect(component.canCompleteExamination(mockEncounter({ status: 'SCHEDULED' }))).toBeFalse();
    expect(
      component.canMarkReadyForDischarge(mockEncounter({ status: 'AWAITING_RESULTS' })),
    ).toBeTrue();
    expect(component.canMarkReadyForDischarge(mockEncounter({ status: 'COMPLETED' }))).toBeFalse();
  });

  it('QA D788: ready for discharge on a visit IN_PROGRESS is offered to the clinician only', () => {
    const auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
    auth.hasAnyRole.and.callFake((roles: string[]) => roles.includes('ROLE_RECEPTIONIST'));
    expect(
      component.canMarkReadyForDischarge(mockEncounter({ status: 'IN_PROGRESS' })),
    ).toBeFalse();
    expect(
      component.canMarkReadyForDischarge(mockEncounter({ status: 'AWAITING_RESULTS' })),
    ).toBeTrue();

    auth.hasAnyRole.and.callFake((roles: string[]) => roles.includes('ROLE_NURSE'));
    // QA D1099: the nurse is the visit's examining clinician here.
    auth.getUserId.and.returnValue('u-nurse');
    expect(
      component.canMarkReadyForDischarge(
        mockEncounter({ status: 'IN_PROGRESS', staffUserId: 'u-nurse' }),
      ),
    ).toBeTrue();
  });

  // QA D1099 (round 19): a midwife ended a doctor's examination.
  it('QA D1099: ending an examination is offered to its examining clinician only', () => {
    const auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
    auth.hasAnyRole.and.callFake((roles: string[]) => roles.includes('ROLE_MIDWIFE'));
    auth.getUserId.and.returnValue('u-mw');
    const doctorsVisit = mockEncounter({ status: 'IN_PROGRESS', staffUserId: 'u-dr' });
    expect(component.canCompleteExamination(doctorsVisit)).toBeFalse();
    expect(component.canMarkReadyForDischarge(doctorsVisit)).toBeFalse();
    auth.hasAnyRole.and.callFake((roles: string[]) => roles.includes('ROLE_DOCTOR'));
    auth.getUserId.and.returnValue('u-dr');
    expect(component.canCompleteExamination(doctorsVisit)).toBeTrue();
    expect(component.canMarkReadyForDischarge(doctorsVisit)).toBeTrue();
  });

  it('r96: without a write capability the visit is read; its steps and the coverage check are not offered', () => {
    (TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>).getUserId.and.returnValue('u-doc');
    const inProgress = mockEncounter({ status: 'IN_PROGRESS', staffUserId: 'u-doc' });
    expect(component.canCompleteExamination(inProgress)).toBeTrue();

    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    expect(component.canCompleteExamination(inProgress)).toBeFalse();
    expect(component.canCheckOut(mockEncounter({ status: 'READY_FOR_DISCHARGE' }))).toBeFalse();
    expect(
      component.canMarkReadyForDischarge(mockEncounter({ status: 'AWAITING_RESULTS' })),
    ).toBeFalse();

    component.completeExamination(inProgress);
    component.startEncounter(inProgress);
    component.markReadyForDischarge(inProgress);
    component.openCheckout(inProgress);
    component.openEligibilityDialog();
    expect(encounterSpy.completeExamination).not.toHaveBeenCalled();
    expect(encounterSpy.startEncounter).not.toHaveBeenCalled();
    expect(encounterSpy.markReadyForDischarge).not.toHaveBeenCalled();
    expect(component.checkoutEncounter()).toBeNull();
    expect(component.showEligibilityDialog()).toBeFalse();
  });

  it('r96: the desk keeps the step after results on its appointment capability', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.callFake(
      (group) => group === 'appointmentWrite',
    );
    expect(
      component.canMarkReadyForDischarge(mockEncounter({ status: 'AWAITING_RESULTS' })),
    ).toBeTrue();
    expect(component.canCheckOut(mockEncounter({ status: 'READY_FOR_DISCHARGE' }))).toBeFalse();
  });

  it('completeExamination updates the selected encounter and reloads', () => {
    component.ngOnInit();
    const updated = mockEncounter({ status: 'READY_FOR_DISCHARGE' });
    encounterSpy.completeExamination.and.returnValue(of(updated));
    encounterSpy.list.calls.reset();
    component.completeExamination(mockEncounter());
    expect(component.selectedEncounter()).toBe(updated);
    expect(encounterSpy.list).toHaveBeenCalled();
    expect(component.transitioning()).toBeFalse();
  });

  it('markReadyForDischarge handles errors without leaving the spinner on', () => {
    encounterSpy.markReadyForDischarge.and.returnValue(throwError(() => new Error('fail')));
    component.markReadyForDischarge(mockEncounter());
    expect(toastSpy.error).toHaveBeenCalled();
    expect(component.transitioning()).toBeFalse();
  });

  it('viewAvs shows the summary or a toast when none exists', () => {
    const summary = { encounterId: 'e1' } as AfterVisitSummary;
    encounterSpy.getAvs.and.returnValue(of(summary));
    component.viewAvs(mockEncounter());
    expect(component.avs()).toBe(summary);
    component.closeAvs();
    expect(component.avs()).toBeNull();

    encounterSpy.getAvs.and.returnValue(throwError(() => new Error('404')));
    component.viewAvs(mockEncounter());
    expect(toastSpy.error).toHaveBeenCalled();
    expect(component.avsLoading()).toBeFalse();
  });

  it('maps statuses to classes and types to icons', () => {
    expect(component.getStatusClass('SCHEDULED')).toBe('status-open');
    expect(component.getStatusClass('READY_FOR_DISCHARGE')).toBe('status-ready');
    expect(component.getStatusClass('CANCELLED')).toBe('status-cancelled');
    expect(component.getTypeIcon('EMERGENCY')).toBe('emergency');
    expect(component.getTypeIcon('LAB')).toBe('science');
    expect(component.getTypeIcon('UNKNOWN')).toBe('medical_services');
  });

  describe('note sign/co-sign ceremony (P3 #20)', () => {
    const note = (overrides: Partial<EncounterNoteResponse> = {}): EncounterNoteResponse =>
      ({
        id: 'n1',
        encounterId: 'e1',
        signedAt: null,
        requiresCosign: false,
        cosignedAt: null,
        ...overrides,
      }) as EncounterNoteResponse;

    it('selecting an encounter seeds the note state from its payload', () => {
      const enc = mockEncounter({ note: note({ requiresCosign: true }) });
      component.selectEncounter(enc);
      expect(component.noteState()?.requiresCosign).toBeTrue();
    });

    it('signNote replaces the note state with the ceremony response', () => {
      component.selectEncounter(mockEncounter({ note: note() }));
      encounterSpy.signNote.and.returnValue(
        of(note({ signedAt: '2026-08-22T10:00:00', signatureValue: 'a'.repeat(64) })),
      );

      component.signNote();

      expect(encounterSpy.signNote).toHaveBeenCalledWith('e1', 'n1');
      expect(component.noteState()?.signedAt).toBeTruthy();
      expect(component.signingNote()).toBeFalse();
    });

    it('sign refusal is surfaced verbatim', () => {
      component.selectEncounter(mockEncounter({ note: note() }));
      encounterSpy.signNote.and.returnValue(
        throwError(() => ({
          status: 400,
          error: { message: "Only the note's author can sign it." },
        })),
      );

      component.signNote();

      expect(toastSpy.error).toHaveBeenCalledWith("Only the note's author can sign it.");
      expect(component.signingNote()).toBeFalse();
    });

    it('cosignNote posts the ceremony and stores the co-signed state', () => {
      component.selectEncounter(
        mockEncounter({ note: note({ signedAt: '2026-08-22T09:00:00', requiresCosign: true }) }),
      );
      encounterSpy.cosignNote.and.returnValue(
        of(
          note({
            signedAt: '2026-08-22T09:00:00',
            requiresCosign: true,
            cosignedAt: '2026-08-22T11:00:00',
            cosignedByName: 'Dr Attending',
          }),
        ),
      );

      component.cosignNote();

      expect(encounterSpy.cosignNote).toHaveBeenCalledWith('e1', 'n1');
      expect(component.noteState()?.cosignedAt).toBeTruthy();
    });

    it('saveStructuredNote surfaces the signed-lock refusal verbatim', () => {
      component.selectEncounter(mockEncounter({ note: note() }));
      encounterSpy.addNote.and.returnValue(
        throwError(() => ({
          status: 400,
          error: {
            message: 'This note is signed and can no longer be edited. Append an addendum instead.',
          },
        })),
      );

      component.saveStructuredNote({ template: 'SOAP' });

      expect(toastSpy.error).toHaveBeenCalledWith(
        'This note is signed and can no longer be edited. Append an addendum instead.',
      );
    });
  });

  it('countByStatus counts loaded encounters', () => {
    component.ngOnInit();
    expect(component.countByStatus('IN_PROGRESS')).toBe(1);
    expect(component.countByStatus('COMPLETED')).toBe(1);
    expect(component.countByStatus('CANCELLED')).toBe(0);
  });

  it('selecting a patient fills the form; clearing resets it', () => {
    const patient = { id: 'p9', firstName: 'Jane', lastName: 'Roe' } as PatientResponse;
    component.selectPatient(patient);
    expect(component.form.patientId).toBe('p9');
    component.clearPatient();
    expect(component.form.patientId).toBe('');
  });

  // Product decision 2026-10-28: the certificate button matches the server:
  // any licensed physician sees it on a seen visit, nobody else does. The
  // auth stub answers as AuthService.hasAnyRole does (doctor equivalence).
  describe('certificate button by role (decision 2026-10-28)', () => {
    function signInAs(role: string): void {
      const auth = TestBed.inject(AuthService) as jasmine.SpyObj<AuthService>;
      auth.hasAnyRole.and.callFake((expected: string[]) =>
        expandRoleEquivalents([role]).some((r) => expected.includes(r)),
      );
    }

    for (const role of [
      'ROLE_DOCTOR',
      'ROLE_PHYSICIAN',
      'ROLE_SURGEON',
      'ROLE_ANESTHESIOLOGIST',
      'ROLE_RADIOLOGIST',
    ]) {
      it(`${role} is offered the certificate on a seen visit`, () => {
        signInAs(role);
        expect(component.canIssueCertificate(mockEncounter({ status: 'IN_PROGRESS' }))).toBeTrue();
      });
    }

    for (const role of [
      'ROLE_NURSE',
      'ROLE_MIDWIFE',
      'ROLE_RECEPTIONIST',
      'ROLE_HOSPITAL_ADMIN',
      'ROLE_ADMIN',
      'ROLE_PHARMACIST',
    ]) {
      it(`${role} is not offered the certificate`, () => {
        signInAs(role);
        expect(component.canIssueCertificate(mockEncounter({ status: 'IN_PROGRESS' }))).toBeFalse();
      });
    }

    it('a physician is still not offered it on a visit nobody saw', () => {
      signInAs('ROLE_SURGEON');
      expect(component.canIssueCertificate(mockEncounter({ status: 'ARRIVED' }))).toBeFalse();
    });
  });

  it('QA D1257 (round 26): an empty "Créer" names the patient with the other blank fields', () => {
    const fixture = TestBed.createComponent(EncountersComponent);
    fixture.detectChanges();
    const cmp = fixture.componentInstance;
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation(
      'en',
      { COMMON: { MISSING_REQUIRED_FIELDS: 'Missing: {{fields}}' } },
      true,
    );
    translate.use('en');
    cmp.openCreate();
    fixture.detectChanges();
    const create = fixture.nativeElement.querySelector(
      '.modal-actions .btn-primary',
    ) as HTMLButtonElement;
    create.click();
    fixture.detectChanges();
    const reason = fixture.nativeElement.querySelector('[data-testid="submit-guard-reason"]');
    expect(reason?.textContent).toContain('APPOINTMENTS.PATIENT');
    expect(reason?.textContent).toContain('ENCOUNTERS.STAFF');
  });

  it('QA D1428 class: a closed visit offers no edit and no delete', () => {
    for (const status of ['COMPLETED', 'CANCELLED', 'LEFT_WITHOUT_BEING_SEEN']) {
      expect(
        component.isClosedVisit(mockEncounter({ status: status as EncounterResponse['status'] })),
      )
        .withContext(status)
        .toBeTrue();
    }
    expect(component.isClosedVisit(mockEncounter({ status: 'IN_PROGRESS' }))).toBeFalse();
  });
});
