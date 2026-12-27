import {
  expectEmptySubmitRefusal,
  expectFieldsMarked,
  fieldErrorsResponse,
} from '../testing/form-refusal-behaviour';
import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';
import { AuthService } from '../auth/auth.service';
import {
  codeMailOutcome,
  LoginPreferencesComponent,
  maskEmail,
  phoneEnding,
} from './login-preferences.component';
import { LoginPreferencesService } from './login-preferences.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('LoginPreferencesComponent', () => {
  const state = {
    loginByEmail: false,
    loginByPhone: false,
    emailUnavailableReason: null,
    phoneUnavailableReason: null,
  };
  /** The normal answer of the e-mail code request: the mail is in the server's outbox. */
  const queued = {
    delivery: [
      {
        channel: 'EMAIL' as const,
        purpose: 'EMAIL_CHANGE_CODE' as const,
        outcome: 'QUEUED' as const,
      },
    ],
  };
  let service: jasmine.SpyObj<LoginPreferencesService>;
  let owner: string;
  beforeEach(async () => {
    owner = 'patient-a';
    service = jasmine.createSpyObj('LoginPreferencesService', [
      'read',
      'save',
      'requestEmail',
      'confirmEmail',
      'requestPhone',
      'confirmPhone',
    ]);
    service.read.and.returnValue(of(state));
    await TestBed.configureTestingModule({
      imports: [LoginPreferencesComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: LoginPreferencesService, useValue: service },
        { provide: AuthService, useValue: { getUserId: () => owner } },
      ],
    }).compileComponents();
  });
  it('keeps the switch off when a save is refused and shows the failure', async () => {
    const fixture = TestBed.createComponent(LoginPreferencesComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    service.save.and.returnValue(throwError(() => new Error('refused')));
    const input = fixture.nativeElement.querySelector('input[type=checkbox]') as HTMLInputElement;
    input.checked = true;
    fixture.componentInstance.choose({ target: input } as unknown as Event, true, false);
    await fixture.whenStable();
    fixture.detectChanges();
    expect(input.checked).toBeFalse();
    expect(fixture.nativeElement.querySelector('[role=alert]')).toBeTruthy();
    expect(service.save).toHaveBeenCalledOnceWith(true, false);
  });
  it('does not apply an old patients choices to a replacement session', async () => {
    const fixture = TestBed.createComponent(LoginPreferencesComponent);
    await fixture.componentInstance.load();
    owner = 'patient-b';
    await fixture.componentInstance.save(true, false);
    expect(service.save).not.toHaveBeenCalled();
    expect(fixture.componentInstance.state()).toBeNull();
  });
  it('verifies the contact without enabling its switch', async () => {
    const fixture = TestBed.createComponent(LoginPreferencesComponent);
    await fixture.componentInstance.load();
    service.requestEmail.and.returnValue(of(queued));
    service.confirmEmail.and.returnValue(of({}));
    fixture.componentInstance.password = 'fictional-password';
    await fixture.componentInstance.verifyEmail();
    expect(fixture.componentInstance.password).toBe('');
    expect(fixture.componentInstance.emailPending).toBeTrue();
    fixture.componentInstance.emailCode = '123456';
    await fixture.componentInstance.verifyEmail();
    expect(service.confirmEmail).toHaveBeenCalledWith('123456');
    expect(service.save).not.toHaveBeenCalled();
    expect(fixture.componentInstance.state()?.loginByEmail).toBeFalse();
  });
  it('names the blank email password and sends no verification request', async () => {
    service.read.and.returnValue(of({ ...state, emailUnavailableReason: 'UNVERIFIED' }));
    const fixture = TestBed.createComponent(LoginPreferencesComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="login-email-verify"]',
      sent: service.requestEmail,
    });
    fixture.nativeElement.remove();
  });
  it('names the blank phone code and sends no confirmation', async () => {
    service.read.and.returnValue(of({ ...state, phoneUnavailableReason: 'UNVERIFIED' }));
    const fixture = TestBed.createComponent(LoginPreferencesComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.componentInstance.phoneChallenge = 'challenge';
    fixture.detectChanges();
    expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="login-phone-confirm"]',
      sent: service.confirmPhone,
    });
    fixture.nativeElement.remove();
  });
  it('names the blank email code and sends no confirmation', async () => {
    service.read.and.returnValue(of({ ...state, emailUnavailableReason: 'UNVERIFIED' }));
    const fixture = TestBed.createComponent(LoginPreferencesComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.componentInstance.emailPending = true;
    fixture.detectChanges();
    expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="login-email-confirm"]',
      sent: service.confirmEmail,
    });
    fixture.nativeElement.remove();
  });
  it('marks the email code with the servers refusal', async () => {
    service.read.and.returnValue(of({ ...state, emailUnavailableReason: 'UNVERIFIED' }));
    service.confirmEmail.and.returnValue(
      throwError(() => fieldErrorsResponse({ code: 'Invalid code' })),
    );
    const fixture = TestBed.createComponent(LoginPreferencesComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.componentInstance.emailPending = true;
    fixture.componentInstance.emailCode = '123456';
    fixture.detectChanges();
    await fixture.componentInstance.verifyEmail();
    fixture.detectChanges();
    expectFieldsMarked(fixture, { 'login-choice-email-code': 'Invalid code' });
    fixture.nativeElement.remove();
  });

  describe('says where the code goes and what each step does', () => {
    async function render(
      reasons: { email?: 'UNVERIFIED'; phone?: 'UNVERIFIED' },
      contacts: { email?: string | null; phone?: string | null } = {
        email: 'fatou.test@example.org',
        phone: '+226 70 00 00 45',
      },
    ) {
      service.read.and.returnValue(
        of({
          ...state,
          emailUnavailableReason: reasons.email ?? null,
          phoneUnavailableReason: reasons.phone ?? null,
        }),
      );
      const fixture = TestBed.createComponent(LoginPreferencesComponent);
      fixture.componentRef.setInput('email', contacts.email);
      fixture.componentRef.setInput('phone', contacts.phone);
      document.body.appendChild(fixture.nativeElement);
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      const settle = async () => {
        fixture.detectChanges();
        await fixture.whenStable();
        fixture.detectChanges();
      };
      const text = (testId: string) =>
        el.querySelector(`[data-testid="${testId}"]`)?.textContent?.trim() ?? null;
      return { fixture, el, settle, text };
    }
    afterEach(() =>
      document.querySelectorAll('app-login-preferences, [ng-version]').forEach((n) => n.remove()),
    );

    it('masks the address and the number', () => {
      expect(maskEmail(' fatou.test@example.org ')).toBe('f•••@example.org');
      expect(maskEmail('not-an-address')).toBeNull();
      expect(maskEmail('@example.org')).toBeNull();
      expect(maskEmail(null)).toBeNull();
      expect(phoneEnding('+226 70 00 00 45')).toBe('45');
      expect(phoneEnding('12')).toBeNull();
      expect(phoneEnding(undefined)).toBeNull();
    });

    it('names the phone destination before sending, never the whole number', async () => {
      const { el, text } = await render({ phone: 'UNVERIFIED' });
      expect(text('login-phone-destination')).toBe('LOGIN_CHOICES.PHONE_DESTINATION');
      expect(el.textContent).not.toContain('70 00 00');
      expect(el.textContent).not.toContain('7000');
      expect(text('login-phone-verify')).toBe('LOGIN_CHOICES.SEND_PHONE_CODE');
      expect(el.querySelector('[data-testid="login-phone-confirm"]')).toBeNull();
      expect(el.querySelector('#login-choice-phone-code')).toBeNull();
      expect(text('login-phone-sent')).toBe('');
      expect(el.textContent).toContain('LOGIN_CHOICES.CHANGE_PHONE');
    });

    it('falls back to a general sentence when the page has no number to show', async () => {
      const { text } = await render({ phone: 'UNVERIFIED', email: 'UNVERIFIED' }, {});
      expect(text('login-phone-destination')).toBe('LOGIN_CHOICES.PHONE_DESTINATION_ACCOUNT');
      expect(text('login-email-destination')).toBe('LOGIN_CHOICES.EMAIL_DESTINATION_ACCOUNT');
    });

    it('announces the sent SMS, swaps to a confirm button and shows no error yet', async () => {
      const { el, settle, text } = await render({ phone: 'UNVERIFIED' });
      service.requestPhone.and.returnValue(of({ challengeId: 'challenge-1' }));
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      expect(service.requestPhone).toHaveBeenCalledTimes(1);
      const status = el.querySelector('[data-testid="login-phone-sent"]')!;
      expect(status.getAttribute('role')).toBe('status');
      expect(status.textContent?.trim()).toBe('LOGIN_CHOICES.PHONE_CODE_SENT');
      expect(el.querySelector('[data-testid="login-phone-verify"]')).toBeNull();
      expect(text('login-phone-confirm')).toBe('LOGIN_CHOICES.CONFIRM_CODE');
      const code = el.querySelector<HTMLInputElement>('#login-choice-phone-code')!;
      expect(code.getAttribute('aria-invalid')).not.toBe('true');
      expect(el.querySelector('[role="alert"]')).toBeNull();
      expect(document.activeElement).toBe(code);
      expect(el.textContent).toContain('LOGIN_CHOICES.RESEND_HINT');
    });

    it('shows what the server said of the SMS in place of a plain "sent"', async () => {
      const { el, settle, text } = await render({ phone: 'UNVERIFIED' });
      service.requestPhone.and.returnValue(
        of({ challengeId: 'challenge-1', deliveryMessage: 'Envoi non confirmé' }),
      );
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      expect(text('login-phone-sent')).toBe('Envoi non confirmé');
    });

    it('goes back to the send step on Cancel so a new code can be asked for', async () => {
      const { el, settle, text } = await render({ phone: 'UNVERIFIED' });
      service.requestPhone.and.returnValue(of({ challengeId: 'challenge-1' }));
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      const cancel = el.querySelector<HTMLButtonElement>('[data-testid="login-phone-cancel"]')!;
      expect(cancel.classList).toContain('btn-secondary');
      cancel.click();
      await settle();
      expect(text('login-phone-sent')).toBe('');
      const send = el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!;
      expect(send.classList).toContain('btn-primary');
      expect(document.activeElement).toBe(send);
      send.click();
      await settle();
      expect(service.requestPhone).toHaveBeenCalledTimes(2);
    });

    it('cancels one pending code without dropping the other', async () => {
      const { fixture, el, settle, text } = await render({
        phone: 'UNVERIFIED',
        email: 'UNVERIFIED',
      });
      service.requestPhone.and.returnValue(of({ challengeId: 'challenge-1' }));
      service.requestEmail.and.returnValue(of(queued));
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      fixture.componentInstance.password = 'fictional-password';
      await settle();
      el.querySelector<HTMLButtonElement>('[data-testid="login-email-verify"]')!.click();
      await settle();
      fixture.componentInstance.emailCode = '111111';
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-cancel"]')!.click();
      await settle();
      expect(fixture.componentInstance.phoneChallenge).toBeNull();
      expect(fixture.componentInstance.emailPending).toBeTrue();
      expect(fixture.componentInstance.emailCode).toBe('111111');
      expect(text('login-email-sent')).toBe('LOGIN_CHOICES.EMAIL_CODE_SENT');
      expect(document.activeElement).toBe(el.querySelector('#login-choice-sms-send'));
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      el.querySelector<HTMLButtonElement>('[data-testid="login-email-cancel"]')!.click();
      await settle();
      expect(fixture.componentInstance.emailPending).toBeFalse();
      expect(fixture.componentInstance.phoneChallenge).toBe('challenge-1');
      expect(text('login-phone-sent')).toBe('LOGIN_CHOICES.PHONE_CODE_SENT');
      expect(document.activeElement).toBe(el.querySelector('#login-choice-password'));
    });

    it('does not say sign-in can be switched on when the contact turned out shared', async () => {
      const { fixture, el, settle, text } = await render({ phone: 'UNVERIFIED' });
      service.requestPhone.and.returnValue(of({ challengeId: 'challenge-1' }));
      service.confirmPhone.and.returnValue(of(undefined));
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      fixture.componentInstance.phoneCode = '654321';
      await settle();
      service.read.and.returnValue(of({ ...state, phoneUnavailableReason: 'SHARED' as const }));
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-confirm"]')!.click();
      await settle();
      expect(text('login-choice-verified')).toBe('');
      expect(el.textContent).toContain('LOGIN_CHOICES.SHARED');
      expect(el.querySelector<HTMLInputElement>('#login-choice-toggle-sms')!.disabled).toBeTrue();
    });

    it('reads what became of the code mail from the delivery report', () => {
      const row = (
        outcome: 'QUEUED' | 'SENT' | 'FAILED' | 'NOT_CONFIGURED' | 'MOCKED' | 'UNKNOWN',
      ) => [{ channel: 'EMAIL' as const, purpose: 'EMAIL_CHANGE_CODE' as const, outcome }];
      expect(codeMailOutcome(row('QUEUED'))).toBe('SENT');
      expect(codeMailOutcome(row('SENT'))).toBe('SENT');
      expect(codeMailOutcome(row('FAILED'))).toBe('NOT_SENT');
      expect(codeMailOutcome(row('NOT_CONFIGURED'))).toBe('NOT_SENT');
      expect(codeMailOutcome(row('MOCKED'))).toBe('NOT_SENT');
      expect(codeMailOutcome(row('UNKNOWN'))).toBe('UNCONFIRMED');
      expect(codeMailOutcome([])).toBe('UNCONFIRMED');
      expect(codeMailOutcome(undefined)).toBe('UNCONFIRMED');
      // Another message's success says nothing about the code.
      expect(
        codeMailOutcome([{ channel: 'EMAIL', purpose: 'EMAIL_CHANGE_NOTICE', outcome: 'QUEUED' }]),
      ).toBe('UNCONFIRMED');
    });

    for (const outcome of ['FAILED', 'NOT_CONFIGURED'] as const) {
      it(`does not ask for a code the server says it did not mail (${outcome})`, async () => {
        const { fixture, el, settle, text } = await render({ email: 'UNVERIFIED' });
        service.requestEmail.and.returnValue(
          of({ delivery: [{ channel: 'EMAIL', purpose: 'EMAIL_CHANGE_CODE', outcome }] }),
        );
        fixture.componentInstance.password = 'fictional-password';
        await settle();
        el.querySelector<HTMLButtonElement>('[data-testid="login-email-verify"]')!.click();
        await settle();
        expect(service.requestEmail).toHaveBeenCalledTimes(1);
        expect(fixture.componentInstance.emailPending).toBeFalse();
        expect(text('login-email-sent')).toBe('');
        expect(el.textContent).not.toContain('LOGIN_CHOICES.EMAIL_CODE_SENT');
        expect(el.querySelector('#login-choice-email-code')).toBeNull();
        expect(el.querySelector('[data-testid="login-email-confirm"]')).toBeNull();
        const alert = el.querySelector('[data-testid="login-email-not-sent"]')!;
        expect(alert.getAttribute('role')).toBe('alert');
        expect(alert.textContent?.trim()).toBe('LOGIN_CHOICES.EMAIL_CODE_NOT_SENT');
        // Still on the send step, ready for another try.
        expect(text('login-email-verify')).toBe('LOGIN_CHOICES.SEND_EMAIL_CODE');
        expect(document.activeElement).toBe(el.querySelector('#login-choice-password'));
        // A later request that does go out clears the warning.
        service.requestEmail.and.returnValue(of(queued));
        fixture.componentInstance.password = 'fictional-password';
        await settle();
        el.querySelector<HTMLButtonElement>('[data-testid="login-email-verify"]')!.click();
        await settle();
        expect(el.querySelector('[data-testid="login-email-not-sent"]')).toBeNull();
        expect(text('login-email-sent')).toBe('LOGIN_CHOICES.EMAIL_CODE_SENT');
      });
    }

    it('says neither "sent" nor "failed" when the answer reports nothing about the code mail', async () => {
      const { fixture, el, settle, text } = await render({ email: 'UNVERIFIED' });
      service.requestEmail.and.returnValue(of({}));
      fixture.componentInstance.password = 'fictional-password';
      await settle();
      el.querySelector<HTMLButtonElement>('[data-testid="login-email-verify"]')!.click();
      await settle();
      expect(text('login-email-sent')).toBe('LOGIN_CHOICES.EMAIL_CODE_UNCONFIRMED');
      expect(el.querySelector('[data-testid="login-email-not-sent"]')).toBeNull();
      expect(el.querySelector('#login-choice-email-code')).not.toBeNull();
    });

    it('stays on the send step, with no "sent", when the SMS request is refused', async () => {
      const { fixture, el, settle, text } = await render({ phone: 'UNVERIFIED' });
      service.requestPhone.and.returnValue(throwError(() => new Error('provider refused')));
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      expect(fixture.componentInstance.phoneChallenge).toBeNull();
      expect(text('login-phone-sent')).toBe('');
      expect(el.querySelector('#login-choice-phone-code')).toBeNull();
      expect(el.querySelector('[role="alert"]')).not.toBeNull();
    });

    it('goes back to asking for a new SMS code when the server fails while confirming', async () => {
      const { fixture, el, settle, text } = await render({ phone: 'UNVERIFIED' });
      service.requestPhone.and.returnValue(of({ challengeId: 'challenge-1' }));
      service.confirmPhone.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 500 })),
      );
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      fixture.componentInstance.phoneCode = '654321';
      await settle();
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-confirm"]')!.click();
      await settle();
      // The code was read once by the server: typing it again could only be refused.
      expect(fixture.componentInstance.phoneChallenge).toBeNull();
      expect(el.querySelector('#login-choice-phone-code')).toBeNull();
      expect(text('login-phone-sent')).toBe('');
      const alert = el.querySelector('[data-testid="login-phone-code-spent"]')!;
      expect(alert.getAttribute('role')).toBe('alert');
      expect(alert.textContent?.trim()).toBe('LOGIN_CHOICES.PHONE_CODE_SPENT');
      expect(text('login-phone-verify')).toBe('LOGIN_CHOICES.SEND_PHONE_CODE');
      // A new request clears the warning and uses the new challenge.
      service.requestPhone.and.returnValue(of({ challengeId: 'challenge-2' }));
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      expect(el.querySelector('[data-testid="login-phone-code-spent"]')).toBeNull();
      expect(fixture.componentInstance.phoneChallenge).toBe('challenge-2');
    });

    it('keeps the code step when the server refuses the typed SMS code', async () => {
      const { fixture, el, settle } = await render({ phone: 'UNVERIFIED' });
      service.requestPhone.and.returnValue(of({ challengeId: 'challenge-1' }));
      service.confirmPhone.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 400 })),
      );
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      fixture.componentInstance.phoneCode = '000000';
      await settle();
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-confirm"]')!.click();
      await settle();
      expect(fixture.componentInstance.phoneChallenge).toBe('challenge-1');
      expect(el.querySelector('[data-testid="login-phone-code-spent"]')).toBeNull();
      expect(el.querySelector('#login-choice-phone-code')).not.toBeNull();
    });

    it('sends the code the patient typed with the challenge of the SMS', async () => {
      const { fixture, el, settle } = await render({ phone: 'UNVERIFIED' });
      service.requestPhone.and.returnValue(of({ challengeId: 'challenge-1' }));
      service.confirmPhone.and.returnValue(of(undefined));
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      fixture.componentInstance.phoneCode = '654321';
      await settle();
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-confirm"]')!.click();
      await settle();
      expect(service.confirmPhone).toHaveBeenCalledOnceWith('challenge-1', '654321');
      expect(fixture.componentInstance.phoneChallenge).toBeNull();
    });

    it('says the number is verified once the server no longer reports it unverified', async () => {
      const { fixture, el, settle, text } = await render({ phone: 'UNVERIFIED' });
      service.requestPhone.and.returnValue(of({ challengeId: 'challenge-1' }));
      service.confirmPhone.and.returnValue(of(undefined));
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-verify"]')!.click();
      await settle();
      expect(text('login-choice-verified')).toBe('');
      fixture.componentInstance.phoneCode = '654321';
      await settle();
      service.read.and.returnValue(of(state));
      el.querySelector<HTMLButtonElement>('[data-testid="login-phone-confirm"]')!.click();
      await settle();
      const done = el.querySelector('[data-testid="login-choice-verified"]')!;
      expect(done.getAttribute('role')).toBe('status');
      expect(done.textContent?.trim()).toBe('LOGIN_CHOICES.PHONE_VERIFIED');
      expect(el.querySelector('[data-testid="login-phone-form"]')).toBeNull();
      const toggle = el.querySelector<HTMLInputElement>('#login-choice-toggle-sms')!;
      expect(toggle.disabled).toBeFalse();
      expect(toggle.checked).toBeFalse();
      expect(document.activeElement).toBe(toggle);
      expect(service.save).not.toHaveBeenCalled();
    });

    it('names the masked address, asks the password, then announces the e-mail', async () => {
      const { fixture, el, settle, text } = await render({ email: 'UNVERIFIED' });
      expect(text('login-email-destination')).toBe('LOGIN_CHOICES.EMAIL_DESTINATION');
      expect(el.textContent).not.toContain('fatou.test');
      expect(text('login-email-verify')).toBe('LOGIN_CHOICES.SEND_EMAIL_CODE');
      expect(el.querySelector('#login-choice-password')?.getAttribute('aria-invalid')).not.toBe(
        'true',
      );
      expect(el.querySelector('[role="alert"]')).toBeNull();
      service.requestEmail.and.returnValue(of(queued));
      fixture.componentInstance.password = 'fictional-password';
      await settle();
      el.querySelector<HTMLButtonElement>('[data-testid="login-email-verify"]')!.click();
      await settle();
      expect(service.requestEmail).toHaveBeenCalledOnceWith('fictional-password');
      expect(text('login-email-sent')).toBe('LOGIN_CHOICES.EMAIL_CODE_SENT');
      expect(el.querySelector('#login-choice-password')).toBeNull();
      expect(text('login-email-confirm')).toBe('LOGIN_CHOICES.CONFIRM_CODE');
      const code = el.querySelector<HTMLInputElement>('#login-choice-email-code')!;
      expect(code.getAttribute('aria-invalid')).not.toBe('true');
      expect(el.querySelector('[role="alert"]')).toBeNull();
      expect(document.activeElement).toBe(code);
    });
  });
});
