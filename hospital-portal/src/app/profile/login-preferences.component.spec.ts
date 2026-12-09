import { TestBed } from '@angular/core/testing';
import { TranslateModule } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';
import { AuthService } from '../auth/auth.service';
import { LoginPreferencesComponent } from './login-preferences.component';
import { LoginPreferencesService } from './login-preferences.service';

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
      imports: [LoginPreferencesComponent, TranslateModule.forRoot()],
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
});
