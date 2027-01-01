import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';

import { ConsultationsComponent } from './consultations';
import {
  ConsultationService,
  ConsultationResponse,
  ConsultationStats,
  ConsultationStatus,
} from '../services/consultation.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import { StaffService, StaffResponse } from '../services/staff.service';
import { ToastService } from '../core/toast.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { RoleContextStub, roleContextStub } from '../testing/role-context.stub';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import {
  EXPECTED_PICKER_SUBLINES,
  renderPickerSublines,
} from '../testing/patient-subline.fixtures';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function mockConsult(overrides: Partial<ConsultationResponse> = {}): ConsultationResponse {
  return {
    id: 'c1',
    patientId: 'p1',
    patientName: 'John Doe',
    hospitalId: 'h1',
    consultationType: 'OUTPATIENT_CONSULT',
    specialtyRequested: 'Cardiology',
    reasonForConsult: 'Chest pain',
    urgency: 'ROUTINE',
    status: 'REQUESTED',
    requestedAt: '2026-08-10T08:00:00',
    ...overrides,
  } as ConsultationResponse;
}

describe('ConsultationsComponent', () => {
  let component: ConsultationsComponent;
  let consultSpy: jasmine.SpyObj<ConsultationService>;
  let staffSpy: jasmine.SpyObj<StaffService>;
  let toastSpy: jasmine.SpyObj<ToastService>;
  let roleCtx: RoleContextStub;

  beforeEach(async () => {
    consultSpy = jasmine.createSpyObj('ConsultationService', [
      'getAll',
      'getMine',
      'getOverdue',
      'getStats',
      'create',
      'cancel',
      'assign',
      'reassign',
      'schedule',
      'acknowledge',
      'start',
      'complete',
      'decline',
    ]);
    consultSpy.getAll.and.returnValue(
      of([
        mockConsult(),
        mockConsult({ id: 'c2', status: 'IN_PROGRESS' }),
        mockConsult({ id: 'c3', status: 'COMPLETED' }),
      ]),
    );
    consultSpy.getStats.and.returnValue(
      of({ total: 3, requested: 1, active: 1, completed: 1, overdue: 0 } as ConsultationStats),
    );
    staffSpy = jasmine.createSpyObj('StaffService', ['list']);
    staffSpy.list.and.returnValue(
      of([
        {
          id: 'st1',
          name: 'Dr A',
          active: true,
          roleCode: 'ROLE_DOCTOR',
          specialization: 'Cardiology',
        } as StaffResponse,
        { id: 'st2', name: 'Dr B', active: false, roleCode: 'ROLE_DOCTOR' } as StaffResponse,
        // QA D122: a receptionist is never offered as a consultant.
        { id: 'st3', name: 'Desk', active: true, roleCode: 'ROLE_RECEPTIONIST' } as StaffResponse,
        // QA D715: nor is a nurse or a midwife: the consultant must be a doctor.
        { id: 'st4', name: 'Nurse N', active: true, roleCode: 'ROLE_NURSE' } as StaffResponse,
        { id: 'st5', name: 'Midwife M', active: true, roleCode: 'ROLE_MIDWIFE' } as StaffResponse,
      ]),
    );
    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error']);
    const hospitalSpy = jasmine.createSpyObj('HospitalService', [
      'list',
      'getMyHospitalAsResponse',
    ]);
    hospitalSpy.getMyHospitalAsResponse.and.returnValue(
      of({ id: 'h1', name: 'City Hospital' } as HospitalResponse),
    );
    const patientSpy = jasmine.createSpyObj('PatientService', ['list']);
    patientSpy.list.and.returnValue(of([]));
    const scopeUrlSpy = jasmine.createSpyObj('HospitalScopeUrlService', ['applyUrlScopeSync']);
    // The shared stub, not a hand-rolled object: it is signal-backed, so a
    // test can move the roles with `set()`, and it carries the scope
    // accessors (hasHospitalScope, effectiveHospitalIdForRequest) this page
    // reads.
    roleCtx = roleContextStub({
      superAdmin: false,
      hospitalId: 'h1',
      roles: ['ROLE_DOCTOR'],
    });

    await TestBed.configureTestingModule({
      imports: [ConsultationsComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: ConsultationService, useValue: consultSpy },
        { provide: HospitalService, useValue: hospitalSpy },
        { provide: PatientService, useValue: patientSpy },
        { provide: StaffService, useValue: staffSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: RoleContextService, useValue: roleCtx },
        { provide: HospitalScopeUrlService, useValue: scopeUrlSpy },
        { provide: ActivatedRoute, useValue: { snapshot: { queryParamMap: new Map() } } },
      ],
    }).compileComponents();

    component = TestBed.createComponent(ConsultationsComponent).componentInstance;
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('loads consultations and stats on init', () => {
    component.ngOnInit();
    expect(consultSpy.getAll).toHaveBeenCalled();
    expect(consultSpy.getStats).toHaveBeenCalled();
    expect(component.consultations().length).toBe(3);
    expect(component.loading()).toBeFalse();
    expect(component.stats()?.total).toBe(3);
  });

  it('mine and overdue tabs use their dedicated endpoints', () => {
    consultSpy.getMine.and.returnValue(of([mockConsult({ id: 'm1' })]));
    consultSpy.getOverdue.and.returnValue(of([]));
    component.setTab('mine');
    expect(consultSpy.getMine).toHaveBeenCalled();
    expect(component.consultations()[0].id).toBe('m1');
    component.setTab('overdue');
    expect(consultSpy.getOverdue).toHaveBeenCalledWith('h1');
  });

  /** Replace the roles the stub holds (its signal, not a shared array). */
  const setRoles = (...roles: string[]): void => roleCtx.set({ roles });

  it('hides the "mine" tab from a nurse — they are never the consultant', () => {
    setRoles('ROLE_NURSE');

    // The backend refuses GET /consultations/mine for nurses, and even if it
    // did not, "assigned to me as consultant" is empty for every nurse alive.
    expect(component.canSeeMyConsultations()).toBeFalse();
  });

  it('a nurse landing on the "mine" tab falls back instead of calling the 403', () => {
    setRoles('ROLE_NURSE');
    consultSpy.getMine.and.returnValue(of([mockConsult({ id: 'm1' })]));

    component.setTab('mine');

    // Hiding the button is presentation; this is the gate. A stale signal or a
    // restored tab must not fire the request and toast a 403 at a nurse who
    // never chose it.
    expect(consultSpy.getMine).not.toHaveBeenCalled();
    expect(component.activeTab()).toBe('all');
  });

  it('still lets a doctor open the "mine" tab', () => {
    // Set explicitly rather than trusting the beforeEach default, so the
    // assertion depends on this line.
    setRoles('ROLE_DOCTOR');

    expect(component.canSeeMyConsultations()).toBeTrue();
  });

  it('lets a surgeon open it too — the backend expands them to ROLE_DOCTOR', () => {
    // The branch roleSatisfies exists for. hasAnyActiveRole is bare membership
    // and would hide the tab from surgeons and physicians the backend serves.
    setRoles('ROLE_SURGEON');

    expect(component.canSeeMyConsultations()).toBeTrue();
  });

  it('pending/active/completed tabs filter client-side', () => {
    component.ngOnInit();
    component.setTab('pending');
    expect(component.filtered().map((c) => c.id)).toEqual(['c1']);
    component.setTab('active');
    expect(component.filtered().map((c) => c.id)).toEqual(['c2']);
    component.setTab('completed');
    expect(component.filtered().map((c) => c.id)).toEqual(['c3']);
  });

  it('search filter matches patient, specialty, and consultant', () => {
    component.ngOnInit();
    component.searchTerm = 'cardio';
    component.applyFilter();
    expect(component.filtered().length).toBe(3);
    component.searchTerm = 'no-match';
    component.applyFilter();
    expect(component.filtered().length).toBe(0);
  });

  it('countByGroup prefers server stats and falls back to the loaded list', () => {
    component.ngOnInit();
    expect(component.countByGroup('total')).toBe(3);
    expect(component.countByGroup('pending')).toBe(1);
    component.stats.set(null);
    expect(component.countByGroup('total')).toBe(3); // falls back to list length
    expect(component.countByGroup('pending')).toBe(1); // REQUESTED rows
  });

  it('isOverdue is true only for open consults past their SLA', () => {
    const past = '2020-01-01T00:00:00';
    expect(component.isOverdue(mockConsult({ slaDueBy: past }))).toBeTrue();
    expect(component.isOverdue(mockConsult({ slaDueBy: past, status: 'COMPLETED' }))).toBeFalse();
    expect(component.isOverdue(mockConsult({ slaDueBy: undefined }))).toBeFalse();
    expect(component.isOverdue(mockConsult({ slaDueBy: '2099-01-01T00:00:00' }))).toBeFalse();
  });

  it('getTimelineEvents returns chronologically sorted events', () => {
    const events = component.getTimelineEvents(
      mockConsult({
        requestedAt: '2026-08-10T08:00:00',
        completedAt: '2026-08-12T09:00:00',
        assignedAt: '2026-08-10T09:00:00',
      }),
    );
    // The labels are translated now. The harness loads TranslateTestingModule.forRoot()
    // with no translations, so instant() echoes the key — which still pins the
    // exact label each event carries, and pins the ordering the test is about.
    expect(events.map((e) => e.label)).toEqual([
      'CONSULTATIONS.REQUESTED',
      'CONSULTATIONS.ASSIGNED',
      'CONSULTATIONS.COMPLETED',
    ]);
  });

  function fillForm(): void {
    component.form.patientId = 'p1';
    component.form.hospitalId = 'h1';
    component.form.specialtyRequested = 'Cardiologie';
    component.form.reasonForConsult = 'Douleur thoracique';
  }

  it('submitForm creates the consultation and reloads', () => {
    component.ngOnInit();
    consultSpy.create.and.returnValue(of(mockConsult()));
    component.openCreate();
    fillForm();
    component.submitForm();
    expect(consultSpy.create).toHaveBeenCalled();
    expect(component.showModal()).toBeFalse();
    expect(toastSpy.success).toHaveBeenCalled();
  });

  it('QA D890: an empty form is not posted; the toast names the missing fields', () => {
    component.ngOnInit();
    component.openCreate();
    component.form.hospitalId = 'h1';

    component.submitForm();

    expect(consultSpy.create).not.toHaveBeenCalled();
    const message = toastSpy.error.calls.mostRecent().args[0] as string;
    expect(message).toContain('COMMON.MISSING_REQUIRED_FIELDS');
    expect(component.showModal()).toBeTrue();
  });

  it('QA D1306: an empty form marks each blank field, not only a toast', () => {
    const fixture = TestBed.createComponent(ConsultationsComponent);
    const cmp = fixture.componentInstance;
    cmp.ngOnInit();
    cmp.openCreate();
    cmp.form.hospitalId = 'h1';
    fixture.detectChanges();

    cmp.submitForm();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('#con-specialty')?.getAttribute('aria-invalid')).toBe('true');
    expect(host.querySelector('#con-reason')?.getAttribute('aria-invalid')).toBe('true');
    expect(host.querySelector('#con-hospitalId')?.getAttribute('aria-invalid')).not.toBe('true');
    expect(toastSpy.error).toHaveBeenCalled();
  });

  it("QA D890: the server's field reason is shown under the field's label, not a generic toast", () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      FIELD_LIMITS: { FIELD_REASON: '{{field}} : {{reason}}' },
      CONSULTATIONS: { SPECIALTY_REQUESTED: 'Spécialité demandée' },
    });
    translate.use('fr');
    component.ngOnInit();
    consultSpy.create.and.returnValue(
      throwError(() => ({
        status: 400,
        error: {
          error: 'Validation Failed',
          message: 'La requête contient des erreurs de validation.',
          fieldErrors: { specialtyRequested: 'ne doit pas dépasser 100 caractères' },
        },
      })),
    );
    component.openCreate();
    fillForm();

    component.submitForm();

    const message = toastSpy.error.calls.mostRecent().args[0] as string;
    expect(message).not.toBe('CONSULTATIONS.CREATE_FAILED');
    expect(message).toBe('Spécialité demandée : ne doit pas dépasser 100 caractères');
  });

  it('QA D891: the stat cards are fetched again after a create and after a cancel', () => {
    component.ngOnInit();
    expect(consultSpy.getStats).toHaveBeenCalledTimes(1);
    consultSpy.create.and.returnValue(of(mockConsult()));
    component.openCreate();
    fillForm();
    component.submitForm();
    expect(consultSpy.getStats).toHaveBeenCalledTimes(2);

    consultSpy.cancel.and.returnValue(of(mockConsult({ status: 'CANCELLED' })));
    component.confirmCancel(component.consultations()[0]);
    component.cancelReason.set('doublon');
    component.executeCancel();
    expect(consultSpy.getStats).toHaveBeenCalledTimes(3);
  });

  it('executeCancel requires a reason', () => {
    component.confirmCancel(mockConsult());
    component.cancelReason.set('   ');
    component.executeCancel();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(consultSpy.cancel).not.toHaveBeenCalled();
  });

  it('executeCancel cancels with the trimmed reason', () => {
    component.ngOnInit();
    consultSpy.cancel.and.returnValue(of(mockConsult({ status: 'CANCELLED' })));
    component.confirmCancel(component.consultations()[0]);
    component.cancelReason.set(' duplicate request ');
    component.executeCancel();
    expect(consultSpy.cancel).toHaveBeenCalledWith('c1', 'duplicate request');
    expect(component.showDeleteConfirm()).toBeFalse();
  });

  it('openAssign loads only active staff for the consultation hospital', () => {
    component.openAssign(mockConsult());
    expect(staffSpy.list).toHaveBeenCalledWith('h1');
    // Inactive, receptionist, nurse and midwife filtered out (QA D122, D715).
    expect(component.assignStaff().map((s) => s.id)).toEqual(['st1']);
    expect(component.isReassign()).toBeFalse();
  });

  it('filteredAssignStaff narrows by specialty', () => {
    component.openAssign(mockConsult());
    component.assignSpecialtyFilter.set('cardio');
    expect(component.filteredAssignStaff().length).toBe(1);
    component.assignSpecialtyFilter.set('neuro');
    expect(component.filteredAssignStaff().length).toBe(0);
  });

  it('submitAssign requires a consultant selection', () => {
    component.openAssign(mockConsult());
    component.submitAssign();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(consultSpy.assign).not.toHaveBeenCalled();
  });

  it('submitAssign assigns and closes the modal', () => {
    component.ngOnInit();
    consultSpy.assign.and.returnValue(of(mockConsult({ status: 'ASSIGNED' })));
    component.openAssign(mockConsult());
    component.assignConsultantId.set('st1');
    component.submitAssign();
    expect(consultSpy.assign).toHaveBeenCalledWith('c1', 'st1', undefined);
    expect(component.showAssignModal()).toBeFalse();
  });

  // QA D903/D912: the chip showed the email, or an empty line for a
  // phone-only patient, instead of this hospital's MRN.
  it('names the patient by MRN in the chip and the options (QA D912)', () => {
    const fixture = TestBed.createComponent(ConsultationsComponent);
    fixture.detectChanges();
    fixture.componentInstance.openCreate();
    fixture.detectChanges();
    expect(renderPickerSublines(fixture, fixture.componentInstance)).toEqual(
      EXPECTED_PICKER_SUBLINES,
    );
  });

  /** The signed-in user, as the server's actor rules see them. */
  function signInAs(userId: string): void {
    const auth = TestBed.inject(AuthService);
    spyOn(auth, 'getUserProfile').and.returnValue({ id: userId } as never);
  }

  it('QA r129 A-02: a row offers exactly the actions the server says the reader may take', () => {
    signInAs('u-me');
    const fixture = TestBed.createComponent(ConsultationsComponent);
    fixture.detectChanges();
    const offeredTo = (row: Partial<ConsultationResponse>): string[] => {
      fixture.componentInstance.filtered.set([mockConsult({ authorUserId: 'u-other', ...row })]);
      fixture.detectChanges();
      const icons: HTMLElement[] = Array.from(
        fixture.nativeElement.querySelectorAll(
          'tr.data-row .action-link .material-symbols-outlined',
        ),
      );
      return icons.map((i) => i.textContent?.trim() ?? '').filter((i) => i !== 'visibility');
    };
    const nobody = { viewerMayAssign: false, viewerMaySchedule: false, viewerIsConsultant: false };
    const coordinator = {
      viewerMayAssign: true,
      viewerMaySchedule: true,
      viewerIsConsultant: false,
    };
    const consultant = {
      viewerMayAssign: false,
      viewerMaySchedule: true,
      viewerIsConsultant: true,
    };

    // The chief doctor's case: another doctor's request offers nothing that would be refused.
    for (const status of [
      'REQUESTED',
      'ASSIGNED',
      'ACKNOWLEDGED',
      'SCHEDULED',
      'IN_PROGRESS',
    ] as const) {
      expect(offeredTo({ status, ...nobody })).toEqual([]);
      // A server that does not say (an older one) offers nothing either.
      expect(offeredTo({ status })).toEqual([]);
    }
    // Whoever may choose the consultant: the requester, or a super-admin holding a clinical role.
    expect(offeredTo({ status: 'REQUESTED', ...coordinator })).toEqual(['person_add']);
    expect(offeredTo({ status: 'ASSIGNED', ...coordinator })).toEqual(['person_search', 'event']);
    expect(offeredTo({ status: 'IN_PROGRESS', ...coordinator })).toEqual(['person_search']);
    // Review of #1955 (F3): a nurse who requested it chooses the consultant but does not schedule.
    expect(offeredTo({ status: 'ASSIGNED', ...coordinator, viewerMaySchedule: false })).toEqual([
      'person_search',
    ]);
    expect(offeredTo({ status: 'ASSIGNED', ...consultant })).toEqual([
      'person_search',
      'check_circle',
      'event',
      'play_arrow',
      'thumb_down',
    ]);
    expect(offeredTo({ status: 'IN_PROGRESS', ...consultant })).toEqual([
      'person_search',
      'task_alt',
      'thumb_down',
    ]);
  });

  it('review of #1955: a super-admin the server accepts keeps the coordinator steps', () => {
    roleCtx.set({ superAdmin: true });
    const accepted = {
      authorUserId: 'u-requester',
      viewerMayAssign: true,
      viewerMaySchedule: true,
    };
    expect(component.canAssign(mockConsult({ status: 'REQUESTED', ...accepted }))).toBeTrue();
    expect(component.canReassign(mockConsult({ status: 'ASSIGNED', ...accepted }))).toBeTrue();
    expect(component.canSchedule(mockConsult({ status: 'ASSIGNED', ...accepted }))).toBeTrue();
    // One without a clinical role is refused by the endpoints, and the server says so.
    const refused = {
      authorUserId: 'u-requester',
      viewerMayAssign: false,
      viewerMaySchedule: false,
    };
    expect(component.canAssign(mockConsult({ status: 'REQUESTED', ...refused }))).toBeFalse();
  });

  it('offers Reassign while the consult is held, not only when ASSIGNED (D749)', () => {
    signInAs('u-me');
    const fixture = TestBed.createComponent(ConsultationsComponent);
    fixture.detectChanges();
    const statuses: ConsultationStatus[] = [
      'ASSIGNED',
      'ACKNOWLEDGED',
      'SCHEDULED',
      'IN_PROGRESS',
      'COMPLETED',
      'REQUESTED',
    ];
    fixture.componentInstance.filtered.set(
      statuses.map((status, i) => mockConsult({ id: 'r' + i, status, viewerMayAssign: true })),
    );
    fixture.detectChanges();
    const rows: HTMLElement[] = Array.from(fixture.nativeElement.querySelectorAll('tr.data-row'));
    expect(rows.length).toBe(statuses.length);
    const offered = rows.map((r) => !!r.querySelector('.reassign-btn'));
    expect(offered).toEqual([true, true, true, true, false, false]);
  });

  it('reassign requires a reason before calling the service', () => {
    component.openAssign(mockConsult(), true);
    component.assignConsultantId.set('st1');
    component.assignNote.set('');
    component.submitAssign();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(consultSpy.reassign).not.toHaveBeenCalled();
  });

  it('submitSchedule requires a date and then schedules', () => {
    component.openSchedule(mockConsult());
    component.submitSchedule();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(consultSpy.schedule).not.toHaveBeenCalled();

    component.ngOnInit();
    consultSpy.schedule.and.returnValue(of(mockConsult({ status: 'SCHEDULED' })));
    component.openSchedule(mockConsult());
    component.scheduleForm.scheduledAt = '2026-08-20T10:00';
    component.submitSchedule();
    // QA D777/D784: the picked local wall time is sent as the UTC the server keeps.
    expect(consultSpy.schedule).toHaveBeenCalledWith(
      'c1',
      new Date(2026, 7, 20, 10, 0).toISOString().slice(0, 19),
      undefined,
    );
    expect(component.showScheduleModal()).toBeFalse();
  });

  it('acknowledge and start reload the list on success', () => {
    component.ngOnInit();
    consultSpy.acknowledge.and.returnValue(of(mockConsult({ status: 'ACKNOWLEDGED' })));
    consultSpy.start.and.returnValue(of(mockConsult({ status: 'IN_PROGRESS' })));
    consultSpy.getAll.calls.reset();
    component.acknowledgeConsultation(mockConsult());
    component.startConsultation(mockConsult());
    expect(consultSpy.acknowledge).toHaveBeenCalledWith('c1');
    expect(consultSpy.start).toHaveBeenCalledWith('c1');
    expect(consultSpy.getAll).toHaveBeenCalledTimes(2);
  });

  it('submitComplete requires recommendations', () => {
    component.openComplete(mockConsult());
    component.submitComplete();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(consultSpy.complete).not.toHaveBeenCalled();
  });

  it('submitComplete sends the completion payload', () => {
    component.ngOnInit();
    consultSpy.complete.and.returnValue(of(mockConsult({ status: 'COMPLETED' })));
    component.openComplete(mockConsult());
    component.completeForm.recommendations = 'Start beta blockers';
    component.completeForm.followUpRequired = true;
    component.completeForm.followUpInstructions = 'Review in 2 weeks';
    component.submitComplete();
    const [id, payload] = consultSpy.complete.calls.mostRecent().args;
    expect(id).toBe('c1');
    expect(payload.recommendations).toBe('Start beta blockers');
    expect(payload.followUpRequired).toBeTrue();
    expect(component.showCompleteModal()).toBeFalse();
  });

  it('submitDecline requires a reason and then declines', () => {
    component.openDecline(mockConsult());
    component.submitDecline();
    expect(consultSpy.decline).not.toHaveBeenCalled();

    component.ngOnInit();
    consultSpy.decline.and.returnValue(of(mockConsult({ status: 'DECLINED' })));
    component.openDecline(mockConsult());
    component.declineReasonValue.set('Out of specialty scope');
    component.submitDecline();
    expect(consultSpy.decline).toHaveBeenCalledWith('c1', 'Out of specialty scope');
    expect(component.showDeclineModal()).toBeFalse();
  });

  it('maps statuses and urgencies to css classes', () => {
    expect(component.getStatusClass('REQUESTED')).toBe('status-requested');
    expect(component.getStatusClass('IN_PROGRESS')).toBe('status-progress');
    expect(component.getStatusClass('DECLINED')).toBe('status-cancelled');
    expect(component.getUrgencyClass('STAT')).toBe('urgency-stat');
    expect(component.getUrgencyClass('URGENT')).toBe('urgency-urgent');
    expect(component.getUrgencyClass('ROUTINE')).toBe('urgency-routine');
  });

  it('selecting a patient fills the form; clearing resets it', () => {
    const patient = { id: 'p9', firstName: 'Jane', lastName: 'Roe' } as PatientResponse;
    component.selectPatient(patient);
    expect(component.form.patientId).toBe('p9');
    expect(component.patientInitials(patient)).toBe('JR');
    component.clearPatient();
    expect(component.form.patientId).toBe('');
    expect(component.selectedPatient()).toBeNull();
  });
});
