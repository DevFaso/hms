import { signal } from '@angular/core';
import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { Subject, of, throwError } from 'rxjs';
import { RoleContextService } from '../core/role-context.service';
import { HospitalService } from '../services/hospital.service';
import {
  DEFAULT_HOSPITAL_TIME_ZONE,
  HospitalTimeZoneService,
  usableHospitalTimeZone,
} from './hospital-time-zone.service';

describe('HospitalTimeZoneService', () => {
  it('accepts a valid hospital zone and falls back for absent or invalid settings', () => {
    expect(usableHospitalTimeZone('Pacific/Auckland')).toBe('Pacific/Auckland');
    expect(usableHospitalTimeZone('bad-zone')).toBe(DEFAULT_HOSPITAL_TIME_ZONE);
    expect(usableHospitalTimeZone(null)).toBe(DEFAULT_HOSPITAL_TIME_ZONE);
  });

  it('switches with hospital scope and ignores a stale response', fakeAsync(() => {
    const scope = signal<string | null>('a');
    const slow = new Subject<any>();
    const getById = jasmine
      .createSpy('getById')
      .and.callFake((id: string) =>
        id === 'a'
          ? slow
          : id === 'b'
            ? of({ effectiveTimeZone: 'Pacific/Auckland' })
            : throwError(() => new Error('offline')),
      );
    TestBed.configureTestingModule({
      providers: [
        { provide: RoleContextService, useValue: { effectiveHospitalIdForRequest: scope } },
        { provide: HospitalService, useValue: { getById } },
      ],
    });
    const service = TestBed.inject(HospitalTimeZoneService);
    TestBed.tick();
    tick();
    scope.set('b');
    TestBed.tick();
    tick();
    expect(service.timeZone()).toBe('Pacific/Auckland');
    slow.next({ effectiveTimeZone: 'America/New_York' });
    expect(service.timeZone()).toBe('Pacific/Auckland');
    scope.set('c');
    TestBed.tick();
    tick();
    expect(service.timeZone()).toBe(DEFAULT_HOSPITAL_TIME_ZONE);
    scope.set(null);
    TestBed.tick();
    tick();
    expect(service.timeZone()).toBe(DEFAULT_HOSPITAL_TIME_ZONE);
  }));
});
