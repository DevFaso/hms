import {
  ComponentFixture,
  TestBed,
  discardPeriodicTasks,
  fakeAsync,
  tick,
} from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { TranslateService } from '@ngx-translate/core';
import { Subject, of, throwError } from 'rxjs';

import {
  PatientPortalActivationComponent,
  RESEND_COOLDOWN_MS,
  SMS_MAX_POLLS,
  SMS_POLL_MS,
  cooldownClock,
} from './patient-portal-activation.component';
import {
  PatientService,
  PortalActivationSmsStatus,
  PortalActivationState,
} from '../../services/patient.service';
import { ToastService } from '../../core/toast.service';
import { NotificationDeliveryStatus } from '../../shared/delivery-warnings';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/** QA r70 D3206: the desk hands over a patient's portal activation code. */
describe('PatientPortalActivationComponent', () => {
  let fixture: ComponentFixture<PatientPortalActivationComponent>;
  let patients: jasmine.SpyObj<PatientService>;
  let toast: jasmine.SpyObj<ToastService>;

  /** QA R108-01: a pending invitation whose two desk actions the server takes, with its latest SMS. */
  const pending = (
    sms: PortalActivationSmsStatus | null,
    availableActions: PortalActivationState['availableActions'] = [
      'REVEAL_CODE',
      'RESEND_ACTIVATION',
    ],
  ): PortalActivationState => ({ invitation: 'PENDING', availableActions, sms });

  beforeEach(async () => {
    patients = jasmine.createSpyObj<PatientService>('PatientService', [
      'revealPortalActivationCode',
      'resendPortalActivation',
      'getPortalActivationState',
    ]);
    patients.getPortalActivationState.and.returnValue(of(pending(null)));
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'warning', 'error']);
    await TestBed.configureTestingModule({
      imports: [PatientPortalActivationComponent, TranslateTestingModule.forRoot()],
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

  // Review of #1711: a code on screen never outlives the server's REVEAL_CODE, whichever answer lands first.
  const refresh = () => {
    (
      fixture.componentInstance as unknown as { loadState(id: string, polls: number): void }
    ).loadState('p-1', 0);
    fixture.detectChanges();
  };
  const shownCode = () => el().querySelector('[data-testid="portal-activation-code"]');
  const aCode = {
    assignmentId: 'a-1',
    confirmationCode: '123456',
    expiresAt: '2026-11-24T10:00:00',
  };

  it('drops a shown code when a refreshed state no longer lets it be shown', () => {
    patients.revealPortalActivationCode.and.returnValue(of(aCode));
    click('portal-activation-show');
    expect(shownCode()).not.toBeNull();
    patients.getPortalActivationState.and.returnValue(of(pending(null, ['RESEND_ACTIVATION'])));
    refresh();
    expect(shownCode()).toBeNull();
  });

  it('does not show a reveal that lands after the state withdrew REVEAL_CODE', () => {
    const late = new Subject<typeof aCode>();
    patients.revealPortalActivationCode.and.returnValue(late);
    click('portal-activation-show');
    patients.getPortalActivationState.and.returnValue(of(pending(null, ['RESEND_ACTIVATION'])));
    refresh();
    late.next(aCode);
    late.complete();
    fixture.detectChanges();
    expect(shownCode()).toBeNull();
  });

  it('drops a shown code when the state cannot be read', () => {
    patients.revealPortalActivationCode.and.returnValue(of(aCode));
    click('portal-activation-show');
    patients.getPortalActivationState.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 500 })),
    );
    refresh();
    expect(shownCode()).toBeNull();
  });

  it('never tells the desk to show a code the server does not offer', () => {
    patients.getPortalActivationState.and.returnValue(
      of(
        pending(
          {
            state: 'ACCEPTED',
            acceptedAt: '2026-11-28T10:00:00',
            recipient: '+226*****56',
            receiptsTracked: true,
            unconfirmed: true,
            awaiting: false,
          },
          ['RESEND_ACTIVATION'],
        ),
      ),
    );
    refresh();
    const advice =
      el().querySelector('[data-testid="portal-activation-sms-advice"]')?.textContent ?? '';
    expect(advice).toContain('PORTAL_ACTIVATION.SMS.NOT_CONFIRMED_NO_CODE');
    expect(el().querySelector('[data-testid="portal-activation-show"]')).toBeNull();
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
    patients.getPortalActivationState.and.returnValue(of(pending(s)));
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-2');
    fixture.detectChanges();
  };
  it('does not offer handover before the first status response', () => {
    const inFlight = new Subject<PortalActivationState>();
    patients.getPortalActivationState.and.returnValue(inFlight);
    fixture.componentRef.setInput('patientId', 'p-loading');
    fixture.detectChanges();
    expect(el().querySelector('button')).toBeNull();
    inFlight.next(pending(status({ invitationConfirmed: true })));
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
    expect(patients.getPortalActivationState).toHaveBeenCalledWith('p-1');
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
    patients.getPortalActivationState.and.returnValues(
      of(pending(status({ awaiting: true }))),
      of(pending(status({ state: 'DELIVERED_TO_TERMINAL' }))),
    );
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-3');
    fixture.detectChanges();
    expect(text('portal-activation-sms-advice')).toBe('PORTAL_ACTIVATION.SMS.AWAITING');

    tick(SMS_POLL_MS);
    fixture.detectChanges();
    expect(text('portal-activation-sms-advice')).toBe('PORTAL_ACTIVATION.SMS.DELIVERED');
    const calls = patients.getPortalActivationState.calls.count();
    tick(SMS_POLL_MS * 3);
    expect(patients.getPortalActivationState.calls.count()).toBe(calls);
    discardPeriodicTasks();
  }));

  it('QA D4712: asks a bounded number of times when no receipt ever comes', fakeAsync(() => {
    patients.getPortalActivationState.and.returnValue(of(pending(status({ awaiting: true }))));
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-4');
    fixture.detectChanges();
    const before = patients.getPortalActivationState.calls.count();
    tick(SMS_POLL_MS * (SMS_MAX_POLLS + 5));
    expect(patients.getPortalActivationState.calls.count() - before).toBe(SMS_MAX_POLLS);
  }));

  it('QA D4712: a read still in flight when the card closes schedules nothing', fakeAsync(() => {
    const inFlight = new Subject<PortalActivationState>();
    patients.getPortalActivationState.and.returnValue(inFlight);
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-5');
    fixture.detectChanges();
    tick();
    const before = patients.getPortalActivationState.calls.count();
    expect(patients.getPortalActivationState).toHaveBeenCalledWith('p-5');

    fixture.destroy();
    inFlight.next(pending(status({ awaiting: true })));
    tick(SMS_POLL_MS * (SMS_MAX_POLLS + 1));

    expect(patients.getPortalActivationState.calls.count()).toBe(before);
  }));

  it('QA D4712: a newer read cancels the one in flight, so polls never double up', fakeAsync(() => {
    const first = new Subject<PortalActivationState>();
    patients.getPortalActivationState.and.returnValues(
      of(pending(status({ awaiting: true }))),
      first,
    );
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
    patients.getPortalActivationState.and.returnValue(
      of(pending(status({ state: 'DELIVERED_TO_TERMINAL' }))),
    );
    click('portal-activation-resend');
    const afterResend = patients.getPortalActivationState.calls.count();

    // The stale first read lands late: it must not start a second polling chain.
    first.next(pending(status({ awaiting: true })));
    tick(SMS_POLL_MS * (SMS_MAX_POLLS + 1));

    expect(patients.getPortalActivationState.calls.count()).toBe(afterResend);
    discardPeriodicTasks();
  }));

  it('QA D4712: a poll timer pending when the card closes never fires', fakeAsync(() => {
    patients.getPortalActivationState.and.returnValue(of(pending(status({ awaiting: true }))));
    fixture = TestBed.createComponent(PatientPortalActivationComponent);
    fixture.componentRef.setInput('patientId', 'p-6');
    fixture.detectChanges();
    tick();
    const before = patients.getPortalActivationState.calls.count();
    expect(patients.getPortalActivationState).toHaveBeenCalledWith('p-6');

    fixture.destroy();
    tick(SMS_POLL_MS * (SMS_MAX_POLLS + 1));

    expect(patients.getPortalActivationState.calls.count()).toBe(before);
  }));

  // Review of #1711 (Codex): the server keeps a code it replaced even when the SMS outcome is unknown.
  it('reads the state again after a re-send whose SMS outcome is unknown, keeping the warning', () => {
    patients.getPortalActivationState.and.returnValue(of(pending(null, ['RESEND_ACTIVATION'])));
    refresh();
    expect(el().querySelector('[data-testid="portal-activation-show"]')).toBeNull();
    patients.resendPortalActivation.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 422,
            error: { message: 'SMS outcome unknown: hand the code over at the desk.' },
          }),
      ),
    );
    patients.getPortalActivationState.and.returnValue(of(pending(null)));
    const before = patients.getPortalActivationState.calls.count();
    click('portal-activation-resend');
    expect(patients.getPortalActivationState.calls.count()).toBe(before + 1);
    expect(el().querySelector('[data-testid="portal-activation-show"]')).not.toBeNull();
    expect(
      (fixture.componentInstance as unknown as { error(): string | null }).error(),
    ).toBeTruthy();
  });

  it('QA D4712: a re-send reads the new SMS state', () => {
    patients.resendPortalActivation.and.returnValue(
      of([
        { channel: 'SMS', purpose: 'ACTIVATION', outcome: 'SENT' },
      ] as NotificationDeliveryStatus[]),
    );
    patients.getPortalActivationState.and.returnValue(of(pending(status({ unconfirmed: true }))));
    click('portal-activation-resend');
    expect(patients.getPortalActivationState).toHaveBeenCalledTimes(2);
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

  // QA R108-01: the buttons follow the server's availableActions, and no 404 on load.
  describe('R108-01: the server decides', () => {
    const load = (state: PortalActivationState) => {
      patients.getPortalActivationState.calls.reset();
      patients.getPortalActivationState.and.returnValue(of(state));
      fixture = TestBed.createComponent(PatientPortalActivationComponent);
      fixture.componentRef.setInput('patientId', 'p-r108');
      fixture.detectChanges();
    };
    const has = (id: string) => !!el().querySelector(`[data-testid="${id}"]`);

    it('a patient without an invitation here: says so, offers nothing, asks nothing more', fakeAsync(() => {
      load({ invitation: 'NONE', availableActions: [], sms: null });
      expect(has('portal-activation-none')).toBeTrue();
      expect(el().querySelector('button')).toBeNull();
      expect(has('portal-activation-help')).toBeFalse();
      tick(SMS_POLL_MS * (SMS_MAX_POLLS + 1));
      expect(patients.getPortalActivationState).toHaveBeenCalledOnceWith('p-r108');
    }));

    it('shows only the re-send when the code cannot be handed over (expired)', () => {
      load(pending(null, ['RESEND_ACTIVATION']));
      expect(has('portal-activation-show')).toBeFalse();
      expect(has('portal-activation-help')).toBeFalse();
      expect(has('portal-activation-resend')).toBeTrue();
      expect(has('portal-activation-no-action')).toBeFalse();
    });

    it('shows only the code when the server lists no re-send', () => {
      load(pending(null, ['REVEAL_CODE']));
      expect(has('portal-activation-show')).toBeTrue();
      expect(has('portal-activation-resend')).toBeFalse();
    });

    it('offers no button and says why when neither action is possible', () => {
      load(pending(status({ unconfirmed: true }), []));
      expect(el().querySelector('button')).toBeNull();
      expect(has('portal-activation-no-action')).toBeTrue();
      // Absent from the list (an older server): nothing offered either.
      load({ invitation: 'PENDING', sms: null });
      expect(el().querySelector('button')).toBeNull();
    });

    it('a confirmed invitation says so, whatever the SMS', () => {
      load({ invitation: 'CONFIRMED', availableActions: [], sms: null });
      expect(has('portal-activation-confirmed')).toBeTrue();
      expect(el().querySelector('button')).toBeNull();
    });

    it('a failed read offers nothing and says the state could not be read', () => {
      patients.getPortalActivationState.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 500 })),
      );
      fixture = TestBed.createComponent(PatientPortalActivationComponent);
      fixture.componentRef.setInput('patientId', 'p-r108-err');
      fixture.detectChanges();
      expect(el().querySelector('button')).toBeNull();
      expect(text('portal-activation-error')).toBe('PORTAL_ACTIVATION.STATE_FAILED');
    });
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
      patients.getPortalActivationState.and.returnValue(of(pending(null)));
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
