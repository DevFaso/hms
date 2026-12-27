import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { ToastService } from '../core/toast.service';
import {
  HttpClient,
  HttpContext,
  HttpErrorResponse,
  HttpHeaders,
  provideHttpClient,
  withInterceptors,
  withXhr,
} from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router } from '@angular/router';
import { defer, of, throwError, Subject, TimeoutError } from 'rxjs';

import {
  errorInterceptor,
  clearReportedSilent403s,
  CREDENTIAL_CHECK_PATTERNS,
  PRE_SESSION_CHECK_PATTERNS,
  REFRESH_SUPERSEDED_DELAY_MS,
  REFRESH_SUPERSEDED_RETRIES,
} from './error.interceptor';
import { AuthService } from '../auth/auth.service';
import { OidcAuthService } from '../auth/oidc-auth.service';
import { targetHospitalRequestOptions } from '../core/request-scope';
import { RoleContextService } from '../core/role-context.service';
import { SessionScopeService } from '../core/session-scope.service';
import { ImpersonationService, SUPPORT_SESSION } from '../services/impersonation.service';
import { TranslateService } from '@ngx-translate/core';
import { DowntimeService } from '../services/downtime.service';
import { STEP_UP_REQUEST } from '../services/step-up';
import { SESSION_RESTORE_REQUEST } from '../auth/session-lifetime';
import { backgroundRequestOptions } from '../services/ws-transport';
import { IdleService } from '../core/idle.service';
import { SessionEndService } from '../core/session-end.service';
import { clearTenantBlock, pendingTenantBlock } from '../core/tenant-block-notice';

