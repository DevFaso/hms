import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { of, throwError } from 'rxjs';

import { PatientChartComponent } from './patient-chart.component';
import { PatientAllergy, PatientProblem, PatientService } from '../../services/patient.service';
import { HospitalRegistration, RegistrationService } from '../../services/registration.service';
import { ToastService } from '../../core/toast.service';
import { RoleContextService } from '../../core/role-context.service';
import { roleContextStub } from '../../testing/role-context.stub';
import { AuthService } from '../../auth/auth.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * QA D527: DOCTOR_B (acting at hospital B) opened a hospital-A patient's chart
 * and was offered Add / Edit / Deactivate on the allergies; POST, PUT and
 * DELETE /patients/{id}/allergies refuse him because the patient is not
 * registered at B and the rows belong to A.
 */
describe('PatientChartComponent — allergy actions (QA D527)', () => {
  const HOSPITAL_A = 'hosp-a';
  const HOSPITAL_B = 'hosp-b';

  function allergy(hospitalId: string): PatientAllergy {
    return {
      id: 'al-' + hospitalId,
      allergenDisplay: 'Pénicilline',
      severity: 'SEVERE',
      active: true,
      hospitalId,
      hospitalName: hospitalId,
    } as unknown as PatientAllergy;
  }

  function setup(opts: {
    role: string;
    hospitalId: string;
    registrations: Partial<HospitalRegistration>[];
    allergies: PatientAllergy[];
    problems?: PatientProblem[];
  }) {
    const patientService = jasmine.createSpyObj<PatientService>('PatientService', [
      'listAllergies',
      'listDiagnoses',
      'listChartUpdates',
      'getDoctorTimeline',
    ]);
    patientService.listAllergies.and.returnValue(of({ items: opts.allergies, withheld: false }));
    patientService.listDiagnoses.and.returnValue(
      of({ items: opts.problems ?? [], withheld: false }),
    );
    patientService.listChartUpdates.and.returnValue(
      of({ items: { content: [], totalElements: 0 }, withheld: false }),
    );
    const roleContext = roleContextStub({
      superAdmin: false,
      hospitalId: opts.hospitalId,
      roles: [opts.role],
    });
    const registrationService = jasmine.createSpyObj<RegistrationService>('RegistrationService', [
      'list',
    ]);
    registrationService.list.and.returnValue(of(opts.registrations as HospitalRegistration[]));

    TestBed.configureTestingModule({
      imports: [PatientChartComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PatientService, useValue: patientService },
        { provide: RegistrationService, useValue: registrationService },
        {
          provide: RoleContextService,
          useValue: roleContext,
        },
        {
          provide: AuthService,
          useValue: {
            isAuthenticated: () => true,
            getRoles: () => [opts.role],
            getHospitalId: () => opts.hospitalId,
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    const fixture = TestBed.createComponent(PatientChartComponent);
    fixture.componentInstance.patientId = 'patient-a1';
    fixture.detectChanges();
    return { fixture, registrationService, roleContext };
  }

  function buttons(el: HTMLElement): string[] {
    return Array.from(el.querySelectorAll('button'))
      .map((b) => b.textContent?.trim() ?? '')
      .filter(Boolean);
  }

  it('DOCTOR_B on a hospital-A patient is offered no Add, Edit or Deactivate', () => {
    const { fixture } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_B,
      registrations: [],
      allergies: [allergy(HOSPITAL_A)],
    });
    const el = fixture.nativeElement as HTMLElement;

    expect(fixture.componentInstance.canAddAllergy()).toBeFalse();
    expect(buttons(el).some((t) => t.includes('CHART.ADD_ALLERGY'))).toBeFalse();
    expect(el.querySelector('.foreign-row .action-link')).toBeNull();
  });

  it('a doctor at the registering hospital keeps Add, Edit and Deactivate', () => {
    const { fixture } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [{ id: 'r1', hospitalId: HOSPITAL_A, active: true }],
      allergies: [allergy(HOSPITAL_A)],
    });
    const el = fixture.nativeElement as HTMLElement;

    expect(fixture.componentInstance.canAddAllergy()).toBeTrue();
    expect(buttons(el).some((t) => t.includes('CHART.ADD_ALLERGY'))).toBeTrue();
    expect(el.querySelectorAll('tbody .action-link').length).toBe(2);
  });

  it('QA D1242: an inactive allergy shows when and why it was deactivated', () => {
    const inactive = {
      ...allergy(HOSPITAL_A),
      active: false,
      deactivationReason: 'Saisie en double',
      deactivatedAt: '2026-11-02T04:03:00',
    } as PatientAllergy;
    const { fixture } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [{ id: 'r1', hospitalId: HOSPITAL_A, active: true }],
      allergies: [inactive, allergy(HOSPITAL_B)],
    });
    const el = fixture.nativeElement as HTMLElement;
    const note = el.querySelector(`[data-testid="allergy-deactivation-${inactive.id}"]`);
    expect(note?.textContent).toContain('CHART.DEACTIVATION_REASON');
    expect(note?.textContent).toContain('Saisie en double');
    // QA D1288: the time and the reason are not glued ("04:03Motif").
    expect(note?.textContent?.replaceAll(/\s+/g, ' ')).toContain(' · CHART.DEACTIVATION_REASON');
    expect(el.querySelector('[data-testid="allergy-deactivation-al-hosp-b"]')).toBeNull();
  });

  it('QA r117 RT-N: an entered-in-error allergy reads as history, not as Active', () => {
    const voided = {
      ...allergy(HOSPITAL_A),
      active: true,
      countsAsCurrent: false,
      verificationStatus: 'ENTERED_IN_ERROR',
    } as PatientAllergy;
    const { fixture } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [{ id: 'r1', hospitalId: HOSPITAL_A, active: true }],
      allergies: [voided, allergy(HOSPITAL_B)],
    });
    const el = fixture.nativeElement as HTMLElement;
    const mark = el.querySelector(`[data-testid="allergy-not-current-${voided.id}"]`);
    expect(mark?.textContent).toContain('CHART.VERIF_ENTERED_IN_ERROR');
    const row = mark?.closest('tr');
    expect(row?.classList.contains('inactive-row')).toBeTrue();
    expect(row?.textContent).not.toContain('COMMON.ACTIVE');
    // A current allergy keeps its Active status and no mark.
    expect(el.querySelector('[data-testid="allergy-not-current-al-hosp-b"]')).toBeNull();
  });

  it('QA r117 RT-N: marking a current allergy entered in error asks for the reason and sends it', () => {
    const current = { ...allergy(HOSPITAL_A), countsAsCurrent: true } as PatientAllergy;
    const { fixture } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [{ id: 'r1', hospitalId: HOSPITAL_A, active: true }],
      allergies: [current],
    });
    const service = TestBed.inject(PatientService) as jasmine.SpyObj<PatientService>;
    service.updateAllergy = jasmine.createSpy('updateAllergy').and.returnValue(of(current));
    const component = fixture.componentInstance;
    const el = fixture.nativeElement as HTMLElement;
    const reasonField = () => el.querySelector('[data-testid="allergy-status-reason-field"]');

    component.openEditAllergy(current);
    fixture.detectChanges();
    expect(reasonField()).withContext('another status needs no reason').toBeNull();

    component.allergyForm.verificationStatus = 'ENTERED_IN_ERROR';
    fixture.detectChanges();
    expect(reasonField()?.textContent).toContain('CHART.ALLERGY_NOT_CURRENT_HINT');

    component.submitAllergy();
    expect(service.updateAllergy).withContext('refused without a reason').not.toHaveBeenCalled();

    component.allergyStatusReason = '  Confusion de dossier ';
    component.submitAllergy();
    expect(service.updateAllergy).toHaveBeenCalledTimes(1);
    const sent = service.updateAllergy.calls.mostRecent().args[2];
    expect(sent.verificationStatus).toBe('ENTERED_IN_ERROR');
    expect(sent.reason).toBe('Confusion de dossier');
  });

  it('QA r117 RT-N: an allergy that already counts for nothing is edited without a reason', () => {
    const legacy = {
      ...allergy(HOSPITAL_A),
      countsAsCurrent: false,
      verificationStatus: 'ENTERED_IN_ERROR',
    } as PatientAllergy;
    const { fixture } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [{ id: 'r1', hospitalId: HOSPITAL_A, active: true }],
      allergies: [legacy],
    });
    const component = fixture.componentInstance;
    component.openEditAllergy(legacy);
    component.allergyForm.verificationStatus = 'REFUTED';
    expect(component.allergyNeedsStatusReason()).toBeFalse();
    component.openAddAllergy();
    component.allergyForm.verificationStatus = 'REFUTED';
    expect(component.allergyNeedsStatusReason()).withContext('a new entry').toBeFalse();
  });

  it('review of #1833: an inactive allergy comes back only through the Reactivate box', async () => {
    const inactive = {
      ...allergy(HOSPITAL_A),
      active: false,
      countsAsCurrent: false,
      verificationStatus: 'ENTERED_IN_ERROR',
      deactivationReason: 'Confusion de dossier',
    } as PatientAllergy;
    const { fixture } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [{ id: 'r1', hospitalId: HOSPITAL_A, active: true }],
      allergies: [inactive],
    });
    const service = TestBed.inject(PatientService) as jasmine.SpyObj<PatientService>;
    service.updateAllergy = jasmine.createSpy('updateAllergy').and.returnValue(of(inactive));
    const success = (TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>).success;
    const el = fixture.nativeElement as HTMLElement;
    const sent = () => service.updateAllergy.calls.mostRecent().args[2];

    // The row says it alerts for nothing.
    expect(
      el.querySelector(`[data-testid="allergy-no-alert-${inactive.id}"]`)?.textContent,
    ).toContain('CHART.ALLERGY_NO_ALERT');

    // « Modifier » opens the dialog with the note and the box, unticked.
    (el.querySelector('tbody .action-link') as HTMLButtonElement).click();
    fixture.detectChanges();
    // ngModel writes the stored values into the inputs asynchronously.
    await fixture.whenStable();
    fixture.detectChanges();
    const field = el.querySelector('[data-testid="allergy-reactivate-field"]');
    expect(field?.textContent).toContain('CHART.ALLERGY_INACTIVE_NOTE');
    const box = el.querySelector('#allergy-reactivate') as HTMLInputElement;
    expect(box.checked).toBeFalse();

    // Reactivating under « entered in error » is refused before any call.
    box.click();
    fixture.detectChanges();
    const save = el.querySelector('.modal-actions .btn-primary') as HTMLButtonElement;
    const error = (TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>).error;
    save.click();
    expect(service.updateAllergy).not.toHaveBeenCalled();
    expect(error).toHaveBeenCalledWith('CHART.ALLERGY_REACTIVATE_NEEDS_STATUS');

    // « Confirmée » with the box ticked sends active: true, and says reactivated.
    const select = el.querySelector('#allergy-verification') as HTMLSelectElement;
    select.value = 'CONFIRMED';
    select.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(fixture.componentInstance.allergyForm.verificationStatus).toBe('CONFIRMED');
    save.click();
    expect(service.updateAllergy).toHaveBeenCalledTimes(1);
    expect(sent().active).toBeTrue();
    expect(sent().reactivate).toBeTrue();
    expect(sent().verificationStatus).toBe('CONFIRMED');
    expect(sent().reason).toBeUndefined();
    expect(success).toHaveBeenCalledWith('CHART.ALLERGY_REACTIVATED');
  });

  it('review of #1833: without the box, an edit of an inactive allergy leaves it inactive and says so', () => {
    const inactive = {
      ...allergy(HOSPITAL_A),
      active: false,
      countsAsCurrent: false,
    } as PatientAllergy;
    const { fixture } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [{ id: 'r1', hospitalId: HOSPITAL_A, active: true }],
      allergies: [inactive, allergy(HOSPITAL_B)],
    });
    const service = TestBed.inject(PatientService) as jasmine.SpyObj<PatientService>;
    service.updateAllergy = jasmine.createSpy('updateAllergy').and.returnValue(of(inactive));
    const component = fixture.componentInstance;
    const el = fixture.nativeElement as HTMLElement;

    component.openEditAllergy(inactive);
    component.allergyForm.verificationStatus = 'CONFIRMED';
    component.submitAllergy();
    expect(service.updateAllergy.calls.mostRecent().args[2].active).toBeFalse();

    // An active allergy has neither the box nor the note on its row.
    component.openEditAllergy(allergy(HOSPITAL_A));
    fixture.detectChanges();
    expect(el.querySelector('[data-testid="allergy-reactivate-field"]')).toBeNull();
    expect(el.querySelector('[data-testid="allergy-no-alert-al-hosp-b"]')).toBeNull();
  });

  it('review of #1833: an edit refused because the allergy was deactivated meanwhile closes the dialog and reloads', async () => {
    const shown = { ...allergy(HOSPITAL_A), countsAsCurrent: true } as PatientAllergy;
    const { fixture } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [{ id: 'r1', hospitalId: HOSPITAL_A, active: true }],
      allergies: [shown],
    });
    const service = TestBed.inject(PatientService) as jasmine.SpyObj<PatientService>;
    service.updateAllergy = jasmine.createSpy('updateAllergy').and.returnValue(
      throwError(() => ({
        status: 400,
        error: { message: 'Désactivée entre-temps', field: 'active' },
      })),
    );
    const error = (TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>).error;
    const el = fixture.nativeElement as HTMLElement;

    (el.querySelector('tbody .action-link') as HTMLButtonElement).click();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    // Meanwhile another clinician deactivated the row; the next read shows it.
    service.listAllergies.and.returnValue(
      of({ items: [{ ...shown, active: false, countsAsCurrent: false }], withheld: false }),
    );
    service.listAllergies.calls.reset();
    (el.querySelector('.modal-actions .btn-primary') as HTMLButtonElement).click();
    fixture.detectChanges();

    const sent = service.updateAllergy.calls.mostRecent().args[2];
    expect(sent.active).toBeTrue();
    expect(sent.reactivate)
      .withContext('no stated reactivation from an unticked dialog')
      .toBeUndefined();
    expect(error).toHaveBeenCalledWith('Désactivée entre-temps');
    expect(fixture.componentInstance.showAllergyModal()).toBeFalse();
    expect(service.listAllergies).toHaveBeenCalledTimes(1);
    expect(el.querySelector(`[data-testid="allergy-no-alert-${shown.id}"]`)).not.toBeNull();
  });

  it('a pharmacist (who cannot read registrations) keeps the role gate alone', () => {
    const { fixture, registrationService } = setup({
      role: 'ROLE_PHARMACIST',
      hospitalId: HOSPITAL_A,
      registrations: [],
      allergies: [allergy(HOSPITAL_A)],
    });

    expect(registrationService.list).not.toHaveBeenCalled();
    expect(fixture.componentInstance.canAddAllergy()).toBeTrue();
  });

  // QA D1224 (round 24): the API now admits the midwife on the three allergy
  // writes (as in real hospitals), so the chart offers them to her.
  it('a midwife records, edits and deactivates an allergy (QA D1224)', () => {
    const { fixture } = setup({
      role: 'ROLE_MIDWIFE',
      hospitalId: HOSPITAL_A,
      registrations: [{ id: 'r1', hospitalId: HOSPITAL_A, active: true }],
      allergies: [allergy(HOSPITAL_A)],
    });

    expect(fixture.componentInstance.canAddAllergy()).toBeTrue();
    expect(
      (fixture.nativeElement as HTMLElement).querySelectorAll('tbody .action-link').length,
    ).toBe(2);
  });
  it('asks about the acting hospital only, not the first page of every registration', () => {
    const { registrationService } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [{ id: 'r1', hospitalId: HOSPITAL_A, active: true }],
      allergies: [],
    });

    expect(registrationService.list).toHaveBeenCalledOnceWith({
      patientId: 'patient-a1',
      hospitalId: HOSPITAL_A,
      active: true,
    });
  });

  it('re-asks on an access refresh, so Add follows the new answer', () => {
    const { fixture, registrationService } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [],
      allergies: [],
    });
    expect(fixture.componentInstance.canAddAllergy()).toBeFalse();

    registrationService.list.and.returnValue(
      of([{ id: 'r1', hospitalId: HOSPITAL_A, active: true } as HospitalRegistration]),
    );
    // The host binds the token from the start; its first value is not a refresh.
    fixture.componentRef.setInput('refreshToken', 1);
    fixture.detectChanges();
    expect(registrationService.list).toHaveBeenCalledTimes(1);
    fixture.componentRef.setInput('refreshToken', 2);
    fixture.detectChanges();

    expect(registrationService.list).toHaveBeenCalledTimes(2);
    expect(fixture.componentInstance.canAddAllergy()).toBeTrue();
  });

  it('re-asks when the acting hospital changes, so Add is not carried over', () => {
    const { fixture, registrationService, roleContext } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [{ id: 'r1', hospitalId: HOSPITAL_A, active: true }],
      allergies: [],
    });
    expect(fixture.componentInstance.canAddAllergy()).toBeTrue();

    registrationService.list.and.returnValue(of([]));
    roleContext.set({ hospitalId: HOSPITAL_B });
    fixture.detectChanges();

    expect(registrationService.list).toHaveBeenCalledWith({
      patientId: 'patient-a1',
      hospitalId: HOSPITAL_B,
      active: true,
    });
    expect(fixture.componentInstance.canAddAllergy()).toBeFalse();
  });
  // QA D1224 (round 24): who removes a chart entry is the endpoint's own rule.
  it('a nurse or a midwife removes a diagnosis but does not record or recode one (QA D1224)', () => {
    for (const role of ['ROLE_NURSE', 'ROLE_MIDWIFE']) {
      TestBed.resetTestingModule();
      const { fixture } = setup({ role, hospitalId: HOSPITAL_A, registrations: [], allergies: [] });
      expect(fixture.componentInstance.canRemoveProblems()).withContext(role).toBeTrue();
      expect(fixture.componentInstance.canEditProblems()).withContext(role).toBeFalse();
      expect(fixture.componentInstance.showProblemActions()).withContext(role).toBeTrue();
    }
  });

  it('a doctor both edits and removes a diagnosis; a receptionist neither (QA D1224)', () => {
    const { fixture } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_A,
      registrations: [],
      allergies: [],
    });
    expect(fixture.componentInstance.canEditProblems()).toBeTrue();
    expect(fixture.componentInstance.canRemoveProblems()).toBeTrue();
    TestBed.resetTestingModule();
    const desk = setup({
      role: 'ROLE_RECEPTIONIST',
      hospitalId: HOSPITAL_A,
      registrations: [],
      allergies: [],
    });
    expect(desk.fixture.componentInstance.showProblemActions()).toBeFalse();
  });

  it('QA R117-J-01: a diagnosis of another hospital offers no edit, sensitivity or delete', () => {
    const diagnosis = (hospitalId: string): PatientProblem =>
      ({
        id: 'pb-' + hospitalId,
        problemDisplay: 'Pneumopathie',
        hospitalId,
        hospitalName: hospitalId,
      }) as unknown as PatientProblem;
    const { fixture } = setup({
      role: 'ROLE_DOCTOR',
      hospitalId: HOSPITAL_B,
      registrations: [{ hospitalId: HOSPITAL_B, active: true }],
      allergies: [],
      problems: [diagnosis(HOSPITAL_A), diagnosis(HOSPITAL_B)],
    });
    fixture.componentInstance.setSection('problems');
    fixture.detectChanges();
    const rows = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr'),
    ) as HTMLElement[];

    expect(rows.length).toBe(2);
    expect(rows[0].querySelector('.action-link')).toBeNull();
    expect(rows[1].querySelector('[data-testid="problem-edit"]')).not.toBeNull();
  });
});
