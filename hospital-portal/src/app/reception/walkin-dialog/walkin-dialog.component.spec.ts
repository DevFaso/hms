import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { WalkInDialogComponent } from './walkin-dialog.component';
import { SUBLINE_AWA, SUBLINE_FATIMATA } from '../../testing/patient-subline.fixtures';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { PatientService } from '../../services/patient.service';
import { StaffService } from '../../services/staff.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { of, throwError } from 'rxjs';
import { displayTimeZone } from '../../shared/hospital-clock';

import { LocalDayService } from '../../shared/local-day.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('WalkInDialogComponent', () => {
  let component: WalkInDialogComponent;
  let fixture: ComponentFixture<WalkInDialogComponent>;

  const mockPatientService = { list: (_hospitalId?: string, _q?: string) => of([]) };
  const mockStaffService = { list: () => of([]) };
  /** The request scope (X-Hospital-Id): the chip's hospital for a super-admin. */
  let requestScope: string | null = 'h1';
  const mockRoleCtx = { activeHospitalId: 'h1', effectiveHospitalIdForRequest: () => requestScope };
  const mockToastService = {
    success: jasmine.createSpy('success'),
    error: jasmine.createSpy('error'),
    warning: jasmine.createSpy('warning'),
  };

  beforeEach(async () => {
    requestScope = 'h1';
    await TestBed.configureTestingModule({
      imports: [WalkInDialogComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PatientService, useValue: mockPatientService },
        { provide: StaffService, useValue: mockStaffService },
        { provide: RoleContextService, useValue: mockRoleCtx },
        { provide: ToastService, useValue: mockToastService },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(WalkInDialogComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('waits for the open visit lookup before submitting', () => {
    const http = TestBed.inject(HttpTestingController);
    component.selectPatient({ id: 'patient-1' } as never);
    const lookup = http.expectOne('/reception/patients/patient-1/open-visit');
    component.selectedStaff.set({ id: 'staff-1' } as never);
    component.departmentId.set('department-1');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.btn-primary').disabled).toBeTrue();
    component.submit();
    http.expectNone('/encounters');
    lookup.flush(null);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.btn-primary').disabled).toBeFalse();
    component.submit();
    http.expectOne('/encounters').flush({});
  });

  it('shows the server open visit and still permits a walk-in', () => {
    const http = TestBed.inject(HttpTestingController);
    component.selectPatient({ id: 'patient-1' } as never);
    http.expectOne('/reception/patients/patient-1/open-visit').flush({
      encounterDate: '2026-12-01T09:00:00',
      departmentName: 'Department A',
    });
    component.selectedStaff.set({ id: 'staff-1' } as never);
    component.departmentId.set('department-1');
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="walkin-open-visit"]').textContent,
    ).toContain('Department A');
    component.submit();
    http.expectOne('/encounters').flush({});
  });

  it('R103-02: says the same type, department and day will be refused, and words an admission as one', () => {
    const http = TestBed.inject(HttpTestingController);
    component.selectPatient({ id: 'patient-1' } as never);
    const now = new Date();
    const pad = (n: number) => String(n).padStart(2, '0');
    const today = `${now.getUTCFullYear()}-${pad(now.getUTCMonth() + 1)}-${pad(now.getUTCDate())}T${pad(now.getUTCHours())}:00:00`;
    http.expectOne('/reception/patients/patient-1/open-visit').flush({
      encounterDate: today,
      departmentName: 'Department A',
      departmentId: 'department-1',
      encounterType: 'OUTPATIENT',
      status: 'ARRIVED',
    });
    component.departmentId.set('department-1');
    component.encounterType.set('OUTPATIENT');
    expect(component.openVisitMessageKey()).toBe('RECEPTION.OPEN_VISIT_DUPLICATE_WARNING');

    component.encounterType.set('CONSULTATION');
    expect(component.openVisitMessageKey()).toBe('RECEPTION.OPEN_VISIT_WARNING');
    component.encounterType.set('OUTPATIENT');
    component.departmentId.set('department-2');
    expect(component.openVisitMessageKey()).toBe('RECEPTION.OPEN_VISIT_WARNING');

    component.openVisit.set({
      encounterDate: today,
      departmentName: 'Ward',
      departmentId: 'department-9',
      encounterType: 'INPATIENT',
      status: 'IN_PROGRESS',
    });
    expect(component.openVisitMessageKey()).toBe('RECEPTION.OPEN_VISIT_ADMISSION_WARNING');
  });

  it('R103-02: the same-day rule is the UTC calendar day, either side of 00:00 UTC', () => {
    jasmine.clock().install();
    try {
      // The message is a computed: a fresh visit object makes it read the mocked clock again.
      const visit = () => ({
        encounterDate: '2026-12-16T00:05:00',
        departmentName: 'Department A',
        departmentId: 'department-1',
        encounterType: 'OUTPATIENT',
        status: 'ARRIVED',
      });
      component.departmentId.set('department-1');
      component.encounterType.set('OUTPATIENT');

      jasmine.clock().mockDate(new Date('2026-12-15T23:55:00Z'));
      component.openVisit.set(visit());
      expect(component.openVisitMessageKey()).toBe('RECEPTION.OPEN_VISIT_WARNING');

      jasmine.clock().mockDate(new Date('2026-12-16T00:10:00Z'));
      component.openVisit.set(visit());
      expect(component.openVisitMessageKey()).toBe('RECEPTION.OPEN_VISIT_DUPLICATE_WARNING');
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('day change: a dialog left open across 00:00 UTC updates the warning without a new visit', () => {
    jasmine.clock().install();
    try {
      jasmine.clock().mockDate(new Date('2026-12-15T23:55:00Z'));
      TestBed.inject(LocalDayService).refresh();
      component.departmentId.set('department-1');
      component.encounterType.set('OUTPATIENT');
      component.openVisit.set({
        encounterDate: '2026-12-16T00:05:00',
        departmentName: 'Department A',
        departmentId: 'department-1',
        encounterType: 'OUTPATIENT',
        status: 'ARRIVED',
      });
      expect(component.openVisitMessageKey()).toBe('RECEPTION.OPEN_VISIT_WARNING');
      // The same visit object, read again: only the UTC day moved.
      jasmine.clock().mockDate(new Date('2026-12-16T00:10:00Z'));
      // What the minute check, a return to the tab or any date field does: the shared clock is read.
      TestBed.inject(LocalDayService).refresh();
      expect(component.openVisitMessageKey()).toBe('RECEPTION.OPEN_VISIT_DUPLICATE_WARNING');
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('R103-01: the provider list finds "Médecin" typed without the accent', () => {
    component.allStaff.set([
      { id: 's1', name: 'Dr Médecin Traoré' },
      { id: 's2', name: 'Other' },
    ] as never);
    component.staffQuery.set('medecin');
    expect(component.filteredStaff().map((s) => s.id)).toEqual(['s1']);
  });

  it('says when the visit check fails and still permits a walk-in', () => {
    const http = TestBed.inject(HttpTestingController);
    component.selectPatient({ id: 'patient-1' } as never);
    http.expectOne('/reception/patients/patient-1/open-visit').flush(null, {
      status: 503,
      statusText: 'Unavailable',
    });
    component.selectedStaff.set({ id: 'staff-1' } as never);
    component.departmentId.set('department-1');
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="walkin-open-visit-error"]'),
    ).not.toBeNull();
    component.submit();
    http.expectOne('/encounters').flush({});
  });

  it('shows the server warning returned on creation if the earlier check was not completed', () => {
    const http = TestBed.inject(HttpTestingController);
    component.selectedPatient.set({ id: 'patient-1' } as never);
    component.selectedStaff.set({ id: 'staff-1' } as never);
    component.departmentId.set('department-1');
    component.submit();
    http.expectOne('/encounters').flush({
      existingOpenVisit: { encounterDate: '2026-12-01T09:00:00', departmentName: 'Department A' },
    });
    expect(mockToastService.warning).toHaveBeenCalledWith(jasmine.stringMatching('Department A'));
  });

  it('formats the creation warning in the hospital zone', () => {
    displayTimeZone.set('America/New_York');
    const http = TestBed.inject(HttpTestingController);
    component.selectedPatient.set({ id: 'patient-1' } as never);
    component.selectedStaff.set({ id: 'staff-1' } as never);
    component.departmentId.set('department-1');
    component.submit();
    http.expectOne('/encounters').flush({
      existingOpenVisit: { encounterDate: '2026-12-02T01:00:00', departmentName: 'Department A' },
    });
    expect(mockToastService.warning).toHaveBeenCalledWith(jasmine.stringMatching('Dec 1, 2026'));
    displayTimeZone.set('Africa/Ouagadougou');
  });

  it('does not show an earlier response after the same patient is selected again', () => {
    const http = TestBed.inject(HttpTestingController);
    component.selectPatient({ id: 'patient-1' } as never);
    const oldRequest = http.expectOne('/reception/patients/patient-1/open-visit');
    component.selectPatient({ id: 'patient-1' } as never);
    const currentRequest = http.expectOne('/reception/patients/patient-1/open-visit');
    currentRequest.flush(null, { status: 204, statusText: 'No Content' });
    oldRequest.flush({ encounterDate: '2026-12-01T09:00:00', departmentName: 'Department A' });
    expect(component.openVisit()).toBeNull();
  });

  it('describes patient search with the word-prefix hint', () => {
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('#walkin-patient-search-help')?.textContent).toContain(
      'COMMON.NAME_WORD_PREFIX_HINT',
    );
    expect(root.querySelector('#patientSearch')?.getAttribute('aria-describedby')).toBe(
      'walkin-patient-search-help',
    );
  });

  it('should default encounter type to OUTPATIENT', () => {
    expect(component.encounterType()).toBe('OUTPATIENT');
  });

  it('should select patient', () => {
    const patient = { id: 'p1', firstName: 'Jane', lastName: 'Doe', mrn: 'MRN-1' } as any;
    component.selectPatient(patient);
    expect(component.selectedPatient()).toEqual(patient);
    expect(component.patientQuery()).toBe('Jane Doe');
  });

  // QA D912: the selected-patient badge named the patient but not the MRN.
  it('names the patient by MRN in the results and the selected badge (QA D912)', () => {
    const host = fixture.nativeElement as HTMLElement;
    component.patientResults.set([SUBLINE_AWA, SUBLINE_FATIMATA]);
    fixture.detectChanges();
    const metas = Array.from(host.querySelectorAll('.autocomplete-list .result-meta')).map((m) =>
      m.textContent?.trim(),
    );
    expect(metas).toEqual(['CHW2572', 'CHW1444']);

    component.selectPatient(SUBLINE_FATIMATA);
    fixture.detectChanges();
    expect(host.querySelector('.selected-badge .result-meta')?.textContent?.trim()).toBe('CHW1444');
  });

  // QA D912 (#967 review): a super-admin whose home hospital is h1 but whose
  // scope chip picked hB searched h1's patients and registered the walk-in there.
  it("searches and registers at the scope chip's hospital (QA D912)", fakeAsync(() => {
    requestScope = 'hB';
    const listSpy = spyOn(mockPatientService, 'list').and.callThrough();
    const scoped = TestBed.createComponent(WalkInDialogComponent);
    const dialog = scoped.componentInstance;
    scoped.detectChanges();

    dialog.onPatientQueryChange('kab');
    tick(350);
    expect(listSpy).toHaveBeenCalledWith('hB', 'kab');

    const httpMock = TestBed.inject(HttpTestingController);
    httpMock.match('/departments').forEach((r) => r.flush([]));
    dialog.selectedPatient.set(SUBLINE_AWA);
    dialog.selectedStaff.set({ id: 's1', name: 'Nurse_B' } as never);
    dialog.departmentId.set('d1');
    dialog.submit();
    const req = httpMock.expectOne('/encounters');
    expect(req.request.body.hospitalId).toBe('hB');
    req.flush({});
  }));

  it('should select staff', () => {
    const staff = { id: 's1', name: 'Dr. Smith', departmentName: 'Cardio' } as any;
    component.selectStaff(staff);
    expect(component.selectedStaff()).toEqual(staff);
    expect(component.staffQuery()).toBe('Dr. Smith');
  });

  it('should emit dismissed', () => {
    spyOn(component.dismissed, 'emit');
    component.dismissed.emit();
    expect(component.dismissed.emit).toHaveBeenCalled();
  });

  // ── The 400 the front desk actually hit ─────────────────────────────
  //
  // EncounterRequestDTO.departmentId is @NotNull and this dialog never
  // collected one, so POST /encounters returned
  // {"departmentId":"must not be null"} every single time — walk-in
  // registration had never worked. None of the tests above noticed because
  // none of them looked at the request body.

  it('sends a departmentId, without which the backend rejects every walk-in', () => {
    const httpMock = TestBed.inject(HttpTestingController);
    httpMock.match('/departments').forEach((r) => r.flush([{ id: 'd1', name: 'Emergency' }]));

    component.selectedPatient.set({ id: 'p1', firstName: 'Karim', lastName: 'Porgo' } as never);
    component.selectedStaff.set({ id: 's1', name: 'Nurse_B' } as never);
    component.departmentId.set('d1');

    component.submit();

    const req = httpMock.expectOne('/encounters');
    expect(req.request.body.departmentId).toBe('d1');
    expect(req.request.body.patientId).toBe('p1');
    req.flush({});
  });

  it('refuses to submit without a department rather than letting the server 400', () => {
    const httpMock = TestBed.inject(HttpTestingController);
    httpMock.match('/departments').forEach((r) => r.flush([]));

    component.selectedPatient.set({ id: 'p1', firstName: 'Karim', lastName: 'Porgo' } as never);
    component.selectedStaff.set({ id: 's1', name: 'Nurse_B' } as never);
    component.departmentId.set('');

    component.submit();

    httpMock.expectNone('/encounters');
    expect(mockToastService.error).toHaveBeenCalled();
  });

  it('pre-fills the department from the chosen provider', () => {
    const httpMock = TestBed.inject(HttpTestingController);
    httpMock.match('/departments').forEach((r) => r.flush([{ id: 'd9', name: 'Maternity' }]));

    component.selectStaff({ id: 's1', name: 'Nurse_B', departmentId: 'd9' } as never);

    expect(component.departmentId()).toBe('d9');
  });

  it('does not overwrite a department the receptionist already chose', () => {
    // Picking a provider afterwards must not silently reroute the patient to
    // a different queue.
    const httpMock = TestBed.inject(HttpTestingController);
    httpMock.match('/departments').forEach((r) => r.flush([]));

    component.departmentId.set('chosen-by-hand');
    component.selectStaff({ id: 's1', name: 'Nurse_B', departmentId: 'd9' } as never);

    expect(component.departmentId()).toBe('chosen-by-hand');
  });

  it('degrades to an empty department list rather than breaking the dialog', () => {
    // A failed /departments load must not leave the receptionist staring at
    // a dialog that cannot be submitted with no explanation — the field
    // renders empty and the required-check gives them the message.
    const httpMock = TestBed.inject(HttpTestingController);
    httpMock
      .match('/departments')
      .forEach((r) => r.flush('nope', { status: 500, statusText: 'Server Error' }));

    expect(component.departments()).toEqual([]);
  });

  it('offers only departments represented by clinical providers', () => {
    component.allStaff.set([
      { id: 's1', name: 'Clinician', departmentId: 'clinical', hospitalId: 'h1' } as never,
    ]);
    TestBed.inject(HttpTestingController)
      .expectOne('/departments')
      .flush([
        { id: 'clinical', name: 'Clinical service' },
        { id: 'admin', name: 'Administration' },
        { id: 'pharmacy', name: 'Pharmacy' },
      ]);
    expect(component.departments()).toEqual([{ id: 'clinical', name: 'Clinical service' }]);
  });

  it('offers the full list with a notice when the staff lookup fails', () => {
    spyOn(mockStaffService, 'list').and.returnValue(throwError(() => new Error('unavailable')));
    component.ngOnInit();
    TestBed.inject(HttpTestingController)
      .match('/departments')
      .forEach((req) =>
        req.flush([
          { id: 'emergency', name: 'Emergency' },
          { id: 'admin', name: 'Administration' },
        ]),
      );
    fixture.detectChanges();
    expect(component.departments().map((department) => department.id)).toEqual([
      'emergency',
      'admin',
    ]);
    expect(
      fixture.nativeElement.querySelector('[data-testid="walkin-all-departments-hint"]'),
    ).not.toBeNull();
  });

  it('does not discard providers when there is no selected hospital', () => {
    requestScope = null;
    component.allStaff.set([
      { id: 's1', name: 'Clinician', departmentId: 'clinical', hospitalId: 'h1' } as never,
    ]);
    TestBed.inject(HttpTestingController)
      .expectOne('/departments')
      .flush([
        { id: 'clinical', name: 'Clinical service' },
        { id: 'admin', name: 'Administration' },
      ]);
    expect(component.departments()).toEqual([{ id: 'clinical', name: 'Clinical service' }]);
  });

  it('retains the selected department and makes an unstaffed emergency service reachable', () => {
    component.allStaff.set([
      { id: 's1', name: 'Clinician', departmentId: 'clinical', hospitalId: 'h1' } as never,
    ]);
    TestBed.inject(HttpTestingController)
      .expectOne('/departments')
      .flush([
        { id: 'clinical', name: 'Clinical service' },
        { id: 'chosen', name: 'Previously selected' },
        { id: 'emergency', name: 'Emergency' },
      ]);
    component.departmentId.set('chosen');
    fixture.detectChanges();
    expect(component.departments().map((department) => department.id)).toEqual([
      'clinical',
      'chosen',
    ]);
    fixture.nativeElement.querySelector('[data-testid="walkin-show-all-departments"]').click();
    fixture.detectChanges();
    expect(component.departments().map((department) => department.id)).toEqual([
      'clinical',
      'chosen',
      'emergency',
    ]);
    expect(
      fixture.nativeElement.querySelector('[data-testid="walkin-all-departments-hint"]'),
    ).not.toBeNull();
  });

  it('retains the provider’s prefilled department while the department list is unavailable', () => {
    component.selectStaff({
      id: 's1',
      name: 'Clinician',
      departmentId: 'clinical',
      departmentName: 'Clinical service',
    } as never);
    expect(component.departments()).toEqual([{ id: 'clinical', name: 'Clinical service' }]);
    expect(component.departmentId()).toBe('clinical');
  });

  it('keeps a fallback selection visible when the staff lookup completes later', () => {
    TestBed.inject(HttpTestingController)
      .expectOne('/departments')
      .flush([
        { id: 'clinical', name: 'Clinical service' },
        { id: 'emergency', name: 'Emergency' },
      ]);
    component.departmentId.set('emergency');
    component.allStaff.set([
      { id: 's1', name: 'Clinician', departmentId: 'clinical', hospitalId: 'h1' } as never,
    ]);
    fixture.detectChanges();
    expect(component.departments().map((department) => department.id)).toEqual([
      'clinical',
      'emergency',
    ]);
    expect(
      fixture.nativeElement.querySelector('[data-testid="walkin-all-departments-hint"]'),
    ).not.toBeNull();
  });

  it('QA D944: the "Motif principal" travels as the chief complaint', () => {
    const httpMock = TestBed.inject(HttpTestingController);
    httpMock.match('/departments').forEach((r) => r.flush([]));
    component.selectedPatient.set({ id: 'p1', firstName: 'Aïcha', lastName: 'Kaboré' } as never);
    component.selectedStaff.set({ id: 's1', name: 'Dr' } as never);
    component.departmentId.set('d1');
    component.notes.set('  Fièvre depuis 2 jours, toux ');
    component.submit();
    const req = httpMock.expectOne('/encounters');
    expect(req.request.body.chiefComplaint).toBe('Fièvre depuis 2 jours, toux');
    expect(req.request.body.notes).toBeUndefined();
    req.flush({});
  });

  it('QA D988: the clear buttons are named, not announced as "close"', () => {
    component.selectedPatient.set({ id: 'p1', firstName: 'A', lastName: 'B' } as never);
    component.selectedStaff.set({ id: 's1', name: 'Dr' } as never);
    fixture.detectChanges();
    const clear = (fixture.nativeElement as HTMLElement).querySelectorAll('.clear-btn');
    expect(clear.length).toBe(2);
    clear.forEach((b) => expect(b.getAttribute('aria-label')).toBeTruthy());
  });

  it('QA D1259: Escape over the provider list hides the list, not the dialog; typing shows it again', () => {
    component.allStaff.set([{ id: 's1', name: 'Dr Issouf', departmentName: 'Cardio' } as never]);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const dismissed = spyOn(component.dismissed, 'emit');
    const input = el.querySelector('#staffSearch')!;
    // QA R117-I-06: closed until the provider field is entered.
    expect(component.staffListShown()).toBeFalse();
    input.dispatchEvent(new Event('focus'));
    fixture.detectChanges();
    expect(component.staffListShown()).toBeTrue();
    input.dispatchEvent(
      new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }),
    );
    fixture.detectChanges();
    expect(component.staffListShown()).toBeFalse();
    expect(dismissed).not.toHaveBeenCalled();
    component.onStaffQueryChange('Iss');
    expect(component.staffListShown()).toBeTrue();
  });

  it('QA R117-I-06: the provider list stays closed while the patient is searched', () => {
    component.allStaff.set([{ id: 's1', name: 'Dr Issouf', departmentName: 'Cardio' } as never]);
    fixture.detectChanges();
    expect(component.staffListShown()).toBeFalse();
    (fixture.nativeElement as HTMLElement)
      .querySelector('#staffSearch')!
      .dispatchEvent(new Event('focus'));
    expect(component.staffListShown()).toBeTrue();
    component.onPatientQueryChange('Aï');
    expect(component.staffListShown()).withContext('not over the patient results').toBeFalse();
  });
});
