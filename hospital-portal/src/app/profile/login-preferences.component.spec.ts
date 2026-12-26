import {
  expectEmptySubmitRefusal,
  expectFieldsMarked,
  fieldErrorsResponse,
} from '../testing/form-refusal-behaviour';
import { TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';
import { AuthService } from '../auth/auth.service';
import { LoginPreferencesComponent } from './login-preferences.component';
import { LoginPreferencesService } from './login-preferences.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('LoginPreferencesComponent', () => {
  const state = {
    loginByEmail: false,
    loginByPhone: false,
    emailUnavailableReason: null,
    phoneUnavailableReason: null,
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
    service.requestEmail.and.returnValue(of({}));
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
      button: '[data-testid="login-phone-verify"]',
      sent: service.confirmPhone,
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
});
