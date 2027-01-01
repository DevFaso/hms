import {
  clearTenantBlock,
  pendingTenantBlock,
  rememberTenantBlock,
} from '../core/tenant-block-notice';
import { expectEmptySubmitRefusal } from '../testing/form-refusal-behaviour';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpClient, provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, Router, convertToParamMap, provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { Subject, of } from 'rxjs';

import { Login } from './login';
import { OidcAuthService } from '../auth/oidc-auth.service';
import { AuthService, SessionBootstrapResponse } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { SessionEndService } from '../core/session-end.service';
import { environment } from '../../environments/environment';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import es from '../../assets/i18n/es.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('Login — KC-2b SSO entry point', () => {
  let component: Login;
  let oidcSpy: jasmine.SpyObj<OidcAuthService>;
  const originalOidcEnabled = environment.oidc.enabled;

  beforeEach(() => {
    oidcSpy = jasmine.createSpyObj<OidcAuthService>('OidcAuthService', [
      'isEnabled',
      'isAvailable',
      'discoveryFailed',
      'login',
    ]);
    oidcSpy.isEnabled.and.callFake(() => environment.oidc.enabled);
    // KC-2b (G-8): the SSO button now binds to isAvailable() — i.e.
    // enabled AND discovery succeeded. In these tests there's no
    // discovery hop, so default to mirroring the env flag.
    oidcSpy.isAvailable.and.callFake(() => environment.oidc.enabled);
    oidcSpy.discoveryFailed.and.returnValue(false);

    TestBed.configureTestingModule({
      imports: [Login, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: OidcAuthService, useValue: oidcSpy },
      ],
    });
    const fixture = TestBed.createComponent(Login);
    component = fixture.componentInstance;
  });

  afterEach(() => {
    environment.oidc.enabled = originalOidcEnabled;
  });

  it('oidcLoginEnabled mirrors the environment flag via OidcAuthService', () => {
    environment.oidc.enabled = false;
    expect(component.oidcLoginEnabled).toBeFalse();

    environment.oidc.enabled = true;
    expect(component.oidcLoginEnabled).toBeTrue();
  });

  const mountFields = (ids: string[]) => {
    const host = (component as unknown as { hostEl: { nativeElement: HTMLElement } }).hostEl
      .nativeElement;
    host.innerHTML = ids
      .map((id) => `<div class="input-wrapper"><input id="${id}"></div>`)
      .join('');
    return host;
  };

  for (const missing of [['username'], ['password'], ['username', 'password']]) {
    it(`announces and focuses the missing sign-in fields: ${missing.join(', ')}`, () => {
      const host = mountFields(['username', 'password']);
      component.username = missing.includes('username') ? '' : 'cdx account';
      component.password = missing.includes('password') ? '' : 'cdx password';
      component.submit();
      for (const id of missing) {
        const input = host.querySelector<HTMLInputElement>(`#${id}`)!;
        expect(input.getAttribute('aria-invalid')).toBe('true');
        const message = host.querySelector(`#${input.getAttribute('aria-describedby')}`)!;
        expect(message.getAttribute('role')).toBe('alert');
        expect(message.textContent).not.toBe('');
      }
      expect(document.activeElement?.id).toBe(missing[0]);
      TestBed.inject(HttpTestingController).expectNone((request) =>
        request.url.endsWith('/auth/login'),
      );
    });
  }

  it('announces every missing first-account field in form order without sending a request', () => {
    const fields = [
      'bs-firstName',
      'bs-lastName',
      'bs-username',
      'bs-email',
      'bs-phone',
      'bs-password',
    ];
    const host = mountFields([...fields, 'bs-confirm']);
    component.submitBootstrap();
    for (const id of fields)
      expect(host.querySelector(`#${id}`)?.getAttribute('aria-invalid')).toBe('true');
    expect(document.activeElement?.id).toBe('bs-firstName');
    TestBed.inject(HttpTestingController).expectNone((request) =>
      request.url.endsWith('/auth/bootstrap-signup'),
    );
  });

  for (const form of ['forgot-password', 'resend-activation']) {
    it(`announces the blank contact in ${form}`, () => {
      const id = form === 'forgot-password' ? 'fp-email' : 'ra-email';
      const host = mountFields([id]);
      if (form === 'forgot-password') component.submitForgotPassword();
      else component.submitResendActivation();
      expect(host.querySelector(`#${id}`)?.getAttribute('aria-invalid')).toBe('true');
      expect(document.activeElement?.id).toBe(id);
      TestBed.inject(HttpTestingController).expectNone((request) => request.method === 'POST');
    });
  }

  it('loginWithKeycloak() delegates to OidcAuthService.login() only when enabled', () => {
    environment.oidc.enabled = false;
    component.loginWithKeycloak();
    expect(oidcSpy.login).not.toHaveBeenCalled();

    environment.oidc.enabled = true;
    component.loginWithKeycloak();
    expect(oidcSpy.login).toHaveBeenCalledTimes(1);
  });

  it('loginWithKeycloak() clears any prior error banner before redirecting', () => {
    environment.oidc.enabled = true;
    component.error = 'previous failure';
    component.loginWithKeycloak();
    expect(component.error).toBe('');
  });
});

