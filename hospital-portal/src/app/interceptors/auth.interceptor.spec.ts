import { TestBed } from '@angular/core/testing';
import { HttpClient, provideHttpClient, withInterceptors, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router } from '@angular/router';

import { apiPrefixInterceptor } from './auth.interceptor';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { allHospitalsRequestOptions, targetHospitalRequestOptions } from '../core/request-scope';

describe('apiPrefixInterceptor', () => {
  let http: HttpClient;
  let httpMock: HttpTestingController;
  let auth: jasmine.SpyObj<AuthService>;
  let router: jasmine.SpyObj<Router>;
  let effectiveHospitalId: string | null;
  let superAdmin = false;

  beforeEach(() => {
    auth = jasmine.createSpyObj('AuthService', [
      'getToken',
      'isExpired',
      'getRefreshToken',
      'getUserProfile',
      'logout',
    ]);
    router = jasmine.createSpyObj('Router', ['navigate']);
    router.navigate.and.resolveTo(true);
    effectiveHospitalId = 'h1';
    superAdmin = false;

    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withXhr(), withInterceptors([apiPrefixInterceptor])),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: auth },
        { provide: Router, useValue: router },
        {
          provide: RoleContextService,
          useValue: {
            effectiveHospitalIdForRequest: () => effectiveHospitalId,
            isSuperAdmin: () => superAdmin,
          } as unknown as RoleContextService,
        },
      ],
    });
    http = TestBed.inject(HttpClient);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => httpMock.verify());

  it('keeps an explicit row target in global view without leaking it to the next read', () => {
    effectiveHospitalId = null;
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(false);
    http.put('/wards/w2', {}, { headers: { 'X-Hospital-Id': 'h2' } }).subscribe();
    const write = httpMock.expectOne('/api/wards/w2');
    expect(write.request.headers.get('X-Hospital-Id')).toBe('h2');
    write.flush({});
    http.get('/wards').subscribe();
    const read = httpMock.expectOne('/api/wards');
    expect(read.request.headers.has('X-Hospital-Id')).toBeFalse();
    read.flush([]);
  });
  it('keeps staff writes in their session hospital even when a request supplies another target', () => {
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(false);
    http.put('/wards/w2', {}, { headers: { 'X-Hospital-Id': 'h2' } }).subscribe();
    const write = httpMock.expectOne('/api/wards/w2');
    expect(write.request.headers.get('X-Hospital-Id')).toBe('h1');
    write.flush({});
  });

  it('PR #1163: a super-admin all-hospitals read goes without the pinned hospital; nobody else may drop it', () => {
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(false);
    superAdmin = true;
    http.get('/imaging/orders', allHospitalsRequestOptions()).subscribe();
    const all = httpMock.expectOne('/api/imaging/orders');
    expect(all.request.headers.has('X-Hospital-Id')).toBeFalse();
    all.flush([]);
    http.get('/imaging/orders').subscribe();
    const pinned = httpMock.expectOne('/api/imaging/orders');
    expect(pinned.request.headers.get('X-Hospital-Id')).toBe('h1');
    pinned.flush([]);

    superAdmin = false;
    http.get('/imaging/orders', allHospitalsRequestOptions()).subscribe();
    const staff = httpMock.expectOne('/api/imaging/orders');
    expect(staff.request.headers.get('X-Hospital-Id')).toBe('h1');
    staff.flush([]);
  });

  it('honors a targeted hospital only for super-admin and only on that request', () => {
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(false);
    superAdmin = true;
    http.post('/admissions/a/assign-bed', {}, targetHospitalRequestOptions('h2')).subscribe();
    const targeted = httpMock.expectOne('/api/admissions/a/assign-bed');
    expect(targeted.request.headers.get('X-Hospital-Id')).toBe('h2');
    targeted.flush({});
    http.get('/beds/available').subscribe();
    const next = httpMock.expectOne('/api/beds/available');
    expect(next.request.headers.get('X-Hospital-Id')).toBe('h1');
    next.flush([]);
    superAdmin = false;
    for (const hospital of ['h1', null]) {
      effectiveHospitalId = hospital;
      const refused = jasmine.createSpy('refused');
      http
        .post('/admissions/a/assign-bed', {}, targetHospitalRequestOptions('h2'))
        .subscribe({ error: refused });
      expect(refused).toHaveBeenCalledWith(jasmine.objectContaining({ status: 403 }));
      httpMock.expectNone('/api/admissions/a/assign-bed');
    }
  });

  it('leaves absolute URLs untouched', () => {
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(false);
    http.get('https://external.test/ping').subscribe();
    const req = httpMock.expectOne('https://external.test/ping');
    expect(req.request.headers.has('Authorization')).toBeFalse();
    req.flush({});
  });

  it('leaves i18n asset requests untouched', () => {
    http.get('assets/i18n/en.json').subscribe();
    const req = httpMock.expectOne('assets/i18n/en.json');
    expect(req.request.headers.has('Authorization')).toBeFalse();
    req.flush({});
  });

  it('prefixes relative URLs with /api and attaches Bearer + X-Hospital-Id', () => {
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(false);
    http.get('patients').subscribe();
    const req = httpMock.expectOne('/api/patients');
    expect(req.request.headers.get('Authorization')).toBe('Bearer t1');
    expect(req.request.headers.get('X-Hospital-Id')).toBe('h1');
    req.flush([]);
  });

  it('sends the token but never X-Hospital-Id on the scope-establishing calls', () => {
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(false);
    for (const url of [
      'auth/session/bootstrap',
      'auth/logout',
      'auth/token/refresh',
      'me/assignments',
      'auth/me/complete-setup',
      'auth/me/change-password',
      'auth/me/change-username',
    ]) {
      http.get(url).subscribe();
      const req = httpMock.expectOne('/api/' + url);
      expect(req.request.headers.get('Authorization')).withContext(url).toBe('Bearer t1');
      expect(req.request.headers.has('X-Hospital-Id')).withContext(url).toBeFalse();
      req.flush({});
    }
    for (const url of ['me/hospital', 'me/assignments/extra', 'auth/sessionless']) {
      http.get(url).subscribe();
      const req = httpMock.expectOne('/api/' + url);
      expect(req.request.headers.get('X-Hospital-Id')).withContext(url).toBe('h1');
      req.flush({});
    }
  });

  it('normalizes a leading /api/ so the prefix is never doubled', () => {
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(false);
    http.get('/api/patients').subscribe();
    const req = httpMock.expectOne('/api/patients');
    req.flush([]);
  });

  it('omits X-Hospital-Id when the effective hospital id is null (global view)', () => {
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(false);
    effectiveHospitalId = null;
    http.get('patients').subscribe();
    const req = httpMock.expectOne('/api/patients');
    expect(req.request.headers.has('X-Hospital-Id')).toBeFalse();
    req.flush([]);
  });

  it('never attaches credentials to public auth endpoints', () => {
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(false);
    http.post('/auth/login', {}).subscribe();
    const req = httpMock.expectOne('/api/auth/login');
    expect(req.request.headers.has('Authorization')).toBeFalse();
    expect(req.request.headers.has('X-Hospital-Id')).toBeFalse();
    req.flush({});
  });

  it('never attaches credentials to the activation endpoints, which a stale token would break', () => {
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(true);
    http.get('/auth/verify-email', { params: { email: 'a@b.c', token: 't' } }).subscribe();
    http.post('/auth/resend-verification', null, { params: { email: 'a@b.c' } }).subscribe();
    const verify = httpMock.expectOne((r) => r.url === '/api/auth/verify-email');
    const resend = httpMock.expectOne((r) => r.url === '/api/auth/resend-verification');
    expect(verify.request.headers.has('Authorization')).toBeFalse();
    expect(resend.request.headers.has('Authorization')).toBeFalse();
    verify.flush({});
    resend.flush({});
  });

  it('sends no Authorization header when there is no token', () => {
    auth.getToken.and.returnValue(null);
    http.get('patients').subscribe();
    const req = httpMock.expectOne('/api/patients');
    expect(req.request.headers.has('Authorization')).toBeFalse();
    expect(req.request.headers.get('X-Hospital-Id')).toBe('h1');
    req.flush([]);
  });

  it('rejects a stale staff target before forwarding an expired bearer', () => {
    superAdmin = false;
    auth.getToken.and.returnValue('expired');
    auth.isExpired.and.returnValue(true);
    auth.getRefreshToken.and.returnValue('refresh');
    const refused = jasmine.createSpy('refused');
    http
      .post('/admissions/a/assign-bed', {}, targetHospitalRequestOptions('h2'))
      .subscribe({ error: refused });
    expect(refused).toHaveBeenCalledWith(jasmine.objectContaining({ status: 403 }));
    httpMock.expectNone('/api/admissions/a/assign-bed');
  });

  it('hard-logs-out on an expired token with no refresh evidence', () => {
    auth.getToken.and.returnValue('expired');
    auth.isExpired.and.returnValue(true);
    auth.getRefreshToken.and.returnValue(null);
    auth.getUserProfile.and.returnValue(null);

    let completed = false;
    http.get('patients').subscribe({ complete: () => (completed = true) });

    httpMock.expectNone('/api/patients');
    expect(auth.logout).toHaveBeenCalled();
    expect(router.navigate).toHaveBeenCalledWith(['/login']);
    expect(completed).toBeTrue(); // EMPTY completes without emitting
  });

  it('forwards the expired bearer when a session profile exists (cookie refresh path)', () => {
    auth.getToken.and.returnValue('expired');
    auth.isExpired.and.returnValue(true);
    auth.getRefreshToken.and.returnValue(null);
    auth.getUserProfile.and.returnValue({ username: 'u1' } as never);

    http.get('patients').subscribe();
    const req = httpMock.expectOne('/api/patients');
    expect(req.request.headers.get('Authorization')).toBe('Bearer expired');
    expect(auth.logout).not.toHaveBeenCalled();
    req.flush([]);
  });
});
