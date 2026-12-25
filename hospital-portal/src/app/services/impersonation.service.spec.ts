import { TranslateService } from '@ngx-translate/core';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withInterceptors, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';

import { of, Subject } from 'rxjs';

import { ImpersonationIdentityChangedError, ImpersonationService } from './impersonation.service';
import { AuthService, LoginUserProfile, SessionBootstrapResponse } from '../auth/auth.service';
import { SessionEndService } from '../core/session-end.service';
import { errorInterceptor } from '../interceptors/error.interceptor';
import { OidcAuthService } from '../auth/oidc-auth.service';
import { provideRouter, Router } from '@angular/router';
import { RoleContextService } from '../core/role-context.service';

/**
 * Minimal RS256-shaped JWT: header.payload.signature, all base64url. The
 * payload is what {@link ImpersonationService} decodes to hydrate roles
 * and tenant claims, so only that segment matters.
 */
function fakeJwt(payload: Record<string, unknown>): string {
  const b64 = (s: string) => btoa(s).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '');
  return `${b64('{"alg":"none"}')}.${b64(JSON.stringify(payload))}.sig`;
}

describe('ImpersonationService', () => {
  function bootstrapForCurrentToken(): SessionBootstrapResponse {
    const parts = (storedToken ?? '').split('.');
    const payload =
      parts.length === 3
        ? (JSON.parse(atob(parts[1].replaceAll('-', '+').replaceAll('_', '/'))) as Record<
            string,
            unknown
          >)
        : null;
    const roles = (payload?.['roles'] as string[] | undefined) ?? storedProfile?.roles ?? [];
    return {
      userId: (payload?.['uid'] as string | undefined) ?? storedProfile?.id ?? 'u',
      username: (payload?.['sub'] as string | undefined) ?? storedProfile?.username ?? 'u',
      email: '',
      authSource: 'internal',
      roles,
      superAdmin: roles.includes('ROLE_SUPER_ADMIN'),
      hospitalAdmin: false,
      primaryHospitalId:
        (payload?.['primaryHospitalId'] as string | undefined) ?? storedProfile?.primaryHospitalId,
      permittedHospitalIds:
        (payload?.['hospitalIds'] as string[] | undefined) ?? storedProfile?.hospitalIds ?? [],
    };
  }

  let service: ImpersonationService;
  let http: HttpTestingController;
  let auth: jasmine.SpyObj<AuthService>;
  let roleContext: jasmine.SpyObj<RoleContextService>;
  let storedToken: string | null;
  let storedProfile: LoginUserProfile | null;
  let held: { token: string | null; profile: LoginUserProfile | null };

  beforeEach(() => {
    storedToken = 'super-admin.jwt';
    storedProfile = {
      id: 'super-id',
      username: 'super.admin',
      email: 'super@example.com',
      roles: ['ROLE_SUPER_ADMIN'],
      active: true,
      hospitalIds: ['h1'],
      primaryHospitalId: 'h1',
    };
    held = { token: null, profile: null };
    auth = jasmine.createSpyObj<AuthService>('AuthService', [
      'getToken',
      'setToken',
      'clearToken',
      'getUserProfile',
      'setUserProfile',
      'getRoles',
      'sessionBootstrap',
      'holdOriginalSession',
      'releaseOriginalSession',
      'noteSupportSessionDropped',
    ]);
    auth.holdOriginalSession.and.callFake((token, profile) => (held = { token, profile }));
    auth.releaseOriginalSession.and.callFake(() => {
      const released = held;
      held = { token: null, profile: null };
      return released;
    });
    auth.getToken.and.callFake(() => storedToken);
    auth.setToken.and.callFake((token: string) => {
      storedToken = token;
    });
    auth.clearToken.and.callFake(() => {
      storedToken = null;
    });
    auth.getUserProfile.and.callFake(() => storedProfile);
    auth.setUserProfile.and.callFake((p: LoginUserProfile) => {
      storedProfile = p;
    });
    auth.getRoles.and.callFake(() => bootstrapForCurrentToken().roles);
    // E9 #55b: the hospital scope comes from GET /auth/session/bootstrap as
    // the CURRENT token's user; the stub answers with what that user's
    // token carries, which is what the live assignment table would say.
    auth.sessionBootstrap.and.callFake(() => of(bootstrapForCurrentToken()));

    roleContext = jasmine.createSpyObj<RoleContextService>('RoleContextService', [
      'setRoles',
      'setProviderUser',
      'markSessionResolved',
      'setPermittedHospitalIds',
      'setWorkHospitals',
      'forgetChosenHospital',
      'markSuperAdminGlobalDefaults',
    ]);
    // activeHospitalId is a setter — install it as a spied property
    Object.defineProperty(roleContext, 'activeHospitalId', {
      configurable: true,
      writable: true,
      value: null,
    });

    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: auth },
        { provide: RoleContextService, useValue: roleContext },
      ],
    });
    service = TestBed.inject(ImpersonationService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    // MVP-4b: tear down any countdown interval the test left armed so it
    // doesn't fire after the spec returns and pollute the next one.
    (service as unknown as { stopCountdown(): void }).stopCountdown();
  });

  function snapshot(token: string | null, profile: LoginUserProfile | null = null): void {
    held = { token, profile };
  }

  it('start() preserves original token + profile, then swaps in impersonation token', () => {
    const targetJwt = fakeJwt({
      sub: 'nurse.alice',
      roles: ['ROLE_NURSE'],
      hospitalIds: ['h2'],
      primaryHospitalId: 'h2',
    });
    service
      .start({ targetUserId: 'u1', reason: 'validating refill bug' }, '123456')
      .subscribe((response) => {
        expect(response.accessToken).toBe(targetJwt);
      });

    const req = http.expectOne('/super-admin/impersonation/start');
    expect(req.request.headers.get('X-Mfa-Token')).toBe('123456');
    // Far-future expiry so the MVP-4b countdown doesn't auto-stop mid-test.
    req.flush({
      accessToken: targetJwt,
      expiresAt: '2099-01-01T00:00:00Z',
      impersonatorUserId: 'super-id',
      impersonatorUsername: 'super.admin',
      targetUserId: 'u1',
      targetUsername: 'nurse.alice',
    });

    // Original session preserved in memory, never in web storage.
    expect(held.token).toBe('super-admin.jwt');
    expect(held.profile?.username).toBe('super.admin');
    for (const storage of [localStorage, sessionStorage]) {
      for (let i = 0; i < storage.length; i++) {
        expect(storage.getItem(storage.key(i)!)).not.toContain('super-admin.jwt');
      }
    }

    expect(auth.setToken).toHaveBeenCalledWith(targetJwt);

    // Role context hydrated from the impersonation JWT (closes #1, #3).
    expect(roleContext.setRoles).toHaveBeenCalledWith(['ROLE_NURSE']);
    expect(roleContext.setPermittedHospitalIds).toHaveBeenCalledWith(['h2']);

    // Profile snapshot reflects the target so the shell renders the right name.
    expect(storedProfile?.username).toBe('nurse.alice');
    expect(storedProfile?.roles).toEqual(['ROLE_NURSE']);

    expect(service.active()?.impersonating).toBeTrue();
    expect(service.isActive()).toBeTrue();
  });

  it('a sign-out during a support session lets it go: no target name, no countdown (review of #1729)', () => {
    const targetJwt = fakeJwt({
      sub: 'patient.fictif',
      roles: ['ROLE_PATIENT'],
      hospitalIds: ['h2'],
    });
    service.start({ targetUserId: 'u1', reason: 'support' }, '123456').subscribe();
    http.expectOne('/super-admin/impersonation/start').flush({
      accessToken: targetJwt,
      expiresAt: '2099-01-01T00:00:00Z',
      impersonatorUserId: 'super-id',
      impersonatorUsername: 'super.admin',
      targetUserId: 'u1',
      targetUsername: 'patient.fictif',
    });
    expect(service.active()?.targetUsername).toBe('patient.fictif');
    expect(service.remainingMs()).not.toBeNull();

    TestBed.inject(SessionEndService).end();

    expect(service.active()).toBeNull();
    expect(service.isActive()).toBeFalse();
    expect(service.expiresAt()).toBeNull();
    expect(service.remainingMs()).toBeNull();
    expect((service as unknown as { countdownHandle: unknown }).countdownHandle).toBeNull();
  });

  describe('sign-out cancels a pending impersonation start', () => {
    /** What AuthService.logout() leaves behind: no token, no profile, then the session's end. */
    function signOut(): void {
      storedToken = null;
      storedProfile = null;
      held = { token: null, profile: null };
      TestBed.inject(SessionEndService).end();
    }

    function expectNoSupportSession(): void {
      expect(service.active()).toBeNull();
      expect(service.isActive()).toBeFalse();
      expect(service.expiresAt()).toBeNull();
      expect(service.remainingMs()).toBeNull();
      expect((service as unknown as { countdownHandle: unknown }).countdownHandle).toBeNull();
      expect(storedToken).toBeNull();
      expect(storedProfile).toBeNull();
      expect(held).toEqual({ token: null, profile: null });
    }

    it('start: the request is cancelled and its answer installs no token, profile, role or countdown', () => {
      let answered = false;
      service
        .start({ targetUserId: 'u1', reason: 'support' }, '123456')
        .subscribe({ next: () => (answered = true) });
      const req = http.expectOne('/super-admin/impersonation/start');
      auth.setToken.calls.reset();
      auth.setUserProfile.calls.reset();
      roleContext.setRoles.calls.reset();

      signOut();

      expect(req.cancelled).toBeTrue();
      expect(answered).toBeFalse();
      expect(auth.setToken).not.toHaveBeenCalled();
      expect(auth.setUserProfile).not.toHaveBeenCalled();
      expect(auth.holdOriginalSession).not.toHaveBeenCalled();
      expect(roleContext.setRoles).not.toHaveBeenCalled();
      http.expectNone('auth/session/bootstrap');
      expectNoSupportSession();
    });

    it('stop: a pending stop restores nothing after the sign-out', () => {
      snapshot('super-admin.jwt', { ...storedProfile! });
      storedToken = 'imp.jwt';
      service.stop().subscribe();
      const req = http.expectOne('/super-admin/impersonation/stop');
      auth.setToken.calls.reset();

      signOut();

      expect(req.cancelled).toBeTrue();
      expect(auth.setToken).not.toHaveBeenCalled();
      expectNoSupportSession();
    });

    it('a pending check of the support session arms no banner and no countdown after the sign-out', () => {
      service.refreshActive().subscribe();
      const req = http.expectOne('/super-admin/impersonation/active');

      signOut();

      expect(req.cancelled).toBeTrue();
      expectNoSupportSession();
    });

    it('the next session starts normally after a sign-out cancelled a pending start', () => {
      service.start({ targetUserId: 'u1', reason: 'support' }, '123456').subscribe();
      http.expectOne('/super-admin/impersonation/start');
      signOut();

      storedToken = 'super-admin-2.jwt';
      storedProfile = {
        id: 'super-id',
        username: 'super.admin',
        email: '',
        roles: ['ROLE_SUPER_ADMIN'],
        active: true,
      };
      const targetJwt = fakeJwt({ sub: 'nurse.alice', roles: ['ROLE_NURSE'] });
      service.start({ targetUserId: 'u1', reason: 'support' }, '654321').subscribe();
      http.expectOne('/super-admin/impersonation/start').flush({
        accessToken: targetJwt,
        expiresAt: '2099-01-01T00:00:00Z',
        impersonatorUserId: 'super-id',
        impersonatorUsername: 'super.admin',
        targetUserId: 'u1',
        targetUsername: 'nurse.alice',
      });

      expect(service.active()?.targetUsername).toBe('nurse.alice');
      expect(storedToken).toBe(targetJwt);
    });
  });

  describe('an identity change drops impersonation answers still on their way (review of #1742)', () => {
    function startAs(username: string): void {
      service.start({ targetUserId: 'u1', reason: 'support' }, '123456').subscribe();
      http.expectOne('/super-admin/impersonation/start').flush({
        accessToken: fakeJwt({ sub: username, roles: ['ROLE_NURSE'] }),
        expiresAt: '2099-01-01T00:00:00Z',
        impersonatorUserId: 'super-id',
        impersonatorUsername: 'super.admin',
        targetUserId: 'u1',
        targetUsername: username,
      });
    }

    it('a late "not impersonating" from the first check keeps the banner and countdown of a session started since', () => {
      service.refreshActive().subscribe();
      const check = http.expectOne('/super-admin/impersonation/active');

      startAs('nurse.alice');

      expect(check.cancelled).toBeTrue();
      expect(service.isActive()).toBeTrue();
      expect(service.active()?.targetUsername).toBe('nurse.alice');
      expect(service.remainingMs()).not.toBeNull();
      expect((service as unknown as { countdownHandle: unknown }).countdownHandle).not.toBeNull();
    });

    it('a start answered after the identity changed installs nothing and fails with the translated reason', () => {
      startAs('nurse.alice');
      let failure: unknown = null;
      service
        .start({ targetUserId: 'u2', reason: 'support' }, '123456')
        .subscribe({ error: (err: unknown) => (failure = err) });
      const late = http.expectOne('/super-admin/impersonation/start');
      service.stop().subscribe();
      http.expectOne('/super-admin/impersonation/stop').flush({ impersonating: false });
      auth.setToken.calls.reset();
      auth.holdOriginalSession.calls.reset();

      late.flush({
        accessToken: fakeJwt({ sub: 'doctor.bob', roles: ['ROLE_DOCTOR'] }),
        expiresAt: '2099-01-01T00:00:00Z',
        impersonatorUserId: 'super-id',
        impersonatorUsername: 'super.admin',
        targetUserId: 'u2',
        targetUsername: 'doctor.bob',
      });

      expect(failure).toEqual(jasmine.any(ImpersonationIdentityChangedError));
      expect(auth.setToken).not.toHaveBeenCalled();
      expect(auth.holdOriginalSession).not.toHaveBeenCalled();
      expect(service.isActive()).toBeFalse();
    });

    it('a sign-out ends a pending start quietly: no error, nothing installed', () => {
      let failed = false;
      let completed = false;
      service.start({ targetUserId: 'u1', reason: 'support' }, '123456').subscribe({
        error: () => (failed = true),
        complete: () => (completed = true),
      });
      http.expectOne('/super-admin/impersonation/start');
      TestBed.inject(SessionEndService).end();
      expect(failed).toBeFalse();
      expect(completed).toBeTrue();
      expect(service.isActive()).toBeFalse();
    });

    describe('an expiry while a stop is pending', () => {
      let outcomes: string[];
      let session: number | null;
      let pending: ReturnType<HttpTestingController['expectOne']>;

      beforeEach(() => {
        outcomes = [];
        startAs('nurse.alice');
        session = service.currentSupportSession();
        service.stop().subscribe({
          next: () => outcomes.push('next'),
          error: () => outcomes.push('error'),
          complete: () => outcomes.push('complete'),
        });
        pending = http.expectOne('/super-admin/impersonation/stop');
        service.forceStop(); // the countdown's expiry
        auth.setToken.calls.reset();
        auth.clearToken.calls.reset();
      });

      it('then success: the answer reaches the caller, and nothing is restored twice', () => {
        pending.flush({ impersonating: false });
        expect(outcomes).toEqual(['next', 'complete']);
        expect(auth.setToken).not.toHaveBeenCalled();
        expect(auth.clearToken).not.toHaveBeenCalled();
      });

      it("then error: the caller's forced stop does nothing and the restored token stays", () => {
        const restored = storedToken;
        pending.error(new ProgressEvent('error'));
        expect(outcomes).toEqual(['error']);
        service.forceStop(session);
        expect(auth.setToken).not.toHaveBeenCalled();
        expect(auth.clearToken).not.toHaveBeenCalled();
        expect(storedToken).toBe(restored);
        expect(storedToken).not.toBeNull();
      });

      it('then an empty answer: the caller completes, nothing is restored twice', () => {
        pending.flush(null);
        expect(outcomes).toEqual(['next', 'complete']);
        expect(auth.setToken).not.toHaveBeenCalled();
        expect(auth.clearToken).not.toHaveBeenCalled();
      });
    });

    it('an old stop answering after a new support session started leaves the new one alone', () => {
      startAs('nurse.alice');
      const first = service.currentSupportSession();
      const outcomes: string[] = [];
      service.stop().subscribe({
        next: () => outcomes.push('next'),
        complete: () => outcomes.push('complete'),
      });
      const old = http.expectOne('/super-admin/impersonation/stop');
      service.forceStop(); // expiry ended the first session
      startAs('doctor.bob');
      auth.setToken.calls.reset();
      auth.clearToken.calls.reset();

      old.flush({ impersonating: false });
      service.forceStop(first); // what the old caller's error path would do

      expect(outcomes).toEqual(['complete']);
      expect(service.isActive()).toBeTrue();
      expect(service.active()?.targetUsername).toBe('doctor.bob');
      expect(auth.setToken).not.toHaveBeenCalled();
      expect(auth.clearToken).not.toHaveBeenCalled();
    });

    it('an old stop failing after a new support session started ends quietly and leaves the new one alone', () => {
      startAs('nurse.alice');
      const outcomes: string[] = [];
      service.stop().subscribe({
        next: () => outcomes.push('next'),
        error: () => outcomes.push('error'),
        complete: () => outcomes.push('complete'),
      });
      const old = http.expectOne('/super-admin/impersonation/stop');
      service.forceStop(); // expiry ended the first session
      startAs('doctor.bob');
      auth.setToken.calls.reset();
      auth.clearToken.calls.reset();

      old.error(new ProgressEvent('error'));

      expect(outcomes).toEqual(['complete']);
      expect(service.isActive()).toBeTrue();
      expect(service.active()?.targetUsername).toBe('doctor.bob');
      expect(auth.setToken).not.toHaveBeenCalled();
      expect(auth.clearToken).not.toHaveBeenCalled();
    });

    describe('with the production error interceptor', () => {
      let navigate: jasmine.Spy;

      beforeEach(() => {
        // The interceptor's refresh path reads these; a refresh would be attempted for the signed-in profile.
        Object.assign(auth, {
          getRefreshToken: jasmine.createSpy('getRefreshToken').and.returnValue(null),
          logout: jasmine.createSpy('logout'),
          refreshTokenRequest: jasmine
            .createSpy('refreshTokenRequest')
            .and.returnValue(new Subject<never>()),
          sessionEnded$: new Subject<void>(),
        });
        TestBed.resetTestingModule();
        TestBed.configureTestingModule({
          providers: [
            provideHttpClient(withXhr(), withInterceptors([errorInterceptor])),
            provideHttpClientTesting(),
            provideRouter([]),
            { provide: AuthService, useValue: auth },
            { provide: RoleContextService, useValue: roleContext },
            { provide: OidcAuthService, useValue: { signInAgain: () => false } },
            { provide: TranslateService, useValue: { instant: (key: string) => key } },
          ],
        });
        service = TestBed.inject(ImpersonationService);
        http = TestBed.inject(HttpTestingController);
        navigate = spyOn(TestBed.inject(Router), 'navigate').and.resolveTo(true);
      });

      it("a 401 on the current session's stop ends it once and restores the super-admin, with no refresh or sign-out", () => {
        startAs('nurse.alice');
        const outcomes: string[] = [];
        service.stop().subscribe({
          next: () => outcomes.push('next'),
          error: () => outcomes.push('error'),
        });
        auth.setToken.calls.reset();

        http
          .expectOne('/super-admin/impersonation/stop')
          .flush(null, { status: 401, statusText: 'Unauthorized' });

        expect(outcomes).toEqual(['error']);
        expect(service.isActive()).toBeFalse();
        expect(auth.setToken).toHaveBeenCalledOnceWith('super-admin.jwt');
        expect(navigate).toHaveBeenCalledOnceWith(['/super-admin']);
        http.expectNone('/auth/token/refresh');
      });

      it('expiry, then a late 401 on the stop, then a new start: no refresh, and the new session keeps its token', () => {
        startAs('nurse.alice');
        const outcomes: string[] = [];
        service.stop().subscribe({
          next: () => outcomes.push('next'),
          error: () => outcomes.push('error'),
        });
        const old = http.expectOne('/super-admin/impersonation/stop');
        service.forceStop(); // expiry restored the super-admin

        old.flush(null, { status: 401, statusText: 'Unauthorized' });
        expect(
          (auth as unknown as { refreshTokenRequest: jasmine.Spy }).refreshTokenRequest,
        ).not.toHaveBeenCalled();
        expect(outcomes).toEqual(['error']);

        startAs('doctor.bob');
        const bobToken = storedToken;
        http.expectNone('/auth/token/refresh');
        expect(service.isActive()).toBeTrue();
        expect(storedToken).toBe(bobToken);
      });

      it('an old stop answered 401 after a new support session started ends quietly and leaves the new one alone', () => {
        startAs('nurse.alice');
        const outcomes: string[] = [];
        service.stop().subscribe({
          next: () => outcomes.push('next'),
          error: () => outcomes.push('error'),
          complete: () => outcomes.push('complete'),
        });
        const old = http.expectOne('/super-admin/impersonation/stop');
        service.forceStop(); // expiry ended the first session
        startAs('doctor.bob');
        auth.setToken.calls.reset();
        auth.clearToken.calls.reset();

        old.flush(null, { status: 401, statusText: 'Unauthorized' });

        expect(outcomes).toEqual(['complete']);
        expect(service.isActive()).toBeTrue();
        expect(service.active()?.targetUsername).toBe('doctor.bob');
        expect(auth.setToken).not.toHaveBeenCalled();
        expect(auth.clearToken).not.toHaveBeenCalled();
        expect(navigate).not.toHaveBeenCalledWith(['/super-admin']);
      });
    });

    it('a sign-out during a pending stop completes it with no answer and restores nothing', () => {
      startAs('nurse.alice');
      const outcomes: string[] = [];
      service.stop().subscribe({
        next: () => outcomes.push('next'),
        complete: () => outcomes.push('complete'),
      });
      const req = http.expectOne('/super-admin/impersonation/stop');
      auth.setToken.calls.reset();
      TestBed.inject(SessionEndService).end();
      expect(req.cancelled).toBeTrue();
      expect(outcomes).toEqual(['complete']);
      expect(auth.setToken).not.toHaveBeenCalled();
    });

    it('a repeated forced stop does nothing', () => {
      startAs('nurse.alice');
      service.forceStop();
      auth.setToken.calls.reset();
      auth.clearToken.calls.reset();
      service.forceStop();
      expect(auth.setToken).not.toHaveBeenCalled();
      expect(auth.clearToken).not.toHaveBeenCalled();
    });

    it('a start answered under the same identity still reaches its caller', () => {
      let answered = false;
      service
        .start({ targetUserId: 'u1', reason: 'support' }, '123456')
        .subscribe({ next: () => (answered = true) });
      http.expectOne('/super-admin/impersonation/start').flush({
        accessToken: fakeJwt({ sub: 'nurse.alice', roles: ['ROLE_NURSE'] }),
        expiresAt: '2099-01-01T00:00:00Z',
        impersonatorUserId: 'super-id',
        impersonatorUsername: 'super.admin',
        targetUserId: 'u1',
        targetUsername: 'nurse.alice',
      });
      expect(answered).toBeTrue();
      expect(service.isActive()).toBeTrue();
    });
  });

  it('selectableRoles() reads the target roles a support session may act through', () => {
    let roles: string[] | undefined;
    service.selectableRoles('u1').subscribe((r) => (roles = r));

    const req = http.expectOne(
      (r) => r.url === '/super-admin/impersonation/roles' && r.params.get('targetUserId') === 'u1',
    );
    expect(req.request.method).toBe('GET');
    req.flush({ roles: ['ROLE_NURSE', 'ROLE_HOSPITAL_ADMIN'] });

    expect(roles).toEqual(['ROLE_NURSE', 'ROLE_HOSPITAL_ADMIN']);
  });

  it('start() sends the chosen role of the target', () => {
    service
      .start({ targetUserId: 'u1', reason: 'validating refill bug', role: 'ROLE_NURSE' })
      .subscribe();

    const req = http.expectOne('/super-admin/impersonation/start');
    expect(req.request.body).toEqual({
      targetUserId: 'u1',
      reason: 'validating refill bug',
      role: 'ROLE_NURSE',
    });
    req.flush({
      accessToken: fakeJwt({ sub: 'nurse.alice', roles: ['ROLE_NURSE'] }),
      expiresAt: '2099-01-01T00:00:00Z',
      impersonatorUserId: 'super-id',
      impersonatorUsername: 'super.admin',
      targetUserId: 'u1',
      targetUsername: 'nurse.alice',
      role: 'ROLE_NURSE',
    });
    // The re-hydration the start triggers.
    http.match('auth/session/bootstrap').forEach((r) => r.flush({}));
  });

  it('stop() restores original token, profile, and role context', () => {
    snapshot('super-admin.jwt', {
      id: 'super-id',
      username: 'super.admin',
      email: 'super@example.com',
      roles: ['ROLE_SUPER_ADMIN'],
      active: true,
      hospitalIds: ['h1'],
      primaryHospitalId: 'h1',
    });
    storedToken = 'imp.jwt';

    service.stop().subscribe();
    http.expectOne('/super-admin/impersonation/stop').flush({ impersonating: false });

    expect(auth.setToken).toHaveBeenCalledWith('super-admin.jwt');
    expect(roleContext.setRoles).toHaveBeenCalledWith(['ROLE_SUPER_ADMIN']);
    expect(roleContext.setPermittedHospitalIds).toHaveBeenCalledWith(['h1']);
    expect(storedProfile?.username).toBe('super.admin');

    // Snapshots cleared so a future impersonation re-snapshots cleanly.
    expect(held.token).toBeNull();
    expect(held.profile).toBeNull();

    expect(service.active()?.impersonating).toBeFalse();
    expect(service.isActive()).toBeFalse();
  });

  it('D1973: a legacy profile snapshot cannot replace the restored token roles while bootstrap is pending', () => {
    const bootstrap = new Subject<SessionBootstrapResponse>();
    auth.sessionBootstrap.and.returnValue(bootstrap);
    snapshot(fakeJwt({ roles: ['ROLE_SUPER_ADMIN'] }), {
      id: 'super-id',
      username: 'synthetic.super',
      email: 'synthetic@example.test',
      roles: ['ROLE_SUPER_ADMIN', 'ROLE_DOCTOR'],
      hospitalIds: ['h1'],
      primaryHospitalId: 'h1',
    } as LoginUserProfile);
    storedToken = fakeJwt({ roles: ['ROLE_NURSE'] });
    service.stop().subscribe();
    http.expectOne('/super-admin/impersonation/stop').flush({ impersonating: false });
    expect(roleContext.setRoles).toHaveBeenCalledWith(['ROLE_SUPER_ADMIN']);
    expect(roleContext.setRoles).not.toHaveBeenCalledWith(['ROLE_SUPER_ADMIN', 'ROLE_DOCTOR']);
    bootstrap.complete();
  });

  it('forceStop() drops the impersonation token without hitting the server', () => {
    snapshot('super-admin.jwt');
    service.active.set({ impersonating: true, targetUsername: 'nurse.alice' });

    service.forceStop();

    expect(auth.setToken).toHaveBeenCalledWith('super-admin.jwt');
    expect(service.active()?.impersonating).toBeFalse();
  });

  it('R115: a forced stop tells the next refresh that the support session was dropped', () => {
    snapshot('super-admin.jwt');
    storedToken = 'support-session.jwt';
    service.active.set({ impersonating: true, targetUsername: 'nurse.alice' });

    service.forceStop();

    // Named by the support session's own token, read before the super-admin's replaced it.
    expect(auth.noteSupportSessionDropped).toHaveBeenCalledOnceWith('support-session.jwt');
    // Said after the super-admin's own token is back: the refresh it prepares is theirs.
    expect(auth.setToken).toHaveBeenCalledBefore(auth.noteSupportSessionDropped);
  });

  it('R115: a forced stop with no support session on screen says nothing to the server', () => {
    service.forceStop();

    expect(auth.noteSupportSessionDropped).not.toHaveBeenCalled();
  });

  it('R115: a stop the server answered needs no such notice', () => {
    snapshot('super-admin.jwt');
    service.active.set({ impersonating: true, targetUsername: 'nurse.alice' });

    service.stop().subscribe();
    http.expectOne('/super-admin/impersonation/stop').flush({ impersonating: false });

    expect(auth.noteSupportSessionDropped).not.toHaveBeenCalled();
  });

  it('refreshActive() mirrors the server response into the signal', () => {
    service.refreshActive().subscribe();
    http.expectOne('/super-admin/impersonation/active').flush({
      impersonating: true,
      impersonatorUsername: 'super.admin',
      targetUsername: 'nurse.alice',
    });

    expect(service.active()?.impersonating).toBeTrue();
    expect(service.active()?.targetUsername).toBe('nurse.alice');
    expect(service.isActive()).toBeTrue();
  });

  // ── MVP-4b countdown ──────────────────────────────────────────────

  it('start() arms a countdown signal from the server-issued expiresAt', () => {
    const targetJwt = fakeJwt({ sub: 'nurse.alice', roles: ['ROLE_NURSE'] });
    const futureExpiry = new Date(Date.now() + 30 * 60 * 1000).toISOString(); // 30 min out

    service.start({ targetUserId: 'u1', reason: 'support' }, '123456').subscribe();
    http.expectOne('/super-admin/impersonation/start').flush({
      accessToken: targetJwt,
      expiresAt: futureExpiry,
      impersonatorUserId: 'super-id',
      impersonatorUsername: 'super.admin',
      targetUserId: 'u1',
      targetUsername: 'nurse.alice',
    });

    expect(service.expiresAt()?.toISOString()).toBe(futureExpiry);
    const remaining = service.remainingMs();
    expect(remaining).not.toBeNull();
    // Remaining is computed against Date.now(), so it's <= 30 min
    // and > 29 min in any reasonable test runtime.
    expect(remaining!).toBeGreaterThan(29 * 60 * 1000);
    expect(remaining!).toBeLessThanOrEqual(30 * 60 * 1000);
  });

  it('nearingExpiry() flips true once remaining drops below 2 minutes', () => {
    const targetJwt = fakeJwt({ sub: 'nurse.alice', roles: ['ROLE_NURSE'] });
    // Start with 90 seconds remaining → nearingExpiry should be true.
    const soonExpiry = new Date(Date.now() + 90 * 1000).toISOString();

    service.start({ targetUserId: 'u1', reason: 'support' }, '123456').subscribe();
    http.expectOne('/super-admin/impersonation/start').flush({
      accessToken: targetJwt,
      expiresAt: soonExpiry,
      impersonatorUserId: 'super-id',
      impersonatorUsername: 'super.admin',
      targetUserId: 'u1',
      targetUsername: 'nurse.alice',
    });

    expect(service.isActive()).toBeTrue();
    expect(service.nearingExpiry()).toBeTrue();
  });

  it('forceStops via the countdown when expiry has already elapsed', () => {
    // start() snapshots the current token as the "original"; storedToken
    // is already 'super-admin.jwt' from the outer beforeEach so the
    // post-auto-stop restore should set it back to that value.
    const targetJwt = fakeJwt({ sub: 'nurse.alice', roles: ['ROLE_NURSE'] });
    // Expiry already in the past → tickCountdown immediately fires
    // forceStop() inside the start() tap callback.
    const pastExpiry = new Date(Date.now() - 1000).toISOString();

    service.start({ targetUserId: 'u1', reason: 'support' }, '123456').subscribe();
    http.expectOne('/super-admin/impersonation/start').flush({
      accessToken: targetJwt,
      expiresAt: pastExpiry,
      impersonatorUserId: 'super-id',
      impersonatorUsername: 'super.admin',
      targetUserId: 'u1',
      targetUsername: 'nurse.alice',
    });

    // forceStop ran → original session restored, banner hidden.
    expect(service.isActive()).toBeFalse();
    expect(service.expiresAt()).toBeNull();
    // Two setToken calls in order: 1) impersonation token, 2) restore of the
    // snapshotted original.
    expect(auth.setToken).toHaveBeenCalledWith(targetJwt);
    expect(auth.setToken).toHaveBeenCalledWith('super-admin.jwt');
  });

  it('refreshActive() re-arms the countdown after a page refresh', () => {
    const futureExpiry = new Date(Date.now() + 10 * 60 * 1000).toISOString();

    service.refreshActive().subscribe();
    http.expectOne('/super-admin/impersonation/active').flush({
      impersonating: true,
      impersonatorUsername: 'super.admin',
      targetUsername: 'nurse.alice',
      expiresAt: futureExpiry,
    });

    expect(service.expiresAt()?.toISOString()).toBe(futureExpiry);
    expect(service.remainingMs()).toBeGreaterThan(9 * 60 * 1000);
  });

  it('refreshActive() with impersonating=false stops the countdown', () => {
    // Arm a countdown first.
    const targetJwt = fakeJwt({ sub: 'nurse.alice', roles: ['ROLE_NURSE'] });
    service.start({ targetUserId: 'u1', reason: 'support' }, '123456').subscribe();
    http.expectOne('/super-admin/impersonation/start').flush({
      accessToken: targetJwt,
      expiresAt: new Date(Date.now() + 10 * 60 * 1000).toISOString(),
      impersonatorUserId: 'super-id',
      impersonatorUsername: 'super.admin',
      targetUserId: 'u1',
      targetUsername: 'nurse.alice',
    });
    expect(service.remainingMs()).not.toBeNull();

    // Now simulate a refresh that finds the session ended server-side.
    service.refreshActive().subscribe();
    http.expectOne('/super-admin/impersonation/active').flush({ impersonating: false });

    expect(service.expiresAt()).toBeNull();
    expect(service.remainingMs()).toBeNull();
  });
});