/**
 * Password-login regression test (Copilot review on commit 2871c0a7).
 *
 * The login flow used to skip {@code markSuperAdminGlobalDefaults()}
 * so the auth interceptor's {@code effectiveHospitalIdForRequest}
 * fell back to {@code _activeHospitalId} (the JWT primary) on every
 * request — silently scoping the super-admin to their primary
 * hospital despite the chip dropdown showing "All hospitals".
 *
 * This describe block pins the contract: after a successful
 * password-login for a SUPER_ADMIN, RoleContextService MUST be in
 * global view ({@code globalView()=true},
 * {@code effectiveHospitalIdForRequest()=null}) BEFORE the router
 * navigates away. Without this assertion the scoping bug can
 * regress unnoticed.
 */
describe('Login — password flow leaves SUPER_ADMIN in global view', () => {
  let httpMock: HttpTestingController;
  let roleContext: RoleContextService;
  let component: Login;
  let oidcSpy: jasmine.SpyObj<OidcAuthService>;
  let authSpy: jasmine.SpyObj<AuthService>;

  const primaryHospitalId = '82430285-ef9e-4a2f-88d1-f4963c73cbe5';
  const otherHospitalId = '9ee57cac-193c-41e6-86c6-a8db507b0d68';

  beforeEach(() => {
    oidcSpy = jasmine.createSpyObj<OidcAuthService>('OidcAuthService', [
      'isEnabled',
      'isAvailable',
      'discoveryFailed',
      'login',
    ]);
    oidcSpy.isEnabled.and.returnValue(false);
    oidcSpy.isAvailable.and.returnValue(false);
    oidcSpy.discoveryFailed.and.returnValue(false);

    // Mock AuthService so we can drive what getRoles() returns
    // post-setToken and what sessionBootstrap() resolves to.
    authSpy = jasmine.createSpyObj<AuthService>('AuthService', [
      'setToken',
      'setRefreshToken',
      'getRoles',
      'sessionBootstrap',
      'setUserProfile',
      'getUserProfile',
      'resolveLandingPath',
    ]);
    authSpy.getRoles.and.returnValue(['ROLE_SUPER_ADMIN']);
    authSpy.getUserProfile.and.returnValue(null);
    authSpy.resolveLandingPath.and.returnValue('/dashboard');

    TestBed.configureTestingModule({
      imports: [Login, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: OidcAuthService, useValue: oidcSpy },
        { provide: AuthService, useValue: authSpy },
      ],
    });
    const fixture = TestBed.createComponent(Login);
    component = fixture.componentInstance;
    httpMock = TestBed.inject(HttpTestingController);
    roleContext = TestBed.inject(RoleContextService);
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('lists ROLE_SUPER_ADMIN first in the role picker and keeps every held role', () => {
    component.username = 'tchico1er';
    component.password = 'irrelevant';
    component.submit();
    httpMock
      .expectOne((req) => req.url.endsWith('/auth/login'))
      .flush({
        roleSelectionRequired: true,
        availableRoles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_DOCTOR', 'ROLE_SUPER_ADMIN'],
      });

    expect(component.roleSelectionMode).toBeTrue();
    expect(component.availableRoles[0]).toBe('ROLE_SUPER_ADMIN');
    expect(component.isRecommendedRole('ROLE_SUPER_ADMIN')).toBeTrue();
    expect(component.isRecommendedRole('ROLE_HOSPITAL_ADMIN')).toBeFalse();
    expect(roleContext.heldRoles).toEqual([
      'ROLE_HOSPITAL_ADMIN',
      'ROLE_DOCTOR',
      'ROLE_SUPER_ADMIN',
    ]);
    roleContext.clearSession();
  });

  it('QA PC-2: a sign-in whose first call is refused for a suspended facility gives the form back, with the reason', () => {
    // The scope read is still out when the interceptor, on the 423, remembers the
    // notice and signs out: the read then completes without an answer.
    const bootstrap = new Subject<SessionBootstrapResponse>();
    authSpy.sessionBootstrap.and.returnValue(bootstrap);
    authSpy.getRoles.and.returnValue(['ROLE_DOCTOR']);
    const navigate = spyOn(TestBed.inject(Router), 'navigateByUrl');
    component.username = 'dr.test';
    component.password = 'irrelevant';
    component.submit();
    httpMock
      .expectOne((req) => req.url.endsWith('/auth/login'))
      .flush({ token: 'fake-jwt', id: 'user-1', username: 'dr.test' });
    expect(component.loading).toBeTrue();

    rememberTenantBlock({ code: 'HOSPITAL_SUSPENDED', facilityName: 'Centre Test', reason: null });
    TestBed.inject(SessionEndService).end();

    expect(component.loading).toBeFalse();
    expect(component.error).toBe('LOGIN.FACILITY_SUSPENDED');
    expect(navigate).not.toHaveBeenCalled();
    clearTenantBlock();
    roleContext.clearSession();
  });

  it('« remember my username » keeps the username only, and unticking forgets it', () => {
    localStorage.removeItem('hms.login.rememberedUsername');
    const before = localStorage.length;
    component.username = 'nurse.a';
    component.password = 'irrelevant';
    component.remember = true;
    component.submit();
    httpMock
      .expectOne((req) => req.url.endsWith('/auth/login'))
      .flush({ roleSelectionRequired: true, availableRoles: ['ROLE_NURSE', 'ROLE_DOCTOR'] });
    expect(localStorage.getItem('hms.login.rememberedUsername')).toBe('nurse.a');
    expect(localStorage.length).toBe(before + 1);

    component.loading = false;
    component.remember = false;
    component.submit('ROLE_NURSE');
    httpMock
      .expectOne((req) => req.url.endsWith('/auth/login'))
      .flush({ roleSelectionRequired: true, availableRoles: ['ROLE_NURSE', 'ROLE_DOCTOR'] });
    expect(localStorage.getItem('hms.login.rememberedUsername')).toBeNull();
    roleContext.clearSession();
  });

  it('remembers the canonical username after an e-mail sign-in', () => {
    localStorage.removeItem('hms.login.rememberedUsername');
    component.username = 'patient@example.test';
    component.password = 'irrelevant';
    component.remember = true;
    component.submit();
    httpMock
      .expectOne((req) => req.url.endsWith('/auth/login'))
      .flush({
        username: 'patient.canonical',
        roleSelectionRequired: true,
        availableRoles: ['ROLE_NURSE', 'ROLE_DOCTOR'],
      });
    expect(localStorage.getItem('hms.login.rememberedUsername')).toBe('patient.canonical');
    localStorage.removeItem('hms.login.rememberedUsername');
    roleContext.clearSession();
  });

  it('fills in a remembered username, and is unticked by default otherwise', () => {
    localStorage.removeItem('hms.login.rememberedUsername');
    component.ngOnInit();
    httpMock
      .expectOne((req) => req.url.endsWith('/auth/bootstrap-status'))
      .flush({ allowed: false });
    expect(component.remember).toBeFalse();
    expect(component.username).toBe('');

    localStorage.setItem('hms.login.rememberedUsername', 'nurse.a');
    component.ngOnInit();
    httpMock
      .expectOne((req) => req.url.endsWith('/auth/bootstrap-status'))
      .flush({ allowed: false });
    expect(component.remember).toBeTrue();
    expect(component.username).toBe('nurse.a');
    localStorage.removeItem('hms.login.rememberedUsername');
  });

  it('QA D787: the reset dialog posts what was typed (e-mail, username or phone) as one identifier', () => {
    component.openForgotPassword();
    for (const typed of [' 70 20 20 20 ', 'patient_a3', 'a@b.c']) {
      component.forgotPasswordEmail = typed;
      component.submitForgotPassword();
      const req = httpMock.expectOne((r) => r.url === '/auth/password/request');
      expect(req.request.body).toEqual({ identifier: typed.trim() });
      req.flush(null);
    }
  });

  it('QA D787: the answer is the same neutral one, and sends a holder nothing reached to reception', () => {
    const translate = TestBed.inject(TranslateService);
    spyOn(translate, 'instant').and.callFake((key: string | string[]) => key as string);
    component.openForgotPassword();

    component.forgotPasswordEmail = 'patient_a3';
    component.submitForgotPassword();
    httpMock.expectOne('/auth/password/request').flush(null);
    expect(component.forgotPasswordSuccess).toBe('LOGIN.RESET_REQUEST_ACK');

    component.forgotPasswordSuccess = '';
    component.forgotPasswordEmail = 'nobody';
    component.submitForgotPassword();
    httpMock
      .expectOne('/auth/password/request')
      .flush({ message: 'x' }, { status: 429, statusText: 'Too Many Requests' });
    expect(component.forgotPasswordSuccess).toBe('LOGIN.RESET_REQUEST_ACK');
  });

  it('r81 D4271: the forgotten-username dialog asks the server to send it, and answers the same either way', () => {
    const translate = TestBed.inject(TranslateService);
    spyOn(translate, 'instant').and.callFake((key: string | string[]) => key as string);
    component.openForgotUsername();

    component.forgotUsernameIdentifier = ' awa@exemple.test ';
    component.submitForgotUsername();
    const sent = httpMock.expectOne('/auth/username/reminder');
    expect(sent.request.method).toBe('POST');
    expect(sent.request.body).toEqual({ identifier: 'awa@exemple.test' });
    sent.flush(null);
    expect(component.forgotUsernameAck).toBe('LOGIN.FU_ACK');

    component.openForgotUsername();
    expect(component.forgotUsernameAck).toBe('');
    component.forgotUsernameIdentifier = '70 00 00 00';
    component.submitForgotUsername();
    httpMock
      .expectOne('/auth/username/reminder')
      .flush({ message: 'x' }, { status: 429, statusText: 'Too Many Requests' });
    expect(component.forgotUsernameAck).toBe('LOGIN.FU_ACK');
  });

  it("r81 D4271: pressing the reminder's submit with nothing typed marks the field and sends nothing", () => {
    const fixture = TestBed.createComponent(Login);
    const page = fixture.componentInstance;
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    httpMock.match(() => true).forEach((pending) => pending.flush({}));
    page.openForgotUsername();
    fixture.detectChanges();
    const sent = spyOn(TestBed.inject(HttpClient), 'post').and.callThrough();

    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="forgot-username-submit"]',
      sent,
    });

    expect(marked).toContain('fu-identifier');
    (fixture.nativeElement as HTMLElement).remove();
  });

  it('r81 D4271: an empty identifier posts nothing', () => {
    component.openForgotUsername();
    component.forgotUsernameIdentifier = '  ';
    component.submitForgotUsername();
    httpMock.expectNone('/auth/username/reminder');
    expect(component.forgotUsernameAck).toBe('');
  });

  it('QA D787: an empty identifier asks for one and posts nothing', () => {
    const translate = TestBed.inject(TranslateService);
    spyOn(translate, 'instant').and.callFake((key: string | string[]) => key as string);
    component.openForgotPassword();
    component.forgotPasswordEmail = '   ';
    component.submitForgotPassword();
    httpMock.expectNone('/auth/password/request');
    expect(component.error).toBe('LOGIN.ENTER_RESET_IDENTIFIER');
  });

  it('the resend-activation dialog opens alone and posts the address', () => {
    component.openForgotPassword();
    component.openResendActivation();
    expect(component.resendActivationMode).toBeTrue();
    expect(component.forgotPasswordMode).toBeFalse();

    component.resendActivationEmail = ' a@b.c ';
    component.submitResendActivation();
    const req = httpMock.expectOne(
      (r) =>
        r.method === 'POST' &&
        r.url === '/auth/resend-verification' &&
        r.body?.email === 'a@b.c' &&
        r.urlWithParams === '/auth/resend-verification',
    );
    req.flush({ message: 'If the email is registered, a new verification link has been sent.' });
    expect(component.resendActivationSuccess).toBe('LOGIN.ACTIVATION_LINK_SENT');
    expect(component.resendActivationLoading).toBeFalse();
  });

  it('the resend-activation dialog gives the same answer on a backend error (no enumeration)', () => {
    component.openResendActivation();
    component.resendActivationEmail = 'a@b.c';
    component.submitResendActivation();
    httpMock
      .expectOne((r) => r.url === '/auth/resend-verification')
      .flush({}, { status: 500, statusText: 'Server Error' });
    expect(component.resendActivationSuccess).toBe('LOGIN.ACTIVATION_LINK_SENT');
    expect(component.error).toBe('');
  });

  it('the resend-activation dialog refuses an empty address without a request', () => {
    component.openResendActivation();
    component.submitResendActivation();
    httpMock.expectNone((r) => r.url === '/auth/resend-verification');
    expect(component.error).toBe('LOGIN.ENTER_EMAIL_OR_PHONE');
  });

  it('QA D418: a phone number is sent as the phone, so a phone-only account can ask again', () => {
    component.openResendActivation();
    component.resendActivationEmail = ' +226 70 00 00 00 ';
    component.submitResendActivation();
    const req = httpMock.expectOne(
      (r) =>
        r.url === '/auth/resend-verification' &&
        // QA D542: the phone number is in the body, never in the URL.
        r.body?.phone === '+226 70 00 00 00' &&
        !r.body?.email &&
        r.urlWithParams === '/auth/resend-verification',
    );
    req.flush({});
    expect(component.resendActivationSuccess).toBe('LOGIN.ACTIVATION_LINK_SENT');
  });

  it('seeds globalView=true and clears effective hospital scope after JWT-only login', () => {
    // Sanity: a brand-new RoleContextService starts in non-global view
    // so the assertion below is meaningful.
    expect(roleContext.globalView()).toBeFalse();

    // Stub the bootstrap response BEFORE calling submit — the login
    // response handler fires synchronously on flush and immediately
    // calls auth.sessionBootstrap(); a returnValue set up afterward
    // would resolve to undefined and the .subscribe handler that runs
    // markSuperAdminGlobalDefaults a SECOND time would never fire.
    const bootstrap: SessionBootstrapResponse = {
      userId: 'user-1',
      username: 'tchico1er',
      email: 'tchico1er@example.com',
      firstName: 'Tiego',
      lastName: 'Ouedraogo',
      authSource: 'internal',
      roles: ['ROLE_SUPER_ADMIN'],
      superAdmin: true,
      hospitalAdmin: false,
      primaryHospitalId,
      primaryHospitalName: 'Hospital D',
      permittedHospitalIds: [primaryHospitalId, otherHospitalId],
    };
    authSpy.sessionBootstrap.and.returnValue(of(bootstrap));

    // Drive the password-login form
    component.username = 'tchico1er';
    component.password = 'irrelevant';
    component.submit();

    // /auth/login returns a super-admin token. The .subscribe handler
    // runs synchronously on flush, calling setRoles +
    // markSuperAdminGlobalDefaults, then immediately triggering
    // sessionBootstrap() which (since it's stubbed above) also
    // synchronously runs the bootstrap-response handler that does the
    // second markSuperAdminGlobalDefaults call.
    const loginReq = httpMock.expectOne((req) => req.url.endsWith('/auth/login'));
    expect(loginReq.request.method).toBe('POST');
    loginReq.flush({
      token: 'fake-jwt-super-admin',
      refreshToken: 'fake-refresh',
      id: 'user-1',
      username: 'tchico1er',
      primaryHospitalId,
      hospitalIds: [primaryHospitalId, otherHospitalId],
    });

    expect(roleContext.globalView())
      .withContext('post-login: SUPER_ADMIN MUST land in global view')
      .toBeTrue();

    // The auth interceptor reads effectiveHospitalIdForRequest()
    // before every HTTP call. For SUPER_ADMIN in global view the
    // return MUST be null so no X-Hospital-Id header is sent —
    // otherwise the backend scopes the list to the primary hospital
    // (the exact bug this regression test guards against).
    expect(roleContext.effectiveHospitalIdForRequest())
      .withContext('post-login: SUPER_ADMIN interceptor scope MUST be null')
      .toBeNull();
  });

  it('keeps the selected hospital-admin role when bootstrap lists a super-admin assignment', () => {
    // D1973: account assignments cannot upgrade the role selected at login.
    authSpy.getRoles.and.returnValue(['ROLE_HOSPITAL_ADMIN']); // JWT only

    const upgradedBootstrap: SessionBootstrapResponse = {
      userId: 'user-1',
      username: 'tchico1er',
      email: 'tchico1er@example.com',
      authSource: 'internal',
      roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'], // account holds both; JWT selected HA
      superAdmin: true,
      hospitalAdmin: false,
      primaryHospitalId,
      permittedHospitalIds: [primaryHospitalId, otherHospitalId],
    };
    authSpy.sessionBootstrap.and.returnValue(of(upgradedBootstrap));

    component.username = 'tchico1er';
    component.password = 'irrelevant';
    component.submit();

    const loginReq = httpMock.expectOne((req) => req.url.endsWith('/auth/login'));
    loginReq.flush({
      token: 'fake-jwt-hospital-admin',
      refreshToken: 'fake-refresh',
      id: 'user-1',
      username: 'tchico1er',
      primaryHospitalId,
      hospitalIds: [primaryHospitalId],
    });

    expect(roleContext.activeRole).toBe('ROLE_HOSPITAL_ADMIN');
    expect(roleContext.globalView())
      .withContext('the selected role has no global super-admin view')
      .toBeFalse();
    expect(roleContext.effectiveHospitalIdForRequest())
      .withContext('the selected role keeps its live primary hospital')
      .toBe(primaryHospitalId);
  });

  it('does NOT flip globalView for non-super-admin logins', () => {
    // Negative case: a HOSPITAL_ADMIN logs in with a primary hospital.
    // markSuperAdminGlobalDefaults is a no-op for them, so the
    // interceptor correctly sends X-Hospital-Id = their primary
    // (existing single-tenant behaviour the regression must preserve).
    authSpy.getRoles.and.returnValue(['ROLE_HOSPITAL_ADMIN']);

    const hospitalAdminBootstrap: SessionBootstrapResponse = {
      userId: 'user-2',
      username: 'hospital_admin',
      email: 'hospital_admin@example.com',
      authSource: 'internal',
      roles: ['ROLE_HOSPITAL_ADMIN'],
      superAdmin: false,
      hospitalAdmin: true,
      primaryHospitalId,
      permittedHospitalIds: [primaryHospitalId],
    };
    authSpy.sessionBootstrap.and.returnValue(of(hospitalAdminBootstrap));

    component.username = 'hospital_admin';
    component.password = 'irrelevant';
    component.submit();

    const loginReq = httpMock.expectOne((req) => req.url.endsWith('/auth/login'));
    loginReq.flush({
      token: 'fake-jwt-hospital-admin',
      refreshToken: 'fake-refresh',
      id: 'user-2',
      username: 'hospital_admin',
      primaryHospitalId,
      hospitalIds: [primaryHospitalId],
    });

    expect(roleContext.globalView())
      .withContext('hospital-admin login MUST NOT flip globalView')
      .toBeFalse();
    expect(roleContext.effectiveHospitalIdForRequest())
      .withContext('hospital-admin interceptor scope MUST be the primary hospital')
      .toBe(primaryHospitalId);
  });
});

