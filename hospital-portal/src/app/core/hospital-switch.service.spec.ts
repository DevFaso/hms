import { TestBed } from '@angular/core/testing';
import { HttpClient, provideHttpClient, withInterceptors, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router } from '@angular/router';

import { AuthService } from '../auth/auth.service';
import { apiPrefixInterceptor } from '../interceptors/auth.interceptor';
import { HOSPITAL_SWITCH_PAGE, HospitalSwitchService } from './hospital-switch.service';
import { RoleContextService } from './role-context.service';

/**
 * QA r118 (Y-1): a doctor holding the same role at two hospitals had no way to
 * choose between them. The choice scopes every request (the real interceptor
 * is under test here), and it is only ever one of the session's hospitals.
 */
describe('HospitalSwitchService (QA r118, Y-1)', () => {
  const A = { id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', name: 'Hospital A' };
  const B = { id: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', name: 'Hospital B' };
  const ELSEWHERE = 'cccccccc-cccc-4ccc-8ccc-cccccccccccc';

  let roleContext: RoleContextService;
  let service: HospitalSwitchService;
  let http: HttpClient;
  let httpMock: HttpTestingController;
  let opened: string[];
  let openPage: (url: string) => void;

  beforeEach(() => {
    sessionStorage.removeItem('hms.chosenHospital');
    const auth = jasmine.createSpyObj<AuthService>('AuthService', [
      'getToken',
      'isExpired',
      'resolveLandingPath',
    ]);
    auth.getToken.and.returnValue('t1');
    auth.isExpired.and.returnValue(false);
    auth.resolveLandingPath.and.returnValue('/dashboard');
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withXhr(), withInterceptors([apiPrefixInterceptor])),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: auth },
        { provide: Router, useValue: { url: '/encounters?status=ARRIVED' } },
      ],
    });
    roleContext = TestBed.inject(RoleContextService);
    roleContext.forgetChosenHospital();
    roleContext.setRoles(['ROLE_DOCTOR']);
    roleContext.setPermittedHospitalIds([A.id, B.id]);
    roleContext.setWorkHospitals([A, B]);
    roleContext.activeHospitalId = A.id;
    service = TestBed.inject(HospitalSwitchService);
    http = TestBed.inject(HttpClient);
    httpMock = TestBed.inject(HttpTestingController);
    opened = [];
    openPage = HOSPITAL_SWITCH_PAGE.open;
    HOSPITAL_SWITCH_PAGE.open = (url: string) => opened.push(url);
  });

  afterEach(() => {
    HOSPITAL_SWITCH_PAGE.open = openPage;
    sessionStorage.removeItem('hms.chosenHospital');
    httpMock.verify();
  });

  function hospitalOfNextRequest(): string | null {
    http.get('/encounters').subscribe();
    const request = httpMock.expectOne('/api/encounters');
    request.flush([]);
    return request.request.headers.get('X-Hospital-Id');
  }

  it('the first choice of the other hospital scopes every request to it and reloads the page asked for', () => {
    expect(hospitalOfNextRequest()).toBe(A.id);

    expect(service.switchTo(B.id)).toBeTrue();

    expect(hospitalOfNextRequest()).toBe(B.id);
    expect(opened).toEqual(['/encounters?status=ARRIVED']);
  });

  it('the first choice of the hospital already on screen reloads nothing', () => {
    expect(service.switchTo(A.id)).toBeTrue();

    expect(roleContext.hospitalChoicePending()).toBeFalse();
    expect(hospitalOfNextRequest()).toBe(A.id);
    expect(opened).toEqual([]);
  });

  it('a later move leaves the page of the hospital being left for the landing page', () => {
    service.switchTo(A.id);

    service.switchTo(B.id);

    expect(hospitalOfNextRequest()).toBe(B.id);
    expect(opened).toEqual(['/dashboard']);
  });

  it('a hospital the session does not list is never sent, and nothing reloads', () => {
    expect(service.switchTo(ELSEWHERE)).toBeFalse();

    expect(hospitalOfNextRequest()).toBe(A.id);
    expect(roleContext.hospitalChoicePending()).toBeTrue();
    expect(opened).toEqual([]);
  });
});