describe('errorInterceptor', () => {
  let http: HttpClient;
  let httpMock: HttpTestingController;
  let auth: jasmine.SpyObj<AuthService>;
  let router: jasmine.SpyObj<Router>;
  let impersonation: jasmine.SpyObj<ImpersonationService>;
  let toast: ToastService;
  let sessionScope: jasmine.SpyObj<SessionScopeService>;
  let selectedHospital: string | null;
  let noteRefusal: jasmine.Spy;
  let signInAgain: jasmine.Spy;

  beforeEach(() => {
    clearReportedSilent403s();
    auth = jasmine.createSpyObj(
      'AuthService',
      [
        'getRefreshToken',
        'getUserProfile',
        'setUserProfile',
        'logout',
        'refreshTokenRequest',
        'setToken',
        'setRefreshToken',
        'getToken',
        'isExpired',
        'isTokenForShownAccount',
        'endLocalSession',
      ],
      { sessionEnded$: new Subject<void>() },
    );
    auth.isTokenForShownAccount.and.returnValue(true);
    auth.getToken.and.returnValue(null);
    auth.isExpired.and.returnValue(true);
    auth.getRefreshToken.and.returnValue(null);
    auth.getUserProfile.and.returnValue(null);
    router = jasmine.createSpyObj('Router', ['navigate']);
    router.navigate.and.resolveTo(true);
    signInAgain = jasmine.createSpy('signInAgain').and.returnValue(false);
    impersonation = jasmine.createSpyObj('ImpersonationService', [
      'isActive',
      'forceStop',
      'currentSupportSession',
    ]);
    impersonation.isActive.and.returnValue(false);
    impersonation.currentSupportSession.and.returnValue(null);
    sessionScope = jasmine.createSpyObj('SessionScopeService', ['hydrate', 'forgetHospital']);
    sessionScope.hydrate.and.returnValue(of(null));
    selectedHospital = 'hospital-a';

    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withXhr(), withInterceptors([errorInterceptor])),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: auth },
        { provide: OidcAuthService, useValue: { signInAgain } },
        { provide: Router, useValue: router },
        { provide: ImpersonationService, useValue: impersonation },
        { provide: TranslateService, useValue: { instant: (key: string) => key } },
        { provide: SessionScopeService, useValue: sessionScope },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => false,
            effectiveHospitalIdForRequest: () => selectedHospital,
            noteRefusal: (noteRefusal = jasmine.createSpy('noteRefusal')),
          },
        },
      ],
    });
    http = TestBed.inject(HttpClient);
    httpMock = TestBed.inject(HttpTestingController);
    toast = TestBed.inject(ToastService);
    spyOn(toast, 'warning').and.callThrough();
  });

  afterEach(() => httpMock.verify());

  it('rechecks both the initiating and queued staff writes after successful refresh', () => {
    auth.getToken.and.returnValue('expired');
    auth.getRefreshToken.and.returnValue('r1');
    const refresh = new Subject<{ accessToken: string; refreshToken: string }>();
    auth.refreshTokenRequest.and.returnValue(refresh);
    const refused = jasmine.createSpy('refused');
    for (const path of ['/first', '/queued']) {
      http.post(path, {}, targetHospitalRequestOptions('hospital-a')).subscribe({ error: refused });
      httpMock.expectOne(path).flush(null, { status: 401, statusText: 'Unauthorized' });
    }
    selectedHospital = 'hospital-b';
    refresh.next({ accessToken: 'fresh', refreshToken: 'r2' });
    refresh.complete();
    expect(auth.setToken).toHaveBeenCalled();
    expect(refused).toHaveBeenCalledTimes(2);
    expect(refused.calls.allArgs().map((args) => args[0].status)).toEqual([403, 403]);
    httpMock.expectNone('/first');
    httpMock.expectNone('/queued');
  });

  it('navigation away does not cancel the shared refresh or fail queued requests', () => {
    auth.getRefreshToken.and.returnValue('r1');
    const refresh = new Subject<{ accessToken: string; refreshToken: string }>();
    auth.refreshTokenRequest.and.returnValue(refresh);
    const owner = http
      .get('/first-page')
      .subscribe({ error: () => fail('cancelled owner errored') });
    httpMock.expectOne('/first-page').flush(null, { status: 401, statusText: 'Unauthorized' });
    let body: unknown;
    const error = jasmine.createSpy('queued error');
    http.get('/other-page').subscribe({ next: (value) => (body = value), error });
    httpMock.expectOne('/other-page').flush(null, { status: 401, statusText: 'Unauthorized' });
    owner.unsubscribe();
    expect(refresh.observed).toBeTrue();
    expect(error).not.toHaveBeenCalled();
    refresh.next({ accessToken: 'new-token', refreshToken: 'r2' });
    refresh.complete();
    const queuedRetry = httpMock.expectOne('/other-page');
    expect(queuedRetry.request.headers.get('Authorization')).toBe('Bearer new-token');
    queuedRetry.flush({ ok: true });
    httpMock.expectNone('/first-page');
    expect(body).toEqual({ ok: true });
    expect(error).not.toHaveBeenCalled();
    expect(auth.refreshTokenRequest).toHaveBeenCalledTimes(1);
    expect(auth.logout).not.toHaveBeenCalled();
  });

  it('a genuine refresh rejection still fails waiters once and ends the session', () => {
    auth.getRefreshToken.and.returnValue('r1');
    auth.logout.and.callFake(() => (auth.sessionEnded$ as Subject<void>).next());
    const refresh = new Subject<{ accessToken: string; refreshToken: string }>();
    auth.refreshTokenRequest.and.returnValue(refresh);
    const ownerError = jasmine.createSpy('owner error');
    const waiterError = jasmine.createSpy('waiter error');
    http.get('/owner').subscribe({ error: ownerError });
    httpMock.expectOne('/owner').flush(null, { status: 401, statusText: 'Unauthorized' });
    http.get('/waiter').subscribe({ error: waiterError });
    httpMock.expectOne('/waiter').flush(null, { status: 401, statusText: 'Unauthorized' });
    refresh.error(new HttpErrorResponse({ status: 401 }));
    expect(ownerError).toHaveBeenCalledTimes(1);
    expect(waiterError).toHaveBeenCalledTimes(1);
    expect(auth.logout).toHaveBeenCalledTimes(1);
    expect(auth.setToken).not.toHaveBeenCalled();
  });

  it('review of #1742: a refresh pending when a support session starts installs nothing; the next one works', () => {
    auth.getRefreshToken.and.returnValue('r1');
    const refresh = new Subject<{ accessToken: string; refreshToken: string }>();
    auth.refreshTokenRequest.and.returnValue(refresh);
    const ownerError = jasmine.createSpy('owner error');
    const waiterError = jasmine.createSpy('waiter error');
    let ownerDone = false;
    let waiterDone = false;
    http.get('/data').subscribe({ error: ownerError, complete: () => (ownerDone = true) });
    http.get('/other').subscribe({ error: waiterError, complete: () => (waiterDone = true) });
    httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });
    httpMock.expectOne('/other').flush(null, { status: 401, statusText: 'Unauthorized' });

    TestBed.inject(SessionEndService).changeIdentity(); // a support session starts (or ends)

    expect(refresh.observed).toBeFalse();
    refresh.next({ accessToken: 'late-token', refreshToken: 'late-refresh' });
    expect(auth.setToken).not.toHaveBeenCalled();
    expect(auth.setRefreshToken).not.toHaveBeenCalled();
    expect(ownerError).not.toHaveBeenCalled();
    expect(waiterError).not.toHaveBeenCalled();
    expect(ownerDone).toBeTrue();
    expect(waiterDone).toBeTrue();
    expect(auth.logout).not.toHaveBeenCalled();
    httpMock.expectNone('/data');
    httpMock.expectNone('/other');

    // Refresh ownership is released: the next refresh is asked for and installs its token.
    auth.refreshTokenRequest.and.returnValue(of({ accessToken: 'new-token', refreshToken: 'r2' }));
    http.get('/later').subscribe();
    httpMock.expectOne('/later').flush(null, { status: 401, statusText: 'Unauthorized' });
    httpMock.expectOne('/later').flush({});
    expect(auth.refreshTokenRequest).toHaveBeenCalledTimes(2);
    expect(auth.setToken).toHaveBeenCalledOnceWith('new-token');
  });

  it('an explicit logout cancels the refresh and never restores credentials', () => {
    auth.getRefreshToken.and.returnValue('r1');
    const refresh = new Subject<{ accessToken: string; refreshToken: string }>();
    auth.refreshTokenRequest.and.returnValue(refresh);
    const error = jasmine.createSpy('request error');
    http.get('/data').subscribe({ error });
    httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });
    (auth.sessionEnded$ as Subject<void>).next();
    expect(refresh.observed).toBeFalse();
    refresh.next({ accessToken: 'late-token', refreshToken: 'late-refresh' });
    expect(auth.setToken).not.toHaveBeenCalled();
    expect(error).not.toHaveBeenCalled();
    // The logout also releases refresh ownership for a later session.
    auth.refreshTokenRequest.and.returnValue(of({ accessToken: 'new-token', refreshToken: 'r2' }));
    http.get('/later-session').subscribe();
    httpMock.expectOne('/later-session').flush(null, { status: 401, statusText: 'Unauthorized' });
    httpMock.expectOne('/later-session').flush({});
    expect(auth.refreshTokenRequest).toHaveBeenCalledTimes(2);
  });

  it('a shared refresh remains bounded when all page subscribers leave', fakeAsync(() => {
    auth.getRefreshToken.and.returnValue('r1');
    const refresh = new Subject<{ accessToken: string; refreshToken: string }>();
    auth.refreshTokenRequest.and.returnValue(refresh);
    const owner = http.get('/data').subscribe();
    httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });
    owner.unsubscribe();
    tick(20_000);
    expect(refresh.observed).toBeFalse();
    expect(auth.logout).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
  }));

  it('a stalled refresh fails owner and waiters without losing their session or the next retry', fakeAsync(() => {
    auth.getRefreshToken.and.returnValue('r1');
    const refresh = new Subject<{ accessToken: string; refreshToken: string }>();
    auth.refreshTokenRequest.and.returnValue(refresh);
    const errors: unknown[] = [];
    for (const url of ['/owner', '/waiter']) {
      http.get(url).subscribe({ error: (error) => errors.push(error) });
      httpMock.expectOne(url).flush(null, { status: 401, statusText: 'Unauthorized' });
    }
    tick(20_000);
    expect(errors.length).toBe(2);
    expect(errors.every((error) => error instanceof TimeoutError)).toBeTrue();
    expect(refresh.observed).toBeFalse();
    expect(auth.logout).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
    auth.refreshTokenRequest.and.returnValue(
      of({ accessToken: 'later-token', refreshToken: 'r2' }),
    );
    http.get('/manual-retry').subscribe();
    httpMock.expectOne('/manual-retry').flush(null, { status: 401, statusText: 'Unauthorized' });
    httpMock.expectOne('/manual-retry').flush({ ok: true });
    expect(auth.refreshTokenRequest).toHaveBeenCalledTimes(2);
  }));

  for (const status of [0, 500, 502, 503, 504]) {
    it(`a refresh transport failure (${status}) reaches every waiter as session unavailability without signing out`, () => {
      auth.getRefreshToken.and.returnValue('r1');
      const refresh = new Subject<{ accessToken: string; refreshToken: string }>();
      auth.refreshTokenRequest.and.returnValue(refresh);
      const errors: unknown[] = [];
      for (const url of ['/owner', '/waiter']) {
        http.get(url).subscribe({ error: (error) => errors.push(error) });
        httpMock.expectOne(url).flush(null, { status: 401, statusText: 'Unauthorized' });
      }
      const failure = new HttpErrorResponse({ status, error: { code: 'REQUEST_TIMEOUT' } });
      refresh.error(failure);
      expect(errors.length).toBe(2);
      expect(errors[0]).toBe(errors[1]);
      expect((errors[0] as HttpErrorResponse).status).toBe(503);
      expect((errors[0] as HttpErrorResponse).error).toEqual({
        code: 'SESSION_REFRESH_UNAVAILABLE',
      });
      expect(auth.logout).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
      expect(auth.setToken).not.toHaveBeenCalled();
    });
  }

  it('an exhausted refresh 409 never asks either invoice caller to bypass the duplicate guard', fakeAsync(() => {
    auth.getRefreshToken.and.returnValue('r1');
    auth.refreshTokenRequest.and.returnValue(
      defer(() => throwError(() => new HttpErrorResponse({ status: 409 }))),
    );
    const errors: HttpErrorResponse[] = [];
    for (const url of ['/billing-invoices', '/billing-invoices/queued']) {
      http.post(url, { supplementary: false }).subscribe({ error: (error) => errors.push(error) });
      httpMock.expectOne(url).flush(null, { status: 401, statusText: 'Unauthorized' });
    }
    tick(
      (REFRESH_SUPERSEDED_DELAY_MS *
        REFRESH_SUPERSEDED_RETRIES *
        (REFRESH_SUPERSEDED_RETRIES + 1)) /
        2,
    );
    expect(errors.length).toBe(2);
    for (const error of errors) {
      expect(error.status).toBe(503);
      expect(error.error).toEqual({ code: 'SESSION_REFRESH_UNAVAILABLE' });
    }
    httpMock.expectNone('/billing-invoices');
    expect(auth.logout).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
  }));

  for (const status of [400, 403, 410]) {
    it(`a real refresh rejection (${status}) still ends the session`, () => {
      auth.getRefreshToken.and.returnValue('r1');
      auth.refreshTokenRequest.and.returnValue(throwError(() => new HttpErrorResponse({ status })));
      http.get('/owner').subscribe({ error: () => undefined });
      httpMock.expectOne('/owner').flush(null, { status: 401, statusText: 'Unauthorized' });
      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(router.navigate).toHaveBeenCalledWith(['/login']);
    });
  }

  it('a refresh refused at the session lifetime signs in again with the reason', () => {
    auth.getRefreshToken.and.returnValue('r1');
    auth.refreshTokenRequest.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 401,
            headers: new HttpHeaders({
              'WWW-Authenticate':
                'Bearer realm="Hospital", error="invalid_token", error_description="session_lifetime"',
            }),
          }),
      ),
    );
    http.get('/owner').subscribe({ error: () => undefined });
    httpMock.expectOne('/owner').flush(null, { status: 401, statusText: 'Unauthorized' });
    expect(auth.logout).toHaveBeenCalledTimes(1);
    expect(router.navigate).toHaveBeenCalledOnceWith(['/login'], {
      queryParams: { reason: 'session-ended' },
    });
  });

  describe('a 401 that asks for a new sign-in at the identity provider', () => {
    const challenges = [
      'Bearer error="insufficient_user_authentication", error_description="A second authentication factor is required"',
      'Bearer error="invalid_token", error_description="session_revoked"',
    ];
    beforeEach(() => {
      signInAgain.and.returnValue(true);
    });

    for (const challenge of challenges) {
      it(`sends the holder to the provider, with no refresh and no second sign-out: ${challenge}`, () => {
        const next = jasmine.createSpy('next');
        const error = jasmine.createSpy('error');
        const complete = jasmine.createSpy('complete');
        http.get('/patients').subscribe({ next, error, complete });

        httpMock.expectOne('/patients').flush(null, {
          status: 401,
          statusText: 'Unauthorized',
          headers: { 'WWW-Authenticate': challenge },
        });

        expect(signInAgain).toHaveBeenCalledTimes(1);
        // The ordinary handling (a refresh, or the sign-out and the sign-in page) is not run.
        expect(auth.refreshTokenRequest).not.toHaveBeenCalled();
        expect(auth.logout).not.toHaveBeenCalled();
        expect(router.navigate).not.toHaveBeenCalled();
        expect(next).not.toHaveBeenCalled();
        expect(error).not.toHaveBeenCalled();
        expect(complete).toHaveBeenCalled();
      });
    }

    it('a tab that did not sign in through the provider keeps the ordinary handling', () => {
      signInAgain.and.returnValue(false);
      http.get('/patients').subscribe({ error: () => undefined });

      httpMock.expectOne('/patients').flush(null, {
        status: 401,
        statusText: 'Unauthorized',
        headers: { 'WWW-Authenticate': challenges[0] },
      });

      expect(signInAgain).toHaveBeenCalledTimes(1);
      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(router.navigate).toHaveBeenCalledWith(['/login']);
    });

    it('any other 401 never reaches the provider', () => {
      http.get('/patients').subscribe({ error: () => undefined });

      httpMock.expectOne('/patients').flush(null, {
        status: 401,
        statusText: 'Unauthorized',
        headers: {
          'WWW-Authenticate':
            'Bearer realm="Hospital", error="invalid_token", error_description="idle_timeout"',
        },
      });

      expect(signInAgain).not.toHaveBeenCalled();
      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(router.navigate).toHaveBeenCalledWith(['/login']);
    });
  });

  it("the refresh call's own lifetime 401 goes to the same sign-in page", () => {
    http.post('/api/auth/token/refresh', {}).subscribe({ error: () => undefined });
    httpMock.expectOne('/api/auth/token/refresh').flush(null, {
      status: 401,
      statusText: 'Unauthorized',
      headers: {
        'WWW-Authenticate':
          'Bearer realm="Hospital", error="invalid_token", error_description="session_lifetime"',
      },
    });
    expect(router.navigate).toHaveBeenCalledOnceWith(['/login'], {
      queryParams: { reason: 'session-ended' },
    });
  });

  it('any other refresh 401 (an idle timeout) goes to the sign-in page without the reason', () => {
    http.post('/api/auth/token/refresh', {}).subscribe({ error: () => undefined });
    httpMock.expectOne('/api/auth/token/refresh').flush(null, {
      status: 401,
      statusText: 'Unauthorized',
      headers: {
        'WWW-Authenticate':
          'Bearer realm="Hospital", error="invalid_token", error_description="idle_timeout"',
      },
    });
    expect(router.navigate).toHaveBeenCalledOnceWith(['/login']);
  });

  for (const status of [404, 409, 422, 500]) {
    it(`a retried business response (${status}) does not sign out either refresh caller`, () => {
      auth.getRefreshToken.and.returnValue('r1');
      const refresh = new Subject<{ accessToken: string; refreshToken: string }>();
      auth.refreshTokenRequest.and.returnValue(refresh);
      const errors: HttpErrorResponse[] = [];
      for (const url of ['/owner', '/waiter']) {
        http.get(url).subscribe({ error: (error) => errors.push(error) });
        httpMock.expectOne(url).flush(null, { status: 401, statusText: 'Unauthorized' });
      }
      refresh.next({ accessToken: 'valid-token', refreshToken: 'r2' });
      refresh.complete();
      for (const url of ['/owner', '/waiter']) {
        httpMock.expectOne(url).flush(null, { status, statusText: 'Business response' });
      }
      expect(errors.map((error) => error.status)).toEqual([status, status]);
      expect(auth.logout).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
    });
  }

  for (const rejected of ['/owner', '/waiter']) {
    it(`a genuine 401 after refreshing still ends the session (${rejected})`, () => {
      auth.getRefreshToken.and.returnValue('r1');
      const refresh = new Subject<{ accessToken: string; refreshToken: string }>();
      auth.refreshTokenRequest.and.returnValue(refresh);
      for (const url of ['/owner', '/waiter']) {
        http.get(url).subscribe({ error: () => undefined });
        httpMock.expectOne(url).flush(null, { status: 401, statusText: 'Unauthorized' });
      }
      refresh.next({ accessToken: 'new-token', refreshToken: 'r2' });
      refresh.complete();
      for (const url of ['/owner', '/waiter']) {
        const request = httpMock.expectOne(url);
        if (url === rejected) request.flush(null, { status: 401, statusText: 'Unauthorized' });
        else request.flush({});
      }
      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(router.navigate).toHaveBeenCalledWith(['/login']);
    });
  }

  it('a queued credential check still returns a wrong-password 401 to its form after refresh', () => {
    auth.getRefreshToken.and.returnValue('r1');
    const refresh = new Subject<{ accessToken: string; refreshToken: string }>();
    auth.refreshTokenRequest.and.returnValue(refresh);
    http.get('/owner').subscribe();
    httpMock.expectOne('/owner').flush(null, { status: 401, statusText: 'Unauthorized' });
    let failure: HttpErrorResponse | undefined;
    http.post('/api/auth/verify-password', {}).subscribe({ error: (error) => (failure = error) });
    httpMock
      .expectOne('/api/auth/verify-password')
      .flush(null, { status: 401, statusText: 'Unauthorized' });
    refresh.next({ accessToken: 'new-token', refreshToken: 'r2' });
    refresh.complete();
    httpMock.expectOne('/owner').flush({});
    httpMock
      .expectOne('/api/auth/verify-password')
      .flush(null, { status: 401, statusText: 'Wrong password' });
    expect(failure?.status).toBe(401);
    expect(auth.logout).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
  });

  it('passes successful responses through untouched', () => {
    let body: unknown;
    http.get('/data').subscribe((b) => (body = b));
    httpMock.expectOne('/data').flush({ ok: true });
    expect(body).toEqual({ ok: true });
  });

  it('on 401 with a session, refreshes and retries with the new token', () => {
    auth.getRefreshToken.and.returnValue('r1');
    auth.refreshTokenRequest.and.returnValue(of({ accessToken: 'new-token', refreshToken: 'r2' }));

    let body: unknown;
    http.get('/data').subscribe((b) => (body = b));
    httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });

    const retried = httpMock.expectOne('/data');
    expect(retried.request.headers.get('Authorization')).toBe('Bearer new-token');
    retried.flush({ ok: true });

    expect(auth.setToken).toHaveBeenCalledWith('new-token');
    expect(auth.setRefreshToken).toHaveBeenCalledWith('r2');
    expect(body).toEqual({ ok: true });
  });

  it('the start-up session restore gets its refusal back untouched: no refresh, sign-out or redirect', () => {
    auth.getRefreshToken.and.returnValue('r1');
    auth.getUserProfile.and.returnValue({ id: 'u1' } as never);
    const context = new HttpContext().set(SESSION_RESTORE_REQUEST, true);
    let failure: HttpErrorResponse | undefined;
    http
      .post('/api/auth/token/refresh', {}, { context })
      .subscribe({ error: (e: HttpErrorResponse) => (failure = e) });
    httpMock
      .expectOne('/api/auth/token/refresh')
      .flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(failure?.status).toBe(401);
    expect(auth.refreshTokenRequest).not.toHaveBeenCalled();
    expect(auth.logout).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
  });

  it('a refresh that mints another account than the tab shows ends the tab locally, without a server sign-out', () => {
    auth.getRefreshToken.and.returnValue('r1');
    auth.isTokenForShownAccount.and.returnValue(false);
    auth.refreshTokenRequest.and.returnValue(of({ accessToken: 'other-user', refreshToken: 'r2' }));

    let failure: HttpErrorResponse | undefined;
    http.get('/data').subscribe({ error: (e: HttpErrorResponse) => (failure = e) });
    httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });

    httpMock.expectNone('/data');
    expect(auth.setToken).not.toHaveBeenCalled();
    expect(auth.endLocalSession).toHaveBeenCalled();
    expect(auth.logout).not.toHaveBeenCalled();
    expect(router.navigate).toHaveBeenCalledWith(['/login']);
    expect(failure?.status).toBe(401);
  });

  it('a refused MFA step-up (401 mfa_required, 403 with a reason) is for the dialog: no refresh, no sign-out, no 403 page', () => {
    auth.getRefreshToken.and.returnValue('r1');
    const context = new HttpContext().set(STEP_UP_REQUEST, true);

    let unauthorized: HttpErrorResponse | undefined;
    http.post('/super-admin/hospitals/h/suspend', {}, { context }).subscribe({
      error: (e: HttpErrorResponse) => (unauthorized = e),
    });
    httpMock
      .expectOne('/super-admin/hospitals/h/suspend')
      .flush(
        { message: 'mfa_required: invalid or missing X-Mfa-Token for suspend' },
        { status: 401, statusText: 'Unauthorized' },
      );

    let forbidden: HttpErrorResponse | undefined;
    http.post('/super-admin/hospitals/h/archive', {}, { context }).subscribe({
      error: (e: HttpErrorResponse) => (forbidden = e),
    });
    httpMock
      .expectOne('/super-admin/hospitals/h/archive')
      .flush(
        { reason: 'mfa.stepup.invalid-code', message: 'Wrong code' },
        { status: 403, statusText: 'Forbidden' },
      );

    expect(unauthorized?.status).toBe(401);
    expect(forbidden?.status).toBe(403);
    expect(auth.refreshTokenRequest).not.toHaveBeenCalled();
    expect(auth.logout).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
  });

  describe("the account's facility is suspended (423 tenant_blocked, r123 PC-2)", () => {
    const suspended = {
      error: 'tenant_blocked',
      code: 'HOSPITAL_SUSPENDED',
      message: 'Your facility Centre Test is suspended.',
      facilityName: 'Centre Test',
      reason: 'Contrat à renouveler',
      status: 423,
      blockReason: 'tenant-lifecycle',
    };

    function refuse(url: string, body: object): HttpErrorResponse | undefined {
      let error: HttpErrorResponse | undefined;
      http.get(url).subscribe({ error: (e: HttpErrorResponse) => (error = e) });
      httpMock.expectOne(url).flush(body, { status: 423, statusText: 'Locked' });
      return error;
    }

    beforeEach(() => clearTenantBlock());
    afterEach(() => clearTenantBlock());

    it('ends the session once and sends the reader to the sign-in page, which is told why', () => {
      auth.getToken.and.returnValue('token');
      auth.logout.and.callFake(() => auth.getToken.and.returnValue(null));

      // The dashboard sends its calls together: each is refused.
      expect(refuse('/dashboard/summary', suspended)?.status).toBe(423);
      refuse('/notifications', suspended);
      refuse('/appointments', suspended);

      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(router.navigate).toHaveBeenCalledTimes(1);
      expect(router.navigate).toHaveBeenCalledWith(['/login']);
      expect(pendingTenantBlock()).toEqual({
        code: 'HOSPITAL_SUSPENDED',
        facilityName: 'Centre Test',
        reason: 'Contrat à renouveler',
      });
    });

    it('reads the older body too (no code, no name): the general notice', () => {
      auth.getToken.and.returnValue('token');
      refuse('/dashboard/summary', { error: 'tenant_blocked', status: 423 });

      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(pendingTenantBlock()).toEqual({
        code: 'TENANT_BLOCKED',
        facilityName: null,
        reason: null,
      });
    });

    it("leaves the sign-in's own 423 (an account locked after wrong passwords) to its page", () => {
      auth.getToken.and.returnValue('token');
      const error = refuse('/auth/login', { message: 'Account locked for 15 minutes.' });

      expect(error?.status).toBe(423);
      expect(auth.logout).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
      expect(pendingTenantBlock()).toBeNull();
    });

    it('an answer to a request sent for a support session no longer on screen ends no session', () => {
      // The super-admin's own session is back; the stop of the ended support session answers late.
      auth.getToken.and.returnValue('super-admin-token');
      impersonation.isActive.and.returnValue(false);
      impersonation.currentSupportSession.and.returnValue(null);
      const said = spyOn(toast, 'error');
      let error: HttpErrorResponse | undefined;
      http
        .post(
          '/super-admin/impersonation/stop',
          {},
          { context: new HttpContext().set(SUPPORT_SESSION, 1) },
        )
        .subscribe({ error: (e: HttpErrorResponse) => (error = e) });
      httpMock
        .expectOne('/super-admin/impersonation/stop')
        .flush(suspended, { status: 423, statusText: 'Locked' });

      expect(error?.status).toBe(423);
      expect(auth.logout).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
      expect(said).not.toHaveBeenCalled();
      expect(pendingTenantBlock()).toBeNull();
    });

    it('an answer to a request of the person who has since signed out is not said to the next one', () => {
      auth.getToken.and.returnValue('first-token');
      let error: HttpErrorResponse | undefined;
      http.get('/me/hospital').subscribe({ error: (e: HttpErrorResponse) => (error = e) });

      // They sign out; someone else signs in at the same workstation before the answer comes.
      TestBed.inject(SessionEndService).end();
      auth.getToken.and.returnValue('second-token');
      httpMock.expectOne('/me/hospital').flush(suspended, { status: 423, statusText: 'Locked' });

      expect(error?.status).toBe(423);
      expect(auth.logout).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
      expect(pendingTenantBlock()).toBeNull();
    });

    it('the replay after a renewed token is refused the same way: the session ends and says why', () => {
      auth.getToken.and.returnValue('expired');
      auth.getRefreshToken.and.returnValue('r1');
      auth.refreshTokenRequest.and.returnValue(of({ accessToken: 'fresh', refreshToken: 'r2' }));
      let error: HttpErrorResponse | undefined;
      http.get('/dashboard/summary').subscribe({ error: (e: HttpErrorResponse) => (error = e) });
      httpMock
        .expectOne('/dashboard/summary')
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      httpMock
        .expectOne('/dashboard/summary')
        .flush(suspended, { status: 423, statusText: 'Locked' });

      expect(error?.status).toBe(423);
      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(router.navigate).toHaveBeenCalledOnceWith(['/login']);
      expect(pendingTenantBlock()?.facilityName).toBe('Centre Test');
    });

    it("a support session on such an account: said on the page, the super-admin's session stays", () => {
      auth.getToken.and.returnValue('support-token');
      impersonation.isActive.and.returnValue(true);
      const said = spyOn(toast, 'error');

      refuse('/dashboard/summary', suspended);

      expect(said).toHaveBeenCalledOnceWith('LOGIN.FACILITY_SUSPENDED_REASON');
      expect(auth.logout).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
      expect(pendingTenantBlock()).toBeNull();
    });
  });

  describe("the session's screen is locked on the server (session_locked, r81 D4262)", () => {
    it('shows the lock screen: never the forbidden page, a toast or a sign-out', () => {
      const idle = TestBed.inject(IdleService);
      const lockFromServer = spyOn(idle, 'lockFromServer');
      let error: HttpErrorResponse | undefined;
      http.get('/patients/p1').subscribe({ error: (e: HttpErrorResponse) => (error = e) });
      httpMock
        .expectOne('/patients/p1')
        .flush(
          { status: 403, error: 'Forbidden', code: 'session_locked', message: 'Locked.' },
          { status: 403, statusText: 'Forbidden' },
        );

      expect(error?.status).toBe(403);
      expect(lockFromServer).toHaveBeenCalledTimes(1);
      expect(auth.logout).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
    });
  });

  describe('the account must set its own password first (password_change_required)', () => {
    const refusal = {
      status: 403,
      error: 'Forbidden',
      code: 'password_change_required',
      message: 'Set your own password before using your account.',
    };

    it('opens the account-setup screen, never the forbidden page or a sign-out', () => {
      auth.getUserProfile.and.returnValue({ id: 'u1', username: 'awa.t' } as never);
      let error: HttpErrorResponse | undefined;
      http
        .get('/me/patient/appointments')
        .subscribe({ error: (e: HttpErrorResponse) => (error = e) });
      httpMock
        .expectOne('/me/patient/appointments')
        .flush(refusal, { status: 403, statusText: 'Forbidden' });

      expect(error?.status).toBe(403);
      expect(router.navigate).toHaveBeenCalledOnceWith(['/account-setup']);
      expect(router.navigate).not.toHaveBeenCalledWith(['/error/403']);
      expect(auth.logout).not.toHaveBeenCalled();
      // The stored profile now says so, so the account-setup guard keeps every page behind it.
      expect(auth.setUserProfile).toHaveBeenCalledOnceWith(
        jasmine.objectContaining({ id: 'u1', forcePasswordChange: true }),
      );
    });

    it('does not navigate again from the account-setup screen itself', () => {
      Object.defineProperty(router, 'url', { value: '/account-setup', configurable: true });
      auth.getUserProfile.and.returnValue({ id: 'u1', forcePasswordChange: true } as never);
      http.get('/auth/whatever').subscribe({ error: () => undefined });
      httpMock.expectOne('/auth/whatever').flush(refusal, { status: 403, statusText: 'Forbidden' });

      expect(router.navigate).not.toHaveBeenCalled();
      expect(auth.setUserProfile).not.toHaveBeenCalled();
    });

    it('a 403 with another code is not taken for it', () => {
      http.post('/patients', {}).subscribe({ error: () => undefined });
      httpMock
        .expectOne('/patients')
        .flush(
          { message: 'Access denied', code: 'ACCESS_DENIED' },
          { status: 403, statusText: 'Forbidden' },
        );

      expect(router.navigate).not.toHaveBeenCalledWith(['/account-setup']);
    });
  });

  it('any other 403 on a step-up request goes the normal way: the not-allowed page', () => {
    const context = new HttpContext().set(STEP_UP_REQUEST, true);
    let error: HttpErrorResponse | undefined;
    http.post('/super-admin/hospitals/h/suspend', {}, { context }).subscribe({
      error: (e: HttpErrorResponse) => (error = e),
    });
    httpMock
      .expectOne('/super-admin/hospitals/h/suspend')
      // The server's opaque refusal carries code ACCESS_DENIED (GlobalExceptionHandler /
      // JsonAccessDeniedHandler); a reason without a code is the page's (QA D995).
      .flush(
        { message: 'Access denied', code: 'ACCESS_DENIED' },
        { status: 403, statusText: 'Forbidden' },
      );

    expect(error?.status).toBe(403);
    expect(router.navigate).toHaveBeenCalledWith(['/error/403']);
  });

  it('a step-up request whose 401 is NOT about MFA (an expired session) still refreshes', () => {
    auth.getRefreshToken.and.returnValue('r1');
    auth.refreshTokenRequest.and.returnValue(of({ accessToken: 'new-token', refreshToken: 'r2' }));
    const context = new HttpContext().set(STEP_UP_REQUEST, true);

    http.post('/super-admin/hospitals/h/suspend', {}, { context }).subscribe();
    httpMock
      .expectOne('/super-admin/hospitals/h/suspend')
      .flush({ message: 'Token expired' }, { status: 401, statusText: 'Unauthorized' });
    httpMock.expectOne('/super-admin/hospitals/h/suspend').flush({});

    expect(auth.refreshTokenRequest).toHaveBeenCalled();
  });

  it('on 401 with a rejected refresh, logs out and redirects to /login', () => {
    auth.getRefreshToken.and.returnValue('r1');
    auth.refreshTokenRequest.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 401 })),
    );

    let error: unknown;
    http.get('/data').subscribe({ error: (e) => (error = e) });
    httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(auth.logout).toHaveBeenCalled();
    expect(router.navigate).toHaveBeenCalledWith(['/login']);
    expect(error).toBeTruthy();
  });

  describe('a refresh another tab of this browser just won (409 superseded)', () => {
    const superseded = () =>
      new HttpErrorResponse({ status: 409, statusText: 'Conflict', url: '/auth/token/refresh' });

    it('asks again with the rotated cookie and keeps this tab signed in', fakeAsync(() => {
      auth.getRefreshToken.and.returnValue('r1');
      let calls = 0;
      auth.refreshTokenRequest.and.returnValue(
        defer(() => {
          calls++;
          return calls === 1
            ? throwError(superseded)
            : of({ accessToken: 'new-token', refreshToken: 'r2' });
        }),
      );

      let body: unknown;
      http.get('/data').subscribe((b) => (body = b));
      httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });
      tick(REFRESH_SUPERSEDED_DELAY_MS);

      const retried = httpMock.expectOne('/data');
      expect(retried.request.headers.get('Authorization')).toBe('Bearer new-token');
      retried.flush({ ok: true });

      expect(calls).toBe(2);
      expect(auth.logout).not.toHaveBeenCalled();
      expect(body).toEqual({ ok: true });
    }));

    it('ends the superseded retry budget without treating a cross-tab conflict as revocation', fakeAsync(() => {
      auth.getRefreshToken.and.returnValue('r1');
      let calls = 0;
      auth.refreshTokenRequest.and.returnValue(
        defer(() => {
          calls++;
          return throwError(superseded);
        }),
      );

      let error: HttpErrorResponse | undefined;
      http.get('/data').subscribe({ error: (value) => (error = value) });
      httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });
      // Every back-off step: 600 + 1200 + ... ms.
      tick(
        (REFRESH_SUPERSEDED_DELAY_MS *
          REFRESH_SUPERSEDED_RETRIES *
          (REFRESH_SUPERSEDED_RETRIES + 1)) /
          2,
      );

      expect(calls).toBe(REFRESH_SUPERSEDED_RETRIES + 1);
      expect(error?.status).toBe(503);
      expect(error?.error).toEqual({ code: 'SESSION_REFRESH_UNAVAILABLE' });
      expect(auth.logout).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
    }));

    it('a 401 from the refresh (a real replay) signs out at once, without retrying', fakeAsync(() => {
      auth.getRefreshToken.and.returnValue('r1');
      let calls = 0;
      auth.refreshTokenRequest.and.returnValue(
        defer(() => {
          calls++;
          return throwError(
            () => new HttpErrorResponse({ status: 401, statusText: 'Unauthorized' }),
          );
        }),
      );

      http.get('/data').subscribe({ error: () => undefined });
      httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });
      tick(REFRESH_SUPERSEDED_DELAY_MS);

      expect(calls).toBe(1);
      expect(auth.logout).toHaveBeenCalled();
    }));
  });

  // Mirrors IdleSessionGate.WWW_AUTHENTICATE_CHALLENGE; handling is the generic 401 refresh path.
  const idleChallenge =
    'Bearer realm="Hospital", error="invalid_token", error_description="idle_timeout"';
  for (const clinicalChallenge of [false, true]) {
    it(`the generic 401 flow ends the session with an idle challenge (clinical challenge: ${clinicalChallenge})`, fakeAsync(() => {
      auth.getRefreshToken.and.returnValue('cdx-refresh-stub');
      auth.refreshTokenRequest.and.returnValue(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 401,
              statusText: 'Unauthorized',
              headers: new HttpHeaders({
                'WWW-Authenticate': idleChallenge,
              }),
              error: { message: 'cdx-localized-refusal' },
            }),
        ),
      );
      http.get('/cdx-clinical-read').subscribe({ error: () => undefined });
      httpMock.expectOne('/cdx-clinical-read').flush(null, {
        status: 401,
        statusText: 'Unauthorized',
        headers: clinicalChallenge ? { 'WWW-Authenticate': idleChallenge } : {},
      });
      tick(REFRESH_SUPERSEDED_DELAY_MS * (REFRESH_SUPERSEDED_RETRIES + 1));
      if (clinicalChallenge) {
        expect(auth.refreshTokenRequest.calls.count()).toBeLessThanOrEqual(1);
      } else {
        expect(auth.refreshTokenRequest).toHaveBeenCalledTimes(1);
      }
      expect(auth.logout).toHaveBeenCalledTimes(1);
      expect(router.navigate).toHaveBeenCalledOnceWith(['/login']);
      httpMock.expectNone('/cdx-clinical-read');
      expect(auth.setToken).not.toHaveBeenCalled();
    }));
  }

  it('on 401 with no session evidence, logs out without attempting refresh', () => {
    let error: HttpErrorResponse | undefined;
    http.get('/data').subscribe({ error: (e) => (error = e) });
    httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(auth.refreshTokenRequest).not.toHaveBeenCalled();
    expect(auth.logout).toHaveBeenCalled();
    expect(router.navigate).toHaveBeenCalledWith(['/login']);
    expect(error?.status).toBe(401);
  });

  for (const url of ['/api/auth/me/change-password', '/api/auth/me/change-email']) {
    it(`a wrong current password on ${url} reaches the form once, never re-sent (D87, QA D342)`, () => {
      auth.getRefreshToken.and.returnValue('r1');
      auth.getUserProfile.and.returnValue({ id: 'u1' } as never);
      auth.getToken.and.returnValue('live-token');
      auth.isExpired.and.returnValue(false);

      let error: HttpErrorResponse | undefined;
      http.post(url, {}).subscribe({ error: (e) => (error = e) });
      httpMock
        .expectOne(url)
        .flush({ message: 'wrong' }, { status: 401, statusText: 'Unauthorized' });
      // No refresh and no second request carrying the same wrong password.
      httpMock.expectNone(url);

      expect(auth.refreshTokenRequest).not.toHaveBeenCalled();
      expect(auth.logout).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
      expect(error?.status).toBe(401);
    });

    it(`a wrong password on ${url} after an expired token is retried once, then reaches the form (D87)`, () => {
      auth.getRefreshToken.and.returnValue('r1');
      auth.getUserProfile.and.returnValue({ id: 'u1' } as never);
      auth.getToken.and.returnValue('old-token');
      auth.isExpired.and.returnValue(true);
      auth.refreshTokenRequest.and.returnValue(
        of({ accessToken: 'new-token', refreshToken: 'r2' }),
      );

      let error: HttpErrorResponse | undefined;
      http.post(url, {}).subscribe({ error: (e) => (error = e) });
      httpMock.expectOne(url).flush(null, { status: 401, statusText: 'Unauthorized' });
      const retry = httpMock.expectOne(url);
      expect(retry.request.headers.get('Authorization')).toBe('Bearer new-token');
      retry.flush({ message: 'wrong' }, { status: 401, statusText: 'Unauthorized' });

      expect(auth.refreshTokenRequest).toHaveBeenCalledTimes(1);
      expect(auth.logout).not.toHaveBeenCalled();
      expect(error?.status).toBe(401);
    });

    it(`an expired access token on ${url} is refreshed and the change succeeds (D87)`, () => {
      auth.getRefreshToken.and.returnValue('r1');
      auth.getUserProfile.and.returnValue({ id: 'u1' } as never);
      auth.refreshTokenRequest.and.returnValue(
        of({ accessToken: 'new-token', refreshToken: 'r2' }),
      );

      let ok = false;
      let error: HttpErrorResponse | undefined;
      http.post(url, {}).subscribe({ next: () => (ok = true), error: (e) => (error = e) });
      httpMock.expectOne(url).flush(null, { status: 401, statusText: 'Unauthorized' });
      httpMock.expectOne(url).flush({});

      expect(ok).toBeTrue();
      expect(error).toBeUndefined();
      expect(auth.logout).not.toHaveBeenCalled();
    });
  }

  // QA D2401 (class): every auth step whose 401 answers what the user typed.
  // A new one must be added here AND to one of the two interceptor lists.
  const TYPED_VALUE_401_STEPS = [
    '/api/auth/login',
    '/api/auth/mfa/verify',
    '/api/auth/verify-password',
    '/api/auth/me/change-password',
    '/api/auth/me/change-email',
  ];
  it('QA D2401 guard: every auth step that answers a typed value with 401 is exempt from sign-out', () => {
    const exempt = [...PRE_SESSION_CHECK_PATTERNS, ...CREDENTIAL_CHECK_PATTERNS];
    for (const url of TYPED_VALUE_401_STEPS) {
      expect(exempt.some((p) => p.test(url)))
        .withContext(url)
        .toBeTrue();
    }
    // Session-bound calls keep the session handling.
    for (const url of [
      '/api/auth/mfa/verify-enrollment',
      '/api/auth/token/refresh',
      '/api/auth/logout',
    ]) {
      expect(PRE_SESSION_CHECK_PATTERNS.some((p) => p.test(url)))
        .withContext(url)
        .toBeFalse();
    }
  });

  for (const url of ['/api/auth/mfa/verify', '/api/auth/login']) {
    for (const storedSession of [false, true]) {
      it(`QA D2401: a 401 on ${url} (stored session: ${storedSession}) stays on the page: no refresh, no sign-out`, () => {
        if (storedSession) {
          auth.getRefreshToken.and.returnValue('r1');
          auth.getUserProfile.and.returnValue({ id: 'u1' } as never);
        }
        let error: HttpErrorResponse | undefined;
        http.post(url, { code: '000000' }).subscribe({ error: (e) => (error = e) });
        httpMock
          .expectOne(url)
          .flush(
            { message: 'Ce code n’a pas été accepté' },
            { status: 401, statusText: 'Unauthorized' },
          );
        httpMock.expectNone(url);

        expect(auth.refreshTokenRequest).not.toHaveBeenCalled();
        expect(auth.logout).not.toHaveBeenCalled();
        expect(router.navigate).not.toHaveBeenCalled();
        expect(error?.status).toBe(401);
        expect((error?.error as { message: string }).message).toContain('accepté');
      });
    }
  }

  it('never refreshes or logs out again on the 401 of the logout call itself', () => {
    // AuthService.logout() fires POST /auth/logout; an expired bearer answers
    // 401. A refresh here would mint a new session mid-logout, and a second
    // logout() would fire a second POST - the loop this guards.
    auth.getRefreshToken.and.returnValue('r1');
    auth.getUserProfile.and.returnValue({ id: 'u1' } as never);

    let error: HttpErrorResponse | undefined;
    http.post('/api/auth/logout', {}).subscribe({ error: (e) => (error = e) });
    httpMock.expectOne('/api/auth/logout').flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(auth.refreshTokenRequest).not.toHaveBeenCalled();
    expect(auth.logout).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(401);
  });

  it('on 401 during impersonation, ends the session instead of refreshing', () => {
    impersonation.isActive.and.returnValue(true);
    auth.getRefreshToken.and.returnValue('r1');

    let error: HttpErrorResponse | undefined;
    http.get('/data').subscribe({ error: (e) => (error = e) });
    httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(impersonation.forceStop).toHaveBeenCalled();
    expect(router.navigate).toHaveBeenCalledWith(['/super-admin']);
    expect(auth.refreshTokenRequest).not.toHaveBeenCalled();
    expect(error?.status).toBe(401);
  });

  it('R115: a support session refused by the server returns the super-admin to their screens with the reason', () => {
    impersonation.isActive.and.returnValue(true);

    http.get('/auth/session/bootstrap').subscribe({ error: () => undefined });
    httpMock
      .expectOne('/auth/session/bootstrap')
      .flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(toast.warning).toHaveBeenCalledOnceWith('IMPERSONATION.INTERRUPTED');
    // After the forced stop, which clears the toasts of the identity it leaves.
    expect(impersonation.forceStop).toHaveBeenCalledBefore(toast.warning);
    expect(router.navigate).toHaveBeenCalledOnceWith(['/super-admin']);
    expect(router.navigate).not.toHaveBeenCalledWith(['/login']);
    expect(auth.logout).not.toHaveBeenCalled();
  });

  it('R115: a support session that ended on the idle timeout says so', () => {
    impersonation.isActive.and.returnValue(true);

    http.get('/data').subscribe({ error: () => undefined });
    httpMock.expectOne('/data').flush(null, {
      status: 401,
      statusText: 'Unauthorized',
      headers: {
        'WWW-Authenticate':
          'Bearer realm="Hospital", error="invalid_token", error_description="idle_timeout"',
      },
    });

    expect(toast.warning).toHaveBeenCalledOnceWith('IMPERSONATION.INTERRUPTED_IDLE');
    expect(router.navigate).toHaveBeenCalledOnceWith(['/super-admin']);
  });

  it('R115: an ordinary 401 shows no support-session message', () => {
    http.get('/data').subscribe({ error: () => undefined });
    httpMock.expectOne('/data').flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(toast.warning).not.toHaveBeenCalled();
  });

  it('review of #1742: a 401 on a stop sent for an earlier support session leaves the current one alone', () => {
    impersonation.isActive.and.returnValue(true);
    impersonation.currentSupportSession.and.returnValue(2);

    let error: HttpErrorResponse | undefined;
    http
      .post(
        '/super-admin/impersonation/stop',
        {},
        { context: new HttpContext().set(SUPPORT_SESSION, 1) },
      )
      .subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/super-admin/impersonation/stop')
      .flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(impersonation.forceStop).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(401);
  });

  it('review of #1742: a 401 on a stop whose support session already ended refreshes nothing', () => {
    impersonation.isActive.and.returnValue(false);
    impersonation.currentSupportSession.and.returnValue(null);
    auth.getRefreshToken.and.returnValue('r1');
    auth.getUserProfile.and.returnValue({ id: 'super-id' } as never);

    let error: HttpErrorResponse | undefined;
    http
      .post(
        '/super-admin/impersonation/stop',
        {},
        { context: new HttpContext().set(SUPPORT_SESSION, 1) },
      )
      .subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/super-admin/impersonation/stop')
      .flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(auth.refreshTokenRequest).not.toHaveBeenCalled();
    expect(auth.logout).not.toHaveBeenCalled();
    expect(impersonation.forceStop).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(401);
  });

  it('review of #1742: a 401 on a stop sent for the current support session ends that session', () => {
    impersonation.isActive.and.returnValue(true);
    impersonation.currentSupportSession.and.returnValue(2);

    http
      .post(
        '/super-admin/impersonation/stop',
        {},
        { context: new HttpContext().set(SUPPORT_SESSION, 2) },
      )
      .subscribe({ error: () => undefined });
    httpMock
      .expectOne('/super-admin/impersonation/stop')
      .flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(impersonation.forceStop).toHaveBeenCalledOnceWith(2);
    expect(router.navigate).toHaveBeenCalledWith(['/super-admin']);
  });

  it('on silent-pattern 403 GET, reports to the audit sink once and does not redirect', () => {
    let firstError: HttpErrorResponse | undefined;
    http.get('/hospitals').subscribe({ error: (e) => (firstError = e) });
    httpMock.expectOne('/hospitals').flush(null, { status: 403, statusText: 'Forbidden' });

    const audit = httpMock.expectOne('/frontend-audit');
    expect(audit.request.method).toBe('POST');
    expect((audit.request.body as { type: string }).type).toBe('SILENT_403');
    audit.flush({});

    expect(router.navigate).not.toHaveBeenCalled();
    expect(firstError?.status).toBe(403);

    // Same URL again → dedup: no second audit report.
    http.get('/hospitals').subscribe({ error: () => undefined });
    httpMock.expectOne('/hospitals').flush(null, { status: 403, statusText: 'Forbidden' });
    httpMock.expectNone('/frontend-audit');
  });

  it('QA D188: a 403 on the transfer worklist keeps the bed board: no redirect, one audit report', () => {
    let error: HttpErrorResponse | undefined;
    http.get('/transfers/pending?hospitalId=h1').subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/transfers/pending?hospitalId=h1')
      .flush(null, { status: 403, statusText: 'Forbidden' });
    httpMock.expectOne('/frontend-audit').flush({});

    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(403);
  });

  it('a refused mortality disputes read keeps the register and propagates the refusal to the section', () => {
    let error: HttpErrorResponse | undefined;
    http.get('/api/mortality/disputes').subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/api/mortality/disputes')
      .flush(null, { status: 403, statusText: 'Forbidden' });
    const audit = httpMock.expectOne('/frontend-audit');
    expect(audit.request.body.type).toBe('SILENT_403');
    audit.flush({});

    expect(error?.status).toBe(403);
    expect(router.navigate).not.toHaveBeenCalled();
    expect(noteRefusal).not.toHaveBeenCalled();
  });

  for (const url of [
    '/hospitals/h1/clinical-rules',
    '/api/hospitals/h1/clinical-rules?view=labels',
    // QA D5006 (r82): a doctor who is not the médecin-chef reads the server's reason on the register page.
    '/api/urgent-alerts/incidents',
    // Review of #1415 (F1): a nursing-notes read refused at another hospital stays in its panel.
    '/api/nurse/notes?patientId=p1&hospitalId=h2',
    '/api/nurse/notes/n1?hospitalId=h2',
    // The visit screen's "can an eligibility check be offered?" read: refused, the action stays hidden.
    '/api/eligibility/availability',
    '/eligibility/availability',
  ]) {
    it(`a refused optional rule overview preserves the page and propagates the 403: ${url}`, () => {
      let error: HttpErrorResponse | undefined;
      http.get(url).subscribe({ error: (e) => (error = e) });
      httpMock.expectOne(url).flush(null, { status: 403, statusText: 'Forbidden' });
      const audit = httpMock.expectOne('/frontend-audit');
      expect(audit.request.body.type).toBe('SILENT_403');
      audit.flush({});
      expect(error?.status).toBe(403);
      expect(router.navigate).not.toHaveBeenCalled();
    });
  }

  for (const url of [
    '/hospitals/h1/clinical-rules',
    '/hospitals/h1/clinical-rules/MIDWIFE_NEWBORN_CARE/signoff',
  ]) {
    it(`a refused rule write still follows normal refusal handling: ${url}`, () => {
      let error: HttpErrorResponse | undefined;
      http.post(url, {}).subscribe({ error: (e) => (error = e) });
      httpMock.expectOne(url).flush(null, { status: 403, statusText: 'Forbidden' });
      expect(error?.status).toBe(403);
      expect(router.navigate).toHaveBeenCalledWith(['/error/403']);
      httpMock.expectNone('/frontend-audit');
    });
  }

  it('a refused mortality register read still redirects to the forbidden page', () => {
    let error: HttpErrorResponse | undefined;
    http.get('/api/mortality/register').subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/api/mortality/register')
      .flush(null, { status: 403, statusText: 'Forbidden' });

    expect(error?.status).toBe(403);
    expect(router.navigate).toHaveBeenCalledWith(['/error/403']);
    expect(noteRefusal).toHaveBeenCalledWith(null);
    httpMock.expectNone('/frontend-audit');
  });

  it('on a 403 from a CDS Hooks invocation (a POST), degrades quietly and does not redirect', () => {
    let error: HttpErrorResponse | undefined;
    http.post('/cds-services/hms-bpa-protocols', {}).subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/cds-services/hms-bpa-protocols')
      .flush(null, { status: 403, statusText: 'Forbidden' });
    httpMock.expectOne('/frontend-audit').flush({});

    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(403);
  });

  it('D54: a refused prescription signature stays on the page so its toast can explain why', () => {
    let error: HttpErrorResponse | undefined;
    http.post('/prescriptions/rx-1/sign', {}).subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/prescriptions/rx-1/sign')
      .flush(
        { message: 'Only the prescribing clinician can sign this prescription.' },
        { status: 403, statusText: 'Forbidden' },
      );

    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(403);
    httpMock.expectNone('/frontend-audit');
  });

  it('D995 (round 17): any write refused with a server reason stays on the page, the reason in a toast', () => {
    const toast = TestBed.inject(ToastService);
    let error: HttpErrorResponse | undefined;
    http.post('/treatment-plans', {}).subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/treatment-plans')
      .flush(
        { message: 'Seul l’auteur du plan peut le modifier.' },
        { status: 403, statusText: 'Forbidden' },
      );

    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(403);
    expect(toast.toasts().map((t) => t.message)).toEqual([
      'Seul l’auteur du plan peut le modifier.',
    ]);
    // The page reporting the same reason does not stack a second toast.
    toast.error('Seul l’auteur du plan peut le modifier.');
    expect(toast.toasts().length).toBe(1);
  });

  it('D995 (round 17): the opaque role refusal (code ACCESS_DENIED) still opens the 403 page', () => {
    http.post('/treatment-plans', {}).subscribe({ error: () => undefined });
    httpMock
      .expectOne('/treatment-plans')
      .flush(
        { message: 'Accès refusé', code: 'ACCESS_DENIED' },
        { status: 403, statusText: 'Forbidden' },
      );

    expect(router.navigate).toHaveBeenCalledWith(['/error/403']);
  });

  // QA D995/D933 guard: every encounter workflow action and discharge write is
  // answered on the page that sent it. A new action URL must join the list.
  const pageHandledClinicalActions: [string, string][] = [
    ['POST', '/encounters/e1/triage'],
    ['POST', '/encounters/e1/complete-triage'],
    ['POST', '/encounters/e1/nursing-intake'],
    ['POST', '/encounters/e1/notes'],
    ['POST', '/encounters/e1/notes/addendums'],
    ['POST', '/encounters/e1/notes/sign?noteId=n1'],
    ['POST', '/encounters/e1/notes/cosign'],
    ['POST', '/encounters/e1/checkout'],
    ['POST', '/encounters/e1/close-unseen'],
    ['POST', '/encounters/e1/start'],
    ['POST', '/encounters/e1/complete-examination'],
    ['POST', '/encounters/e1/ready-for-discharge'],
    ['POST', '/encounters/e1/medical-certificate'],
    ['PUT', '/discharge-summaries/s1'],
    ['DELETE', '/discharge-summaries/s1?deletedByProviderId=x'],
    ['POST', '/discharge-summaries/s1/finalize'],
    ['POST', '/discharge-approvals/a1/approve'],
    ['POST', '/discharge-approvals/a1/reject'],
    ['POST', '/discharge-approvals/a1/cancel'],
    // QA D930 class (round 16 siblings): author checks on orders and draft reads.
    ['PUT', '/imaging/orders/o1/status'],
    ['POST', '/imaging/orders/o1/signature'],
    ['PUT', '/imaging/results/r1'],
    ['POST', '/imaging/results/r1/sign'],
    ['PUT', '/imaging/results/r1/status'],
    ['PUT', '/ultrasound/orders/u1'],
    ['POST', '/ultrasound/orders/u1/cancel?cancellationReason=x'],
    ['POST', '/referrals/obgyn/f1/cancel'],
    ['POST', '/transfusions/requests/t1/cancel'],
    // Product decision 2026-10-28: procedure orders are author-owned for cancel.
    ['POST', '/procedure-orders/p1/cancel?cancellationReason=x'],
    ['PUT', '/procedure-orders/p1'],
    // #1763: platform-maintained interaction list; the page shows read-only.
    ['POST', '/drug-interactions'],
    ['PUT', '/drug-interactions/i1'],
    ['PUT', '/drug-interactions/i1/deactivate'],
    ['PUT', '/drug-interactions/i1/reactivate'],
  ];
  for (const [method, url] of pageHandledClinicalActions) {
    it(`QA D995: a refused ${method} ${url} stays on the page (no 403 page)`, () => {
      let error: HttpErrorResponse | undefined;
      http.request(method, url, { body: {} }).subscribe({ error: (e) => (error = e) });
      httpMock
        .expectOne(url)
        .flush({ message: 'refused' }, { status: 403, statusText: 'Forbidden' });
      expect(router.navigate).not.toHaveBeenCalled();
      expect(error?.status).toBe(403);
    });
  }

  it('QA D995: a refused encounter READ still goes to the 403 page', () => {
    http.get('/encounters/e1').subscribe({ error: () => undefined });
    httpMock.expectOne('/encounters/e1').flush(null, { status: 403, statusText: 'Forbidden' });
    expect(router.navigate).toHaveBeenCalledWith(['/error/403']);
  });

  it('QA D618: a refused discharge stays on the open form (no 403 page)', () => {
    let error: HttpErrorResponse | undefined;
    http.post('/admissions/adm-1/discharge', {}).subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/admissions/adm-1/discharge')
      .flush(
        { message: 'Only the signed-in physician can discharge.' },
        { status: 403, statusText: 'Forbidden' },
      );

    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(403);
  });

  it('QA D611: a refused edit of a signed imaging order stays in the open modal (no 403 page)', () => {
    let error: HttpErrorResponse | undefined;
    http.put('/imaging/orders/o-1', {}).subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/imaging/orders/o-1')
      .flush(
        { message: 'A signed order cannot be edited.' },
        { status: 403, statusText: 'Forbidden' },
      );

    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(403);
  });

  it('QA D660: a refused edit of a signed prescription stays in the open modal (no 403 page)', () => {
    let error: HttpErrorResponse | undefined;
    http.put('/prescriptions/5dd1633b', {}).subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/prescriptions/5dd1633b')
      .flush({ message: 'Access denied' }, { status: 403, statusText: 'Forbidden' });

    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(403);
  });

  it('QA D661: a refused referral cancel is reported by the page, not a 403 page', () => {
    let error: HttpErrorResponse | undefined;
    http.post('/referrals/r-1/cancel', {}).subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/referrals/r-1/cancel')
      .flush(null, { status: 403, statusText: 'Forbidden' });

    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(403);
  });

  it('QA D965: a refused pharmacy action is reported by the page, not a 403 page', () => {
    let error: HttpErrorResponse | undefined;
    http.post('/pharmacy/inventory/reorder-alerts/trigger', {}).subscribe({
      error: (e) => (error = e),
    });
    httpMock
      .expectOne('/pharmacy/inventory/reorder-alerts/trigger')
      .flush(null, { status: 403, statusText: 'Forbidden' });

    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(403);
  });

  it('still redirects a 403 on reading an imaging order', () => {
    http.get('/imaging/orders/o-1').subscribe({ error: () => undefined });
    httpMock.expectOne('/imaging/orders/o-1').flush(null, { status: 403, statusText: 'Forbidden' });

    expect(router.navigate).toHaveBeenCalledWith(['/error/403']);
  });

  describe('QA D1841: a read refused on a landing page costs the card, not the page', () => {
    const onPage = (url: string) =>
      Object.defineProperty(router, 'url', { value: url, configurable: true });

    for (const landing of ['/dashboard', '/super-admin', '/provider', '/dashboard?tab=1']) {
      it(`a refused GET on ${landing} stays on the page and is reported once`, () => {
        onPage(landing);
        let error: HttpErrorResponse | undefined;
        http.get('/imaging/orders').subscribe({ error: (e) => (error = e) });
        httpMock.expectOne('/imaging/orders').flush(null, { status: 403, statusText: 'Forbidden' });
        expect(httpMock.expectOne('/frontend-audit').request.body.type).toBe('SILENT_403');

        expect(router.navigate).not.toHaveBeenCalled();
        expect(noteRefusal).not.toHaveBeenCalled();
        expect(error?.status).toBe(403);
      });
    }

    it('the same refused GET on any other page still goes to the 403 page', () => {
      for (const page of ['/imaging', '/dashboards', '/patients/p-1', '/admin/dashboard']) {
        router.navigate.calls.reset();
        onPage(page);
        http.get('/imaging/orders').subscribe({ error: () => undefined });
        httpMock.expectOne('/imaging/orders').flush(null, { status: 403, statusText: 'Forbidden' });
        expect(router.navigate).withContext(page).toHaveBeenCalledWith(['/error/403']);
      }
    });

    it('a refused search sent as a POST (it only reads) stays on the landing page', () => {
      onPage('/dashboard');
      let error: HttpErrorResponse | undefined;
      http.post('/patients/search', { name: 'x' }).subscribe({ error: (e) => (error = e) });
      httpMock.expectOne('/patients/search').flush(null, { status: 403, statusText: 'Forbidden' });
      expect(httpMock.expectOne('/frontend-audit').request.body.type).toBe('SILENT_403');

      expect(router.navigate).not.toHaveBeenCalled();
      expect(error?.status).toBe(403);
    });

    it('a refused write on the dashboard is not silenced by being there', () => {
      onPage('/dashboard');
      http.post('/prescriptions', {}).subscribe({ error: () => undefined });
      httpMock.expectOne('/prescriptions').flush(null, { status: 403, statusText: 'Forbidden' });

      expect(router.navigate).toHaveBeenCalledWith(['/error/403']);
    });
  });

  it('still redirects a 403 on an unrelated write', () => {
    http.post('/prescriptions', {}).subscribe({ error: () => undefined });
    httpMock.expectOne('/prescriptions').flush(null, { status: 403, statusText: 'Forbidden' });

    expect(router.navigate).toHaveBeenCalledWith(['/error/403']);
  });

  it('QA D35: a 403 on the WebSocket ticket exchange never redirects the page', () => {
    let error: HttpErrorResponse | undefined;
    http.post('/auth/ws-ticket', {}).subscribe({ error: (e) => (error = e) });
    httpMock.expectOne('/auth/ws-ticket').flush(null, { status: 403, statusText: 'Forbidden' });
    httpMock.expectOne('/frontend-audit').flush({});

    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(403);
  });

  it('QA D35: a 403 on any request marked as background never redirects the page', () => {
    let error: HttpErrorResponse | undefined;
    http
      .post('/some/background/call', {}, backgroundRequestOptions())
      .subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/some/background/call')
      .flush(null, { status: 403, statusText: 'Forbidden' });
    httpMock.expectOne('/frontend-audit').flush({});

    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(403);
  });

  describe('hospital scope refused (the one tenant resolver)', () => {
    function refuse(reason: string, hospitalId?: string): HttpErrorResponse | undefined {
      let error: HttpErrorResponse | undefined;
      http.get('/patients').subscribe({ error: (e) => (error = e) });
      httpMock
        .expectOne('/patients')
        .flush(
          { code: 'hospital_scope_refused', reason, ...(hospitalId ? { hospitalId } : {}) },
          { status: 403, statusText: 'Forbidden' },
        );
      return error;
    }

    it('a stale chip (the SELECTED hospital refused): forgets it and re-reads the scope, no forbidden page', () => {
      const error = refuse('NO_LONGER_PERMITTED', 'hospital-a');

      expect(sessionScope.forgetHospital).toHaveBeenCalledOnceWith('hospital-a');
      expect(sessionScope.hydrate).toHaveBeenCalledTimes(1);
      expect(router.navigate).not.toHaveBeenCalled();
      expect(error?.status).toBe(403);
    });

    it('a stale link to another hospital: forgets THAT one only, keeps the selection, no re-bootstrap', () => {
      const error = refuse('NO_LONGER_PERMITTED', 'hospital-b');

      expect(sessionScope.forgetHospital).toHaveBeenCalledOnceWith('hospital-b');
      expect(sessionScope.hydrate).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
      expect(error?.status).toBe(403);
    });

    it('a refusal that names no hospital forgets nothing', () => {
      refuse('NO_LONGER_PERMITTED');

      expect(sessionScope.forgetHospital).not.toHaveBeenCalled();
      expect(sessionScope.hydrate).not.toHaveBeenCalled();
    });

    it('leaves any other refusal to the page: no re-bootstrap, no redirect', () => {
      const error = refuse('NOT_PERMITTED');

      expect(sessionScope.hydrate).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
      expect(error?.status).toBe(403);
    });
  });

  it('a refused MFA step-up (403 mfa.stepup.*) goes back to the page: no redirect, no refresh, no sign-out', () => {
    let error: HttpErrorResponse | undefined;
    http.post('/auth/mfa/enroll', {}).subscribe({ error: (e) => (error = e) });
    httpMock
      .expectOne('/auth/mfa/enroll')
      .flush(
        { code: 'mfa.stepup.invalid', message: 'not accepted' },
        { status: 403, statusText: 'Forbidden' },
      );

    expect(router.navigate).not.toHaveBeenCalled();
    httpMock.expectNone('/auth/token/refresh');
    expect(error?.status).toBe(403);
    expect((error?.error as { code: string }).code).toBe('mfa.stepup.invalid');
  });

  it('on non-silent 403, redirects to the error page', () => {
    let error: HttpErrorResponse | undefined;
    http.post('/billing-invoices', {}).subscribe({ error: (e) => (error = e) });
    httpMock.expectOne('/billing-invoices').flush(null, { status: 403, statusText: 'Forbidden' });

    expect(router.navigate).toHaveBeenCalledWith(['/error/403']);
    // A server refusal names no route roles: the 403 page falls back to super-admin.
    expect(noteRefusal).toHaveBeenCalledWith(null);
    expect(error?.status).toBe(403);
  });

  it('lets other error statuses propagate without side effects', () => {
    let error: HttpErrorResponse | undefined;
    http.get('/data').subscribe({ error: (e) => (error = e) });
    httpMock.expectOne('/data').flush(null, { status: 500, statusText: 'Server Error' });

    expect(auth.logout).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
    expect(error?.status).toBe(500);
  });

  describe('downtime read-only 503 (P3 #23a)', () => {
    it('marks the banner on 503 with the X-Readonly-Mode header, still rethrowing', () => {
      const downtime = TestBed.inject(DowntimeService);

      let error: HttpErrorResponse | undefined;
      http.post('/patients', {}).subscribe({ error: (e) => (error = e) });
      httpMock.expectOne('/patients').flush(
        { error: 'READ_ONLY_MODE', message: 'Maintenance until 14:00', customMessage: true },
        {
          status: 503,
          statusText: 'Service Unavailable',
          headers: { 'X-Readonly-Mode': 'true' },
        },
      );

      expect(downtime.status()?.readOnly).toBeTrue();
      expect(downtime.status()?.message).toBe('Maintenance until 14:00');
      expect(error?.status).toBe(503);
    });

    it('QA D1407: the default sentence leaves the banner on its own translated text', () => {
      const downtime = TestBed.inject(DowntimeService);

      http.post('/patients', {}).subscribe({ error: () => undefined });
      httpMock.expectOne('/patients').flush(
        { error: 'READ_ONLY_MODE', message: 'The system is read-only', customMessage: false },
        {
          status: 503,
          statusText: 'Service Unavailable',
          headers: { 'X-Readonly-Mode': 'true' },
        },
      );

      expect(downtime.status()?.readOnly).toBeTrue();
      expect(downtime.status()?.message).toBeNull();
    });

    it('a bare 503 without the header does not touch the downtime state', () => {
      const downtime = TestBed.inject(DowntimeService);

      let error: HttpErrorResponse | undefined;
      http.post('/patients', {}).subscribe({ error: (e) => (error = e) });
      httpMock
        .expectOne('/patients')
        .flush({ message: 'down' }, { status: 503, statusText: 'Service Unavailable' });

      expect(downtime.status()).toBeNull();
      expect(error?.status).toBe(503);
    });
  });
});