/**
 * QA D906: the first-run form checks the phone with the server's rule, so an
 * e-mail address a browser autofilled into the phone field is flagged on the
 * field itself, before anything is sent.
 */
describe('Login — bootstrap phone field (QA D906)', () => {
  let httpMock: HttpTestingController;
  let component: Login;
  let host: HTMLElement;
  let fixture: ComponentFixture<Login>;

  beforeEach(() => {
    const oidcSpy = jasmine.createSpyObj<OidcAuthService>('OidcAuthService', [
      'isEnabled',
      'isAvailable',
      'discoveryFailed',
      'login',
    ]);
    oidcSpy.isEnabled.and.returnValue(false);
    oidcSpy.isAvailable.and.returnValue(false);
    oidcSpy.discoveryFailed.and.returnValue(false);

    TestBed.configureTestingModule({
      imports: [Login, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: OidcAuthService, useValue: oidcSpy },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    spyOn(translate, 'instant').and.callFake((key: string | string[]) => key as string);
    fixture = TestBed.createComponent(Login);
    component = fixture.componentInstance;
    host = fixture.nativeElement as HTMLElement;
    httpMock = TestBed.inject(HttpTestingController);

    fixture.detectChanges();
    httpMock.expectOne('/auth/bootstrap-status').flush({ allowed: true });
    fixture.detectChanges();

    component.bootstrap = {
      username: 'first_admin',
      email: 'admin@example.com',
      password: 'Secret123!',
      confirmPassword: 'Secret123!',
      firstName: 'Awa',
      lastName: 'Ouedraogo',
      phoneNumber: '',
    };
  });

  afterEach(() => {
    httpMock.verify();
  });

  const phoneInput = (): HTMLInputElement => host.querySelector<HTMLInputElement>('#bs-phone')!;

  it('keeps the phone and e-mail autocomplete hints distinct and asks for a phone keypad', () => {
    expect(phoneInput().getAttribute('type')).toBe('tel');
    expect(phoneInput().getAttribute('autocomplete')).toBe('tel');
    expect(phoneInput().getAttribute('inputmode')).toBe('tel');
    expect(host.querySelector('#bs-email')!.getAttribute('autocomplete')).toBe('email');
    expect(host.querySelector('#bs-username')!.getAttribute('autocomplete')).toBe('username');
    expect(phoneInput().getAttribute('placeholder')).toBe('LOGIN.PHONE_PLACEHOLDER');
    expect(phoneInput().getAttribute('aria-invalid')).toBeNull();
  });

  it('refuses an e-mail typed into the phone field inline, focused, without calling the API', () => {
    component.bootstrap.phoneNumber = 'admin@example.com';
    component.submitBootstrap();
    fixture.detectChanges();

    httpMock.expectNone('/auth/bootstrap-signup');
    expect(component.bootstrapPhoneError).toBe('USERS.PHONE_INVALID');
    expect(component.error).toBe('');
    expect(phoneInput().getAttribute('aria-invalid')).toBe('true');
    expect(phoneInput().getAttribute('aria-describedby')).toContain('bs-phone-error');
    expect(host.querySelector('#bs-phone-error')?.textContent?.trim()).toBe('USERS.PHONE_INVALID');
    expect(document.activeElement).toBe(phoneInput());
  });

  it('clears the inline error as soon as the phone is edited', async () => {
    // NgModel joins the form in a microtask; wait for it before typing.
    await fixture.whenStable();
    component.bootstrap.phoneNumber = 'admin@example.com';
    component.submitBootstrap();
    fixture.detectChanges();

    const input = phoneInput();
    input.value = '70202020';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();

    expect(component.bootstrapPhoneError).toBe('');
    expect(input.getAttribute('aria-invalid')).toBeNull();
    expect(host.querySelector('#bs-phone-error')).toBeNull();
  });

  for (const accepted of ['70202020', '+22670202020']) {
    it(`accepts ${accepted} and sends it as typed`, () => {
      component.bootstrap.phoneNumber = accepted;
      component.submitBootstrap();

      const req = httpMock.expectOne('/auth/bootstrap-signup');
      expect(req.request.body.phoneNumber).toBe(accepted);
      expect(component.bootstrapPhoneError).toBe('');
      req.flush({ username: 'first_admin' });
    });
  }

  it("keeps the server's message as a fallback banner", () => {
    component.bootstrap.phoneNumber = '70202020';
    component.submitBootstrap();
    httpMock
      .expectOne('/auth/bootstrap-signup')
      .flush({ message: 'server says no' }, { status: 400, statusText: 'Bad Request' });
    expect(component.error).toBe('server says no');
  });
});

describe('Login — the lock-screen lockout notice (D2001)', () => {
  function createWith(reason: string | null, forgot: string | null = null): Login {
    TestBed.configureTestingModule({
      imports: [Login, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        {
          provide: OidcAuthService,
          useValue: jasmine.createSpyObj<OidcAuthService>('OidcAuthService', [
            'isEnabled',
            'isAvailable',
            'discoveryFailed',
            'login',
          ]),
        },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: {
              queryParamMap: convertToParamMap({
                ...(reason === null ? {} : { reason }),
                ...(forgot === null ? {} : { forgot }),
              }),
            },
          },
        },
      ],
    });
    const component = TestBed.createComponent(Login).componentInstance;
    component.ngOnInit();
    TestBed.inject(HttpTestingController).match('/auth/bootstrap-status');
    return component;
  }

  it('shows the lockout message when the lock screen signed the user out', () => {
    expect(createWith('locked').error).toBe('LOGIN.LOCKED_FROM_LOCK_SCREEN');
  });

  it('says the session reached its maximum length when it ended after sign-in', () => {
    expect(createWith('session-ended').error).toBe('LOGIN.SESSION_LIFETIME_REACHED');
  });

  it('shows nothing on an ordinary visit', () => {
    expect(createWith(null).error).toBe('');
  });

  it('says once that the identity provider sign-in was refused, when the tab was sent back for it', () => {
    sessionStorage.setItem('hms.sso.signin', 'refused');
    expect(createWith(null).error).toBe('LOGIN.SSO_SIGN_IN_REFUSED');
    expect(sessionStorage.getItem('hms.sso.signin')).toBeNull();
    TestBed.resetTestingModule();
    sessionStorage.setItem('hms.sso.signin', 'sent');
    expect(createWith(null).error).toBe('');
    sessionStorage.removeItem('hms.sso.signin');
  });

  it('ignores any other reason value', () => {
    expect(createWith('expired').error).toBe('');
  });

  describe("the account's facility is suspended (r123 PC-2)", () => {
    afterEach(() => clearTenantBlock());

    it('says which facility is suspended, with the reason when one was written', () => {
      rememberTenantBlock({
        code: 'HOSPITAL_SUSPENDED',
        facilityName: 'Centre Test',
        reason: 'Audit',
      });
      expect(createWith(null).error).toBe('LOGIN.FACILITY_SUSPENDED_REASON');
      TestBed.resetTestingModule();
      rememberTenantBlock({
        code: 'HOSPITAL_SUSPENDED',
        facilityName: 'Centre Test',
        reason: null,
      });
      expect(createWith(null).error).toBe('LOGIN.FACILITY_SUSPENDED');
    });

    it('says the general sentence for any other block', () => {
      rememberTenantBlock({ code: 'TENANT_BLOCKED', facilityName: null, reason: null });
      expect(createWith(null).error).toBe('LOGIN.TENANT_BLOCKED');
    });

    it('forgets the notice when a new sign-in is sent', () => {
      rememberTenantBlock({ code: 'TENANT_BLOCKED', facilityName: null, reason: null });
      const component = createWith(null);
      component.username = 'someone';
      component.password = 'a-password';
      component.submit();

      expect(pendingTenantBlock()).toBeNull();
      expect(component.error).toBe('');
      TestBed.inject(HttpTestingController).match(() => true);
    });
  });

  it('opens the forgot-password dialog for a reader sent here for a new reset link', () => {
    expect(createWith(null, 'password').forgotPasswordMode).toBeTrue();
    TestBed.resetTestingModule();
    expect(createWith(null).forgotPasswordMode).toBeFalse();
    TestBed.resetTestingModule();
    expect(createWith(null, 'username').forgotPasswordMode).toBeFalse();
  });

  it('opens the help section when the URL targets a hidden action', () => {
    const username = createWith(null, 'username');
    expect(username.helpOpen()).toBeTrue();
    expect(username.forgotUsernameMode).toBeTrue();
    TestBed.resetTestingModule();
    const activation = createWith(null, 'activation');
    expect(activation.helpOpen()).toBeTrue();
    expect(activation.resendActivationMode).toBeTrue();
    TestBed.resetTestingModule();
    expect(createWith(null, 'password').helpOpen()).toBeFalse();
  });
});

