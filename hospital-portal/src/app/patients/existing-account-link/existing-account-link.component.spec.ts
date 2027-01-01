import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';

import { ExistingAccountLinkComponent } from './existing-account-link.component';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { expectEmptySubmitRefusal } from '../../testing/form-refusal-behaviour';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/** QA D4806 (r82): the registration form's « link an existing account » step. */
describe('ExistingAccountLinkComponent', () => {
  let fixture: ComponentFixture<ExistingAccountLinkComponent>;
  let http: HttpTestingController;
  let toast: jasmine.SpyObj<ToastService>;

  function setUp(desk: boolean): void {
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);
    TestBed.configureTestingModule({
      imports: [ExistingAccountLinkComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: RoleContextService, useValue: { hasAnyActiveRole: () => desk } },
        { provide: ToastService, useValue: toast },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(ExistingAccountLinkComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
  }

  afterEach(() => (fixture?.nativeElement as HTMLElement | undefined)?.remove());

  /** ngModel writes the controls a tick later; the submit guard reads them at click time. */
  const settle = async (): Promise<void> => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };

  const el = (testid: string): HTMLElement | null =>
    (fixture.nativeElement as HTMLElement).querySelector(`[data-testid="${testid}"]`);

  afterEach(() => http.verify());

  it('is not offered to a role the endpoint refuses', async () => {
    setUp(false);
    expect(el('existing-account')).toBeNull();
  });

  it('has no link until the code is confirmed, the document filled and the check ticked', async () => {
    setUp(true);
    const c = fixture.componentInstance;
    c.setEnabled(true);
    c.onIdentifier(' awa.nurse ');
    fixture.detectChanges();
    await settle();
    (el('existing-account-send') as HTMLButtonElement).click();
    const send = http.expectOne('/patients/existing-account/code');
    expect(send.request.body).toEqual({ identifier: 'awa.nurse' });
    send.flush({
      challengeId: 'ch-1',
      maskedPhone: '+226 ** ** 22 33',
      expiresAt: '2026-11-28T10:10:00',
    });
    expect(c.link()).toBeNull();

    c.code.set('123456');
    fixture.detectChanges();
    await settle();
    (el('existing-account-confirm') as HTMLButtonElement).click();
    const confirm = http.expectOne('/patients/phone-verification/confirm');
    expect(confirm.request.body).toEqual({ challengeId: 'ch-1', code: '123456' });
    confirm.flush({ challengeId: 'ch-1', maskedPhone: null, expiresAt: '', verified: true });
    expect(c.link()).toBeNull();

    c.documentType.set('NATIONAL_ID_CARD');
    c.documentReference.set(' B1234567 ');
    c.identityConfirmed.set(true);
    expect(c.link()).toEqual({
      identifier: 'awa.nurse',
      phoneVerificationId: 'ch-1',
      documentType: 'NATIONAL_ID_CARD',
      documentReference: 'B1234567',
      identityConfirmed: true,
    });

    // Another identifier needs a new code.
    c.onIdentifier('someone.else');
    expect(c.link()).toBeNull();
  });

  it('a wrong code is said, and confirms nothing', async () => {
    setUp(true);
    const c = fixture.componentInstance;
    c.setEnabled(true);
    c.onIdentifier('awa.nurse');
    c.sendCode();
    http
      .expectOne('/patients/existing-account/code')
      .flush({ challengeId: 'ch-1', maskedPhone: null, expiresAt: '' });
    c.code.set('000000');
    c.confirmCode();
    http
      .expectOne('/patients/phone-verification/confirm')
      .flush({ challengeId: 'ch-1', maskedPhone: null, expiresAt: '', verified: false });
    expect(c.confirmed()).toBeFalse();
    expect(toast.error).toHaveBeenCalled();
  });

  it('an empty identifier is refused on its field, and no code is sent', async () => {
    setUp(true);
    fixture.componentInstance.setEnabled(true);
    await settle();
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="existing-account-send"]',
    });
    expect(marked).toEqual(['existingAccountIdentifier']);
    http.expectNone('/patients/existing-account/code');
  });

  it('an empty code is refused on its field, and nothing is confirmed', async () => {
    setUp(true);
    fixture.componentInstance.setEnabled(true);
    fixture.componentInstance.onIdentifier('awa.nurse');
    fixture.componentInstance.sent.set({
      challengeId: 'ch-1',
      maskedPhone: '+•••33',
      expiresAt: '2026-11-28T10:10:00',
    });
    await settle();
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="existing-account-confirm"]',
    });
    expect(marked).toEqual(['existingAccountCode']);
    http.expectNone('/patients/phone-verification/confirm');
  });
});
