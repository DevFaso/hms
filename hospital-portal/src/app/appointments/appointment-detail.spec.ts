import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter, ActivatedRoute, Router } from '@angular/router';
import { NEVER, of, throwError, Subject } from 'rxjs';
import { AppointmentDetailComponent } from './appointment-detail';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { AppointmentService, AppointmentResponse } from '../services/appointment.service';
import { ReceptionService } from '../reception/reception.service';
import { ToastService } from '../core/toast.service';
import { AuthService } from '../auth/auth.service';
import { PermissionService } from '../core/permission.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('AppointmentDetailComponent', () => {
  let component: AppointmentDetailComponent;
  let fixture: ComponentFixture<AppointmentDetailComponent>;
  let router: Router;

  const mockAppointment: AppointmentResponse = {
    id: 'appt-1',
    appointmentDate: '2026-04-14',
    startTime: '17:30:00',
    endTime: '18:00:00',
    status: 'CONFIRMED',
    patientId: 'p1',
    patientName: 'Patient001',
    patientEmail: 'patient@test.com',
    patientPhone: '555-1234',
    staffId: 's1',
    staffName: 'Dr. Smith',
    staffEmail: 'dr@test.com',
    hospitalId: 'h1',
    hospitalName: 'Test Hospital',
    hospitalAddress: '123 Main St',
    departmentId: 'd1',
    reason: 'Follow-up',
    notes: null,
    createdByName: 'Admin',
    createdAt: '2026-04-13T10:00:00',
    updatedAt: '2026-04-13T10:00:00',
  } as any;

  const mockAppointmentService = {
    getById: jasmine.createSpy('getById').and.returnValue(of(mockAppointment)),
    update: jasmine.createSpy('update').and.returnValue(of(mockAppointment)),
    updateStatus: jasmine.createSpy('updateStatus').and.returnValue(of(mockAppointment)),
    bookingTimeCheck: jasmine.createSpy('bookingTimeCheck').and.returnValue(of({})),
  };

  const mockReceptionService = {
    checkInPatient: jasmine
      .createSpy('checkInPatient')
      .and.returnValue(of({ appointmentId: 'appt-1', appointmentStatus: 'CHECKED_IN' })),
  };

  const mockToastService = {
    success: jasmine.createSpy('success'),
    error: jasmine.createSpy('error'),
  };

  const mockAuthService = {
    getRoles: () => ['ROLE_RECEPTIONIST'],
    hasAnyRole: (r: string[]) => r.includes('ROLE_RECEPTIONIST'),
    getToken: () => 'fake-token',
    getUserProfile: () => ({
      id: 'u1',
      username: 'receptionist1',
      email: 'recep@test.com',
      roles: ['ROLE_RECEPTIONIST'],
      staffId: 's2',
      active: true,
    }),
  };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [AppointmentDetailComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { paramMap: { get: () => 'appt-1' } } },
        },
        { provide: AppointmentService, useValue: mockAppointmentService },
        { provide: ReceptionService, useValue: mockReceptionService },
        { provide: ToastService, useValue: mockToastService },
        { provide: AuthService, useValue: mockAuthService },
      ],
    }).compileComponents();

    const permissions = TestBed.inject(PermissionService);
    const existingPermission = permissions.hasPermission.bind(permissions);
    spyOn(permissions, 'hasPermission').and.callFake((name) =>
      name === 'View Patient Records' ? true : existingPermission(name),
    );
    fixture = TestBed.createComponent(AppointmentDetailComponent);
    component = fixture.componentInstance;
    router = TestBed.inject(Router);
    fixture.detectChanges();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('hides appointment mutations when the hospital denies writes', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    fixture.detectChanges();
    expect(component.canCancel).toBeFalse();
    expect(component.canReschedule).toBeFalse();
    expect(component.canUpdateStatus).toBeFalse();
    expect(component.canCheckIn).toBeFalse();
    component.openReschedule();
    component.openCancelConfirm();
    expect(component.showReschedule()).toBeFalse();
    expect(component.showCancelConfirm()).toBeFalse();
  });

  it('should load appointment on init', () => {
    expect(mockAppointmentService.getById).toHaveBeenCalledWith('appt-1');
    expect(component.appointment()).toBeTruthy();
    expect(component.appointment()?.id).toBe('appt-1');
  });

  it('QA r121 S-1: an appointment that failed to load is not « not found »: the page stays and offers to retry', () => {
    const navigate = spyOn(router, 'navigate');
    for (const status of [0, 500, 503]) {
      mockToastService.error.calls.reset();
      mockAppointmentService.getById.and.returnValue(throwError(() => ({ status })));
      component.loadAppointment('appt-1');
      fixture.detectChanges();
      expect(component.loadFailed()).withContext(`${status}`).toBeTrue();
      expect(mockToastService.error).not.toHaveBeenCalled();
      expect(navigate).not.toHaveBeenCalled();
    }
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[data-testid="record-load-failed"]')?.textContent).toContain(
      'COMMON.RECORD_LOAD_FAILED',
    );
    mockAppointmentService.getById.calls.reset();
    mockAppointmentService.getById.and.returnValue(of(mockAppointment));
    (el.querySelector('[data-testid="record-load-failed"] button') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(mockAppointmentService.getById).toHaveBeenCalledOnceWith('appt-1');
    expect(component.loadFailed()).toBeFalse();
    expect(el.querySelector('[data-testid="record-load-failed"]')).toBeNull();
  });

  it('QA r121 S-1: a refresh that fails after a check-in does not leave the old status and its actions on screen', () => {
    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent).toContain(mockAppointment.patientName);
    mockAppointmentService.getById.and.returnValue(throwError(() => ({ status: 503 })));

    component.onCheckedIn();
    fixture.detectChanges();

    expect(component.appointment()).toBeNull();
    expect(el.textContent).not.toContain(mockAppointment.patientName);
    expect(el.querySelector('[data-testid="record-load-failed"]')).not.toBeNull();
    mockAppointmentService.getById.and.returnValue(of(mockAppointment));
    component.retryLoad();
    fixture.detectChanges();
    expect(el.textContent).toContain(mockAppointment.patientName);
  });

  it('QA r121 S-1: only the 404 says « not found » and returns to the list', () => {
    const navigate = spyOn(router, 'navigate');
    mockToastService.error.calls.reset();
    mockAppointmentService.getById.and.returnValue(throwError(() => ({ status: 404 })));
    component.loadAppointment('appt-1');
    expect(component.loadFailed()).toBeFalse();
    expect(mockToastService.error).toHaveBeenCalledWith('APPOINTMENTS.NOT_FOUND');
    expect(navigate).toHaveBeenCalledWith(['/appointments']);
    mockAppointmentService.getById.and.returnValue(of(mockAppointment));
  });

  it('links the appointment patient to their record with the owning hospital', () => {
    const link = (fixture.nativeElement as HTMLElement).querySelector<HTMLAnchorElement>(
      '[data-testid="appointment-patient-link"]',
    );
    expect(link?.getAttribute('href')).toBe('/patients/p1?hospitalId=h1');
    expect(link?.textContent).toContain(mockAppointment.patientName);
  });

  it('keeps the patient name as text when record access is unavailable', () => {
    const permission = TestBed.inject(PermissionService).hasPermission as jasmine.Spy;
    permission.and.returnValue(false);
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="appointment-patient-link"]'),
    ).toBeNull();
    expect(fixture.nativeElement.textContent).toContain(mockAppointment.patientName);
  });

  it('checkIn actually checks the patient in instead of just navigating', () => {
    // THE REGRESSION, and the spec that used to guard it read
    // "goToCheckIn should navigate to /reception" — it asserted the button
    // did nothing but change the URL, which is precisely what was wrong.
    // Check-in is what creates the Encounter(ARRIVED) the Patient Tracker
    // board is built from; without the API call the board stays empty
    // however many times the button is pressed.
    const navigate = spyOn(router, 'navigate');
    mockReceptionService.checkInPatient.calls.reset();
    mockAppointmentService.getById.calls.reset();

    // QA D1415: the button opens the dialog that attests the identity; it sends nothing itself.
    component.checkIn();
    expect(component.checkinItem()?.appointmentId).toBe('appt-1');
    expect(mockReceptionService.checkInPatient).not.toHaveBeenCalled();
    expect(navigate).not.toHaveBeenCalled();

    component.onCheckedIn();
    expect(component.checkinItem()).toBeNull();
    // Re-read rather than patching locally — check-in also stamps
    // checkedInAt and creates the encounter.
    expect(mockAppointmentService.getById).toHaveBeenCalledWith('appt-1');
  });

  it('reschedule saves the appointment as SCHEDULED, not RESCHEDULED', () => {
    // Writing RESCHEDULED stranded the appointment: no action buttons on this
    // page, no check-in icon in the reception queue, and checkInPatient
    // rejects the status outright. Right date, right time, no way to act.
    mockAppointmentService.update.calls.reset();
    component.rescheduleDate = '2099-01-01';
    component.rescheduleStart = '09:00:00';

    component.submitReschedule();

    expect(mockAppointmentService.update).toHaveBeenCalled();
    const req = mockAppointmentService.update.calls.mostRecent().args[1];
    expect(req.status).toBe('SCHEDULED');
    expect(req.status).not.toBe('RESCHEDULED');
    expect(req.appointmentDate).toBe('2099-01-01');
    // QA D1060: the desk does not choose the length; the slot rules do.
    expect(req.endTime).toBeUndefined();
  });

  it('QA D1306: a past reschedule date is marked on the field, not only toasted', () => {
    mockAppointmentService.update.calls.reset();
    component.showReschedule.set(true);
    fixture.detectChanges();
    component.rescheduleDate = '2000-01-01';
    component.rescheduleStart = '09:00:00';

    component.submitReschedule();

    expect(mockAppointmentService.update).not.toHaveBeenCalled();
    expect(mockToastService.error).toHaveBeenCalledWith('APPOINTMENTS.DATE_IN_PAST');
    const date = (fixture.nativeElement as HTMLElement).querySelector('#reschedDate');
    expect(date?.getAttribute('aria-invalid')).toBe('true');
  });

  it('markAsScheduled sends the SCHEDULE action for legacy stranded rows', () => {
    mockAppointmentService.updateStatus.calls.reset();
    component.markAsScheduled();
    expect(mockAppointmentService.updateStatus).toHaveBeenCalledWith('appt-1', 'SCHEDULE');
  });

  it('canUpdateStatus should be true for ROLE_RECEPTIONIST', () => {
    expect(component.canUpdateStatus).toBeTrue();
  });

  it('canCheckIn should be true for ROLE_RECEPTIONIST on a CONFIRMED appointment', () => {
    expect(component.canCheckIn).toBeTrue();
  });

  it('canCheckIn is false for a status the backend would refuse', () => {
    // The role check alone used to decide this, so the button appeared on
    // appointments that ReceptionServiceImpl.checkInPatient rejects with an
    // IllegalStateException. Drawing it just moves the failure one click
    // later, onto an error toast the receptionist can do nothing about.
    for (const status of ['RESCHEDULED', 'CHECKED_IN', 'COMPLETED', 'CANCELLED'] as const) {
      component.appointment.set({ ...mockAppointment, status });
      expect(component.canCheckIn)
        .withContext(`check-in must not be offered for ${status}`)
        .toBeFalse();
    }
    component.appointment.set(mockAppointment);
  });

  it('QA D788: Complete is not offered on a CHECKED_IN appointment, whose open visit completes it', () => {
    component.appointment.set({ ...mockAppointment, status: 'CHECKED_IN' });
    fixture.detectChanges();
    expect(component.canComplete).toBeFalse();
    expect(fixture.nativeElement.querySelector('.btn-complete')).toBeNull();
    // QA D946: a patient who arrived is not "absent"; leaving unseen is closed from the flow board.
    expect(fixture.nativeElement.querySelector('.btn-noshow')).toBeNull();

    for (const status of ['CONFIRMED', 'IN_PROGRESS'] as const) {
      component.appointment.set({ ...mockAppointment, status });
      fixture.detectChanges();
      expect(component.canComplete).withContext(status).toBeTrue();
      expect(fixture.nativeElement.querySelector('.btn-complete'))
        .withContext(status)
        .not.toBeNull();
    }
    component.appointment.set(mockAppointment);
  });

  it('QA D946: Absent is offered on a SCHEDULED or CONFIRMED appointment, never once the patient arrived', () => {
    for (const status of ['SCHEDULED', 'CONFIRMED'] as const) {
      component.appointment.set({ ...mockAppointment, status });
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('[data-testid="mark-no-show"]'))
        .withContext(status)
        .not.toBeNull();
    }
    for (const status of ['CHECKED_IN', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED'] as const) {
      component.appointment.set({ ...mockAppointment, status });
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('[data-testid="mark-no-show"]'))
        .withContext(status)
        .toBeNull();
    }
    component.appointment.set(mockAppointment);
  });

  it('time fields should include seconds for slice pipe to trim', () => {
    const appt = component.appointment();
    expect(appt?.startTime).toBe('17:30:00');
    expect(appt?.endTime).toBe('18:00:00');
    // The template uses | slice:0:5 to display 17:30 and 18:00
  });

  it('getStatusClass should return correct class for CONFIRMED', () => {
    expect(component.getStatusClass('CONFIRMED')).toBe('status-confirmed');
  });

  it('canCancel should be true for CONFIRMED status', () => {
    expect(component.canCancel).toBeTrue();
  });

  it('canReschedule should be true for CONFIRMED status', () => {
    expect(component.canReschedule).toBeTrue();
  });
  describe('R115-P3-06: a slot closed by hand, in the move dialog', () => {
    const notice =
      'Ce créneau a été fermé par l’administration. Motif : « Réunion de service ». Pour le réserver quand même, indiquez le motif du surbooking.';

    /** The dialog moves the visit to a time that is no free published slot. */
    const moveOffSlot = (timeCheck: unknown): void => {
      mockAppointmentService.bookingTimeCheck.and.returnValue(timeCheck);
      component.openReschedule();
      component.rescheduleDate = '2099-01-01';
      component.rescheduleStart = '09:00';
      component.checkRescheduleSlot();
      TestBed.inject(HttpTestingController)
        .match((r) => r.url === '/slots/search/page')
        .forEach((r) =>
          r.flush({ content: [], totalElements: 0, totalPages: 1, number: 0, last: true }),
        );
      fixture.detectChanges();
    };

    afterEach(() => {
      mockAppointmentService.bookingTimeCheck.and.returnValue(of({}));
      TestBed.inject(HttpTestingController).match(() => true);
    });

    it('says the slot was closed, and why, above the overbooking reason', () => {
      moveOffSlot(of({ closedSlotNotice: notice }));

      expect(component.rescheduleClosedSlotNotice()).toBe(notice);
      expect(component.rescheduleNeedsOverbookReason()).toBeTrue();
      const shown = (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="resched-overbook"] [data-testid="resched-closed-slot"]',
      );
      expect(shown?.textContent).toContain('Réunion de service');
    });

    it('an ordinary off-slot time asks its reason with no closed-slot notice', () => {
      moveOffSlot(of({}));

      expect(component.rescheduleNeedsOverbookReason()).toBeTrue();
      expect(
        (fixture.nativeElement as HTMLElement).querySelector('[data-testid="resched-closed-slot"]'),
      ).toBeNull();
    });

    it('review of #1752: a reason written for one time is never sent for another whose check is pending or failed', () => {
      moveOffSlot(of({}));
      expect(component.rescheduleNeedsOverbookReason()).toBeTrue();
      component.rescheduleOverbookReason = 'Urgence';

      for (const unanswered of [NEVER, throwError(() => ({ status: 0 }))]) {
        // Another time, whose check gives no answer: the reason written before goes at once.
        mockAppointmentService.bookingTimeCheck.and.returnValue(unanswered);
        component.rescheduleStart = component.rescheduleStart === '09:30' ? '09:45' : '09:30';
        component.checkRescheduleSlot();
        TestBed.inject(HttpTestingController)
          .match((r) => r.url === '/slots/search/page')
          .forEach((r) =>
            r.flush({ content: [], totalElements: 0, totalPages: 1, number: 0, last: true }),
          );
        expect(component.rescheduleOverbookReason).toBe('');
        expect(component.rescheduleOffSlot()).toBeTrue();
        expect(component.rescheduleNeedsOverbookReason()).toBeFalse();

        // Nothing left behind the hidden field is sent: the server refuses, and says the slot was closed.
        component.rescheduleOverbookReason = 'Urgence';
        mockAppointmentService.update.calls.reset();
        mockAppointmentService.update.and.returnValue(
          throwError(() => ({ status: 400, error: { field: 'overbookReason', message: notice } })),
        );
        component.submitReschedule();
        mockAppointmentService.update.and.returnValue(of(mockAppointment));
        expect(mockAppointmentService.update).toHaveBeenCalledTimes(1);
        expect(
          mockAppointmentService.update.calls.mostRecent().args[1].overbookReason,
        ).toBeUndefined();
        expect(component.rescheduleNeedsOverbookReason()).toBeTrue();
      }
    });

    it('review of #1752: a late refusal asking the reason for the time sent opens nothing for a time chosen since', () => {
      const move = new Subject<never>();
      mockAppointmentService.bookingTimeCheck.and.returnValue(of({}));
      mockAppointmentService.update.and.returnValue(move);
      component.openReschedule();
      component.rescheduleDate = '2099-01-01';
      component.rescheduleStart = '09:00';
      component.submitReschedule();

      // While the move is on its way, the desk picks 10:15, a free published slot.
      component.rescheduleStart = '10:15';
      component.checkRescheduleSlot();
      TestBed.inject(HttpTestingController)
        .match((r) => r.url === '/slots/search/page')
        .forEach((r) =>
          r.flush({
            content: [{ id: 's0', startAt: '2099-01-01T10:15:00' }],
            totalElements: 1,
            totalPages: 1,
            number: 0,
            last: true,
          }),
        );
      expect(component.rescheduleOffSlot()).toBeFalse();

      mockToastService.error.calls.reset();
      move.error({ status: 400, error: { field: 'overbookReason', message: notice } });
      mockAppointmentService.update.and.returnValue(of(mockAppointment));

      // The refusal was of 09:00: it is said, and asks no reason for 10:15.
      expect(component.rescheduleOffSlot()).toBeFalse();
      expect(component.rescheduleNeedsOverbookReason()).toBeFalse();
      expect(mockToastService.error.calls.mostRecent().args[0]).toContain('Réunion de service');
    });

    it('when the time check gives no answer the reason is not asked up front; the refusal then opens it', () => {
      moveOffSlot(throwError(() => ({ status: 0 })));

      expect(component.rescheduleOffSlot()).toBeTrue();
      expect(component.rescheduleNeedsOverbookReason()).toBeFalse();
      expect(
        (fixture.nativeElement as HTMLElement).querySelector('[data-testid="resched-overbook"]'),
      ).toBeNull();

      mockAppointmentService.update.and.returnValue(
        throwError(() => ({ status: 400, error: { field: 'overbookReason', message: notice } })),
      );
      mockToastService.error.calls.reset();
      component.submitReschedule();
      mockAppointmentService.update.and.returnValue(of(mockAppointment));

      expect(component.rescheduleNeedsOverbookReason()).toBeTrue();
      expect(mockToastService.error.calls.mostRecent().args[0]).toContain('Réunion de service');
    });

    /** The server refuses the move sent: the time is bookable, with a reason. */
    const refuseForReason = (): void => {
      mockAppointmentService.update.calls.reset();
      mockAppointmentService.update.and.returnValue(
        throwError(() => ({ status: 400, error: { field: 'overbookReason', message: notice } })),
      );
      component.submitReschedule();
      mockAppointmentService.update.and.returnValue(of(mockAppointment));
      fixture.detectChanges();
    };
    const overbookField = (): Element | null =>
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="resched-overbook"]');

    it('follow-up to #1752: the overlap cleared since, the reason asked by the server is shown and sent', () => {
      moveOffSlot(of({ refusal: 'Ce créneau est déjà réservé' }));
      expect(overbookField()).toBeNull();

      refuseForReason();
      expect(component.rescheduleTimeRefusal()).toBeNull();
      expect(overbookField()).not.toBeNull();

      component.rescheduleOverbookReason = 'Urgence';
      mockAppointmentService.update.calls.reset();
      component.submitReschedule();
      expect(mockAppointmentService.update.calls.mostRecent().args[1].overbookReason).toBe(
        'Urgence',
      );
    });

    it('follow-up to #1752: checks still on their way when the server asks the reason do not hide it again', () => {
      const lateCheck = new Subject<{ refusal?: string }>();
      mockAppointmentService.bookingTimeCheck.and.returnValue(lateCheck);
      component.openReschedule();
      component.rescheduleDate = '2099-01-01';
      component.rescheduleStart = '09:00';
      component.checkRescheduleSlot();
      const lateSlots = TestBed.inject(HttpTestingController).match(
        (r) => r.url === '/slots/search/page',
      );
      expect(lateSlots.length).toBe(1);

      refuseForReason();
      expect(overbookField()).not.toBeNull();

      lateCheck.next({ refusal: 'Ce créneau est déjà réservé' });
      lateSlots
        .filter((r) => !r.cancelled)
        .forEach((r) =>
          r.flush({
            content: [{ id: 's0', startAt: '2099-01-01T09:00:00' }],
            totalElements: 1,
            totalPages: 1,
            number: 0,
            last: true,
          }),
        );
      fixture.detectChanges();

      expect(component.rescheduleTimeRefusal()).toBeNull();
      expect(overbookField()).not.toBeNull();
    });

    it('follow-up to #1752: another time chosen since is still held to its own refusal', () => {
      const move = new Subject<never>();
      mockAppointmentService.update.and.returnValue(move);
      moveOffSlot(of({}));
      component.submitReschedule();
      component.rescheduleStart = '10:15';
      mockAppointmentService.bookingTimeCheck.and.returnValue(of({ refusal: 'Déjà réservé' }));
      component.checkRescheduleSlot();

      move.error({ status: 400, error: { field: 'overbookReason', message: notice } });
      mockAppointmentService.update.and.returnValue(of(mockAppointment));

      expect(component.rescheduleTimeRefusal()).toBe('Déjà réservé');
      expect(component.rescheduleNeedsOverbookReason()).toBeFalse();
    });

    it('follow-up to #1752: the dialog reopened starts without the refusal of a time left behind', () => {
      const lateCheck = new Subject<{ refusal?: string }>();
      moveOffSlot(of({ refusal: 'Déjà réservé' }));
      component.closeReschedule();
      component.openReschedule();
      expect(component.rescheduleTimeRefusal()).toBeNull();

      moveOffSlot(lateCheck);
      component.closeReschedule();
      component.openReschedule();
      lateCheck.next({ refusal: 'Déjà réservé' });
      expect(component.rescheduleTimeRefusal()).toBeNull();
    });
  });

  describe('QA D1126 / D1132: a cancel or a no-show asks for the reason (clicked, not called)', () => {
    const click = (selector: string): void => {
      const el = fixture.nativeElement.querySelector(selector) as HTMLElement | null;
      expect(el).withContext(selector).not.toBeNull();
      el!.click();
      fixture.detectChanges();
    };
    const typeReason = async (text: string): Promise<void> => {
      const area = fixture.nativeElement.querySelector(
        '[data-testid="drop-reason"]',
      ) as HTMLTextAreaElement;
      area.value = text;
      area.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      await fixture.whenStable();
    };

    beforeEach(() => {
      component.appointment.set({ ...mockAppointment, status: 'CONFIRMED' });
      fixture.detectChanges();
      mockAppointmentService.updateStatus.calls.reset();
    });

    it('the cancel dialog refuses a blank reason on click and sends the typed one', async () => {
      click('.page-header .btn-danger');
      expect(fixture.nativeElement.querySelector('[data-testid="drop-reason"]')).not.toBeNull();

      click('[data-testid="drop-confirm"]');
      expect(mockAppointmentService.updateStatus).not.toHaveBeenCalled();
      expect(
        fixture.nativeElement.querySelector('[data-testid="drop-reason-error"]'),
      ).not.toBeNull();
      const confirm = fixture.nativeElement.querySelector(
        '[data-testid="drop-confirm"]',
      ) as HTMLButtonElement;
      expect(confirm.disabled).withContext('never silently disabled (D1089)').toBeFalse();

      await typeReason('  Patient called to cancel  ');
      click('[data-testid="drop-confirm"]');
      expect(mockAppointmentService.updateStatus).toHaveBeenCalledWith(
        'appt-1',
        'CANCEL',
        'Patient called to cancel',
      );
    });

    it('QA D1326: the reason box is starred and declared required, like every reason field', () => {
      click('.page-header .btn-danger');
      const area = fixture.nativeElement.querySelector('#dropReason') as HTMLTextAreaElement;
      expect(area.required).toBeTrue();
      expect(area.getAttribute('aria-required')).toBe('true');
      const label = fixture.nativeElement.querySelector('label[for="dropReason"]') as HTMLElement;
      expect(label.textContent).toContain('*');
    });

    it('the no-show button opens the same dialog and sends NO_SHOW with its reason', async () => {
      click('[data-testid="mark-no-show"]');
      expect(mockAppointmentService.updateStatus).not.toHaveBeenCalled();

      click('[data-testid="drop-confirm"]');
      expect(mockAppointmentService.updateStatus).not.toHaveBeenCalled();

      await typeReason('No answer on three calls');
      click('[data-testid="drop-confirm"]');
      expect(mockAppointmentService.updateStatus).toHaveBeenCalledWith(
        'appt-1',
        'NO_SHOW',
        'No answer on three calls',
      );
    });

    it('QA D1124: before the start time Absent and Complete stay clickable and say why they refuse', () => {
      component.appointment.set({
        ...mockAppointment,
        status: 'CONFIRMED',
        appointmentDate: '2099-01-01',
      });
      fixture.detectChanges();
      for (const [selector, reason] of [
        ['[data-testid="mark-no-show"]', 'APPOINTMENTS.CANNOT_NO_SHOW_BEFORE_START'],
        ['.btn-complete', 'APPOINTMENTS.CANNOT_COMPLETE_BEFORE_START'],
      ] as const) {
        const button = fixture.nativeElement.querySelector(selector) as HTMLButtonElement;
        expect(button.disabled).withContext(`${selector} never silently disabled`).toBeFalse();
        click(selector);
        expect(button.nextElementSibling?.textContent?.trim()).withContext(selector).toBe(reason);
      }
      expect(fixture.nativeElement.querySelector('[data-testid="drop-reason"]'))
        .withContext('the no-show dialog does not open before the start time')
        .toBeNull();
      expect(mockAppointmentService.updateStatus).not.toHaveBeenCalled();
    });

    it('shows the kept reason on the appointment', () => {
      component.appointment.set({
        ...mockAppointment,
        status: 'CANCELLED',
        statusReason: 'Doctor away',
      });
      fixture.detectChanges();
      const row = fixture.nativeElement.querySelector(
        '[data-testid="status-reason"]',
      ) as HTMLElement;
      expect(row?.textContent).toContain('Doctor away');
      // QA D1171: its label is not the visit's "Reason" a second time.
      const labels = Array.from(row.parentElement!.querySelectorAll('.field-label')).map((l) =>
        l.textContent?.trim(),
      );
      expect(row.querySelector('.field-label')?.textContent?.trim()).toBe(
        'APPOINTMENTS.STATUS_REASON_CANCELLED',
      );
      expect(new Set(labels).size)
        .withContext('no label repeats in the appointment card')
        .toBe(labels.length);
    });
  });
});
