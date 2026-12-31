import { HttpErrorResponse } from '@angular/common/http';
import { ConnectivityService } from '../core/connectivity.service';
import { SessionEndService } from '../core/session-end.service';
import { NurseStationListsMemory } from './nurse-station-lists-memory.service';
import { OfflineVitalsQueueService } from '../offline/offline-vitals-queue.service';
import { displayDate } from '../shared/pipes/date-time.pipe';
import { RoleContextService } from '../core/role-context.service';
import { formatDate } from '@angular/common';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, Subscription, throwError } from 'rxjs';
import { localInputToUtcIso, NurseStationComponent } from './nurse-station';
import { installFocusRescue, uninstallFocusRescue } from '../shared/a11y/focus-rescue';
import {
  NurseTaskService,
  NurseFlowBoard,
  NurseHandoff,
  NurseMedicationTask,
  NurseVitalTask,
  NurseWorkboardPatient,
} from '../services/nurse-task.service';
import { PatientResponse, PatientService } from '../services/patient.service';
import { ToastService } from '../core/toast.service';
import { EncounterService } from '../services/encounter.service';
import { AuthService } from '../auth/auth.service';
import {
  PatientTrackerWsService,
  PatientTrackerEvent,
} from '../services/patient-tracker-ws.service';
import { expectEmptySubmitRefusal } from '../testing/form-refusal-behaviour';
import { typeKeys, typeNotANumber, typeNumber } from '../shared/forms/number-entry.testing';
import { fieldControlFor } from '../shared/forms/server-field-errors';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('NurseStationComponent — two-tier polling', () => {
  let component: NurseStationComponent;
  // Describe-scoped so the layout tests below can assert on rendered DOM;
  // the polling tests that predate them only ever needed the instance.
  let fixture: ComponentFixture<NurseStationComponent>;
  let nurseServiceSpy: jasmine.SpyObj<NurseTaskService>;
  let toastSpy: jasmine.SpyObj<ToastService>;
  let routerSpy: jasmine.SpyObj<Router>;
  let encounterSpy: jasmine.SpyObj<EncounterService>;
  let authSpy: jasmine.SpyObj<AuthService>;
  let trackerWsSpy: jasmine.SpyObj<PatientTrackerWsService>;
  let wsEvents$: Subject<PatientTrackerEvent>;

  beforeEach(async () => {
    nurseServiceSpy = jasmine.createSpyObj('NurseTaskService', [
      'getVitalsDue',
      'getMedicationMAR',
      'getDashboardSummary',
      'getNursingTasks',
      'getNurseInbox',
      'getOrders',
      'getHandoffs',
      'createHandoff',
      'completeHandoff',
      'getHandoffRecipients',
      'getAnnouncements',
      'getWorkboard',
      'getPatientFlow',
      'getPendingAdmissions',
      'captureVitals',
      'administerMedication',
      'getAdministrationWitnessCandidates',
      'createCareNote',
    ]);
    toastSpy = jasmine.createSpyObj('ToastService', [
      'info',
      'success',
      'error',
      'warn',
      'warning',
      'push',
    ]);
    routerSpy = jasmine.createSpyObj('Router', ['navigate']);
    encounterSpy = jasmine.createSpyObj('EncounterService', ['list']);
    encounterSpy.list.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 } as any),
    );

    // All service methods return empty observables by default
    nurseServiceSpy.getVitalsDue.and.returnValue(of([]));
    nurseServiceSpy.getHandoffRecipients.and.returnValue(
      of([{ userId: 'u-2', displayName: 'Awa Sanou' }]),
    );
    nurseServiceSpy.getMedicationMAR.and.returnValue(of([]));
    nurseServiceSpy.getAdministrationWitnessCandidates.and.returnValue(of([]));
    nurseServiceSpy.getDashboardSummary.and.returnValue(of(null as any));
    nurseServiceSpy.getNursingTasks.and.returnValue(of([]));
    nurseServiceSpy.getNurseInbox.and.returnValue(of([]));
    nurseServiceSpy.getOrders.and.returnValue(of([]));
    nurseServiceSpy.getHandoffs.and.returnValue(of([]));
    nurseServiceSpy.getAnnouncements.and.returnValue(of([]));
    nurseServiceSpy.getWorkboard.and.returnValue(of([]));
    nurseServiceSpy.getPatientFlow.and.returnValue(of(null as any));
    nurseServiceSpy.getPendingAdmissions.and.returnValue(of([]));

    authSpy = jasmine.createSpyObj('AuthService', ['getHospitalId', 'hasAnyRole']);
    authSpy.getHospitalId.and.returnValue('h1');
    authSpy.hasAnyRole.and.returnValue(false);
    wsEvents$ = new Subject<PatientTrackerEvent>();
    trackerWsSpy = jasmine.createSpyObj('PatientTrackerWsService', [
      'connect',
      'disconnect',
      'getEvents',
      'getConnectionState',
    ]);
    trackerWsSpy.getEvents.and.returnValue(wsEvents$.asObservable());
    trackerWsSpy.getConnectionState.and.returnValue(of(false));

    await TestBed.configureTestingModule({
      imports: [NurseStationComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: NurseTaskService, useValue: nurseServiceSpy },
        { provide: ToastService, useValue: toastSpy },
        provideRouter([]),
        { provide: EncounterService, useValue: encounterSpy },
        { provide: AuthService, useValue: authSpy },
        {
          provide: RoleContextService,
          useValue: {
            effectiveHospitalIdForRequest: () => authSpy.getHospitalId(),
            isSuperAdmin: () => false,
            hasAnyActiveRole: (roles: string[]) =>
              roles.length === 1 ? authSpy.hasAnyRole(roles) : true,
          },
        },
        { provide: PatientTrackerWsService, useValue: trackerWsSpy },
      ],
    }).compileComponents();

    routerSpy = TestBed.inject(Router) as jasmine.SpyObj<Router>;
    spyOn(routerSpy, 'navigate').and.resolveTo(true);
    fixture = TestBed.createComponent(NurseStationComponent);
    component = fixture.componentInstance;
  });

  afterEach(() => {
    // Ensure subscriptions are cleaned up between tests
    component.ngOnDestroy();
  });

  it('shows long waits in days and hours', () => {
    expect(component.formatWait(1500)).toMatch(/^1 .+ 1 h$/);
    expect(component.formatWait(60)).toBe('1 h');
  });

  it('defaults a super-admin-only session to hospital oversight without personal or clinical controls', () => {
    const context = TestBed.inject(RoleContextService);
    Object.assign(context, { isSuperAdmin: () => true, hasAnyActiveRole: () => false });
    fixture.destroy();
    fixture = TestBed.createComponent(NurseStationComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    expect(component.filterMode()).toBe('all');
    expect(nurseServiceSpy.getWorkboard).toHaveBeenCalledWith({ assignee: 'all' });
    component.setFilter('me');
    expect(component.filterMode()).toBe('all');
    component.workboard.set([
      { patientId: 'p1', patientName: 'Awa', mrn: 'CHW0042', medsDue: 2 } as any,
    ]);
    component.setSection('workboard');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.oversight-note')).toBeTruthy();
    expect(fixture.nativeElement.querySelectorAll('.filter-btn').length).toBe(1);
    expect(fixture.nativeElement.querySelector('.workboard-card .action-record')).toBeNull();
    expect(fixture.nativeElement.querySelector('.workboard-card .action-triage')).toBeNull();
    expect(fixture.nativeElement.querySelector('.workboard-card .action-intake')).toBeNull();
    expect(fixture.nativeElement.querySelector('.workboard-card .action-view')).toBeTruthy();
    // Hidden controls cannot be invoked directly to open a clinical dialog or write.
    component.recordVitals('p1');
    component.submitVitals();
    component.administerMedication('dose1');
    component.promptHoldRefuse('dose1', 'HELD');
    component.openHandoffCreate();
    component.submitCreateHandoff();
    component.openTaskCreate();
    component.submitCreateTask();
    component.completeTask('task1');
    component.completeHandoff('handoff1');
    component.openCareNote('p1', 'Awa');
    component.submitCareNote();
    component.openIntake('p1');
    component.openTriage('p1');
    expect(component.vitalsCaptureFor()).toBeNull();
    expect(component.reasonPrompt()).toBeNull();
    expect(component.taskCreateOpen()).toBeFalse();
    expect(component.handoffCreateOpen()).toBeFalse();
    expect(component.careNoteFor()).toBeNull();
    expect(nurseServiceSpy.captureVitals).not.toHaveBeenCalled();
    expect(nurseServiceSpy.administerMedication).not.toHaveBeenCalled();
    expect(nurseServiceSpy.createHandoff).not.toHaveBeenCalled();
    expect(nurseServiceSpy.completeHandoff).not.toHaveBeenCalled();
  });

  it('does not infer a nurse role from super-admin inheritance when a doctor role is active', () => {
    authSpy.hasAnyRole.and.returnValue(true);
    Object.assign(TestBed.inject(RoleContextService), {
      isSuperAdmin: () => true,
      hasAnyActiveRole: (roles: string[]) => roles.includes('ROLE_DOCTOR'),
    });
    expect(component.canDocumentCare()).toBeTrue();
    expect(component.canTriage()).toBeFalse();
    component.openTriage('p1');
    expect(component.triageEncounter()).toBeNull();
  });

  it('mobile section picker uses stable section values and switches the worklist', () => {
    fixture.detectChanges();
    const picker = fixture.nativeElement.querySelector(
      '.section-picker select',
    ) as HTMLSelectElement;
    picker.value = 'workboard';
    picker.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(component.activeSection()).toBe('workboard');
    expect(fixture.nativeElement.querySelector('.board-toolbar')).not.toBeNull();
  });

  it('filters loaded workboard cards by record number, service and clinician without changing source totals', () => {
    component.workboard.set([
      {
        patientId: 'p1',
        patientName: 'Awa',
        mrn: 'CHW0042',
        departmentName: 'Maternity',
        attendingDoctor: 'Aminata',
      },
      {
        patientId: 'p2',
        patientName: 'Adama',
        mrn: 'CHW0099',
        departmentName: 'Medicine',
        attendingDoctor: 'Bibata',
      },
    ] as any);
    component.searchTerm.set('0042');
    expect(component.visibleWorkboard().map((p) => p.patientId)).toEqual(['p1']);
    component.boardDepartment.set('Medicine');
    expect(component.visibleWorkboard()).toEqual([]);
    component.clearBoardFilters();
    component.boardClinician.set('Bibata');
    expect(component.visibleWorkboard().map((p) => p.patientId)).toEqual(['p2']);
    expect(component.workboard().length).toBe(2);
    component.boardView.set('table');
    expect(component.visibleWorkboard().length).toBe(1);
  });

  it('QA R104-01: finds a workboard card by its service typed without its accents or case', () => {
    component.workboard.set([
      { patientId: 'p1', patientName: 'Awa', departmentName: 'Pédiatrie' },
      { patientId: 'p2', patientName: 'Adama', departmentName: 'Cardiologie' },
    ] as any);
    component.searchTerm.set('PEDIATRIE');
    expect(component.visibleWorkboard().map((p) => p.patientId)).toEqual(['p1']);
  });

  it('opens overdue medication rows from the summary tile without recording a dose', () => {
    fixture.detectChanges();
    fixture.nativeElement.querySelectorAll('.summary-card')[3].click();
    expect(component.activeSection()).toBe('medications');
    expect(component.overdueOnly()).toBeTrue();
    expect(nurseServiceSpy.administerMedication).not.toHaveBeenCalled();
  });

  it('searches loaded tasks and overdue flags without changing source counts or doses', () => {
    fixture.detectChanges();
    component.vitals.set([
      {
        id: 'v1',
        patientId: 'p1',
        patientName: 'Cdx One',
        type: 'FULL',
        dueTime: '2026-11-07T08:00:00Z',
        overdue: true,
      },
      {
        id: 'v2',
        patientId: 'p2',
        patientName: 'Cdx Two',
        type: 'FULL',
        dueTime: '2026-11-07T09:00:00Z',
        overdue: false,
      },
    ]);
    const calls = nurseServiceSpy.getVitalsDue.calls.count();
    component.searchTerm.set('two');
    component.overdueOnly.set(true);
    expect(component.visibleVitals()).toEqual([]);
    expect(component.vitals().length).toBe(2);
    component.clearTaskFilters();
    expect(component.visibleVitals().length).toBe(2);
    expect(nurseServiceSpy.getVitalsDue.calls.count()).toBe(calls);
  });
  it('honours the selected hospital for live updates', () => {
    spyOn(TestBed.inject(RoleContextService), 'effectiveHospitalIdForRequest').and.returnValue(
      'h2',
    );
    fixture.detectChanges();
    expect(trackerWsSpy.connect).toHaveBeenCalledWith('h2');
  });
  it('uses the server overdue total when the MAR fails, and shows unavailable without a summary', () => {
    nurseServiceSpy.getMedicationMAR.and.returnValue(throwError(() => new Error('offline')));
    nurseServiceSpy.getDashboardSummary.and.returnValue(
      of({
        assignedPatients: 1,
        vitalsDue: 0,
        medicationsDue: 2,
        medicationsOverdue: 3,
        ordersPending: 0,
        handoffsPending: 0,
        announcements: 0,
      }),
    );
    fixture.detectChanges();
    const overdueValue = () =>
      fixture.nativeElement.querySelectorAll('.summary-card .card-value')[3].textContent.trim();
    expect(component.medicationsFailed()).toBeTrue();
    expect(overdueValue()).toBe('3');
    component.searchTerm.set('missing');
    fixture.detectChanges();
    expect(overdueValue()).toBe('3');
    nurseServiceSpy.getDashboardSummary.and.returnValue(throwError(() => new Error('offline')));
    component.refresh();
    fixture.detectChanges();
    expect(overdueValue()).toBe('—');
  });
  it('keeps the latest assignee response and distinguishes a failed vital list from an empty one', () => {
    const old = new Subject<import('../services/nurse-task.service').NurseVitalTask[]>();
    nurseServiceSpy.getVitalsDue.and.returnValue(old);
    fixture.detectChanges();
    nurseServiceSpy.getVitalsDue.and.returnValue(
      of([
        {
          id: 'current',
          patientId: 'p',
          patientName: 'Cdx Current',
          type: 'FULL',
          dueTime: '2026-11-07T08:00:00Z',
          overdue: false,
        },
      ]),
    );
    component.setFilter('all');
    old.next([]);
    old.complete();
    expect(component.vitals()[0].id).toBe('current');
    nurseServiceSpy.getVitalsDue.and.returnValue(throwError(() => new Error('offline')));
    component.refresh();
    fixture.detectChanges();
    expect(component.vitalsFailed()).toBeTrue();
    expect(fixture.nativeElement.querySelector('[role="alert"]')).toBeTruthy();
    expect(fixture.nativeElement.querySelector('.empty-state')).toBeNull();
  });
  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('ngOnInit creates a fast-tier subscription (refreshSub)', () => {
    component.ngOnInit();
    const fastSub: Subscription | undefined = (component as any).refreshSub;
    expect(fastSub).toBeDefined();
    expect(fastSub?.closed).toBeFalse();
  });

  it('ngOnInit creates a slow-tier subscription (slowRefreshSub)', () => {
    component.ngOnInit();
    const slowSub: Subscription | undefined = (component as any).slowRefreshSub;
    expect(slowSub).toBeDefined();
    expect(slowSub?.closed).toBeFalse();
  });

  it('fast poll (60 s) calls fast-tier services on init', () => {
    // ngOnInit triggers one immediate fast load and starts the interval
    component.ngOnInit();
    expect(nurseServiceSpy.getVitalsDue).toHaveBeenCalled();
    expect(nurseServiceSpy.getMedicationMAR).toHaveBeenCalled();
    expect(nurseServiceSpy.getNursingTasks).toHaveBeenCalled();
    expect(nurseServiceSpy.getNurseInbox).toHaveBeenCalled();
    // Slow-tier calls happen via loadSlow$ on init too, but let us verify
    // that fast-tier services are distinct from slow-tier ones:
    expect(nurseServiceSpy.getOrders).toHaveBeenCalled();
  });

  it('ngOnDestroy closes the fast-tier subscription', () => {
    component.ngOnInit();
    const fastSub: Subscription = (component as any).refreshSub;
    spyOn(fastSub, 'unsubscribe').and.callThrough();

    component.ngOnDestroy();

    expect(fastSub.unsubscribe).toHaveBeenCalled();
  });

  it('ngOnDestroy closes the slow-tier subscription', () => {
    component.ngOnInit();
    const slowSub: Subscription = (component as any).slowRefreshSub;
    spyOn(slowSub, 'unsubscribe').and.callThrough();

    component.ngOnDestroy();

    expect(slowSub.unsubscribe).toHaveBeenCalled();
  });

  it('both subscriptions are closed after ngOnDestroy', () => {
    component.ngOnInit();
    component.ngOnDestroy();

    expect((component as any).refreshSub?.closed).toBeTrue();
    expect((component as any).slowRefreshSub?.closed).toBeTrue();
  });

  it('keeps loading true until both initial fast and slow loads complete', () => {
    const vitals$ = new Subject<any[]>();
    const medications$ = new Subject<any[]>();
    const summary$ = new Subject<any>();
    const nursingTasks$ = new Subject<any[]>();
    const inbox$ = new Subject<any[]>();
    const orders$ = new Subject<any[]>();
    const handoffs$ = new Subject<any[]>();
    const announcements$ = new Subject<any[]>();
    const workboard$ = new Subject<any[]>();
    const flowBoard$ = new Subject<any>();
    const pendingAdmissions$ = new Subject<any[]>();

    nurseServiceSpy.getVitalsDue.and.returnValue(vitals$ as any);
    nurseServiceSpy.getMedicationMAR.and.returnValue(medications$ as any);
    nurseServiceSpy.getDashboardSummary.and.returnValue(summary$ as any);
    nurseServiceSpy.getNursingTasks.and.returnValue(nursingTasks$ as any);
    nurseServiceSpy.getNurseInbox.and.returnValue(inbox$ as any);
    nurseServiceSpy.getOrders.and.returnValue(orders$ as any);
    nurseServiceSpy.getHandoffs.and.returnValue(handoffs$ as any);
    nurseServiceSpy.getAnnouncements.and.returnValue(announcements$ as any);
    nurseServiceSpy.getWorkboard.and.returnValue(workboard$ as any);
    nurseServiceSpy.getPatientFlow.and.returnValue(flowBoard$ as any);
    nurseServiceSpy.getPendingAdmissions.and.returnValue(pendingAdmissions$ as any);

    component.ngOnInit();

    expect(component.loading()).toBeTrue();

    vitals$.next([]);
    vitals$.complete();
    medications$.next([]);
    medications$.complete();
    summary$.next(null);
    summary$.complete();
    nursingTasks$.next([]);
    nursingTasks$.complete();
    inbox$.next([]);
    inbox$.complete();

    expect(component.loading()).toBeTrue();

    orders$.next([]);
    orders$.complete();
    handoffs$.next([]);
    handoffs$.complete();
    announcements$.next([]);
    announcements$.complete();
    workboard$.next([]);
    workboard$.complete();
    flowBoard$.next(null);
    flowBoard$.complete();
    pendingAdmissions$.next([]);
    pendingAdmissions$.complete();

    expect(component.loading()).toBeFalse();
  });

  /* ── Task 24: live tracker events ─────────────────────────── */

  function mockTrackerEvent(): PatientTrackerEvent {
    return {
      hospitalId: 'h1',
      departmentId: null,
      encounterId: 'e1',
      patientId: 'p1',
      previousStatus: 'IN_PROGRESS',
      newStatus: 'READY_FOR_DISCHARGE',
      emittedAt: '2026-08-20T10:00:00',
    };
  }

  it('ngOnInit connects the shared tracker socket for the active hospital', () => {
    component.ngOnInit();
    expect(trackerWsSpy.getEvents).toHaveBeenCalled();
    expect(trackerWsSpy.connect).toHaveBeenCalledWith('h1');
  });

  it('does not touch the socket when no hospital is active', () => {
    authSpy.getHospitalId.and.returnValue(null);
    component.ngOnInit();
    expect(trackerWsSpy.connect).not.toHaveBeenCalled();
  });

  it('ngOnDestroy releases the shared socket', () => {
    component.ngOnInit();
    component.ngOnDestroy();
    expect(trackerWsSpy.disconnect).toHaveBeenCalled();
  });

  it('a tracker event triggers one debounced flow-panel refetch', (done) => {
    component.ngOnInit();
    nurseServiceSpy.getPatientFlow.calls.reset();
    nurseServiceSpy.getWorkboard.calls.reset();
    nurseServiceSpy.getPendingAdmissions.calls.reset();

    // Burst of transitions (e.g. discharge auto-completes several
    // encounters) must collapse into a single refetch.
    wsEvents$.next(mockTrackerEvent());
    wsEvents$.next(mockTrackerEvent());
    wsEvents$.next(mockTrackerEvent());

    expect(nurseServiceSpy.getPatientFlow).not.toHaveBeenCalled(); // debounced

    setTimeout(() => {
      expect(nurseServiceSpy.getPatientFlow).toHaveBeenCalledTimes(1);
      expect(nurseServiceSpy.getWorkboard).toHaveBeenCalledTimes(1);
      expect(nurseServiceSpy.getPendingAdmissions).toHaveBeenCalledTimes(1);
      done();
    }, 2_300);
  });

  it('loadFlow$ patches the flow-facing signals', () => {
    const board = { columns: [] } as unknown as NurseFlowBoard;
    nurseServiceSpy.getPatientFlow.and.returnValue(of(board));
    nurseServiceSpy.getWorkboard.and.returnValue(of([{ patientId: 'p1' } as never]));
    component.loadFlow$().subscribe();
    expect(component.flowBoard()).toBe(board);
    expect(component.workboard().length).toBe(1);
    expect(component.lastRefreshed()).toBeTruthy();
  });

  it('says the flow board could not be read, never « no flow data », and keeps the one on screen (QA OFF-04)', () => {
    fixture.detectChanges();
    nurseServiceSpy.getPatientFlow.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 0 })),
    );
    component.setSection('flowboard');
    component.loadFlow$().subscribe();
    fixture.detectChanges();

    expect(component.flowBoardFailed()).toBeTrue();
    expect(
      fixture.nativeElement.querySelector('[data-testid="nurse-flow-board-unread"]'),
    ).not.toBeNull();
    expect(fixture.nativeElement.textContent).not.toContain('NURSE.NO_FLOW_BOARD');

    // A board that was read stays on screen when a later read fails.
    const board = {
      pending: [],
      active: [],
      critical: [],
      awaitingDischarge: [],
    } as unknown as NurseFlowBoard;
    nurseServiceSpy.getPatientFlow.and.returnValue(of(board));
    component.loadSlow$().subscribe();
    expect(component.flowBoardFailed()).toBeFalse();
    nurseServiceSpy.getPatientFlow.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 0 })),
    );
    component.loadSlow$().subscribe();
    expect(component.flowBoard()).toBe(board);
    // Rex: over the rows of the last answer the failure is still said, and « no flow data » is not.
    fixture.detectChanges();
    expect(component.flowBoardFailed()).toBeTrue();
    expect(
      fixture.nativeElement.querySelector('[data-testid="nurse-flow-board-unread"]'),
    ).not.toBeNull();
    expect(fixture.nativeElement.textContent).not.toContain('NURSE.NO_FLOW_BOARD');
  });

  /* ── QA D408: triage entry for outpatients on the workboard ─── */

  describe('a list that could not be read is not an empty list (Rex F5 on #1940)', () => {
    const down = () => throwError(() => new HttpErrorResponse({ status: 503 }));
    const shown = (testId: string): Element | null =>
      (fixture.nativeElement as HTMLElement).querySelector(`[data-testid="${testId}"]`);
    const open = (section: Parameters<NurseStationComponent['setSection']>[0]): string => {
      component.setSection(section);
      component['pendingLoads'].set(0);
      fixture.detectChanges();
      return (fixture.nativeElement as HTMLElement).textContent ?? '';
    };

    it('tasks, messages, handoffs, admissions and the patient board each say their own failed read', () => {
      fixture.detectChanges();
      nurseServiceSpy.getNursingTasks.and.callFake(down);
      nurseServiceSpy.getNurseInbox.and.callFake(down);
      nurseServiceSpy.getHandoffs.and.callFake(down);
      nurseServiceSpy.getPendingAdmissions.and.callFake(down);
      nurseServiceSpy.getWorkboard.and.callFake(down);
      component.loadFast$().subscribe();
      component.loadSlow$().subscribe();

      expect(open('tasks')).not.toContain('NURSE.NO_TASKS');
      expect(shown('nurse-tasks-unread')).not.toBeNull();
      expect(open('inbox')).not.toContain('NURSE.NO_MESSAGES');
      expect(shown('nurse-inbox-unread')).not.toBeNull();
      expect(open('handoffs')).not.toContain('NURSE.NO_HANDOFFS');
      expect(shown('nurse-handoffs-unread')).not.toBeNull();
      expect(open('admissions')).not.toContain('NURSE.NO_PENDING_ADMISSIONS');
      expect(shown('nurse-admissions-unread')).not.toBeNull();
      expect(open('workboard')).not.toContain('NURSE.NO_WORKBOARD_PATIENTS');
      expect(shown('nurse-workboard-unread')).not.toBeNull();
    });

    it('a read that answers empty says « none », and a later answer clears an earlier failure', () => {
      fixture.detectChanges();
      nurseServiceSpy.getNursingTasks.and.callFake(down);
      component.loadFast$().subscribe();
      expect(component.readFailed('nursingTasks')).toBeTrue();
      // The messages were read: empty is empty.
      expect(component.readFailed('inbox')).toBeFalse();
      expect(open('inbox')).toContain('NURSE.NO_MESSAGES');
      expect(shown('nurse-inbox-unread')).toBeNull();

      nurseServiceSpy.getNursingTasks.and.returnValue(of([]));
      component.loadFast$().subscribe();
      expect(component.readFailed('nursingTasks')).toBeFalse();
      expect(open('tasks')).toContain('NURSE.NO_TASKS');
      expect(shown('nurse-tasks-unread')).toBeNull();
    });

    it('a live event whose reads fail says so on the board and the admissions', () => {
      fixture.detectChanges();
      nurseServiceSpy.getWorkboard.and.callFake(down);
      nurseServiceSpy.getPendingAdmissions.and.callFake(down);
      component.loadFlow$().subscribe();
      expect(component.readFailed('workboard')).toBeTrue();
      expect(component.readFailed('pendingAdmissions')).toBeTrue();
      expect(open('workboard')).not.toContain('NURSE.NO_WORKBOARD_PATIENTS');
    });

    it('the completed handoffs that could not be read are not « no completed handoffs »', () => {
      fixture.detectChanges();
      component.loadSlow$().subscribe();
      open('handoffs');
      nurseServiceSpy.getHandoffs.and.callFake(down);
      component.setHandoffView('COMPLETED');
      fixture.detectChanges();
      expect(component.readFailed('completedHandoffs')).toBeTrue();
      expect(fixture.nativeElement.textContent).not.toContain('NURSE.NO_COMPLETED_HANDOFFS');
      expect(shown('nurse-handoffs-unread')).not.toBeNull();
    });

    it('a triage queue that could not be read is said; nobody waiting is not assumed', () => {
      authSpy.hasAnyRole.and.callFake((r: string[]) => r.includes('ROLE_NURSE'));
      fixture.detectChanges();
      encounterSpy.list.and.callFake(down as never);
      component.loadFlow$().subscribe();
      expect(component.readFailed('awaitingTriage')).toBeTrue();
      open('workboard');
      expect(shown('awaiting-triage-unread')).not.toBeNull();

      encounterSpy.list.and.returnValue(of([]) as never);
      component.loadSlow$().subscribe();
      expect(component.readFailed('awaitingTriage')).toBeFalse();
      fixture.detectChanges();
      expect(shown('awaiting-triage-unread')).toBeNull();
    });
  });

  describe('awaiting triage (D408)', () => {
    const arrived = {
      id: 'e1',
      patientName: 'Out Patient',
      status: 'ARRIVED',
      encounterType: 'OUTPATIENT',
      encounterDate: '2026-10-20T08:00:00',
    } as never;
    const stay = { id: 'e2', status: 'ARRIVED', encounterType: 'INPATIENT' } as never;

    beforeEach(() => {
      encounterSpy.list.and.callFake(((f: { status?: string }) =>
        of(f?.status === 'ARRIVED' ? [arrived, stay] : [])) as never);
    });

    it('a nurse sees ARRIVED/TRIAGE outpatients and opens the triage form on one', () => {
      authSpy.hasAnyRole.and.callFake((r: string[]) => r.includes('ROLE_NURSE'));
      component.loadFlow$().subscribe();
      // #948 review: "today" starts at the reader's local midnight, sent on
      // the server's UTC clock (encounterDate is compared on it), not as the
      // local wall clock.
      const d = new Date();
      const localMidnight = new Date(d.getFullYear(), d.getMonth(), d.getDate());
      const fromDate = localMidnight.toISOString().slice(0, 19);
      const sent = encounterSpy.list.calls.mostRecent().args[0] as { fromDate: string };
      expect(new Date(`${sent.fromDate}Z`).getTime())
        .withContext('fromDate is local midnight read as UTC')
        .toBe(localMidnight.getTime());
      expect(encounterSpy.list).toHaveBeenCalledWith({ status: 'ARRIVED', fromDate }); // QA D1347: list() reads every page
      expect(encounterSpy.list).toHaveBeenCalledWith({ status: 'TRIAGE', fromDate });
      expect(component.awaitingTriage().map((e) => e.id)).toEqual(['e1']);

      component.activeSection.set('workboard');
      component['pendingLoads'].set(0);
      fixture.detectChanges();
      const btn = fixture.nativeElement.querySelector(
        '[data-testid="awaiting-triage-open"]',
      ) as HTMLButtonElement;
      expect(btn).withContext('triage action on the nurse-station workboard').toBeTruthy();
      btn.click();
      fixture.detectChanges();
      expect(component.triageEncounter()?.id).toBe('e1');
      expect(fixture.nativeElement.querySelector('app-triage-form')).toBeTruthy();
    });

    // QA D777/D784 re-test: Salif's card read 15:33 in both Ouagadougou and
    // New York for an arrival stamped 2026-10-24T15:33:17 (UTC, no zone).
    // On a workstation outside UTC this fails without `serverTime`; the
    // zone-independent check is scripts/lib/server-time.test.mjs.
    it('shows the triage card arrival time on the hospital clock (D777/D784, r96)', () => {
      const salif = {
        id: 'e9',
        patientName: 'Salif K',
        status: 'ARRIVED',
        encounterType: 'OUTPATIENT',
        encounterDate: '2026-10-24T15:33:17.25607', // the raw value of GET /encounters (t7.js)
      } as never;
      encounterSpy.list.and.callFake(((f: { status?: string }) =>
        of(f?.status === 'ARRIVED' ? [salif] : [])) as never);
      authSpy.hasAnyRole.and.callFake((r: string[]) => r.includes('ROLE_NURSE'));
      component.loadFlow$().subscribe();
      component.activeSection.set('workboard');
      component['pendingLoads'].set(0);
      fixture.detectChanges();

      const card = (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="awaiting-triage"] .workboard-card-meta',
      );
      expect(card?.textContent?.replace(/\s+/g, ' ')).toContain(
        formatDate('2026-10-24T15:33:17Z', 'shortTime', 'en-US', '+0000').replace(/\s+/g, ' '),
      );
    });

    it('QA D769: the awaiting-triage queue shows on the default tab under "Mes patients"', () => {
      authSpy.hasAnyRole.and.callFake((r: string[]) => r.includes('ROLE_NURSE'));
      component.loadFlow$().subscribe();
      expect(component.filterMode()).toBe('me');
      expect(component.activeSection()).toBe('vitals');
      component['pendingLoads'].set(0);
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('[data-testid="awaiting-triage-open"]'))
        .withContext('a patient just checked in, on the default view')
        .toBeTruthy();
    });

    it('QA D954: the nurse closes an unseen visit from the triage card', () => {
      authSpy.hasAnyRole.and.callFake((r: string[]) => r.includes('ROLE_NURSE'));
      component.loadFlow$().subscribe();
      component['pendingLoads'].set(0);
      fixture.detectChanges();
      const btn = fixture.nativeElement.querySelector(
        '[data-testid="awaiting-triage-lwbs"]',
      ) as HTMLButtonElement;
      expect(btn).withContext('LWBS action on the triage card').toBeTruthy();
      btn.click();
      fixture.detectChanges();
      expect(component.closeUnseenEncounter()?.id).toBe('e1');
      expect(fixture.nativeElement.querySelector('app-close-unseen-dialog')).toBeTruthy();
      component.onUnseenVisitClosed();
      expect(component.closeUnseenEncounter()).toBeNull();
    });

    it('a non-nurse gets no triage list and no encounter query', () => {
      component.loadFlow$().subscribe();
      expect(encounterSpy.list).not.toHaveBeenCalled();
      expect(component.awaitingTriage()).toEqual([]);
    });
  });

  /* ── P0 #1: real SBAR handoffs ─────────────────────────────── */

  describe('QA D1402: a tile says what it counts', () => {
    const rows = [
      { id: 'a', status: 'DUE', asNeeded: false },
      { id: 'b', status: 'OVERDUE', asNeeded: false },
      { id: 'c', status: 'UPCOMING', asNeeded: false },
      { id: 'd', status: 'DUE', asNeeded: true },
    ] as unknown as NurseMedicationTask[];

    function hint(): string {
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      return el.querySelector('[data-testid="meds-as-needed-hint"]')?.textContent?.trim() ?? '';
    }

    it('reads the server when it answered, and adds the as-needed rows apart', () => {
      fixture.detectChanges();
      component.medications.set(rows);
      component.summary.set({
        assignedPatients: 1,
        vitalsDue: 0,
        medicationsDue: 9,
        medicationsOverdue: 2,
        medicationsAsNeeded: 12,
        ordersPending: 0,
        handoffsPending: 0,
        announcements: 0,
      });
      component['pendingLoads'].set(0);
      expect(component.medsDueCount()).toBe(9);
      expect(component.medsOverdueCount()).toBe(2);
      expect(component.medsAsNeededCount()).toBe(12);
      expect(hint()).toContain('NURSE.MEDICATIONS_AS_NEEDED_HINT');
    });

    it('with no summary it counts the same thing in the rows on hand', () => {
      component.medications.set(rows);
      component.summary.set(null);
      expect(component.medsDueCount()).toBe(1);
      expect(component.medsOverdueCount()).toBe(1);
      expect(component.medsAsNeededCount()).toBe(1);
    });

    it('says nothing when no order is as needed', () => {
      fixture.detectChanges();
      component.medications.set([]);
      component.summary.set(null);
      component['pendingLoads'].set(0);
      expect(hint()).toBe('');
    });
  });

  describe('MAR rows (QA D929, D949, D950, D922, D993)', () => {
    // No patientId: the name renders as text, not a router link (the spec has no router).
    const rows = [
      {
        id: 'm1',
        patientName: 'Awa',
        medication: 'Aspirine',
        dose: '250 mg',
        route: 'ORAL',
        dueTime: '2030-01-02T23:04:00',
        status: 'UPCOMING',
        lastOutcome: 'HELD',
      },
      {
        id: 'm2',
        patientName: 'Awa',
        medication: 'Morphine',
        dose: '2 mg',
        route: 'INTRAVENOUS',
        dueTime: '2030-01-01T10:00:00',
        status: 'COMPLETED',
        lastOutcome: 'REFUSED',
        controlledSubstance: true,
      },
      {
        id: 'm3',
        patientName: 'Awa',
        medication: 'Paracétamol',
        dose: '1 g',
        route: 'PO',
        dueTime: '2030-01-01T10:00:00',
        status: 'DUE',
        // QA D1225: the last dose was given early, with its reason.
        lastOutcome: 'GIVEN',
        lastGivenEarly: true,
        lastReason: 'Douleur intense, avis du médecin',
        doseHistory: [
          {
            id: 'd1',
            status: 'GIVEN',
            recordedAt: '2030-01-01T09:00:00',
            reason: 'Douleur intense, avis du médecin',
            givenEarly: true,
            overrideReason: 'Bracelet illisible',
          },
          { id: 'd0', status: 'HELD', reason: 'Patient au bloc', givenEarly: false },
        ],
      },
    ];

    function render(): HTMLElement {
      nurseServiceSpy.getMedicationMAR.and.returnValue(
        of(rows as unknown as NurseMedicationTask[]),
      );
      component.refresh();
      component.activeSection.set('medications');
      component['pendingLoads'].set(0);
      fixture.detectChanges();
      return fixture.nativeElement as HTMLElement;
    }

    it('keeps Hold available while a controlled dose awaits verification', () => {
      const held = rows.map((r) =>
        r.id === 'm3'
          ? {
              ...r,
              earlyDose: true,
              controlledSubstance: true,
              requiresPharmacistVerification: true,
              pharmacistVerified: false,
            }
          : r,
      );
      nurseServiceSpy.getMedicationMAR.and.returnValue(
        of(held as unknown as NurseMedicationTask[]),
      );
      component.refresh();
      component.activeSection.set('medications');
      component['pendingLoads'].set(0);
      fixture.detectChanges();
      const row = (fixture.nativeElement as HTMLElement)
        .querySelector('[data-testid="med-early-dose-m3"]')!
        .closest('tr')!;
      expect(row.querySelector('.action-give')).toBeNull();
      expect(row.querySelector('.action-hold')).not.toBeNull();
    });

    it('only a dose that can be recorded now offers Give, Hold and Refuse', () => {
      const el = render();
      const actionCells = Array.from(el.querySelectorAll('tr.data-row td.action-cell'));
      expect(actionCells.map((td) => !!td.querySelector('.action-give'))).toEqual([
        false,
        false,
        true,
      ]);
      expect(actionCells[1].textContent).toContain('NURSE.COURSE_ENDED');
      expect(actionCells[1].textContent).not.toContain('NURSE.DONE');
    });

    it('a held or refused last dose is shown as such, never as given', () => {
      const el = render();
      expect(el.querySelector('[data-testid="med-last-outcome-m1"]')?.textContent).toContain(
        'NURSE.LAST_DOSE',
      );
      expect(component.canRecordDose(rows[0] as never)).toBeFalse();
      expect(component.canRecordDose(rows[2] as never)).toBeTrue();
    });

    it('QA D1225: the row shows the early-dose reason and the dose history with every reason', () => {
      const el = render();
      expect(el.querySelector('[data-testid="med-last-early-m3"]')?.textContent).toContain(
        'MAR_HISTORY.EARLY',
      );
      expect(el.querySelector('[data-testid="med-last-reason-m3"]')?.textContent).toContain(
        'Douleur intense, avis du médecin',
      );
      const history = el.querySelector('[data-testid="mar-dose-history"]');
      expect(history).not.toBeNull();
      expect(el.querySelector('[data-testid="mar-dose-override-d1"]')?.textContent).toContain(
        'Bracelet illisible',
      );
      expect(el.querySelector('[data-testid="mar-dose-reason-d0"]')?.textContent).toContain(
        'Patient au bloc',
      );
      expect(el.querySelector('[data-testid="mar-dose-early-d0"]')).toBeNull();
      // A row with no closed dose carries no history and no reason.
      expect(el.querySelector('[data-testid="med-last-reason-m1"]')).toBeNull();
    });

    it('the route reads as its translated label, whatever way it was stored', () => {
      const el = render();
      const text = el.textContent ?? '';
      expect(text).toContain('PRESCRIPTIONS.ROUTES.IV');
      expect(text).toContain('PRESCRIPTIONS.ROUTES.PO');
      expect(text).not.toContain('INTRAVENOUS');
    });

    it('QA round 30: an as-needed order shows its rule and interval under the drug, as the server wrote it', () => {
      const el = render();
      expect(el.querySelector('[data-testid="med-prn-m3"]')).toBeNull();
      const label = 'Si besoin : au moins 4 h entre deux doses';
      const prn = rows.map((r) =>
        r.id === 'm3' ? { ...r, asNeeded: true, prnMinIntervalHours: 4, prnLabel: label } : r,
      );
      nurseServiceSpy.getMedicationMAR.and.returnValue(of(prn as unknown as NurseMedicationTask[]));
      component.refresh();
      component['pendingLoads'].set(0);
      fixture.detectChanges();
      expect(el.querySelector('[data-testid="med-prn-m3"]')?.textContent?.trim()).toBe(label);
    });

    it('QA D1237: a frequency the MAR cannot read is marked on its row, with a label', () => {
      const el = render();
      expect(el.querySelector('[data-testid="med-frequency-unread-m3"]')).toBeNull();
      const flagged = rows.map((r) => (r.id === 'm3' ? { ...r, frequencyUnread: true } : r));
      nurseServiceSpy.getMedicationMAR.and.returnValue(
        of(flagged as unknown as NurseMedicationTask[]),
      );
      component.refresh();
      component['pendingLoads'].set(0);
      fixture.detectChanges();
      const badge = el.querySelector('[data-testid="med-frequency-unread-m3"]');
      expect(badge?.querySelector('[aria-hidden="true"]')?.textContent?.trim()).toBe(
        'EMAR.FREQUENCY_UNREAD_CHIP',
      );
      expect(badge?.querySelector('.sr-only')?.textContent?.trim()).toBe(
        'EMAR.FREQUENCY_UNREAD_LABEL',
      );
    });

    // QA D1254 (round 26, regression of D1236): a dose inside its slot window
    // but before the minimum interval is DUE and flagged earlyDose. The row
    // keeps Give, Hold and Refuse, says it is early, and Give leads to the
    // early-dose reason dialog when the server asks why (D1210).
    it('QA D1254: an early dose keeps Give, is marked early, and its refusal opens the early-dose dialog', () => {
      const early = rows.map((r) => (r.id === 'm3' ? { ...r, earlyDose: true } : r));
      nurseServiceSpy.getMedicationMAR.and.returnValue(
        of(early as unknown as NurseMedicationTask[]),
      );
      component.refresh();
      component.activeSection.set('medications');
      component['pendingLoads'].set(0);
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      const row = el.querySelector('[data-testid="med-early-dose-m3"]')!.closest('tr')!;
      expect(row.querySelector('.action-give')).withContext('Give is offered').not.toBeNull();
      expect(row.querySelector('.action-hold')).not.toBeNull();
      expect(row.querySelector('.action-refuse')).not.toBeNull();
      expect(
        el.querySelector('[data-testid="med-early-dose-m3"] .sr-only')?.textContent?.trim(),
      ).toBe('EMAR.EARLY_DOSE.CHIP_LABEL');
      expect(el.querySelector('[data-testid="med-early-dose-m1"]')).toBeNull();

      const why = 'Dose trop rapprochée : prochaine au plus tôt à 08:33 (toutes les 1 h).';
      nurseServiceSpy.administerMedication.and.returnValue(
        throwError(() => ({
          status: 400,
          error: { message: why, field: 'earlyDoseReason', fieldErrors: { earlyDoseReason: why } },
        })),
      );
      (row.querySelector('.action-give') as HTMLButtonElement).click();
      component.reasonText.set('Pas de scanner au chevet');
      component.confirmHoldRefuse();
      expect(component.earlyDose()?.why).toBe(why);
      expect(component.earlyDoseKeys().title).toBe('EMAR.EARLY_DOSE.TITLE');
    });

    // QA D1283 (round 27; the D1004 / D1260 sibling): after a dose is recorded
    // the table reloads under the loading flag, so the row's Give button left
    // with it and focus fell to APP-NURSE-STATION. The focus rescue now waits
    // on a stand-in that is never the page host and gives focus back to the
    // row's Give when the list is back.
    it('QA D1283: after a dose is recorded (held) focus returns to the row, never the page host', async () => {
      installFocusRescue(document);
      try {
        const settle = async () => {
          await new Promise((resolve) => setTimeout(resolve, 0));
          await new Promise((resolve) => setTimeout(resolve, 0));
        };
        const el = render();
        // Hold goes through the same prompt and the same sendAdministration as
        // Give; the Give prompt holds an eMAR link this test bed has no router for.
        const holdOf = (drug: string) =>
          [...el.querySelectorAll<HTMLTableRowElement>('tr.data-row')]
            .find((r) => r.cells[1]?.textContent?.includes(drug))
            ?.querySelector<HTMLButtonElement>('.action-hold') ?? null;
        const hold = holdOf('Paracétamol')!;
        hold.focus();
        hold.click();
        fixture.detectChanges();
        await settle();
        const reload = new Subject<NurseMedicationTask[]>();
        nurseServiceSpy.getMedicationMAR.and.returnValue(reload.asObservable());
        nurseServiceSpy.administerMedication.and.returnValue(of({} as any));
        expect(el.querySelector('#mar-reason-input'))
          .withContext('the prompt is open')
          .not.toBeNull();
        component.reasonText.set('Patient au bloc');
        component.confirmHoldRefuse();
        fixture.detectChanges();
        await settle();
        expect(component.loading()).withContext('the table reloads').toBeTrue();
        expect(document.activeElement).not.toBe(el);
        expect(document.activeElement).not.toBe(document.body);
        reload.next(rows as unknown as NurseMedicationTask[]);
        reload.complete();
        component['pendingLoads'].set(0);
        fixture.detectChanges();
        await settle();
        expect(document.activeElement).toBe(holdOf('Paracétamol'));
      } finally {
        uninstallFocusRescue();
      }
    });

    /** CR-03: the documented exposure after a dose given from this table: a warning, and the dose stands. */
    it('warns on the exposure the answer carries', () => {
      nurseServiceSpy.administerMedication.and.returnValue(
        of({
          cdsAdvisories: [
            { summary: '3500 mg enregistrés', indicator: 'warning', source: { label: 'x' } },
          ],
        } as any),
      );
      component.reasonPrompt.set({ taskId: 'm3', action: 'HELD' });
      component.reasonText.set('Patient au bloc');
      component.confirmHoldRefuse();
      expect(toastSpy.warning).toHaveBeenCalledOnceWith('3500 mg enregistrés');
      expect(toastSpy.success).toHaveBeenCalled();
    });

    // QA D1265 (round 26): an unreadable frequency is refused on the same
    // field, but not for being early: its dialog has its own title.
    it('QA D1265: the refusal of an unreadable frequency opens a dialog titled for it', () => {
      const unread = rows.map((r) => (r.id === 'm3' ? { ...r, frequencyUnread: true } : r));
      component.medications.set(unread as unknown as NurseMedicationTask[]);
      // The first render starts the polling, which reads the list again.
      nurseServiceSpy.getMedicationMAR.and.returnValue(
        of(unread as unknown as NurseMedicationTask[]),
      );
      const why = 'La fréquence « quand il veut » ne peut pas être lue comme un horaire.';
      nurseServiceSpy.administerMedication.and.returnValue(
        throwError(() => ({
          status: 400,
          error: { message: why, field: 'earlyDoseReason', fieldErrors: { earlyDoseReason: why } },
        })),
      );
      component.administerMedication('m3');
      component.reasonText.set('Pas de scanner au chevet');
      component.confirmHoldRefuse();
      expect(component.earlyDoseKeys()).toEqual({
        title: 'EMAR.FREQUENCY_UNREAD_DIALOG.TITLE',
        label: 'EMAR.FREQUENCY_UNREAD_DIALOG.REASON_LABEL',
        confirm: 'EMAR.FREQUENCY_UNREAD_DIALOG.CONFIRM',
      });
      // The Give prompt underneath holds a chart link this test bed has no router for.
      component.reasonPrompt.set(null);
      fixture.detectChanges();
      const title = (fixture.nativeElement as HTMLElement)
        .querySelector('app-reason-dialog h2')
        ?.textContent?.trim();
      expect(title).toBe('EMAR.FREQUENCY_UNREAD_DIALOG.TITLE');
    });

    it('a controlled substance is marked on its row', () => {
      const el = render();
      expect(el.querySelector('[data-testid="med-controlled-m2"]')).toBeTruthy();
      expect(el.querySelector('[data-testid="med-controlled-m3"]')).toBeNull();
    });

    it('a dose due on another day shows its date', () => {
      expect(component.isDueToday('2030-01-02T23:04:00')).toBeFalse();
      const now = new Date();
      const pad = (n: number) => String(n).padStart(2, '0');
      const todayUtc = `${now.getUTCFullYear()}-${pad(now.getUTCMonth() + 1)}-${pad(now.getUTCDate())}T${pad(now.getUTCHours())}:${pad(now.getUTCMinutes())}:00`;
      expect(component.isDueToday(todayUtc)).toBeTrue();
    });

    it('the hold/refuse reason box has a label', () => {
      component.promptHoldRefuse('m3', 'HELD');
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      const box = el.querySelector('#mar-reason-input');
      expect(box).toBeTruthy();
      expect(el.querySelector('label[for="mar-reason-input"]')).toBeTruthy();
    });
  });

  it('submitCreateHandoff requires patient and direction before posting', () => {
    component.openHandoffCreate();
    component.submitCreateHandoff();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(nurseServiceSpy.createHandoff).not.toHaveBeenCalled();
  });

  it('submitCreateHandoff refuses an empty Situation (QA D331)', () => {
    component.openHandoffCreate();
    component.onHandoffPatientChange({ id: 'p1' } as PatientResponse);
    component.updateHandoffField('direction', 'SHIFT_CHANGE');
    component.updateHandoffField('situation', '   ');
    component.submitCreateHandoff();
    expect(toastSpy.error).toHaveBeenCalledWith('NURSE.TOAST.HANDOFF_SITUATION_REQUIRED');
    expect(nurseServiceSpy.createHandoff).not.toHaveBeenCalled();
  });

  it('submitCreateHandoff posts the SBAR form, toasts, and closes the dialog', () => {
    const created: NurseHandoff = {
      id: 'h9',
      patientId: 'p1',
      patientName: 'Bea Ward',
      direction: 'SHIFT_CHANGE',
      updatedAt: '2026-08-20T10:00:00',
      note: 'Stable.',
      background: null,
      assessment: null,
      recommendation: null,
      status: 'PENDING',
      createdByName: 'Nina Nurse',
    };
    nurseServiceSpy.createHandoff.and.returnValue(of(created));

    component.openHandoffCreate();
    component.onHandoffPatientChange({ id: 'p1' } as PatientResponse);
    component.updateHandoffField('direction', 'SHIFT_CHANGE');
    component.updateHandoffField('situation', 'Stable.');
    component.updateHandoffField('recipientUserId', 'u-2');
    component.submitCreateHandoff();

    expect(nurseServiceSpy.createHandoff).toHaveBeenCalledWith(
      jasmine.objectContaining({
        patientId: 'p1',
        direction: 'SHIFT_CHANGE',
        situation: 'Stable.',
        recipientUserId: 'u-2',
      }),
    );
    expect(toastSpy.success).toHaveBeenCalled();
    expect(component.handoffCreateOpen()).toBeFalse();
  });

  // QA D1352 (round 30, flagged by fix/r30-portal-forms): the server refuses
  // a handoff recipient on recipientUserId; the shared mapper marks the select.
  it('QA D1352: a refusal on recipientUserId reaches the recipient select', () => {
    component.openHandoffCreate();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(fieldControlFor(host, 'recipientUserId')?.id).toBe('ho-recipient');
  });

  it('QA D776: a handoff with no recipient is not posted', () => {
    component.openHandoffCreate();
    expect(component.handoffRecipients().map((r) => r.userId)).toEqual(['u-2']);
    component.onHandoffPatientChange({ id: 'p1' } as PatientResponse);
    component.updateHandoffField('direction', 'SHIFT_CHANGE');
    component.updateHandoffField('situation', 'Stable.');
    component.submitCreateHandoff();
    expect(toastSpy.error).toHaveBeenCalledWith('NURSE.TOAST.HANDOFF_RECIPIENT_REQUIRED');
    expect(nurseServiceSpy.createHandoff).not.toHaveBeenCalled();
  });

  it('QA D776: Complete is offered only on a handoff the server says the viewer may complete', () => {
    const base = {
      patientId: 'p1',
      patientName: 'Bea Ward',
      direction: 'SHIFT_CHANGE',
      updatedAt: '2026-10-24T10:00:00',
      note: 'Stable.',
      background: null,
      assessment: null,
      recommendation: null,
      status: 'PENDING',
      createdByName: 'Nina Nurse',
    };
    expect(
      component.canCompleteHandoff({
        ...base,
        id: 'mine-to-give',
        completableByMe: false,
      } as NurseHandoff),
    ).toBeFalse();
    expect(component.canCompleteHandoff({ ...base, id: 'legacy' } as NurseHandoff)).toBeFalse();
    expect(
      component.canCompleteHandoff({ ...base, id: 'to-me', completableByMe: true } as NurseHandoff),
    ).toBeTrue();
  });

  it('QA D1075: the handoff card shows when it was reported, not when it was completed', () => {
    const h = {
      id: 'h1',
      patientId: 'p1',
      patientName: 'Bea Ward',
      direction: 'SHIFT_CHANGE',
      createdAt: '2026-10-30T13:33:43',
      updatedAt: '2026-10-30T13:34:02',
      completedAt: '2026-10-30T13:34:02',
      note: 'Stable.',
      background: null,
      assessment: null,
      recommendation: null,
      status: 'COMPLETED',
      createdByName: 'Nina Nurse',
    } as NurseHandoff;
    expect(component.handoffReportedAt(h)).toBe('2026-10-30T13:33:43');
    // A server that predates createdAt still shows a time.
    expect(component.handoffReportedAt({ ...h, createdAt: undefined })).toBe('2026-10-30T13:34:02');
  });

  it('QA D1077: the ward vitals offer head circumference only on the growth age rule', () => {
    const lookup = spyOn(TestBed.inject(PatientService), 'getById');
    lookup.and.returnValue(of({ id: 'p65', dateOfBirth: '1961-05-01' } as PatientResponse));
    component.recordVitals('p65', 'Daouda Traoré');
    expect(component.showHeadCircumference()).withContext('65 years old').toBeFalse();
    lookup.and.returnValue(of({ id: 'p1', dateOfBirth: '2025-03-01' } as PatientResponse));
    component.recordVitals('p1', 'Bébé');
    expect(component.showHeadCircumference()).withContext('infant').toBeTrue();
  });

  describe('QA D6008: opened from the patient record', () => {
    const PID = '11111111-2222-4333-8444-555555555555';
    const RETURN = `/patients/${PID}?tab=vitals`;

    async function openWith(
      query: string,
      patient: ReturnType<PatientService['getById']> = of({
        id: PID,
        firstName: 'Awa',
        lastName: 'Sanou',
      } as PatientResponse),
    ) {
      const router = TestBed.inject(Router);
      await router.navigateByUrl('/?' + query);
      const lookup = spyOn(TestBed.inject(PatientService), 'getById').and.returnValue(patient);
      const navigate = router.navigate as jasmine.Spy;
      navigate.calls.reset();
      const fresh = TestBed.createComponent(NurseStationComponent);
      fresh.componentInstance.ngOnInit();
      const back = spyOn(router, 'navigateByUrl').and.resolveTo(true);
      return { station: fresh.componentInstance, back, navigate, lookup };
    }

    it('clears the link from the URL and the history once read, so Back never reopens the form', async () => {
      const { station, navigate } = await openWith(
        `record=vitals&patientId=${PID}&returnTo=${encodeURIComponent(RETURN)}`,
      );
      const clear = navigate.calls
        .allArgs()
        .find(([commands, extras]) => commands.length === 0 && extras?.replaceUrl);
      expect(clear)
        .withContext('router.navigate([], { queryParams: {}, replaceUrl })')
        .toBeDefined();
      expect(clear![1].queryParams).toEqual({});
      station.ngOnDestroy();
    });

    it('reads the patient in the acting hospital', async () => {
      const { station, lookup } = await openWith(`record=vitals&patientId=${PID}`);
      expect(lookup.calls.mostRecent().args).toEqual([PID, 'h1']);
      station.ngOnDestroy();
    });

    it('opens no form, and says so, when the patient cannot be read', async () => {
      const { station } = await openWith(
        `record=care-note&patientId=${PID}&returnTo=${encodeURIComponent(RETURN)}`,
        throwError(() => new Error('403')),
      );
      expect(station.careNoteFor()).toBeNull();
      expect(station.vitalsCaptureFor()).toBeNull();
      expect(toastSpy.error).toHaveBeenCalledWith('NURSE.RECORD_PATIENT_LOAD_FAILED');
      station.ngOnDestroy();
    });

    it("opens this station's vitals form for that patient, then goes back to the record", async () => {
      const { station, back } = await openWith(
        `record=vitals&patientId=${PID}&returnTo=${encodeURIComponent(RETURN)}`,
      );
      expect(station.vitalsCaptureFor()).toEqual({ patientId: PID, patientName: 'Awa Sanou' });
      station.closeVitalsDialog();
      expect(back).toHaveBeenCalledWith(RETURN, { replaceUrl: true });
      station.ngOnDestroy();
    });

    it("opens this station's care-note form for that patient, then goes back to the record", async () => {
      const ret = `/patients/${PID}?tab=nursing-notes`;
      const { station, back } = await openWith(
        `record=care-note&patientId=${PID}&returnTo=${encodeURIComponent(ret)}`,
      );
      expect(station.careNoteFor()).toEqual({ patientId: PID, patientName: 'Awa Sanou' });
      station.closeCareNote();
      expect(back).toHaveBeenCalledWith(ret, { replaceUrl: true });
      station.ngOnDestroy();
    });

    it('never goes back anywhere but a patient record', async () => {
      const { station, back } = await openWith(
        `record=vitals&patientId=${PID}&returnTo=${encodeURIComponent('https://example.org/x')}`,
      );
      expect(station.vitalsCaptureFor()?.patientId).toBe(PID);
      station.closeVitalsDialog();
      expect(back).not.toHaveBeenCalled();
      station.ngOnDestroy();
    });

    it("never goes back to another patient's record", async () => {
      const other = '99999999-2222-4333-8444-555555555555';
      const { station, back } = await openWith(
        `record=vitals&patientId=${PID}&returnTo=${encodeURIComponent(`/patients/${other}?tab=vitals`)}`,
      );
      expect(station.vitalsCaptureFor()?.patientId).toBe(PID);
      station.closeVitalsDialog();
      expect(back).not.toHaveBeenCalled();
      station.ngOnDestroy();
    });

    it('opens nothing for an id that is not a patient id', async () => {
      const { station } = await openWith('record=vitals&patientId=not-an-id');
      expect(station.vitalsCaptureFor()).toBeNull();
      station.ngOnDestroy();
    });
  });

  it('completeHandoff calls the service and refreshes', () => {
    nurseServiceSpy.completeHandoff.and.returnValue(of(void 0));
    component.completeHandoff('h1');
    expect(nurseServiceSpy.completeHandoff).toHaveBeenCalledWith('h1');
    expect(toastSpy.success).toHaveBeenCalled();
  });

  it('the completed-handoffs view requests status=COMPLETED — the parameter that had no caller', () => {
    // PR #462 added ?status= server-side; the 2026-08-22 re-verification found
    // the portal service physically could not send it. This pins the caller.
    nurseServiceSpy.getHandoffs.calls.reset();
    nurseServiceSpy.getHandoffs.and.returnValue(of([]));

    component.setHandoffView('COMPLETED');

    expect(nurseServiceSpy.getHandoffs).toHaveBeenCalledWith(
      jasmine.objectContaining({ status: 'COMPLETED' }),
    );
    expect(component.handoffView()).toBe('COMPLETED');

    component.setHandoffView('PENDING');
    expect(component.handoffView()).toBe('PENDING');
  });

  // ── Announcements sidebar layout ──────────────────────────────
  //
  // Reported from production: the "No announcements" card sat mid-page,
  // level with the tab row, and the 260px column it reserved squeezed the
  // tabs until Inbox wrapped onto a second line.

  it('renders no announcements sidebar when there is nothing to announce', () => {
    fixture.detectChanges();

    expect(component.announcements().length).toBe(0);
    expect(fixture.nativeElement.querySelector('.announcements-sidebar')).toBeNull();
  });

  it('drops the reserved sidebar column when the sidebar is absent', () => {
    // Without this the content panel stays 260px narrow to hold a sidebar
    // that is not rendered.
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.station-layout.no-sidebar')).not.toBeNull();
  });

  it('renders the sidebar once an announcement exists', () => {
    nurseServiceSpy.getAnnouncements.and.returnValue(
      of([
        {
          id: 'a-1',
          text: 'Fire drill at 14:00',
          category: 'SAFETY',
          createdAt: '2026-08-25T10:00:00',
          startsAt: '2026-08-25T09:00:00',
          expiresAt: '2026-08-26T09:00:00',
        },
      ]),
    );

    component.ngOnInit();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.announcements-sidebar')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.station-layout.no-sidebar')).toBeNull();
  });

  it('keeps the tabs out of the sidebar column so they get the full width', () => {
    // The tabs used to live inside .main-content, sharing the grid row with
    // the sidebar. That is what made them wrap.
    fixture.detectChanges();

    const tabs = fixture.nativeElement.querySelector('.section-tabs');
    expect(tabs).not.toBeNull();
    expect(tabs.closest('.station-layout')).toBeNull();
  });

  it('translates the vitals-round type the server used to spell in English', () => {
    // NurseTaskServiceImpl stamped the words "Full Set" and "Routine", so a
    // French nurse read English here whatever the portal did. It sends
    // FULL_SET / ROUTINE now and the column translates them.
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      PORTAL: { ENUM: { VITAL_TASK_TYPE: { FULL_SET: 'Bilan complet', ROUTINE: 'Routine' } } },
    });
    // ngOnInit runs on the first detectChanges and the spies return of([]),
    // which would overwrite the row below. Let it settle first.
    fixture.detectChanges();
    component.vitals.set([
      {
        id: 'v-1',
        // No patientId: the name cell then renders a plain div instead of a
        // routerLink, so this test needs no router wiring to reach the type cell.
        patientId: '',
        patientName: 'Awa Traoré',
        type: 'FULL_SET',
        dueTime: '2026-09-14T10:00:00',
        overdue: true,
      },
    ]);
    component.activeSection.set('vitals');
    fixture.detectChanges();

    const cells = Array.from(
      fixture.nativeElement.querySelectorAll('td') as NodeListOf<HTMLElement>,
    ).map((el) => (el.textContent ?? '').trim());
    expect(cells).toContain('Bilan complet');
    expect(cells).not.toContain('FULL_SET');
    // Deliberately no assertion against the old server literal "Full Set":
    // this spec sets the signal directly, so that string is not in its
    // universe and the check could never fail. NurseTaskServiceImplTest
    // pins the wire value instead.
  });

  describe('QA D1330 (round 29): an empty vitals save is refused inline, not by a toast alone', () => {
    afterEach(() => (fixture.nativeElement as HTMLElement).remove());

    it('the press marks Température with the "at least one reading" reason and sends nothing', () => {
      document.body.appendChild(fixture.nativeElement);
      component.recordVitals('p1', 'Awa');
      fixture.detectChanges();
      const marked = expectEmptySubmitRefusal(fixture, {
        button: '[data-testid="vitals-save"]',
        alsoMarked: ['vf-temp'],
        sent: nurseServiceSpy.captureVitals,
      });
      expect(marked).toEqual(['vf-temp']);
      // Round 29 merge: the save has no submit guard any more (#1031's D1342 rule);
      // submitVitals itself puts the reason under Température.
      const temp = (fixture.nativeElement as HTMLElement).querySelector('#vf-temp');
      const reasonId = temp?.getAttribute('aria-describedby') ?? '';
      const reason = (fixture.nativeElement as HTMLElement).querySelector(`#${reasonId}`);
      expect(reason?.textContent).toContain('NURSE.TOAST.VITALS_REQUIRED');
      expect(toastSpy.error).not.toHaveBeenCalled();
    });

    it('one reading is enough: the guard lets the save through (negative control)', () => {
      nurseServiceSpy.captureVitals.and.returnValue(of({}));
      component.recordVitals('p1', 'Awa');
      component.updateVitalsField('heartRateBpm', '80');
      fixture.detectChanges();
      expect(component.vitalsBlockReason()).toBeFalse();
      expect(component.vitalsGuardFieldIds()).toEqual([]);
      component.submitVitals();
      expect(nurseServiceSpy.captureVitals).toHaveBeenCalled();
    });

    it('an unreadable temperature beside a valid heart rate is refused and marked; nothing is sent', () => {
      document.body.appendChild(fixture.nativeElement);
      component.recordVitals('p1', 'Awa');
      fixture.detectChanges();
      const root = fixture.nativeElement as HTMLElement;
      const temp = root.querySelector<HTMLInputElement>('#vf-temp')!;
      // Typed through the browser's own editing path: "1e" is not a number in
      // any engine, and the field reports an empty value (validity.badInput).
      temp.focus();
      document.execCommand('insertText', false, '1e');
      expect(temp.value).toBe('');
      expect(temp.validity.badInput).toBeTrue();
      component.updateVitalsField('heartRateBpm', '80');
      fixture.detectChanges();

      root.querySelector<HTMLButtonElement>('[data-testid="vitals-save"]')!.click();

      expect(nurseServiceSpy.captureVitals).not.toHaveBeenCalled();
      expect(temp.getAttribute('aria-invalid')).toBe('true');
      expect(root.querySelector('#vf-temp-invalid-msg')?.textContent).toBe('COMMON.NUMBER_INVALID');
      expect(root.querySelector('#vf-hr')?.getAttribute('aria-invalid')).toBeNull();
      expect(toastSpy.error).toHaveBeenCalledWith('COMMON.NUMBER_INVALID');

      // Corrected: sent, with both readings.
      nurseServiceSpy.captureVitals.and.returnValue(of({}));
      temp.focus();
      temp.select();
      document.execCommand('insertText', false, '37.5');
      component.updateVitalsField('temperatureCelsius', temp.value);
      component.submitVitals();
      expect(nurseServiceSpy.captureVitals).toHaveBeenCalledWith(
        'p1',
        jasmine.objectContaining({ temperatureCelsius: 37.5, heartRateBpm: 80 }),
      );
    });

    it('QA R110-01: "37" then "e" typed key by key stays in Température, and the set is not saved without it', () => {
      document.body.appendChild(fixture.nativeElement);
      component.recordVitals('p1', 'Awa');
      fixture.detectChanges();
      const root = fixture.nativeElement as HTMLElement;
      const temp = root.querySelector<HTMLInputElement>('#vf-temp')!;
      const hr = root.querySelector<HTMLInputElement>('#vf-hr')!;
      typeKeys(hr, ['8', '0'], () => fixture.detectChanges());
      // Each key gets its change detection, as in the app: "37" is a reading, "37e" is not.
      typeKeys(temp, ['3', '7', 'e'], () => fixture.detectChanges());
      // The binding wrote the emptied model back and wiped the text. The field fills the model from
      // (numberInput), silent while the text is unreadable: the model keeps 37, nothing is written back,
      // and the text stays (PR #1728 review: no write of the page's is held back to keep it).
      expect(temp.validity.badInput).toBeTrue();
      expect(component.vitalsForm().temperatureCelsius).toBe(37);

      root.querySelector<HTMLButtonElement>('[data-testid="vitals-save"]')!.click();
      fixture.detectChanges();

      expect(nurseServiceSpy.captureVitals).not.toHaveBeenCalled();
      expect(temp.validity.badInput).toBeTrue();
      expect(root.querySelector('#vf-temp-invalid-msg')?.textContent).toBe('COMMON.NUMBER_INVALID');
    });

    it('review of #1728: "7" then "7e" hides the glucose equivalents, a unit change shows none, a number shows them again', () => {
      document.body.appendChild(fixture.nativeElement);
      component.recordVitals('p1', 'Awa');
      fixture.detectChanges();
      const root = fixture.nativeElement as HTMLElement;
      const glucose = root.querySelector<HTMLInputElement>('#vf-glucose')!;
      const equivalents = () =>
        root.querySelector('#vf-glucose-equivalents')?.textContent?.trim() ?? '';

      typeKeys(glucose, ['7'], () => fixture.detectChanges());
      expect(equivalents()).toContain('NURSE.BLOOD_GLUCOSE_EQUIVALENT');

      // "7e" is no number: the model keeps 7 (numberInput is silent), the 7's equivalents must go.
      typeKeys(glucose, ['7', 'e'], () => fixture.detectChanges());
      expect(glucose.validity.badInput).toBeTrue();
      expect(equivalents())
        .withContext('no equivalent of a number the field no longer holds')
        .toBe('');

      // A unit change re-reads the stale 7 in the new unit: still nothing shown.
      component.setGlucoseUnit('G_L');
      fixture.detectChanges();
      expect(equivalents()).withContext('no recalculated stale value').toBe('');
      component.submitVitals();
      expect(nurseServiceSpy.captureVitals).not.toHaveBeenCalled();

      // A corrected reading shows its own equivalents again.
      typeKeys(glucose, ['1.26'], () => fixture.detectChanges());
      expect(glucose.validity.badInput).toBeFalse();
      expect(component.vitalsForm().bloodGlucoseMgDl).toBe(126);
      expect(equivalents()).toContain('NURSE.BLOOD_GLUCOSE_EQUIVALENT');
    });

    it('PR #1728 review: "37e" stays when the dialog renders only after later tasks (no echo is produced)', async () => {
      document.body.appendChild(fixture.nativeElement);
      component.recordVitals('p1', 'Awa');
      fixture.detectChanges();
      const temp = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
        '#vf-temp',
      )!;
      typeKeys(temp, ['3', '7'], () => fixture.detectChanges());
      typeKeys(temp, ['37', 'e']);
      await new Promise<void>((resolve) => setTimeout(resolve));
      await new Promise<void>((resolve) => setTimeout(resolve));
      fixture.detectChanges();
      expect(temp.validity.badInput).toBeTrue();
      component.submitVitals();
      expect(nurseServiceSpy.captureVitals).not.toHaveBeenCalled();
    });

    it('PR #1714 review: a reading that turns unreadable mid-typing keeps what was typed (it was wiped)', () => {
      document.body.appendChild(fixture.nativeElement);
      component.recordVitals('p1', 'Awa');
      fixture.detectChanges();
      const temp = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
        '#vf-temp',
      )!;
      temp.focus();
      document.execCommand('insertText', false, '37');
      fixture.detectChanges();
      expect(component.vitalsForm().temperatureCelsius).toBe(37);
      // The next key makes the text unreadable (Safari reads "37," and "37."
      // as empty; Chrome reads "37e" so): the field reads as empty. The model
      // used to follow, and its binding wrote "" back over the digits.
      document.execCommand('insertText', false, 'e');
      fixture.detectChanges();
      expect(temp.validity.badInput).toBeTrue();
      // Corrected with the keyboard, the reading is exactly what is shown.
      document.execCommand('delete');
      document.execCommand('insertText', false, '.5');
      fixture.detectChanges();
      expect(temp.value).toBe('37.5');
      expect(component.vitalsForm().temperatureCelsius).toBe(37.5);
    });

    it('an unreadable temperature alone says it is not a number, not that the dialog is empty', () => {
      document.body.appendChild(fixture.nativeElement);
      component.recordVitals('p1', 'Awa');
      fixture.detectChanges();
      const temp = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
        '#vf-temp',
      )!;
      temp.focus();
      document.execCommand('insertText', false, '1e');
      component.submitVitals();
      expect(nurseServiceSpy.captureVitals).not.toHaveBeenCalled();
      expect(
        (fixture.nativeElement as HTMLElement).querySelector('#vf-temp-invalid-msg')?.textContent,
      ).toBe('COMMON.NUMBER_INVALID');
    });

    it('a method call that bypasses the button is refused the same way', () => {
      component.recordVitals('p1', 'Awa');
      fixture.detectChanges();
      component.submitVitals();
      expect(nurseServiceSpy.captureVitals).not.toHaveBeenCalled();
      expect(
        (fixture.nativeElement as HTMLElement)
          .querySelector('#vf-temp')
          ?.getAttribute('aria-invalid'),
      ).toBe('true');
    });
  });

  it('refuses an impossible vital reading before it reaches the server (QA D29)', () => {
    component.recordVitals('p1', 'Awa');
    component.updateVitalsField('temperatureCelsius', '45');
    component.updateVitalsField('heartRateBpm', '80');
    component.submitVitals();
    expect(nurseServiceSpy.captureVitals).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('VITAL_LIMITS.TEMPERATURE');
  });

  it('QA D1306 class: every implausible vital is marked at once, each with its own bounds', () => {
    component.recordVitals('p1', 'Awa');
    component.updateVitalsField('temperatureCelsius', '45');
    component.updateVitalsField('heartRateBpm', '400');
    component.updateVitalsField('spo2Percent', '97');
    fixture.detectChanges();
    component.submitVitals();
    expect(nurseServiceSpy.captureVitals).not.toHaveBeenCalled();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('#vf-temp')?.getAttribute('aria-invalid')).toBe('true');
    expect(root.querySelector('#vf-hr')?.getAttribute('aria-invalid')).toBe('true');
    expect(root.querySelector('#vf-spo2')?.getAttribute('aria-invalid')).toBeNull();
    expect(root.querySelector('#vf-temp-invalid-msg')?.textContent).toBe(
      'VITAL_LIMITS.TEMPERATURE',
    );
    expect(root.querySelector('#vf-hr-invalid-msg')?.textContent).toBe('VITAL_LIMITS.HEART_RATE');
    // Fixed and sent again: the marks go.
    nurseServiceSpy.captureVitals.and.returnValue(of({}));
    component.updateVitalsField('temperatureCelsius', '37');
    component.updateVitalsField('heartRateBpm', '80');
    component.submitVitals();
    expect(root.querySelector('[aria-invalid="true"]')).toBeNull();
  });

  it('QA D1564: a newborn set is saved and the newborn warning from the server is shown', () => {
    nurseServiceSpy.captureVitals.and.returnValue(
      of({
        clinicallySignificant: true,
        newbornAlerts: [
          {
            code: 'newborn-heart-rate',
            severity: 'URGENT',
            type: 'CARDIOVASCULAR',
            message: 'Recheck now.',
          },
        ],
      }),
    );
    component.recordVitals('p1', 'Bebe');
    component.updateVitalsField('heartRateBpm', '80');
    component.submitVitals();
    expect(toastSpy.success).toHaveBeenCalled();
    expect(toastSpy.push).toHaveBeenCalledWith(
      'warning',
      jasmine.stringMatching(/NEWBORN_WARNING_URGENT.*Recheck now\./),
      jasmine.any(Number),
    );
  });

  it('r54: sends the ticked organ-damage signs and shows the adult warning from the server', () => {
    nurseServiceSpy.captureVitals.and.returnValue(
      of({
        clinicallySignificant: true,
        hypertensionAlerts: [
          {
            code: 'adult-severe-hypertension',
            severity: 'URGENT',
            type: 'HYPERTENSION',
            message: 'Urgent medical review required.',
          },
        ],
      }),
    );
    component.recordVitals('p1', 'Awa');
    component.updateVitalsOrganDamage(['CHEST_PAIN']);
    expect(component.vitalsHasReading())
      .withContext('a ticked sign alone is not a reading')
      .toBeFalse();
    component.updateVitalsField('systolicBpMmHg', '190');
    component.submitVitals();
    expect(nurseServiceSpy.captureVitals.calls.mostRecent().args[1].organDamageSymptoms).toEqual([
      'CHEST_PAIN',
    ]);
    expect(toastSpy.push).toHaveBeenCalledWith(
      'error',
      jasmine.stringMatching(/ADULT_HTN_URGENT.*Urgent medical review required\./),
      jasmine.any(Number),
    );
  });

  it('policy 2026-11-20: sends the ticked maternal concerns and shows the maternal warning from the server', () => {
    nurseServiceSpy.captureVitals.and.returnValue(
      of({
        clinicallySignificant: true,
        maternalAlerts: [
          {
            code: 'mews-low-medium',
            severity: 'WARNING',
            type: 'MATERNAL_EARLY_WARNING',
            message: 'Score 2: review within 30 minutes.',
          },
        ],
      }),
    );
    component.recordVitals('p1', 'Awa');
    component.updateVitalsMaternalConcerns(['VAGINAL_BLEEDING']);
    expect(component.vitalsHasReading())
      .withContext('a ticked concern alone is not a reading')
      .toBeFalse();
    component.updateVitalsField('heartRateBpm', '125');
    component.submitVitals();
    expect(nurseServiceSpy.captureVitals.calls.mostRecent().args[1].maternalConcerns).toEqual([
      'VAGINAL_BLEEDING',
    ]);
    expect(toastSpy.push).toHaveBeenCalledWith(
      'warning',
      jasmine.stringMatching(/MATERNAL_EWS_PAGED.*Score 2: review within 30 minutes\./),
      jasmine.any(Number),
    );
  });

  // QA r128: the block is hidden once the patient is read as male; what was ticked first was still sent.
  it('QA r128: a maternal concern ticked before the patient is read as male is cleared and never sent', () => {
    const lookup = new Subject<PatientResponse>();
    spyOn(TestBed.inject(PatientService), 'getById').and.returnValue(lookup);
    nurseServiceSpy.captureVitals.and.returnValue(of({}));
    component.recordVitals('p-m', 'Patient Test');
    expect(component.showVitalsMaternalConcerns())
      .withContext('offered while the sex is not known')
      .toBeTrue();
    component.updateVitalsMaternalConcerns(['VAGINAL_BLEEDING']);
    component.updateVitalsField('headCircumferenceCm', '56');

    lookup.next({ id: 'p-m', gender: 'MALE', dateOfBirth: '1961-05-01' } as PatientResponse);
    expect(component.showVitalsMaternalConcerns()).toBeFalse();
    expect(component.vitalsForm().maternalConcerns)
      .withContext('nothing ticked behind the block')
      .toBeUndefined();
    expect(component.vitalsForm().headCircumferenceCm).toBeUndefined();
    expect(component.vitalsHasReading())
      .withContext('a hidden head circumference is not a reading')
      .toBeFalse();

    component.updateVitalsField('heartRateBpm', '80');
    component.submitVitals();
    const sent = nurseServiceSpy.captureVitals.calls.mostRecent().args[1];
    expect(sent.maternalConcerns).toBeUndefined();
    expect(sent.headCircumferenceCm).toBeUndefined();
  });

  it('QA r128: the save sends nothing from a hidden block, whatever the form holds', () => {
    spyOn(TestBed.inject(PatientService), 'getById').and.returnValue(
      of({ id: 'p-m', gender: 'Homme', dateOfBirth: '1961-05-01' } as PatientResponse),
    );
    nurseServiceSpy.captureVitals.and.returnValue(of({}));
    component.recordVitals('p-m', 'Patient Test');
    // Held by the form although the blocks are hidden: the save is the rule that must hold.
    component.updateVitalsMaternalConcerns(['STAFF_CONCERNED']);
    component.updateVitalsField('headCircumferenceCm', '56');
    expect(component.vitalsHasReading()).toBeFalse();
    component.updateVitalsField('heartRateBpm', '80');
    component.submitVitals();
    const sent = nurseServiceSpy.captureVitals.calls.mostRecent().args[1];
    expect(sent.maternalConcerns).toBeUndefined();
    expect(sent.headCircumferenceCm).toBeUndefined();
    expect(sent.heartRateBpm).toBe(80);
  });

  it('policy 2026-11-20: no ticked concern is sent as nothing', () => {
    nurseServiceSpy.captureVitals.and.returnValue(of({}));
    component.recordVitals('p1', 'Awa');
    component.updateVitalsMaternalConcerns(['STAFF_CONCERNED']);
    component.updateVitalsMaternalConcerns([]);
    component.updateVitalsField('heartRateBpm', '80');
    component.submitVitals();
    expect(
      nurseServiceSpy.captureVitals.calls.mostRecent().args[1].maternalConcerns,
    ).toBeUndefined();
  });

  it('r54: no ticked sign is sent as nothing', () => {
    nurseServiceSpy.captureVitals.and.returnValue(of({}));
    component.recordVitals('p1', 'Awa');
    component.updateVitalsOrganDamage(['DYSPNEA']);
    component.updateVitalsOrganDamage([]);
    component.updateVitalsField('systolicBpMmHg', '120');
    component.submitVitals();
    expect(
      nurseServiceSpy.captureVitals.calls.mostRecent().args[1].organDamageSymptoms,
    ).toBeUndefined();
  });

  it('a set with no newborn warning shows none', () => {
    nurseServiceSpy.captureVitals.and.returnValue(of({ newbornAlerts: [] }));
    component.recordVitals('p1', 'Awa');
    component.updateVitalsField('heartRateBpm', '80');
    component.submitVitals();
    expect(toastSpy.push).not.toHaveBeenCalled();
  });

  it('sends plausible vitals and shows the server field message on a 400', () => {
    nurseServiceSpy.captureVitals.and.returnValue(
      throwError(() => ({
        status: 400,
        error: { fieldErrors: { spo2Percent: 'SpO2 out of range' } },
      })),
    );
    component.recordVitals('p1', 'Awa');
    component.updateVitalsField('spo2Percent', '97');
    component.submitVitals();
    // QA D1043: the unticked oxygen box is sent as false.
    expect(nurseServiceSpy.captureVitals).toHaveBeenCalledWith('p1', {
      spo2Percent: 97,
      onOxygen: false,
      // Offline phase 1: every set carries an identifier of its own.
      clientRequestId: jasmine.any(String),
    });
    expect(toastSpy.error).toHaveBeenCalledWith('SpO2 out of range');
  });

  it('QA D1043: an untouched oxygen box alone is not a vitals set; with readings it is sent as false', () => {
    component.recordVitals('p1', 'Awa');
    component.updateVitalsOnOxygen(false);
    component.submitVitals();
    expect(nurseServiceSpy.captureVitals).not.toHaveBeenCalled();
  });

  it('QA D1045: the ward pain score is sent with the vitals', () => {
    nurseServiceSpy.captureVitals.and.returnValue(of({}));
    component.recordVitals('p1', 'Awa');
    component.updateVitalsField('painScale', '6');
    component.submitVitals();
    expect(nurseServiceSpy.captureVitals).toHaveBeenCalledWith('p1', {
      painScale: 6,
      onOxygen: false,
      // Offline phase 1: every set carries an identifier of its own.
      clientRequestId: jasmine.any(String),
    });
  });

  describe('offline phase 1: vital signs with no connection', () => {
    const unanswered = (status: number) => throwError(() => new HttpErrorResponse({ status }));
    let queue: OfflineVitalsQueueService;
    let connectivity: ConnectivityService;

    beforeEach(() => {
      queue = TestBed.inject(OfflineVitalsQueueService);
      connectivity = TestBed.inject(ConnectivityService);
      connectivity.state.set('online');
      spyOn(queue, 'available').and.returnValue(true);
      spyOn(queue, 'author').and.returnValue('owner-a');
      spyOn(queue, 'enqueue').and.callFake((id, content, captured) =>
        Promise.resolve({
          ...content,
          id,
          capturedAt: captured?.wall ?? 1,
          status: 'pending',
          attempts: 0,
        }),
      );
    });

    afterEach(() => connectivity.state.set('online'));

    it('keeps the set on the device, under the identifier it was sent with, when the server does not answer', async () => {
      nurseServiceSpy.captureVitals.and.returnValue(unanswered(0));
      component.recordVitals('p1', 'Awa');
      component.updateVitalsField('heartRateBpm', '118');
      component.submitVitals();
      await fixture.whenStable();

      const sentId = nurseServiceSpy.captureVitals.calls.mostRecent().args[1].clientRequestId;
      expect(sentId).toEqual(jasmine.any(String));
      // One identifier for the request whose answer was lost and for the copy kept: one set.
      expect(queue.enqueue).toHaveBeenCalledOnceWith(
        sentId as string,
        {
          patientId: 'p1',
          patientName: 'Awa',
          hospitalId: 'h1',
          request: { heartRateBpm: 118, onOxygen: false },
        },
        jasmine.objectContaining({ wall: jasmine.any(Number), steady: jasmine.any(Number) }),
        // Bound to the account that entered it: the queue keeps it for nobody else.
        'owner-a',
      );
      expect(toastSpy.warning).toHaveBeenCalledWith('OFFLINE.TOAST.KEPT');
      expect(toastSpy.error).not.toHaveBeenCalled();
      expect(component.vitalsCaptureFor()).toBeNull();
      expect(component.vitalsCapturing()).toBeFalse();
    });

    it('leaves a dialog opened for another patient as it is when the set has been stored', async () => {
      let stored: () => void = () => undefined;
      (queue.enqueue as jasmine.Spy).and.returnValue(
        new Promise<void>((resolve) => (stored = resolve)),
      );
      nurseServiceSpy.captureVitals.and.returnValue(unanswered(0));
      component.recordVitals('p1', 'Awa');
      component.updateVitalsField('heartRateBpm', '118');
      component.submitVitals();

      // While the set is being stored, the nurse closes the dialog and opens the next patient's.
      component.closeVitalsDialog();
      component.recordVitals('p2', 'Binta');
      component.updateVitalsField('heartRateBpm', '72');
      stored();
      await fixture.whenStable();

      expect(toastSpy.warning).toHaveBeenCalledWith('OFFLINE.TOAST.KEPT');
      expect(component.vitalsCaptureFor()?.patientId).toBe('p2');
      expect(component.vitalsForm().heartRateBpm).toBe(72);
      expect(component.vitalsCapturing()).toBeFalse();
    });

    it('keeps nothing when the session ended while the request waited: the next account never gets the set', async () => {
      const failure = new Subject<never>();
      nurseServiceSpy.captureVitals.and.returnValue(failure.asObservable());
      component.recordVitals('p1', 'Awa');
      component.updateVitalsField('heartRateBpm', '118');
      component.submitVitals();

      // The nurse signs out and somebody else signs in while the request is still out.
      TestBed.inject(SessionEndService).end();
      (queue.author as jasmine.Spy).and.returnValue('owner-b');
      toastSpy.warning.calls.reset();
      failure.error(new HttpErrorResponse({ status: 0 }));
      await fixture.whenStable();

      expect(queue.enqueue).not.toHaveBeenCalled();
      expect(toastSpy.warning).not.toHaveBeenCalled();
      expect(toastSpy.error).not.toHaveBeenCalled();
    });

    it('says nothing of the patient when the answer comes after the session ended', async () => {
      const answer = new Subject<never>();
      nurseServiceSpy.captureVitals.and.returnValue(answer.asObservable());
      component.recordVitals('p1', 'Awa');
      component.updateVitalsField('heartRateBpm', '118');
      component.submitVitals();

      TestBed.inject(SessionEndService).end();
      toastSpy.success.calls.reset();
      answer.next({ vitalSignId: 'v1' } as never);
      await fixture.whenStable();

      expect(toastSpy.success).not.toHaveBeenCalled();
    });

    it('does not keep a set when no account could keep it at the moment of the save', async () => {
      (queue.author as jasmine.Spy).and.returnValue(null);
      nurseServiceSpy.captureVitals.and.returnValue(unanswered(0));
      component.recordVitals('p1', 'Awa');
      component.updateVitalsField('heartRateBpm', '118');
      component.submitVitals();
      // A key arrives afterwards (another account's, or late): still not kept.
      (queue.author as jasmine.Spy).and.returnValue('owner-b');
      await fixture.whenStable();

      expect(queue.enqueue).not.toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalledWith('OFFLINE.TOAST.CANNOT_KEEP');
    });

    it('dates the set by the moment of the save, not by the end of the wait for an answer (review round 2)', async () => {
      const failure = new Subject<never>();
      nurseServiceSpy.captureVitals.and.returnValue(failure.asObservable());
      const clock = spyOn(Date, 'now').and.returnValue(1_000_000);
      component.recordVitals('p1', 'Awa');
      component.updateVitalsField('heartRateBpm', '118');
      component.submitVitals();

      // Twenty seconds pass before the request gives up; the hospital on screen changes meanwhile.
      clock.and.returnValue(1_020_000);
      authSpy.getHospitalId.and.returnValue('h2');
      failure.error(new HttpErrorResponse({ status: 0 }));
      await fixture.whenStable();

      const [, content, captured] = (queue.enqueue as jasmine.Spy).calls.mostRecent().args;
      expect(captured.wall).toBe(1_000_000);
      // And it belongs to the hospital it was entered at.
      expect(content.hospitalId).toBe('h1');
    });

    it('keeps the set at once, without a request, when the connection is already known to be down', async () => {
      connectivity.state.set('unreachable');
      component.recordVitals('p1', 'Awa');
      component.updateVitalsField('heartRateBpm', '80');
      component.submitVitals();
      await fixture.whenStable();

      expect(nurseServiceSpy.captureVitals).not.toHaveBeenCalled();
      expect(queue.enqueue).toHaveBeenCalledTimes(1);
      expect(component.vitalsCaptureFor()).toBeNull();
    });

    it('keeps the dialog and what was typed, and says so, when the device cannot keep the set', async () => {
      (queue.available as jasmine.Spy).and.returnValue(false);
      nurseServiceSpy.captureVitals.and.returnValue(unanswered(0));
      component.recordVitals('p1', 'Awa');
      component.updateVitalsField('heartRateBpm', '80');
      component.submitVitals();
      await fixture.whenStable();

      expect(queue.enqueue).not.toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalledWith('OFFLINE.TOAST.CANNOT_KEEP');
      expect(component.vitalsCaptureFor()?.patientId).toBe('p1');
      expect(component.vitalsForm().heartRateBpm).toBe(80);
      expect(component.vitalsCapturing()).toBeFalse();
    });

    it('never keeps a set the server answered with a refusal', async () => {
      nurseServiceSpy.captureVitals.and.returnValue(unanswered(400));
      component.recordVitals('p1', 'Awa');
      component.updateVitalsField('heartRateBpm', '80');
      component.submitVitals();
      await fixture.whenStable();

      expect(queue.enqueue).not.toHaveBeenCalled();
      expect(component.vitalsCaptureFor()?.patientId).toBe('p1');
    });

    it('does not change the filter with no connection: the kept lists stay those of their own filter', () => {
      const due = [
        { id: 'v1', patientId: 'p1', patientName: 'Awa' },
      ] as unknown as NurseVitalTask[];
      const board = [{ patientId: 'p1', patientName: 'Awa' }] as unknown as NurseWorkboardPatient[];
      nurseServiceSpy.getVitalsDue.and.returnValue(of(due));
      nurseServiceSpy.getWorkboard.and.returnValue(of(board));
      fixture.detectChanges();
      expect(component.filterMode()).toBe('me');
      nurseServiceSpy.getVitalsDue.calls.reset();

      connectivity.state.set('offline');
      component.setFilter('all');

      expect(component.filterMode()).toBe('me');
      expect(nurseServiceSpy.getVitalsDue).not.toHaveBeenCalled();
      expect(component.vitals().length).toBe(1);
      fixture.detectChanges();
      expect(
        fixture.nativeElement.querySelector('[data-testid="nurse-filter-needs-connection"]'),
      ).not.toBeNull();
    });

    it('goes back to the filter the lists were read with when the change of filter gets no answer', () => {
      const due = [
        { id: 'v1', patientId: 'p1', patientName: 'Awa' },
      ] as unknown as NurseVitalTask[];
      const board = [{ patientId: 'p1', patientName: 'Awa' }] as unknown as NurseWorkboardPatient[];
      nurseServiceSpy.getVitalsDue.and.returnValue(of(due));
      nurseServiceSpy.getWorkboard.and.returnValue(of(board));
      fixture.detectChanges();

      // The connection drops as the filter is changed: the device does not know it yet.
      nurseServiceSpy.getVitalsDue.and.callFake(() => {
        connectivity.state.set('unreachable');
        return unanswered(0);
      });
      nurseServiceSpy.getWorkboard.and.returnValue(unanswered(0));
      nurseServiceSpy.getMedicationMAR.and.returnValue(unanswered(0));
      component.setFilter('all');
      fixture.detectChanges();

      // The lists of « me » are never shown under « all ».
      expect(component.filterMode()).toBe('me');
      expect(component.vitals().length).toBe(1);
      expect(component.workboard().length).toBe(1);
      expect(component.listsAsOfLastAnswer()).toBeTrue();
      fixture.detectChanges();
      expect(
        fixture.nativeElement.querySelector('[data-testid="nurse-filter-needs-connection"]'),
      ).not.toBeNull();
    });

    describe('changing the filter with a connection (as before offline working)', () => {
      const mine = [
        { id: 'v1', patientId: 'p1', patientName: 'Awa' },
      ] as unknown as NurseVitalTask[];
      const everyone = [
        { id: 'v1', patientId: 'p1', patientName: 'Awa' },
        { id: 'v2', patientId: 'p2', patientName: 'Binta' },
      ] as unknown as NurseVitalTask[];
      const myBoard = [
        { patientId: 'p1', patientName: 'Awa' },
      ] as unknown as NurseWorkboardPatient[];
      const wholeBoard = [
        { patientId: 'p1', patientName: 'Awa' },
        { patientId: 'p2', patientName: 'Binta' },
      ] as unknown as NurseWorkboardPatient[];

      beforeEach(() => {
        nurseServiceSpy.getVitalsDue.and.returnValue(of(mine));
        nurseServiceSpy.getWorkboard.and.returnValue(of(myBoard));
        fixture.detectChanges();
      });

      it('changes the filter at once, and each list follows as it answers', () => {
        const board$ = new Subject<NurseWorkboardPatient[]>();
        nurseServiceSpy.getVitalsDue.and.returnValue(of(everyone));
        nurseServiceSpy.getWorkboard.and.returnValue(board$);
        component.setFilter('all');

        // The filter does not wait for the slower group.
        expect(component.filterMode()).toBe('all');
        expect(nurseServiceSpy.getVitalsDue.calls.mostRecent().args[0]).toEqual({
          assignee: 'all',
        });
        expect(component.vitals().length).toBe(2);

        board$.next(wholeBoard);
        board$.complete();

        expect(component.workboard().length).toBe(2);
      });

      it('changes the filter even when the patient board cannot be read: it is never silently ignored', () => {
        nurseServiceSpy.getVitalsDue.and.returnValue(of(everyone));
        nurseServiceSpy.getWorkboard.and.returnValue(unanswered(500));
        component.setFilter('all');
        fixture.detectChanges();

        expect(component.filterMode()).toBe('all');
        expect(component.vitals().length).toBe(2);
        // The board of « me » is not shown as the board of « all ».
        expect(component.workboard()).toEqual([]);
        expect(
          fixture.nativeElement.querySelector('[data-testid="nurse-filter-needs-connection"]'),
        ).toBeNull();
      });

      it('drops an answer for a filter that is no longer the one on screen', () => {
        const slowAll$ = new Subject<NurseVitalTask[]>();
        nurseServiceSpy.getVitalsDue.and.returnValue(slowAll$);
        component.setFilter('all');
        nurseServiceSpy.getVitalsDue.and.returnValue(of(mine));
        component.setFilter('me');

        slowAll$.next(everyone);
        slowAll$.complete();

        expect(component.filterMode()).toBe('me');
        expect(component.vitals()).toEqual(mine);
      });
    });

    it('never shows a list of the filter before under the new one when the connection is lost between the two answers', () => {
      const mine = [
        { id: 'v1', patientId: 'p1', patientName: 'Awa' },
      ] as unknown as NurseVitalTask[];
      const everyone = [
        { id: 'v1', patientId: 'p1', patientName: 'Awa' },
        { id: 'v2', patientId: 'p2', patientName: 'Binta' },
      ] as unknown as NurseVitalTask[];
      const myBoard = [
        { patientId: 'p1', patientName: 'Awa' },
      ] as unknown as NurseWorkboardPatient[];
      nurseServiceSpy.getVitalsDue.and.returnValue(of(mine));
      nurseServiceSpy.getWorkboard.and.returnValue(of(myBoard));
      fixture.detectChanges();

      // The vitals-due list answers for « all »; the connection is lost before the board does.
      nurseServiceSpy.getVitalsDue.and.callFake((params?: { assignee?: string }) =>
        params?.assignee === 'all' ? of(everyone) : unanswered(0),
      );
      nurseServiceSpy.getWorkboard.and.callFake(() => {
        connectivity.state.set('unreachable');
        return unanswered(0);
      });
      component.setFilter('all');
      fixture.detectChanges();

      // The filter is the one the vitals-due list on screen was read for, and the board of « me »
      // is not kept under it.
      expect(component.filterMode()).toBe('all');
      expect(component.vitals()).toEqual(everyone);
      expect(component.workboard()).toEqual([]);
    });

    it('keeps the vitals-due list and the patient board on screen when a refresh gets no answer', () => {
      const due = [
        { id: 'v1', patientId: 'p1', patientName: 'Awa' },
      ] as unknown as NurseVitalTask[];
      const board = [{ patientId: 'p1', patientName: 'Awa' }] as unknown as NurseWorkboardPatient[];
      nurseServiceSpy.getVitalsDue.and.returnValue(of(due));
      nurseServiceSpy.getWorkboard.and.returnValue(of(board));
      fixture.detectChanges();
      expect(component.vitals().length).toBe(1);
      expect(component.listsAsOfLastAnswer()).toBeFalse();
      const answeredAt = component.lastRefreshed();
      toastSpy.error.calls.reset();

      connectivity.state.set('offline');
      nurseServiceSpy.getVitalsDue.and.returnValue(unanswered(0));
      nurseServiceSpy.getWorkboard.and.returnValue(unanswered(0));
      nurseServiceSpy.getMedicationMAR.and.returnValue(unanswered(0));
      component.loadAll();
      fixture.detectChanges();

      expect(component.vitals().length).toBe(1);
      expect(component.workboard().length).toBe(1);
      expect(component.listsAsOfLastAnswer()).toBeTrue();
      // The time shown is still the last answer's, and the medication list is NOT kept.
      expect(component.lastRefreshed()).toBe(answeredAt);
      expect(component.medicationsFailed()).toBeTrue();
      expect(component.medications()).toEqual([]);
      expect(toastSpy.error).not.toHaveBeenCalled();
      expect(
        fixture.nativeElement.querySelector('[data-testid="nurse-offline-lists"]'),
      ).not.toBeNull();

      // The connection is back: the lists are the server's again and the note goes.
      connectivity.state.set('online');
      nurseServiceSpy.getVitalsDue.and.returnValue(of([]));
      nurseServiceSpy.getMedicationMAR.and.returnValue(of([]));
      nurseServiceSpy.getWorkboard.and.returnValue(of([]));
      component.loadAll();
      fixture.detectChanges();
      expect(component.vitals()).toEqual([]);
      expect(component.listsAsOfLastAnswer()).toBeFalse();
    });

    describe('a list whose read failed is never kept as an answer (Rex F7 on #1940)', () => {
      it('the patient board: a later read with no connection still says it could not be read', () => {
        nurseServiceSpy.getWorkboard.and.callFake(() => unanswered(503));
        fixture.detectChanges();
        expect(component.readFailed('workboard')).toBeTrue();

        connectivity.state.set('offline');
        nurseServiceSpy.getWorkboard.and.callFake(() => unanswered(0));
        component.loadSlow$().subscribe();
        expect(component.readFailed('workboard')).toBeTrue();
        expect(component.boardAsOfLastAnswer()).toBeFalse();

        // The live-event read, the same.
        component.loadFlow$().subscribe();
        expect(component.readFailed('workboard')).toBeTrue();
        expect(component.boardAsOfLastAnswer()).toBeFalse();

        component.setSection('workboard');
        component['pendingLoads'].set(0);
        fixture.detectChanges();
        expect(fixture.nativeElement.textContent).not.toContain('NURSE.NO_WORKBOARD_PATIENTS');
      });

      it('after a live event failed, a read with no connection shows the last real answer, dated, not the failed one', () => {
        const answered = [
          { patientId: 'p1', patientName: 'Awa' },
        ] as unknown as NurseWorkboardPatient[];
        nurseServiceSpy.getWorkboard.and.returnValue(of(answered));
        fixture.detectChanges();
        nurseServiceSpy.getWorkboard.and.callFake(() => unanswered(503));
        component.loadFlow$().subscribe();
        expect(component.readFailed('workboard')).toBeTrue();
        expect(component.workboard()).toEqual([]);

        connectivity.state.set('offline');
        component.loadSlow$().subscribe();
        // The board answered earlier in this session comes back, as of its answer: never the empty stand-in.
        expect(component.workboard().length).toBe(1);
        expect(component.boardAsOfLastAnswer()).toBeTrue();
      });

      it('the vitals-due list: a later read with no connection still says it could not be read', () => {
        nurseServiceSpy.getVitalsDue.and.callFake(() => unanswered(503));
        fixture.detectChanges();
        expect(component.vitalsFailed()).toBeTrue();

        connectivity.state.set('offline');
        nurseServiceSpy.getVitalsDue.and.callFake(() => unanswered(0));
        component.loadFast$().subscribe();
        expect(component.vitalsFailed()).toBeTrue();
        expect(component.listsAsOfLastAnswer()).toBeFalse();
      });
    });

    describe('a refresh nobody asked for keeps the lists on screen (QA OFF-02 round 2, OFF-11)', () => {
      const due = [
        { id: 'v1', patientId: 'p1', patientName: 'Awa' },
      ] as unknown as NurseVitalTask[];
      const rows = (): number =>
        (fixture.nativeElement as HTMLElement).querySelectorAll('.data-table tbody tr').length;
      const fastMs = (NurseStationComponent as unknown as { FAST_REFRESH_MS: number })
        .FAST_REFRESH_MS;

      beforeEach(() => {
        jasmine.clock().install();
        // The debounce reads the time as well as the timers.
        jasmine.clock().mockDate(new Date());
        nurseServiceSpy.getVitalsDue.and.returnValue(of(due));
        fixture.detectChanges();
        fixture.detectChanges();
      });
      afterEach(() => jasmine.clock().uninstall());

      it('the periodic refresh whose requests hang never replaces the list by « loading »', () => {
        const shown = rows();
        expect(shown).toBeGreaterThan(0);
        const hanging = new Subject<NurseVitalTask[]>();
        nurseServiceSpy.getVitalsDue.and.returnValue(hanging);
        const asked = nurseServiceSpy.getVitalsDue.calls.count();

        jasmine.clock().tick(fastMs);
        fixture.detectChanges();
        expect(nurseServiceSpy.getVitalsDue.calls.count()).toBe(asked + 1);
        expect(component.loading()).toBeFalse();
        expect(rows()).toBe(shown);
        expect(fixture.nativeElement.textContent).not.toContain('NURSE.LOADING_TASKS');

        // A read the nurse asks for still shows that it is loading.
        component.refresh();
        expect(component.loading()).toBeTrue();
        hanging.complete();
      });

      it('the read at reconnection is made over the lists on screen', () => {
        const hanging = new Subject<NurseVitalTask[]>();
        connectivity.state.set('offline');
        TestBed.tick();
        nurseServiceSpy.getVitalsDue.and.returnValue(hanging);
        const asked = nurseServiceSpy.getVitalsDue.calls.count();
        connectivity.state.set('online');
        TestBed.tick();
        expect(nurseServiceSpy.getVitalsDue.calls.count()).toBe(asked + 1);
        expect(component.loading()).toBeFalse();

        // Review of #1941: a connection that comes and goes (one read fails, a sibling is
        // answered) reads the lists once, not at every « back online ».
        for (let flap = 0; flap < 20; flap++) {
          connectivity.state.set('unreachable');
          TestBed.tick();
          connectivity.state.set('online');
          TestBed.tick();
        }
        expect(nurseServiceSpy.getVitalsDue.calls.count()).toBe(asked + 1);
        // Past the delay, the next recovery reads again.
        jasmine.clock().tick(30_000);
        connectivity.state.set('unreachable');
        TestBed.tick();
        connectivity.state.set('online');
        TestBed.tick();
        expect(nurseServiceSpy.getVitalsDue.calls.count()).toBe(asked + 2);
        hanging.complete();
      });

      it('a waiting set that was sent has the due list and the board read again, once for a burst', () => {
        const fast = nurseServiceSpy.getVitalsDue.calls.count();
        const slow = nurseServiceSpy.getWorkboard.calls.count();
        const sent = { item: { id: 'q1' }, response: { vitalSignId: 'v9' } } as never;
        queue.sent$.next(sent);
        queue.sent$.next(sent);
        expect(nurseServiceSpy.getVitalsDue.calls.count()).toBe(fast);

        jasmine.clock().tick(600);
        expect(nurseServiceSpy.getVitalsDue.calls.count()).toBe(fast + 1);
        expect(nurseServiceSpy.getWorkboard.calls.count()).toBe(slow + 1);
        expect(component.loading()).toBeFalse();
      });
    });

    describe('a list that has an answer is never hidden by the read at reconnection (Rex F6 on #1941)', () => {
      const due = [
        { id: 'v1', patientId: 'p1', patientName: 'Awa' },
      ] as unknown as NurseVitalTask[];
      const board = [{ patientId: 'p1', patientName: 'Awa' }] as unknown as NurseWorkboardPatient[];
      const refused = () => throwError(() => new HttpErrorResponse({ status: 500 }));
      const rows = (): number =>
        (fixture.nativeElement as HTMLElement).querySelectorAll('.data-table tbody tr').length;
      const reconnect = (): void => {
        connectivity.state.set('offline');
        TestBed.tick();
        connectivity.state.set('online');
        TestBed.tick();
        fixture.detectChanges();
      };

      it('the due list answered and the medication list did not: the rows stay while the read hangs', () => {
        nurseServiceSpy.getVitalsDue.and.returnValue(of(due));
        nurseServiceSpy.getMedicationMAR.and.returnValue(refused());
        fixture.detectChanges();
        fixture.detectChanges();
        // The page was never refreshed in full: that time says nothing of the due list.
        expect(component.lastRefreshed()).toBeNull();
        const shown = rows();
        expect(shown).toBeGreaterThan(0);

        const hanging = new Subject<NurseVitalTask[]>();
        nurseServiceSpy.getVitalsDue.and.returnValue(hanging);
        const asked = nurseServiceSpy.getVitalsDue.calls.count();
        reconnect();

        expect(nurseServiceSpy.getVitalsDue.calls.count()).toBe(asked + 1);
        expect(component.loading()).toBeFalse();
        expect(rows()).toBe(shown);
        expect(fixture.nativeElement.textContent).not.toContain('NURSE.LOADING_TASKS');
        hanging.complete();
      });

      it('only the patient board answered: it stays while the read hangs', () => {
        nurseServiceSpy.getVitalsDue.and.returnValue(refused());
        nurseServiceSpy.getWorkboard.and.returnValue(of(board));
        fixture.detectChanges();
        expect(component.lastRefreshed()).toBeNull();
        expect(component.workboard()).toEqual(board);

        const hanging = new Subject<NurseWorkboardPatient[]>();
        nurseServiceSpy.getWorkboard.and.returnValue(hanging);
        const asked = nurseServiceSpy.getWorkboard.calls.count();
        reconnect();

        expect(nurseServiceSpy.getWorkboard.calls.count()).toBe(asked + 1);
        expect(component.loading()).toBeFalse();
        expect(component.workboard()).toEqual(board);
        hanging.complete();
      });

      it('neither list answered: the read at reconnection still shows that it is loading', () => {
        nurseServiceSpy.getVitalsDue.and.returnValue(refused());
        nurseServiceSpy.getWorkboard.and.returnValue(refused());
        fixture.detectChanges();

        const hanging = new Subject<NurseVitalTask[]>();
        nurseServiceSpy.getVitalsDue.and.returnValue(hanging);
        reconnect();

        expect(component.loading()).toBeTrue();
        hanging.complete();
      });

      it('the connection goes after such a partial answer: the due list is said as of its last answer at once', () => {
        nurseServiceSpy.getVitalsDue.and.returnValue(of(due));
        nurseServiceSpy.getMedicationMAR.and.returnValue(refused());
        fixture.detectChanges();
        expect(component.listsAsOfLastAnswer()).toBeFalse();

        connectivity.state.set('offline');
        TestBed.tick();

        expect(component.listsAsOfLastAnswer()).toBeTrue();
      });

      it('the connection goes as the filter changes after such a partial answer: the lists kept are said as of their last answer', () => {
        nurseServiceSpy.getVitalsDue.and.returnValue(of(due));
        nurseServiceSpy.getWorkboard.and.returnValue(of(board));
        nurseServiceSpy.getMedicationMAR.and.returnValue(refused());
        fixture.detectChanges();
        expect(component.lastRefreshed()).toBeNull();

        nurseServiceSpy.getVitalsDue.and.callFake(() => {
          connectivity.state.set('unreachable');
          return unanswered(0);
        });
        nurseServiceSpy.getWorkboard.and.returnValue(unanswered(0));
        nurseServiceSpy.getMedicationMAR.and.returnValue(unanswered(0));
        component.setFilter('all');

        expect(component.filterMode()).toBe('me');
        expect(component.vitals()).toEqual(due);
        expect(component.listsAsOfLastAnswer()).toBeTrue();
      });
    });

    describe('a read nobody asked for never takes the place of a filter change (review of #1941)', () => {
      const mine = [
        { id: 'v1', patientId: 'p1', patientName: 'Mine' },
      ] as unknown as NurseVitalTask[];
      const everyone = [
        { id: 'v1', patientId: 'p1', patientName: 'Mine' },
        { id: 'v2', patientId: 'p2', patientName: 'Other' },
      ] as unknown as NurseVitalTask[];
      const myBoard = [
        { patientId: 'p1', patientName: 'Mine' },
      ] as unknown as NurseWorkboardPatient[];
      const wholeBoard = [
        { patientId: 'p1', patientName: 'Mine' },
        { patientId: 'p2', patientName: 'Other' },
      ] as unknown as NurseWorkboardPatient[];

      beforeEach(() => {
        nurseServiceSpy.getVitalsDue.and.returnValue(of(mine));
        nurseServiceSpy.getWorkboard.and.returnValue(of(myBoard));
        fixture.detectChanges();
        expect(component.filterMode()).toBe('me');
        expect(component.vitals()).toEqual(mine);
      });

      it('the periodic read of the due list waits for the filter change: the list of the filter before is never shown under the new one', () => {
        const asked = new Subject<NurseVitalTask[]>();
        nurseServiceSpy.getVitalsDue.and.returnValue(asked);
        component.setFilter('all');
        const calls = nurseServiceSpy.getVitalsDue.calls.count();

        // The poll fires while the filter change is out.
        component.loadFast$(true).subscribe();
        fixture.detectChanges();
        expect(nurseServiceSpy.getVitalsDue.calls.count()).toBe(calls);
        // The rows on screen are still those of « mine »: they stay behind the loading state.
        expect(component.vitals()).toEqual(mine);
        expect(component.loading()).toBeTrue();

        nurseServiceSpy.getVitalsDue.and.returnValue(of(everyone));
        asked.next(everyone);
        asked.complete();
        expect(component.loading()).toBeFalse();
        expect(component.vitals()).toEqual(everyone);

        // Then the poll reads, for the filter on screen.
        fixture.detectChanges();
        expect(nurseServiceSpy.getVitalsDue.calls.count()).toBe(calls + 1);
        expect(nurseServiceSpy.getVitalsDue.calls.mostRecent().args[0]).toEqual({
          assignee: 'all',
        });
        expect(component.vitals()).toEqual(everyone);
      });

      it('the periodic read and the live event of the patient board wait for it too', () => {
        const asked = new Subject<NurseWorkboardPatient[]>();
        nurseServiceSpy.getVitalsDue.and.returnValue(of(everyone));
        nurseServiceSpy.getWorkboard.and.returnValue(asked);
        component.setFilter('all');
        const calls = nurseServiceSpy.getWorkboard.calls.count();

        component.loadSlow$(true).subscribe();
        component.loadFlow$().subscribe();
        fixture.detectChanges();
        expect(nurseServiceSpy.getWorkboard.calls.count()).toBe(calls);
        expect(component.workboard()).toEqual(myBoard);
        expect(component.loading()).toBeTrue();

        nurseServiceSpy.getWorkboard.and.returnValue(of(wholeBoard));
        asked.next(wholeBoard);
        asked.complete();
        expect(component.loading()).toBeFalse();
        expect(component.workboard()).toEqual(wholeBoard);

        fixture.detectChanges();
        expect(nurseServiceSpy.getWorkboard.calls.count()).toBe(calls + 2);
        expect(component.workboard()).toEqual(wholeBoard);
      });

      it('a filter change made while an unasked read is out is the newer read: its loading state covers the lists', () => {
        const poll = new Subject<NurseVitalTask[]>();
        nurseServiceSpy.getVitalsDue.and.returnValue(poll);
        component.loadFast$(true).subscribe();
        expect(component.loading()).toBeFalse();

        const asked = new Subject<NurseVitalTask[]>();
        nurseServiceSpy.getVitalsDue.and.returnValue(asked);
        component.setFilter('all');
        expect(component.loading()).toBeTrue();
        // The poll's answer, for « mine », changes nothing and ends no loading state.
        poll.next(mine);
        poll.complete();
        expect(component.loading()).toBeTrue();
        asked.next(everyone);
        asked.complete();
        expect(component.loading()).toBeFalse();
        expect(component.vitals()).toEqual(everyone);
      });
    });

    describe('leaving the nurse station with no connection and coming back (QA OFF-03)', () => {
      const due = [
        { id: 'v1', patientId: 'p1', patientName: 'Awa' },
      ] as unknown as NurseVitalTask[];
      const board = [{ patientId: 'p1', patientName: 'Awa' }] as unknown as NurseWorkboardPatient[];

      const openAgain = (): void => {
        fixture.destroy();
        fixture = TestBed.createComponent(NurseStationComponent);
        component = fixture.componentInstance;
        fixture.detectChanges();
      };

      beforeEach(() => {
        nurseServiceSpy.getVitalsDue.and.returnValue(of(due));
        nurseServiceSpy.getWorkboard.and.returnValue(of(board));
        fixture.detectChanges();
        nurseServiceSpy.getVitalsDue.and.returnValue(unanswered(0));
        nurseServiceSpy.getWorkboard.and.returnValue(unanswered(0));
        nurseServiceSpy.getMedicationMAR.and.returnValue(unanswered(0));
      });

      it('shows the two lists of this session again, with the time of their answer', () => {
        const answeredAt = component.listsAnsweredAt();
        connectivity.state.set('offline');

        openAgain();

        expect(component.vitals()).toEqual(due);
        expect(component.workboard()).toEqual(board);
        expect(component.listsAsOfLastAnswer()).toBeTrue();
        expect(component.listsAnsweredAt()).toEqual(answeredAt);
        expect(
          fixture.nativeElement.querySelector('[data-testid="nurse-offline-lists"]'),
        ).not.toBeNull();
        // And a set can be recorded from them.
        component.recordVitals('p1', 'Awa');
        expect(component.vitalsCaptureFor()?.patientId).toBe('p1');
      });

      it('shows them too when the device still believed it was connected (a request that gets no answer says otherwise)', () => {
        nurseServiceSpy.getVitalsDue.and.callFake(() => {
          connectivity.state.set('unreachable');
          return unanswered(0);
        });

        openAgain();

        expect(component.vitals()).toEqual(due);
        expect(component.workboard()).toEqual(board);
        expect(component.listsAsOfLastAnswer()).toBeTrue();
      });

      it('brings the patient board back on its own when the vitals-due list was never answered (Rex)', () => {
        // A session in which the vitals-due read failed while the board answered.
        TestBed.inject(SessionEndService).end();
        fixture.destroy();
        nurseServiceSpy.getVitalsDue.and.returnValue(unanswered(500));
        nurseServiceSpy.getWorkboard.and.returnValue(of(board));
        fixture = TestBed.createComponent(NurseStationComponent);
        component = fixture.componentInstance;
        fixture.detectChanges();
        expect(component.workboard()).toEqual(board);
        const boardAnsweredAt = component.listsAnsweredAt();
        nurseServiceSpy.getVitalsDue.and.returnValue(unanswered(0));
        nurseServiceSpy.getWorkboard.and.returnValue(unanswered(0));
        connectivity.state.set('offline');

        openAgain();

        // The board is there, dated by its own answer; the vitals-due list says it could not be read.
        expect(component.workboard()).toEqual(board);
        expect(component.boardAsOfLastAnswer()).toBeTrue();
        expect(component.listsAnsweredAt()).toEqual(boardAnsweredAt);
        expect(component.vitals()).toEqual([]);
        expect(component.vitalsFailed()).toBeTrue();
        expect(
          fixture.nativeElement.querySelector('[data-testid="nurse-offline-lists"]'),
        ).not.toBeNull();
      });

      it('brings the vitals-due list back on its own when the board was never answered (Rex)', () => {
        TestBed.inject(SessionEndService).end();
        fixture.destroy();
        nurseServiceSpy.getVitalsDue.and.returnValue(of(due));
        nurseServiceSpy.getWorkboard.and.returnValue(unanswered(500));
        fixture = TestBed.createComponent(NurseStationComponent);
        component = fixture.componentInstance;
        fixture.detectChanges();
        nurseServiceSpy.getVitalsDue.and.returnValue(unanswered(0));
        nurseServiceSpy.getWorkboard.and.returnValue(unanswered(0));
        connectivity.state.set('offline');

        openAgain();

        expect(component.vitals()).toEqual(due);
        expect(component.listsAsOfLastAnswer()).toBeTrue();
        expect(component.workboard()).toEqual([]);
        expect(component.boardAsOfLastAnswer()).toBeFalse();
      });

      it('brings back the filter the lists were read for: they are never shown under another', () => {
        nurseServiceSpy.getVitalsDue.and.returnValue(of(due));
        nurseServiceSpy.getWorkboard.and.returnValue(of(board));
        component.setFilter('all');
        nurseServiceSpy.getVitalsDue.and.returnValue(unanswered(0));
        nurseServiceSpy.getWorkboard.and.returnValue(unanswered(0));
        connectivity.state.set('offline');

        openAgain();

        expect(component.filterMode()).toBe('all');
        expect(component.vitals()).toEqual(due);
      });

      it('shows nothing of the session before: the lists go when the session ends', () => {
        connectivity.state.set('offline');
        TestBed.inject(SessionEndService).end();

        openAgain();

        expect(component.vitals()).toEqual([]);
        expect(component.workboard()).toEqual([]);
        expect(component.listsAsOfLastAnswer()).toBeFalse();
      });

      it('shows nothing of another hospital', () => {
        connectivity.state.set('offline');
        expect(TestBed.inject(NurseStationListsMemory).of('another-hospital')).toBeNull();
      });

      it('reads the lists again as soon as the connection is back, not at the next poll (QA OFF-06)', () => {
        connectivity.state.set('offline');
        openAgain();
        expect(component.listsAsOfLastAnswer()).toBeTrue();
        const fresh = [
          ...due,
          { id: 'v2', patientId: 'p2', patientName: 'Binta' },
        ] as unknown as NurseVitalTask[];
        nurseServiceSpy.getVitalsDue.and.returnValue(of(fresh));
        nurseServiceSpy.getWorkboard.and.returnValue(of(board));
        nurseServiceSpy.getMedicationMAR.and.returnValue(of([]));

        connectivity.state.set('online');
        fixture.detectChanges();

        expect(component.vitals()).toEqual(fresh);
        expect(component.listsAsOfLastAnswer()).toBeFalse();
      });

      it('says at once that the lists are the last answer when the connection goes', () => {
        nurseServiceSpy.getVitalsDue.and.returnValue(of(due));
        expect(component.listsAsOfLastAnswer()).toBeFalse();

        connectivity.state.set('offline');
        fixture.detectChanges();

        expect(component.listsAsOfLastAnswer()).toBeTrue();
      });
    });

    describe('the patient board is read by two paths (#1936 follow-up)', () => {
      const older = [{ patientId: 'p1', patientName: 'Awa' }] as unknown as NurseWorkboardPatient[];
      const newer = [
        { patientId: 'p1', patientName: 'Awa' },
        { patientId: 'p2', patientName: 'Binta' },
      ] as unknown as NurseWorkboardPatient[];

      it('shows the latest read asked, when the periodic one answers after a live one asked since', () => {
        fixture.detectChanges();
        const periodic$ = new Subject<NurseWorkboardPatient[]>();
        nurseServiceSpy.getWorkboard.and.returnValue(periodic$);
        // As the poll reads it: in the background (a live event waits for a read the nurse asked for).
        component.loadSlow$(true).subscribe();
        const stampBefore = component.listsAnsweredAt();

        // A live event asks for the board after the periodic read, and is answered first.
        nurseServiceSpy.getWorkboard.and.returnValue(of(newer));
        component.loadFlow$().subscribe();
        expect(component.workboard()).toEqual(newer);
        const stamp = component.listsAnsweredAt();

        // The older read answers late: it neither replaces the board nor dates it again.
        periodic$.next(older);
        periodic$.complete();

        expect(component.workboard()).toEqual(newer);
        expect(component.listsAnsweredAt()).toBe(stamp);
        expect(stampBefore).not.toBeUndefined();
      });

      it('shows the latest read asked, when a live one answers after the periodic one asked since', () => {
        fixture.detectChanges();
        const live$ = new Subject<NurseWorkboardPatient[]>();
        nurseServiceSpy.getWorkboard.and.returnValue(live$);
        component.loadFlow$().subscribe();

        nurseServiceSpy.getWorkboard.and.returnValue(of(newer));
        component.loadSlow$().subscribe();
        expect(component.workboard()).toEqual(newer);

        live$.next(older);
        live$.complete();

        expect(component.workboard()).toEqual(newer);
      });
    });

    it('dates the kept lists by the older of their two last answers: the board is refreshed less often', () => {
      jasmine.clock().install();
      try {
        jasmine.clock().mockDate(new Date('2026-12-29T08:00:00Z'));
        nurseServiceSpy.getVitalsDue.and.returnValue(
          of([{ id: 'v1', patientId: 'p1', patientName: 'Awa' }] as unknown as NurseVitalTask[]),
        );
        nurseServiceSpy.getWorkboard.and.returnValue(
          of([{ patientId: 'p1', patientName: 'Awa' }] as unknown as NurseWorkboardPatient[]),
        );
        fixture.detectChanges();
        const bothAnswered = component.listsAnsweredAt();
        expect(bothAnswered).not.toBeNull();

        // Four minutes on, only the vitals-due list is read again (its own, faster, rate).
        jasmine.clock().mockDate(new Date('2026-12-29T08:04:00Z'));
        component.loadFast$().subscribe();
        expect(component.lastRefreshed()?.getTime()).toBeGreaterThan(bothAnswered!.getTime());

        // The note must not give the board as read at 08:04: it still dates from 08:00.
        expect(component.listsAnsweredAt()?.getTime()).toBe(bothAnswered!.getTime());

        connectivity.state.set('offline');
        nurseServiceSpy.getVitalsDue.and.returnValue(unanswered(0));
        nurseServiceSpy.getWorkboard.and.returnValue(unanswered(0));
        component.loadAll();
        expect(component.listsAsOfLastAnswer()).toBeTrue();
        expect(component.listsAnsweredAt()?.getTime()).toBe(bothAnswered!.getTime());
      } finally {
        jasmine.clock().uninstall();
      }
    });

    it('still empties the list and says the read failed when the server answers with an error', () => {
      nurseServiceSpy.getVitalsDue.and.returnValue(
        of([{ id: 'v1', patientId: 'p1' }] as unknown as NurseVitalTask[]),
      );
      fixture.detectChanges();

      nurseServiceSpy.getVitalsDue.and.returnValue(unanswered(500));
      component.loadAll();

      expect(component.vitalsFailed()).toBeTrue();
      expect(component.vitals()).toEqual([]);
      expect(component.listsAsOfLastAnswer()).toBeFalse();
    });
  });

  it('QA D1039: the triage card reads the arrival time, never the visit day midnight', () => {
    expect(
      component.waitStart({
        arrivalTimestamp: '2026-10-29T08:10:00',
        encounterDate: '2026-10-29T00:00:00',
      }),
    ).toBe('2026-10-29T08:10:00');
    expect(
      component.waitStart({
        encounterDate: '2026-10-29T00:00:00',
        createdAt: '2026-10-29T07:55:00',
      }),
    ).toBe('2026-10-29T07:55:00');
    expect(
      component.waitStart({
        encounterDate: '2026-10-20T09:00:00',
        createdAt: '2026-10-29T07:55:00',
      }),
    ).toBe('2026-10-20T09:00:00');
  });

  it('QA D530: glucose is typed in mmol/L like the lab and sent in mg/dL', () => {
    nurseServiceSpy.captureVitals.and.returnValue(of({}));
    component.recordVitals('p1', 'Awa');
    component.updateGlucoseMmol('5.6');
    component.submitVitals();
    expect(nurseServiceSpy.captureVitals).toHaveBeenCalledWith('p1', {
      bloodGlucoseMgDl: 101,
      onOxygen: false,
      // Offline phase 1: every set carries an identifier of its own.
      clientRequestId: jasmine.any(String),
    });
  });

  it('QA D6100: glucose may be typed in g/L or mg/dL like the lab reports it, and shows the other units', () => {
    nurseServiceSpy.captureVitals.and.returnValue(of({}));
    component.recordVitals('p1', 'Awa');
    component.setGlucoseUnit('G_L');
    component.updateGlucoseMmol('1.26');
    expect(component.vitalsForm().bloodGlucoseMgDl).toBe(126);
    expect(component.glucoseEquivalents()).toContain('mmol/L');
    expect(component.glucoseEquivalents()).toContain('mg/dL');
    expect(component.glucoseEquivalents()).not.toContain('g/L ·');
    component.setGlucoseUnit('MMOL_L');
    expect(component.vitalsForm().bloodGlucoseMgDl)
      .withContext('changing the unit re-reads the typed value')
      .toBe(23);
    component.setGlucoseUnit('MG_DL');
    component.updateGlucoseMmol('126');
    component.submitVitals();
    expect(nurseServiceSpy.captureVitals).toHaveBeenCalledWith('p1', {
      bloodGlucoseMgDl: 126,
      onOxygen: false,
      // Offline phase 1: every set carries an identifier of its own.
      clientRequestId: jasmine.any(String),
    });
  });

  it('QA D6100: the glucose unit chosen for one patient never carries over to the next', () => {
    nurseServiceSpy.captureVitals.and.returnValue(of({}));
    component.recordVitals('p1', 'Awa');
    component.setGlucoseUnit('G_L');
    component.closeVitalsDialog();
    component.recordVitals('p2', 'Moussa');
    expect(component.glucoseUnit()).toBe('MMOL_L');
    component.setGlucoseUnit('MG_DL');
    component.updateGlucoseMmol('126');
    component.submitVitals();
    expect(component.glucoseUnit()).withContext('after a save').toBe('MMOL_L');
    component.recordVitals('p3', 'Fanta');
    expect(component.glucoseUnit()).toBe('MMOL_L');
  });

  it('QA D530: the vitals modal names the patient, never the English word Patient', () => {
    component.recordVitals('p1', 'Awa Kabore');
    expect(component.vitalsCaptureFor()?.patientName).toBe('Awa Kabore');
    component.recordVitals('p2');
    expect(component.vitalsCaptureFor()?.patientName).not.toBe('Patient');
    expect(component.vitalsCaptureFor()?.patientName).toBe('NURSE.THIS_PATIENT');
  });

  it('picks the task patient by name instead of a raw UUID (QA D45)', () => {
    component.openTaskCreate();
    expect(component.taskForm().patientId).toBeUndefined();
    component.onTaskPatientChange({
      id: 'pat-7',
      firstName: 'Awa',
      lastName: 'K',
    } as PatientResponse);
    expect(component.taskPatient()?.id).toBe('pat-7');
    expect(component.taskForm().patientId).toBe('pat-7');
    component.onTaskPatientChange(null);
    expect(component.taskForm().patientId).toBeUndefined();
    component.closeTaskCreate();
    expect(component.taskPatient()).toBeNull();
  });

  describe('QA round 2 (D78, D130)', () => {
    it('D78: Give asks for an override reason and sends it as overrideReason', () => {
      nurseServiceSpy.administerMedication.and.returnValue(of({} as any));
      fixture.detectChanges();
      component.medications.set([
        { id: 'rx-1', patientName: 'Test', medication: 'Item', dose: 'unit' },
      ] as never);
      component.administerMedication('rx-1');
      fixture.detectChanges();
      const context = (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="dose-context"]',
      );
      expect(context?.textContent).toContain('Test');
      expect(context?.textContent).toContain('Item');
      expect(context?.textContent).toContain('unit');
      expect(nurseServiceSpy.administerMedication).not.toHaveBeenCalled();
      expect(component.reasonPrompt()).toEqual({ taskId: 'rx-1', action: 'GIVEN' });

      component.reasonText.set('Scanner broken on ward');
      component.confirmHoldRefuse();

      expect(nurseServiceSpy.administerMedication).toHaveBeenCalledWith('rx-1', {
        status: 'GIVEN',
        overrideReason: 'Scanner broken on ward',
      });
      expect(component.reasonPrompt()).toBeNull();
    });

    /** The two strengths of a conflict as a row gives them: as read, and as written for no reader. */
    const shownPair = {
      strengthInName: '1000 mg',
      strengthOfCatalogItem: '500 mg',
      strengthInNameToken: '1000 mg',
      strengthOfCatalogItemToken: '500 mg',
    };

    it('a strength conflict: Give waits for the strength given and the reason, and sends them', () => {
      nurseServiceSpy.administerMedication.and.returnValue(of({} as any));
      component.medications.set([
        {
          id: 'rx-para',
          medication: 'Paracétamol 1 g',
          strengthConflict: true,
          ...shownPair,
        } as any,
        { id: 'rx-plain', medication: 'Amoxicilline 500 mg' } as any,
      ]);
      component.administerMedication('rx-para');
      component.reasonText.set('Pas de scanner au chevet');
      expect(component.promptStrengthConflict()?.id).toBe('rx-para');
      expect(component.confirmBlockReason()).toContain('SUBMIT_GUARD.STRENGTH_GIVEN');

      component.confirmHoldRefuse();
      expect(nurseServiceSpy.administerMedication).not.toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalledWith('SUBMIT_GUARD.STRENGTH_GIVEN');

      component.strengthAnswer.set({ strengthGiven: '500 mg', reason: 'court', shown: shownPair });
      component.confirmHoldRefuse();
      expect(nurseServiceSpy.administerMedication).not.toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalledWith('SUBMIT_GUARD.STRENGTH_REASON');

      component.strengthAnswer.set({
        strengthGiven: '500 mg',
        reason: 'Seuls des 500 mg disponibles',
        shown: shownPair,
      });
      expect(component.confirmBlockReason()).toBeNull();
      component.confirmHoldRefuse();
      expect(nurseServiceSpy.administerMedication).toHaveBeenCalledWith('rx-para', {
        status: 'GIVEN',
        overrideReason: 'Pas de scanner au chevet',
        strengthGiven: '500 mg',
        strengthConflictReason: 'Seuls des 500 mg disponibles',
        strengthSeenInName: '1000 mg',
        strengthSeenOfCatalogItem: '500 mg',
      });

      // What was typed is not carried to the next dose, and an order without the conflict asks nothing.
      component.administerMedication('rx-para');
      expect(component.strengthAnswer()).toBeNull();
      component.administerMedication('rx-plain');
      expect(component.promptStrengthConflict()).toBeNull();
    });

    describe('a strength conflict: the answer is to the pair the nurse was shown', () => {
      const conflicting = {
        id: 'rx-para',
        medication: 'Paracétamol 1 g',
        strengthConflict: true,
        strengthInName: '1 000 mg',
        strengthOfCatalogItem: '500 mg',
        strengthInNameToken: '1000 mg',
        strengthOfCatalogItemToken: '500 mg',
      };

      function type(selector: string, value: string): void {
        const field: HTMLInputElement = fixture.nativeElement.querySelector(selector);
        field.value = value;
        field.dispatchEvent(new Event('input', { bubbles: true }));
        fixture.detectChanges();
      }

      it('the list read again does not take away a block being filled in, nor what was typed', () => {
        nurseServiceSpy.administerMedication.and.returnValue(of({} as any));
        fixture.detectChanges();
        component.medications.set([conflicting as any]);
        component.administerMedication('rx-para');
        component.reasonText.set('Pas de scanner au chevet');
        fixture.detectChanges();
        type('#mar-strength-given', '500 mg');

        // The 60-second refresh: the order was corrected, its row states no conflict any more.
        component.medications.set([
          {
            ...conflicting,
            strengthConflict: false,
            strengthInName: null,
            strengthOfCatalogItem: null,
            strengthInNameToken: null,
            strengthOfCatalogItemToken: null,
          } as any,
        ]);
        fixture.detectChanges();

        const given: HTMLInputElement = fixture.nativeElement.querySelector('#mar-strength-given');
        expect(given).withContext('the block is still there').toBeTruthy();
        expect(given.value).toBe('500 mg');
        expect(component.promptStrengthConflict()?.strengthInName).toBe('1 000 mg');
        type('#mar-strength-reason', 'Seuls des 500 mg disponibles');
        component.confirmHoldRefuse();

        // Sent with the pair she answered: the server says the order changed, nothing is dropped.
        expect(nurseServiceSpy.administerMedication).toHaveBeenCalledWith('rx-para', {
          status: 'GIVEN',
          overrideReason: 'Pas de scanner au chevet',
          strengthGiven: '500 mg',
          strengthConflictReason: 'Seuls des 500 mg disponibles',
          strengthSeenInName: '1000 mg',
          strengthSeenOfCatalogItem: '500 mg',
        });
      });

      it('a block not yet filled in follows the list read again', () => {
        fixture.detectChanges();
        component.medications.set([conflicting as any]);
        component.administerMedication('rx-para');
        fixture.detectChanges();

        component.medications.set([{ ...conflicting, strengthConflict: false } as any]);
        fixture.detectChanges();

        expect(fixture.nativeElement.querySelector('#mar-strength-given')).toBeNull();
      });

      it('a refusal that comes back after another dose was opened leaves that dose as it is', () => {
        const late = new Subject<never>();
        nurseServiceSpy.administerMedication.and.returnValue(late.asObservable());
        fixture.detectChanges();
        spyOn(component, 'loadFast$').and.returnValue(of(undefined));
        const other = { ...conflicting, id: 'rx-other', medication: 'Amoxicilline 1 g' };
        component.medications.set([conflicting as any, other as any]);
        component.administerMedication('rx-para');
        component.reasonText.set('Pas de scanner au chevet');
        fixture.detectChanges();
        type('#mar-strength-given', '500 mg');
        type('#mar-strength-reason', 'Seuls des 500 mg disponibles');
        component.confirmHoldRefuse();

        // The nurse opens another dose and begins its answer before the first one's refusal arrives.
        component.cancelHoldRefuse();
        component.administerMedication('rx-other');
        fixture.detectChanges();
        type('#mar-strength-given', '250 mg');
        late.error({
          status: 400,
          error: {
            fieldErrors: {
              strengthSeenInName: 'Refus de la première dose.',
              strengthConflictReason: 'Refus de la première dose.',
            },
          },
        });
        fixture.detectChanges();

        expect(component.strengthAnswer()?.strengthGiven).toBe('250 mg');
        expect(component.promptStrengthChanged()).toBeNull();
        expect(component.promptStrengthRefusal()).toBeNull();
        expect(
          fixture.nativeElement.querySelector('[data-testid="give-prompt-strength-changed"]'),
        ).toBeNull();
      });

      it('the order changed since: the answer is dropped, the prompt says so and reads the list again', () => {
        nurseServiceSpy.administerMedication.and.returnValue(
          throwError(() => ({
            status: 400,
            error: { fieldErrors: { strengthSeenInName: 'La prescription a changé. Relisez.' } },
          })),
        );
        fixture.detectChanges();
        const readAgain = spyOn(component, 'loadFast$').and.returnValue(of(undefined));
        component.medications.set([conflicting as any]);
        component.administerMedication('rx-para');
        component.reasonText.set('Pas de scanner au chevet');
        fixture.detectChanges();
        type('#mar-strength-given', '500 mg');
        type('#mar-strength-reason', 'Seuls des 500 mg disponibles');

        component.confirmHoldRefuse();
        fixture.detectChanges();

        expect(component.strengthAnswer()).toBeNull();
        expect(readAgain).toHaveBeenCalled();
        expect(component.reasonPrompt()).withContext('the prompt stays open').not.toBeNull();
        expect(
          fixture.nativeElement.querySelector('[data-testid="give-prompt-strength-changed"]')
            ?.textContent,
        ).toContain('La prescription a changé');
        // The list read again shows the pair as it is now; the two fields are empty.
        component.medications.set([
          {
            ...conflicting,
            strengthOfCatalogItem: '250 mg',
            strengthOfCatalogItemToken: '250 mg',
          } as any,
        ]);
        fixture.detectChanges();
        const given: HTMLInputElement = fixture.nativeElement.querySelector('#mar-strength-given');
        expect(given.value).toBe('');
        expect(component.promptStrengthConflict()?.strengthOfCatalogItemToken).toBe('250 mg');
        // Forgotten when another prompt opens.
        component.administerMedication('rx-para');
        expect(component.promptStrengthChanged()).toBeNull();
      });
    });

    it('a strength conflict the server is first to see: the prompt asks at once, with its words', () => {
      nurseServiceSpy.administerMedication.and.returnValue(
        throwError(() => ({
          status: 400,
          error: {
            fieldErrors: { strengthConflictReason: 'Le nom indique 1000 mg, l’article 500 mg.' },
          },
        })),
      );
      component.medications.set([{ id: 'rx-para', medication: 'Paracétamol 1 g' } as any]);
      component.administerMedication('rx-para');
      component.reasonText.set('Pas de scanner au chevet');
      expect(component.promptStrengthConflict()).toBeNull();

      component.confirmHoldRefuse();

      expect(component.promptStrengthConflict()?.strengthConflict).toBeTrue();
      expect(component.promptStrengthRefusal()).toContain('1000 mg');
      // Nothing is answered before the list read again has put both strengths on the screen.
      expect(component.confirmBlockReason()).toContain('SUBMIT_GUARD.STRENGTH_PAIR');
      component.medications.set([
        {
          id: 'rx-para',
          medication: 'Paracétamol 1 g',
          strengthConflict: true,
          ...shownPair,
        } as any,
      ]);
      expect(component.confirmBlockReason()).toContain('SUBMIT_GUARD.STRENGTH_GIVEN');
      // Asked for this dose only, and forgotten when another prompt opens.
      component.medications.set([{ id: 'rx-para', medication: 'Paracétamol 1 g' } as any]);
      component.administerMedication('rx-para');
      expect(component.promptStrengthConflict()).toBeNull();
    });

    it('Enter typed in a field of the Give dialog does not close it; Enter on the backdrop does', () => {
      fixture.detectChanges();
      component.medications.set([
        { id: 'rx-para', medication: 'Paracétamol 1 g', strengthConflict: true } as any,
      ]);
      component.administerMedication('rx-para');
      fixture.detectChanges();
      const given: HTMLInputElement = fixture.nativeElement.querySelector('#mar-strength-given');
      expect(given).withContext('the strength given field').toBeTruthy();
      given.value = '500 mg';
      given.dispatchEvent(new Event('input', { bubbles: true }));

      given.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
      fixture.detectChanges();

      expect(component.reasonPrompt()).withContext('the dialog is still open').not.toBeNull();
      expect(component.strengthAnswer()?.strengthGiven).toBe('500 mg');

      const backdrop: HTMLElement = given.closest('.modal-backdrop')!;
      backdrop.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
      expect(component.reasonPrompt()).toBeNull();
    });

    it('a controlled order no pharmacist has verified: the Give prompt says so and sends nothing', () => {
      nurseServiceSpy.administerMedication.and.returnValue(of({} as any));
      fixture.detectChanges();
      component.medications.set([
        {
          id: 'rx-mor',
          medication: 'Morphine 30 mg',
          strengthConflict: true,
          controlledSubstance: true,
          requiresPharmacistVerification: true,
          pharmacistVerified: false,
        } as any,
      ]);
      component.administerMedication('rx-mor');
      component.reasonText.set('Pas de scanner au chevet');
      component.strengthAnswer.set({
        strengthGiven: '10 mg',
        reason: 'Une raison assez longue',
        shown: shownPair,
      });
      fixture.detectChanges();

      expect(component.promptAwaitsPharmacist()).toBeTrue();
      // The strength and the reason are not asked of a dose the server refuses whatever they say.
      expect(component.promptStrengthConflict()).toBeNull();
      expect(
        fixture.nativeElement.querySelector('[data-testid="give-prompt-pharmacist"]'),
      ).toBeTruthy();
      expect(fixture.nativeElement.querySelector('#mar-strength-given')).toBeNull();
      // The order also states two strengths: what unblocks it is the prescriber's correction.
      expect(
        fixture.nativeElement.querySelector('[data-testid="give-prompt-pharmacist-strength"]'),
      ).toBeTruthy();
      expect(component.confirmBlockReason()).toContain('EMAR.PHARMACIST_BLOCKED_STRENGTH');
      component.confirmHoldRefuse();
      expect(nurseServiceSpy.administerMedication).not.toHaveBeenCalled();
      // With no strength conflict, the pharmacy is who unblocks it.
      component.medications.update((rows) =>
        rows.map((row) => ({ ...row, strengthConflict: false })),
      );
      fixture.detectChanges();
      expect(component.promptPharmacistBlockKey()).toBe('EMAR.PHARMACIST_BLOCKED_BODY');
      expect(
        fixture.nativeElement.querySelector('[data-testid="give-prompt-pharmacist-strength"]'),
      ).toBeNull();
      component.medications.update((rows) =>
        rows.map((row) => ({ ...row, strengthConflict: true })),
      );

      // Holding the same dose is asked nothing of the kind; once verified, the dose is asked as any other.
      component.promptHoldRefuse('rx-mor', 'HELD');
      expect(component.promptAwaitsPharmacist()).toBeFalse();
      component.medications.update((rows) =>
        rows.map((row) => ({ ...row, pharmacistVerified: true })),
      );
      component.administerMedication('rx-mor');
      expect(component.promptAwaitsPharmacist()).toBeFalse();
      expect(component.promptStrengthConflict()?.strengthConflict).toBeTrue();
    });

    it('a strength conflict: a controlled dose is given on the same statement, and holding asks nothing', () => {
      nurseServiceSpy.administerMedication.and.returnValue(of({} as any));
      component.medications.set([
        {
          id: 'rx-mor',
          medication: 'Morphine 30 mg',
          strengthConflict: true,
          controlledSubstance: true,
          ...shownPair,
        } as any,
      ]);
      component.administerMedication('rx-mor');
      component.reasonText.set('Pas de scanner au chevet');
      component.witnessUserId.set('u-witness');
      component.witnessConfirmed.set(true);
      component.confirmHoldRefuse();
      expect(nurseServiceSpy.administerMedication).not.toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalledWith('SUBMIT_GUARD.STRENGTH_GIVEN');

      component.strengthAnswer.set({
        strengthGiven: '10 mg',
        reason: 'Une raison assez longue',
        shown: shownPair,
      });
      component.confirmHoldRefuse();
      expect(nurseServiceSpy.administerMedication).toHaveBeenCalledTimes(1);
      const sent = nurseServiceSpy.administerMedication.calls.mostRecent().args[1];
      expect(sent.status).toBe('GIVEN');
      expect(sent.strengthGiven).toBe('10 mg');
      expect(sent.strengthConflictReason).toBe('Une raison assez longue');
      expect(sent.witnessUserId).toBe('u-witness');

      component.reasonPrompt.set({ taskId: 'rx-mor', action: 'HELD' });
      component.reasonText.set('Dosage à confirmer');
      expect(component.promptStrengthConflict()).toBeNull();
      component.confirmHoldRefuse();
      expect(nurseServiceSpy.administerMedication).toHaveBeenCalledWith('rx-mor', {
        status: 'HELD',
        note: 'Dosage à confirmer',
      });
    });

    it('D922: Give of a controlled drug from the station asks for a witness and sends it', () => {
      nurseServiceSpy.administerMedication.and.returnValue(of({} as any));
      component.medications.set([
        { id: 'rx-mor', medication: 'Morphine', controlledSubstance: true } as any,
      ]);
      component.administerMedication('rx-mor');
      component.reasonText.set('Pas de scanner au chevet');
      expect(component.promptNeedsWitness()).toBeTrue();
      component.confirmHoldRefuse();
      expect(nurseServiceSpy.administerMedication).not.toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalledWith('NURSE.WITNESS.REQUIRED');

      component.witnessUserId.set('u-witness');
      // QA R97-28: picked is not witnessed; the dose waits for the witness's own confirmation.
      component.confirmHoldRefuse();
      expect(nurseServiceSpy.administerMedication).not.toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalledWith('NURSE.WITNESS.CONFIRM_REQUIRED');

      component.witnessConfirmed.set(true);
      component.doseWaste.set({ quantityDrawn: 1, wasteQuantity: 0.5, invalid: false });
      component.confirmHoldRefuse();
      expect(nurseServiceSpy.administerMedication).toHaveBeenCalledWith('rx-mor', {
        status: 'GIVEN',
        overrideReason: 'Pas de scanner au chevet',
        witnessUserId: 'u-witness',
        quantityDrawn: 1,
        wasteQuantity: 0.5,
      });
    });

    /** QA r99: more discarded than drawn is refused by the button itself, with the reason said. */
    it('more discarded than drawn blocks the station Give, and unconfirmed witness says so', () => {
      nurseServiceSpy.administerMedication.and.returnValue(of({} as any));
      fixture.detectChanges();
      component.medications.set([
        { id: 'rx-mor', medication: 'Morphine', controlledSubstance: true } as any,
      ]);
      component.administerMedication('rx-mor');
      component.reasonText.set('Pas de scanner au chevet');
      component.witnessUserId.set('u-witness');
      component.witnessConfirmed.set(false);
      expect(component.confirmBlockReason()).toContain('SUBMIT_GUARD.WITNESS_CONFIRM');
      component.witnessConfirmed.set(true);
      component.doseWaste.set({ quantityDrawn: 1, wasteQuantity: 2, invalid: false });
      expect(component.confirmBlockReason()).toContain('SUBMIT_GUARD.WITNESS_EXCEEDS');
      component.confirmHoldRefuse();
      expect(nurseServiceSpy.administerMedication).not.toHaveBeenCalled();
      // A blank reason does not hide the quantity: every gap is said on the same press.
      component.reasonText.set('  ');
      const together = component.confirmBlockReason() ?? '';
      expect(together).toContain('SUBMIT_GUARD.REASON');
      expect(together).toContain('SUBMIT_GUARD.WITNESS_EXCEEDS');
      component.reasonText.set('Pas de scanner au chevet');
      component.doseWaste.set({ quantityDrawn: 2, wasteQuantity: 1, invalid: false });
      expect(component.confirmBlockReason()).toBeNull();
    });

    /** Review of #1638: "1e" in a quantity field blocks the dose; it is not sent as nothing stated, nor as zero. */
    it('a quantity that is not a number blocks the station Give until it is corrected', () => {
      nurseServiceSpy.administerMedication.and.returnValue(of({} as any));
      // The first render loads the ward; the dose under test is set after it.
      fixture.detectChanges();
      component.medications.set([
        { id: 'rx-mor', medication: 'Morphine', controlledSubstance: true } as any,
      ]);
      component.administerMedication('rx-mor');
      component.reasonText.set('Pas de scanner au chevet');
      component.witnessUserId.set('u-witness');
      component.witnessConfirmed.set(true);
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      // The reason is typed in its field, as the nurse does (the model reaches the field a tick later).
      const reason = host.querySelector('#mar-reason-input') as HTMLTextAreaElement;
      reason.value = 'Pas de scanner au chevet';
      reason.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      const drawn = host.querySelector('[data-testid="witness-drawn"]') as HTMLInputElement;
      const confirm = host.querySelector('button.modal-confirm') as HTMLButtonElement;

      typeNotANumber(drawn);
      fixture.detectChanges();
      expect(component.wasteNotANumber()).toBeTrue();
      confirm.click();
      fixture.detectChanges();
      expect(nurseServiceSpy.administerMedication).not.toHaveBeenCalled();

      typeNumber(drawn, '1');
      fixture.detectChanges();
      confirm.click();
      expect(nurseServiceSpy.administerMedication).toHaveBeenCalledWith('rx-mor', {
        status: 'GIVEN',
        overrideReason: 'Pas de scanner au chevet',
        witnessUserId: 'u-witness',
        quantityDrawn: 1,
      });
    });

    it("D78: a refusal shows the server's localised reason, not the generic toast", () => {
      nurseServiceSpy.administerMedication.and.returnValue(
        throwError(() => ({
          status: 400,
          error: { message: 'Cette dose a déjà été enregistrée.' },
        })),
      );
      component.promptHoldRefuse('rx-1', 'HELD');
      component.reasonText.set('NPO');
      component.confirmHoldRefuse();
      expect(toastSpy.error).toHaveBeenCalledWith('Cette dose a déjà été enregistrée.');
    });

    // QA D1210 (round 23, portal half): a dose given before the minimum gap
    // since the last one is refused on earlyDoseReason (nurse.mar.doseTooSoon).
    // The station's Give prompt stays open and the reason dialog opens over it
    // (an appModalDialog modal under the shared reason dialog written as a
    // sibling: the shape overlay-stack.spec.ts clicks with the mouse); the
    // dose is re-sent with the reason, the witness and override kept.
    it('D1210: a dose refused as too soon asks why, keeps the Give prompt, and is re-sent with the reason', () => {
      const why = 'Dose trop rapprochée : prochaine au plus tôt à 13:00 (toutes les 4 h).';
      nurseServiceSpy.administerMedication.and.returnValues(
        throwError(() => ({
          status: 400,
          error: { message: why, field: 'earlyDoseReason', fieldErrors: { earlyDoseReason: why } },
        })),
        of({} as any),
      );
      component.medications.set([
        { id: 'rx-mor', medication: 'Morphine', controlledSubstance: true } as any,
      ]);
      component.administerMedication('rx-mor');
      component.reasonText.set('Pas de scanner au chevet');
      component.witnessUserId.set('u-witness');
      component.witnessConfirmed.set(true);
      component.confirmHoldRefuse();

      expect(component.reasonPrompt()).withContext('the Give prompt stays open').not.toBeNull();
      expect(component.earlyDose()?.why).toBe(why);
      expect(toastSpy.error).not.toHaveBeenCalled();

      component.confirmEarlyDose('Douleur non contrôlée, avis du médecin');
      expect(nurseServiceSpy.administerMedication.calls.mostRecent().args).toEqual([
        'rx-mor',
        {
          status: 'GIVEN',
          overrideReason: 'Pas de scanner au chevet',
          witnessUserId: 'u-witness',
          earlyDoseReason: 'Douleur non contrôlée, avis du médecin',
        },
      ]);
      expect(component.reasonPrompt()).toBeNull();
      expect(component.earlyDose()).toBeNull();
    });

    it('r82 F2: a reason refused as too short keeps the early-dose and given-before dialogs open', () => {
      const why = 'Dose trop rapprochée : prochaine au plus tôt à 13:00 (toutes les 4 h).';
      const short = 'Indiquez un motif contenant au moins 10 caractères hors espaces.';
      nurseServiceSpy.administerMedication.and.returnValues(
        throwError(() => ({
          status: 400,
          error: { message: why, field: 'earlyDoseReason', fieldErrors: { earlyDoseReason: why } },
        })),
        throwError(() => ({
          status: 400,
          error: {
            message: short,
            field: 'earlyDoseReason',
            fieldErrors: { earlyDoseReason: short },
          },
        })),
      );
      component.medications.set([
        { id: 'rx-mor', medication: 'Morphine', controlledSubstance: true } as any,
      ]);
      component.administerMedication('rx-mor');
      component.reasonText.set('Pas de scanner au chevet');
      component.witnessUserId.set('u-witness');
      component.witnessConfirmed.set(true);
      component.confirmHoldRefuse();
      expect(component.earlyDose()).not.toBeNull();
      component.confirmEarlyDose('ok');

      expect(component.earlyDose()).withContext('the dialog stays open').not.toBeNull();
      expect(component.earlyDoseError()).toBe(short);
      expect(toastSpy.error).not.toHaveBeenCalled();

      // The same for the dose given before a review hold, refused on its own reason field.
      component.earlyDose.set(null);
      component.givenBeforeHold.set({
        prompt: { taskId: 'rx-mor', action: 'GIVEN' },
        payload: { status: 'GIVEN' },
        why: 'En attente de revue.',
      } as any);
      nurseServiceSpy.administerMedication.and.returnValue(
        throwError(() => ({
          status: 400,
          error: {
            message: short,
            field: 'givenBeforeHoldReason',
            fieldErrors: { givenBeforeHoldReason: short },
          },
        })),
      );
      component.confirmGivenBeforeHold('ok');
      expect(component.givenBeforeHold()).not.toBeNull();
      expect(component.givenBeforeError()).toBe(short);
      expect(toastSpy.error).not.toHaveBeenCalled();
    });

    it('D1210: any other refusal of the dose keeps its toast, no early-dose dialog', () => {
      nurseServiceSpy.administerMedication.and.returnValue(
        throwError(() => ({ status: 400, error: { message: 'Témoin requis.' } })),
      );
      component.administerMedication('rx-1');
      component.reasonText.set('Pas de scanner');
      component.confirmHoldRefuse();
      expect(component.earlyDose()).toBeNull();
      expect(toastSpy.error).toHaveBeenCalledWith('Témoin requis.');
    });

    it("D799: Give from the medications table shows the dose's cross-reactivity advisory first", () => {
      const card = {
        summary: 'Possible cross-reactivity: Ceftriaxone and the documented allergy to Penicillin',
        indicator: 'warning' as const,
        source: { label: 'HMS allergy check' },
      };
      component.medications.set([
        { id: 'rx-cef', medication: 'Ceftriaxone', cdsAdvisories: [card] } as any,
        { id: 'rx-para', medication: 'Paracetamol', cdsAdvisories: [] } as any,
      ]);
      component.administerMedication('rx-cef');
      expect(component.promptAdvisories()).toEqual([card]);
      component.administerMedication('rx-para');
      expect(component.promptAdvisories()).toEqual([]);
      // A hold is not a dose given: no advisory in that prompt.
      component.promptHoldRefuse('rx-cef', 'HELD');
      expect(component.promptAdvisories()).toEqual([]);
    });

    /** QA D1584 / D1585: the allergy stop's review state in its three forms, as the server reads it. */
    const stopCard = {
      summary:
        'Allergy alert: Amoxicillin is ordered and the patient has a documented allergy to Penicillin',
      indicator: 'critical' as const,
      source: { label: 'HMS allergy check' },
    };
    const reviewStates = {
      AWAITING_REVIEW: { state: 'AWAITING_REVIEW' as const },
      CONTINUE: {
        state: 'CONTINUE' as const,
        reviewedByName: 'Aminata Ouedraogo',
        reviewedAt: '2026-11-10T09:30:00',
        plan: 'Surveillance 30 min après chaque dose, adrénaline au chevet',
        rationale: 'Éruption cutanée ancienne',
      },
      STOP: {
        state: 'STOP' as const,
        reviewedByName: 'Aminata Ouedraogo',
        reviewedAt: '2026-11-10T09:30:00',
      },
    };
    function expectReviewState(container: Element | null, state: keyof typeof reviewStates): void {
      const box = container?.querySelector('[data-testid="allergy-review-state"]');
      expect(box?.classList).toContain(
        `allergy-review-state--${({ AWAITING_REVIEW: 'awaiting', CONTINUE: 'continue', STOP: 'stop' } as const)[state]}`,
      );
      const title =
        box?.querySelector('[data-testid="allergy-review-state-title"]')?.textContent ?? '';
      const plan = box?.querySelector('[data-testid="allergy-review-state-plan"]');
      const by = box?.querySelector('[data-testid="allergy-review-state-by"]');
      if (state === 'AWAITING_REVIEW') {
        expect(title).toContain('ALLERGY_REVIEW_STATE.TITLE_AWAITING');
        expect(by).toBeNull();
        expect(plan).toBeNull();
      } else if (state === 'CONTINUE') {
        expect(title).toContain('ALLERGY_REVIEW_STATE.TITLE_CONTINUE');
        expect(by).not.toBeNull();
        expect(plan?.textContent).toContain('adrénaline au chevet');
        expect(box?.textContent).toContain('Éruption cutanée ancienne');
      } else {
        expect(title).toContain('ALLERGY_REVIEW_STATE.TITLE_STOP');
        expect(by).not.toBeNull();
        expect(plan).toBeNull();
      }
    }

    for (const state of ['AWAITING_REVIEW', 'CONTINUE', 'STOP'] as const) {
      it(`QA D1584: the MAR row and the Give prompt show the review state (${state})`, () => {
        const rows = [
          {
            id: 'rx-amox',
            medication: 'Amoxicillin',
            dose: '500 mg',
            route: 'PO',
            status: 'DUE',
            dueTime: '2026-11-10T10:00:00',
            cdsAdvisories: [stopCard],
            allergyReview: reviewStates[state],
          },
        ] as any;
        nurseServiceSpy.getMedicationMAR.and.returnValue(of(rows));
        component.refresh();
        component.activeSection.set('medications');
        component['pendingLoads'].set(0);
        fixture.detectChanges();
        const row = fixture.nativeElement.querySelector('[data-testid="med-advisory-rx-amox"]')
          ?.parentElement as Element | null;
        expectReviewState(row, state);

        component.administerMedication('rx-amox');
        expect(component.promptAllergyReview()).toEqual(reviewStates[state]);
        component.promptHoldRefuse('rx-amox', 'HELD');
        expect(component.promptAllergyReview()).toBeNull();
      });
    }

    it('D130: Escape closes the nurse task modal', () => {
      component.taskCreateOpen.set(true);
      component.onEscapeKey();
      expect(component.taskCreateOpen()).toBeFalse();
    });

    it('D130: Escape closes the care note modal', () => {
      component.careNoteFor.set({ patientId: 'p1', patientName: 'A' });
      component.onEscapeKey();
      expect(component.careNoteFor()).toBeNull();
    });
  });

  // QA D622: the admission time is stored as UTC wall clock; the pending
  // admissions row must show that instant in the user's zone.
  it('shows the admission time on the hospital clock (D622, r96)', () => {
    nurseServiceSpy.getPendingAdmissions.and.returnValue(
      of([
        {
          admissionId: 'a1',
          patientName: 'Awa Traore',
          status: 'PENDING',
          admissionDateTime: '2026-10-23T02:30:00',
        } as any,
      ]),
    );
    fixture.detectChanges();
    component.activeSection.set('admissions');
    fixture.detectChanges();
    // r96 (PR1/T3): the hospital's clock (UTC+0 by default), whatever the reader's zone.
    const expected = displayDate('2026-10-23T02:30:00Z', 'en-US');
    const cells = Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('td')).map(
      (td) => td.textContent?.trim(),
    );
    expect(cells).toContain(expected);
  });

  // QA D1189 (round 22): an empty care note was refused by the server and the
  // nurse read only "Échec de l'enregistrement de la note de soins".
  describe('QA D1189: the care note says why it is refused', () => {
    function openNote(): HTMLElement {
      component.openCareNote('p1', 'Adjaratou Sankara');
      fixture.detectChanges();
      return fixture.nativeElement as HTMLElement;
    }

    it('an empty note (or a title alone) is refused at the narrative, with the server’s reason, and nothing is sent', () => {
      const host = openNote();
      component.updateCareNoteField('title', 'Surveillance');
      fixture.detectChanges();
      host.querySelector<HTMLButtonElement>('[data-testid="care-note-save"]')!.click();
      fixture.detectChanges();
      expect(nurseServiceSpy.createCareNote).not.toHaveBeenCalled();
      expect(host.querySelector('#cn-narrative')?.getAttribute('aria-invalid')).toBe('true');
      expect(host.querySelector('[data-testid="submit-guard-reason"]')?.textContent?.trim()).toBe(
        'NURSE.CARE_NOTE_EMPTY',
      );
    });

    it('a refusal the server sends anyway is shown as sent, not as a generic toast', () => {
      const host = openNote();
      component.updateCareNoteField('dataPart', 'TA 12/8, apyrétique');
      fixture.detectChanges();
      nurseServiceSpy.createCareNote.and.returnValue(
        throwError(() => ({
          status: 400,
          error: { message: 'Rédigez la note : une note de soins vide n’est pas enregistrée.' },
        })),
      );
      host.querySelector<HTMLButtonElement>('[data-testid="care-note-save"]')!.click();
      fixture.detectChanges();
      expect(nurseServiceSpy.createCareNote).toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalledWith(
        'Rédigez la note : une note de soins vide n’est pas enregistrée.',
      );
      expect(toastSpy.error).not.toHaveBeenCalledWith('NURSE.TOAST.NOTE_FAILED');
    });
  });
});

describe('localInputToUtcIso (QA D777)', () => {
  it('sends the nurse-picked local wall time as a UTC instant, not as a zone-less UTC guess', () => {
    const picked = '2026-10-24T14:00';
    const sent = localInputToUtcIso(picked);
    expect(sent).toBe(new Date(2026, 9, 24, 14, 0).toISOString());
    expect(sent?.endsWith('Z')).toBeTrue();
  });

  it('sends nothing for an empty or unreadable value', () => {
    expect(localInputToUtcIso('')).toBeUndefined();
    expect(localInputToUtcIso(undefined)).toBeUndefined();
    expect(localInputToUtcIso('not a date')).toBeUndefined();
  });
});
