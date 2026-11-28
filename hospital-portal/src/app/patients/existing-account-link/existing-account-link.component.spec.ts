import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { TranslateModule } from '@ngx-translate/core';

import { ExistingAccountLinkComponent } from './existing-account-link.component';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';

/** QA D4806 (r82): the registration form's « link an existing account » step. */
describe('ExistingAccountLinkComponent', () => {
  let fixture: ComponentFixture<ExistingAccountLinkComponent>;
  let http: HttpTestingController;
  let toast: jasmine.SpyObj<ToastService>;

  function setUp(desk: boolean): void {
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);
    TestBed.configureTestingModule({
      imports: [ExistingAccountLinkComponent, TranslateModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: RoleContextService, useValue: { hasAnyActiveRole: () => desk } },
        { provide: ToastService, useValue: toast },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(ExistingAccountLinkComponent);
    fixture.detectChanges();
  }

  const el = (testid: string): HTMLElement | null =>
    (fixture.nativeElement as HTMLElement).querySelector(`[data-testid="${testid}"]`);

  afterEach(() => http.verify());

  it('is not offered to a role the endpoint refuses', () => {
    setUp(false);
    expect(el('existing-account')).toBeNull();
  });

  it('has no link until the code is confirmed, the document filled and the check ticked', () => {
    setUp(true);
    const c = fixture.componentInstance;
    c.setEnabled(true);
    c.onIdentifier(' awa.nurse ');
    fixture.detectChanges();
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

  it('a wrong code is said, and confirms nothing', () => {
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
});
