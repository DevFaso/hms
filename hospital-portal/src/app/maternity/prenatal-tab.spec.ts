import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError, Subject } from 'rxjs';
import { provideRouter } from '@angular/router';

import { PrenatalTabComponent } from './prenatal-tab';
import { PrenatalScheduleResponse, PrenatalService } from '../services/prenatal.service';
import { PatientResponse } from '../services/patient.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { roleContextStub } from '../testing/role-context.stub';
import { isSubmitBlocked } from '../shared/forms/submit-guard.testing';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { earliestPlausibleLmp } from './pregnancy-dates';
import { crossMidnight } from '../testing/local-day-clock';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * The prenatal schedule generator. Asserted through the rendered DOM in French
 * (the #661 shape): a visit type or a status badge only counts once the table
 * shows it translated, not when the model carries the key.
 */
describe('PrenatalTabComponent', () => {
  let fixture: ComponentFixture<PrenatalTabComponent>;
  let component: PrenatalTabComponent;
  let service: jasmine.SpyObj<PrenatalService>;
  let toast: jasmine.SpyObj<ToastService>;

  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;
  const texts = (selector: string): string[] =>
    Array.from(host().querySelectorAll(selector)).map((el) => el.textContent?.trim() ?? '');

  function schedule(overrides: Partial<PrenatalScheduleResponse> = {}): PrenatalScheduleResponse {
    return {
      patientId: 'p-1',
      hospitalId: 'h-1',
      currentGestationalWeek: 20,
      highRisk: false,
      recommendations: [
        { gestationalWeek: 20, durationMinutes: 30, visitType: 'ULTRASOUND', scheduled: false },
      ],
      existingAppointments: [
        {
          appointmentId: 'a-1',
          appointmentDate: '2026-10-01',
          startTime: '09:00',
          status: 'SCHEDULED',
          gestationalWeek: 24,
        },
      ],
      alerts: [],
      ...overrides,
    };
  }

  function generateFor(res: PrenatalScheduleResponse): void {
    service.schedule.and.returnValue(of(res));
    component.onPatientPicked({ id: 'p-1' } as PatientResponse);
    component.lmpDate = '2026-05-10';
    component.generate();
    fixture.detectChanges();
  }

  beforeEach(() => {
    service = jasmine.createSpyObj<PrenatalService>('PrenatalService', [
      'schedule',
      'reschedule',
      'sendReminder',
    ]);
    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);
    const auth = jasmine.createSpyObj<AuthService>('AuthService', [
      'getHospitalId',
      'getUserProfile',
    ]);
    auth.getUserProfile.and.returnValue(null);

    TestBed.configureTestingModule({
      imports: [PrenatalTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: PrenatalService, useValue: service },
        { provide: AuthService, useValue: auth },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h-1',
            roles: ['ROLE_MIDWIFE'],
          }),
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      PRENATAL: {
        RECOMMENDATIONS: 'Visites recommandées',
        VISIT_ULTRASOUND: 'Échographie',
        SCHEDULED: 'Planifiée',
        UNSCHEDULED: 'Non planifiée',
        EXISTING: 'Rendez-vous existants',
        GENERATE_ERROR: 'Échec de la génération du calendrier',
        RESCHEDULED: 'Rendez-vous reprogrammé',
        BOOK: 'Planifier',
        BOOK_REASON: 'Consultation prénatale (CPN) — {{week}} SA',
      },
      MATERNITY: { PATIENT: 'Patiente', LMP: 'Date des dernières règles' },
      COMMON: { MISSING_REQUIRED_FIELDS: 'Champs obligatoires manquants : {{fields}}' },
    });

    fixture = TestBed.createComponent(PrenatalTabComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('shows nothing but the form until a schedule is generated', () => {
    expect(host().querySelector('table')).toBeNull();
    const generate = host().querySelector('.modal-actions .btn-primary') as HTMLButtonElement;
    expect(isSubmitBlocked(generate)).toBeTrue();
  });

  it('refuses to generate without a patient and an LMP, in French', () => {
    component.generate();
    expect(service.schedule).not.toHaveBeenCalled();
    // QA D1358: the toast names the blank fields, not a fixed sentence.
    expect(toast.error).toHaveBeenCalledWith(
      'Champs obligatoires manquants : Patiente, Date des dernières règles',
    );
  });

  it('QA D1358: names only the LMP when the patient is chosen', () => {
    component.onPatientPicked({ id: 'p-1' } as PatientResponse);
    component.generate();
    expect(service.schedule).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalledWith(
      'Champs obligatoires manquants : Date des dernières règles',
    );
  });

  it('sends the patient, the hospital in scope and the LMP', () => {
    generateFor(schedule());
    expect(service.schedule).toHaveBeenCalledWith(
      jasmine.objectContaining({
        patientId: 'p-1',
        hospitalId: 'h-1',
        lastMenstrualPeriodDate: '2026-05-10',
      }),
    );
  });

  it('renders the recommended visits with translated type and status', () => {
    generateFor(schedule());
    expect(texts('h3.section-heading')).toEqual(['Visites recommandées', 'Rendez-vous existants']);
    const firstTable = host().querySelectorAll('table')[0];
    const cells = Array.from(firstTable.querySelectorAll('tbody td')).map((td) =>
      td.textContent?.trim(),
    );
    expect(cells[0]).toBe('20');
    expect(cells[1]).toBe('Échographie');
    expect(cells[4]).toBe('Non planifiée');
  });

  it('lists the alerts the schedule carries', () => {
    generateFor(schedule({ alerts: ['alert-text'] }));
    expect(texts('.prenatal-alert')[0]).toContain('alert-text');
  });

  it('toasts the translated error when generation fails', () => {
    service.schedule.and.returnValue(throwError(() => new Error('500')));
    component.onPatientPicked({ id: 'p-1' } as PatientResponse);
    component.lmpDate = '2026-05-10';
    component.generate();
    fixture.detectChanges();
    expect(toast.error).toHaveBeenCalledWith('Échec de la génération du calendrier');
    expect(host().querySelector('.loading-state')).toBeNull();
  });

  it('QA D732: shows the server French reason on a refused schedule, not the generic text', () => {
    const reason = 'La date des dernières règles ne peut pas être dans le futur.';
    service.schedule.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 400, error: { message: reason } })),
    );
    component.onPatientPicked({ id: 'p-1' } as PatientResponse);
    component.lmpDate = '2027-05-10';
    component.generate();
    expect(toast.error).toHaveBeenCalledWith(reason);
  });

  it('QA D746: the real validation body shows the LMP field reason, and the picker stops at today', () => {
    // Round 10 re-test: the 400 carries the generic text as `message` and the
    // reason under `fieldErrors.lastMenstrualPeriodDate`.
    const reason = 'La date des dernières règles ne peut pas être dans le futur';
    service.schedule.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: {
              message: 'La demande contient des erreurs de validation',
              fieldErrors: { lastMenstrualPeriodDate: reason },
            },
          }),
      ),
    );
    component.onPatientPicked({ id: 'p-1' } as PatientResponse);
    component.lmpDate = '2027-01-01';
    component.generate();
    expect(toast.error).toHaveBeenCalledWith(reason);

    fixture.detectChanges();
    const lmp = host().querySelector<HTMLInputElement>('#pn-lmp');
    expect(lmp?.getAttribute('max')).toBe(component.today);
  });

  it('r101 follow-up: left open past midnight, the LMP limits follow the calendar once the field is touched', () => {
    jasmine.clock().install();
    try {
      const lmp = host().querySelector<HTMLInputElement>('#pn-lmp')!;
      const before = { max: lmp.getAttribute('max'), min: lmp.getAttribute('min') };
      const tomorrow = crossMidnight();
      lmp.dispatchEvent(new Event('focus'));
      fixture.detectChanges();
      expect(lmp.getAttribute('max')).toBe(tomorrow);
      expect(lmp.getAttribute('min')).toBe(earliestPlausibleLmp(new Date(`${tomorrow}T00:00:00`)));
      expect(lmp.getAttribute('max')).not.toBe(before.max);
      expect(lmp.getAttribute('min')).not.toBe(before.min);
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('QA R101-14: an LMP typed over 44 weeks back is refused at the field, as the server refuses it', async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    const lmp = host().querySelector<HTMLInputElement>('#pn-lmp')!;
    expect(lmp.getAttribute('min')).toBe(component.lmpEarliest);
    const old = new Date();
    old.setDate(old.getDate() - 45 * 7);
    const pad = (n: number) => String(n).padStart(2, '0');
    lmp.value = `${pad(old.getDate())}/${pad(old.getMonth() + 1)}/${old.getFullYear()}`;
    lmp.dispatchEvent(new Event('input'));
    lmp.dispatchEvent(new Event('blur'));
    fixture.detectChanges();
    expect(lmp.getAttribute('aria-invalid')).toBe('true');
    expect(host().querySelector('#pn-lmp + .invalid-field-msg')).not.toBeNull();
  });

  it('QA D732: a 5xx body never leaks in place of the translated fallback', () => {
    service.schedule.and.returnValue(
      throwError(
        () => new HttpErrorResponse({ status: 500, error: { message: 'NullPointerException' } }),
      ),
    );
    component.onPatientPicked({ id: 'p-1' } as PatientResponse);
    component.lmpDate = '2026-05-10';
    component.generate();
    expect(toast.error).toHaveBeenCalledWith('Échec de la génération du calendrier');
  });

  it('QA D732: the reschedule and reminder refusals also carry the server reason', () => {
    generateFor(schedule());
    service.reschedule.and.returnValue(
      throwError(
        () => new HttpErrorResponse({ status: 409, error: { message: 'Créneau déjà pris.' } }),
      ),
    );
    component.openReschedule(schedule().existingAppointments[0]);
    component.rescheduleDate = '2026-10-08';
    component.rescheduleTime = '10:30';
    component.submitReschedule();
    expect(toast.error).toHaveBeenCalledWith('Créneau déjà pris.');

    service.sendReminder.and.returnValue(
      throwError(
        () => new HttpErrorResponse({ status: 400, error: { message: 'Rappel refusé.' } }),
      ),
    );
    component.openReminder(schedule().existingAppointments[0]);
    component.submitReminder();
    expect(toast.error).toHaveBeenCalledWith('Rappel refusé.');
  });

  it('review of #1752: an overbooking reason is of the date and time it was asked for, and is not sent for another', () => {
    generateFor(schedule());
    const asksReason = () =>
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { field: 'overbookReason', message: 'Ce créneau a été fermé.' },
          }),
      );
    service.reschedule.and.callFake(asksReason);
    component.openReschedule(schedule().existingAppointments[0]);
    component.rescheduleDate = '2026-10-08';
    component.rescheduleTime = '10:30';
    component.submitReschedule();
    expect(component.rescheduleOverbook()).toBeTrue();

    // The reason is written and sent for the time the server asked it for.
    component.rescheduleOverbookReason = 'Urgence';
    component.submitReschedule();
    expect(service.reschedule.calls.mostRecent().args[0].overbookReason).toBe('Urgence');

    // The time changes (as the field's change does): the reason goes and its field closes.
    component.rescheduleTime = '11:00';
    component.rescheduleChoiceChanged();
    fixture.detectChanges();
    expect(component.rescheduleOverbookReason).toBe('');
    expect(component.rescheduleOverbook()).toBeFalse();
    expect(document.getElementById('pn-overbook')).toBeNull();
    component.submitReschedule();
    expect(service.reschedule.calls.mostRecent().args[0].overbookReason).toBeUndefined();
    expect(component.rescheduleOverbook()).toBeTrue();

    // A reason still in the field when the day moves under it is not the new day's: it is not sent.
    component.rescheduleOverbookReason = 'Urgence';
    component.rescheduleDate = '2026-10-09';
    component.submitReschedule();
    expect(service.reschedule.calls.mostRecent().args[0].overbookReason).toBeUndefined();
    expect(component.rescheduleOverbookReason).toBe('');
  });

  it('review of #1752: a late refusal asking the reason for the time sent opens nothing for a time chosen since', () => {
    generateFor(schedule());
    const move = new Subject<never>();
    service.reschedule.and.returnValue(move);
    component.openReschedule(schedule().existingAppointments[0]);
    component.rescheduleDate = '2026-10-08';
    component.rescheduleTime = '10:30';
    component.submitReschedule();

    // While the move is on its way, the desk types another time.
    component.rescheduleTime = '11:00';
    component.rescheduleChoiceChanged();
    move.error(
      new HttpErrorResponse({
        status: 400,
        error: { field: 'overbookReason', message: 'Ce créneau a été fermé.' },
      }),
    );

    // The refusal was of 10:30: it is said, and asks no reason for 11:00.
    expect(component.rescheduleOverbook()).toBeFalse();
    expect(toast.error).toHaveBeenCalledWith('Ce créneau a été fermé.');
    service.reschedule.and.returnValue(of({} as never));
    component.submitReschedule();
    expect(service.reschedule.calls.mostRecent().args[0].overbookReason).toBeUndefined();
  });

  it('review of #1752: typing another time in the dialog closes the overbooking reason', async () => {
    generateFor(schedule());
    service.reschedule.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { field: 'overbookReason', message: 'Ce créneau a été fermé.' },
          }),
      ),
    );
    component.openReschedule(schedule().existingAppointments[0]);
    component.rescheduleDate = '2026-10-08';
    component.rescheduleTime = '10:30';
    component.submitReschedule();
    component.rescheduleOverbookReason = 'Urgence';
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(document.getElementById('pn-overbook')).not.toBeNull();

    const time = document.getElementById('pn-new-time') as HTMLInputElement;
    time.value = '11:00';
    for (const type of ['input', 'change', 'blur']) time.dispatchEvent(new Event(type));
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(component.rescheduleTime).toBe('11:00');
    expect(component.rescheduleOverbook()).toBeFalse();
    expect(component.rescheduleOverbookReason).toBe('');
    expect(document.getElementById('pn-overbook')).toBeNull();
  });

  it('moves a rescheduled appointment in place, without regenerating', () => {
    generateFor(schedule());
    service.reschedule.and.returnValue(of({} as never));
    component.openReschedule(schedule().existingAppointments[0]);
    component.rescheduleDate = '2026-10-08';
    component.rescheduleTime = '10:30';
    component.submitReschedule();
    fixture.detectChanges();

    expect(service.schedule).toHaveBeenCalledTimes(1);
    expect(toast.success).toHaveBeenCalledWith('Rendez-vous reprogrammé');
    const existing = host().querySelectorAll('table')[1];
    const cells = Array.from(existing.querySelectorAll('tbody td')).map((td) =>
      td.textContent?.trim(),
    );
    expect(cells[2]).toBe('10:30');
    expect(host().querySelector('[role="dialog"]')).toBeNull();
  });
  it('QA D810: an unplanned visit offers Book, prefilled with the patient, the day and an antenatal reason', () => {
    const future = new Date();
    future.setDate(future.getDate() + 30);
    const target = `${future.getFullYear()}-${String(future.getMonth() + 1).padStart(2, '0')}-${String(future.getDate()).padStart(2, '0')}`;
    generateFor(
      schedule({
        recommendations: [
          {
            gestationalWeek: 24,
            durationMinutes: 30,
            visitType: 'ROUTINE_CHECK',
            scheduled: false,
            targetDate: target,
            suggestedStartTime: '09:30:00',
          },
          { gestationalWeek: 28, durationMinutes: 30, visitType: 'ROUTINE_CHECK', scheduled: true },
        ],
      }),
    );

    const links = component.bookLinks();
    expect(links[0]).toEqual({
      patientId: 'p-1',
      date: target,
      time: '09:30',
      reason: 'Consultation prénatale (CPN) — 24 SA',
      // QA D1055: the recommended length travels with the link.
      duration: '30',
    });
    // The scheduler counts a reason naming antenatal care as the visit.
    expect(links[0]?.['reason']).toMatch(/pr[ée]natal/i);
    expect(links[1]).toBeNull();
    const book = host().querySelectorAll('a[href^="/appointments/new"]');
    expect(book.length).toBe(1);
    expect(book[0].textContent).toContain('Planifier');
  });

  it('QA D1055 / D1031: Book carries the first-visit length and the provider; the contacts held are shown', () => {
    generateFor(
      schedule({
        staffId: 'staff-midwife',
        completedContacts: 2,
        recommendations: [
          {
            gestationalWeek: 12,
            durationMinutes: 45,
            visitType: 'INITIAL_INTAKE',
            scheduled: false,
          },
        ],
      }),
    );
    const link = component.bookLinks()[0];
    expect(link?.['duration']).toBe('45');
    expect(link?.['staffId']).toBe('staff-midwife');
    expect(host().querySelector('[data-testid="anc-contacts"]')).toBeTruthy();
  });

  it('QA D810: a recommended day already past is booked from today', () => {
    generateFor(
      schedule({
        recommendations: [
          {
            gestationalWeek: 12,
            durationMinutes: 30,
            visitType: 'INITIAL_INTAKE',
            scheduled: false,
            targetDate: '2020-01-01',
          },
        ],
      }),
    );
    const today = new Date();
    const expected = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, '0')}-${String(today.getDate()).padStart(2, '0')}`;
    expect(component.bookLinks()[0]?.['date']).toBe(expected);
  });

  it('r96: without the appointment capability the plan is read; no visit is moved, reminded or booked', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    generateFor(schedule());
    // The calculation creates nothing: a reader still gets the plan.
    expect(service.schedule).toHaveBeenCalled();
    expect(host().querySelectorAll('.actions-cell button').length).toBe(0);
    expect(host().querySelectorAll('.actions-cell a').length).toBe(0);

    const visit = schedule().existingAppointments[0];
    expect(component.canReschedule(visit)).toBeFalse();
    component.openReschedule(visit);
    component.openReminder(visit);
    expect(component.showRescheduleModal()).toBeFalse();
    expect(component.showReminderModal()).toBeFalse();
    component.rescheduleTarget.set(visit);
    component.rescheduleDate = '2999-01-01';
    component.rescheduleTime = '09:00';
    component.submitReschedule();
    component.reminderTarget.set(visit);
    component.submitReminder();
    expect(service.reschedule).not.toHaveBeenCalled();
    expect(service.sendReminder).not.toHaveBeenCalled();
  });

  it('r96: with the appointment capability the visit actions and the booking link are offered', () => {
    generateFor(schedule());
    expect(host().querySelectorAll('.actions-cell button').length).toBeGreaterThan(0);
    expect(host().querySelectorAll('.actions-cell a').length).toBe(1);
  });

  it('QA D1273: a visit is offered only the actions the server accepts, for every status', () => {
    const future = '2999-01-01';
    const past = '2000-01-01';
    const all = [
      'SCHEDULED',
      'CONFIRMED',
      'CHECKED_IN',
      'CANCELLED',
      'COMPLETED',
      'NO_SHOW',
      'PENDING',
      'RESCHEDULED',
      'IN_PROGRESS',
      'FAILED',
      'UNKNOWN',
    ];
    const movable = ['PENDING', 'SCHEDULED', 'CONFIRMED', 'RESCHEDULED', 'NO_SHOW', 'FAILED'];
    const upcoming = ['PENDING', 'SCHEDULED', 'CONFIRMED', 'RESCHEDULED'];
    for (const status of all) {
      const a = { appointmentId: 'x', appointmentDate: future, status, gestationalWeek: 30 };
      expect(component.canReschedule(a)).withContext(status).toBe(movable.includes(status));
      expect(component.canRemind(a)).withContext(status).toBe(upcoming.includes(status));
      expect(component.canRemind({ ...a, appointmentDate: past }))
        .withContext(status)
        .toBeFalse();
    }
  });

  it('QA D1273: the completed past visit of round 26 shows no action button', () => {
    generateFor(
      schedule({
        existingAppointments: [
          {
            appointmentId: 'a-done',
            appointmentDate: '2026-10-31',
            startTime: '23:52',
            status: 'COMPLETED',
            gestationalWeek: 23,
          },
        ],
      }),
    );
    const existing = host().querySelectorAll('table')[1];
    expect(existing.querySelectorAll('.actions-cell button').length).toBe(0);
    expect(existing.querySelector('.actions-cell')?.textContent?.trim()).toBe('—');
  });

  it('QA D1273: an upcoming visit keeps both actions', () => {
    generateFor(
      schedule({
        existingAppointments: [
          {
            appointmentId: 'a-next',
            appointmentDate: '2999-01-01',
            startTime: '09:00',
            status: 'SCHEDULED',
            gestationalWeek: 30,
          },
        ],
      }),
    );
    const existing = host().querySelectorAll('table')[1];
    expect(existing.querySelectorAll('.actions-cell button').length).toBe(2);
  });
  describe('review of #1802: an answer that comes late touches nothing of what is on screen now', () => {
    const visit = () => schedule().existingAppointments[0];
    const movedSchedule = () =>
      schedule({
        existingAppointments: [{ ...visit(), appointmentDate: '2026-10-08', startTime: '10:30' }],
      });
    const otherVisit = () => ({ ...visit(), appointmentId: 'a-2' });

    function sendReschedule(): Subject<unknown> {
      const pending = new Subject<unknown>();
      service.reschedule.and.returnValue(pending as never);
      component.openReschedule(visit());
      component.rescheduleDate = '2026-10-08';
      component.rescheduleTime = '10:30';
      component.submitReschedule();
      expect(component.rescheduleBusy()).toBeTrue();
      return pending;
    }
    const leavings: [string, () => void][] = [
      [
        'another patient was picked',
        () => component.onPatientPicked({ id: 'p-2' } as PatientResponse),
      ],
      ['her dialog was closed', () => component.closeReschedule()],
    ];

    for (const [left, leave] of leavings) {
      for (const ending of ['saved', 'failed'] as const) {
        it(`a reschedule that ends (${ending}) after ${left} leaves the dialog opened since as it is`, () => {
          generateFor(schedule());
          const pending = sendReschedule();

          leave();
          expect(component.showRescheduleModal()).toBeFalse();
          expect(component.rescheduleBusy()).toBe(left === 'her dialog was closed'); // a dismissed dialog does not free its request's button (review of #1809)
          // A dialog opened since, on another visit, with a day typed.
          component.openReschedule(otherVisit());
          component.rescheduleDate = '2026-11-12';
          toast.success.calls.reset();
          toast.error.calls.reset();

          if (ending === 'saved') {
            pending.next({});
          } else {
            // A refusal that would have opened the overbooking reason on the form it was sent from.
            pending.error(
              new HttpErrorResponse({
                status: 409,
                error: { message: 'Créneau déjà pris.', code: 'OVERBOOK_REASON_REQUIRED' },
              }),
            );
          }

          expect(component.showRescheduleModal()).toBeTrue();
          expect(component.rescheduleTarget()?.appointmentId).toBe('a-2');
          expect(component.rescheduleDate).toBe('2026-11-12');
          expect(component.rescheduleOverbook()).toBeFalse();
          expect(toast.success).not.toHaveBeenCalled();
          if (ending === 'saved') {
            expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
            expect(toast.error).not.toHaveBeenCalled();
          } else {
            // One sentence, with nothing of the visit it was for.
            expect(toast.error).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_FAILED');
          }
        });
      }
    }

    // Review of #1809: the visit's new day belongs to the patient's schedule, not to the dialog.
    it('a reschedule that ends after its dialog was dismissed, the same schedule still on screen, moves the visit in its row', () => {
      generateFor(schedule());
      const pending = sendReschedule();
      component.closeReschedule();
      toast.success.calls.reset();

      pending.next({});
      fixture.detectChanges();

      const row = component.schedule()?.existingAppointments[0];
      expect([row?.appointmentDate, row?.startTime]).toEqual(['2026-10-08', '10:30']);
      // Fourth review of #1809: the same patient, so the save ends as it always did. The dialog
      // dismissed stays closed.
      expect(component.showRescheduleModal()).toBeFalse();
      expect(toast.success).toHaveBeenCalledOnceWith('Rendez-vous reprogrammé');
      expect(toast.info).not.toHaveBeenCalled();
    });

    it('fourth review of #1809: a reschedule that ends after its dialog was dismissed and opened again on the same visit, untouched, closes that dialog as it always did', () => {
      generateFor(schedule());
      const pending = sendReschedule();
      component.closeReschedule();
      // Opened again before the answer: filled from the row as it still is.
      component.openReschedule(visit());

      pending.next({});
      fixture.detectChanges();

      expect(component.showRescheduleModal()).toBeFalse();
      expect(component.schedule()?.existingAppointments[0].appointmentDate).toBe('2026-10-08');
      expect(toast.success).toHaveBeenCalledWith('Rendez-vous reprogrammé');
      expect(toast.info).not.toHaveBeenCalled();
    });

    it('fourth review of #1809: a reschedule sent for one visit that ends while the dialog is open on ANOTHER visit leaves that dialog alone', () => {
      generateFor(schedule());
      const pending = sendReschedule();
      component.closeReschedule();
      component.openReschedule(otherVisit());
      component.rescheduleDate = '2026-11-12';

      pending.next({});

      expect(component.showRescheduleModal()).toBeTrue();
      expect(component.rescheduleTarget()?.appointmentId).toBe('a-2');
      expect(component.rescheduleDate).toBe('2026-11-12');
      expect(component.rescheduleScope.stale()).toBeFalse();
      expect(component.schedule()?.existingAppointments[0].appointmentDate).toBe('2026-10-08');
      expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
    });

    it('a reschedule that ends after its dialog was dismissed, opened again on the same visit and typed in moves the row, keeps what was typed, and refuses to send that dialog until it is opened again', () => {
      generateFor(schedule());
      const pending = sendReschedule();
      component.closeReschedule();
      component.openReschedule(visit());
      component.rescheduleDate = '2026-12-24';

      pending.next({});
      fixture.detectChanges();

      expect(component.schedule()?.existingAppointments[0].appointmentDate).toBe('2026-10-08');
      expect(component.showRescheduleModal()).toBeTrue();
      expect(component.rescheduleDate).toBe('2026-12-24');
      // Fourth review of #1809: opened on the day from before the save, it is not sent as it is.
      expect(toast.warning).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_FORM_STALE');
      expect(component.rescheduleScope.stale()).toBeTrue();
      component.submitReschedule();
      expect(service.reschedule).toHaveBeenCalledTimes(1);

      component.closeReschedule();
      component.openReschedule(component.schedule()!.existingAppointments[0]);
      expect(component.rescheduleScope.stale()).toBeFalse();
    });

    it('a reschedule that fails after its dialog was dismissed, or ends after another patient was picked, moves no row', () => {
      generateFor(schedule());
      const refused = sendReschedule();
      component.closeReschedule();
      refused.error(new HttpErrorResponse({ status: 400, error: { message: 'Refusé' } }));
      expect(component.schedule()?.existingAppointments[0].appointmentDate).toBe('2026-10-01');

      const pending = sendReschedule();
      component.onPatientPicked({ id: 'p-2' } as PatientResponse);
      pending.next({});
      expect(component.schedule()).toBeNull();
    });

    // Third review of #1809: another patient picked and the first come back to before the answer.
    for (const generated of ['before', 'after'] as const) {
      it(`a reschedule that ends after another patient was picked and the first come back to moves the visit in the schedule generated ${generated} the answer`, () => {
        generateFor(schedule());
        const pending = sendReschedule();
        component.closeReschedule();
        component.onPatientPicked({ id: 'p-2' } as PatientResponse);
        // Back to the first patient; her schedule is read as it was before the save.
        const read = new Subject<PrenatalScheduleResponse>();
        service.schedule.and.returnValue(read);
        component.onPatientPicked({ id: 'p-1' } as PatientResponse);
        component.lmpDate = '2026-05-10';
        component.generate();
        if (generated === 'before') read.next(schedule());
        // The schedule as the server has it once the visit is moved.
        service.schedule.and.returnValue(of(movedSchedule()));

        pending.next({});
        // The read asked before the save answers last, with the visit where it was.
        if (generated === 'after') read.next(schedule());

        const row = component.schedule()?.existingAppointments[0];
        expect([row?.appointmentDate, row?.startTime]).toEqual(['2026-10-08', '10:30']);
        expect(component.generating()).toBeFalse();
      });
    }

    // Fourth review of #1809: the tab left and come back to (another component) before the answer.
    for (const generated of ['before', 'after'] as const) {
      it(`a reschedule that ends after the tab was left and opened again shows the visit moved in the schedule generated ${generated} the answer there`, () => {
        generateFor(schedule());
        const pending = sendReschedule();
        fixture.destroy();
        const again = TestBed.createComponent(PrenatalTabComponent);
        const tab = again.componentInstance;
        again.detectChanges();
        const read = new Subject<PrenatalScheduleResponse>();
        service.schedule.and.returnValue(read);
        tab.onPatientPicked({ id: 'p-1' } as PatientResponse);
        tab.lmpDate = '2026-05-10';
        tab.generate();
        if (generated === 'before') read.next(schedule());
        service.schedule.and.returnValue(of(movedSchedule()));

        pending.next({});
        if (generated === 'after') read.next(schedule());

        const row = tab.schedule()?.existingAppointments[0];
        expect([row?.appointmentDate, row?.startTime]).toEqual(['2026-10-08', '10:30']);
        expect(tab.generating()).toBeFalse();
      });
    }

    it('a visit moved for one patient reads nothing again in a tab that shows another', () => {
      generateFor(schedule());
      const pending = sendReschedule();
      fixture.destroy();
      const again = TestBed.createComponent(PrenatalTabComponent);
      const tab = again.componentInstance;
      again.detectChanges();
      service.schedule.and.returnValue(of(schedule({ patientId: 'p-2' })));
      tab.onPatientPicked({ id: 'p-2' } as PatientResponse);
      tab.lmpDate = '2026-05-10';
      tab.generate();
      const readsBefore = service.schedule.calls.count();

      pending.next({});

      expect(service.schedule.calls.count()).toBe(readsBefore);
    });

    it('a reschedule that fails after another patient was picked and the first come back to moves nothing', () => {
      generateFor(schedule());
      const pending = sendReschedule();
      component.onPatientPicked({ id: 'p-2' } as PatientResponse);
      generateFor(schedule());

      pending.error(new HttpErrorResponse({ status: 400, error: { message: 'Refusé' } }));

      expect(component.schedule()?.existingAppointments[0].appointmentDate).toBe('2026-10-01');
    });

    it('a reschedule that ends in place still moves the visit and closes its dialog', () => {
      generateFor(schedule());
      const pending = sendReschedule();

      pending.next({});

      expect(component.showRescheduleModal()).toBeFalse();
      expect(component.rescheduleBusy()).toBeFalse();
      expect(component.schedule()?.existingAppointments[0].appointmentDate).toBe('2026-10-08');
      expect(toast.success).toHaveBeenCalledWith('Rendez-vous reprogrammé');
      expect(toast.info).not.toHaveBeenCalled();
    });

    it('a reminder that ends after the tab was left is said in one sentence', () => {
      generateFor(schedule());
      const pending = new Subject<unknown>();
      service.sendReminder.and.returnValue(pending as never);
      component.openReminder(visit());
      component.submitReminder();
      fixture.destroy();

      pending.next({});

      expect(toast.success).not.toHaveBeenCalled();
      expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
    });

    for (const ending of ['answers', 'fails'] as const) {
      it(`a schedule asked for one patient that ${ending} after another was picked is not shown under her`, () => {
        const pending = new Subject<PrenatalScheduleResponse>();
        service.schedule.and.returnValue(pending);
        component.onPatientPicked({ id: 'p-1' } as PatientResponse);
        component.lmpDate = '2026-05-10';
        component.generate();
        expect(component.generating()).toBeTrue();

        component.onPatientPicked({ id: 'p-2' } as PatientResponse);
        expect(component.generating()).toBeFalse();
        if (ending === 'answers') pending.next(schedule());
        else pending.error(new HttpErrorResponse({ status: 400, error: { message: 'Refusé' } }));

        expect(component.schedule()).toBeNull();
        expect(toast.error).not.toHaveBeenCalled();
      });
    }
  });
});

describe('PrenatalTabComponent: the front desk (RCPT-CLIN)', () => {
  function create(roles: string[]) {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({
      imports: [PrenatalTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        {
          provide: PrenatalService,
          useValue: jasmine.createSpyObj('PrenatalService', ['schedule']),
        },
        {
          provide: AuthService,
          useValue: jasmine.createSpyObj('AuthService', ['getHospitalId', 'getUserProfile']),
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        {
          provide: RoleContextService,
          useValue: roleContextStub({ superAdmin: false, hospitalId: 'h-1', roles }),
        },
      ],
    });
    const fixture = TestBed.createComponent(PrenatalTabComponent);
    fixture.detectChanges();
    return fixture;
  }

  it('hides the high-risk flag from a receptionist and keeps it for a midwife', () => {
    expect(create(['ROLE_RECEPTIONIST']).componentInstance.frontDeskOnly()).toBeTrue();
    expect(create(['ROLE_MIDWIFE']).componentInstance.frontDeskOnly()).toBeFalse();
  });

  describe('QA R117-I-07: the last menstrual period of the maternal history', () => {
    const recent = (): string => {
      const day = new Date();
      day.setDate(day.getDate() - 90);
      return day.toISOString().slice(0, 10);
    };

    function pick(roles: string[], history: unknown, typed = '') {
      const fixture = create(roles);
      const tab = fixture.componentInstance;
      if (typed) tab.onLmpTyped(typed);
      const http = TestBed.inject(HttpTestingController);
      tab.onPatientPicked({ id: 'p-1' } as PatientResponse);
      const calls = http.match((r) => r.url.includes('/patient/p-1/current'));
      calls.forEach((call) => call.flush(history as never));
      fixture.detectChanges();
      return { fixture, tab, calls };
    }

    it('is proposed for the schedule, says where it comes from, and goes with the patient', () => {
      const lmp = recent();
      const { fixture, tab } = pick(['ROLE_MIDWIFE'], {
        menstrualHistory: { lastMenstrualPeriod: lmp },
      });
      const hint = () =>
        (fixture.nativeElement as HTMLElement).querySelector('[data-testid="pn-lmp-from-history"]');
      expect(tab.lmpDate).toBe(lmp);
      expect(hint()).not.toBeNull();

      tab.onPatientPicked(null);
      fixture.detectChanges();
      expect(tab.lmpDate).toBe('');
      expect(hint()).toBeNull();
    });

    it('never replaces a date already typed, and is not asked for by the front desk', () => {
      const history = { menstrualHistory: { lastMenstrualPeriod: recent() } };
      expect(pick(['ROLE_MIDWIFE'], history, '2026-05-10').tab.lmpDate).toBe('2026-05-10');
      TestBed.resetTestingModule();
      const desk = pick(['ROLE_RECEPTIONIST'], history);
      expect(desk.calls.length).toBe(0);
      expect(desk.tab.lmpDate).toBe('');
    });
  });
});