describe('errorInterceptor with the real AuthService (R116-P4-L2)', () => {
  it('one sign-out click sends one request, whatever was still on its way', () => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withXhr(), withInterceptors([errorInterceptor])),
        provideHttpClientTesting(),
        { provide: Router, useValue: { navigate: () => Promise.resolve(true), url: '/dashboard' } },
        { provide: OidcAuthService, useValue: { signInAgain: () => false } },
        {
          provide: ImpersonationService,
          useValue: { isActive: () => false, currentSupportSession: () => null },
        },
        { provide: TranslateService, useValue: { instant: (key: string) => key } },
      ],
    });
    const auth = TestBed.inject(AuthService);
    const http = TestBed.inject(HttpClient);
    const httpMock = TestBed.inject(HttpTestingController);
    auth.setToken('current.jwt.token');
    for (const path of ['/dashboard/summary', '/appointments']) {
      http.get(path).subscribe({ error: () => undefined });
    }

    auth.logout();
    // The server revoked the session: the requests sent before the click are refused.
    for (const path of ['/dashboard/summary', '/appointments']) {
      httpMock.expectOne(path).flush(null, { status: 401, statusText: 'Unauthorized' });
    }

    httpMock.expectOne((r) => r.url.endsWith('/api/auth/logout')).flush(null);
    httpMock.verify();
  });
});
