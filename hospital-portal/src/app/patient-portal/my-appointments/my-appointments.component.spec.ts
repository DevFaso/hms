import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { ActivatedRoute } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, throwError } from 'rxjs';
import { MyAppointmentsComponent } from './my-appointments.component';
import { PatientPortalService, PortalAppointment } from '../../services/patient-portal.service';
import { DEFAULT_HOSPITAL_TIME_ZONE, displayTimeZone } from '../../shared/hospital-clock';
import { HospitalDayService } from '../../shared/hospital-day.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('MyAppointmentsComponent', () => {
  let component: MyAppointmentsComponent;
  let fixture: ComponentFixture<MyAppointmentsComponent>;
  let portalService: jasmine.SpyObj<PatientPortalService>;

  // Mutable so a deep-link test can set the params and re-run ngOnInit.
  // The component reads the SNAPSHOT, matching how it is actually entered:
  // one navigation from an emailed link, not a live param stream.
  let queryParams: Record<string, string> = {};

  beforeEach(async () => {
    const spy = jasmine.createSpyObj('PatientPortalService', [
      'getMyAppointments',
      'readMyAppointments',
      'getSchedulingHospitals',
      'getSchedulingDepartments',
      'getSchedulingProviders',
      'bookAppointment',
      'getOpenSlots',
      'getRescheduleSlots',
    ]);
    queryParams = {};
    spy.getOpenSlots.and.returnValue(of([]));
    spy.getRescheduleSlots.and.returnValue(of([]));
    spy.getMyAppointments.and.returnValue(of([]));
    spy.getSchedulingHospitals.and.returnValue(of([]));
    spy.getSchedulingDepartments.and.returnValue(of([]));
    spy.getSchedulingProviders.and.returnValue(of([]));
    spy.bookAppointment.and.returnValue(of({} as PortalAppointment));

    await TestBed.configureTestingModule({
      imports: [MyAppointmentsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PatientPortalService, useValue: spy },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { queryParamMap: { get: (k: string) => queryParams[k] ?? null } },
          },
        },
      ],
    }).compileComponents();

    portalService = TestBed.inject(PatientPortalService) as jasmine.SpyObj<PatientPortalService>;
    fixture = TestBed.createComponent(MyAppointmentsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('should show empty state when no appointments', () => {
    expect(component.appointments().length).toBe(0);
    expect(component.loading()).toBe(false);
  });

  it('should toggle expand', () => {
    component.toggleExpand('a1');
    expect(component.expandedId()).toBe('a1');
    component.toggleExpand('a1');
    expect(component.expandedId()).toBeNull();
  });

  // ── Booking form tests ────────────────────────────────────────

  describe('openBookingForm', () => {
    it('should set showBookingForm true and load hospitals', () => {
      portalService.getSchedulingHospitals.and.returnValue(
        of([{ id: 'h1', name: 'Hospital A', address: '123 St' }]),
      );
      component.openBookingForm();
      expect(component.showBookingForm()).toBeTrue();
      expect(portalService.getSchedulingHospitals).toHaveBeenCalled();
      expect(component.hospitals().length).toBe(1);
    });
  });

  // QA D1146 (regression of the D1124 fix, round 21): the opener was wrapped in
  // `@if (!showBookingForm())`, so it was destroyed while the dialog was open
  // and focus fell to BODY on every close. Driven at DOM level, the way the
  // patient meets it: keyboard open, Escape, the close button.
  describe('QA D1146: the booking dialog gives focus back to its opener', () => {
    function attach(): HTMLElement {
      document.body.appendChild(fixture.nativeElement);
      fixture.detectChanges();
      return (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
        '[data-testid="booking-open"]',
      )!;
    }

    function openByKeyboard(opener: HTMLElement): HTMLElement {
      opener.focus();
      opener.click();
      fixture.detectChanges();
      tick();
      const dialog = document.activeElement?.closest<HTMLElement>('[role="dialog"]') ?? null;
      expect(dialog).withContext('focus moved into the booking dialog').not.toBeNull();
      expect(dialog!.getAttribute('aria-modal')).toBe('true');
      return dialog!;
    }

    afterEach(() => (fixture.nativeElement as HTMLElement).remove());

    it('Escape closes it and focus is back on "Planifier un rendez-vous"', fakeAsync(() => {
      const opener = attach();
      const dialog = openByKeyboard(opener);
      expect(opener.isConnected).withContext('the opener stays on the page').toBeTrue();
      (document.activeElement as HTMLElement).dispatchEvent(
        new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }),
      );
      fixture.detectChanges();
      expect(dialog.isConnected).withContext('Escape closed the dialog').toBeFalse();
      expect(document.activeElement).withContext('focus back on the opener').toBe(opener);
    }));

    it('the close button closes it and focus is back on the opener', fakeAsync(() => {
      const opener = attach();
      const dialog = openByKeyboard(opener);
      dialog.querySelector<HTMLElement>('.booking-close')!.click();
      fixture.detectChanges();
      expect(dialog.isConnected).toBeFalse();
      expect(document.activeElement).toBe(opener);
    }));

    it('QA D1124 still holds: a second open does not wipe the form being filled', fakeAsync(() => {
      const opener = attach();
      openByKeyboard(opener);
      component.selectedHospitalId = 'h1';
      component.openBookingForm();
      expect(component.selectedHospitalId).toBe('h1');
      expect(portalService.getSchedulingHospitals).toHaveBeenCalledTimes(1);
    }));
  });

  describe('date draft guard (#1667 review)', () => {
    it('Cancel and close still close the booking form while the date shows an impossible day', async () => {
      component.openBookingForm();
      fixture.detectChanges();
      await fixture.whenStable();
      const host = fixture.nativeElement as HTMLElement;
      const date = host.querySelector('#apptDate') as HTMLInputElement;
      date.value = '31/02/2027';
      date.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      const cancel = host.querySelector('.booking-cancel-btn') as HTMLButtonElement;
      cancel.click();
      expect(component.showBookingForm()).toBeFalse();

      component.openBookingForm();
      fixture.detectChanges();
      await fixture.whenStable();
      const again = host.querySelector('#apptDate') as HTMLInputElement;
      again.value = '31/02/2027';
      again.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      (host.querySelector('.booking-close') as HTMLButtonElement).click();
      expect(component.showBookingForm()).toBeFalse();
    });
  });

  describe('closeBookingForm', () => {
    it('should reset and hide booking form', () => {
      component.openBookingForm();
      component.selectedHospitalId = 'h1';
      component.closeBookingForm();
      expect(component.showBookingForm()).toBeFalse();
      expect(component.selectedHospitalId).toBe('');
    });
  });

  describe('onHospitalChange', () => {
    it('should load departments when hospital is selected', () => {
      portalService.getSchedulingDepartments.and.returnValue(
        of([{ id: 'd1', name: 'Cardiology' }]),
      );
      component.selectedHospitalId = 'h1';
      component.onHospitalChange();
      expect(portalService.getSchedulingDepartments).toHaveBeenCalledWith('h1');
      expect(component.departments().length).toBe(1);
    });

    it('should clear departments and providers when hospital cleared', () => {
      component.selectedHospitalId = '';
      component.onHospitalChange();
      expect(component.departments().length).toBe(0);
      expect(component.providers().length).toBe(0);
    });
  });

  describe('onDepartmentChange', () => {
    it('should load providers when department is selected', () => {
      portalService.getSchedulingProviders.and.returnValue(of([{ id: 's1', name: 'Dr. Smith' }]));
      component.selectedHospitalId = 'h1';
      component.selectedDepartmentId = 'd1';
      component.onDepartmentChange();
      expect(portalService.getSchedulingProviders).toHaveBeenCalledWith('h1', 'd1');
      expect(component.providers().length).toBe(1);
    });

    it('translates the role beside each provider in the picker', () => {
      // The option read `Dr Kabore — DOCTOR`: the role came straight off the
      // wire into a string concatenation, which no pipe could reach.
      const translate = TestBed.inject(TranslateService);
      translate.setFallbackLang('fr');
      translate.use('fr');
      translate.setTranslation('fr', { PORTAL: { ENUM: { ROLE: { DOCTOR: 'Médecin' } } } }, true);
      portalService.getSchedulingProviders.and.returnValue(
        of([
          { id: 's1', name: 'Dr Kaboré', role: 'DOCTOR' },
          { id: 's2', name: 'Awa Sawadogo' },
        ]),
      );
      component.openBookingForm();
      component.selectedHospitalId = 'h1';
      component.selectedDepartmentId = 'd1';
      component.onDepartmentChange();
      fixture.detectChanges();

      const options = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll('#provider option'),
      ).map((o) => (o.textContent ?? '').replaceAll(/\s+/g, ' ').trim());
      expect(options).toContain('Dr Kaboré — Médecin');
      // No role on the assignment means no dash and no empty label.
      expect(options).toContain('Awa Sawadogo');
      expect(options.join(' ')).not.toContain('DOCTOR');
    });
  });

  describe('QA D1093: the time is a published, free slot, never typed', () => {
    const slot = (start: string, end: string, staffId = 's1') => ({
      slotId: `slot-${start}-${staffId}`,
      staffId,
      staffName: 'Dr Ouédraogo',
      date: '2026-11-12',
      startTime: start,
      endTime: end,
    });

    it('offers no free time input, only the slots the server published for the day', () => {
      portalService.getOpenSlots.and.returnValue(
        of([slot('10:00:00', '10:20:00'), slot('10:20:00', '10:40:00')]),
      );
      component.openBookingForm();
      component.selectedHospitalId = 'h1';
      component.selectedDepartmentId = 'd1';
      component.selectedDate = '2026-11-12';
      component.loadSlots();
      fixture.detectChanges();

      const el = fixture.nativeElement as HTMLElement;
      expect(el.querySelector('input[type="time"]')).toBeNull();
      const options = Array.from(el.querySelectorAll<HTMLOptionElement>('#apptTime option')).filter(
        (o) => o.value,
      );
      expect(options.map((o) => o.value)).toEqual(['10:00:00', '10:20:00']);
      expect(options[0].textContent).toContain('10:00');
      expect(options[0].textContent).toContain('10:20');
      expect(portalService.getOpenSlots).toHaveBeenCalledWith('h1', 'd1', '2026-11-12', undefined);
    });

    it('with any clinician, one time is offered once; a chosen clinician narrows the search', () => {
      portalService.getOpenSlots.and.returnValue(
        of([slot('10:00:00', '10:20:00', 's1'), slot('10:00:00', '10:20:00', 's2')]),
      );
      component.selectedHospitalId = 'h1';
      component.selectedDepartmentId = 'd1';
      component.selectedDate = '2026-11-12';
      component.loadSlots();
      expect(component.openSlots().length).toBe(1);

      component.selectedProviderId = 's2';
      component.loadSlots();
      expect(portalService.getOpenSlots).toHaveBeenCalledWith('h1', 'd1', '2026-11-12', 's2');
    });

    it('a day with no session says so', () => {
      component.openBookingForm();
      component.selectedHospitalId = 'h1';
      component.selectedDepartmentId = 'd1';
      component.selectedDate = '2026-11-14';
      component.loadSlots();
      fixture.detectChanges();
      expect(
        (fixture.nativeElement as HTMLElement).querySelector('[data-testid="booking-no-slots"]'),
      ).not.toBeNull();
    });

    it('changing the date, the department or the clinician drops the time chosen before', () => {
      component.selectedHospitalId = 'h1';
      component.selectedDepartmentId = 'd1';
      component.selectedDate = '2026-11-12';
      component.selectedTime = '10:00:00';
      component.loadSlots();
      expect(component.selectedTime).toBe('');
    });
  });

  describe('submitBooking', () => {
    it('X2: suppresses double submit and post-success submit; retries keep the key', () => {
      component.selectedHospitalId = 'h1';
      component.selectedDepartmentId = 'd1';
      component.selectedDate = '2026-12-01';
      component.selectedTime = '09:00';
      const pending = new Subject<PortalAppointment>();
      portalService.bookAppointment.and.returnValue(pending);
      component.submitBooking();
      component.submitBooking();
      expect(portalService.bookAppointment).toHaveBeenCalledTimes(1);
      const key = portalService.bookAppointment.calls.first().args[0].bookingRequestId;
      expect(key).toMatch(/^[a-f0-9-]{36}$/);
      pending.error({ status: 503 });
      portalService.bookAppointment.and.returnValue(of({} as PortalAppointment));
      component.submitBooking();
      expect(portalService.bookAppointment.calls.mostRecent().args[0].bookingRequestId).toBe(key);
      component.submitBooking();
      expect(portalService.bookAppointment).toHaveBeenCalledTimes(2);
    });

    it('should set error when required fields are missing', () => {
      component.submitBooking();
      // No translations are loaded in TranslateTestingModule.forRoot(); instant() returns the key.
      expect(component.bookingError()).toBe('COMMON.MISSING_REQUIRED_FIELDS');
      expect(portalService.bookAppointment).not.toHaveBeenCalled();
    });

    it('QA D1913: the banner names the blank fields, as the reschedule dialog does', () => {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('fr', {
        COMMON: { MISSING_REQUIRED_FIELDS: 'Champs obligatoires manquants : {{fields}}' },
        PORTAL: {
          APPOINTMENTS: {
            DEPARTMENT: 'Service',
            DATE: 'Date',
            TIME: 'Heure',
            BOOKING: { HOSPITAL: 'Hôpital' },
          },
        },
      });
      translate.use('fr');
      component.selectedHospitalId = 'h1';

      component.submitBooking();

      expect(component.bookingError()).toBe('Champs obligatoires manquants : Service, Date, Heure');
    });

    it('should call bookAppointment and set success on valid submit', () => {
      portalService.bookAppointment.and.returnValue(of({} as PortalAppointment));
      component.selectedHospitalId = 'h1';
      component.selectedDepartmentId = 'd1';
      component.selectedDate = '2025-12-01';
      component.selectedTime = '09:00';
      component.appointmentReason = 'Checkup';

      component.submitBooking();
      expect(portalService.bookAppointment).toHaveBeenCalled();
      expect(component.bookingSuccess()).toBeTrue();
      expect(component.bookingLoading()).toBeFalse();
    });

    it('QA D1060: sends no end time and shows the times the server booked', () => {
      portalService.bookAppointment.and.returnValue(
        of({
          id: 'n-1',
          date: '2026-11-13',
          rawStartTime: '08:20',
          rawEndTime: '08:40',
          startTime: '08:20',
          endTime: '08:40',
        } as PortalAppointment),
      );
      component.selectedHospitalId = 'h1';
      component.selectedDepartmentId = 'd1';
      component.selectedDate = '2026-11-13';
      component.selectedTime = '08:20';

      component.submitBooking();

      const dto = portalService.bookAppointment.calls.mostRecent().args[0];
      expect('endTime' in dto).toBeFalse();
      expect(component.bookedAppointment()?.rawEndTime).toBe('08:40');
    });

    it('should set bookingError on failure', () => {
      portalService.bookAppointment.and.returnValue(
        throwError(() => ({ status: 409, error: { message: 'Staff not available' } })),
      );
      component.selectedHospitalId = 'h1';
      component.selectedDepartmentId = 'd1';
      component.selectedDate = '2025-12-01';
      component.selectedTime = '09:00';

      component.submitBooking();
      expect(component.bookingError()).toBe('Staff not available');
      expect(component.bookingLoading()).toBeFalse();
    });
  });

  // ── Emailed deep links (appointment confirmation emails) ──────────
  //
  // AppointmentLinkGuard rewrites /appointments/cancel/{id} and
  // /appointments/reschedule/{id} onto this route as query params. Those
  // two URL shapes had no route at all before 2026-08-25, so every emailed
  // link landed on the wildcard route.

  describe('upcoming vs past (QA D433)', () => {
    const appt = (id: string, date: string, status = 'SCHEDULED'): PortalAppointment =>
      ({ id, date, rawStartTime: '00:00', rawEndTime: '00:30', status }) as PortalAppointment;

    it("lists today's visit as upcoming, yesterday's as past, and a completed one as past only", () => {
      const now = new Date();
      const iso = (d: Date) =>
        `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
      const yesterday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1);
      portalService.getMyAppointments.and.returnValue(
        of([
          { ...appt('today', iso(now)), upcoming: true },
          appt('old', iso(yesterday)),
          appt('done', iso(now), 'COMPLETED'),
          { ...appt('arrived', iso(now), 'CHECKED_IN'), upcoming: false },
        ]),
      );

      component.ngOnInit();

      expect(component.upcoming().map((a) => a.id)).toEqual(['today']);
      // Newest first (QA D642).
      expect(component.past().map((a) => a.id)).toEqual(['done', 'arrived', 'old']);
    });

    it('QA D642: lists upcoming visits soonest first, whatever order the server sent', () => {
      const at = (id: string, date: string, time: string): PortalAppointment =>
        ({
          id,
          date,
          rawStartTime: time,
          rawEndTime: time,
          status: 'SCHEDULED',
        }) as PortalAppointment;
      portalService.getMyAppointments.and.returnValue(
        of([
          at('oct30', '2099-10-30', '09:00'),
          at('oct28-late', '2099-10-28', '14:00'),
          at('oct28', '2099-10-28', '08:30'),
        ]),
      );

      component.ngOnInit();

      expect(component.upcoming().map((a) => a.id)).toEqual(['oct28', 'oct28-late', 'oct30']);
    });
  });

  describe('deep links', () => {
    const linked = (over: Partial<PortalAppointment> = {}): PortalAppointment =>
      ({
        id: 'appt-1',
        date: '2099-01-01',
        rawStartTime: '09:00',
        rawEndTime: '09:30',
        status: 'SCHEDULED',
        ...over,
      }) as PortalAppointment;

    it('opens the cancel modal for the appointment in the link', () => {
      portalService.getMyAppointments.and.returnValue(of([linked()]));
      queryParams = { cancel: 'appt-1' };

      component.ngOnInit();

      expect(component.cancelTarget()?.id).toBe('appt-1');
      expect(component.rescheduleTarget()).toBeNull();
    });

    it('opens the reschedule modal for the appointment in the link', () => {
      portalService.getMyAppointments.and.returnValue(of([linked()]));
      queryParams = { reschedule: 'appt-1' };

      component.ngOnInit();

      expect(component.rescheduleTarget()?.id).toBe('appt-1');
      expect(component.cancelTarget()).toBeNull();
    });

    it('opens nothing when no deep link is present', () => {
      portalService.getMyAppointments.and.returnValue(of([linked()]));

      component.ngOnInit();

      expect(component.cancelTarget()).toBeNull();
      expect(component.rescheduleTarget()).toBeNull();
    });

    it('shows the list rather than an error when the link is stale', () => {
      // An id that no longer resolves is expected, not exceptional: the
      // visit may already have been cancelled or rebooked since the email.
      portalService.getMyAppointments.and.returnValue(of([linked()]));
      queryParams = { cancel: 'long-gone' };

      component.ngOnInit();

      expect(component.cancelTarget()).toBeNull();
      expect(component.appointments().length).toBe(1);
    });

    it('opens the link once: the new-day refresh does not reopen a dismissed dialog (Rex on #1686)', () => {
      portalService.getMyAppointments.and.returnValue(of([linked()]));
      portalService.readMyAppointments.and.returnValue(of([linked()]));
      queryParams = { cancel: 'appt-1' };

      component.ngOnInit();
      expect(component.cancelTarget()?.id).toBe('appt-1');
      component.closeCancel();
      (component as any).loadAppointments(true);

      expect(portalService.readMyAppointments).toHaveBeenCalled();
      expect(component.cancelTarget()).toBeNull();
    });

    it('a failed refresh while the first list is pending does not discard it (Rex on #1686)', () => {
      const first = new Subject<PortalAppointment[]>();
      portalService.getMyAppointments.and.returnValue(first);
      portalService.readMyAppointments.and.returnValue(throwError(() => new Error('offline')));
      queryParams = { cancel: 'appt-1' };

      component.ngOnInit();
      (component as any).loadAppointments(true);
      first.next([linked()]);
      first.complete();

      expect(component.appointments().map((a) => a.id)).toEqual(['appt-1']);
      expect(component.loading()).toBeFalse();
      expect(component.cancelTarget()?.id).toBe('appt-1');
    });

    it('will not open a modal for an appointment that cannot be modified', () => {
      // Otherwise an old email offers to cancel a visit the patient already
      // attended, and the backend refuses it on submit.
      portalService.getMyAppointments.and.returnValue(of([linked({ status: 'COMPLETED' })]));
      queryParams = { cancel: 'appt-1' };

      component.ngOnInit();

      expect(component.cancelTarget()).toBeNull();
    });
  });
});

/* ── P1 #9: cancel + reschedule ── */

describe('MyAppointmentsComponent — cancel and reschedule', () => {
  let fixture: ComponentFixture<MyAppointmentsComponent>;
  let component: MyAppointmentsComponent;
  let portal: jasmine.SpyObj<PatientPortalService>;

  // Today is pinned. `appt()` below is a visit on 15 January 2027 that these
  // tests take for an upcoming one, and the reschedule tests type March 2027
  // dates: on the real calendar they would have failed from 16 January 2027.
  beforeEach(() => {
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date(2027, 0, 4, 10, 0));
  });
  afterEach(() => jasmine.clock().uninstall());

  function appt(overrides: Partial<PortalAppointment>): PortalAppointment {
    return {
      id: 'a-1',
      date: '2027-01-15',
      startTime: '9:00 AM',
      endTime: '9:30 AM',
      rawStartTime: '09:00',
      rawEndTime: '09:30',
      providerName: 'Dr. Traore',
      department: 'Cardiology',
      reason: 'Follow-up',
      status: 'SCHEDULED',
      location: 'CHU Bogodogo',
      preCheckedIn: false,
      ...overrides,
    };
  }

  beforeEach(async () => {
    portal = jasmine.createSpyObj<PatientPortalService>('PatientPortalService', [
      'getMyAppointments',
      'readMyAppointments',
      'cancelAppointment',
      'rescheduleAppointment',
      'getSchedulingHospitals',
      'getSchedulingDepartments',
      'getSchedulingProviders',
      'bookAppointment',
      'getOpenSlots',
      'getRescheduleSlots',
    ]);
    portal.getMyAppointments.and.returnValue(of([]));
    portal.getOpenSlots.and.returnValue(of([]));
    portal.getRescheduleSlots.and.returnValue(of([]));

    await TestBed.configureTestingModule({
      imports: [MyAppointmentsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PatientPortalService, useValue: portal },
        // No deep link in this block — the component reads the snapshot on
        // init, so it needs a route even when there is nothing on it.
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: { get: () => null } } },
        },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(MyAppointmentsComponent);
    component = fixture.componentInstance;
  });

  it('QA D542: a cancelled future appointment is listed as cancelled, not past', () => {
    portal.getMyAppointments.and.returnValue(
      of([appt({ id: 'up-1', status: 'SCHEDULED' }), appt({ id: 'gone-1', status: 'CANCELLED' })]),
    );
    fixture.detectChanges();

    expect(component.upcoming().map((a) => a.id)).toEqual(['up-1']);
    expect(component.cancelled().map((a) => a.id)).toEqual(['gone-1']);
    expect(component.past()).toEqual([]);
    expect(component.closedGroups().map((g) => g.titleKey)).toEqual([
      'PORTAL.APPOINTMENTS.CANCELLED_SECTION',
    ]);
  });

  it("review of #1686: at the hospital's midnight, yesterday's cancelled visit moves to past", () => {
    // The clock is already installed (see the top of this block); only the day changes.
    displayTimeZone.set('UTC');
    try {
      jasmine.clock().mockDate(new Date('2026-12-16T23:58:00Z'));
      portal.getMyAppointments.and.returnValue(
        of([
          appt({ id: 'gone-1', date: '2026-12-16', status: 'CANCELLED' }),
          appt({
            id: 'booked',
            date: '2026-12-16',
            rawStartTime: '23:59',
            status: 'SCHEDULED',
            upcoming: true,
          }),
        ]),
      );
      fixture.detectChanges();
      expect(component.cancelled().map((a) => a.id)).toEqual(['gone-1']);

      expect(component.upcoming().map((a) => a.id)).toEqual(['booked']);
      // Dec 17 at the hospital: no zone change, only the clock moved. The server's flags are a day
      // old: the page asks again and takes the server's answer, which judges each booking on its own
      // hospital's clock (Rex on #1686): 'ny' is at a hospital still on Dec 16 and stays upcoming.
      portal.readMyAppointments.and.returnValue(
        of([
          appt({ id: 'gone-1', date: '2026-12-16', status: 'CANCELLED' }),
          appt({ id: 'booked', date: '2026-12-16', rawStartTime: '23:59', upcoming: false }),
          appt({ id: 'ny', date: '2026-12-16', rawStartTime: '20:00', upcoming: true }),
        ]),
      );
      jasmine.clock().mockDate(new Date('2026-12-17T00:01:00Z'));
      expect(TestBed.inject(HospitalDayService).refresh()).toBeTrue();
      TestBed.tick();
      fixture.detectChanges();
      expect(portal.getMyAppointments).toHaveBeenCalledTimes(1);
      expect(portal.readMyAppointments).toHaveBeenCalledTimes(1);
      expect(component.loading()).toBeFalse();
      expect(component.cancelled()).toEqual([]);
      expect(component.upcoming().map((a) => a.id)).toEqual(['ny']);
      expect(
        component
          .past()
          .map((a) => a.id)
          .sort(),
      ).toEqual(['booked', 'gone-1']);
    } finally {
      displayTimeZone.set(DEFAULT_HOSPITAL_TIME_ZONE);
      jasmine.clock().uninstall();
    }
  });

  it('a failed new-day refresh keeps the bookings on screen (Rex on #1686)', () => {
    portal.getMyAppointments.and.returnValue(of([appt({ id: 'kept' })]));
    portal.readMyAppointments.and.returnValue(throwError(() => new Error('offline')));
    fixture.detectChanges();

    (component as any).loadAppointments(true);

    expect(portal.readMyAppointments).toHaveBeenCalledTimes(1);
    expect(component.appointments().map((a) => a.id)).toEqual(['kept']);
    expect(component.loading()).toBeFalse();
  });

  it('a new-day refresh that lands first shows its list at once, not behind the spinner (Rex on #1686)', () => {
    portal.getMyAppointments.and.returnValue(of([appt({ id: 'a-1' })]));
    fixture.detectChanges();

    const slow = new Subject<PortalAppointment[]>();
    portal.getMyAppointments.and.returnValue(slow);
    (component as any).loadAppointments();
    expect(component.loading()).toBeTrue();
    portal.readMyAppointments.and.returnValue(of([appt({ id: 'a-1' }), appt({ id: 'a-2' })]));
    (component as any).loadAppointments(true);

    expect(component.loading()).toBeFalse();
    expect(component.appointments().map((a) => a.id)).toEqual(['a-1', 'a-2']);
    slow.next([appt({ id: 'a-1' })]);
    slow.complete();
    expect(component.appointments().map((a) => a.id)).toEqual(['a-1', 'a-2']);
  });

  it('a slow new-day refresh does not overwrite a newer list (Rex on #1686)', () => {
    const slow = new Subject<PortalAppointment[]>();
    portal.getMyAppointments.and.returnValue(of([appt({ id: 'a-1' })]));
    portal.readMyAppointments.and.returnValue(slow);
    fixture.detectChanges();

    (component as any).loadAppointments(true);
    // Meanwhile the patient cancels: the list read after it is the newer one.
    portal.getMyAppointments.and.returnValue(of([appt({ id: 'a-1', status: 'CANCELLED' })]));
    (component as any).loadAppointments();
    slow.next([appt({ id: 'a-1', status: 'SCHEDULED' })]);
    slow.complete();

    expect(component.appointments().map((a) => a.status)).toEqual(['CANCELLED']);
  });

  describe('pre-check-in window (QA D940)', () => {
    const inDays = (n: number) => {
      const now = new Date();
      const d = new Date(now.getFullYear(), now.getMonth(), now.getDate() + n);
      const mm = String(d.getMonth() + 1).padStart(2, '0');
      const dd = String(d.getDate()).padStart(2, '0');
      return `${d.getFullYear()}-${mm}-${dd}`;
    };

    it('is open from 7 days before the appointment to the day itself', () => {
      expect(component.preCheckInOpen(appt({ date: inDays(0) }))).toBeTrue();
      expect(component.preCheckInOpen(appt({ date: inDays(7) }))).toBeTrue();
      expect(component.preCheckInOpen(appt({ date: inDays(10) }))).toBeFalse();
      expect(component.preCheckInOpen(appt({ date: inDays(-1) }))).toBeFalse();
    });

    it('says when it opens instead of offering the button 10 days ahead', () => {
      portal.getMyAppointments.and.returnValue(of([appt({ id: 'far', date: inDays(10) })]));
      fixture.detectChanges();
      component.toggleExpand('far');
      fixture.detectChanges();
      const card: HTMLElement = fixture.nativeElement;
      expect(card.querySelector('[data-testid="precheckin-open"]')).toBeNull();
      expect(card.querySelector('[data-testid="precheckin-later"]')).not.toBeNull();
      const opensOn = component.preCheckInOpensOn(appt({ date: inDays(10) }))!;
      const expected = new Date();
      expected.setHours(0, 0, 0, 0);
      expected.setDate(expected.getDate() + 3);
      expect(opensOn.getTime()).toBe(expected.getTime());
      expect(component.preCheckInOpensOn(appt({ date: inDays(5) }))).toBeNull();
    });
  });

  it('offers cancel/reschedule only on actionable statuses', () => {
    expect(component.canModify(appt({ status: 'SCHEDULED' }))).toBeTrue();
    expect(component.canModify(appt({ status: 'CONFIRMED' }))).toBeTrue();
    expect(component.canModify(appt({ status: 'PENDING' }))).toBeTrue();
    expect(component.canModify(appt({ status: 'RESCHEDULED' }))).toBeTrue();
    expect(component.canModify(appt({ status: 'COMPLETED' }))).toBeFalse();
    expect(component.canModify(appt({ status: 'CANCELLED' }))).toBeFalse();
    expect(component.canModify(appt({ status: 'IN_PROGRESS' }))).toBeFalse();
  });

  it('submitCancel sends the id + reason and reloads on success', () => {
    fixture.detectChanges();
    portal.cancelAppointment.and.returnValue(of({}));
    portal.getMyAppointments.calls.reset();
    portal.getMyAppointments.and.returnValue(of([]));

    component.openCancel(appt({ id: 'a-9' }));
    component.cancelReason = 'Travel conflict';
    component.submitCancel();

    expect(portal.cancelAppointment).toHaveBeenCalledWith({
      appointmentId: 'a-9',
      reason: 'Travel conflict',
    });
    expect(component.cancelTarget()).toBeNull();
    expect(portal.getMyAppointments).toHaveBeenCalled();
  });

  it('submitCancel keeps the modal open and shows the error on failure', () => {
    fixture.detectChanges();
    portal.cancelAppointment.and.returnValue(
      throwError(() => ({ status: 409, error: { message: 'Appointment is already cancelled' } })),
    );

    component.openCancel(appt({ id: 'a-9' }));
    component.submitCancel();

    expect(component.cancelTarget()).not.toBeNull();
    expect(component.cancelError()).toBe('Appointment is already cancelled');
  });

  it('QA D718: the reschedule dialog fits a 375px phone without horizontal scroll', () => {
    component.openReschedule(appt({ rawStartTime: '09:30', rawEndTime: '10:30' }));
    fixture.detectChanges();
    const card = (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
      '[data-testid="reschedule-overlay"] .booking-form-card',
    )!;
    // 375px viewport minus the 16px gutters: the width the round-10 phone gave it.
    card.style.width = '343px';
    card.style.maxWidth = '343px';
    // CI's Linux fonts render wider than a dev laptop's; widen every glyph so the
    // check does not depend on which font the headless browser picked.
    card.style.letterSpacing = '2px';
    expect(card.scrollWidth).toBeLessThanOrEqual(card.clientWidth);
    const right = card.getBoundingClientRect().right;
    // QA D1060: the end-time field is gone; the slot rules set the length.
    for (const id of ['reschedDate', 'reschedStart', 'reschedReason']) {
      const field = card.querySelector<HTMLElement>(`#${id}`)!;
      expect(field.getBoundingClientRect().right)
        .withContext(id)
        .toBeLessThanOrEqual(right + 0.5);
    }
  });

  it('openReschedule prefills the date and leaves the slot to be chosen (QA D1227)', () => {
    component.openReschedule(
      appt({ date: '2027-02-01', rawStartTime: '10:00', rawEndTime: '10:30' }),
    );
    expect(component.rescheduleDate).toBe('2027-02-01');
    // QA D1227: the visit's own time is not among the free slots; preset, it
    // hid behind the placeholder and an empty submit sent it.
    expect(component.rescheduleStartTime).toBe('');
  });

  it('a day with no free slot keeps the per-day message and says to contact the hospital if no date works', () => {
    portal.getRescheduleSlots.and.returnValue(of([]));
    component.openReschedule(appt({ date: '2027-02-01' }));
    fixture.detectChanges();

    const notice = (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
      '[data-testid="reschedule-no-slots"]',
    )!;
    expect(notice.getAttribute('role')).toBe('status');
    expect(notice.textContent).toContain('PORTAL.APPOINTMENTS.NO_SLOTS');
    expect(notice.textContent).toContain('PORTAL.APPOINTMENTS.NO_SLOTS_CONTACT');
  });

  it('the reschedule dialog says nothing about missing slots while the day has one', () => {
    portal.getRescheduleSlots.and.returnValue(
      of([
        {
          slotId: 'x1',
          staffId: 's1',
          date: '2027-02-01',
          startTime: '11:00:00',
          endTime: '11:30:00',
        },
      ]),
    );
    component.openReschedule(appt({ date: '2027-02-01' }));
    fixture.detectChanges();

    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="reschedule-no-slots"]'),
    ).toBeNull();
  });

  it('QA D1227: an empty slot is refused on the field and sends nothing', () => {
    portal.getRescheduleSlots.and.returnValue(
      of([
        {
          slotId: 'x1',
          staffId: 's1',
          date: '2027-02-01',
          startTime: '14:00:00',
          endTime: '14:20:00',
        },
      ]),
    );
    component.openReschedule(appt({ id: 'a-3', date: '2027-02-01', rawStartTime: '08:40' }));
    fixture.detectChanges();
    const select = (fixture.nativeElement as HTMLElement).querySelector<HTMLSelectElement>(
      '#reschedStart',
    )!;
    expect(select.value).toBe('');

    component.submitReschedule();

    expect(portal.rescheduleAppointment).not.toHaveBeenCalled();
    expect(component.rescheduleError()).toBeTruthy();
  });

  it('QA D1227: a chosen slot that the new day does not offer is dropped', () => {
    portal.getRescheduleSlots.and.returnValue(
      of([
        {
          slotId: 'x2',
          staffId: 's1',
          date: '2027-02-03',
          startTime: '15:00:00',
          endTime: '15:20:00',
        },
      ]),
    );
    component.openReschedule(appt({ id: 'a-4', date: '2027-02-01' }));
    component.rescheduleStartTime = '14:00:00';
    component.loadRescheduleSlots();
    expect(component.rescheduleStartTime).toBe('');
  });

  it('QA D1060: the reschedule dialog asks no end time and says the slot length sets it', () => {
    component.openReschedule(appt({ rawStartTime: '09:30', rawEndTime: '10:30' }));
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('#reschedEnd')).toBeNull();
    expect(el.querySelector('[data-testid="reschedule-duration-note"]')).not.toBeNull();
  });

  it("QA D1093: the reschedule dialog offers the published, free slots of the visit's clinician", () => {
    portal.getRescheduleSlots.and.returnValue(
      of([
        {
          slotId: 'x1',
          staffId: 's1',
          date: '2027-02-02',
          startTime: '14:00:00',
          endTime: '14:20:00',
        },
      ]),
    );
    component.openReschedule(appt({ id: 'a-9', date: '2027-02-01' }));
    expect(portal.getRescheduleSlots).toHaveBeenCalledWith('a-9', '2027-02-01');
    component.rescheduleDate = '2027-02-02';
    component.onRescheduleDateChange();
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(portal.getRescheduleSlots).toHaveBeenCalledWith('a-9', '2027-02-02');
    expect(el.querySelector('#reschedStart')?.tagName).toBe('SELECT');
    expect(
      Array.from(el.querySelectorAll<HTMLOptionElement>('#reschedStart option'))
        .map((o) => o.value)
        .filter(Boolean),
    ).toEqual(['14:00:00']);
    expect(component.rescheduleStartTime).toBe('');
  });

  it('submitReschedule rejects a past date', () => {
    component.openReschedule(appt({}));
    component.rescheduleDate = '2020-01-01';
    component.rescheduleStartTime = '09:00';
    component.submitReschedule();

    expect(portal.rescheduleAppointment).not.toHaveBeenCalled();
    expect(component.rescheduleError()).toBeTruthy();
  });

  it('submitReschedule sends the date and start (no end: QA D1060) and reloads on success', () => {
    fixture.detectChanges();
    portal.rescheduleAppointment.and.returnValue(of({}));
    portal.getMyAppointments.calls.reset();
    portal.getMyAppointments.and.returnValue(of([]));

    component.openReschedule(appt({ id: 'a-7' }));
    component.rescheduleDate = '2027-03-10';
    component.rescheduleStartTime = '14:00';
    component.rescheduleReason = 'Afternoon works better';
    component.submitReschedule();

    expect(portal.rescheduleAppointment).toHaveBeenCalledWith({
      appointmentId: 'a-7',
      newDate: '2027-03-10',
      newStartTime: '14:00',
      reason: 'Afternoon works better',
    });
    expect(component.rescheduleTarget()).toBeNull();
    expect(portal.getMyAppointments).toHaveBeenCalled();
  });

  it('renders cancel and reschedule buttons in an expanded upcoming card', () => {
    portal.getMyAppointments.and.returnValue(of([appt({ id: 'up-2', status: 'CONFIRMED' })]));
    fixture.detectChanges();
    component.toggleExpand('up-2');
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="appt-cancel"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="appt-reschedule"]')).not.toBeNull();
  });
});
