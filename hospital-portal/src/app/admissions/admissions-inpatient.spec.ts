import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of, throwError, EMPTY } from 'rxjs';
import { AdmissionsComponent } from './admissions';
import { DepartmentLookupService } from '../services/department-lookup.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { roleContextStub } from '../testing/role-context.stub';
import { AdmissionResponse, AdmissionService } from '../services/admission.service';
import { DischargeService } from '../services/discharge.service';
import { PrescriptionService } from '../services/prescription.service';
import { HospitalResponse, HospitalService } from '../services/hospital.service';
import { StaffService } from '../services/staff.service';
import { PatientResponse, PatientService } from '../services/patient.service';
import { ToastService } from '../core/toast.service';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { AuthService } from '../auth/auth.service';
import { BedService } from '../services/bed.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

const adm = (over: Partial<AdmissionResponse> = {}): AdmissionResponse =>
  ({
    id: 'a1',
    hospitalId: 'h1',
    patientId: 'p1',
    patientName: 'Awa Traore',
    status: 'ACTIVE',
    chiefComplaint: 'Fever',
    roomBed: '12-B',
    ...over,
  }) as AdmissionResponse;

describe('AdmissionsComponent (inpatient round 3: D153 departments and stay flows)', () => {
  let departments: jasmine.SpyObj<DepartmentLookupService>;
  let admissions: jasmine.SpyObj<AdmissionService>;
  let hospitals: jasmine.SpyObj<HospitalService>;
  let staff: jasmine.SpyObj<StaffService>;
  let patients: jasmine.SpyObj<PatientService>;
  let toast: jasmine.SpyObj<ToastService>;
  let auth: jasmine.SpyObj<AuthService>;
  let beds: jasmine.SpyObj<BedService>;
  let tabParam: string | null;

  function setup(superAdmin = false): AdmissionsComponent {
    TestBed.configureTestingModule({
      imports: [AdmissionsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: DepartmentLookupService, useValue: departments },
        { provide: AdmissionService, useValue: admissions },
        {
          provide: DischargeService,
          useValue: { summaryForEncounter: () => of(null), openAlerts: () => of([]) },
        },
        { provide: PrescriptionService, useValue: { list: () => of([]) } },
        { provide: HospitalService, useValue: hospitals },
        { provide: StaffService, useValue: staff },
        { provide: PatientService, useValue: patients },
        { provide: ToastService, useValue: toast },
        { provide: AuthService, useValue: auth },
        { provide: BedService, useValue: beds },
        { provide: HospitalScopeUrlService, useValue: { applyUrlScopeSync: () => undefined } },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { queryParamMap: convertToParamMap(tabParam ? { tab: tabParam } : {}) },
          },
        },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin,
            hospitalId: 'h1',
            roles: [superAdmin ? 'ROLE_SUPER_ADMIN' : 'ROLE_DOCTOR'],
          }),
        },
      ],
    });
    return TestBed.createComponent(AdmissionsComponent).componentInstance;
  }

  beforeEach(() => {
    tabParam = null;
    departments = jasmine.createSpyObj('DepartmentLookupService', ['getActiveDepartments']);
    departments.getActiveDepartments.and.returnValue(of([{ id: 'd1', name: 'Médecine' }]));
    admissions = jasmine.createSpyObj('AdmissionService', [
      'getAll',
      'leftInLabour',
      'create',
      'update',
      'delete',
      'discharge',
      'assignBed',
      'unassignBed',
    ]);
    admissions.leftInLabour.and.returnValue(of([]));
    admissions.getAll.and.returnValue(
      of([adm(), adm({ id: 'a2', status: 'DISCHARGED', patientName: 'Moussa Diallo' })]),
    );
    admissions.create.and.returnValue(of(adm()));
    admissions.update.and.returnValue(of(adm()));
    admissions.delete.and.returnValue(of(undefined));
    admissions.discharge.and.returnValue(of(adm()));
    admissions.assignBed.and.returnValue(of(adm({ roomBed: '3-A' })));
    admissions.unassignBed.and.returnValue(of(adm()));
    hospitals = jasmine.createSpyObj('HospitalService', ['list', 'getMyHospitalAsResponse']);
    hospitals.list.and.returnValue(of([{ id: 'h1', name: 'A' } as never, { id: 'h2' } as never]));
    hospitals.getMyHospitalAsResponse.and.returnValue(
      of({ id: 'h1', name: 'Hôpital A' } as HospitalResponse),
    );
    staff = jasmine.createSpyObj('StaffService', ['list']);
    staff.list.and.returnValue(of([]));
    patients = jasmine.createSpyObj('PatientService', ['list']);
    patients.list.and.returnValue(of([{ id: 'p1', firstName: 'Awa', lastName: 'T' } as never]));
    toast = jasmine.createSpyObj('ToastService', ['success', 'error']);
    auth = jasmine.createSpyObj('AuthService', ['getUserProfile']);
    auth.getUserProfile.and.returnValue({ staffId: 's1' } as never);
    beds = jasmine.createSpyObj('BedService', ['getAvailableBeds']);
    beds.getAvailableBeds.and.returnValue(of([{ id: 'b1' } as never]));
  });

  it('r101 follow-up: Refresh never re-reads the list while a date field on screen shows a day it refuses; a re-read after a change still does', () => {
    setup();
    const fixture = TestBed.createComponent(AdmissionsComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    // A date field of the page holding a draft it refuses (the discharge form's follow-up day).
    const field = document.createElement('input');
    field.setAttribute('data-date-field', '');
    field.setAttribute('data-date-edited', '');
    field.id = 'adm-date-draft';
    field.value = '31/02/2026';
    (fixture.nativeElement as HTMLElement).appendChild(field);
    const before = admissions.getAll.calls.count();
    c.load();
    // Refused: nothing read (a bare field stands in for the directive here, so no message is drawn).
    expect(admissions.getAll.calls.count()).toBe(before);
    c.reloadAfterChange();
    expect(admissions.getAll.calls.count()).toBe(before + 1);
    field.value = '01/02/2026';
    c.load();
    expect(admissions.getAll.calls.count()).toBe(before + 2);
  });

  it('loads the departments for a single-hospital user who never picks a hospital (D153)', () => {
    const component = setup();
    component.ngOnInit();

    component.openCreate();

    expect(component.form.hospitalId).toBe('h1');
    expect(departments.getActiveDepartments).toHaveBeenCalledWith('h1');
    expect(component.departments().length).toBe(1);
  });

  it('loads the departments when the hospital arrives after the modal opened (D153)', () => {
    hospitals.getMyHospitalAsResponse.and.returnValue(EMPTY);
    const component = setup();
    component.ngOnInit();
    component.openCreate();
    expect(departments.getActiveDepartments).not.toHaveBeenCalled();

    hospitals.getMyHospitalAsResponse.and.returnValue(
      of({ id: 'h1', name: 'A' } as HospitalResponse),
    );
    (component as unknown as { loadAssignedHospitals(): void }).loadAssignedHospitals();

    expect(departments.getActiveDepartments).toHaveBeenCalledWith('h1');
  });

  it('flags a failed department lookup and clears the list for no hospital', () => {
    const component = setup();
    departments.getActiveDepartments.and.returnValue(throwError(() => new Error('x')));
    component.onHospitalChange('h2');
    expect(component.departmentsFailed()).toBeTrue();
    expect(component.form.departmentId).toBeUndefined();
    component.loadDepartmentsFor('');
    expect(component.departmentsFailed()).toBeFalse();
    expect(component.departments()).toEqual([]);
  });

  it('lets a super-admin choose among all hospitals and honours the tab query param', () => {
    tabParam = 'discharged';
    const component = setup(true);
    component.ngOnInit();
    expect(component.hospitals().length).toBe(2);
    expect(component.hospitalLocked).toBeFalse();
    expect(component.lockedHospitalName).toBe('COMMON.NO_HOSPITAL_ASSIGNED');
    expect(component.activeTab()).toBe('discharged');
    component.setTab(component.activeTab());
    expect(component.filtered().map((a) => a.id)).toEqual(['a2']);
  });

  it('filters by tab and search term and counts by status', () => {
    const component = setup();
    component.ngOnInit();
    expect(component.lockedHospitalName).toBe('Hôpital A');
    component.setTab('admitted');
    expect(component.filtered().map((a) => a.id)).toEqual(['a1']);
    component.setTab('all');
    component.searchTerm = 'moussa';
    component.applyFilter();
    expect(component.filtered().map((a) => a.id)).toEqual(['a2']);
    expect(component.countByStatus('ACTIVE')).toBe(1);
    component.onScopeChange(null);
    expect(admissions.getAll).toHaveBeenCalledTimes(2);
  });

  it('reports a failed list load', () => {
    admissions.leftInLabour.and.returnValue(of([]));
    admissions.getAll.and.returnValue(throwError(() => new Error('x')));
    const component = setup();
    component.load();
    expect(toast.error).toHaveBeenCalled();
    expect(component.loading()).toBeFalse();
  });

  it('searches, selects and clears a patient', fakeAsync(() => {
    const component = setup();
    component.ngOnInit();
    component.onPatientQueryChange('a');
    expect(component.patientDropdownOpen()).toBeFalse();
    component.onPatientQueryChange('aw');
    tick(250);
    expect(component.patientSuggestions().length).toBe(1);
    const p = { id: 'p1', firstName: 'Awa', lastName: 'Traore' } as PatientResponse;
    expect(component.patientInitials(p)).toBe('AT');
    expect(component.patientInitials({} as PatientResponse)).toBe('?');
    component.selectPatient(p);
    expect(component.form.patientId).toBe('p1');
    component.clearPatient();
    expect(component.form.patientId).toBe('');
  }));

  it('stops the patient spinner when the search fails', fakeAsync(() => {
    patients.list.and.returnValue(throwError(() => new Error('x')));
    const component = setup();
    component.initPatientSearch();
    component.onPatientQueryChange('aw');
    tick(250);
    expect(component.patientSearchLoading()).toBeFalse();
  }));

  it('QA R117 RT-F-02: the admission time takes no later than now at the hospital, and the server refusal of a future time is said with the field name', () => {
    setup();
    // Two minutes before midnight at the hospital (UTC here): the bound is ten minutes on, the next day.
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date('2026-12-24T23:58:00Z'));
    const fixture = TestBed.createComponent(AdmissionsComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    component.openCreate();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const dayInput = host.querySelector<HTMLInputElement>(
      'input.date-time-field__date#adm-dateTime',
    )!;
    const bound = (): string | null =>
      (component as unknown as { admissionTimeMax(): string | null }).admissionTimeMax();
    // The default is now at the hospital; the field takes what the server takes: now plus its clock
    // tolerance, so 23:58 (and a ward clock a few minutes ahead) is not refused by a PC at 00:02.
    expect(component.form.admissionDateTime).toBe('2026-12-24T23:58');
    expect(bound()).toBe('2026-12-25T00:08');
    expect(dayInput.getAttribute('max')).toBe('2026-12-25');
    // Entered again later, the bound follows the clock.
    jasmine.clock().mockDate(new Date('2026-12-25T00:02:00Z'));
    dayInput.dispatchEvent(new Event('focusin', { bubbles: true }));
    expect(bound()).toBe('2026-12-25T00:12');
    jasmine.clock().uninstall();

    // A time the server finds in the future (a PC clock far ahead): its words, after the field's label.
    admissions.create.and.returnValue(
      throwError(() => ({
        status: 400,
        error: {
          error: 'Validation Failed',
          message: 'Cette heure ne peut pas être dans le futur.',
          fieldErrors: { admissionDateTime: 'Cette heure ne peut pas être dans le futur.' },
        },
      })),
    );
    component.submitForm();
    expect(toast.error).toHaveBeenCalledOnceWith('FIELD_LIMITS.FIELD_REASON');
    expect(component.saving()).toBeFalse();

    // A stay being edited shows its own time, read only: no bound to refuse it.
    component.closeModal();
    component.openEdit(adm({ admissionDateTime: '2026-10-01T10:00:00' }));
    fixture.detectChanges();
    expect(
      host
        .querySelector<HTMLInputElement>('input.date-time-field__date#adm-dateTime')!
        .getAttribute('max'),
    ).toBeNull();
  });

  it('creates and updates an admission, and reports a failed save', () => {
    const component = setup();
    component.ngOnInit();
    component.openCreate();
    component.submitForm();
    expect(admissions.create).toHaveBeenCalled();
    component.openEdit(adm({ admissionDateTime: '2026-10-01T10:00:00' }));
    expect(component.selectedPatient()?.lastName).toBe('Traore');
    // r96/r100: the hospital's zone (UTC by default), not the PC's.
    expect(component.form.admissionDateTime).toBe('2026-10-01T10:00');
    component.submitForm();
    expect(admissions.update).toHaveBeenCalledWith('a1', jasmine.any(Object));
    admissions.update.and.returnValue(throwError(() => new Error('x')));
    component.submitForm();
    expect(toast.error).toHaveBeenCalled();
    expect(component.saving()).toBeFalse();
    component.closeModal();
    expect(component.showModal()).toBeFalse();
  });

  it('deletes an admission, and reports a failed delete', () => {
    const component = setup();
    component.confirmDelete(adm());
    // QA D1381: no reason, no call.
    component.executeDelete();
    expect(admissions.delete).not.toHaveBeenCalled();
    component.deleteReason.set('  Admission en double  ');
    component.executeDelete();
    expect(admissions.delete).toHaveBeenCalledWith('a1', 'Admission en double');
    expect(component.showDeleteConfirm()).toBeFalse();
    admissions.delete.and.returnValue(throwError(() => new Error('x')));
    component.confirmDelete(adm());
    expect(component.deleteReason()).withContext('a new dialog starts blank').toBe('');
    component.deleteReason.set('Erreur de saisie');
    component.executeDelete();
    expect(component.deleting()).toBeFalse();
    expect(toast.error).toHaveBeenCalled();
  });

  it('discharges an admission, and reports a failed discharge', () => {
    const component = setup();
    component.confirmDischarge(adm());
    component.executeDischarge();
    expect(admissions.discharge).toHaveBeenCalled();
    expect(component.showDischargeModal()).toBeFalse();
    admissions.discharge.and.returnValue(throwError(() => new Error('x')));
    component.confirmDischarge(adm());
    component.executeDischarge();
    expect(component.discharging()).toBeFalse();
  });

  it('assigns and unassigns a bed, and reports failures', () => {
    const component = setup();
    component.openBedAssign(adm());
    expect(component.availableBeds().length).toBe(1);
    component.submitBedAssign();
    expect(admissions.assignBed).not.toHaveBeenCalled();
    component.selectedBedId.set('b1');
    component.submitBedAssign();
    expect(admissions.assignBed).toHaveBeenCalledWith('a1', 'b1');
    expect(component.bedAssignFor()).toBeNull();
    admissions.assignBed.and.returnValue(throwError(() => new Error('x')));
    component.openBedAssign(adm());
    component.selectedBedId.set('b1');
    component.submitBedAssign();
    expect(component.bedAssigning()).toBeFalse();
    // QA D1100: the bed is freed through its dialog, with a reason.
    component.openUnassignBed(adm());
    component.unassignReason.set('Transfert');
    component.confirmUnassignBed();
    admissions.unassignBed.and.returnValue(throwError(() => new Error('x')));
    // QA D1100: the bed is freed through its dialog, with a reason.
    component.openUnassignBed(adm());
    component.unassignReason.set('Transfert');
    component.confirmUnassignBed();
    beds.getAvailableBeds.and.returnValue(throwError(() => new Error('x')));
    component.openBedAssign(adm());
    expect(component.bedsLoading()).toBeFalse();
    expect(toast.error).toHaveBeenCalledTimes(3);
  });

  it('opens the order-set picker only with an ordering clinician', () => {
    const component = setup();
    component.openOrderSetPicker(adm({ id: '' }));
    expect(component.orderSetPicker()).toBeNull();
    component.openOrderSetPicker(adm());
    expect(component.orderSetPicker()?.orderingStaffId).toBe('s1');
    component.closeOrderSetPicker();
    expect(component.orderSetPicker()).toBeNull();
    auth.getUserProfile.and.returnValue(null as never);
    component.openOrderSetPicker(adm());
    expect(toast.error).toHaveBeenCalled();
    component.onOrderSetApplied({
      prescriptionIds: ['x'],
      labOrderIds: [],
      imagingOrderIds: [],
      skippedItemCount: 0,
    } as never);
    expect(toast.success).toHaveBeenCalled();
  });

  it('maps status and acuity classes and labels', () => {
    const component = setup();
    const statuses = ['ACTIVE', 'DISCHARGED', 'PENDING', 'TRANSFERRED', 'X'];
    expect(statuses.map((s) => component.getStatusClass(s))).toEqual([
      'status-admitted',
      'status-discharged',
      'status-pending',
      'status-transferred',
      '',
    ]);
    const levels = ['LEVEL_5_CRITICAL', 'LEVEL_4_SEVERE', 'LEVEL_3_MAJOR', 'LEVEL_1_MINIMAL'];
    expect(levels.map((l) => component.getAcuityClass(l))).toEqual([
      'acuity-critical',
      'acuity-high',
      'acuity-moderate',
      'acuity-low',
    ]);
    expect(Object.keys(component.acuityLabel).length).toBe(5);
  });

  it('re-test of R117-I-01: an open stay whose patient left in labour for another hospital is flagged in the list; a closed one is not', () => {
    admissions.leftInLabour.and.returnValue(
      of([
        {
          admissionId: 'a1',
          patientId: 'p1',
          destinationHospitalName: 'Hôpital B',
          leftAt: '2026-08-20T09:00:00',
          handedOver: true,
          bedHeld: true,
        },
        // A row for a stay that is closed by the time the list is read is not shown as one to close.
        {
          admissionId: 'a2',
          patientId: 'p2',
          destinationHospitalName: 'Hôpital B',
          leftAt: '2026-08-20T09:00:00',
          handedOver: false,
          bedHeld: false,
        },
      ]),
    );
    setup();
    const fixture = TestBed.createComponent(AdmissionsComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;

    const flag = el.querySelector('[data-testid="admission-left-in-labour-a1"]');
    expect(flag?.textContent).toContain('ADMISSIONS.LEFT_IN_LABOUR.TRANSFERRED');
    expect(flag?.textContent).toContain('ADMISSIONS.LEFT_IN_LABOUR.TO_CLOSE');
    expect(el.querySelector('[data-testid="admission-left-in-labour-a2"]')).toBeNull();
    expect(el.querySelectorAll('.stay-left-flag').length).toBe(1);
  });

  const leftRow = {
    admissionId: 'a1',
    patientId: 'p1',
    destinationHospitalName: 'Centre de Santé Test Koulga — FICTIF',
    leftAt: '2026-08-20T09:00:00',
    handedOver: true,
    bedHeld: true,
  };

  for (const globalView of [false, true]) {
    it(`QA R117 RT-F-01: the note of a stay left in labour is a row of its own across every column, never inside the name cell (global view: ${globalView})`, () => {
      admissions.leftInLabour.and.returnValue(of([leftRow]));
      setup(globalView);
      if (globalView) TestBed.inject(RoleContextService).enableGlobalView();
      const fixture = TestBed.createComponent(AdmissionsComponent);
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;

      const flag = el.querySelector<HTMLElement>('[data-testid="admission-left-in-labour-a1"]')!;
      const cell = flag.closest('td')!;
      const row = cell.closest('tr')!;
      const headers = el.querySelectorAll('.data-table thead th').length;
      // Its own row, one cell, as wide as the table has columns (the hospital and actions columns come and go).
      expect(row.classList).toContain('stay-left-row');
      expect(row.cells.length).toBe(1);
      expect(cell.colSpan).toBe(headers);
      // Each view has its own set of columns: the global view adds the hospital and has no action to offer.
      const headerText = el.querySelector('.data-table thead')!.textContent ?? '';
      expect(headerText.includes('HOSPITAL_SCOPE.HOSPITAL_COLUMN')).toBe(globalView);
      expect(headerText.includes('COMMON.ACTIONS')).toBe(!globalView);
      expect(headers).toBe(8);
      // Right under the stay it is about, which holds no note in any of its own cells.
      const stayRow = row.previousElementSibling as HTMLTableRowElement;
      expect(stayRow.classList).toContain('data-row');
      expect(stayRow.classList).toContain('has-stay-left-note');
      expect(stayRow.textContent).toContain('Awa Traore');
      expect(stayRow.querySelector('.stay-left-flag')).toBeNull();
      // Read alone (a screen reader, a phone's card), the note still says whose stay it is.
      expect(flag.querySelector('.sr-only')?.textContent).toContain('Awa Traore');
      // The stay with no such note is an ordinary row.
      expect(el.querySelectorAll('tr.has-stay-left-note').length).toBe(1);
      expect(el.querySelectorAll('tr.stay-left-row').length).toBe(1);
    });
  }

  it('QA R117 RT-F-01: on a laptop-wide list the note takes the width on screen, not a column 89 px wide', () => {
    admissions.leftInLabour.and.returnValue(of([leftRow]));
    setup();
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      ADMISSIONS: {
        LEFT_IN_LABOUR: {
          TRANSFERRED: 'Transférée en travail à {{hospital}}',
          TO_CLOSE: 'séjour toujours ouvert ici : un médecin doit prononcer la sortie',
        },
      },
    });
    translate.use('fr');
    const fixture = TestBed.createComponent(AdmissionsComponent);
    const host = fixture.nativeElement as HTMLElement;
    host.style.display = 'block';
    fixture.detectChanges();
    const flag = host.querySelector<HTMLElement>('[data-testid="admission-left-in-labour-a1"]')!;
    // The glyph font is not loaded in a test: its ligature name would be measured as text.
    flag.querySelector<HTMLElement>('.material-symbols-outlined')!.style.display = 'none';
    const scroller = host.querySelector<HTMLElement>('.data-table')!;

    // The list's width at 1024, 1280 (where it was 89 px wide and 490 px tall), 1366 and 1440.
    for (const width of [560, 746, 830, 1100]) {
      host.style.width = `${width}px`;
      const visible = scroller.getBoundingClientRect();
      const box = flag.getBoundingClientRect();
      const words = 'séjour toujours ouvert ici : un médecin doit prononcer la sortie';
      expect(flag.textContent).withContext(`${width}px`).toContain(words);
      // As wide as its sentence needs, up to the width on screen: a few lines at most, never a column.
      expect(box.width)
        .withContext(`width at ${width}px`)
        .toBeGreaterThan(Math.min(visible.width, 600) * 0.8);
      expect(box.height).withContext(`height at ${width}px`).toBeLessThan(90);
      // And all of it on screen, although the table is wider than its scroller.
      expect(box.left).withContext(`left at ${width}px`).toBeGreaterThanOrEqual(visible.left);
      expect(box.right)
        .withContext(`right at ${width}px`)
        .toBeLessThanOrEqual(visible.right + 1);
    }
  });
  it('debt of #1802: a destination written without a space stays inside the note', () => {
    admissions.leftInLabour.and.returnValue(
      of([{ ...leftRow, destinationHospitalName: 'CentreHospitalierUniversitaire'.repeat(6) }]),
    );
    setup();
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      ADMISSIONS: { LEFT_IN_LABOUR: { TRANSFERRED: 'Transférée en travail vers {{hospital}}' } },
    });
    translate.use('fr');
    const fixture = TestBed.createComponent(AdmissionsComponent);
    const host = fixture.nativeElement as HTMLElement;
    host.style.display = 'block';
    host.style.width = '560px';
    fixture.detectChanges();
    const flag = host.querySelector<HTMLElement>('[data-testid="admission-left-in-labour-a1"]')!;
    flag.querySelector<HTMLElement>('.material-symbols-outlined')!.style.display = 'none';
    const text = flag.querySelector<HTMLElement>('.stay-left-text')!;
    const visible = host.querySelector<HTMLElement>('.data-table')!.getBoundingClientRect();

    expect(text.textContent).toContain('CentreHospitalierUniversitaire');
    // The sentence ends where the note ends, and the note where the list does.
    expect(text.getBoundingClientRect().right).toBeLessThanOrEqual(
      flag.getBoundingClientRect().right,
    );
    expect(flag.getBoundingClientRect().right).toBeLessThanOrEqual(visible.right + 1);
  });
});
