import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { Subject, of, throwError } from 'rxjs';
import { HospitalService, HospitalMinimal } from '../services/hospital.service';
import { RoleContextService } from './role-context.service';
import { ActingCapabilitiesService } from './acting-capabilities.service';

describe('ActingCapabilitiesService', () => {
  let context: RoleContextService;
  let hospitals: jasmine.SpyObj<HospitalService>;
  let service: ActingCapabilitiesService;
  const flags = {
    clinicalWrite: true,
    moneyWrite: false,
    dispensingWrite: false,
    stockWrite: false,
    recordReleaseDecide: false,
    appointmentWrite: false,
    patientRecordWrite: false,
  };

  beforeEach(() => {
    hospitals = jasmine.createSpyObj('HospitalService', ['getMyHospital']);
    hospitals.getMyHospital.and.returnValue(of({ id: 'a', name: 'A', capabilities: flags }));
    TestBed.configureTestingModule({
      providers: [
        RoleContextService,
        ActingCapabilitiesService,
        provideRouter([{ path: '**', children: [] }]),
        { provide: HospitalService, useValue: hospitals },
      ],
    });
    context = TestBed.inject(RoleContextService);
    context.setRoles(['ROLE_DOCTOR']);
    context.activeHospitalId = 'a';
    context.markSessionResolved();
    service = TestBed.inject(ActingCapabilitiesService);
    TestBed.tick();
  });

  it('uses server flags and denies a group the server refused', () => {
    expect(service.canWrite('clinicalWrite')).toBeTrue();
    expect(service.canWrite('moneyWrite')).toBeFalse();
  });

  it('removes the old permission immediately on a hospital switch and ignores stale responses', () => {
    const pending = new Subject<HospitalMinimal>();
    hospitals.getMyHospital.and.returnValue(pending);
    context.activeHospitalId = 'b';
    expect(service.canWrite('clinicalWrite')).toBeFalse();
    TestBed.tick();
    pending.next({ id: 'a', name: 'A', capabilities: flags });
    expect(service.canWrite('clinicalWrite')).toBeFalse();
    pending.next({ id: 'b', name: 'B', capabilities: flags });
    expect(service.canWrite('clinicalWrite')).toBeTrue();
  });

  it('denies writes on failure, absent flags, and sign-out', () => {
    hospitals.getMyHospital.and.returnValue(throwError(() => new Error('offline')));
    context.activeHospitalId = 'b';
    TestBed.tick();
    expect(service.canWrite('clinicalWrite')).toBeFalse();
    hospitals.getMyHospital.and.returnValue(of({ id: 'c', name: 'C' }));
    context.activeHospitalId = 'c';
    TestBed.tick();
    expect(service.canWrite('clinicalWrite')).toBeFalse();
    context.clearSession();
    expect(service.canWrite('clinicalWrite')).toBeFalse();
  });

  it('recovers after a failed first load without a scope change once refresh() is called', () => {
    hospitals.getMyHospital.and.returnValue(throwError(() => new Error('offline')));
    context.activeHospitalId = 'b';
    TestBed.tick();
    expect(service.canWrite('clinicalWrite')).toBeFalse();
    hospitals.getMyHospital.and.returnValue(of({ id: 'b', name: 'B', capabilities: flags }));
    service.refresh();
    TestBed.tick();
    expect(service.canWrite('clinicalWrite')).toBeTrue();
  });

  it('does not re-request a scope whose answer already arrived', () => {
    const calls = hospitals.getMyHospital.calls.count();
    service.refresh();
    TestBed.tick();
    expect(hospitals.getMyHospital.calls.count()).toBe(calls);
    expect(service.canWrite('clinicalWrite')).toBeTrue();
  });

  it('asks again after a failed load when the user moves to another page', async () => {
    hospitals.getMyHospital.and.returnValue(throwError(() => new Error('offline')));
    context.activeHospitalId = 'b';
    TestBed.tick();
    expect(service.canWrite('clinicalWrite')).toBeFalse();
    hospitals.getMyHospital.and.returnValue(of({ id: 'b', name: 'B', capabilities: flags }));
    await TestBed.inject(Router).navigateByUrl('/elsewhere');
    TestBed.tick();
    expect(service.canWrite('clinicalWrite')).toBeTrue();
  });

  it('asks again after a failed load when the browser comes back online', () => {
    hospitals.getMyHospital.and.returnValue(throwError(() => new Error('offline')));
    context.activeHospitalId = 'b';
    TestBed.tick();
    expect(service.canWrite('clinicalWrite')).toBeFalse();
    hospitals.getMyHospital.and.returnValue(of({ id: 'b', name: 'B', capabilities: flags }));
    globalThis.dispatchEvent(new Event('online'));
    TestBed.tick();
    expect(service.canWrite('clinicalWrite')).toBeTrue();
  });
});
