import { HttpErrorResponse } from '@angular/common/http';
import { fakeAsync, TestBed, tick } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { of, throwError } from 'rxjs';

import { AuthService, LoginUserProfile } from '../auth/auth.service';
import { ProfileService } from '../services/profile.service';
import { AccountSetupComponent, SETUP_SIGN_OUT_DELAY_MS } from './account-setup';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function profile(overrides: Partial<LoginUserProfile> = {}): LoginUserProfile {
  return {
    id: 'u1',
    username: 'invitee-tmp',
    email: 'invitee@example.com',
    roles: ['ROLE_NURSE'],
    active: true,
    ...overrides,
  };
}

describe('AccountSetupComponent', () => {
  let auth: jasmine.SpyObj<AuthService>;
  let profiles: jasmine.SpyObj<ProfileService>;
  let router: Router;

  function create(p: LoginUserProfile | null) {
    auth.getUserProfile.and.returnValue(p);
    const fixture = TestBed.createComponent(AccountSetupComponent);
    fixture.detectChanges();
    return fixture;
  }

  function fill(
    c: AccountSetupComponent,
    values: Partial<
      Pick<
        AccountSetupComponent,
        'newUsername' | 'currentPassword' | 'newPassword' | 'confirmPassword'
      >
    >,
  ) {
    Object.assign(c, values);
  }

  beforeEach(() => {
    auth = jasmine.createSpyObj<AuthService>('AuthService', [
      'getUserProfile',
      'logout',
      'resolveLandingPath',
    ]);
    auth.resolveLandingPath.and.returnValue('/dashboard');
    profiles = jasmine.createSpyObj<ProfileService>('ProfileService', [
      'completeSetup',
      'changeUsername',
      'changePassword',
    ]);
    TestBed.configureTestingModule({
      imports: [AccountSetupComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: auth },
        { provide: ProfileService, useValue: profiles },
      ],
    });
    router = TestBed.inject(Router);
    spyOn(router, 'navigateByUrl').and.resolveTo(true);
  });

  afterEach(() => TestBed.resetTestingModule());

  it('D3851: an empty submit marks and focuses every missing password field without posting', () => {
    const fixture = create(profile({ forcePasswordChange: true }));
    const element: HTMLElement = fixture.nativeElement;
    document.body.appendChild(element);
    try {
      element.querySelector<HTMLButtonElement>('button[type="submit"]')!.click();
      fixture.detectChanges();
      for (const id of ['currentPassword', 'newPassword', 'confirmPassword']) {
        expect(element.querySelector(`#${id}`)!.getAttribute('aria-invalid')).toBe('true');
        expect(element.querySelector(`#${id}-invalid-msg`)!.textContent).toBeTruthy();
      }
      expect(document.activeElement).toBe(element.querySelector('#currentPassword'));
      expect(profiles.completeSetup).not.toHaveBeenCalled();
    } finally {
      element.remove();
    }
  });

  it('D3851: clicking Save marks and focuses a short username without sending credentials', async () => {
    const fixture = create(profile({ forceUsernameChange: true }));
    const element: HTMLElement = fixture.nativeElement;
    document.body.appendChild(element);
    try {
      await fixture.whenStable();
      fixture.detectChanges();
      for (const [id, value] of [
        ['newUsername', 'a'],
        ['currentPassword', 'temporary-password'],
      ]) {
        const input = element.querySelector<HTMLInputElement>('#' + id)!;
        input.value = value;
        input.dispatchEvent(new Event('input', { bubbles: true }));
      }
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
      expect(fixture.componentInstance.newUsername).toBe('a');
      expect(fixture.componentInstance.currentPassword).toBe('temporary-password');
      element.querySelector<HTMLButtonElement>('button[type="submit"]')!.click();
      fixture.detectChanges();
      await fixture.whenStable();
      expect(element.querySelector('#newUsername')!.getAttribute('aria-invalid')).toBe('true');
      expect(element.querySelector('#newUsername-invalid-msg')!.textContent).toContain(
        'SETUP.ERR_USERNAME_LENGTH',
      );
      expect(document.activeElement).toBe(element.querySelector('#newUsername'));
      expect(profiles.completeSetup).not.toHaveBeenCalled();
    } finally {
      element.remove();
    }
  });

  it('D17: shows ONE save button when both the username and the password are forced', () => {
    const fixture = create(profile({ forceUsernameChange: true, forcePasswordChange: true }));
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelectorAll('button[type="submit"]').length).toBe(1);
    expect(el.querySelector('#newUsername')).not.toBeNull();
    expect(el.querySelector('#newPassword')).not.toBeNull();
    // The same statement of the rules as the profile and reset forms.
    expect(el.querySelector('app-password-rules #setupPasswordRules')?.textContent).toContain(
      'PASSWORD_RULES.NOT_RECENT',
    );
  });

  it('a new password the server refuses (used recently) is marked on its field', () => {
    const reused = 'Choisissez un mot de passe que vous n’avez pas utilisé récemment.';
    profiles.completeSetup.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { message: reused, field: 'newPassword', fieldErrors: { newPassword: reused } },
          }),
      ),
    );
    const fixture = create(profile({ forcePasswordChange: true }));
    const c = fixture.componentInstance;
    fill(c, {
      currentPassword: 'Temp-Pass-1!',
      newPassword: 'Brand-New-2!',
      confirmPassword: 'Brand-New-2!',
    });

    c.submit();

    const field = (fixture.nativeElement as HTMLElement).querySelector('#newPassword');
    expect(c.error).toBe(reused);
    expect(field?.getAttribute('aria-invalid')).toBe('true');
    expect(c.done).toBeFalse();
  });

  it('QA D256: a phone-only account is told the password came by SMS, not by e-mail', () => {
    const phoneOnly = create(
      profile({ email: '', phoneNumber: '+22670000000', forcePasswordChange: true }),
    );
    expect(phoneOnly.componentInstance.currentHintKey()).toBe('SETUP.CURRENT_HINT_SMS');
    expect(phoneOnly.nativeElement.textContent).toContain('SETUP.CURRENT_HINT_SMS');
  });

  it('QA D256: an account with an e-mail keeps the e-mail hint', () => {
    const withMail = create(profile({ forcePasswordChange: true }));
    expect(withMail.componentInstance.currentHintKey()).toBe('SETUP.CURRENT_HINT');
  });

  it('QA D52: offers the current username, and keeping it is valid', () => {
    const fixture = create(profile({ forceUsernameChange: true, forcePasswordChange: false }));
    const c = fixture.componentInstance;
    expect(c.newUsername).toBe('invitee-tmp');
    fill(c, { currentPassword: 'Temp-Pass-1!' });
    expect(c.validationError()).toBeNull();
    expect(c.canSubmit).toBeTrue();
  });

  it('D17: sends the username and the password in one call, then signs out', fakeAsync(() => {
    profiles.completeSetup.and.returnValue(of({ message: 'ok' }));
    const fixture = create(profile({ forceUsernameChange: true, forcePasswordChange: true }));
    const c = fixture.componentInstance;
    fill(c, {
      newUsername: '  awa.traore ',
      currentPassword: 'Temp-Pass-1!',
      newPassword: 'Brand-New-2!',
      confirmPassword: 'Brand-New-2!',
    });

    c.submit();

    expect(profiles.completeSetup).toHaveBeenCalledOnceWith({
      newUsername: 'awa.traore',
      currentPassword: 'Temp-Pass-1!',
      newPassword: 'Brand-New-2!',
    });
    expect(profiles.changeUsername).not.toHaveBeenCalled();
    expect(profiles.changePassword).not.toHaveBeenCalled();
    expect(c.done).toBeTrue();
    expect(c.currentPassword).toBe('');
    expect(auth.logout).not.toHaveBeenCalled();

    tick(SETUP_SIGN_OUT_DELAY_MS);
    expect(auth.logout).toHaveBeenCalled();
    expect(router.navigateByUrl).toHaveBeenCalledWith('/login');
  }));

  it('signs out once when the user leaves before the delayed sign-out', fakeAsync(() => {
    profiles.completeSetup.and.returnValue(of({ message: 'ok' }));
    const fixture = create(profile({ forcePasswordChange: true }));
    const c = fixture.componentInstance;
    fill(c, {
      currentPassword: 'Temp-Pass-1!',
      newPassword: 'Brand-New-2!',
      confirmPassword: 'Brand-New-2!',
    });
    c.submit();

    c.signOut();
    tick(SETUP_SIGN_OUT_DELAY_MS);
    expect(auth.logout).toHaveBeenCalledTimes(1);
  }));

  it('cancels the delayed sign-out when the page is destroyed', fakeAsync(() => {
    profiles.completeSetup.and.returnValue(of({ message: 'ok' }));
    const fixture = create(profile({ forcePasswordChange: true }));
    fill(fixture.componentInstance, {
      currentPassword: 'Temp-Pass-1!',
      newPassword: 'Brand-New-2!',
      confirmPassword: 'Brand-New-2!',
    });
    fixture.componentInstance.submit();

    fixture.destroy();
    tick(SETUP_SIGN_OUT_DELAY_MS);
    expect(auth.logout).not.toHaveBeenCalled();
  }));

  it('sends no username when only the password is forced', () => {
    profiles.completeSetup.and.returnValue(of({ message: 'ok' }));
    const c = create(profile({ forcePasswordChange: true })).componentInstance;
    fill(c, {
      newUsername: 'ignored',
      currentPassword: 'Temp-Pass-1!',
      newPassword: 'Brand-New-2!',
      confirmPassword: 'Brand-New-2!',
    });

    c.submit();

    expect(profiles.completeSetup).toHaveBeenCalledOnceWith({
      newUsername: undefined,
      currentPassword: 'Temp-Pass-1!',
      newPassword: 'Brand-New-2!',
    });
  });

  it('refuses mismatched passwords before calling the server', () => {
    const c = create(profile({ forcePasswordChange: true })).componentInstance;
    fill(c, {
      currentPassword: 'Temp-Pass-1!',
      newPassword: 'Brand-New-2!',
      confirmPassword: 'Brand-New-3!',
    });

    c.submit();

    expect(profiles.completeSetup).not.toHaveBeenCalled();
    expect(c.error).toBe('SETUP.ERR_PASSWORD_MISMATCH');
  });

  it('D22: a refused hospital scope shows the translated "role not confirmed" guidance', () => {
    profiles.completeSetup.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 403,
            error: {
              code: 'hospital_scope_refused',
              reason: 'NO_LONGER_PERMITTED',
              message: 'Access Denied: You do not have an active role in the requested hospital.',
            },
          }),
      ),
    );
    const fixture = create(profile({ forcePasswordChange: true }));
    const c = fixture.componentInstance;
    fill(c, {
      currentPassword: 'Temp-Pass-1!',
      newPassword: 'Brand-New-2!',
      confirmPassword: 'Brand-New-2!',
    });

    c.submit();
    fixture.detectChanges();

    expect(c.roleNotConfirmed).toBeTrue();
    expect(c.error).toBe('SETUP.ROLE_NOT_CONFIRMED');
    expect(fixture.nativeElement.textContent).not.toContain('Access Denied');
  });

  it('shows the server sentence for a 400 (wrong current password)', () => {
    profiles.completeSetup.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { message: 'Le mot de passe actuel est incorrect.' },
          }),
      ),
    );
    const c = create(profile({ forcePasswordChange: true })).componentInstance;
    fill(c, {
      currentPassword: 'Wrong-1!',
      newPassword: 'Brand-New-2!',
      confirmPassword: 'Brand-New-2!',
    });

    c.submit();

    expect(c.error).toBe('Le mot de passe actuel est incorrect.');
    expect(c.done).toBeFalse();
  });

  it('D2001: shows the server lockout sentence for a 423', () => {
    profiles.completeSetup.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 423,
            error: { message: 'Compte temporairement verrouillé. Réessayez dans 15 minutes.' },
          }),
      ),
    );
    const c = create(profile({ forcePasswordChange: true })).componentInstance;
    fill(c, {
      currentPassword: 'Wrong-1!',
      newPassword: 'Brand-New-2!',
      confirmPassword: 'Brand-New-2!',
    });

    c.submit();

    expect(c.error).toBe('Compte temporairement verrouillé. Réessayez dans 15 minutes.');
  });

  it('falls back to a translated generic error', () => {
    profiles.completeSetup.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 500, error: { message: 'boom' } })),
    );
    const c = create(profile({ forceUsernameChange: true })).componentInstance;
    fill(c, { newUsername: 'awa.traore', currentPassword: 'Temp-Pass-1!' });

    c.submit();

    expect(c.error).toBe('SETUP.ERR_GENERIC');
  });

  it('validates the username', () => {
    const c = create(profile({ forceUsernameChange: true })).componentInstance;
    fill(c, { currentPassword: 'x', newUsername: 'ab' });
    expect(c.validationError()).toBe('SETUP.ERR_USERNAME_LENGTH');
    c.newUsername = 'bad name';
    expect(c.validationError()).toBe('SETUP.ERR_USERNAME_CHARS');
    c.newUsername = 'good.name';
    expect(c.validationError()).toBeNull();
    c.currentPassword = '';
    expect(c.validationError()).toBe('SETUP.ERR_CURRENT_REQUIRED');
  });

  it('validates the new password length and difference', () => {
    const c = create(profile({ forcePasswordChange: true })).componentInstance;
    fill(c, { currentPassword: 'Same-Pass-1!', newPassword: 'short', confirmPassword: 'short' });
    expect(c.validationError()).toBe('SETUP.ERR_PASSWORD_LENGTH');
    fill(c, { newPassword: 'Same-Pass-1!', confirmPassword: 'Same-Pass-1!' });
    expect(c.validationError()).toBe('SETUP.ERR_PASSWORD_SAME');
  });

  it('canSubmit needs every required field', () => {
    const c = create(
      profile({ forceUsernameChange: true, forcePasswordChange: true }),
    ).componentInstance;
    expect(c.canSubmit).toBeFalse();
    fill(c, { currentPassword: 'a', newUsername: 'u', newPassword: 'b' });
    expect(c.canSubmit).toBeFalse();
    c.confirmPassword = 'b';
    expect(c.canSubmit).toBeTrue();
  });

  it('goes to the landing page when nothing is forced, and to login with no profile', () => {
    create(profile());
    expect(router.navigateByUrl).toHaveBeenCalledWith('/dashboard');
    create(null);
    expect(router.navigateByUrl).toHaveBeenCalledWith('/login');
  });
});
