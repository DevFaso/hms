import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, convertToParamMap, provideRouter, Router } from '@angular/router';
import { of, Subject, throwError } from 'rxjs';

import { AppointmentFormComponent } from './appointment-form';
import { AppointmentResponse, AppointmentService } from '../services/appointment.service';
import { PatientResponse, PatientService } from '../services/patient.service';
import { StaffService } from '../services/staff.service';
import { HospitalResponse, HospitalService } from '../services/hospital.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { localDateString } from '../shared/date-utils';
import { crossMidnight } from '../testing/local-day-clock';
import { enterTime } from '../testing/date-time-entry';
import {
  EXPECTED_PICKER_SUBLINES,
  renderPickerSublines,
} from '../testing/patient-subline.fixtures';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA D810: the prenatal calendar's "Book" action opens the appointment form
 * prefilled. Without query parameters the form opens blank, as before.
 */
describe('AppointmentFormComponent — prefill from the prenatal calendar', () => {
  let patients: jasmine.SpyObj<PatientService>;
  let fixture: ComponentFixture<AppointmentFormComponent>;

  function create(
    params: Record<string, string>,
    scope: { permitted: string[]; active: string | null; superAdmin: boolean } = {
      permitted: ['h-1'],
      active: 'h-1',
      superAdmin: false,
    },
  ): AppointmentFormComponent {
    patients = jasmine.createSpyObj<PatientService>('PatientService', ['list', 'getById']);
    patients.list.and.returnValue(of([]));
    patients.getById.and.returnValue(
      of({ id: '11111111-2222-3333-4444-555555555555', firstName: 'Awa' } as PatientResponse),
    );
    const staff = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staff.list.and.returnValue(of([]));
    const hospitals = jasmine.createSpyObj<HospitalService>('HospitalService', [
      'getMyHospitalAsResponse',
      'list',
    ]);
    hospitals.getMyHospitalAsResponse.and.returnValue(
      of({ id: 'h-1', name: 'A' } as HospitalResponse),
    );
    hospitals.list.and.returnValue(of([]));

    TestBed.configureTestingModule({
      imports: [AppointmentFormComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap(params) } },
        },
        {
          provide: AppointmentService,
          useValue: (() => {
            const service = jasmine.createSpyObj('AppointmentService', [
              'create',
              'bookingTimeCheck',
            ]);
            service.bookingTimeCheck.and.returnValue(of({}));
            return service;
          })(),
        },
        { provide: PatientService, useValue: patients },
        { provide: StaffService, useValue: staff },
        { provide: HospitalService, useValue: hospitals },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        {
          provide: RoleContextService,
          // A midwife scoped to one hospital; the form writes the active
          // hospital back, so this stand-in keeps it writable.
          useValue: {
            permittedHospitalIds: scope.permitted,
            activeHospitalId: scope.active,
            isReceptionist: () => false,
            isSuperAdmin: () => scope.superAdmin,
          },
        },
      ],
    });
    fixture = TestBed.createComponent(AppointmentFormComponent);
    const component = fixture.componentInstance;
    component.ngOnInit();
    return component;
  }

  function inDays(days: number): string {
    const d = new Date();
    d.setDate(d.getDate() + days);
    return localDateString(d);
  }

  it("r101 follow-up: left open past midnight, the day field's floor is the new today once it is touched", () => {
    const component = create({});
    fixture.detectChanges();
    jasmine.clock().install();
    try {
      const date = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>('#date')!;
      expect(date.getAttribute('min')).toBe(localDateString());
      const tomorrow = crossMidnight();
      date.dispatchEvent(new Event('focus'));
      fixture.detectChanges();
      expect(component.today).toBe(tomorrow);
      expect(date.getAttribute('min')).toBe(tomorrow);
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('QA r118 (Y-1): staff with a role at two hospitals book at the one they act at, with no hospital dropdown', () => {
    const component = create({}, { permitted: ['h-1', 'h-2'], active: 'h-2', superAdmin: false });

    expect(component.lockedHospitalId).toBe('h-2');
    expect(component.form.hospitalId).toBe('h-2');
    expect(TestBed.inject(HospitalService).list).not.toHaveBeenCalled();
  });

  it('a super-admin, who belongs to no hospital, still picks one in the form', () => {
    const component = create({}, { permitted: [], active: null, superAdmin: true });

    expect(component.lockedHospitalId).toBeNull();
    expect(TestBed.inject(HospitalService).list).toHaveBeenCalled();
  });

  it('fills the patient, the day, the time and the antenatal reason', () => {
    const day = inDays(20);
    const component = create({
      patientId: '11111111-2222-3333-4444-555555555555',
      date: day,
      time: '09:30',
      reason: 'Consultation prénatale (CPN) — 24 SA',
    });

    expect(patients.getById).toHaveBeenCalledWith('11111111-2222-3333-4444-555555555555');
    expect(component.selectedPatient()?.id).toBe('11111111-2222-3333-4444-555555555555');
    expect(component.form.patientId).toBe('11111111-2222-3333-4444-555555555555');
    expect(component.form.appointmentDate).toBe(day);
    expect(component.form.startTime).toBe('09:30');
    // QA D1060: no end time is computed or sent; the server sets it from the slot rules.
    expect(component.form.endTime).toBeUndefined();
    expect(component.form.reason).toBe('Consultation prénatale (CPN) — 24 SA');
  });

  it('ignores a past day and malformed values', () => {
    const component = create({ patientId: 'not-a-uuid', date: '2020-01-01', time: '9h' });

    expect(patients.getById).not.toHaveBeenCalled();
    expect(component.form.appointmentDate).toBe('');
    expect(component.form.startTime).toBe('');
  });

  // QA D903/D912: the chip and the options led with the email, so a phone-only
  // patient read ' · MRN CHW1444'; both now give this hospital's MRN alone.
  it('names the patient by MRN in the chip and the options (QA D912)', () => {
    const component = create({});
    fixture.detectChanges();
    expect(renderPickerSublines(fixture, component)).toEqual(EXPECTED_PICKER_SUBLINES);
  });

  it('opens blank with no query parameters', () => {
    const component = create({});

    expect(patients.getById).not.toHaveBeenCalled();
    expect(component.form.appointmentDate).toBe('');
    expect(component.form.reason).toBe('');
    expect(component.selectedPatient()).toBeNull();
  });

  it('QA D947: ArrowDown then Enter picks a suggestion from the keyboard', () => {
    const component = create({});
    const awa = { id: 'p-awa', firstName: 'Awa', lastName: 'Traoré' } as PatientResponse;
    const moumouni = {
      id: 'p-mou',
      firstName: 'Moumouni',
      lastName: 'Sawadogo',
    } as PatientResponse;
    component.patientSuggestions.set([awa, moumouni]);
    component.patientDropdownOpen.set(true);

    component.onPatientKeydown(new KeyboardEvent('keydown', { key: 'ArrowDown' }));
    component.onPatientKeydown(new KeyboardEvent('keydown', { key: 'ArrowDown' }));
    expect(component.patientActive()).toBe(1);
    component.onPatientKeydown(new KeyboardEvent('keydown', { key: 'Enter' }));

    expect(component.form.patientId).toBe('p-mou');
    expect(component.patientDropdownOpen()).toBeFalse();
  });

  it('QA D947 review round 11: a new list drops the highlight, so Tab never picks a stranger', fakeAsync(() => {
    const component = create({});
    const awa = { id: 'p-awa', firstName: 'Awa', lastName: 'Traoré' } as PatientResponse;
    const moumouni = {
      id: 'p-mou',
      firstName: 'Moumouni',
      lastName: 'Sawadogo',
    } as PatientResponse;
    const issa = { id: 'p-issa', firstName: 'Issa', lastName: 'Ouédraogo' } as PatientResponse;
    component.patientSuggestions.set([awa, moumouni]);
    component.patientDropdownOpen.set(true);
    component.onPatientKeydown(new KeyboardEvent('keydown', { key: 'ArrowDown' }));
    component.onPatientKeydown(new KeyboardEvent('keydown', { key: 'ArrowDown' }));
    expect(component.patientActive()).toBe(1);

    // She keeps typing: the list is replaced.
    patients.list.and.returnValue(of([issa, awa]));
    component.onPatientQueryChange('Oued');
    tick(250);
    expect(component.patientActive()).toBe(-1);

    component.onPatientKeydown(new KeyboardEvent('keydown', { key: 'Tab' }));
    expect(component.form.patientId).toBeUndefined();
  }));

  it('QA D984: a refused date names the field and its reason, not the generic text', () => {
    const component = create({});
    const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;
    const appointments = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    appointments.create.and.returnValue(
      throwError(() => ({
        status: 400,
        error: {
          error: 'Validation Failed',
          message: 'La demande contient des erreurs de validation',
          fieldErrors: { appointmentDate: 'doit être une date dans le présent ou le futur' },
        },
      })),
    );
    component.form.appointmentDate = '2020-01-01';
    component.form.startTime = '09:00';
    component.form.endTime = '09:30';
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';

    component.submit();

    // The labelled field reason ("{{field}}: {{reason}}"); the test loads no
    // translations, so the key itself comes back.
    const shown = toast.error.calls.mostRecent().args[0] as string;
    expect(shown).toBe('FIELD_LIMITS.FIELD_REASON');
    expect(shown).not.toBe('La demande contient des erreurs de validation');
  });

  it('QA D985 review round 14: picking another patient drops the recall; the same one keeps it', () => {
    const component = create({
      recallId: '11111111-2222-3333-4444-555555555555',
      patientId: '11111111-2222-3333-4444-555555555555',
    });
    expect(component.form.recallId).toBe('11111111-2222-3333-4444-555555555555');
    component.selectPatient({
      id: '11111111-2222-3333-4444-555555555555',
      firstName: 'Awa',
    } as PatientResponse);
    expect(component.form.recallId).toBe('11111111-2222-3333-4444-555555555555');
    component.selectPatient({ id: 'p-other', firstName: 'Issa' } as PatientResponse);
    expect(component.form.recallId).toBeUndefined();
  });

  it('QA r111 P3-12: a taken time is said once, on the time field, never in a toast', () => {
    const component = create({});
    const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;
    const appointments = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    component.form.appointmentDate = '2099-01-01';
    component.form.startTime = '09:00';
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';

    // Already refused under the field, and still taken when asked again: nothing is sent, nothing repeated.
    appointments.bookingTimeCheck.and.returnValue(
      of({ refusal: 'Ce créneau est déjà réservé : 09:00 - 09:30 le 1 janv. 2099.' }),
    );
    component.timeRefusal.set('Ce créneau est déjà réservé : 09:00 - 09:30 le 1 janv. 2099.');
    component.submit();
    expect(appointments.create).not.toHaveBeenCalled();
    expect(toast.error).not.toHaveBeenCalled();
    expect(component.timeRefusal()).toContain('déjà réservé');

    // Taken between the check and the booking: the server marks the time field; no toast, no second copy.
    component.timeRefusal.set(null);
    appointments.create.and.returnValue(
      throwError(() => ({
        status: 400,
        error: {
          error: 'Bad Request',
          message: 'Ce créneau est déjà réservé : 09:00 - 09:30 le 1 janv. 2099.',
          field: 'startTime',
          fieldErrors: {
            startTime: 'Ce créneau est déjà réservé : 09:00 - 09:30 le 1 janv. 2099.',
          },
        },
      })),
    );
    component.submit();
    expect(appointments.create).toHaveBeenCalledTimes(1);
    expect(toast.error).not.toHaveBeenCalled();
    expect(component.timeRefusal()).toBeNull();
    expect(component.saving()).toBeFalse();
  });

  it('review of #1735: a time refused earlier but free when booked is booked', () => {
    const component = create({});
    const appointments = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    component.form.appointmentDate = '2099-01-01';
    component.form.startTime = '09:00';
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';
    component.timeRefusal.set('Ce créneau est déjà réservé : 09:00 - 09:30 le 1 janv. 2099.');
    // The other visit was cancelled since: the check now finds the time free.
    appointments.bookingTimeCheck.and.returnValue(of({}));
    appointments.create.and.returnValue(new Subject<never>());

    component.submit();

    expect(appointments.bookingTimeCheck).toHaveBeenCalled();
    expect(component.timeRefusal()).toBeNull();
    expect(appointments.create).toHaveBeenCalledTimes(1);
  });

  it('review of #1752: a time refused earlier, free now but closed by hand, shows the closure before it is booked', () => {
    const component = create({});
    const appointments = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    component.form.appointmentDate = '2099-01-01';
    component.form.startTime = '09:00';
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';
    component.offSlot.set(true);
    component.timeRefusal.set('Ce créneau est déjà réservé : 09:00 - 09:30 le 1 janv. 2099.');
    // The other visit was cancelled since, but the slot itself was closed by hand.
    const notice = 'Ce créneau a été fermé par l’administration. Motif : « Réunion de service ».';
    appointments.bookingTimeCheck.and.returnValue(of({ closedSlotNotice: notice }));
    appointments.create.and.returnValue(new Subject<never>());

    component.submit();

    expect(component.timeRefusal()).toBeNull();
    // The closure is on screen with the reason field, and nothing is booked without that reason.
    expect(component.closedSlotNotice()).toBe(notice);
    expect(component.needsOverbookReason()).toBeTrue();
    expect(appointments.create).not.toHaveBeenCalled();

    component.form.overbookReason = 'Urgence';
    component.submit();
    expect(appointments.create).toHaveBeenCalledTimes(1);
    expect(appointments.create.calls.mostRecent().args[0].overbookReason).toBe('Urgence');
  });

  function pendingRecheck(): {
    component: AppointmentFormComponent;
    appointments: jasmine.SpyObj<AppointmentService>;
    answer: Subject<object>;
  } {
    const component = create({});
    const appointments = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    component.form.appointmentDate = '2099-01-01';
    component.form.startTime = '09:00';
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';
    component.timeRefusal.set('Ce créneau est déjà réservé : 09:00 - 09:30 le 1 janv. 2099.');
    const answer = new Subject<object>();
    appointments.bookingTimeCheck.and.returnValue(answer);
    appointments.create.and.returnValue(new Subject<never>());
    component.submit();
    expect(appointments.bookingTimeCheck).toHaveBeenCalled();
    return { component, appointments, answer };
  }

  it('review of #1735 (Rex): another patient chosen while the time is asked about is not booked unpressed', () => {
    const { component, appointments, answer } = pendingRecheck();

    component.form.patientId = 'p-2';
    answer.next({});
    answer.complete();

    expect(appointments.create).not.toHaveBeenCalled();
  });

  it('review of #1735 (Rex): a form left while the time is asked about books nothing', () => {
    const { appointments, answer } = pendingRecheck();

    fixture.destroy();
    answer.next({});
    answer.complete();

    expect(appointments.create).not.toHaveBeenCalled();
  });

  it('review of #1735 (Rex): after a lost answer, the same booking is sent again with its request id', () => {
    const component = create({});
    const appointments = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    component.form.appointmentDate = '2099-01-01';
    component.form.startTime = '09:00';
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';
    appointments.create.and.returnValue(throwError(() => ({ status: 0 })));
    component.submit();
    const first = appointments.create.calls.mostRecent().args[0];

    // The desk picks the same slot again: the check now sees the visit the lost booking made.
    component.timeRefusal.set('Ce créneau est déjà réservé : 09:00 - 09:30 le 1 janv. 2099.');
    appointments.create.and.returnValue(new Subject<never>());
    component.submit();

    expect(appointments.bookingTimeCheck).not.toHaveBeenCalled();
    expect(appointments.create).toHaveBeenCalledTimes(2);
    expect(appointments.create.calls.mostRecent().args[0].bookingRequestId).toBe(
      first.bookingRequestId,
    );
  });

  it('review of #1735 (Rex): a changed form, or an answered refusal, is checked again first', () => {
    const component = create({});
    const appointments = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    component.form.appointmentDate = '2099-01-01';
    component.form.startTime = '09:00';
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';
    appointments.create.and.returnValue(throwError(() => ({ status: 0 })));
    component.submit();
    component.form.patientId = 'p-2';
    component.timeRefusal.set('Ce créneau est déjà réservé.');
    appointments.bookingTimeCheck.and.returnValue(new Subject<never>());
    component.submit();
    expect(appointments.bookingTimeCheck).toHaveBeenCalledTimes(1);
    expect(appointments.create).toHaveBeenCalledTimes(1);
  });

  it('QA D985: a refused recall is dropped, so the next submit books without it', () => {
    const component = create({ recallId: '11111111-2222-3333-4444-555555555555' });
    expect(component.form.recallId).toBe('11111111-2222-3333-4444-555555555555');
    const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;
    const appointments = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    appointments.create.and.returnValue(
      throwError(() => ({
        status: 400,
        error: {
          error: 'Bad Request',
          message:
            'Ce rappel n’est plus ouvert. Validez de nouveau pour prendre le rendez-vous sans lui.',
          field: 'recallId',
          fieldErrors: { recallId: 'Ce rappel n’est plus ouvert.' },
        },
      })),
    );
    component.form.appointmentDate = '2099-01-01';
    component.form.startTime = '09:00';
    component.form.endTime = '09:30';
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';

    component.submit();

    expect(component.form.recallId).toBeUndefined();
    expect(toast.error.calls.mostRecent().args[0]).toContain('Ce rappel n’est plus ouvert');

    // Any other refusal keeps the recall the desk booked from.
    component.form.recallId = '11111111-2222-3333-4444-555555555555';
    appointments.create.and.returnValue(
      throwError(() => ({ status: 400, error: { error: 'Bad Request', message: 'slot taken' } })),
    );
    component.submit();
    expect(component.form.recallId).toBe('11111111-2222-3333-4444-555555555555');
  });

  it('QA R101-06: the start time typed in the 24-hour field goes out exactly as the native time input sent it', async () => {
    const component = create({ date: inDays(5) });
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    service.create.and.returnValue(of({}) as never);
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';
    // A digit-only keypad: 1930 reads 19:30.
    await enterTime(fixture, 'start', '1930');
    expect(component.form.startTime).toBe('19:30');
    component.submit();
    const viaField = { ...service.create.calls.mostRecent().args[0], bookingRequestId: '' };
    // The same booking with the model set as the native input set it: the same bytes.
    component.form.startTime = '19:30';
    component.submit();
    const viaModel = { ...service.create.calls.mostRecent().args[0], bookingRequestId: '' };
    expect(viaField.startTime).toBe('19:30');
    expect(viaField).toEqual(viaModel);
  });

  it('X2: double submit sends once and a retry retains the request identity', () => {
    const component = create({ date: inDays(5), time: '08:20' });
    const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    const pending = new Subject<never>();
    service.create.and.returnValue(pending);
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';
    component.submit();
    component.submit();
    expect(service.create).toHaveBeenCalledTimes(1);
    const key = service.create.calls.first().args[0].bookingRequestId;
    expect(key).toMatch(/^[a-f0-9-]{36}$/);
    pending.error({ status: 503 });
    service.create.and.returnValue(throwError(() => ({ status: 503 })));
    component.submit();
    expect(service.create).toHaveBeenCalledTimes(2);
    expect(service.create.calls.mostRecent().args[0].bookingRequestId).toBe(key);
  });

  it('X2: an older browser without randomUUID can construct and submit the form', () => {
    const descriptor = Object.getOwnPropertyDescriptor(crypto, 'randomUUID');
    Object.defineProperty(crypto, 'randomUUID', { configurable: true, value: undefined });
    try {
      const component = create({ date: inDays(5), time: '08:20' });
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      service.create.and.returnValue(throwError(() => ({ status: 503 })));
      component.form.patientId = 'p-1';
      component.form.staffId = 's-1';
      component.submit();
      expect(service.create.calls.first().args[0].bookingRequestId).toMatch(
        /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/,
      );
    } finally {
      if (descriptor) Object.defineProperty(crypto, 'randomUUID', descriptor);
      else Reflect.deleteProperty(crypto, 'randomUUID');
    }
  });

  it('X2: a completed form cannot submit again if navigation is cancelled', () => {
    const component = create({ date: inDays(5), time: '08:20' });
    const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    spyOn(TestBed.inject(Router), 'navigate').and.resolveTo(false);
    service.create.and.returnValue(of({ id: 'booked' } as AppointmentResponse));
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';
    component.submit();
    component.form.startTime = '09:20';
    component.submit();
    expect(service.create).toHaveBeenCalledTimes(1);
  });

  it('X2: a hidden booking identity refusal still shows the server-translated reason', () => {
    const component = create({ date: inDays(5), time: '08:20' });
    const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    const message = 'La demande de rendez-vous a chang\u00e9.';
    service.create.and.returnValue(
      throwError(() => ({
        status: 400,
        error: { error: 'Bad Request', field: 'bookingRequestId', message },
      })),
    );
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';
    component.submit();
    const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;
    expect(toast.error).toHaveBeenCalledWith(message);
    expect(component.saving()).toBeFalse();
  });

  it('QA D1060: the calendar duration is not turned into an end time, and none is sent', () => {
    const component = create({ date: inDays(5), time: '08:20', duration: '240' });
    const appointments = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
    // A refusal keeps the test on the page (no navigation); the payload is what matters.
    appointments.create.and.returnValue(throwError(() => ({ status: 409, error: {} })));
    component.form.patientId = 'p-1';
    component.form.staffId = 's-1';

    component.submit();

    const payload = appointments.create.calls.mostRecent().args[0];
    expect(payload.startTime).toBe('08:20');
    expect('endTime' in payload).toBeFalse();
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('#end')).toBeNull();
    expect(el.querySelector('[data-testid="appt-duration-note"]')).not.toBeNull();
  });

  it('QA D1072: a refused booking marks the missing fields and focuses the first', () => {
    const component = create({});
    document.body.appendChild(fixture.nativeElement);
    try {
      fixture.detectChanges();
      component.form.appointmentDate = inDays(3);
      component.submit();
      const el = fixture.nativeElement as HTMLElement;
      const start = el.querySelector<HTMLInputElement>('#start')!;
      expect(start.getAttribute('aria-invalid')).toBe('true');
      expect(el.querySelector('#start-invalid-msg')).not.toBeNull();
      expect(el.querySelector('#apptPatientSearch')?.getAttribute('aria-invalid')).toBe('true');
      expect(el.querySelector('#date')?.hasAttribute('aria-invalid')).toBeFalse();
      expect(document.activeElement).toBe(start);
    } finally {
      fixture.nativeElement.remove();
    }
  });

  it('QA D1036: the picked-patient chip shows the middle name', () => {
    const component = create({});
    component.selectedPatient.set({
      id: 'p-1',
      firstName: 'Pélagie',
      middleName: 'Wendkouni',
      lastName: 'Kiemdé',
    } as PatientResponse);
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'Pélagie Wendkouni Kiemdé',
    );
  });

  describe('QA D1429: the desk may overbook, with a reason', () => {
    const offerAt = (component: AppointmentFormComponent, slotTimes: string[]): void => {
      const http = TestBed.inject(HttpTestingController);
      component.form.staffId = 's-1';
      component.form.appointmentDate = inDays(5);
      component.form.startTime = '23:15';
      component.checkSlot();
      tick(300);
      const asked = http.expectOne((r) => r.url === '/slots/search/page');
      expect(asked.request.params.get('staffId')).toBe('s-1');
      asked.flush({
        content: slotTimes.map((t, i) => ({ id: 's' + i, startAt: `${inDays(5)}T${t}:00` })),
        totalElements: slotTimes.length,
        totalPages: 1,
        number: 0,
        last: true,
      });
    };

    it('a time that is no slot opens the reason; a slot asks nothing', fakeAsync(() => {
      const component = create({});
      offerAt(component, ['09:00']);
      expect(component.offSlot()).toBeTrue();

      offerAt(component, ['23:15']);
      expect(component.offSlot()).toBeFalse();
    }));

    it('a failed read asks for nothing: the server decides', fakeAsync(() => {
      const component = create({});
      const http = TestBed.inject(HttpTestingController);
      component.form.staffId = 's-1';
      component.form.appointmentDate = inDays(5);
      component.form.startTime = '09:00';
      component.checkSlot();
      tick(300);
      http
        .expectOne((r) => r.url === '/slots/search/page')
        .flush('no', { status: 403, statusText: 'Forbidden' });
      expect(component.offSlot()).toBeFalse();
    }));

    it("the server's refusal opens the field", fakeAsync(() => {
      const component = create({});
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      service.create.and.returnValue(
        throwError(() => ({ status: 400, error: { field: 'overbookReason', message: 'x' } })),
      );
      component.form.appointmentDate = inDays(5);
      component.form.startTime = '09:00';
      component.form.patientId = 'p';
      component.form.staffId = 's';
      component.submit();
      tick(300);
      TestBed.inject(HttpTestingController)
        .match((r) => r.url === '/slots/search/page')
        .forEach((r) =>
          r.flush({ content: [], totalElements: 0, totalPages: 1, number: 0, last: true }),
        );
      expect(component.offSlot()).toBeTrue();
    }));

    it('off the slots, the reason is required before the request', fakeAsync(() => {
      const component = create({});
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      component.form.appointmentDate = inDays(5);
      component.form.startTime = '23:15';
      component.form.patientId = 'p';
      component.form.staffId = 's';
      // The form has read the time (review of #1752): off the slots, and the check answered.
      component.checkSlot();
      tick(300);
      TestBed.inject(HttpTestingController)
        .match((r) => r.url === '/slots/search/page')
        .forEach((r) =>
          r.flush({ content: [], totalElements: 0, totalPages: 1, number: 0, last: true }),
        );
      tick();
      expect(component.needsOverbookReason()).toBeTrue();
      component.submit();
      expect(service.create).not.toHaveBeenCalled();
      tick(300);
      TestBed.inject(HttpTestingController).match(() => true);
    }));
  });

  describe('QA D1474 / D1475: what the desk sees while it chooses a time', () => {
    const askAt = (
      component: AppointmentFormComponent,
      refusal: string | undefined,
      slotTimes: string[],
    ): void => {
      const http = TestBed.inject(HttpTestingController);
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      service.bookingTimeCheck.and.returnValue(of(refusal ? { refusal } : {}));
      component.form.staffId = 's-1';
      component.form.appointmentDate = inDays(5);
      component.form.startTime = '09:07';
      component.checkSlot();
      tick(300);
      const page = {
        content: slotTimes.map((t, i) => ({ id: 's' + i, startAt: `${inDays(5)}T${t}:00` })),
        totalElements: slotTimes.length,
        totalPages: 1,
        number: 0,
        last: true,
      };
      http.expectOne((r) => r.url === '/slots/search/page').flush(page);
      tick();
    };

    it('a time typed before the clinician is chosen asks no reason (no clinician yet)', fakeAsync(() => {
      const component = create({});
      component.form.startTime = '09:07';
      component.checkSlot();
      tick(300);
      expect(component.offSlot()).toBeFalse();
    }));

    it('a taken time says so at once and asks no overbook reason', fakeAsync(() => {
      const component = create({});
      askAt(component, 'Le personnel n’est pas disponible', ['09:20']);
      expect(component.timeRefusal()).toContain('pas disponible');
      expect(component.needsOverbookReason()).toBeFalse();
    }));

    it('review of #1735: a free time picked right after a refused one is not held to that refusal', fakeAsync(() => {
      const component = create({});
      askAt(component, 'Ce créneau est déjà réservé', ['09:20']);
      expect(component.timeRefusal()).toContain('réservé');

      component.pickFreeSlot('09:20');

      // Before the debounced check answers, the new time is not refused.
      expect(component.timeRefusal()).toBeNull();
      tick(300);
      TestBed.inject(HttpTestingController).match(() => true);
    }));

    it('review of #1735: a late answer for a time no longer chosen is not applied', fakeAsync(() => {
      const component = create({});
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      const late = new Subject<{ refusal?: string }>();
      service.bookingTimeCheck.and.returnValue(late);
      component.form.staffId = 's-1';
      component.form.appointmentDate = inDays(5);
      component.form.startTime = '09:00';
      component.checkSlot();
      tick(300);

      // The desk changes the time without the form hearing of it yet (typing), then the old answer lands.
      component.form.startTime = '09:30';
      late.next({ refusal: 'Ce créneau est déjà réservé' });

      expect(component.timeRefusal()).toBeNull();
      TestBed.inject(HttpTestingController).match(() => true);
    }));

    it('review of #1735: a check still on its way when the booking is sent adds no second warning', fakeAsync(() => {
      const component = create({});
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      const late = new Subject<{ refusal?: string }>();
      service.bookingTimeCheck.and.returnValue(late);
      const taken = 'Ce créneau est déjà réservé : 09:00 - 09:30';
      service.create.and.returnValue(
        throwError(() => ({
          status: 400,
          error: { message: taken, field: 'startTime', fieldErrors: { startTime: taken } },
        })),
      );
      component.form.patientId = 'p-1';
      component.form.staffId = 's-1';
      component.form.appointmentDate = inDays(5);
      component.form.startTime = '09:00';
      component.checkSlot();
      tick(300);

      component.submit();
      late.next({ refusal: taken });

      // The server's refusal marks the time field; the late check does not say it a second time.
      expect(service.create).toHaveBeenCalledTimes(1);
      expect(component.timeRefusal()).toBeNull();

      // A new choice is checked again as usual.
      service.bookingTimeCheck.and.returnValue(of({ refusal: taken }));
      component.form.startTime = '09:30';
      component.checkSlot();
      tick(300);
      expect(component.timeRefusal()).toBe(taken);
      TestBed.inject(HttpTestingController).match(() => true);
    }));

    it('review of #1752: a late refusal asking the reason for the time sent opens nothing for a time chosen since', fakeAsync(() => {
      const component = create({});
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      const booking = new Subject<never>();
      service.create.and.returnValue(booking);
      service.bookingTimeCheck.and.returnValue(of({}));
      component.form.patientId = 'p-1';
      component.form.staffId = 's-1';
      component.form.appointmentDate = inDays(5);
      component.form.startTime = '09:00';
      component.submit();

      // While the booking is on its way, the desk picks 09:30, a free published slot.
      component.form.startTime = '09:30';
      component.checkSlot();
      tick(300);
      TestBed.inject(HttpTestingController)
        .match((r) => r.url === '/slots/search/page')
        .forEach((r) =>
          r.flush({
            content: [{ id: 's0', startAt: `${inDays(5)}T09:30:00` }],
            totalElements: 1,
            totalPages: 1,
            number: 0,
            last: true,
          }),
        );
      tick();
      expect(component.offSlot()).toBeFalse();

      const closed = 'Ce créneau a été fermé par l’administration.';
      booking.error({ status: 400, error: { field: 'overbookReason', message: closed } });
      tick();

      // The refusal was of 09:00: it is said, and asks no reason for 09:30.
      expect(component.offSlot()).toBeFalse();
      expect(component.needsOverbookReason()).toBeFalse();
      const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;
      expect(toast.error.calls.mostRecent().args[0]).toContain('fermé');
      TestBed.inject(HttpTestingController).match(() => true);
    }));

    it('review of #1735: a late refusal of the booking sent leaves the warning of a time refused since', fakeAsync(() => {
      const component = create({});
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      const booking = new Subject<never>();
      service.create.and.returnValue(booking);
      service.bookingTimeCheck.and.returnValue(of({}));
      component.form.patientId = 'p-1';
      component.form.staffId = 's-1';
      component.form.appointmentDate = inDays(5);
      component.form.startTime = '09:00';
      component.submit();

      // While the booking is on its way, the desk picks 09:30, which is refused.
      service.bookingTimeCheck.and.returnValue(of({ refusal: 'Ce créneau est déjà réservé' }));
      component.form.startTime = '09:30';
      component.checkSlot();
      tick(300);
      expect(component.timeRefusal()).toContain('réservé');

      const taken = 'Ce créneau est déjà réservé : 09:00 - 09:30';
      booking.error({
        status: 400,
        error: { message: taken, field: 'startTime', fieldErrors: { startTime: taken } },
      });

      expect(component.timeRefusal()).toContain('réservé');
      TestBed.inject(HttpTestingController).match(() => true);
    }));

    it('a free off-slot time still asks its reason', fakeAsync(() => {
      const component = create({});
      askAt(component, undefined, ['09:20']);
      expect(component.timeRefusal()).toBeNull();
      expect(component.needsOverbookReason()).toBeTrue();
    }));

    it('R115-P3-06: a slot closed by hand is said, with why, before the desk confirms', fakeAsync(() => {
      const component = create({});
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      const notice =
        'Ce créneau a été fermé par l’administration. Motif : « Réunion de service ». Pour le réserver quand même, indiquez le motif du surbooking.';
      askAt(component, undefined, ['09:20']);
      service.bookingTimeCheck.and.returnValue(of({ closedSlotNotice: notice }));
      component.checkSlot();
      tick(300);
      TestBed.inject(HttpTestingController)
        .match((r) => r.url === '/slots/search/page')
        .forEach((r) =>
          r.flush({ content: [], totalElements: 0, totalPages: 1, number: 0, last: true }),
        );
      tick();

      expect(component.closedSlotNotice()).toBe(notice);
      expect(component.timeRefusal()).toBeNull();
      // Still an overbooking the desk may make, with a reason.
      expect(component.needsOverbookReason()).toBeTrue();
      // The first render starts the form again, and it asks about its time once more.
      fixture.detectChanges();
      tick(300);
      TestBed.inject(HttpTestingController)
        .match((r) => r.url === '/slots/search/page')
        .forEach((r) =>
          r.flush({ content: [], totalElements: 0, totalPages: 1, number: 0, last: true }),
        );
      tick();
      fixture.detectChanges();
      const shown = (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="appt-overbook"] [data-testid="appt-closed-slot"]',
      );
      expect(shown?.textContent).toContain('Réunion de service');
      // Nothing was booked to learn it.
      expect(service.create).not.toHaveBeenCalled();

      // Another time: the notice of the closed one is gone at once.
      service.bookingTimeCheck.and.returnValue(of({}));
      component.form.startTime = '11:11';
      component.checkSlot();
      expect(component.closedSlotNotice()).toBeNull();
      tick(300);
      TestBed.inject(HttpTestingController).match(() => true);
    }));

    it('R115-P3-06: an ordinary off-slot time shows no closed-slot notice', fakeAsync(() => {
      const component = create({});
      askAt(component, undefined, ['09:20']);
      expect(component.needsOverbookReason()).toBeTrue();
      expect(component.closedSlotNotice()).toBeNull();
      fixture.detectChanges();
      expect(
        (fixture.nativeElement as HTMLElement).querySelector('[data-testid="appt-closed-slot"]'),
      ).toBeNull();
    }));

    it('R115-P3-06: when the time check gives no answer the reason is not asked up front; the refusal then says why', fakeAsync(() => {
      const component = create({});
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      const http = TestBed.inject(HttpTestingController);
      service.bookingTimeCheck.and.returnValue(throwError(() => ({ status: 0 })));
      component.form.staffId = 's-1';
      component.form.appointmentDate = inDays(5);
      component.form.startTime = '09:07';
      component.form.patientId = 'p';
      component.checkSlot();
      tick(300);
      http
        .expectOne((r) => r.url === '/slots/search/page')
        .flush({ content: [], totalElements: 0, totalPages: 1, number: 0, last: true });
      tick();
      // Off the slots, but the form cannot say whether the slot was closed: it does not ask for a reason yet.
      expect(component.offSlot()).toBeTrue();
      expect(component.needsOverbookReason()).toBeFalse();

      const refusal =
        'Ce créneau a été fermé par l’administration. Motif : « Réunion de service ». Pour le réserver quand même, indiquez le motif du surbooking.';
      service.create.and.returnValue(
        throwError(() => ({
          status: 400,
          error: { field: 'overbookReason', message: refusal },
        })),
      );
      component.submit();
      tick(300);
      http.match(() => true);

      expect(service.create).toHaveBeenCalledTimes(1);
      expect(service.create.calls.mostRecent().args[0].overbookReason).toBeFalsy();
      // The server asked: the field opens, and its own words (closed, and why) reach the desk.
      expect(component.needsOverbookReason()).toBeTrue();
      const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;
      expect(toast.error.calls.mostRecent().args[0]).toContain('Réunion de service');
    }));

    it('review of #1752: a reason written for one time is never sent for another whose check is pending or failed', fakeAsync(() => {
      const component = create({});
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      const http = TestBed.inject(HttpTestingController);
      component.form.patientId = 'p';
      askAt(component, undefined, ['09:20']);
      expect(component.needsOverbookReason()).toBeTrue();
      component.form.overbookReason = 'Urgence';

      // Another time, whose check will give no answer: the reason written for the first one goes at once.
      service.bookingTimeCheck.and.returnValue(throwError(() => ({ status: 0 })));
      component.form.startTime = '09:11';
      component.checkSlot();
      expect(component.form.overbookReason).toBe('');
      // The check is still on its way: no field, and nothing left behind it would be sent.
      component.form.overbookReason = 'Urgence';
      expect(component.needsOverbookReason()).toBeFalse();
      tick(300);
      http
        .match((r) => r.url === '/slots/search/page')
        .forEach((r) =>
          r.flush({ content: [], totalElements: 0, totalPages: 1, number: 0, last: true }),
        );
      tick();
      expect(component.offSlot()).toBeTrue();
      expect(component.needsOverbookReason()).toBeFalse();

      service.create.and.returnValue(
        throwError(() => ({
          status: 400,
          error: { field: 'overbookReason', message: 'Ce créneau a été fermé.' },
        })),
      );
      component.submit();
      tick(300);
      http.match(() => true);

      // The server is asked without the reason, so it refuses and says the slot was closed.
      expect(service.create).toHaveBeenCalledTimes(1);
      expect(service.create.calls.mostRecent().args[0].overbookReason).toBeUndefined();
      expect(component.needsOverbookReason()).toBeTrue();
    }));

    it('follow-up to #1752: a refusal read earlier does not hide the reason the server then asks', fakeAsync(() => {
      const component = create({});
      const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
      component.form.patientId = 'p';
      askAt(component, undefined, ['09:20']);
      component.form.overbookReason = 'Urgence';
      // Sent, and never answered; the check then sees the time as taken.
      service.create.and.returnValue(throwError(() => ({ status: 0 })));
      component.submit();
      component.timeRefusal.set('Ce créneau est déjà réservé');
      service.create.calls.reset();
      service.create.and.returnValue(
        throwError(() => ({
          status: 400,
          error: { field: 'overbookReason', message: 'Ce créneau a été fermé.' },
        })),
      );

      component.submit();
      tick(300);
      TestBed.inject(HttpTestingController).match(() => true);

      expect(service.create).toHaveBeenCalledTimes(1);
      expect(component.timeRefusal()).toBeNull();
      expect(component.needsOverbookReason()).toBeTrue();
    }));

    for (const late of ['free', 'failed'] as const) {
      it(`review of #1759: a ${late} slot list arriving after the server asked the reason does not hide it`, fakeAsync(() => {
        const component = create({});
        const service = TestBed.inject(AppointmentService) as jasmine.SpyObj<AppointmentService>;
        const http = TestBed.inject(HttpTestingController);
        service.bookingTimeCheck.and.returnValue(of({}));
        component.form.staffId = 's-1';
        component.form.appointmentDate = inDays(5);
        component.form.startTime = '09:20';
        component.form.patientId = 'p';
        component.checkSlot();
        tick(300);
        const pending = http.expectOne((r) => r.url === '/slots/search/page');
        service.create.and.returnValue(
          throwError(() => ({
            status: 400,
            error: { field: 'overbookReason', message: 'Ce créneau a été fermé.' },
          })),
        );
        component.submit();
        tick(300);
        expect(component.needsOverbookReason()).toBeTrue();

        if (late === 'free') {
          pending.flush({
            content: [{ id: 's0', startAt: `${inDays(5)}T09:20:00` }],
            totalElements: 1,
            totalPages: 1,
            number: 0,
            last: true,
          });
        } else {
          pending.flush(null, { status: 500, statusText: 'Server Error' });
        }
        tick();
        expect(component.needsOverbookReason()).toBeTrue();

        // The reason typed goes out with the next booking.
        component.form.overbookReason = 'Urgence';
        service.create.calls.reset();
        component.submit();
        tick(300);
        expect(service.create.calls.mostRecent().args[0].overbookReason).toBe('Urgence');
        http.match(() => true);
      }));
    }

    it('the free slots of the day are listed, in order; picking one is the time', fakeAsync(() => {
      const component = create({});
      askAt(component, undefined, ['10:00', '09:20']);
      expect(component.freeSlots()).toEqual(['09:20', '10:00']);
      component.pickFreeSlot('09:20');
      expect(component.form.startTime).toBe('09:20');
      tick(300);
      TestBed.inject(HttpTestingController)
        .match(() => true)
        .forEach((r) =>
          r.flush({ content: [], totalElements: 0, totalPages: 1, number: 0, last: true }),
        );
    }));
  });
});
