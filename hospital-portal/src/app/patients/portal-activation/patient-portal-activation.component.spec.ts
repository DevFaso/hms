import {
  ComponentFixture,
  TestBed,
  discardPeriodicTasks,
  fakeAsync,
  tick,
} from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { Subject, of, throwError } from 'rxjs';

import {
  PatientPortalActivationComponent,
  RESEND_COOLDOWN_MS,
  SMS_MAX_POLLS,
  SMS_POLL_MS,
  cooldownClock,
} from './patient-portal-activation.component';
import { PatientService, PortalActivationSmsStatus } from '../../services/patient.service';
import { ToastService } from '../../core/toast.service';
import { NotificationDeliveryStatus } from '../../shared/delivery-warnings';

/** QA r70 D3206: the desk hands over a patient's portal activation code. */
describe('PatientPortalActivationComponent', () => {
  let fixture: ComponentFixture<PatientPortalActivationComponent>;
  let patients: jasmine.SpyObj<PatientService>;
  let toast: jasmine.SpyObj<ToastService>;

  beforeEach(async () => {
    patients = jasmine.createSpyObj<PatientService>('PatientService', [
      'revealPortalActivationCode',
      'resendPortalActivation',
      'getPortalActivationSmsStatus',
    ]);
    patients.getPortalActivationSmsStatus.and.returnValue(of(null));
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'warning', 'error']);
    await TestBed.configureTestingModule({
      imports: [PatientPortalActivationComponent, TranslateModule.forRoot()],
      providers: [
        { provide: PatientService, useValue: patients },
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-1');
    fixture.detectChanges();
  });

  const el = () => fixture.nativeElement as HTMLElement;
  const click = (id: string) => {
    (el().querySelector(`[data-testid="${id}"]`) as HTMLButtonElement).click();
    fixture.detectChanges();
  };

  it('shows the code the server hands over', () => {
    patients.revealPortalActivationCode.and.returnValue(
      of({ assignmentId: 'a-1', confirmationCode: '123456', expiresAt: '2026-11-24T10:00:00' }),
    );
    click('portal-activation-show');
    expect(patients.revealPortalActivationCode).toHaveBeenCalledOnceWith('p-1');
    expect(el().querySelector('[data-testid="portal-activation-code"]')?.textContent).toContain(
      '123456',
    );
  });

  it('says why the server refused, never shows a code', () => {
    patients.revealPortalActivationCode.and.returnValue(
      throwError(
        () => new HttpErrorResponse({ status: 404, error: { message: 'Aucune invitation' } }),
      ),
    );
    click('portal-activation-show');
    expect(el().querySelector('[data-testid="portal-activation-code"]')).toBeNull();
    expect(el().querySelector('[data-testid="portal-activation-error"]')).not.toBeNull();
  });

  it('re-sends, drops a shown code (it may have been replaced) and reports the delivery', () => {
    patients.revealPortalActivationCode.and.returnValue(
      of({ assignmentId: 'a-1', confirmationCode: '123456' }),
    );
    click('portal-activation-show');
    patients.resendPortalActivation.and.returnValue(
      of([
        { channel: 'SMS', purpose: 'ACTIVATION', outcome: 'RECIPIENT_NOT_ALLOWED' },
      ] as NotificationDeliveryStatus[]),
    );
    click('portal-activation-resend');
    expect(el().querySelector('[data-testid="portal-activation-code"]')).toBeNull();
    expect(toast.success).toHaveBeenCalled();
    expect(toast.warning).toHaveBeenCalled();
  });

  // QA D4712: the operator accepting the SMS is not the phone receiving it.
  const status = (over: Partial<PortalActivationSmsStatus>): PortalActivationSmsStatus => ({
    state: 'ACCEPTED',
    acceptedAt: '2026-11-28T10:00:00',
    recipient: '+226*****56',
    receiptsTracked: true,
    unconfirmed: false,
    awaiting: false,
    ...over,
  });
  const reload = (s: PortalActivationSmsStatus | null) => {
    patients.getPortalActivationSmsStatus.and.returnValue(of(s));
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-2');
    fixture.detectChanges();
  };
  it('does not offer handover before the first status response', () => {
    const pending = new Subject<PortalActivationSmsStatus>();
    patients.getPortalActivationSmsStatus.and.returnValue(pending);
    fixture.componentRef.setInput('patientId', 'p-loading');
    fixture.detectChanges();
    expect(el().querySelector('button')).toBeNull();
    pending.next(status({ invitationConfirmed: true }));
    fixture.detectChanges();
    expect(el().querySelector('button')).toBeNull();
  });

  it('hides handover and resend once confirmed, even with an undelivered SMS', () => {
    reload(status({ invitationConfirmed: true, unconfirmed: true }));
    expect(el().querySelector('[data-testid="portal-activation-confirmed"]')).not.toBeNull();
    expect(el().querySelector('button, code, .portal-activation-sms')).toBeNull();
  });
  const text = (id: string) =>
    el().querySelector(`[data-testid="${id}"]`)?.textContent?.trim() ?? null;

  it('QA D4712: shows nothing about the SMS when none was tracked', () => {
    expect(patients.getPortalActivationSmsStatus).toHaveBeenCalledWith('p-1');
    expect(el().querySelector('[data-testid="portal-activation-sms"]')).toBeNull();
  });

  it('QA D4712: says plainly when the phone has not confirmed, and points to the code', () => {
    reload(status({ state: 'DELIVERED_TO_NETWORK', unconfirmed: true }));
    expect(text('portal-activation-sms-advice')).toBe('PORTAL_ACTIVATION.SMS.UNCONFIRMED');
    expect(el().querySelector('.portal-activation-sms-warn')).not.toBeNull();
  });

  it('QA D4712: a server without receipts says « non confirmé », not « sent »', () => {
    reload(status({ state: 'NO_RECEIPT', receiptsTracked: false, unconfirmed: true }));
    expect(text('portal-activation-sms-advice')).toBe('PORTAL_ACTIVATION.SMS.UNTRACKED');
  });

  it('QA D4712: delivered and failed say so', () => {
    reload(status({ state: 'DELIVERED_TO_TERMINAL' }));
    expect(text('portal-activation-sms-advice')).toBe('PORTAL_ACTIVATION.SMS.DELIVERED');
    expect(el().querySelector('.portal-activation-sms-ok')).not.toBeNull();
    reload(status({ state: 'DELIVERY_IMPOSSIBLE', unconfirmed: true }));
    expect(text('portal-activation-sms-advice')).toBe('PORTAL_ACTIVATION.SMS.FAILED');
  });

  it('QA D4712: never shows a phone number in full', () => {
    reload(status({ awaiting: true }));
    expect(text('portal-activation-sms-advice')).toBe('PORTAL_ACTIVATION.SMS.AWAITING');
    expect(el().textContent).not.toMatch(/\d{6,}/);
  });

  it('QA D4712: follows a tracked SMS until its receipt lands, then stops', fakeAsync(() => {
    patients.getPortalActivationSmsStatus.and.returnValues(
      of(status({ awaiting: true })),
      of(status({ state: 'DELIVERED_TO_TERMINAL' })),
    );
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-3');
    fixture.detectChanges();
    expect(text('portal-activation-sms-advice')).toBe('PORTAL_ACTIVATION.SMS.AWAITING');

    tick(SMS_POLL_MS);
    fixture.detectChanges();
    expect(text('portal-activation-sms-advice')).toBe('PORTAL_ACTIVATION.SMS.DELIVERED');
    const calls = patients.getPortalActivationSmsStatus.calls.count();
    tick(SMS_POLL_MS * 3);
    expect(patients.getPortalActivationSmsStatus.calls.count()).toBe(calls);
    discardPeriodicTasks();
  }));

  it('QA D4712: asks a bounded number of times when no receipt ever comes', fakeAsync(() => {
    patients.getPortalActivationSmsStatus.and.returnValue(of(status({ awaiting: true })));
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-4');
    fixture.detectChanges();
    const before = patients.getPortalActivationSmsStatus.calls.count();
    tick(SMS_POLL_MS * (SMS_MAX_POLLS + 5));
    expect(patients.getPortalActivationSmsStatus.calls.count() - before).toBe(SMS_MAX_POLLS);
  }));

  it('QA D4712: a read still in flight when the card closes schedules nothing', fakeAsync(() => {
    const inFlight = new Subject<PortalActivationSmsStatus | null>();
    patients.getPortalActivationSmsStatus.and.returnValue(inFlight);
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-5');
    fixture.detectChanges();
    tick();
    const before = patients.getPortalActivationSmsStatus.calls.count();
    expect(patients.getPortalActivationSmsStatus).toHaveBeenCalledWith('p-5');

    fixture.destroy();
    inFlight.next(status({ awaiting: true }));
    tick(SMS_POLL_MS * (SMS_MAX_POLLS + 1));

    expect(patients.getPortalActivationSmsStatus.calls.count()).toBe(before);
  }));

  it('QA D4712: a newer read cancels the one in flight, so polls never double up', fakeAsync(() => {
    const first = new Subject<PortalActivationSmsStatus | null>();
    patients.getPortalActivationSmsStatus.and.returnValues(of(status({ awaiting: true })), first);
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-7');
    fixture.detectChanges();
    tick(SMS_POLL_MS);
    // The re-send starts a new read while a poll is still in flight.
    patients.resendPortalActivation.and.returnValue(
      of([
        { channel: 'SMS', purpose: 'ACTIVATION', outcome: 'SENT' },
      ] as NotificationDeliveryStatus[]),
    );
    patients.getPortalActivationSmsStatus.and.returnValue(
      of(status({ state: 'DELIVERED_TO_TERMINAL' })),
    );
    click('portal-activation-resend');
    const afterResend = patients.getPortalActivationSmsStatus.calls.count();

    // The stale first read lands late: it must not start a second polling chain.
    first.next(status({ awaiting: true }));
    tick(SMS_POLL_MS * (SMS_MAX_POLLS + 1));

    expect(patients.getPortalActivationSmsStatus.calls.count()).toBe(afterResend);
    discardPeriodicTasks();
  }));

  it('QA D4712: a poll timer pending when the card closes never fires', fakeAsync(() => {
    patients.getPortalActivationSmsStatus.and.returnValue(of(status({ awaiting: true })));
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-6');
    fixture.detectChanges();
    tick();
    const before = patients.getPortalActivationSmsStatus.calls.count();
    expect(patients.getPortalActivationSmsStatus).toHaveBeenCalledWith('p-6');

    fixture.destroy();
    tick(SMS_POLL_MS * (SMS_MAX_POLLS + 1));

    expect(patients.getPortalActivationSmsStatus.calls.count()).toBe(before);
  }));

  it('QA D4712: a re-send reads the new SMS state', () => {
    patients.resendPortalActivation.and.returnValue(
      of([
        { channel: 'SMS', purpose: 'ACTIVATION', outcome: 'SENT' },
      ] as NotificationDeliveryStatus[]),
    );
    patients.getPortalActivationSmsStatus.and.returnValue(of(status({ unconfirmed: true })));
    click('portal-activation-resend');
    expect(patients.getPortalActivationSmsStatus).toHaveBeenCalledTimes(2);
    expect(text('portal-activation-sms-advice')).toBe('PORTAL_ACTIVATION.SMS.UNCONFIRMED');
  });

  // QA Low 2026-12-16: the SMS advice already says to show the code; HELP said it a second time.
  it('says to show the code once: no HELP under an advice that already says it', () => {
    for (const over of [
      { unconfirmed: true },
      { unconfirmed: true, receiptsTracked: false },
      { state: 'DELIVERY_IMPOSSIBLE' },
    ]) {
      reload(status(over));
      expect(el().querySelector('[data-testid="portal-activation-help"]'))
        .withContext(JSON.stringify(over))
        .toBeNull();
    }
    // An advice that does not say it (still waiting), and no SMS at all, keep HELP.
    reload(status({ awaiting: true }));
    expect(el().querySelector('[data-testid="portal-activation-help"]')).not.toBeNull();
    reload(null);
    expect(el().querySelector('[data-testid="portal-activation-help"]')).not.toBeNull();
  });

  // QA Low 2026-12-16: « Renvoyer l'activation » stayed enabled through the server's cooldown.
  describe('re-send cooldown', () => {
    const resendButton = () =>
      el().querySelector('[data-testid="portal-activation-resend"]') as HTMLButtonElement;
    const wait = () =>
      el().querySelector('[data-testid="portal-activation-resend-wait"]')?.textContent?.trim();
    const naiveUtc = (ms: number) => new Date(ms).toISOString().slice(0, 19);

    beforeEach(() => {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('fr', {
        PORTAL_ACTIVATION: { RESEND_WAIT: 'Vous pourrez renvoyer l’activation dans {{time}}.' },
      });
      translate.use('fr');
    });

    it('formats the remaining time as mm:ss, both padded', () => {
      expect(cooldownClock(RESEND_COOLDOWN_MS)).toBe('05:00');
      expect(cooldownClock(64_000)).toBe('01:04');
      expect(cooldownClock(7_000)).toBe('00:07');
      expect(cooldownClock(0)).toBe('00:00');
    });

    it('disables the button after a re-send and counts down, live, until the server accepts again', fakeAsync(() => {
      patients.resendPortalActivation.and.returnValue(
        of([
          { channel: 'EMAIL', purpose: 'ACTIVATION', outcome: 'SENT' },
        ] as NotificationDeliveryStatus[]),
      );
      patients.getPortalActivationSmsStatus.and.returnValue(of(null));
      click('portal-activation-resend');
      expect(resendButton().disabled).toBeTrue();
      expect(wait()).toBe('Vous pourrez renvoyer l’activation dans 05:00.');

      tick(1000);
      fixture.detectChanges();
      expect(wait()).toBe('Vous pourrez renvoyer l’activation dans 04:59.');

      // A click meanwhile sends nothing.
      resendButton().click();
      expect(patients.resendPortalActivation).toHaveBeenCalledTimes(1);

      tick(RESEND_COOLDOWN_MS - 1000);
      fixture.detectChanges();
      expect(resendButton().disabled).toBeFalse();
      expect(wait()).toBeUndefined();
      discardPeriodicTasks();
    }));

    it('counts the cooldown from the SMS the operator accepted', fakeAsync(() => {
      reload(status({ acceptedAt: naiveUtc(Date.now() - 2 * 60_000) }));
      expect(resendButton().disabled).toBeTrue();
      expect(wait()).toBe('Vous pourrez renvoyer l’activation dans 03:00.');
      tick(3 * 60_000);
      fixture.detectChanges();
      expect(resendButton().disabled).toBeFalse();
      discardPeriodicTasks();
    }));

    it('leaves the button enabled when the last SMS is older than the cooldown', () => {
      reload(status({ acceptedAt: naiveUtc(Date.now() - RESEND_COOLDOWN_MS - 60_000) }));
      expect(resendButton().disabled).toBeFalse();
      expect(wait()).toBeUndefined();
    });
  });
});
