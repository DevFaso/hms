import { signal } from '@angular/core';
import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Subject, of, throwError } from 'rxjs';
import { PatientListComponent } from './patient-list';
import { PatientService, PatientResponse } from '../services/patient.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { PermissionService } from '../core/permission.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * The list filters its rows in the browser, and a row carries only the end of the national health
 * code: the page asks the server which patients hold exactly the code typed, and keeps them.
 */
describe('PatientListComponent: a search by national health code', () => {
  let patients: jasmine.SpyObj<PatientService>;
  let roles: string[];
  const row = (id: string, lastName: string): PatientResponse => ({
    id,
    firstName: 'Mariam',
    lastName,
    mrn: 'CMT' + id,
    hospitalId: 'h1',
    active: true,
  });

  beforeEach(() => {
    roles = ['ROLE_RECEPTIONIST'];
    patients = jasmine.createSpyObj('PatientService', [
      'list',
      'searchNationalUniqueId',
      'searchNationalHealthCode',
    ]);
    patients.list.and.returnValue(of([row('1', 'Kabore'), row('2', 'Sawadogo')]));
    patients.searchNationalUniqueId.and.returnValue(of([]));
    patients.searchNationalHealthCode.and.returnValue(of([row('2', 'Sawadogo')]));
    const hospitals = jasmine.createSpyObj('HospitalService', ['list', 'getMyHospitalAsResponse']);
    hospitals.getMyHospitalAsResponse.and.returnValue(
      of({ id: 'h1', name: 'Hospital' } as HospitalResponse),
    );
    TestBed.configureTestingModule({
      imports: [PatientListComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        { provide: PatientService, useValue: patients },
        { provide: HospitalService, useValue: hospitals },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: signal(false),
            hasAnyActiveRole: () => false,
            hasAnyActiveRoleExactly: (asked: string[]) => asked.some((r) => roles.includes(r)),
          },
        },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['error']) },
      ],
    });
  });

  function mount() {
    const fixture = TestBed.createComponent(PatientListComponent);
    fixture.detectChanges();
    return fixture;
  }

  function search(term: string, fixture = mount()) {
    fixture.componentInstance.onSearchChange(term);
    tick(300);
    fixture.detectChanges();
    return fixture.componentInstance.filtered().map((p) => p.id);
  }

  it('finds the patient whose code is typed, however it is written', fakeAsync(() => {
    expect(search(' ab-12 345/x ')).toEqual(['2']);
    expect(patients.searchNationalHealthCode).toHaveBeenCalledWith('AB-12345/X');
  }));

  it('lists the code match first, with the patients the term also matches by name', fakeAsync(() => {
    patients.searchNationalHealthCode.and.returnValue(of([row('2', 'Sawadogo')]));
    patients.list.and.returnValue(of([row('1', 'Kabo'), row('2', 'Sawadogo')]));
    expect(search('KABO')).toEqual(['2', '1']);
  }));

  it('keeps answering by name when no patient holds the term as a code', fakeAsync(() => {
    patients.searchNationalHealthCode.and.returnValue(of([]));
    expect(search('Kabore')).toEqual(['1']);
  }));

  it('does not ask for a term too short to be a code, or for a role the server refuses', fakeAsync(() => {
    search('Kab');
    expect(patients.searchNationalHealthCode).not.toHaveBeenCalled();
    roles = ['ROLE_ADMIN'];
    expect(search('AB-12345/X')).toEqual([]);
    expect(patients.searchNationalHealthCode).not.toHaveBeenCalled();
  }));

  it('says so when the code search fails, instead of only « nobody found »', fakeAsync(() => {
    patients.searchNationalHealthCode.and.returnValue(throwError(() => new Error('down')));
    const fixture = mount();
    expect(search('AB-12345/X', fixture)).toEqual([]);
    const notice = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="health-code-search-failed"]',
    );
    expect(notice).not.toBeNull();
    patients.searchNationalHealthCode.and.returnValue(of([]));
    search('Kabore', fixture);
    expect(
      (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="health-code-search-failed"]',
      ),
    ).toBeNull();
  }));

  it('drops the answer to a term that is no longer the one typed', fakeAsync(() => {
    const late = new Subject<PatientResponse[]>();
    patients.searchNationalHealthCode.and.returnValue(late);
    const fixture = mount();
    search('AB-12345/X', fixture);
    patients.searchNationalHealthCode.and.returnValue(of([]));
    expect(search('Kabore', fixture)).toEqual(['1']);
    late.next([row('2', 'Sawadogo')]);
    fixture.detectChanges();
    expect(fixture.componentInstance.filtered().map((p) => p.id)).toEqual(['1']);
  }));
});
