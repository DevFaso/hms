import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { of, throwError } from 'rxjs';

import { AdmissionsComponent } from './admissions';
import { AdmissionResponse, AdmissionService } from '../services/admission.service';
import { DischargeService } from '../services/discharge.service';
import { PrescriptionService } from '../services/prescription.service';
import { HospitalResponse, HospitalService } from '../services/hospital.service';
import { StaffService } from '../services/staff.service';
import { PatientService } from '../services/patient.service';
import { DepartmentLookupService } from '../services/department-lookup.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { AuthService } from '../auth/auth.service';
import { BedResponse, BedService } from '../services/bed.service';
import { roleContextStub } from '../testing/role-context.stub';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA D1124 (round 20 merge): the bed-assign and discharge buttons were
 * disabled until their form was complete, so a click said nothing. They now
 * stay enabled, refuse the click, name the blank fields and keep `[disabled]`
 * for the request in flight only (shared/forms/submit-guard.directive.ts).
 */
describe('AdmissionsComponent submit buttons say why they refuse (QA D1124)', () => {
  const stay = {
    id: 'a1',
    hospitalId: 'h1',
    patientId: 'p1',
    patientName: 'Boukary Zongo',
    status: 'ACTIVE',
    roomBed: 'M1-04',
  } as AdmissionResponse;
  let admissions: jasmine.SpyObj<AdmissionService>;

  function mount() {
    admissions = jasmine.createSpyObj<AdmissionService>('AdmissionService', [
      'getAll',
      'leftInLabour',
      'assignBed',
      'discharge',
    ]);
    admissions.leftInLabour.and.returnValue(of([]));
    admissions.getAll.and.returnValue(of([stay]));
    admissions.assignBed.and.returnValue(of(stay));
    admissions.discharge.and.returnValue(of(stay));
    const hospitals = jasmine.createSpyObj<HospitalService>('HospitalService', [
      'list',
      'getMyHospitalAsResponse',
    ]);
    hospitals.list.and.returnValue(of([]));
    hospitals.getMyHospitalAsResponse.and.returnValue(of({ id: 'h1' } as HospitalResponse));
    const staff = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staff.list.and.returnValue(of([]));
    const departments = jasmine.createSpyObj<DepartmentLookupService>('DepartmentLookupService', [
      'getActiveDepartments',
    ]);
    departments.getActiveDepartments.and.returnValue(of([]));
    const beds = jasmine.createSpyObj<BedService>('BedService', ['getAvailableBeds']);
    beds.getAvailableBeds.and.returnValue(
      of([{ id: 'b1', label: 'M1-05', wardName: 'Médecine' } as BedResponse]),
    );
    const auth = jasmine.createSpyObj<AuthService>('AuthService', ['getUserProfile']);
    auth.getUserProfile.and.returnValue(null);
    TestBed.configureTestingModule({
      imports: [AdmissionsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: AdmissionService, useValue: admissions },
        {
          provide: DischargeService,
          useValue: { summaryForEncounter: () => of(null), openAlerts: () => of([]) },
        },
        { provide: PrescriptionService, useValue: { list: () => of([]) } },
        { provide: HospitalService, useValue: hospitals },
        { provide: StaffService, useValue: staff },
        { provide: PatientService, useValue: jasmine.createSpyObj('PatientService', ['list']) },
        { provide: DepartmentLookupService, useValue: departments },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: AuthService, useValue: auth },
        { provide: BedService, useValue: beds },
        { provide: HospitalScopeUrlService, useValue: { applyUrlScopeSync: () => undefined } },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({}) } },
        },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h1',
            roles: ['ROLE_DOCTOR'],
          }),
        },
      ],
    });
    const fixture = TestBed.createComponent(AdmissionsComponent);
    fixture.detectChanges();
    return fixture;
  }

  it('Assign bed with no bed chosen is refused, the picker is marked, the button stays enabled', () => {
    const fixture = mount();
    fixture.componentInstance.openBedAssign(stay);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const dialog = host.querySelector<HTMLElement>(
      '[aria-labelledby="admissions-dialog-1-title"]',
    )!;
    const assign = dialog.querySelector<HTMLButtonElement>('.modal-actions .btn-primary')!;
    expect(assign.disabled).withContext('never silently disabled').toBeFalse();
    assign.click();
    fixture.detectChanges();
    expect(admissions.assignBed).not.toHaveBeenCalled();
    expect(host.querySelector('#adm-bed-select')?.getAttribute('aria-invalid')).toBe('true');
    expect(dialog.querySelector('[data-testid="submit-guard-reason"]')).not.toBeNull();

    // QA D1280 (round 27): the picker now declares `required`, so the guard
    // reads its DOM value; the bed is chosen the way the nurse does, in the
    // picker (setting the signal alone left the select showing "—").
    const picker = host.querySelector<HTMLSelectElement>('#adm-bed-select')!;
    picker.value = 'b1';
    picker.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(fixture.componentInstance.selectedBedId()).toBe('b1');
    assign.click();
    expect(admissions.assignBed).toHaveBeenCalledTimes(1);
  });

  it('Discharge with blank required fields is refused and names them', () => {
    const fixture = mount();
    fixture.componentInstance.confirmDischarge(stay);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const dialog = host.querySelector<HTMLElement>(
      '[aria-labelledby="admissions-dialog-5-title"]',
    )!;
    const discharge = dialog.querySelector<HTMLButtonElement>('.modal-actions .btn-primary')!;
    expect(discharge.disabled).withContext('never silently disabled').toBeFalse();
    discharge.click();
    fixture.detectChanges();
    expect(admissions.discharge).not.toHaveBeenCalled();
    expect(host.querySelector('#discharge-diagnosis')?.getAttribute('aria-invalid')).toBe('true');
    expect(host.querySelector('#discharge-summary')?.getAttribute('aria-invalid')).toBe('true');
    expect(dialog.querySelector('[data-testid="submit-guard-reason"]')).not.toBeNull();
  });

  it('QA R117-I-04: open urgent alerts are listed, confirmed once, and the confirmation is sent', async () => {
    const fixture = mount();
    const openAlerts = spyOn(TestBed.inject(DischargeService), 'openAlerts').and.returnValue(
      of([{ key: 'al-1', label: 'Post-partum', message: 'TA 165/112', raisedAt: null }]),
    );
    const cmp = fixture.componentInstance;
    cmp.confirmDischarge(stay);
    Object.assign(cmp.dischargeForm, {
      dischargeSummary: 'Évolution favorable',
      dischargeDiagnosis: 'O14.9',
      dischargingProviderId: 'st-1',
    });
    spyOn(cmp, 'dischargeProviders').and.returnValue([{ id: 'st-1', name: 'Dr', username: '' }]);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    expect(openAlerts).toHaveBeenCalledWith('stay', stay.id);
    expect(host.querySelector('[data-testid="discharge-open-alert"]')?.textContent).toContain(
      'TA 165/112',
    );
    const dialog = host.querySelector('[aria-labelledby="admissions-dialog-5-title"]')!;
    const discharge = dialog.querySelector<HTMLButtonElement>('.modal-actions .btn-primary')!;
    discharge.click();
    expect(admissions.discharge).withContext('not confirmed').not.toHaveBeenCalled();
    const box = dialog.querySelector<HTMLInputElement>('#discharge-confirm-alerts')!;
    expect(box.getAttribute('aria-invalid')).toBe('true');

    box.click();
    fixture.detectChanges();
    // Another alert is raised before the discharge is sent: the server refuses, the dialog lists it and asks again.
    openAlerts.and.returnValue(
      of([
        { key: 'al-1', label: 'Post-partum', message: 'TA 165/112', raisedAt: null },
        { key: 'al-2', label: 'NEWS2', message: 'NEWS2 9', raisedAt: null },
      ]),
    );
    admissions.discharge.and.returnValue(throwError(() => new Error('refused')));
    discharge.click();
    expect(admissions.discharge.calls.mostRecent().args[1]['confirmedOpenAlerts']).toEqual([
      'al-1',
    ]);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(dialog.textContent).toContain('NEWS2 9');
    admissions.discharge.calls.reset();
    discharge.click();
    expect(admissions.discharge).withContext('the new alert').not.toHaveBeenCalled();

    dialog.querySelector<HTMLInputElement>('#discharge-confirm-alerts')!.click();
    fixture.detectChanges();
    discharge.click();
    // Re-test of R117 (F4): the alert raised since the list was read is listed first.
    expect(admissions.discharge.calls.mostRecent().args[1]['confirmedOpenAlerts']).toEqual([
      'al-2',
      'al-1',
    ]);
  });
});
