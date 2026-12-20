import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';

import { StaffService, isClinicalProvider, isPhysician } from './staff.service';

describe('staff provider predicates', () => {
  it('admits only physicians as admitting or discharging provider (QA D176)', () => {
    expect(isPhysician({ roleCode: 'ROLE_DOCTOR' })).toBeTrue();
    expect(isPhysician({ roleCode: 'ROLE_SURGEON' })).toBeTrue();
    expect(isPhysician({ roleCode: 'PHYSICIAN' })).toBeTrue();
    expect(isPhysician({ roleCode: 'ROLE_NURSE' })).toBeFalse();
    expect(isPhysician({ roleCode: 'ROLE_MIDWIFE' })).toBeFalse();
    expect(isPhysician({ roleCode: undefined })).toBeFalse();
  });

  it('still counts nurses and midwives as clinical providers elsewhere', () => {
    expect(isClinicalProvider({ roleCode: 'ROLE_NURSE' })).toBeTrue();
    expect(isClinicalProvider({ roleCode: 'ROLE_MIDWIFE' })).toBeTrue();
  });
});

describe('isClinicalProvider (QA D1164)', () => {
  it('offers the midwife as a visit provider, as the walk-in and check-in paths accept her', () => {
    expect(isClinicalProvider({ roleCode: 'ROLE_MIDWIFE' })).toBeTrue();
    expect(isClinicalProvider({ roleCode: 'ROLE_DOCTOR' })).toBeTrue();
    expect(isClinicalProvider({ roleCode: 'ROLE_RECEPTIONIST' })).toBeFalse();
  });
});

describe('StaffService pickers (QA r111 P3-01/P3-02/P3-05)', () => {
  let service: StaffService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(StaffService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('assignable() never offers a deactivated member', () => {
    let names: string[] = [];
    service.assignable().subscribe((rows) => (names = rows.map((r) => r.name)));
    http.expectOne('/staff').flush([
      { id: '1', name: 'Actif FICTIF', active: true },
      { id: '2', name: 'Parti FICTIF', active: false },
    ]);
    expect(names).toEqual(['Actif FICTIF']);
  });

  it('eligibleUsers() asks the server for one hospital’s eligible accounts', () => {
    service.eligibleUsers('h-1').subscribe();
    const req = http.expectOne((r) => r.url === '/staff/eligible-users');
    expect(req.request.params.get('hospitalId')).toBe('h-1');
    req.flush([]);
  });

  it('deactivationImpact() reads the preview, which changes nothing', () => {
    service.deactivationImpact('s-1').subscribe();
    const req = http.expectOne('/staff/s-1/deactivation-impact');
    expect(req.request.method).toBe('GET');
    req.flush({});
  });
});
