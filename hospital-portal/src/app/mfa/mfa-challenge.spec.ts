import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';

import { MfaChallengeComponent } from './mfa-challenge';
import { AuthService } from '../auth/auth.service';
import { MfaService, MfaVerifyLoginResponse } from '../auth/mfa.service';
import { RoleContextService } from '../core/role-context.service';
import { SessionScopeService } from '../core/session-scope.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * The second factor at sign-in. Asserted through the rendered DOM in French,
 * the shape #661 settled on: a message only counts once the page shows it in
 * the user's language, not when a signal holds a key.
 */
describe('MfaChallengeComponent', () => {
  let fixture: ComponentFixture<MfaChallengeComponent>;
  let mfa: jasmine.SpyObj<MfaService>;
  let auth: jasmine.SpyObj<AuthService>;
  let roleContext: jasmine.SpyObj<RoleContextService>;
  let sessionScope: jasmine.SpyObj<SessionScopeService>;
  let router: { getCurrentNavigation: jasmine.Spy; navigateByUrl: jasmine.Spy };

  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;
  const text = (selector: string): string =>
    host().querySelector(selector)?.textContent?.trim() ?? '';

  function create(state: Record<string, unknown> | undefined): void {
    router.getCurrentNavigation.and.returnValue(state ? { extras: { state } } : null);
    fixture = TestBed.createComponent(MfaChallengeComponent);
    fixture.detectChanges();
  }

  function submit(code: string): void {
    fixture.componentInstance.code = code;
    host().querySelector('form')!.dispatchEvent(new Event('submit'));
    fixture.detectChanges();
  }

  beforeEach(() => {
    mfa = jasmine.createSpyObj<MfaService>('MfaService', ['verifyLogin']);
    auth = jasmine.createSpyObj<AuthService>('AuthService', [
      'setToken',
      'setRefreshToken',
      'getRoles',
      'resolveLandingPath',
      'setUserProfile',
    ]);
    auth.getRoles.and.returnValue(['ROLE_DOCTOR']);
    auth.resolveLandingPath.and.returnValue('/dashboard');
    roleContext = jasmine.createSpyObj<RoleContextService>('RoleContextService', ['setRoles']);
    sessionScope = jasmine.createSpyObj<SessionScopeService>('SessionScopeService', [
      'hydrate',
      'applyScope',
    ]);
    router = {
      getCurrentNavigation: jasmine.createSpy('getCurrentNavigation'),
      navigateByUrl: jasmine.createSpy('navigateByUrl'),
    };

    TestBed.configureTestingModule({
      imports: [MfaChallengeComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: MfaService, useValue: mfa },
        { provide: AuthService, useValue: auth },
        { provide: RoleContextService, useValue: roleContext },
        { provide: SessionScopeService, useValue: sessionScope },
        { provide: Router, useValue: router },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      MFA: {
        CHALLENGE_TITLE: 'Vérification en deux étapes',
        CHALLENGE_ACCOUNT: 'Compte : {{username}}',
        CHALLENGE_NOT_ENROLLED: 'La double authentification n’est pas configurée.',
        CHALLENGE_INVALID_CODE: 'Saisissez un code à 6 chiffres.',
        CHALLENGE_WRONG_CODE: 'Code incorrect.',
      },
    });
  });

  it('sends anyone who arrived without an MFA token back to sign-in', () => {
    create(undefined);
    expect(router.navigateByUrl).toHaveBeenCalledWith('/login');
  });

  it('shows the translated title and who is signing in', () => {
    create({ mfaToken: 'mfa-1', mfaEnrolled: true, username: 'awa' });
    expect(router.navigateByUrl).not.toHaveBeenCalled();
    expect(text('h1')).toBe('Vérification en deux étapes');
    // QA D4277: not signed in yet, so not « Connecté en tant que »; the sign-in page's brand.
    expect(text('.subtitle')).toBe('Compte : awa');
    expect(host().querySelector('.brand-logo app-brand-mark')).not.toBeNull();
    expect(host().querySelector('.mfa-back-link')?.getAttribute('type')).toBe('button');
    expect(host().querySelector('input[name="mfaCode"]')).not.toBeNull();
  });

  it('offers only the way back when the account has no second factor enrolled', () => {
    create({ mfaToken: 'mfa-1', mfaEnrolled: false });
    expect(host().querySelector('form')).toBeNull();
    expect(host().textContent).toContain('La double authentification n’est pas configurée.');
  });

  it('refuses a short code on screen without calling the server', () => {
    create({ mfaToken: 'mfa-1', mfaEnrolled: true });
    submit('123');
    expect(mfa.verifyLogin).not.toHaveBeenCalled();
    expect(text('[role="alert"]')).toBe('Saisissez un code à 6 chiffres.');
  });

  it('shows the translated fallback when the server refuses without a message', () => {
    mfa.verifyLogin.and.returnValue(throwError(() => ({ status: 401 })));
    create({ mfaToken: 'mfa-1', mfaEnrolled: true });
    submit('123456');
    expect(mfa.verifyLogin).toHaveBeenCalledWith('mfa-1', '123456');
    expect(text('[role="alert"]')).toBe('Code incorrect.');
    expect(fixture.componentInstance.loading()).toBeFalse();
  });

  it('keeps a wrong code on the challenge: the reason, an empty field, the focus on it (QA D2401)', async () => {
    mfa.verifyLogin.and.returnValue(
      throwError(() => ({ status: 401, error: { message: 'Ce code n’a pas été accepté.' } })),
    );
    create({ mfaToken: 'mfa-1', mfaEnrolled: true });
    document.body.appendChild(host());
    submit('654321');
    await fixture.whenStable();

    expect(router.navigateByUrl).not.toHaveBeenCalled();
    expect(auth.setToken).not.toHaveBeenCalled();
    // r81 D4276: the reason is said once, under the field, not in a banner as well.
    expect(text('#mfa-challenge-code-invalid-msg')).toBe('Ce code n’a pas été accepté.');
    expect(host().querySelector('.error-banner')).toBeNull();
    const field = host().querySelector<HTMLInputElement>('#mfa-challenge-code')!;
    expect(field.getAttribute('aria-invalid')).toBe('true');
    expect(fixture.componentInstance.code).toBe('');
    expect(document.activeElement).toBe(field);
    // The same challenge takes the next code: nothing was signed out.
    mfa.verifyLogin.calls.reset();
    submit('123456');
    expect(mfa.verifyLogin).toHaveBeenCalledWith('mfa-1', '123456');
    host().remove();
  });

  it('completes the sign-in on a good code and lands on the role home', () => {
    const res: MfaVerifyLoginResponse = { accessToken: 'jwt', refreshToken: 'r' };
    mfa.verifyLogin.and.returnValue(of(res));
    sessionScope.hydrate.and.returnValue(of(null));
    create({ mfaToken: 'mfa-1', mfaEnrolled: true });
    submit('123456');

    expect(auth.setToken).toHaveBeenCalledWith('jwt');
    expect(auth.setRefreshToken).toHaveBeenCalledWith('r');
    expect(roleContext.setRoles).toHaveBeenCalledWith(['ROLE_DOCTOR']);
    expect(router.navigateByUrl).toHaveBeenCalledWith('/dashboard');
    expect(host().querySelector('[role="alert"]')).toBeNull();
  });

  it('sends a user who must still change credentials to account setup', () => {
    mfa.verifyLogin.and.returnValue(of({ accessToken: 'jwt', forcePasswordChange: true }));
    sessionScope.hydrate.and.returnValue(of(null));
    create({ mfaToken: 'mfa-1', mfaEnrolled: true });
    submit('123456');
    expect(router.navigateByUrl).toHaveBeenCalledWith('/account-setup');
  });
});
