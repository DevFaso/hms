import { TestBed, ComponentFixture } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { RoleContextService } from '../core/role-context.service';
import { PatientRecipientVerificationComponent } from './patient-recipient-verification.component';
import { expectEmptySubmitRefusal, expectFieldsMarked } from '../testing/form-refusal-behaviour';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('Patient recipient verification', () => {
  let fixture: ComponentFixture<PatientRecipientVerificationComponent>;
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [PatientRecipientVerificationComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: RoleContextService, useValue: { hasAnyActiveRole: () => true } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(PatientRecipientVerificationComponent);
  });
  afterEach(() => http.verify());
  const rows = [
    { channel: 'SMS', verified: false },
    { channel: 'EMAIL', verified: true },
  ];

  it('self-service uses no patient id or recipient from the browser, then clears the code', () => {
    fixture.detectChanges();
    http.expectOne('/me/patient/recipient-verification').flush(rows);
    fixture.detectChanges();
    fixture.componentInstance.request('SMS');
    const request = http.expectOne('/me/patient/recipient-verification/SMS/request');
    expect(request.request.body).toEqual({});
    request.flush({ channel: 'SMS', verified: false });
    fixture.componentInstance.code = '123456';
    fixture.componentInstance.confirm('SMS');
    const confirmation = http.expectOne('/me/patient/recipient-verification/SMS/confirm');
    expect(confirmation.request.body).toEqual({ code: '123456' });
    confirmation.flush({ channel: 'SMS', verified: true });
    fixture.detectChanges();
    expect(fixture.componentInstance.code).toBe('');
    expect(fixture.nativeElement.querySelector('input')).toBeNull();
    expect(fixture.componentInstance.statuses()[0].verified).toBeTrue();
  });

  it('the desk uses the scoped patient route and a refusal never becomes verified', () => {
    fixture.componentRef.setInput('patientId', 'cdx-patient');
    fixture.detectChanges();
    http.expectOne('/patients/cdx-patient/recipient-verification').flush(rows);
    fixture.componentInstance.request('SMS');
    http
      .expectOne('/patients/cdx-patient/recipient-verification/SMS/request')
      .flush({ channel: 'SMS', verified: false });
    fixture.componentInstance.code = '123456';
    fixture.componentInstance.confirm('SMS');
    http
      .expectOne('/patients/cdx-patient/recipient-verification/SMS/confirm')
      .flush({}, { status: 400, statusText: 'Invalid code' });
    fixture.detectChanges();
    expect(fixture.componentInstance.statuses()[0].verified).toBeFalse();
    expect(fixture.nativeElement.querySelector('[role="alert"]')).not.toBeNull();
  });

  it('on arrival from /patient-notifications, scrolls to the card, focuses it and highlights the channel', async () => {
    document.body.appendChild(fixture.nativeElement);
    const scrolled = spyOn(HTMLElement.prototype, 'scrollIntoView');
    fixture.componentRef.setInput('patientId', 'cdx-patient');
    fixture.componentRef.setInput('focusOnArrival', true);
    fixture.componentRef.setInput('highlightChannel', 'SMS');
    fixture.detectChanges();
    http.expectOne('/patients/cdx-patient/recipient-verification').flush(rows);
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const card = host.querySelector('[data-testid="recipient-verification-card"]');
    expect(document.activeElement).toBe(card);
    expect(scrolled).toHaveBeenCalledTimes(1);
    const sms = host.querySelector('[data-testid="verify-SMS"]');
    expect(sms?.classList).toContain('verification-channel--target');
    expect(sms?.getAttribute('data-target')).toBe('true');
    expect(sms?.querySelector('button')?.textContent).toContain('RECIPIENT_VERIFICATION.SEND');
    expect(host.querySelector('[data-testid="verify-EMAIL"]')?.hasAttribute('data-target')).toBe(
      false,
    );
    fixture.nativeElement.remove();
  });

  it('following an EMAIL failure, the first keyboard stop after the card is the EMAIL send', async () => {
    document.body.appendChild(fixture.nativeElement);
    spyOn(HTMLElement.prototype, 'scrollIntoView');
    fixture.componentRef.setInput('patientId', 'cdx-patient');
    fixture.componentRef.setInput('focusOnArrival', true);
    fixture.componentRef.setInput('highlightChannel', 'EMAIL');
    fixture.detectChanges();
    // Server order (PatientRecipientChallengeService.getStatus): SMS, then EMAIL; both unverified.
    http.expectOne('/patients/cdx-patient/recipient-verification').flush([
      { channel: 'SMS', verified: false },
      { channel: 'EMAIL', verified: false },
    ]);
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const card = host.querySelector('[data-testid="recipient-verification-card"]');
    expect(document.activeElement).toBe(card);
    const buttons = Array.from(card!.querySelectorAll('button'));
    const first = buttons[0];
    expect(first.closest('[data-testid]')?.getAttribute('data-testid')).toBe('verify-EMAIL');
    // Each send names its channel (visible text first, so the name contains it).
    expect(first.textContent?.replaceAll(/\s+/g, ' ').trim()).toBe(
      'RECIPIENT_VERIFICATION.SEND — NOTIFICATIONS.CHANNEL_EMAIL',
    );
    expect(buttons[1].textContent).toContain('NOTIFICATIONS.CHANNEL_SMS');
    first.click();
    http
      .expectOne('/patients/cdx-patient/recipient-verification/EMAIL/request')
      .flush({ channel: 'EMAIL', verified: false });
    fixture.nativeElement.remove();
  });

  it('on arrival, a failed status read is revealed too, and focus moves only once', async () => {
    document.body.appendChild(fixture.nativeElement);
    const scrolled = spyOn(HTMLElement.prototype, 'scrollIntoView');
    fixture.componentRef.setInput('patientId', 'cdx-patient');
    fixture.componentRef.setInput('focusOnArrival', true);
    fixture.componentRef.setInput('highlightChannel', 'SMS');
    fixture.detectChanges();
    http
      .expectOne('/patients/cdx-patient/recipient-verification')
      .flush({}, { status: 503, statusText: 'Unavailable' });
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const card = host.querySelector<HTMLElement>('[data-testid="recipient-verification-card"]');
    expect(document.activeElement).toBe(card);
    expect(scrolled).toHaveBeenCalledTimes(1);
    expect(card?.querySelector('[role="alert"]')).not.toBeNull();

    // The user moves on, then retries: the card does not steal focus back.
    const retry = card!.querySelector('button') as HTMLButtonElement;
    retry.focus();
    retry.click();
    http.expectOne('/patients/cdx-patient/recipient-verification').flush(rows);
    fixture.detectChanges();
    await fixture.whenStable();
    expect(scrolled).toHaveBeenCalledTimes(1);
    expect(document.activeElement).not.toBe(card);
    fixture.nativeElement.remove();
  });

  it('an ordinary visit neither moves focus nor highlights a channel', async () => {
    document.body.appendChild(fixture.nativeElement);
    const scrolled = spyOn(HTMLElement.prototype, 'scrollIntoView');
    fixture.componentRef.setInput('patientId', 'cdx-patient');
    fixture.detectChanges();
    http.expectOne('/patients/cdx-patient/recipient-verification').flush(rows);
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    expect(document.activeElement).not.toBe(
      host.querySelector('[data-testid="recipient-verification-card"]'),
    );
    expect(scrolled).not.toHaveBeenCalled();
    expect(host.querySelector('[data-target]')).toBeNull();
    fixture.nativeElement.remove();
  });

  it('failed status reads show retry rather than verified controls', () => {
    fixture.detectChanges();
    http
      .expectOne('/me/patient/recipient-verification')
      .flush({}, { status: 503, statusText: 'Unavailable' });
    fixture.detectChanges();
    expect(fixture.componentInstance.statuses()).toEqual([]);
    expect(fixture.nativeElement.querySelector('[role="alert"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('input')).toBeNull();
  });

  it('marks an empty code at the confirm button and never sends it', () => {
    fixture.detectChanges();
    http.expectOne('/me/patient/recipient-verification').flush(rows);
    fixture.componentInstance.pending.set('SMS');
    fixture.detectChanges();
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="recipient-code-confirm"]',
    });
    expect(marked).toContain('recipient-code-SMS');
    http.expectNone('/me/patient/recipient-verification/SMS/confirm');
  });

  it('marks a rejected code with the server field reason', () => {
    fixture.detectChanges();
    http.expectOne('/me/patient/recipient-verification').flush(rows);
    fixture.componentInstance.pending.set('SMS');
    fixture.componentInstance.code = '123456';
    fixture.detectChanges();
    fixture.componentInstance.confirm('SMS');
    http
      .expectOne('/me/patient/recipient-verification/SMS/confirm')
      .flush(
        { fieldErrors: { code: 'cdx-Code expired' } },
        { status: 400, statusText: 'Invalid code' },
      );
    fixture.detectChanges();
    expectFieldsMarked(fixture, { 'recipient-code-SMS': 'cdx-Code expired' });
    expect(fixture.componentInstance.statuses()[0].verified).toBeFalse();
  });
});