describe('Login — split-screen page', () => {
  let fixture: ComponentFixture<Login>;
  let confirmSpy: jasmine.SpyObj<ConfirmService>;
  let translate: TranslateService;
  const originalStore = { app: environment.appStoreUrl, play: environment.playStoreUrl };

  beforeEach(async () => {
    confirmSpy = jasmine.createSpyObj<ConfirmService>('ConfirmService', ['ask']);
    confirmSpy.ask.and.resolveTo(false);
    await TestBed.configureTestingModule({
      imports: [Login, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: ConfirmService, useValue: confirmSpy },
        {
          provide: OidcAuthService,
          useValue: jasmine.createSpyObj<OidcAuthService>('OidcAuthService', [
            'isEnabled',
            'isAvailable',
            'discoveryFailed',
            'login',
          ]),
        },
      ],
    }).compileComponents();
    translate = TestBed.inject(TranslateService);
    environment.appStoreUrl = '';
    environment.playStoreUrl = '';
  });

  afterEach(() => {
    environment.appStoreUrl = originalStore.app;
    environment.playStoreUrl = originalStore.play;
  });

  function render(): HTMLElement {
    fixture = TestBed.createComponent(Login);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('hides the three help actions until the toggle is pressed', () => {
    const el = render();
    const toggle = el.querySelector<HTMLButtonElement>('[data-testid="login-help-toggle"]')!;
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    expect(el.querySelector('[data-testid="resend-activation-link"]')).toBeNull();
    toggle.click();
    fixture.detectChanges();
    expect(toggle.getAttribute('aria-expanded')).toBe('true');
    expect(el.querySelectorAll('[data-testid="login-help-actions"] a.forgot-link').length).toBe(3);
    expect(el.querySelector('[data-testid="resend-activation-link"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="have-a-code-link"]')).not.toBeNull();
  });

  it('keeps the warning icon its full size beside a long error message', () => {
    const el = render();
    document.body.appendChild(el);
    el.style.width = '280px';
    fixture.componentInstance.error =
      'Votre compte est temporairement verrouillé après plusieurs tentatives infructueuses. ' +
      'Réessayez dans quinze minutes ou utilisez le lien de réinitialisation du mot de passe.';
    fixture.detectChanges();
    const icon = el.querySelector<SVGElement>('.error-banner svg')!;
    expect(getComputedStyle(icon).flexShrink).toBe('0');
    expect(icon.getBoundingClientRect().width).toBeCloseTo(20, 0);
    el.remove();
  });

  it('keeps « forgot password » visible beside the remember checkbox', () => {
    const el = render();
    expect(el.querySelector('.form-options .remember-me')).not.toBeNull();
    expect(el.querySelector('.form-options > a.forgot-link')).not.toBeNull();
  });

  it('shows « Bientôt » non-link badges when no store URL is configured', () => {
    translate.setTranslation('fr', {
      LOGIN: { STORE_SOON: 'Bientôt sur', STORE_DOWNLOAD_ON: 'Télécharger sur' },
    });
    translate.use('fr');
    const el = render();
    const apple = el.querySelector('[data-testid="app-store-soon"]')!;
    const google = el.querySelector('[data-testid="play-store-soon"]')!;
    expect(apple.tagName).not.toBe('A');
    expect(apple.hasAttribute('href')).toBeFalse();
    expect(apple.textContent).toContain('Bientôt sur');
    expect(apple.textContent).toContain('App Store');
    expect(google.hasAttribute('href')).toBeFalse();
    expect(google.textContent).toContain('Google Play');
    expect(el.querySelector('[data-testid="app-store-link"]')).toBeNull();
  });

  it('renders real store links with the download wording when URLs are configured', () => {
    translate.setTranslation('fr', {
      LOGIN: { STORE_SOON: 'Bientôt sur', STORE_DOWNLOAD_ON: 'Télécharger sur' },
    });
    translate.use('fr');
    environment.appStoreUrl = 'https://apps.example/app';
    environment.playStoreUrl = 'https://play.example/app';
    const el = render();
    const apple = el.querySelector<HTMLAnchorElement>('[data-testid="app-store-link"]')!;
    expect(apple.getAttribute('href')).toBe('https://apps.example/app');
    expect(apple.textContent).toContain('Télécharger sur');
    expect(el.querySelector('[data-testid="app-store-soon"]')).toBeNull();
    expect(el.querySelector('[data-testid="play-store-link"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="play-store-soon"]')).toBeNull();
  });

  it('turns only the configured badge into a link (Apple only)', () => {
    translate.setTranslation('fr', {
      LOGIN: { STORE_SOON: 'Bientôt sur', STORE_DOWNLOAD_ON: 'Télécharger sur' },
    });
    translate.use('fr');
    environment.appStoreUrl = 'https://apps.example/app';
    const el = render();
    const apple = el.querySelector<HTMLAnchorElement>('[data-testid="app-store-link"]')!;
    expect(apple.getAttribute('href')).toBe('https://apps.example/app');
    expect(apple.textContent).toContain('Télécharger sur');
    const google = el.querySelector('[data-testid="play-store-soon"]')!;
    expect(google.hasAttribute('href')).toBeFalse();
    expect(google.textContent).toContain('Bientôt sur');
    expect(el.querySelector('[data-testid="play-store-link"]')).toBeNull();
  });

  it('turns only the configured badge into a link (Google only)', () => {
    translate.setTranslation('fr', {
      LOGIN: { STORE_SOON: 'Bientôt sur', STORE_AVAILABLE_ON: 'Disponible sur' },
    });
    translate.use('fr');
    environment.playStoreUrl = 'https://play.example/app';
    const el = render();
    const google = el.querySelector<HTMLAnchorElement>('[data-testid="play-store-link"]')!;
    expect(google.getAttribute('href')).toBe('https://play.example/app');
    expect(google.textContent).toContain('Disponible sur');
    const apple = el.querySelector('[data-testid="app-store-soon"]')!;
    expect(apple.hasAttribute('href')).toBeFalse();
    expect(apple.textContent).toContain('Bientôt sur');
    expect(el.querySelector('[data-testid="app-store-link"]')).toBeNull();
  });

  it('never overrides the visible text of its links with an aria-label (WCAG 2.5.3)', () => {
    environment.appStoreUrl = 'https://apps.example/app';
    environment.playStoreUrl = 'https://play.example/app';
    const el = render();
    const links = el.querySelectorAll<HTMLAnchorElement>(
      '.store-badges a, [data-testid="brand-support"] a, [data-testid="legal-links"] a',
    );
    expect(links.length).toBe(6);
    links.forEach((a) => expect(a.hasAttribute('aria-label')).toBeFalse());
  });

  it('shows the support line with a mailto link from the environment', () => {
    const el = render();
    const link = el.querySelector<HTMLAnchorElement>('[data-testid="brand-support"] a')!;
    expect(link.getAttribute('href')).toBe(`mailto:${environment.supportEmail}`);
    expect(link.textContent?.trim()).toBe(environment.supportEmail);
  });

  it('uses the short legal labels, with the full title as a tooltip and no aria-label override', () => {
    translate.setTranslation('fr', {
      LEGAL: {
        PRIVACY: 'Politique de confidentialité',
        PRIVACY_SHORT: 'Politique de confidentialité',
        NOTICE_SHORT: 'Mentions légales',
        TERMS: 'Conditions générales d’utilisation',
        TERMS_SHORT: 'CGU',
      },
    });
    translate.use('fr');
    const el = render();
    const links = el.querySelectorAll<HTMLAnchorElement>('[data-testid="legal-links"] a');
    expect(links.length).toBe(3);
    expect(links[2].textContent?.trim()).toBe('CGU');
    expect(links[2].getAttribute('title')).toBe('Conditions générales d’utilisation');
  });

  it('has a single h1 and a decorative, aria-hidden ring', () => {
    const el = render();
    expect(el.querySelectorAll('h1').length).toBe(1);
    expect(el.querySelector('.brand-ring')?.getAttribute('aria-hidden')).toBe('true');
  });

  it('marks the active language with aria-current', () => {
    const el = render();
    const active = el.querySelectorAll('.lang-option[aria-current="true"]');
    expect(active.length).toBe(1);
    expect(active[0].classList).toContain('active');
  });

  it('says what « remember » keeps: the username, in the visible label itself', () => {
    translate.setTranslation('fr', {
      LOGIN: { REMEMBER_ME: 'Mémoriser mon nom d’utilisateur' },
    });
    translate.use('fr');
    const el = render();
    const label = el.querySelector<HTMLLabelElement>('.form-options .remember-me')!;
    expect(label.textContent!.trim()).toBe('Mémoriser mon nom d’utilisateur');
    // Said on screen, not only in a tooltip a touch screen never shows.
    expect(label.hasAttribute('title')).toBeFalse();
  });

  it('names the help panel in aria-controls only while the panel is in the page', () => {
    const el = render();
    const toggle = el.querySelector<HTMLButtonElement>('[data-testid="login-help-toggle"]')!;
    expect(toggle.hasAttribute('aria-controls')).toBeFalse();
    toggle.click();
    fixture.detectChanges();
    const id = toggle.getAttribute('aria-controls')!;
    expect(id).toBe('login-help-actions');
    expect(el.querySelector(`#${id}`)).not.toBeNull();
    toggle.click();
    fixture.detectChanges();
    expect(toggle.hasAttribute('aria-controls')).toBeFalse();
  });

  it('offers French, English and Spanish in the language switch', () => {
    const el = render();
    for (const lang of ['fr', 'en', 'es']) {
      const option = el.querySelector<HTMLButtonElement>(`[data-testid="login-lang-${lang}"]`);
      expect(option).withContext(lang).not.toBeNull();
      expect(option!.getAttribute('lang')).toBe(lang);
      expect(option!.textContent!.trim()).toBe(lang.toUpperCase());
    }
  });

  it('says « pago por terceros » (tiers payant) in Spanish, not « pago a terceros »', () => {
    expect(es.LOGIN.BRAND_B3_TEXT).toContain('pago por terceros');
    expect(es.LOGIN.BRAND_B3_TEXT).not.toContain('pago a terceros');
  });

  it('places the brand panel after the form: under it on a phone, in reading and Tab order', () => {
    const el = render();
    const side = el.querySelector('.login-side')!;
    const panel = el.querySelector('.brand-panel')!;
    expect(side.compareDocumentPosition(panel) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('the language switch goes through the language service', async () => {
    const el = render();
    const useSpy = spyOn(translate, 'use').and.callThrough();
    el.querySelector<HTMLButtonElement>('[data-testid="login-lang-en"]')!.click();
    await fixture.whenStable();
    expect(confirmSpy.ask).toHaveBeenCalled();
    // A refused confirmation leaves the language untouched.
    expect(useSpy).not.toHaveBeenCalled();
  });
});
