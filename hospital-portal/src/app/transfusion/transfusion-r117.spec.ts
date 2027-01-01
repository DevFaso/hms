import { mouseClick } from '../testing/mouse-click';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { of, throwError } from 'rxjs';

import { TransfusionComponent } from './transfusion';
import {
  BloodUnitResponse,
  CrossmatchResponse,
  TransfusionAdministrationResponse,
  TransfusionRequestResponse,
  TransfusionService,
} from '../services/transfusion.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { roleContextStub } from '../testing/role-context.stub';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA r117, blood bank.
 *
 * D2: a crossmatch the server invalidated (the patient's group was corrected after it) is shown as to be
 * redone, with nothing offered on it, and a refusal from the server stays on the screen.
 * D3: the volume given at the end is held to the bag's own volume.
 * D4: the bedside dialog shows the patient and the unit side by side, prefills no identity check, and asks
 * for the vital signs before the start without ever requiring them.
 */
function unit(overrides: Partial<BloodUnitResponse> = {}): BloodUnitResponse {
  return {
    id: 'u1',
    unitNumber: 'UNIT-A1',
    productType: 'PACKED_RED_CELLS',
    aboGroup: 'A',
    rhFactor: 'POSITIVE',
    volumeMl: 280,
    expiresOn: '2027-01-20',
    expired: false,
    status: 'CROSSMATCHED',
    ...overrides,
  } as BloodUnitResponse;
}

function crossmatch(overrides: Partial<CrossmatchResponse> = {}): CrossmatchResponse {
  return {
    id: 'xm-1',
    requestId: 'req-1',
    bloodUnitId: 'u1',
    unitNumber: 'UNIT-A1',
    compatible: true,
    usable: true,
    ...overrides,
  } as CrossmatchResponse;
}

function request(overrides: Partial<TransfusionRequestResponse> = {}): TransfusionRequestResponse {
  return {
    id: 'req-1',
    patientId: 'p1',
    patientName: 'Patient FICTIF',
    patientMrn: 'TKG0001',
    patientDateOfBirth: '1990-04-12',
    patientAboGroup: 'O',
    patientRhFactor: 'POSITIVE',
    productType: 'PACKED_RED_CELLS',
    unitsRequested: 1,
    indication: 'Anémie',
    urgency: 'ROUTINE',
    status: 'CROSSMATCHED',
    screenCurrent: true,
    units: [unit()],
    crossmatches: [crossmatch()],
    ...overrides,
  } as TransfusionRequestResponse;
}

const refusal = (message: string) => throwError(() => ({ status: 400, error: { message } }));

describe('TransfusionComponent — r117 (invalidated crossmatch, volume, bedside check)', () => {
  let fixture: ComponentFixture<TransfusionComponent>;
  let component: TransfusionComponent;
  let tx: jasmine.SpyObj<TransfusionService>;
  let toast: jasmine.SpyObj<ToastService>;

  function setUp(roles: string[], shown: TransfusionRequestResponse): void {
    tx = jasmine.createSpyObj('TransfusionService', [
      'listRequests',
      'getRequest',
      'stockLevels',
      'listUnits',
      'listAssignableUnits',
      'issueUnit',
      'startAdministration',
      'completeAdministration',
      'listAdministrationsForPatient',
      'listVerifierCandidates',
      'getAntibodyStatus',
      'getCurrentBloodGroup',
    ]);
    tx.listRequests.and.returnValue(of([shown]));
    tx.getRequest.and.returnValue(of(shown));
    tx.stockLevels.and.returnValue(of([]));
    tx.listUnits.and.returnValue(of([]));
    tx.listAssignableUnits.and.returnValue(of([]));
    tx.listAdministrationsForPatient.and.returnValue(of([]));
    tx.listVerifierCandidates.and.returnValue(
      of([{ userId: 'user-2', displayName: 'Collègue FICTIF', confirmationMethod: 'PASSWORD' }]),
    );
    tx.startAdministration.and.returnValue(
      of({ id: 'adm-1' } as TransfusionAdministrationResponse),
    );
    toast = jasmine.createSpyObj('ToastService', ['success', 'error', 'warning', 'info']);

    TestBed.configureTestingModule({
      imports: [TransfusionComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: TransfusionService, useValue: tx },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: roleContextStub({ superAdmin: false, hospitalId: 'h1', roles }),
        },
      ],
    });
    fixture = TestBed.createComponent(TransfusionComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    component.openRequest(shown);
    fixture.detectChanges();
  }

  const q = (testid: string): HTMLElement | null =>
    (fixture.nativeElement as HTMLElement).querySelector(`[data-testid="${testid}"]`);
  const button = (testid: string) => q(testid) as HTMLButtonElement | null;

  const invalidated = () =>
    crossmatch({
      usable: false,
      invalidatedAt: '2026-12-24T17:00:00',
      invalidationReason: 'PATIENT_GROUP_CHANGED',
    });

  // ── D2 ─────────────────────────────────────────────────────────────────

  it('D2: a standing crossmatch reads « Compatible » and the lab can issue', () => {
    setUp(['ROLE_LAB_SCIENTIST'], request());

    expect(q('xm-invalidated-u1')).toBeNull();
    expect((fixture.nativeElement as HTMLElement).querySelector('.xm-ok')).not.toBeNull();
    expect(button('issue-unit')).not.toBeNull();
  });

  it('D2: an invalidated crossmatch is to be redone, never « Compatible », and issue is disabled', () => {
    setUp(['ROLE_LAB_SCIENTIST'], request({ crossmatches: [invalidated()] }));

    const badges = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('.status-badge'),
    );
    expect(
      badges.filter((badge) => badge.textContent?.includes('TRANSFUSION.CROSSMATCH_REDO')).length,
    ).toBe(2);
    expect(q('xm-invalidated-u1')?.textContent).toContain('TRANSFUSION.CROSSMATCH_REDO');
    expect((fixture.nativeElement as HTMLElement).querySelector('.xm-ok')).toBeNull();
    expect(button('issue-unit')).toBeNull();
    expect(q('xm-blocks-u1')?.textContent).toContain('TRANSFUSION.CROSSMATCH_REDO_BLOCKS');
    // The one thing left to do is offered, on that bag.
    button('redo-crossmatch')?.click();
    fixture.detectChanges();
    expect(component.showCrossmatchModal()).toBeTrue();
    expect(component.crossmatchForm.bloodUnitId).toBe('u1');
    expect(tx.issueUnit).not.toHaveBeenCalled();
  });

  it('D2: at the bedside, hang is disabled on an issued bag whose crossmatch was invalidated', () => {
    setUp(
      ['ROLE_NURSE'],
      request({
        status: 'ISSUED',
        units: [unit({ status: 'ISSUED' })],
        crossmatches: [invalidated()],
      }),
    );

    expect(button('hang-unit')).toBeNull();
    expect(q('xm-blocks-u1')).not.toBeNull();
    // Repeating the crossmatch is the laboratory's: the nurse is told, not offered it.
    expect(button('redo-crossmatch')).toBeNull();
  });

  it("D2: a bag an emergency release let out since the mark keeps « Poser l'unité »", () => {
    setUp(
      ['ROLE_NURSE'],
      request({
        status: 'ISSUED',
        units: [unit({ status: 'ISSUED' })],
        crossmatches: [{ ...invalidated(), releasedSinceInvalidation: true }],
      }),
    );

    // The server allows this start: the screen offers it, and still never prints « Compatible ».
    expect(button('hang-unit')).not.toBeNull();
    expect(q('xm-blocks-u1')).toBeNull();
    expect(q('xm-invalidated-u1')).not.toBeNull();
  });

  it('D2: a refusal stays in the panel after the toast, and the panel is read again', () => {
    setUp(['ROLE_LAB_SCIENTIST'], request());
    tx.issueUnit.and.returnValue(refusal('La poche UNIT-A1 ne peut pas être délivrée.'));
    // What the server now says about the request: the crossmatch no longer stands.
    tx.getRequest.and.returnValue(of(request({ crossmatches: [invalidated()] })));
    tx.getRequest.calls.reset();

    button('issue-unit')?.click();
    fixture.detectChanges();
    expect(tx.issueUnit).not.toHaveBeenCalled();
    expect(q('confirm-issue')).not.toBeNull();
    mouseClick(button('confirm-dialog-confirm')!);
    fixture.detectChanges();

    expect(toast.error).toHaveBeenCalledWith('La poche UNIT-A1 ne peut pas être délivrée.');
    expect(q('blood-bank-refusal')?.textContent).toContain(
      'La poche UNIT-A1 ne peut pas être délivrée.',
    );
    expect(q('blood-bank-refusal')?.getAttribute('role')).toBe('alert');
    expect(tx.getRequest).toHaveBeenCalledWith('req-1');
    expect(q('xm-invalidated-u1')).not.toBeNull();
    expect(button('issue-unit')).toBeNull();

    button('blood-bank-refusal-dismiss')?.click();
    fixture.detectChanges();
    expect(q('blood-bank-refusal')).toBeNull();
  });

  // ── D3 ─────────────────────────────────────────────────────────────────

  const running = (overrides: Partial<TransfusionAdministrationResponse> = {}) =>
    ({
      id: 'adm-1',
      requestId: 'req-1',
      bloodUnitId: 'u1',
      unitNumber: 'UNIT-A1',
      status: 'IN_PROGRESS',
      startedAt: '2026-12-24T16:00:00',
      completedAt: null,
      volumeTransfusedMl: null,
      unitVolumeMl: 280,
      reactions: [],
      ...overrides,
    }) as unknown as TransfusionAdministrationResponse;

  it('D3: 999 mL for a 280 mL unit is refused in the dialog and nothing is sent', () => {
    setUp(['ROLE_NURSE'], request({ status: 'ISSUED', units: [unit({ status: 'ISSUED' })] }));
    const administration = running();
    component.openComplete(administration);
    component.completeVolumeMl = 999;
    fixture.detectChanges();

    expect(component.completeMaxMl(administration)).toBe(280);
    expect(q('complete-volume-invalid')).not.toBeNull();
    expect((q('complete-volume') as HTMLInputElement).max).toBe('280');
    component.confirmComplete(administration);
    expect(tx.completeAdministration).not.toHaveBeenCalled();

    component.completeVolumeMl = 0;
    component.confirmComplete(administration);
    expect(tx.completeAdministration).not.toHaveBeenCalled();
  });

  it('D3: a volume within the unit is sent; a unit with no volume on record keeps the general ceiling', () => {
    setUp(['ROLE_NURSE'], request({ status: 'ISSUED', units: [unit({ status: 'ISSUED' })] }));
    tx.completeAdministration.and.returnValue(of(running({ status: 'COMPLETED' })));
    const administration = running();
    component.openComplete(administration);
    component.completeVolumeMl = 280;
    fixture.detectChanges();
    expect(q('complete-volume-invalid')).toBeNull();

    component.confirmComplete(administration);
    expect(tx.completeAdministration).toHaveBeenCalledWith('adm-1', 280);
    expect(component.completeMaxMl(running({ unitVolumeMl: null }))).toBe(1000);
  });

  // ── D4 ─────────────────────────────────────────────────────────────────

  function openHang(): void {
    setUp(['ROLE_NURSE'], request({ status: 'ISSUED', units: [unit({ status: 'ISSUED' })] }));
    button('hang-unit')?.click();
    fixture.detectChanges();
  }

  it('D4: the bedside dialog shows the patient and the unit side by side', () => {
    openHang();

    const patient = q('hang-patient')?.textContent ?? '';
    expect(patient).toContain('Patient FICTIF');
    expect(patient).toContain('TKG0001');
    expect(patient).toContain('1990');
    expect(patient).toContain('O+');
    const bag = q('hang-unit-identity')?.textContent ?? '';
    expect(bag).toContain('UNIT-A1');
    expect(bag).toContain('A+');
    expect(bag).toContain('2027');
    expect(q('hang-identity')?.contains(q('hang-patient'))).toBeTrue();
    expect(q('hang-identity')?.contains(q('hang-unit-identity'))).toBeTrue();
  });

  it('D4: no identity check is prefilled, and nothing is sent until one is chosen and stated', () => {
    openHang();

    expect(component.hangForm.verificationMethod).toBe('');
    expect((q('hang-method') as HTMLSelectElement).value).toBe('');
    expect(component.hangForm.identityConfirmed).toBeFalse();

    component.hangForm.verifiedByUserId = 'user-2';
    component.hangForm.verifierSecret = 'secret';
    expect(component.hangIncomplete()).toBeTrue();
    component.submitHang();
    expect(tx.startAdministration).not.toHaveBeenCalled();

    component.hangForm.verificationMethod = 'WRISTBAND_READ';
    expect(component.hangIncomplete()).toBeTrue();
    component.hangForm.identityConfirmed = true;
    expect(component.hangIncomplete()).toBeFalse();
    component.submitHang();
    expect(tx.startAdministration).toHaveBeenCalledWith(
      jasmine.objectContaining({ verificationMethod: 'WRISTBAND_READ', identityConfirmed: true }),
    );
  });

  function readyToHang(): void {
    component.hangForm.verifiedByUserId = 'user-2';
    component.hangForm.verifierSecret = 'secret';
    component.hangForm.verificationMethod = 'WRISTBAND_SCAN';
    component.hangForm.identityConfirmed = true;
  }

  it('D4: the vital signs are asked; with none the dialog warns and the start is still allowed', () => {
    openHang();
    readyToHang();
    fixture.detectChanges();

    expect(q('hang-vitals')).not.toBeNull();
    expect(q('hang-vitals-missing')).not.toBeNull();
    expect(component.hangIncomplete()).toBeFalse();

    component.hangForm.temperature = 37.25;
    expect(component.hangVitalsInvalid()).withContext('precision must be preserved').toBeTrue();
    expect(component.hangIncomplete()).toBeTrue();
    component.hangForm.temperature = 37.2;
    component.hangForm.heartRate = 88;
    component.hangForm.systolic = 118;
    component.hangForm.diastolic = 74;
    fixture.detectChanges();
    expect(q('hang-vitals-missing')).toBeNull();
    component.submitHang();
    expect(tx.startAdministration).toHaveBeenCalledWith(
      jasmine.objectContaining({
        baselineTemperatureCelsius: 37.2,
        baselineHeartRateBpm: 88,
        baselineSystolicBpMmHg: 118,
        baselineDiastolicBpMmHg: 74,
      }),
    );
  });

  it('D4: a vital sign no patient can have, or a swapped pressure, is refused before sending', () => {
    openHang();
    readyToHang();
    component.hangForm.heartRate = 400;
    fixture.detectChanges();
    expect(component.hangVitalsOutOfBounds()).toEqual(['heartRate']);
    expect(q('hang-vitals-invalid')).not.toBeNull();
    component.submitHang();
    expect(tx.startAdministration).not.toHaveBeenCalled();

    component.hangForm.heartRate = 80;
    component.hangForm.systolic = 60;
    component.hangForm.diastolic = 150;
    expect(component.hangPressureSwapped()).toBeTrue();
    component.submitHang();
    expect(tx.startAdministration).not.toHaveBeenCalled();
  });

  it('D4: a refusal of the hang stays in the dialog', () => {
    openHang();
    readyToHang();
    tx.startAdministration.and.returnValue(refusal('La poche UNIT-A1 ne peut pas être posée.'));

    component.submitHang();
    fixture.detectChanges();

    expect(component.showHangModal()).toBeTrue();
    const shown = (fixture.nativeElement as HTMLElement).querySelectorAll(
      '[data-testid="blood-bank-refusal"]',
    );
    expect(shown.length).toBe(2);
    expect(shown[1].textContent).toContain('La poche UNIT-A1 ne peut pas être posée.');
  });

  it('D4: a transfusion started with no vital sign says so on its card', () => {
    setUp(['ROLE_NURSE'], request({ status: 'ISSUED', units: [unit({ status: 'ISSUED' })] }));
    component.administrations.set([running({ baselineVitalsMissing: true })]);
    component.administrationsState.set('loaded');
    fixture.detectChanges();

    expect(q('baseline-missing-adm-1')).not.toBeNull();
  });
});
