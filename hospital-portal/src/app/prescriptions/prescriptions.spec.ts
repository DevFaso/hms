import { formatDate } from '@angular/common';
import enLabels from '../../assets/i18n/en.json';
import { emptyPartnerSmsConsent } from '../shared/partner-sms-consent/partner-sms-consent';
import { BlockedPdfService } from '../shared/blocked-pdf/blocked-pdf.service';
import { EncounterResponse, EncounterService } from '../services/encounter.service';
import { AuthService, LoginUserProfile } from '../auth/auth.service';
import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { HttpErrorResponse, provideHttpClient, withXhr } from '@angular/common/http';
import { MfaService } from '../auth/mfa.service';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { signal } from '@angular/core';
import { BehaviorSubject, Observable, of, Subject, throwError } from 'rxjs';
import { map } from 'rxjs/operators';
import { typeNotANumber, typeNumber } from '../shared/forms/number-entry.testing';

import {
  ATTENTION_REASONS,
  PRESCRIPTION_TABS,
  PrescriptionsComponent,
  TAB_BY_STATUS,
} from './prescriptions';
import {
  EXPECTED_PICKER_SUBLINES,
  renderPickerSublines,
} from '../testing/patient-subline.fixtures';
import {
  PrescriptionService,
  CommunityPharmacyService,
  PrescriptionResponse,
  PrescriptionSmsDispatchResult,
  PRESCRIPTION_STATUSES,
} from '../services/prescription.service';
import {
  ApiResponse,
  DispenseResponse,
  Page,
  PharmacyService,
  RoutingDecisionResponse,
} from '../services/pharmacy.service';
import { StaffResponse, StaffService } from '../services/staff.service';
import {
  PatientSafetySummary,
  PatientStoryboard,
  StoryboardService,
} from '../services/storyboard.service';
import { PatientResponse, PatientService } from '../services/patient.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { isSubmitBlocked } from '../shared/forms/submit-guard.testing';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * Regression guard for the "Send prescription by SMS" dialog.
 *
 * The dispatch modal shipped as a SIBLING of its own `.modal-backdrop`
 * instead of a child. Because the backdrop is `position: fixed; z-index: 1000`
 * with `backdrop-filter: blur(4px)` and `.modal` carries no position or
 * z-index, the backdrop painted on top of the dialog — blurring it along with
 * the page, dropping it out of the backdrop's flex centring, and swallowing
 * every click (the backdrop's own handler closes the modal).
 */
/**
 * QA D1412: `/prescriptions` reads one page with the server's total; these tests
 * state the tenant's rows through the `list` spy, and this answers each page and
 * count from them, filtered by status as the server does.
 */
function matchesSearch(row: PrescriptionResponse, search: string | undefined): boolean {
  const term = search?.trim().toLowerCase();
  return !term || (row.medicationName ?? '').toLowerCase().includes(term);
}

function pageFromList(spy: jasmine.SpyObj<PrescriptionService>): void {
  spy.page.and.callFake((filters, page, size) =>
    spy.list().pipe(
      map((rows) => {
        const statuses = filters.statuses ?? [];
        const kept = (
          statuses.length ? rows.filter((r) => statuses.includes(r.status as string)) : rows
        ).filter((r) => matchesSearch(r, filters.search));
        return {
          content: kept.slice(page * size, (page + 1) * size),
          totalElements: kept.length,
          totalPages: Math.ceil(kept.length / size),
          number: page,
          size,
          last: (page + 1) * size >= kept.length,
        };
      }),
    ),
  );
}

describe('PrescriptionsComponent — SMS dispatch modal', () => {
  let fixture: ComponentFixture<PrescriptionsComponent>;
  let component: PrescriptionsComponent;
  let prescriptionService: jasmine.SpyObj<PrescriptionService>;

  beforeEach(async () => {
    prescriptionService = jasmine.createSpyObj<PrescriptionService>('PrescriptionService', [
      'list',
      'page',
      'smsEligible',
      'markSmsSensitive',
      'dispatchSms',
    ]);
    pageFromList(prescriptionService);
    prescriptionService.list.and.returnValue(of([]));

    const staffService = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staffService.list.and.returnValue(of([]));

    const patientService = jasmine.createSpyObj<PatientService>('PatientService', ['list']);
    patientService.list.and.returnValue(of([]));

    const communityPharmacyService = jasmine.createSpyObj<CommunityPharmacyService>(
      'CommunityPharmacyService',
      ['list'],
    );
    communityPharmacyService.list.and.returnValue(of([]));

    const scopeUrl = jasmine.createSpyObj<HospitalScopeUrlService>('HospitalScopeUrlService', [
      'applyUrlScopeSync',
    ]);

    await TestBed.configureTestingModule({
      imports: [PrescriptionsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        // The scope chip pulls in HospitalService, which needs HttpClient.
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PrescriptionService, useValue: prescriptionService },
        { provide: StaffService, useValue: staffService },
        { provide: PatientService, useValue: patientService },
        { provide: CommunityPharmacyService, useValue: communityPharmacyService },
        { provide: HospitalScopeUrlService, useValue: scopeUrl },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: signal(false),
            globalView: signal(false),
            activeHospitalId: 'h-1',
            effectiveHospitalIdForRequest: signal('h-1'),
            hasAnyActiveRole: () => true,
            // The real service exposes these too, and the clarification
            // control reads them for doctor equivalence. A stub carrying only
            // hasAnyActiveRole threw once the control started expanding roles.
            activeRoles: ['ROLE_DOCTOR'],
            activeRole: 'ROLE_DOCTOR',
          },
        },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { queryParamMap: convertToParamMap({}) },
            queryParamMap: of(convertToParamMap({})),
          },
        },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(PrescriptionsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  function openDispatch(): void {
    component.showDispatchModal.set(true);
    fixture.detectChanges();
  }

  // QA D912 (#967 review): the reopened chip passed an empty email although
  // the row carries the patient's.

  it('QA r117: a list that could not be read says so with « Réessayer », never « no prescription » nor a count of 0', () => {
    prescriptionService.list.and.returnValue(throwError(() => ({ status: 504 })));
    const failing = TestBed.createComponent(PrescriptionsComponent);
    failing.detectChanges();
    const el = failing.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(shown('rx-list-load-failed')).not.toBeNull();
    expect(shown('rx-list-empty')).toBeNull();
    expect(shown('rx-list-loading')).toBeNull();
    // A count that was never read is a dash.
    expect(shown('rx-draft-count')?.textContent?.trim()).toBe('—');

    prescriptionService.list.and.returnValue(
      of([{ id: 'rx-1', status: 'DRAFT', medicationName: 'Amoxicilline' } as PrescriptionResponse]),
    );
    shown('rx-list-load-failed')!.querySelector('button')!.click();
    failing.detectChanges();
    expect(shown('rx-list-load-failed')).toBeNull();
    expect(failing.componentInstance.filtered().map((r) => r.id)).toEqual(['rx-1']);
    expect(shown('rx-draft-count')?.textContent?.trim()).toBe('1');

    // A refresh that fails keeps the rows on screen, marked, and the empty state stays away.
    prescriptionService.list.and.returnValue(throwError(() => ({ status: 504 })));
    failing.componentInstance.load();
    failing.detectChanges();
    expect(shown('rx-list-load-failed')).not.toBeNull();
    expect(failing.componentInstance.filtered().length).toBe(1);
    expect(shown('rx-list-empty')).toBeNull();
    expect(shown('rx-draft-count')?.textContent?.trim()).toBe('1');

    // A read that answers with nothing is the empty state.
    prescriptionService.list.and.returnValue(of([]));
    failing.componentInstance.setTab('closed');
    failing.detectChanges();
    expect(shown('rx-list-load-failed')).toBeNull();
    expect(shown('rx-list-empty')).not.toBeNull();
  });

  it('r94: exposes the dispensed total and original creation timestamp in the list', () => {
    spyOn(component, 'countInTab').and.callFake((tab) => (tab === 'dispensed' ? 43 : 0));
    component.loading.set(false);
    component.filtered.set([
      {
        id: 'date-r94',
        createdAt: '2026-11-02T10:15:00',
        status: 'DISPENSED',
      } as PrescriptionResponse,
    ]);
    fixture.detectChanges();
    expect(
      fixture.nativeElement
        .querySelector('[data-testid="rx-dispensed-summary"] .card-value')
        .textContent.trim(),
    ).toBe('43');
    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-created-date"]').textContent,
    ).toContain('2026');
    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-created-date"]').textContent,
    ).toContain(formatDate(new Date('2026-11-02T10:15:00Z'), 'shortTime', 'en-US', '+0000'));
  });

  it('falls back to the row phone on a reopened prescription chip (QA D912)', () => {
    // The re-test: Fatimata Zongo has a phone and no email.
    component.openEdit({
      id: 'rx-10',
      patientId: 'p-fatimata',
      patientFullName: 'Fatimata Zongo',
      patientEmail: '',
      patientPhone: '70001003',
      status: 'DRAFT',
    } as PrescriptionResponse);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('.picker-chip .chip-sub')?.textContent?.trim()).toBe('70001003');
  });

  it('falls back to the row email on a reopened prescription chip (QA D912)', () => {
    component.openEdit({
      id: 'rx-9',
      patientId: 'p-awa',
      patientFullName: 'Awa Kaboré',
      patientEmail: 'awa.kabore@example.test',
      status: 'DRAFT',
    } as PrescriptionResponse);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('.picker-chip .chip-sub')?.textContent?.trim()).toBe(
      'awa.kabore@example.test',
    );
  });

  // QA D903/D912: the chip showed the email, or an empty line for a
  // phone-only patient, instead of this hospital's MRN.
  it('names the patient by MRN in the chip and the options (QA D912)', () => {
    component.openCreate();
    fixture.detectChanges();
    expect(renderPickerSublines(fixture, component)).toEqual(EXPECTED_PICKER_SUBLINES);
  });

  it('never offers a completed or cancelled encounter for a new order (QA D739)', () => {
    const encounters = TestBed.inject(EncounterService);
    spyOn(encounters, 'list').and.returnValue(
      of([
        { id: 'e-open', status: 'IN_PROGRESS', encounterDate: '2026-10-20T10:00:00' },
        { id: 'e-done', status: 'COMPLETED', encounterDate: '2026-10-21T10:00:00' },
        { id: 'e-ed', status: 'CANCELLED', encounterDate: '2026-10-22T10:00:00' },
      ] as EncounterResponse[]),
    );
    component.selectPatient({ id: 'p-1', firstName: 'A', lastName: 'B' } as PatientResponse);

    expect(component.patientEncounters().map((e) => e.id)).toEqual(['e-open']);
    expect(component.form.encounterId).toBe('e-open');
  });

  it('does not choose between multiple open encounters', () => {
    const encounters = TestBed.inject(EncounterService);
    spyOn(encounters, 'list').and.returnValue(
      of([
        { id: 'e-1', status: 'IN_PROGRESS' },
        { id: 'e-2', status: 'IN_PROGRESS' },
      ] as EncounterResponse[]),
    );
    component.openCreate();
    component.selectPatient({ id: 'p-1', firstName: 'A', lastName: 'B' } as PatientResponse);
    expect(component.form.encounterId).toBeUndefined();
  });

  it('does not keep the previous patient’s encounter when a different patient is chosen', () => {
    const encounters = TestBed.inject(EncounterService);
    spyOn(encounters, 'list').and.returnValue(of([]));
    component.openCreate();
    component.form.patientId = 'p-old';
    component.form.encounterId = 'e-old';
    component.selectPatient({ id: 'p-new', firstName: 'A', lastName: 'B' } as PatientResponse);
    expect(component.form.encounterId).toBeUndefined();
  });

  it('ignores an older encounter response for the same patient', () => {
    const first = new Subject<EncounterResponse[]>();
    const second = new Subject<EncounterResponse[]>();
    spyOn(TestBed.inject(EncounterService), 'list').and.returnValues(first, second);
    const patient = { id: 'p-1', firstName: 'A', lastName: 'B' } as PatientResponse;
    component.openCreate();
    component.selectPatient(patient);
    component.selectPatient(patient);
    second.next([{ id: 'current', status: 'IN_PROGRESS' }] as EncounterResponse[]);
    first.next([{ id: 'old', status: 'IN_PROGRESS' }] as EncounterResponse[]);
    expect(component.form.encounterId).toBe('current');
    expect(component.patientEncounters().map((e) => e.id)).toEqual(['current']);
  });

  it('ignores encounters that arrive after the patient is cleared', () => {
    const late = new Subject<EncounterResponse[]>();
    spyOn(TestBed.inject(EncounterService), 'list').and.returnValue(late);
    component.openCreate();
    component.selectPatient({ id: 'p-1', firstName: 'A', lastName: 'B' } as PatientResponse);
    component.clearPatient();
    late.next([{ id: 'late', status: 'IN_PROGRESS' }] as EncounterResponse[]);
    expect(component.selectedPatient()).toBeNull();
    expect(component.form.encounterId).toBeUndefined();
    expect(component.patientEncounters()).toEqual([]);
  });

  // QA D3867 (r77): after picking a patient with a severe penicillin allergy and a recorded weight, the dialog
  // showed neither before « Créer »; the doctor learned of the allergy only from the refusal after submitting.
  it('shows the allergies with their severity and the dated latest weight once a patient is picked (QA D3867)', () => {
    component.openCreate();
    component.selectPatient({
      id: 'p-1',
      firstName: 'Ousmane',
      lastName: 'Test',
    } as PatientResponse);
    fixture.detectChanges();

    const http = TestBed.inject(HttpTestingController);
    http
      .expectOne((r) => r.url === '/patients/p-1/storyboard')
      .flush({
        patient: {
          id: 'p-1',
          fullName: 'Ousmane Test',
          ageYears: 45,
          latestWeightKg: 72,
          latestWeightRecordedAt: '2026-11-25T08:30:00',
        },
        allergies: [
          { id: 'a-1', allergenDisplay: 'Pénicilline', severity: 'SEVERE' },
          { id: 'a-2', allergenDisplay: 'Arachide', severity: 'MILD' },
        ],
        problems: [],
        hasHighSeverityAllergy: true,
        hasChronicProblem: false,
      });
    fixture.detectChanges();

    const header = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="rx-form-fields"] [data-testid="patient-safety-header"]',
    );
    expect(header).withContext('the safety header inside the prescription form').not.toBeNull();
    const allergies = header!.querySelector('[data-testid="patient-safety-allergies"]')!;
    expect(allergies.textContent).toContain('Pénicilline');
    expect(allergies.querySelector('.psh-allergy-severe')?.textContent).toContain('Pénicilline');
    expect(allergies.textContent).toContain('Arachide');
    const weight = header!.querySelector('[data-testid="patient-safety-weight"]')!;
    expect(weight.textContent).toContain('PATIENT_SAFETY.WEIGHT_KG');
    expect(weight.querySelector('.psh-muted')?.textContent).toContain('PATIENT_SAFETY.WEIGHED_ON');
    // The name is already on the patient chip.
    expect(header!.querySelector('[data-testid="patient-safety-name"]')).toBeNull();
  });

  it('shows no safety header before a patient is picked (QA D3867)', () => {
    component.openCreate();
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="rx-form-fields"] [data-testid="patient-safety-header"]',
      ),
    ).toBeNull();
  });

  it('opens a new prescription with the caller as the prescriber (QA D123)', () => {
    const auth = TestBed.inject(AuthService);
    spyOn(auth, 'getUserProfile').and.returnValue({ id: 'u-me' } as LoginUserProfile);
    component.staffMembers.set([
      { id: 'st-other', userId: 'u-other', roleCode: 'ROLE_DOCTOR' } as StaffResponse,
      { id: 'st-me', userId: 'u-me', roleCode: 'ROLE_DOCTOR' } as StaffResponse,
    ]);

    component.openCreate();

    expect(component.form.staffId).toBe('st-me');
  });

  it('does not render the dispatch modal until it is opened', () => {
    expect(fixture.nativeElement.querySelector('[data-testid="rx-dispatch-modal"]')).toBeNull();
  });

  it('renders the dialog INSIDE its backdrop, not as a sibling', () => {
    openDispatch();

    const backdrop = fixture.nativeElement.querySelector(
      '[data-testid="rx-dispatch-modal"]',
    ) as HTMLElement;
    expect(backdrop).not.toBeNull();

    const dialog = backdrop.querySelector('.modal');
    expect(dialog)
      .withContext(
        '.modal must be a descendant of .modal-backdrop, or the blurred backdrop paints over it',
      )
      .not.toBeNull();
  });

  it('keeps clicks inside the dialog from reaching the backdrop and closing it', () => {
    openDispatch();

    const dialog = fixture.nativeElement.querySelector(
      '[data-testid="rx-dispatch-modal"] .modal',
    ) as HTMLElement;
    dialog.click();
    fixture.detectChanges();

    expect(component.showDispatchModal()).toBeTrue();
  });

  it('closes when the backdrop itself is clicked', () => {
    openDispatch();

    const backdrop = fixture.nativeElement.querySelector(
      '[data-testid="rx-dispatch-modal"]',
    ) as HTMLElement;
    backdrop.click();
    fixture.detectChanges();

    expect(component.showDispatchModal()).toBeFalse();
  });

  it('reloads the list after a successful dispatch so the row leaves the dispatchable states', () => {
    prescriptionService.dispatchSms.and.returnValue(
      of({ pharmacyName: 'Pharmacie Centrale' } as PrescriptionSmsDispatchResult),
    );
    component.dispatchTarget.set({ id: 'rx-1', status: 'SIGNED' } as PrescriptionResponse);
    component.dispatchPharmacyId = 'ph-1';
    component.dispatchConsent.set({
      ...emptyPartnerSmsConsent(),
      freeChoiceStatementRead: true,
      smsRiskStatementRead: true,
      patientAgreed: true,
    });
    const listCallsBefore = prescriptionService.page.calls.count();

    component.submitDispatch();

    expect(prescriptionService.dispatchSms).toHaveBeenCalledWith('rx-1', 'ph-1', undefined, {
      freeChoiceStatementRead: true,
      smsRiskStatementRead: true,
      method: 'VERBAL_ATTESTED',
      language: 'FR',
      interpreterUsed: false,
    });
    expect(prescriptionService.page.calls.count())
      .withContext(
        'without a reload the row keeps its pre-dispatch status and its SMS button, and a second click supersedes the decision just made',
      )
      .toBeGreaterThan(listCallsBefore);
    expect(component.dispatching()).toBeFalse();
  });

  it('sends nothing until the patient consent is read and attested (K4-M3)', () => {
    component.dispatchTarget.set({ id: 'rx-1', status: 'SIGNED' } as PrescriptionResponse);
    component.dispatchPharmacyId = 'ph-1';
    component.dispatchConsent.set({
      ...emptyPartnerSmsConsent(),
      freeChoiceStatementRead: true,
      smsRiskStatementRead: true,
    });

    component.submitDispatch();

    expect(prescriptionService.dispatchSms).not.toHaveBeenCalled();
  });

  it('starts the consent again when another pharmacy is chosen (consent is per pharmacy)', () => {
    component.dispatchPharmacyId = 'ph-1';
    component.dispatchConsent.set({
      ...emptyPartnerSmsConsent(),
      freeChoiceStatementRead: true,
      smsRiskStatementRead: true,
      patientAgreed: true,
    });
    component.onDispatchPharmacyChange('ph-2');
    expect(component.dispatchConsentComplete()).toBeFalse();
  });

  it('reloads the list after a refused SMS so the row shows the recorded failure', () => {
    prescriptionService.dispatchSms.and.returnValue(
      throwError(() => ({ error: { message: 'The SMS to the pharmacy could not be sent.' } })),
    );
    component.dispatchTarget.set({ id: 'rx-1', status: 'SIGNED' } as PrescriptionResponse);
    component.dispatchPharmacyId = 'ph-1';
    component.dispatchConsent.set({
      ...emptyPartnerSmsConsent(),
      freeChoiceStatementRead: true,
      smsRiskStatementRead: true,
      patientAgreed: true,
    });
    const listCallsBefore = prescriptionService.page.calls.count();

    component.submitDispatch();

    expect(prescriptionService.page.calls.count())
      .withContext('the backend committed TRANSMISSION_FAILED; a stale row would still read SIGNED')
      .toBeGreaterThan(listCallsBefore);
    expect(component.dispatching()).toBeFalse();
    expect(component.dispatchTarget())
      .withContext('the modal stays open for a retry or another pharmacy')
      .not.toBeNull();
  });

  it('checks eligibility before showing the consent script and hides SMS after a flag', () => {
    const order = { id: 'rx-1', status: 'SIGNED' } as PrescriptionResponse;
    prescriptionService.smsEligible.and.returnValue(of(false));
    component.openDispatchModal(order);
    expect(prescriptionService.smsEligible).toHaveBeenCalledWith(order.id);
    expect(component.showDispatchModal()).toBeFalse();
    expect(component.canDispatchSms({ ...order, smsSensitive: true })).toBeFalse();
  });

  it('offers the SMS dispatch again on an order whose last SMS failed', () => {
    expect(
      component.canDispatchSms({ status: 'TRANSMISSION_FAILED' } as PrescriptionResponse),
    ).toBeTrue();
    expect(component.canDispatchSms({ status: 'CANCELLED' } as PrescriptionResponse)).toBeFalse();
    expect(
      component.canDispatchSms({ status: 'DISCONTINUED' } as PrescriptionResponse),
    ).toBeFalse();
  });

  it('re-asks for the write capabilities when the list loads', () => {
    const refresh = spyOn(TestBed.inject(ActingCapabilitiesService), 'refresh');
    component.load();
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('does not dispatch when clinical capability is denied, even from an open dialog', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    const target = { id: 'rx-1', status: 'SIGNED' } as PrescriptionResponse;
    expect(component.canDispatchSms(target)).toBeFalse();
    component.dispatchTarget.set(target);
    component.dispatchPharmacyId = 'ph-1';
    component.dispatchConsent.set({
      ...emptyPartnerSmsConsent(),
      freeChoiceStatementRead: true,
      smsRiskStatementRead: true,
      patientAgreed: true,
    });
    component.submitDispatch();
    expect(prescriptionService.dispatchSms).not.toHaveBeenCalled();
  });

  it('offers deletion only for unsigned proposals to an authorised super-admin', () => {
    const scope = TestBed.inject(RoleContextService);
    const superAdmin = spyOn(scope, 'isSuperAdmin').and.returnValue(true);
    expect(component['canHardDelete']({ status: 'DRAFT' } as PrescriptionResponse)).toBeTrue();
    for (const status of ['SIGNED', 'DISPENSED', 'CANCELLED', 'TRANSMISSION_FAILED']) {
      expect(component['canHardDelete']({ status } as PrescriptionResponse)).toBeFalse();
    }
    // #1613 review: the hard delete is the platform administrator's own action,
    // so a super-admin with no clinical role at the hospital keeps it.
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    expect(component['canHardDelete']({ status: 'DRAFT' } as PrescriptionResponse)).toBeTrue();
    superAdmin.and.returnValue(false);
    expect(component['canHardDelete']({ status: 'DRAFT' } as PrescriptionResponse)).toBeFalse();
  });

  it('does not fire a second dispatch while one is in flight', () => {
    component.dispatchTarget.set({ id: 'rx-1', status: 'SIGNED' } as PrescriptionResponse);
    component.dispatchPharmacyId = 'ph-1';
    component.dispatching.set(true);

    component.submitDispatch();

    expect(prescriptionService.dispatchSms).not.toHaveBeenCalled();
  });
});

/**
 * The signing ceremony (P2 #16).
 *
 * SIGNED used to be an option in the edit form's status `<select>`, so "signed"
 * meant a clinician picked a word from a dropdown — no signer, no timestamp, no
 * digest. The backend now refuses a client-asserted SIGNED, which makes leaving
 * that option in place a control that always fails.
 */
describe('PrescriptionsComponent — signing', () => {
  let fixture: ComponentFixture<PrescriptionsComponent>;
  let component: PrescriptionsComponent;
  let prescriptionService: jasmine.SpyObj<PrescriptionService>;
  let toast: jasmine.SpyObj<ToastService>;

  function rx(id: string, status: string): PrescriptionResponse {
    return { id, status } as PrescriptionResponse;
  }

  beforeEach(async () => {
    prescriptionService = jasmine.createSpyObj<PrescriptionService>('PrescriptionService', [
      'list',
      'page',
      'sign',
      'cosign',
      'update',
      'create',
      'getById',
      'getOrdonnancePdf',
    ]);
    pageFromList(prescriptionService);
    prescriptionService.list.and.returnValue(of([]));
    prescriptionService.sign.and.returnValue(of(rx('rx-1', 'SIGNED')));

    const staffService = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staffService.list.and.returnValue(of([]));

    const patientService = jasmine.createSpyObj<PatientService>('PatientService', ['list']);
    patientService.list.and.returnValue(of([]));

    const communityPharmacyService = jasmine.createSpyObj<CommunityPharmacyService>(
      'CommunityPharmacyService',
      ['list'],
    );
    communityPharmacyService.list.and.returnValue(of([]));

    const scopeUrl = jasmine.createSpyObj<HospitalScopeUrlService>('HospitalScopeUrlService', [
      'applyUrlScopeSync',
    ]);

    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);

    await TestBed.configureTestingModule({
      imports: [PrescriptionsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PrescriptionService, useValue: prescriptionService },
        { provide: StaffService, useValue: staffService },
        { provide: PatientService, useValue: patientService },
        { provide: CommunityPharmacyService, useValue: communityPharmacyService },
        { provide: HospitalScopeUrlService, useValue: scopeUrl },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: signal(false),
            globalView: signal(false),
            activeHospitalId: 'h-1',
            effectiveHospitalIdForRequest: signal('h-1'),
            hasAnyActiveRole: () => true,
            // The real service exposes these too, and the clarification
            // control reads them for doctor equivalence. A stub carrying only
            // hasAnyActiveRole threw once the control started expanding roles.
            activeRoles: ['ROLE_DOCTOR'],
            activeRole: 'ROLE_DOCTOR',
          },
        },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { queryParamMap: convertToParamMap({}) },
            queryParamMap: of(convertToParamMap({})),
          },
        },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(PrescriptionsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('offers the privacy action to the physician who signed a midwife draft', () => {
    spyOn(component, 'ownPrescriberStaffId').and.returnValue('signer');
    const order = { ...rx('signed', 'SIGNED'), staffId: 'midwife', signedByStaffId: 'signer' };
    expect(component.canMarkSensitive(order)).toBeTrue();
    expect(component.canMarkSensitive({ ...order, signedByStaffId: 'other' })).toBeFalse();
    expect(component.canMarkSensitive({ ...order, smsSensitive: true })).toBeFalse();
  });

  it('QA D934: a doctor is offered Sign on a nurse or midwife draft, not on a colleague doctor draft', () => {
    spyOn(component, 'ownPrescriberStaffId').and.returnValue('me');
    const colleague = {
      ...rx('c1', 'PENDING_SIGNATURE'),
      staffId: 'other',
    } as PrescriptionResponse;
    const midwifeDraft = {
      ...rx('c2', 'PENDING_SIGNATURE'),
      staffId: 'midwife',
      awaitingPhysicianSignature: true,
    } as PrescriptionResponse;
    expect(component.canSign(colleague)).toBeFalse();
    expect(component.canSign(midwifeDraft)).toBeTrue();
    expect(
      component.canSign({ ...midwifeDraft, status: 'SIGNED' } as PrescriptionResponse),
    ).toBeFalse();
  });

  it('QA D922: picking a catalogue item sends its id; typing over it clears the id', () => {
    component.openCreate();
    const morphine = {
      id: 'cat-1',
      nameFr: 'Morphine',
      genericName: 'morphine',
      strength: '10',
      strengthUnit: 'mg/ml',
      controlled: true,
    } as never;
    component.catalogOptions.set([morphine]);
    component.selectCatalogItem('cat-1');
    expect(component.form.medicationCatalogItemId).toBe('cat-1');
    expect(component.pickedCatalogItem()?.controlled).toBeTrue();
    component.onMedicationNameChange('Morphine 10 mg/ml retard');
    expect(component.form.medicationCatalogItemId).toBeNull();
  });

  describe('QA R117-RT-G-4: a pick the name is edited after', () => {
    const tablet = {
      id: 'cat-500',
      nameFr: 'Paracétamol',
      genericName: 'paracétamol',
      strength: '500',
      strengthUnit: 'mg',
      form: 'Comprimé',
    } as never;
    const other = {
      id: 'cat-syrup',
      nameFr: 'Paracétamol sirop',
      genericName: 'paracétamol',
    } as never;

    function pickThenRename(name: string): void {
      component.openCreate();
      component.catalogOptions.set([tablet]);
      component.selectCatalogItem('cat-500');
      component.onMedicationNameChange(name);
    }

    function sentOnSave(): unknown {
      prescriptionService.create.and.returnValue(of({ id: 'rx-new' } as PrescriptionResponse));
      component.form.frequency = 'q8h';
      component.form.quantity = 3;
      component.submitForm();
      return prescriptionService.create.calls.mostRecent().args[0];
    }

    it('sends the picked item with the edited name, and no item of its own', () => {
      pickThenRename('Paracétamol 1 g comprimé');
      // Every further keystroke keeps the same pick.
      component.onMedicationNameChange('Paracétamol 1 g comprimé pelliculé');
      expect(component.form.medicationCatalogItemId).toBeNull();
      expect(sentOnSave()).toEqual(
        jasmine.objectContaining({
          medicationName: 'Paracétamol 1 g comprimé pelliculé',
          medicationCatalogItemId: null,
          pickedCatalogItemId: 'cat-500',
        }),
      );
    });

    it('a name typed with no pick sends none', () => {
      component.openCreate();
      component.onMedicationNameChange('Paracétamol 1 g comprimé');
      expect(sentOnSave()).not.toEqual(
        jasmine.objectContaining({ pickedCatalogItemId: 'cat-500' }),
      );
      expect(component.form.pickedCatalogItemId ?? null).toBeNull();
    });

    it('another pick replaces it', () => {
      pickThenRename('Paracétamol 1 g');
      component.catalogOptions.set([other]);
      component.selectCatalogItem('cat-syrup');
      expect(component.form.medicationCatalogItemId).toBe('cat-syrup');
      expect(component.form.pickedCatalogItemId).toBeNull();
    });

    it('a new form starts with no pick', () => {
      pickThenRename('Paracétamol 1 g');
      component.openCreate();
      expect(component.form.pickedCatalogItemId ?? null).toBeNull();
    });

    it('the item of a reopened order is the pick once its name is edited', () => {
      component.openEdit({
        id: 'rx-1',
        patientId: 'p-1',
        medicationName: 'Paracétamol 500 mg',
        medicationCatalogItemId: 'cat-500',
        status: 'DRAFT',
      } as never);
      expect(component.form.pickedCatalogItemId ?? null).toBeNull();
      component.onMedicationNameChange('Paracétamol 1 g');
      expect(component.form.medicationCatalogItemId).toBeNull();
      expect(component.form.pickedCatalogItemId).toBe('cat-500');
    });

    describe('review of #1819: the server refuses a name that no longer agrees with the pick', () => {
      const refusal = {
        status: 400,
        error: {
          message: 'The medication name "Paracétamol sirop" no longer agrees with the item picked.',
          fieldErrors: { pickedCatalogItemId: 'no longer agrees' },
        },
      };

      function saveRefused(): void {
        prescriptionService.create.and.returnValue(throwError(() => refusal));
        component.form.frequency = 'q8h';
        component.form.quantity = 3;
        component.submitForm();
      }

      it('the prescriber is told, and told the pick is off the order', () => {
        pickThenRename('Paracétamol sirop');
        saveRefused();

        expect(prescriptionService.create.calls.mostRecent().args[0]).toEqual(
          jasmine.objectContaining({ pickedCatalogItemId: 'cat-500' }),
        );
        const shown = (component as unknown as { formError: () => string }).formError();
        expect(shown).toContain('no longer agrees with the item picked');
        expect(shown).toContain('PICK_NO_LONGER_ON_ORDER');
        expect(toast.error).toHaveBeenCalledWith(shown);
        // Nothing was saved, and the form stays open on what was typed.
        expect(component.saving()).toBeFalse();
        expect(component.form.medicationName).toBe('Paracétamol sirop');
        expect(component.form.medicationCatalogItemId).toBeNull();
        expect(component.form.pickedCatalogItemId).toBeNull();
      });

      it('on an edit, the next save says the pick was given up, so the stored item is not the pick again', () => {
        component.openEdit({
          id: 'rx-1',
          patientId: 'p-1',
          medicationName: 'Paracétamol 500 mg',
          medicationCatalogItemId: 'cat-500',
          status: 'DRAFT',
        } as never);
        component.onMedicationNameChange('Paracétamol 500 mg sirop');
        component.form.frequency = 'q8h';
        component.form.quantity = 3;
        prescriptionService.update.and.returnValue(throwError(() => refusal));
        component.submitForm();
        expect(prescriptionService.update.calls.mostRecent().args[1]).toEqual(
          jasmine.objectContaining({ pickedCatalogItemId: 'cat-500' }),
        );
        expect(
          prescriptionService.update.calls.mostRecent().args[1].catalogPickGivenUp,
        ).toBeFalsy();

        prescriptionService.update.and.returnValue(of({ id: 'rx-1' } as PrescriptionResponse));
        component.submitForm();
        const sent = prescriptionService.update.calls.mostRecent().args[1];
        expect(sent.medicationName).toBe('Paracétamol 500 mg sirop');
        expect(sent.pickedCatalogItemId ?? null).toBeNull();
        expect(sent.medicationCatalogItemId ?? null).toBeNull();
        expect(sent.catalogPickGivenUp).toBeTrue();
      });

      it('an item picked again takes the answer back', () => {
        pickThenRename('Paracétamol sirop');
        saveRefused();
        expect(component.form.catalogPickGivenUp).toBeTrue();
        component.catalogOptions.set([tablet]);
        component.selectCatalogItem('cat-500');
        expect(component.form.catalogPickGivenUp).toBeUndefined();
      });

      it('saved again, the name goes alone', () => {
        pickThenRename('Paracétamol sirop');
        saveRefused();

        const sent = sentOnSave() as Record<string, unknown>;
        expect(sent['medicationName']).toBe('Paracétamol sirop');
        expect(sent['pickedCatalogItemId'] ?? null).toBeNull();
        expect(sent['medicationCatalogItemId'] ?? null).toBeNull();
      });

      it('another refusal leaves the pick where it is', () => {
        pickThenRename('Paracétamol 1 g');
        prescriptionService.create.and.returnValue(
          throwError(() => ({ status: 400, error: { message: 'The dose is required.' } })),
        );
        component.form.frequency = 'q8h';
        component.form.quantity = 3;
        component.submitForm();

        expect(component.form.pickedCatalogItemId).toBe('cat-500');
        expect((component as unknown as { formError: () => string }).formError()).toBe(
          'The dose is required.',
        );
      });
    });

    it('a name erased whole forgets the pick: the order is started again', () => {
      pickThenRename('');
      expect(component.form.pickedCatalogItemId).toBeNull();
      component.onMedicationNameChange('Ibuprofène 400 mg');
      expect(component.form.pickedCatalogItemId).toBeNull();
    });
  });

  it('QA R101-02: an injectable never starts on PO; the prescriber chooses IV, IM or SC', () => {
    component.openCreate();
    expect(component.form.route).toBe('PO');
    const injectable = {
      id: 'cat-inj',
      nameFr: 'Morphine',
      genericName: 'morphine',
      form: 'INJECTION',
      strength: '10',
      strengthUnit: 'mg/ml',
    } as never;
    component.catalogOptions.set([injectable]);
    component.selectCatalogItem('cat-inj');

    expect(component.form.route).toBe('');
    expect(component.formRoutes()).toEqual(['IV', 'IM', 'SC']);
    expect(component.otherRoutes()).not.toContain('IV');
    expect(component.routeChoiceMissing()).toBeTrue();

    component.form.route = 'PO';
    expect(component.routeMismatch()).toBeTrue();
    component.form.route = 'IV';
    expect(component.routeMismatch()).toBeFalse();
    expect(component.routeChoiceMissing()).toBeFalse();
  });

  it('QA R101-02: a tablet keeps PO, and a product whose form is not judged keeps the route', () => {
    component.openCreate();
    component.catalogOptions.set([
      { id: 'cat-tab', nameFr: 'Paracétamol', form: 'TABLET' } as never,
      { id: 'cat-cream', nameFr: 'Clotrimazole', form: 'CREAM' } as never,
    ]);
    component.selectCatalogItem('cat-tab');
    expect(component.form.route).toBe('PO');
    expect(component.routeMismatch()).toBeFalse();

    component.form.route = 'TOP';
    component.catalogOptions.set([
      { id: 'cat-cream', nameFr: 'Clotrimazole', form: 'CREAM' } as never,
    ]);
    component.selectCatalogItem('cat-cream');
    expect(component.form.route).toBe('TOP');
    expect(component.formRoutes()).toBeNull();
  });

  it("review of #1671 round 2: the picker offers the product's recorded route only, and clears PO for a form given another way", () => {
    component.openCreate();
    expect(component.form.route).toBe('PO');
    component.catalogOptions.set([
      {
        id: 'cat-inf',
        nameFr: 'Paracétamol',
        form: 'Solution pour perfusion',
        route: 'IV',
      } as never,
    ]);
    component.selectCatalogItem('cat-inf');
    expect(component.form.route).toBe('IV');
    expect(component.formRoutes()).toEqual(['IV']);
    expect(component.otherRoutes()).toContain('IM');
    component.form.route = 'IM';
    expect(component.routeMismatch()).toBeTrue();
    // Not the server's form alert: the warning asks to check, not for a reason.
    expect(component.routeMismatchAsksReason()).toBeFalse();

    // An IV-labelled infusion with no recorded route: its form names IV.
    component.openCreate();
    component.catalogOptions.set([
      { id: 'cat-iv', nameFr: 'Métronidazole', form: 'Solution pour perfusion IV' } as never,
    ]);
    component.selectCatalogItem('cat-iv');
    expect(component.form.route).toBe('IV');
    expect(component.formRoutes()).toEqual(['IV']);
    component.form.route = 'SC';
    expect(component.routeMismatch()).toBeTrue();

    component.openCreate();
    component.catalogOptions.set([
      { id: 'cat-inh', nameFr: 'Tiotropium', form: 'Capsule for inhalation' } as never,
    ]);
    component.selectCatalogItem('cat-inh');
    expect(component.form.route).toBe('');
    expect(component.routeChoiceMissing()).toBeTrue();
    component.form.route = 'PO';
    expect(component.routeMismatch()).toBeTrue();
    component.form.route = 'INH';
    expect(component.routeMismatch()).toBeFalse();
  });

  it('review of #1671 round 5: a form given by a route the list does not offer can be saved unrecorded', () => {
    component.openCreate();
    component.catalogOptions.set([
      { id: 'cat-vag', nameFr: 'Clotrimazole', form: 'Comprimé vaginal' } as never,
      { id: 'cat-eye', nameFr: 'Chloramphénicol', form: 'Collyre ophtalmique' } as never,
    ]);
    component.selectCatalogItem('cat-vag');
    expect(component.form.route).toBe('');
    expect(component.routeChoiceMissing()).toBeFalse();
    component.form.route = 'PO';
    expect(component.routeMismatch()).toBeTrue();

    component.form.route = '';
    component.selectCatalogItem('cat-eye');
    expect(component.routeChoiceMissing()).toBeFalse();
  });

  it('review of #1671: a linked draft reopened keeps its route warning and its required choice', () => {
    const draft = {
      ...rx('rx-inj', 'DRAFT'),
      medicationName: 'Morphine 10 mg/mL',
      medicationCatalogItemId: 'cat-inj',
      medicationForm: 'INJECTION',
      route: 'IV',
    } as PrescriptionResponse;

    component.openEdit(draft);

    expect(component.pickedCatalogItem()).toBeNull();
    expect(component.formRoutes()).toEqual(['IV', 'IM', 'SC']);
    expect(component.routeMismatch()).toBeFalse();
    component.form.route = 'PO';
    expect(component.routeMismatch()).toBeTrue();
    component.form.route = '';
    expect(component.routeChoiceMissing()).toBeTrue();

    // Another medicine typed: the saved product's form no longer speaks for the order.
    component.onMedicationNameChange('Paracétamol');
    expect(component.productForm()).toBeNull();
    expect(component.formRoutes()).toBeNull();
    expect(component.routeChoiceMissing()).toBeFalse();
  });

  it('review of #1671: an unlinked draft reopened is not judged on a form nobody picked', () => {
    const draft = {
      ...rx('rx-free', 'DRAFT'),
      medicationName: 'Paracétamol',
      medicationCatalogItemId: null,
      medicationForm: 'INJECTION',
      route: 'PO',
    } as PrescriptionResponse;

    component.openEdit(draft);

    expect(component.formRoutes()).toBeNull();
    expect(component.routeMismatch()).toBeFalse();
  });

  it('QA R101-02: an order whose route does not fit its form is signed from the dialog, which shows the route', () => {
    const mismatched = {
      ...rx('rx-route', 'DRAFT'),
      medicationName: 'Morphine 10 mg/mL',
      route: 'PO',
      routeFormMismatch: true,
      overrideReason: 'Voie orale voulue, solution injectable bue',
    } as PrescriptionResponse;

    component.signPrescription(mismatched);
    fixture.detectChanges();

    expect(prescriptionService.sign).not.toHaveBeenCalled();
    expect(component.signReauthTarget()?.id).toBe('rx-route');
    expect(component.signNeedsSecret()).toBeFalse();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="rx-sign-route-mismatch"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="rx-sign-route-reason"]')?.textContent).toContain(
      'Voie orale voulue',
    );

    component.submitSignReauth();
    expect(prescriptionService.sign).toHaveBeenCalledWith('rx-route', {});
  });

  it('review of #975: a catalogue pick (and its controlled hint) does not carry into the next order', () => {
    component.openCreate();
    const morphine = {
      id: 'cat-1',
      nameFr: 'Morphine',
      strength: '10',
      strengthUnit: 'mg/ml',
      controlled: true,
    } as never;
    component.catalogOptions.set([morphine]);
    component.selectCatalogItem('cat-1');
    expect(component.pickedCatalogItem()?.controlled).toBeTrue();

    component.closeModal();
    expect(component.pickedCatalogItem()).toBeNull();

    component.onMedicationNameChange('Morphine 10 mg/ml');
    component.openCreate();
    expect(component.pickedCatalogItem()).toBeNull();
    expect(component.form.medicationCatalogItemId).toBeFalsy();
  });

  it('QA D922: two catalogue items reading the same send no id, and a form tells them apart', () => {
    component.openCreate();
    const tablet = { id: 'cat-t', nameFr: 'Codéine', strength: '30', strengthUnit: 'mg' } as never;
    const syrup = { id: 'cat-s', nameFr: 'Codéine', strength: '30', strengthUnit: 'mg' } as never;
    component.catalogOptions.set([tablet, syrup]);
    component.onMedicationNameChange('Codéine 30 mg');
    expect(component.form.medicationCatalogItemId).toBeNull();
    expect(component.pickedCatalogItem()).toBeNull();

    const tabletWithForm = { ...(tablet as object), form: 'TABLET' } as never;
    component.catalogOptions.set([tabletWithForm, syrup]);
    expect(component.catalogLabel(tabletWithForm)).not.toBe(component.catalogLabel(syrup));
    component.selectCatalogItem('cat-t');
    expect(component.form.medicationCatalogItemId).toBe('cat-t');
  });

  it('clears choices immediately and ignores late catalogue responses across input and reopen', fakeAsync(() => {
    const first = new Subject<any>();
    const second = new Subject<any>();
    spyOn(TestBed.inject(PharmacyService), 'searchMedications').and.returnValues(first, second);
    component.openCreate();
    component.catalogOptions.set([{ id: 'stale', nameFr: 'Old' }] as never);
    component.onMedicationNameChange('Morphine');
    expect(component.catalogOptions()).toEqual([]);
    tick(250);
    component.onMedicationNameChange('Paracetamol');
    first.next({ content: [{ id: 'old-response', nameFr: 'Morphine' }] });
    expect(component.catalogOptions()).toEqual([]);
    tick(250);
    second.next({ content: [{ id: 'new-response', nameFr: 'Paracetamol' }] });
    expect(component.catalogOptions().map((item) => item.id)).toEqual(['new-response']);
    component.closeModal();
    expect(component.catalogOptions()).toEqual([]);
    component.openCreate();
    expect(component.catalogOptions()).toEqual([]);
    second.next({ content: [{ id: 'late-response', nameFr: 'Paracetamol' }] });
    expect(component.catalogOptions()).toEqual([]);
  }));

  it('announces catalogue loading, results, empty and errors and associates the input to choices', fakeAsync(() => {
    const responses = [new Subject<any>(), new Subject<any>(), new Subject<any>()];
    spyOn(TestBed.inject(PharmacyService), 'searchMedications').and.returnValues(...responses);
    component.openCreate();
    component.onMedicationNameChange('Morphine');
    fixture.detectChanges();
    const input = fixture.nativeElement.querySelector('#rx-medName') as HTMLInputElement;
    const status = fixture.nativeElement.querySelector('#rx-catalog-status') as HTMLElement;
    expect(input.getAttribute('aria-describedby')).toBe('rx-catalog-status');
    expect(status.getAttribute('role')).toBe('status');
    expect(status.textContent).toContain('PRESCRIPTIONS.CATALOG_SEARCHING');
    tick(250);
    responses[0].next({ content: [{ id: 'one', nameFr: 'Morphine', genericName: 'Morphine' }] });
    fixture.detectChanges();
    expect(status.textContent).toContain('PRESCRIPTIONS.CATALOG_SEARCH_RESULTS');
    expect(input.getAttribute('aria-controls')).toBe('rx-catalog-choices');
    expect(fixture.nativeElement.querySelector('#rx-catalog-choices [role=option]')).not.toBeNull();
    component.onMedicationNameChange('None');
    tick(250);
    responses[1].next({ content: [] });
    fixture.detectChanges();
    expect(status.textContent).toContain('PRESCRIPTIONS.CATALOG_SEARCH_EMPTY');
    expect(input.getAttribute('aria-controls')).toBeNull();
    component.onMedicationNameChange('Offline');
    tick(250);
    responses[2].error(new Error('offline'));
    fixture.detectChanges();
    expect(status.textContent).toContain('PRESCRIPTIONS.CATALOG_SEARCH_ERROR');
  }));

  it('selects the second colliding catalogue item by ID and sends its controlled-drug identity', () => {
    prescriptionService.create.and.returnValue(of({ id: 'rx-new' } as PrescriptionResponse));
    component.openCreate();
    component.catalogOptions.set([
      {
        id: 'first',
        nameFr: 'Morphine',
        strength: '5',
        strengthUnit: 'mg',
        form: 'TABLET',
        controlled: false,
      },
      {
        id: 'second',
        nameFr: 'Morphine 5 mg',
        strength: '5',
        strengthUnit: 'mg',
        form: 'TABLET',
        controlled: true,
      },
    ] as never);
    fixture.detectChanges();
    const second = fixture.nativeElement.querySelector(
      '[data-testid="rx-catalog-choice-second"]',
    ) as HTMLElement;
    expect(second).not.toBeNull();
    second.click();
    fixture.detectChanges();
    expect(component.form.medicationCatalogItemId).toBe('second');
    expect(component.pickedCatalogItem()?.controlled).toBeTrue();
    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-controlled-hint"]'),
    ).not.toBeNull();
    component.form.frequency = 'q6h';
    component.form.quantity = 3;
    component.submitForm();
    expect(prescriptionService.create).toHaveBeenCalledWith(
      jasmine.objectContaining({ medicationCatalogItemId: 'second' }),
    );
    component.onMedicationNameChange('Different medicine');
    expect(component.form.medicationCatalogItemId).toBeNull();
  });

  it('keyboard: ArrowDown twice then Enter picks the second of two colliding results by id', fakeAsync(() => {
    const search = new Subject<any>();
    spyOn(TestBed.inject(PharmacyService), 'searchMedications').and.returnValue(search);
    component.openCreate();
    component.onMedicationNameChange('Morphine');
    tick(250);
    search.next({
      content: [
        { id: 'first', nameFr: 'Morphine', strength: '5', strengthUnit: 'mg', form: 'TABLET' },
        { id: 'second', nameFr: 'Morphine', strength: '5', strengthUnit: 'mg', form: 'TABLET' },
      ],
    });
    fixture.detectChanges();
    const input = fixture.nativeElement.querySelector('#rx-medName') as HTMLInputElement;
    const list = fixture.nativeElement.querySelector('#rx-catalog-choices') as HTMLElement;
    expect(input.getAttribute('role')).toBe('combobox');
    expect(input.getAttribute('aria-expanded')).toBe('true');
    expect(input.getAttribute('aria-controls')).toBe('rx-catalog-choices');
    expect(list.getAttribute('role')).toBe('listbox');
    const key = (k: string) => {
      input.dispatchEvent(new KeyboardEvent('keydown', { key: k, cancelable: true }));
      fixture.detectChanges();
    };
    key('ArrowDown');
    key('ArrowDown');
    expect(input.getAttribute('aria-activedescendant')).toBe('rx-catalog-option-second');
    expect(list.querySelectorAll('[role=option]')[1].getAttribute('aria-selected')).toBe('true');
    key('Enter');
    expect(component.form.medicationCatalogItemId).toBe('second');
    expect(fixture.nativeElement.querySelector('#rx-catalog-choices')).toBeNull();
    expect(input.getAttribute('aria-expanded')).toBe('false');
  }));

  it('keyboard: Escape closes the list and ArrowUp wraps', fakeAsync(() => {
    component.openCreate();
    component.catalogOptions.set([
      { id: 'a', nameFr: 'A' },
      { id: 'b', nameFr: 'B' },
    ] as never);
    fixture.detectChanges();
    const input = fixture.nativeElement.querySelector('#rx-medName') as HTMLInputElement;
    const key = (k: string) => {
      input.dispatchEvent(new KeyboardEvent('keydown', { key: k, cancelable: true }));
      fixture.detectChanges();
    };
    key('ArrowUp');
    expect(input.getAttribute('aria-activedescendant')).toBe('rx-catalog-option-b');
    key('Escape');
    expect(fixture.nativeElement.querySelector('#rx-catalog-choices')).toBeNull();
    expect(component.form.medicationCatalogItemId).toBeFalsy();
    expect(component.catalogOptions().length).toBe(2);
    key('ArrowDown');
    expect(fixture.nativeElement.querySelector('#rx-catalog-choices')).not.toBeNull();
    expect(input.getAttribute('aria-activedescendant')).toBe('rx-catalog-option-a');
  }));

  it('QA r99: Escape over the open medicine list closes the list only, not the dialog or the form', fakeAsync(() => {
    component.openCreate();
    component.form.medicationName = 'amox';
    component.catalogOptions.set([{ id: 'a', nameFr: 'A' }] as never);
    fixture.detectChanges();
    const closeModal = spyOn(component, 'closeModal').and.callThrough();
    const input = fixture.nativeElement.querySelector('#rx-medName') as HTMLInputElement;
    const press = (): KeyboardEvent => {
      const event = new KeyboardEvent('keydown', {
        key: 'Escape',
        cancelable: true,
        bubbles: true,
      });
      input.dispatchEvent(event);
      fixture.detectChanges();
      return event;
    };
    input.focus();
    const first = press();
    expect(document.activeElement).toBe(input);
    expect(first.defaultPrevented).toBeTrue();
    expect(fixture.nativeElement.querySelector('#rx-catalog-choices')).toBeNull();
    expect(closeModal).not.toHaveBeenCalled();
    expect(component.showModal()).toBeTrue();
    expect(component.form.medicationName).toBe('amox');
    // The list is closed now: the next Escape goes on to the dialog as before.
    press();
    expect(closeModal).toHaveBeenCalled();
  }));

  it('QA r99: an option shows no « Choix n » text', fakeAsync(() => {
    component.openCreate();
    component.catalogOptions.set([{ id: 'a', nameFr: 'A' }] as never);
    fixture.detectChanges();
    const option = fixture.nativeElement.querySelector('[role=option]') as HTMLElement;
    expect(option.textContent).not.toContain('CATALOG_OPTION');
    expect(option.textContent?.trim()).toBe('A');
  }));

  it('keyboard: keys during IME composition change nothing, and the active option scrolls into view', fakeAsync(() => {
    const scroll = spyOn(HTMLElement.prototype, 'scrollIntoView');
    component.openCreate();
    component.catalogOptions.set([
      { id: 'a', nameFr: 'A' },
      { id: 'b', nameFr: 'B' },
    ] as never);
    fixture.detectChanges();
    const input = fixture.nativeElement.querySelector('#rx-medName') as HTMLInputElement;
    const key = (k: string, isComposing = false) => {
      input.dispatchEvent(new KeyboardEvent('keydown', { key: k, isComposing, cancelable: true }));
      fixture.detectChanges();
    };
    key('ArrowDown');
    TestBed.tick();
    expect(scroll).toHaveBeenCalledWith({ block: 'nearest' });
    key('Escape');
    TestBed.tick();
    scroll.calls.reset();
    key('ArrowDown');
    TestBed.tick();
    expect(scroll).toHaveBeenCalledWith({ block: 'nearest' });
    key('Enter', true);
    key('ArrowDown', true);
    expect(component.form.medicationCatalogItemId).toBeFalsy();
    expect(input.getAttribute('aria-activedescendant')).toBe('rx-catalog-option-a');
    expect(fixture.nativeElement.querySelector('#rx-catalog-choices')).not.toBeNull();
    input.dispatchEvent(new Event('blur'));
    expect(component.catalogActiveIndex()).toBe(-1);
  }));

  it('renders the French name in a choice only when it differs from the label', () => {
    component.openCreate();
    component.catalogOptions.set([
      { id: 'same', nameFr: 'Morphine' },
      { id: 'diff', nameFr: 'Morphine', strength: '5', strengthUnit: 'mg' },
    ] as never);
    fixture.detectChanges();
    const same = fixture.nativeElement.querySelector('[data-testid="rx-catalog-choice-same"]');
    const diff = fixture.nativeElement.querySelector('[data-testid="rx-catalog-choice-diff"]');
    expect(same.querySelector('[data-testid="rx-catalog-name"]')).toBeNull();
    expect(same.textContent.match(/Morphine/g)?.length).toBe(1);
    expect(diff.querySelector('[data-testid="rx-catalog-name"]')?.textContent).toContain(
      'Morphine',
    );
  });

  it('QA D922: the catalogue id of an order being edited is kept', () => {
    component.openEdit({
      ...rx('e1', 'DRAFT'),
      medicationName: 'Morphine',
      medicationCatalogItemId: 'cat-1',
      route: 'INTRAVENOUS',
    } as PrescriptionResponse);
    expect(component.form.medicationCatalogItemId).toBe('cat-1');
    // QA D950: a stored English word opens on the form's own option.
    expect(component.form.route).toBe('IV');
  });

  it('QA D706: a new prescription without a quantity to dispense is not sent', () => {
    component.openCreate();
    component.form.medicationName = 'Morphine 10 mg';
    component.form.frequency = 'q6h';
    component.form.quantity = null;
    component.submitForm();

    expect(prescriptionService.create).not.toHaveBeenCalled();
    expect(component['formError']()).toBe('PRESCRIPTIONS.PRESCRIBED_QUANTITY_REQUIRED');
  });

  it('QA D706: the quantity to dispense is sent with a new prescription', () => {
    prescriptionService.create.and.returnValue(of({ id: 'rx-new' } as PrescriptionResponse));
    component.openCreate();
    component.form.medicationName = 'Morphine 10 mg';
    component.form.frequency = 'q6h';
    component.form.quantity = 3;
    component.form.quantityUnit = 'ampoules';
    component.submitForm();

    expect(prescriptionService.create).toHaveBeenCalledWith(
      jasmine.objectContaining({ quantity: 3, quantityUnit: 'ampoules' }),
    );
  });

  // QA R108-03: « Durée du traitement : 3 » - the form writes a count and its unit, never a bare count.
  describe('R108-03: the treatment duration', () => {
    const newOrder = () => {
      prescriptionService.create.and.returnValue(of({ id: 'rx-new' } as PrescriptionResponse));
      component.openCreate();
      fixture.detectChanges();
      component.form.medicationName = 'Amoxicilline 500 mg';
      component.form.frequency = 'q8h';
      component.form.quantity = 21;
    };
    const c = () => component as unknown as Record<string, unknown> & { onDurationChange(): void };

    it('offers a count and a unit, and sends them as one text', () => {
      newOrder();
      const el: HTMLElement = fixture.nativeElement;
      expect(el.querySelector('#rx-duration')?.getAttribute('type')).toBe('number');
      const units = Array.from(
        (el.querySelector('#rx-duration-unit') as HTMLSelectElement).options,
      ).map((o) => o.textContent?.trim());
      expect(units).toEqual([
        'PRESCRIPTIONS.DURATION_UNITS.DAY',
        'PRESCRIPTIONS.DURATION_UNITS.WEEK',
        'PRESCRIPTIONS.DURATION_UNITS.MONTH',
        'PRESCRIPTIONS.DURATION_UNITS.TEXT',
      ]);
      c()['durationCount'] = 2;
      c()['durationUnit'] = 'WEEK';
      c().onDurationChange();
      component.submitForm();
      expect(prescriptionService.create).toHaveBeenCalledWith(
        jasmine.objectContaining({ duration: '2 weeks' }),
      );
    });

    it('refuses a bare count written as free text, on the field, and sends nothing', () => {
      newOrder();
      c()['durationUnit'] = 'TEXT';
      c()['durationText'] = '3';
      c().onDurationChange();
      component.submitForm();
      expect(prescriptionService.create).not.toHaveBeenCalled();
      expect(component['formError']()).toBe('PRESCRIPTIONS.DURATION_UNIT_REQUIRED');
    });

    it('refuses a count the browser cannot read ("1e") instead of sending no duration', () => {
      newOrder();
      fixture.detectChanges();
      const field = (fixture.nativeElement as HTMLElement).querySelector(
        '#rx-duration',
      ) as HTMLInputElement;
      typeNotANumber(field);
      c()['durationCount'] = null;
      c().onDurationChange();
      component.submitForm();
      expect(prescriptionService.create).not.toHaveBeenCalled();
      expect(component['formError']()).toBe('PRESCRIPTIONS.DURATION_UNIT_REQUIRED');
      // A field left empty is still no duration.
      typeNumber(field, '');
      component.submitForm();
      expect(prescriptionService.create).toHaveBeenCalledWith(
        jasmine.objectContaining({ duration: '' }),
      );
    });

    it('refuses refills the browser cannot read ("1e") instead of sending none', () => {
      newOrder();
      fixture.detectChanges();
      const field = (fixture.nativeElement as HTMLElement).querySelector(
        '#rx-refillsAllowed',
      ) as HTMLInputElement;
      typeNotANumber(field);
      component.form.refillsAllowed = null as unknown as number;
      component.submitForm();
      expect(prescriptionService.create).not.toHaveBeenCalled();
      typeNumber(field, '');
      component.form.refillsAllowed = null as unknown as number;
      component.submitForm();
      expect(prescriptionService.create).toHaveBeenCalledWith(
        jasmine.objectContaining({ refillsAllowed: 0 }),
      );
    });

    it("keeps the prescriber's own wording, and sends none when none is given", () => {
      newOrder();
      c()['durationUnit'] = 'TEXT';
      c()['durationText'] = 'en continu';
      c().onDurationChange();
      component.submitForm();
      expect(prescriptionService.create).toHaveBeenCalledWith(
        jasmine.objectContaining({ duration: 'en continu' }),
      );
      prescriptionService.create.calls.reset();
      newOrder();
      component.submitForm();
      expect(prescriptionService.create).toHaveBeenCalledWith(
        jasmine.objectContaining({ duration: '' }),
      );
    });

    it('opens a stored duration on its count and unit, and sends it back unchanged when untouched', () => {
      prescriptionService.update.and.returnValue(of({ id: 'rx-1' } as PrescriptionResponse));
      component.openEdit({ ...rx('rx-1', 'DRAFT'), duration: '5 jours' } as PrescriptionResponse);
      expect(c()['durationCount']).toBe(5);
      expect(c()['durationUnit']).toBe('DAY');
      component.openEdit({ ...rx('rx-2', 'DRAFT'), duration: '3' } as PrescriptionResponse);
      expect(c()['durationUnit']).toBe('TEXT');
      expect(c()['durationText']).toBe('3');
      component.form.quantity = 21;
      component.submitForm();
      const sent = prescriptionService.update.calls.mostRecent()?.args[1];
      expect(sent?.duration).toBe('3');
    });
  });

  it('QA D2926: the refills the prescriber writes are sent with a new prescription; none by default', () => {
    prescriptionService.create.and.returnValue(of({ id: 'rx-new' } as PrescriptionResponse));
    component.openCreate();
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('[data-testid="rx-refills-allowed"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="rx-refills-hint"]')?.textContent).toContain(
      'PRESCRIPTIONS.REFILLS_ALLOWED_HINT',
    );
    component.form.medicationName = 'Amlodipine 5 mg';
    component.form.frequency = 'q24h';
    component.form.quantity = 30;
    component.submitForm();
    expect(prescriptionService.create).toHaveBeenCalledWith(
      jasmine.objectContaining({ refillsAllowed: 0 }),
    );

    prescriptionService.create.calls.reset();
    component.openCreate();
    component.form.medicationName = 'Amlodipine 5 mg';
    component.form.frequency = 'q24h';
    component.form.quantity = 30;
    component.form.refillsAllowed = 2;
    component.submitForm();
    expect(prescriptionService.create).toHaveBeenCalledWith(
      jasmine.objectContaining({ refillsAllowed: 2 }),
    );
  });

  it('QA D2926: a fraction, a negative or an absurd number of refills is refused on the field and not sent', () => {
    component.openCreate();
    fixture.detectChanges();
    component.form.medicationName = 'Amlodipine 5 mg';
    component.form.frequency = 'q24h';
    component.form.quantity = 30;
    for (const wrong of [1.5, -1, 100]) {
      component.form.refillsAllowed = wrong;
      component.submitForm();
      expect(component['formError']()).toBe('PRESCRIPTIONS.REFILLS_ALLOWED_INVALID');
    }
    expect(prescriptionService.create).not.toHaveBeenCalled();
  });

  it('QA D2926: a controlled substance carries no refill: the field is locked, says why, and 0 is sent', () => {
    prescriptionService.create.and.returnValue(of({ id: 'rx-new' } as PrescriptionResponse));
    component.openCreate();
    component.form.medicationName = 'Morphine 10 mg';
    component.form.frequency = 'q6h';
    component.form.quantity = 3;
    component.form.refillsAllowed = 4;
    component.pickedCatalogItem.set({ id: 'cat-1', controlled: true } as never);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(
      el.querySelector<HTMLInputElement>('[data-testid="rx-refills-allowed"]')?.readOnly,
    ).toBeTrue();
    expect(el.querySelector('[data-testid="rx-refills-hint"]')?.textContent).toContain(
      'PRESCRIPTIONS.REFILLS_CONTROLLED_HINT',
    );

    component.submitForm();

    expect(prescriptionService.create).toHaveBeenCalledWith(
      jasmine.objectContaining({ refillsAllowed: 0 }),
    );
  });

  it('QA D2926: a signed order keeps the refills it was signed with: locked, and never sent again', () => {
    prescriptionService.update.and.returnValue(of({ id: 'rx-1' } as PrescriptionResponse));
    component.openEdit({
      ...rx('5dd1633b', 'SIGNED'),
      medicationName: 'Amlodipine 5 mg',
      refillsAllowed: 2,
      refillsRemaining: 1,
    } as PrescriptionResponse);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    const field = el.querySelector<HTMLInputElement>('[data-testid="rx-refills-allowed"]');
    expect(component.form.refillsAllowed).toBe(2);
    expect(field?.readOnly).toBeTrue();
    expect(el.querySelector('[data-testid="rx-refills-hint"]')?.textContent).toContain(
      'PRESCRIPTIONS.REFILLS_LOCKED_HINT',
    );

    component.form.status = 'CANCELLED';
    component.form.withdrawalReason = 'Erreur de patient';
    component.submitForm();

    const sent = prescriptionService.update.calls.mostRecent()?.args[1];
    if (sent) expect(sent.refillsAllowed).toBeUndefined();
  });

  it('withdraws the original prescription without sending edited clinical content', () => {
    const original = {
      ...rx('original', 'DRAFT'),
      patientId: 'p1',
      medicationName: 'Original medicine',
    };
    prescriptionService.update.and.returnValue(
      of({ ...original, status: 'CANCELLED' } as PrescriptionResponse),
    );
    component.openEdit(original as PrescriptionResponse);
    component.form.medicationName = 'Changed medicine';
    component.form.dosage = 'Changed dosage';
    component.form.status = 'CANCELLED';
    component.form.withdrawalReason = 'Treatment stopped';
    component.cdsAdvisories.set([{ summary: 'Previous advisory', indicator: 'warning' }] as any);
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'PRESCRIPTIONS.WITHDRAW_ONLY_NOTICE',
    );
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="cds-advisories"]'),
    ).toBeNull();
    component.submitForm();
    expect(TestBed.inject(ToastService).success).toHaveBeenCalledWith('PRESCRIPTIONS.CANCELLED_OK');
    expect(prescriptionService.update).toHaveBeenCalledWith('original', {
      patientId: 'p1',
      medicationName: 'Original medicine',
      status: 'CANCELLED',
      withdrawalReason: 'Treatment stopped',
    });
  });

  it('refreshes a closed withdrawal only in its original hospital', () => {
    const reload = spyOn(component, 'load');
    for (const switched of [false, true]) {
      const pending = new Subject<PrescriptionResponse>();
      prescriptionService.update.and.returnValue(pending);
      component.openEdit(rx('original', 'DRAFT'));
      component.form.status = 'CANCELLED';
      component.form.withdrawalReason = 'Treatment stopped';
      component.submitForm();
      expect(component.saving()).toBeTrue();
      component.closeModal();
      if (switched) component.onScopeChange('another-hospital');
      component.openCreate();
      reload.calls.reset();
      pending.next(rx('original', 'CANCELLED'));
      expect(reload.calls.count()).toBe(switched ? 0 : 1);
      expect(component.showModal()).toBeTrue();
      component.closeModal();
    }
  });

  it('ignores late ordinary edits after closing and reopening, including advisory and error responses', () => {
    const reload = spyOn(component, 'load');
    for (const outcome of ['success', 'advisory', 'error']) {
      reload.calls.reset();
      const pending = new Subject<PrescriptionResponse>();
      prescriptionService.update.and.returnValue(pending);
      component.openEdit(rx('old', 'DRAFT'));
      component.form.frequency = 'daily';
      component.submitForm();
      expect(component.saving()).toBeTrue();
      component.closeModal();
      component.openCreate();
      component.saving.set(true);
      if (outcome === 'error') pending.error({ status: 400, error: { message: 'old refusal' } });
      else
        pending.next({
          ...rx('old', 'DRAFT'),
          cdsAdvisories: outcome === 'advisory' ? [{} as never] : [],
        });
      expect(reload.calls.count()).toBe(outcome === 'error' ? 0 : 1);
      expect(component.showModal()).toBeTrue();
      expect(component.saving()).toBeTrue();
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('[data-testid="rx-form-error"]')).toBeNull();
      expect(component.cdsAdvisories()).toEqual([]);
      component.closeModal();
    }
  });

  it('QA D660: a refused edit of a signed prescription is reported inside the open modal', () => {
    prescriptionService.update.and.returnValue(
      throwError(() => ({ status: 403, error: { message: 'Access denied' } })),
    );
    component.openEdit({
      ...rx('5dd1633b', 'SIGNED'),
      medicationName: 'morphine',
    } as PrescriptionResponse);
    fixture.detectChanges();
    component.submitForm();
    fixture.detectChanges();

    const el: HTMLElement = fixture.nativeElement;
    const inline = el.querySelector('[data-testid="rx-form-error"]');
    expect(component.showModal()).toBeTrue();
    expect(inline?.textContent?.trim()).toBe('PRESCRIPTIONS.TOAST.ACTION_FORBIDDEN');
  });

  it("QA D660: the server's reason for a refused save is shown in the modal, not only a toast", () => {
    prescriptionService.update.and.returnValue(
      throwError(() => ({
        status: 400,
        error: { message: 'Cette ordonnance ne peut plus être modifiée dans son statut actuel.' },
      })),
    );
    component.openEdit({
      ...rx('5dd1633b', 'SIGNED'),
      medicationName: 'morphine',
    } as PrescriptionResponse);
    component.submitForm();
    fixture.detectChanges();

    const inline = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="rx-form-error"]',
    );
    expect(inline?.textContent).toContain('ne peut plus être modifiée');
    component.closeModal();
    component.openEdit(rx('d', 'DRAFT'));
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="rx-form-error"]'),
    ).toBeNull();
  });

  it('QA D670: the withdrawal form names the prescriber of record, not the caller', async () => {
    component.openEdit({
      ...rx('eda77c51', 'SIGNED'),
      staffId: 'staff-doctor-a',
      staffFullName: 'QA R9 Docteur-A',
    } as PrescriptionResponse);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const field = (fixture.nativeElement as HTMLElement).querySelector(
      '#rx-staffId',
    ) as HTMLInputElement;
    expect(field.value).toBe('QA R9 Docteur-A');
    expect(field.readOnly).toBeTrue();
  });

  it('QA D660: a signed prescription opens read-only, offering only a withdrawal with a reason', async () => {
    component.openEdit({
      ...rx('5dd1633b', 'SIGNED'),
      medicationName: 'morphine',
      dosage: '10mg',
    } as PrescriptionResponse);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('[data-testid="rx-signed-hint"]')).not.toBeNull();
    for (const id of [
      'rx-medName',
      'rx-dosage',
      'rx-frequency',
      'rx-duration',
      'rx-notes',
      'rx-staffId',
    ]) {
      expect((el.querySelector('#' + id) as HTMLInputElement).readOnly)
        .withContext(id)
        .toBeTrue();
    }
    for (const id of ['rx-route', 'rx-cosign', 'rx-encounterId']) {
      expect((el.querySelector('#' + id) as HTMLInputElement).disabled)
        .withContext(id)
        .toBeTrue();
    }
    expect(el.querySelector('.chip-clear')).toBeNull();
    expect((el.querySelector('#rx-status') as HTMLSelectElement).required).toBeTrue();
    const choices = Array.from(
      (el.querySelector('#rx-status') as HTMLSelectElement).options,
    ).filter((o) => !o.disabled);
    expect(choices.map((o) => o.textContent?.trim())).toEqual([
      'PORTAL.ENUM.PRESCRIPTION_STATUS.CANCELLED',
      'PORTAL.ENUM.PRESCRIPTION_STATUS.DISCONTINUED',
    ]);
    expect(el.querySelector('[data-testid="rx-withdrawal-reason"]')).not.toBeNull();

    const save = el.querySelector('.modal-actions .btn-primary') as HTMLButtonElement;
    expect(isSubmitBlocked(save)).withContext('nothing chosen yet').toBeTrue();
    component.form.status = 'CANCELLED';
    fixture.detectChanges();
    expect(isSubmitBlocked(save)).withContext('no reason yet').toBeTrue();
    component.form.withdrawalReason = 'Wrong patient';
    fixture.detectChanges();
    expect(isSubmitBlocked(save)).toBeFalse();

    component.closeModal();
    component.openEdit(rx('d', 'DRAFT'));
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(el.querySelector('[data-testid="rx-signed-hint"]')).toBeNull();
    expect((el.querySelector('#rx-dosage') as HTMLInputElement).readOnly).toBeFalse();
  });

  it('QA D1098 class: withdrawing an order awaiting clarification asks for the reason the server requires', async () => {
    component.openEdit({
      ...rx('c1a2', 'PENDING_CLARIFICATION'),
      medicationName: 'amoxicilline',
    } as PrescriptionResponse);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('[data-testid="rx-withdrawal-reason"]'))
      .withContext('no withdrawal chosen: no reason asked')
      .toBeNull();
    const save = el.querySelector('.modal-actions .btn-primary') as HTMLButtonElement;
    component.form.status = 'CANCELLED';
    fixture.detectChanges();
    expect(el.querySelector('[data-testid="rx-withdrawal-reason"]')).not.toBeNull();
    expect(isSubmitBlocked(save)).withContext('no reason yet').toBeTrue();
    component.form.withdrawalReason = 'Contre-indiqué';
    fixture.detectChanges();
    expect(isSubmitBlocked(save)).toBeFalse();
  });

  it('does not offer SIGNED in the editable status list', () => {
    // The whole point of the ceremony: this status is reachable only by signing.
    expect(component.prescriptionStatuses.map((s) => s.value)).not.toContain('SIGNED');
  });

  it('QA D660: a withdrawn prescription opens no edit form and offers no Edit', () => {
    // Withdrawal is final and read-only on the server, every field.
    for (const status of ['CANCELLED', 'DISCONTINUED']) {
      component.openEdit(rx('w', status));
      fixture.detectChanges();
      expect(component.showModal()).withContext(status).toBeFalse();
      expect((fixture.nativeElement as HTMLElement).querySelector('#rx-medName')).toBeNull();
      expect(component.canEditRow(rx('w', status)))
        .withContext(status)
        .toBeFalse();
    }
    component.openEdit(rx('d', 'DRAFT'));
    expect(component.statusOptions().map((s) => s.value)).toContain('DRAFT');
    component.openEdit(rx('d2', 'DRAFT'));
    expect(component.statusOptions().length).toBe(component.prescriptionStatuses.length);
    // D129: a new prescription is never offered a withdrawn status.
    component.openCreate();
    expect(component.statusOptions().map((s) => s.value)).toEqual(['DRAFT', 'PENDING_SIGNATURE']);
  });

  // QA D1537 review (round 40): the server never puts a signed order back to a draft or to
  // awaiting signature, whatever status the pharmacy moved it to; the form offers it only a withdrawal.
  for (const status of [
    'SIGNED',
    'TRANSMITTED',
    'TRANSMISSION_FAILED',
    'PENDING_CLARIFICATION',
    'DISPENSED',
    'PARTIALLY_FILLED',
    'PENDING_STOCK',
    'SENT_TO_PARTNER',
    'PARTNER_ACCEPTED',
    'PARTNER_REJECTED',
    'PARTNER_DISPENSED',
    'PRINTED_FOR_PATIENT',
  ]) {
    it(`QA D1537: a ${status} order is offered only the withdrawal statuses`, () => {
      component.openEdit(rx(`s-${status}`, status));
      expect(component.statusOptions().map((s) => s.value)).toEqual(['CANCELLED', 'DISCONTINUED']);
    });
  }

  it('QA D1537: a draft or an order awaiting signature keeps every editable status', () => {
    for (const status of ['DRAFT', 'PENDING_SIGNATURE']) {
      component.openEdit(rx(`p-${status}`, status));
      expect(component.statusOptions().map((s) => s.value))
        .withContext(status)
        .toEqual(['DRAFT', 'PENDING_SIGNATURE', 'CANCELLED', 'DISCONTINUED']);
    }
  });

  it('QA D3054: offers the ordonnance on an order in force of this hospital, prints its PDF', () => {
    const offer = spyOn(TestBed.inject(BlockedPdfService), 'open');
    const pdf = new Blob(['%PDF-'], { type: 'application/pdf' });
    prescriptionService.getOrdonnancePdf.and.returnValue(of(pdf));
    spyOn(component, 'ownPrescriberStaffId').and.returnValue('st-me');
    const mine = (id: string, status: string): PrescriptionResponse => ({
      ...rx(id, status),
      staffId: 'st-me',
    });
    for (const status of [
      'DRAFT',
      'PENDING_SIGNATURE',
      'CANCELLED',
      'DISCONTINUED',
      'DISPENSED',
      'PARTIALLY_FILLED',
      'PENDING_CLARIFICATION',
      'SENT_TO_PARTNER',
      'PRINTED_FOR_PATIENT',
    ]) {
      expect(component.canPrintOrdonnance(mine(status, status)))
        .withContext(status)
        .toBeFalse();
    }
    expect(component.canPrintOrdonnance(mine('s', 'SIGNED'))).toBeTrue();
    // Review of #1264: a colleague's order is not mine to print.
    expect(component.canPrintOrdonnance({ ...rx('c', 'SIGNED'), staffId: 'st-other' })).toBeFalse();
    expect(
      component.canPrintOrdonnance({ ...mine('f', 'SIGNED'), hospitalId: 'h-other' }),
    ).toBeFalse();

    component.filtered.set([mine('rx-1', 'SIGNED'), mine('rx-2', 'DRAFT')]);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('[data-testid="rx-ordonnance-rx-2"]')).toBeNull();
    root.querySelector<HTMLButtonElement>('[data-testid="rx-ordonnance-rx-1"]')!.click();
    expect(prescriptionService.getOrdonnancePdf).toHaveBeenCalledWith('rx-1');
    // Named (never "document.pdf") and keyed to the request it answers.
    expect(offer).toHaveBeenCalledWith(pdf, 'ordonnance-rx-1.pdf', jasmine.any(Number));

    prescriptionService.getOrdonnancePdf.and.returnValue(throwError(() => new Error('down')));
    component.printOrdonnance(mine('rx-1', 'SIGNED'));
    expect(toast.error).toHaveBeenCalledWith('PRESCRIPTIONS.ORDONNANCE_FAILED');
  });

  it('offers signing only for a prescription still awaiting a signature', () => {
    expect(component.canSign(rx('a', 'DRAFT'))).toBeTrue();
    expect(component.canSign(rx('b', 'PENDING_SIGNATURE'))).toBeTrue();
    expect(component.canSign(rx('c', 'SIGNED'))).toBeFalse();
    expect(component.canSign(rx('d', 'DISPENSED'))).toBeFalse();
    expect(component.canSign(rx('e', 'CANCELLED'))).toBeFalse();
  });

  it('renders the sign button only on signable rows', () => {
    component.filtered.set([rx('rx-1', 'DRAFT'), rx('rx-2', 'SIGNED')]);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="rx-sign-rx-1"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="rx-sign-rx-2"]')).toBeNull();
  });

  it('offers SMS dispatch on exactly the backend DISPATCHABLE_STATUSES', () => {
    component.filtered.set([
      rx('rx-1', 'DRAFT'),
      rx('rx-2', 'SIGNED'),
      rx('rx-3', 'TRANSMITTED'),
      // A silent pharmacy is the ordinary case to escape from: re-sending
      // supersedes the offer it is holding.
      rx('rx-4', 'SENT_TO_PARTNER'),
      rx('rx-5', 'DISPENSED'),
      // A refusal or a back order must leave a way to send it elsewhere.
      rx('rx-6', 'PARTNER_REJECTED'),
      rx('rx-7', 'PENDING_STOCK'),
    ]);
    fixture.detectChanges();

    const dispatch = (id: string) =>
      fixture.nativeElement.querySelector(`[data-testid="rx-dispatch-sms-${id}"]`);
    expect(dispatch('rx-1')).toBeNull();
    expect(dispatch('rx-2')).not.toBeNull();
    expect(dispatch('rx-3')).not.toBeNull();
    expect(dispatch('rx-4')).not.toBeNull();
    expect(dispatch('rx-5')).toBeNull();
    expect(dispatch('rx-6')).not.toBeNull();
    expect(dispatch('rx-7')).not.toBeNull();
  });

  it('does not offer TRANSMITTED in the editable status list', () => {
    // A dispensable state nothing in the backend ever writes — the only
    // writer it ever had was the client-asserted-status hole, now refused.
    expect(component.prescriptionStatuses.map((s) => s.value)).not.toContain('TRANSMITTED');
  });

  it('offers co-signing only while the declared requirement is unmet', () => {
    const base = rx('a', 'DRAFT');
    expect(component.canCosign({ ...base, requiresCosign: true })).toBeTrue();
    expect(
      component.canCosign({ ...base, requiresCosign: true, cosignedAt: '2026-08-21T10:00:00' }),
    ).toBeFalse();
    expect(component.canCosign(base)).toBeFalse();
    expect(component.canCosign({ ...rx('b', 'SIGNED'), requiresCosign: true })).toBeFalse();
  });

  it('serializes signing, urgent signing and co-signing across rows until the first refusal', () => {
    const first = new Subject<PrescriptionResponse>();
    prescriptionService.sign.and.returnValue(first);
    component.signPrescription(rx('first', 'DRAFT'));
    component.signPrescription(rx('second', 'DRAFT'));
    component.signUrgently(rx('urgent', 'DRAFT'));
    component.cosignPrescription(rx('other', 'DRAFT'));
    expect(prescriptionService.sign).toHaveBeenCalledTimes(1);
    expect(prescriptionService.cosign).not.toHaveBeenCalled();
    expect(component.signingId()).toBe('first');
    expect(component.signUrgent()).toBeFalse();
    first.error({ status: 403, error: { message: 'First refusal' } });
    expect(component.signingId()).toBeNull();
    expect(toast.error).toHaveBeenCalled();
  });

  it('ignores a co-sign response from an earlier hospital even with the same row id', () => {
    for (const failed of [true, false]) {
      const pending = new Subject<PrescriptionResponse>();
      prescriptionService.cosign.and.returnValue(pending);
      component.cosignPrescription(rx('same', 'DRAFT'));
      component.signPrescription(rx('other', 'DRAFT'));
      expect(prescriptionService.sign).not.toHaveBeenCalled();
      component.onScopeChange('next');
      component.signingId.set('same');
      if (failed) pending.error({ status: 403 });
      else pending.next(rx('same', 'SIGNED'));
      expect(component.signingId()).toBe('same');
      expect(component.actionError()).toBe('');
      component.signingId.set(null);
    }
  });

  it('co-signs through the ceremony endpoint and reloads', () => {
    prescriptionService.cosign.and.returnValue(of(rx('rx-1', 'DRAFT')));

    component.cosignPrescription({ ...rx('rx-1', 'DRAFT'), requiresCosign: true });

    expect(prescriptionService.cosign).toHaveBeenCalledWith('rx-1');
    expect(toast.success).toHaveBeenCalled();
    expect(component.signingId()).toBeNull();
  });

  it('QA D793: a cross-reactivity advisory returned by the signature is shown as a warning', () => {
    const summary =
      "Réaction croisée possible : Ceftriaxone et l'allergie documentée à Pénicilline";
    prescriptionService.sign.and.returnValue(
      of({
        ...rx('rx-1', 'SIGNED'),
        cdsAdvisories: [{ summary, indicator: 'warning', source: { label: 'HMS allergy check' } }],
      }),
    );

    component.signPrescription(rx('rx-1', 'DRAFT'));

    expect(toast.success).toHaveBeenCalled();
    expect(toast.warning).toHaveBeenCalledWith(summary);
  });

  it('shows reviewed dose evidence and the complete original card without repeating the review toast', () => {
    const reviewCard = {
      summary: 'Original dose warning',
      detail: 'Original clinical limit and caveat',
      indicator: 'warning',
      reviewRequired: true,
      source: { label: 'Dose check' },
    };
    const allergy = {
      summary: 'Allergy warning',
      indicator: 'warning',
      source: { label: 'Allergy' },
    };
    prescriptionService.sign.and.returnValue(
      of({
        ...rx('rx-reviewed', 'SIGNED'),
        patientFullName: 'Synthetic Patient',
        medicationDisplayName: 'Synthetic Medicine',
        pediatricDoseReviewedAt: '2026-12-12T10:00:00',
        pediatricDoseReviewedByName: 'Reviewer',
        pediatricDoseReviewReason: 'Documented reason',
        cdsAdvisories: [reviewCard, allergy],
      } as PrescriptionResponse),
    );
    component.signPrescription(rx('rx-reviewed', 'DRAFT'));
    expect(toast.warning).not.toHaveBeenCalledWith(reviewCard.summary);
    expect(toast.warning).toHaveBeenCalledWith(allergy.summary);
    expect(component.signedDoseReview()?.cards).toEqual([reviewCard] as any);
    fixture.detectChanges();
    const panel = fixture.nativeElement.querySelector(
      '[data-testid="signed-dose-review"]',
    ) as HTMLElement;
    expect(panel?.textContent).toContain('Synthetic Patient');
    expect(panel?.textContent).toContain('Synthetic Medicine');
    expect(panel?.textContent).not.toContain('rx-reviewed');
    expect(panel?.textContent).toContain('Original dose warning');
    expect(panel?.textContent).toContain('Original clinical limit and caveat');
    expect(panel?.textContent).toContain('Reviewer');
    expect(panel?.textContent).toContain('Documented reason');
  });

  it('keeps review-required warnings unchanged without signed review evidence, including urgent signing', () => {
    const card = {
      summary: 'Review still due',
      detail: 'Full caveat',
      indicator: 'warning',
      reviewRequired: true,
      source: { label: 'Dose check' },
    };
    prescriptionService.sign.and.returnValue(
      of({
        ...rx('rx-urgent', 'SIGNED'),
        pediatricDoseReviewedAt: null,
        cdsAdvisories: [card],
      } as PrescriptionResponse),
    );
    component.signUrgently({ ...rx('rx-urgent', 'DRAFT'), pediatricDoseReviewedAt: '2026-01-01' });
    expect(component.signedDoseReview()).toBeNull();
    expect(toast.warning).toHaveBeenCalledWith('Review still due');
  });

  it('shows reviewed evidence without inventing a reviewer and retains hard-stop warnings', () => {
    const card = {
      summary: 'Manual review',
      detail: 'Caveat',
      indicator: 'warning',
      reviewRequired: true,
      source: { label: 'Dose' },
    };
    const stop = {
      summary: 'Critical stop',
      indicator: 'critical',
      reviewRequired: true,
      hardStop: true,
      source: { label: 'Safety' },
    };
    prescriptionService.sign.and.returnValue(
      of({
        ...rx('rx-reviewed', 'SIGNED'),
        pediatricDoseReviewedAt: '2026-12-12T10:00:00',
        pediatricDoseReviewedByName: null,
        cdsAdvisories: [card, stop],
      } as PrescriptionResponse),
    );
    component.signPrescription(rx('rx-reviewed', 'DRAFT'));
    expect(component.signedDoseReview()?.reviewedBy).toBeNull();
    expect(toast.warning).toHaveBeenCalledWith('Critical stop');
  });

  it('keeps the signed review timestamp without a matching card', () => {
    prescriptionService.sign.and.returnValue(
      of({
        ...rx('reviewed', 'SIGNED'),
        pediatricDoseReviewedAt: '2026-12-12T10:00:00',
        cdsAdvisories: [],
      }),
    );
    component.signPrescription(rx('reviewed', 'DRAFT'));
    expect(component.signedDoseReview()?.reviewedAt).toBe('2026-12-12T10:00:00');
    expect(component.signedDoseReview()?.cards).toEqual([]);
  });

  it('does not show a signed review from a hospital scope that has been left', () => {
    const response = new Subject<PrescriptionResponse>();
    prescriptionService.sign.and.returnValue(response);
    component.signPrescription(rx('rx-old', 'DRAFT'));
    component.onScopeChange('hospital-b');
    component.signingId.set('new-signature');
    response.next({
      ...rx('rx-old', 'SIGNED'),
      pediatricDoseReviewedAt: '2026-12-12T10:00:00',
      cdsAdvisories: [
        {
          summary: 'Old warning',
          indicator: 'warning',
          reviewRequired: true,
          source: { label: 'Dose' },
        },
      ],
    } as PrescriptionResponse);
    expect(component.signingId()).toBe('new-signature');
    expect(component.signedDoseReview()).toBeNull();
    expect(toast.warning).not.toHaveBeenCalled();
  });

  it('QA D793 path re-verified: a signature with no advisory shows no warning', () => {
    component.signPrescription(rx('rx-1', 'DRAFT'));

    expect(toast.warning).not.toHaveBeenCalled();
  });

  it('signs through the ceremony endpoint and reloads', () => {
    component.signPrescription(rx('rx-1', 'DRAFT'));

    expect(prescriptionService.sign).toHaveBeenCalledWith('rx-1');
    expect(toast.success).toHaveBeenCalled();
    // Cleared so the button is usable again rather than stuck spinning.
    expect(component.signingId()).toBeNull();
  });

  it('surfaces the backend refusal verbatim rather than a generic failure', () => {
    // "Only the prescribing clinician can sign this prescription" and
    // "CONTROLLED_SUBSTANCE: ... two-factor verification" tell a prescriber what
    // to do next; "Signing failed" tells them nothing.
    const message = 'Only the prescribing clinician can sign this prescription.';
    prescriptionService.sign.and.returnValue(throwError(() => ({ error: { message } }) as unknown));

    component.signPrescription(rx('rx-1', 'DRAFT'));

    expect(toast.error).toHaveBeenCalledWith(message);
    expect(component.signingId()).toBeNull();
  });

  it('D54: an opaque 403 still produces a translated refusal, never the HTTP status line', () => {
    // HttpErrorResponse.message is "Http failure response for ...: 403
    // Forbidden" — English and technical; "Access denied" is the backend's
    // opaque default. Neither may reach the toast.
    const translate = TestBed.inject(TranslateService);
    spyOn(translate, 'instant').and.callFake(((key: string) => `t:${key}`) as never);
    prescriptionService.sign.and.returnValue(
      throwError(
        () =>
          ({
            status: 403,
            message: 'Http failure response for /api/prescriptions/rx-1/sign: 403 Forbidden',
            error: { message: 'Access denied' },
          }) as unknown,
      ),
    );

    component.signPrescription(rx('rx-1', 'DRAFT'));

    expect(toast.error).toHaveBeenCalledWith('t:PRESCRIPTIONS.TOAST.ACTION_FORBIDDEN');
    expect(component.signingId()).toBeNull();
  });

  it('D174: the localized opaque 403 is recognised by its ACCESS_DENIED code', () => {
    const translate = TestBed.inject(TranslateService);
    spyOn(translate, 'instant').and.callFake(((key: string) => `t:${key}`) as never);
    prescriptionService.sign.and.returnValue(
      throwError(
        () =>
          ({ status: 403, error: { message: 'Accès refusé', code: 'ACCESS_DENIED' } }) as unknown,
      ),
    );

    component.signPrescription(rx('rx-1', 'DRAFT'));

    expect(toast.error).toHaveBeenCalledWith('t:PRESCRIPTIONS.TOAST.ACTION_FORBIDDEN');
  });

  describe('controlled-drug signature re-authentication (round 18)', () => {
    let mfa: MfaService;

    beforeEach(() => {
      mfa = TestBed.inject(MfaService);
    });

    it('a controlled order opens the re-authentication dialog instead of signing', () => {
      spyOn(mfa, 'getStatus').and.returnValue(of({ mfaEnabled: false }));
      component.signPrescription({ ...rx('rx-1', 'DRAFT'), controlledSubstance: true });

      expect(prescriptionService.sign).not.toHaveBeenCalled();
      expect(component.signReauthTarget()?.id).toBe('rx-1');
      expect(component.signReauthUsesCode()).toBeFalse();
    });

    it('sends the password, once, and clears it after a signature', () => {
      spyOn(mfa, 'getStatus').and.returnValue(of({ mfaEnabled: false }));
      component.signPrescription({ ...rx('rx-1', 'DRAFT'), controlledSubstance: true });
      component.signReauthSecret = 's3cret';

      component.submitSignReauth();

      expect(prescriptionService.sign).toHaveBeenCalledWith('rx-1', { password: 's3cret' });
      expect(component.signReauthTarget()).toBeNull();
      expect(component.signReauthSecret).toBe('');
    });

    it('sends the authenticator code when one is enrolled', () => {
      spyOn(mfa, 'getStatus').and.returnValue(of({ mfaEnabled: true }));
      component.signPrescription({ ...rx('rx-1', 'DRAFT'), controlledSubstance: true });
      component.signReauthSecret = ' 123456 ';

      component.submitSignReauth();

      expect(prescriptionService.sign).toHaveBeenCalledWith('rx-1', { mfaCode: '123456' });
    });

    it('a refused re-authentication stays in the dialog with the reason and an empty field', () => {
      spyOn(mfa, 'getStatus').and.returnValue(of({ mfaEnabled: false }));
      prescriptionService.sign.and.returnValue(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 403,
              error: { message: 'Code incorrect', code: 'mfa.stepup.invalid' },
            }),
        ),
      );
      component.signPrescription({ ...rx('rx-1', 'DRAFT'), controlledSubstance: true });
      component.signReauthSecret = 'wrong';

      component.submitSignReauth();

      expect(component.signReauthTarget()?.id).toBe('rx-1');
      expect(component.signReauthError()).toBe('Code incorrect');
      expect(component.signReauthSecret).toBe('');
      expect(toast.error).not.toHaveBeenCalled();
    });

    it('a catalogue-controlled order the list did not flag opens the dialog on the step-up refusal', () => {
      spyOn(mfa, 'getStatus').and.returnValue(of({ mfaEnabled: false }));
      prescriptionService.sign.and.returnValue(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 403,
              error: { message: 'Saisissez votre mot de passe', code: 'mfa.stepup.required' },
            }),
        ),
      );

      component.signPrescription(rx('rx-1', 'DRAFT'));

      expect(component.signReauthTarget()?.id).toBe('rx-1');
      expect(component.signReauthError()).toBe('Saisissez votre mot de passe');
    });
  });

  // QA D1183 (round 23, portal half): POST /prescriptions/{id}/sign now runs
  // the allergy stop (a documented allergy, or the CRITICAL "Vérification des
  // allergies impossible" for a free-text drug the server cannot place while
  // the patient has a drug-class allergy) and refuses without an
  // acknowledgement. The sign button showed the refusal as a toast and the
  // order could never be signed: the request had no way to carry the reason.
  describe('QA D1183: the allergy stop at the signature', () => {
    const unverifiable = {
      summary: 'Vérification des allergies impossible',
      detail:
        "Le nom « Septrine » n'a pas pu être rapproché d'une substance active ; le patient est allergique aux sulfamides.",
      indicator: 'critical',
      source: { label: 'HMS' },
    };
    const refusal = () =>
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: {
              error: 'CDS Critical Advisory',
              message: 'Vérification des allergies impossible',
              cdsAdvisories: [unverifiable],
            },
          }),
      );
    const dialog = () =>
      (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
        '[data-testid="rx-sign-reauth"]',
      );
    const type = (el: HTMLInputElement | HTMLTextAreaElement, value: string) => {
      el.value = value;
      el.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };

    it('shows the card with its detail, refuses a blank reason, and signs with allergyOverrideReason', async () => {
      prescriptionService.sign.and.returnValues(refusal(), of(rx('rx-1', 'SIGNED')));
      component.signPrescription(rx('rx-1', 'DRAFT'));
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();

      const box = dialog()!;
      expect(box).withContext('the sign dialog opens on the refusal').not.toBeNull();
      const cards = box.querySelector('[data-testid="rx-sign-allergy-cards"]')!;
      expect(cards.textContent).toContain('Vérification des allergies impossible');
      expect(cards.textContent).toContain('Septrine');
      expect(box.querySelector('#rx-sign-reauth-secret'))
        .withContext('not a controlled drug: no password')
        .toBeNull();
      expect(toast.error).not.toHaveBeenCalled();

      const submit = box.querySelector<HTMLButtonElement>('[data-testid="rx-sign-submit"]')!;
      submit.click();
      fixture.detectChanges();
      expect(prescriptionService.sign).toHaveBeenCalledTimes(1);

      type(
        box.querySelector<HTMLTextAreaElement>('#rx-sign-allergy-reason')!,
        'Tolérance documentée, avis allergologue',
      );
      submit.click();
      fixture.detectChanges();
      expect(prescriptionService.sign.calls.mostRecent().args).toEqual([
        'rx-1',
        { allergyOverrideReason: 'Tolérance documentée, avis allergologue' },
      ]);
      expect(component.signReauthTarget()).toBeNull();
      expect(toast.success).toHaveBeenCalled();
    });

    /** CR-02: a held dose finding: the token the refusal carried goes back with the reason. */
    const heldRefusal = (token: string) =>
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: {
              message: 'Paracétamol : au-dessus du maximum',
              cdsAdvisories: [
                {
                  summary: 'Paracétamol : 1500 mg par prise',
                  indicator: 'warning',
                  source: { label: 'Paracétamol adulte' },
                  reasonAtSignature: true,
                  exceptionKey: token,
                },
              ],
            },
          }),
      );

    it('CR-02: a dose exception sends its reason with the token of the refusal', () => {
      prescriptionService.sign.and.returnValues(heldRefusal('tok-1'), of(rx('rx-1', 'SIGNED')));
      component.signPrescription(rx('rx-1', 'DRAFT'));
      fixture.detectChanges();

      expect(component.signAlertIsException()).toBeTrue();
      expect(component.signDialogIncomplete()).withContext('no reason yet').toBeTrue();
      component.signAllergyReason = 'Dose de charge unique, décision du prescripteur';
      component.submitSignReauth();

      expect(prescriptionService.sign.calls.mostRecent().args).toEqual([
        'rx-1',
        {
          allergyOverrideReason: 'Dose de charge unique, décision du prescripteur',
          doseExceptionToken: 'tok-1',
        },
      ]);
      expect(component.signReauthTarget()).toBeNull();
    });

    it('CR-01: an urgent signature asks for the reason, then sends the flag, the reason and the token', () => {
      prescriptionService.sign.and.returnValues(heldRefusal('tok-u'), of(rx('rx-1', 'SIGNED')));
      component.signUrgently({ ...rx('rx-1', 'DRAFT'), pediatricDoseReviewRequired: true });
      fixture.detectChanges();

      expect(prescriptionService.sign.calls.mostRecent().args).toEqual([
        'rx-1',
        { urgentDoseException: true },
      ]);
      component.signAllergyReason = 'Sepsis, personne sur place';
      component.submitSignReauth();

      expect(prescriptionService.sign.calls.mostRecent().args).toEqual([
        'rx-1',
        {
          urgentDoseException: true,
          allergyOverrideReason: 'Sepsis, personne sur place',
          doseExceptionToken: 'tok-u',
        },
      ]);
      expect(component.signUrgent()).toBeFalse();
    });

    it('A child above the limit: the prescriber decides alone, and the urgent box adds the flag', () => {
      const aboveLimit = throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: {
              message: 'Au-dessus du maximum',
              cdsAdvisories: [
                {
                  summary: 'Dose au-dessus du maximum',
                  indicator: 'critical',
                  source: { label: 'x' },
                  reasonAtSignature: true,
                  exceptionKey: 'tok-a',
                },
              ],
            },
          }),
      );
      prescriptionService.sign.and.returnValues(aboveLimit, of(rx('rx-1', 'SIGNED')));
      component.signPrescription(rx('rx-1', 'DRAFT'));
      fixture.detectChanges();

      expect(component.signAlertIsAboveLimit()).toBeTrue();
      component.signAllergyReason = 'Crise, seul sur place';
      component.signUrgent.set(true);
      component.submitSignReauth();

      expect(prescriptionService.sign.calls.mostRecent().args).toEqual([
        'rx-1',
        {
          urgentDoseException: true,
          allergyOverrideReason: 'Crise, seul sur place',
          doseExceptionToken: 'tok-a',
        },
      ]);
    });

    it('Policy 3: an allergy acknowledged at creation is asked again, and the reason goes back with its token', () => {
      const allergyStop = throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: {
              message: 'Pour signer, reconnaissez l’allergie',
              field: 'allergyOverrideReason',
              cdsAdvisories: [
                {
                  summary: 'Alerte allergie : Pénicilline',
                  indicator: 'critical',
                  source: { label: 'x' },
                  exceptionKey: 'allergy:tok-p',
                },
              ],
            },
          }),
      );
      prescriptionService.sign.and.returnValues(allergyStop, of(rx('rx-1', 'SIGNED')));
      component.signPrescription(rx('rx-1', 'DRAFT'));
      fixture.detectChanges();

      expect(component.signAllergyCards().length).toBe(1);
      expect(component.signAlertIsException())
        .withContext('an allergy, not a dose exception')
        .toBeFalse();
      expect(component.signAlertIsAboveLimit())
        .withContext('no urgent box for an allergy')
        .toBeFalse();
      expect(component.signDialogIncomplete()).withContext('the reason is required').toBeTrue();
      component.signAllergyReason = 'Test cutané négatif';
      component.submitSignReauth();

      expect(prescriptionService.sign.calls.mostRecent().args).toEqual([
        'rx-1',
        { allergyOverrideReason: 'Test cutané négatif', doseExceptionToken: 'allergy:tok-p' },
      ]);
    });

    it('CR-01: the signer of an urgent exception is not offered its review', () => {
      spyOn<any>(component, 'ownPrescriberStaffId').and.returnValue('staff-a');
      spyOn((component as any).roleContext, 'hasAnyActiveRole').and.returnValue(true);
      const urgent = {
        ...rx('rx-1', 'SIGNED'),
        staffId: 'staff-nurse',
        pediatricDoseReviewRequired: true,
        pediatricDoseUrgentExceptionAt: '2026-11-07T02:00:00',
      };
      expect(component.canRecordDoseReview({ ...urgent, signedByStaffId: 'staff-a' })).toBeFalse();
      expect(component.canRecordDoseReview({ ...urgent, signedByStaffId: 'staff-b' })).toBeTrue();
    });

    it('CR-01: a routine signature never sends the urgent flag, and the action is offered only for a due review', () => {
      prescriptionService.sign.and.returnValue(of(rx('rx-1', 'SIGNED')));
      component.signPrescription(rx('rx-1', 'DRAFT'));
      expect(prescriptionService.sign.calls.mostRecent().args).toEqual(['rx-1']);
      spyOn(component, 'canSign').and.returnValue(true);
      expect(component.canSignUrgently(rx('rx-1', 'DRAFT'))).toBeFalse();
      expect(
        component.canSignUrgently({ ...rx('rx-1', 'DRAFT'), pediatricDoseReviewRequired: true }),
      ).toBeTrue();
    });

    it('CR-02: a stale exception reopens on the current alerts, asks again and says why', () => {
      prescriptionService.sign.and.returnValues(heldRefusal('tok-1'), heldRefusal('tok-2'));
      component.signPrescription(rx('rx-1', 'DRAFT'));
      fixture.detectChanges();
      component.signAllergyReason = 'Décision sur la version précédente';
      component.submitSignReauth();
      fixture.detectChanges();

      expect(component.signReauthTarget()).withContext('the dialog stays').not.toBeNull();
      expect(component.signAllergyCards()[0].exceptionKey).toBe('tok-2');
      expect(component.signAllergyReason).withContext('the decision is made again').toBe('');
      expect(component.signReauthError()).toContain('au-dessus du maximum');
    });

    it('a controlled drug asks for the reason and the re-authentication again, sent together', () => {
      const mfa = TestBed.inject(MfaService);
      spyOn(mfa, 'getStatus').and.returnValue(of({ mfaEnabled: false }));
      prescriptionService.sign.and.returnValues(refusal(), of(rx('rx-1', 'SIGNED')));
      component.signPrescription({ ...rx('rx-1', 'DRAFT'), controlledSubstance: true });
      component.signReauthSecret = 's3cret';
      component.submitSignReauth();
      fixture.detectChanges();

      expect(component.signAllergyCards().length).toBe(1);
      expect(component.signAlertIsCritical()).toBeFalse();
      component.signAllergyCards.set([
        { ...component.signAllergyCards()[0], reasonAtSignature: true },
      ]);
      expect(component.signAlertIsCritical()).toBeTrue();
      component.signAllergyCards.set([
        { ...component.signAllergyCards()[0], reasonAtSignature: null },
      ]);
      expect(component.signReauthSecret).withContext('the secret is never kept').toBe('');
      expect(component.signDialogIncomplete()).toBeTrue();
      component.signReauthSecret = 's3cret';
      component.signAllergyReason = 'Bénéfice supérieur au risque';
      component.submitSignReauth();
      expect(prescriptionService.sign.calls.mostRecent().args).toEqual([
        'rx-1',
        { password: 's3cret', allergyOverrideReason: 'Bénéfice supérieur au risque' },
      ]);
    });

    it('a second refusal after the reason was given is shown, not looped', () => {
      prescriptionService.sign.and.returnValues(refusal(), refusal());
      // QA D1142: a 400 re-reads the row.
      prescriptionService.getById.and.returnValue(of(rx('rx-1', 'DRAFT')));
      component.signPrescription(rx('rx-1', 'DRAFT'));
      component.signAllergyReason = 'Motif';
      component.submitSignReauth();
      expect(component.signReauthTarget()).toBeNull();
      expect(toast.error).toHaveBeenCalledWith('Vérification des allergies impossible');
    });
  });

  // QA D1183: create and edit reach the safety net for a free-text name too;
  // its card is shown with its detail and the existing override is sent.
  it('QA D1183: the unverifiable card at creation is shown with its detail; the override reason is sent', () => {
    const card = {
      summary: 'Vérification des allergies impossible',
      detail: "« Septrine » n'a pas pu être rapproché d'une substance active.",
      indicator: 'critical',
      source: { label: 'HMS' },
    };
    // A copy of each body as sent: closing the modal resets the same form object afterwards.
    const sent: Record<string, unknown>[] = [];
    prescriptionService.create.and.callFake((req) => {
      sent.push({ ...req });
      return sent.length === 1
        ? throwError(
            () =>
              new HttpErrorResponse({
                status: 400,
                error: { message: card.summary, cdsAdvisories: [card] },
              }),
          )
        : of(rx('rx-9', 'DRAFT'));
    });
    component.openCreate();
    component.form = {
      ...component.form,
      medicationName: 'Septrine',
      frequency: 'q6h',
      quantity: 10,
    } as never;
    component.submitForm();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="cds-advisories"]')?.textContent).toContain('Septrine');
    expect(component.cdsCriticalBlocked()).toBeTrue();
    component.form.forceOverride = true;
    component.form.overrideReason = 'Cotrimoxazole déjà toléré';
    component.submitForm();
    expect(sent.length).toBe(2);
    expect(sent[1]).toEqual(
      jasmine.objectContaining({
        forceOverride: true,
        overrideReason: 'Cotrimoxazole déjà toléré',
      }),
    );
  });

  describe('the strength alert: the name states one strength, the catalogue item another', () => {
    const strengthCard = {
      summary: 'Le nom indique 1 000 mg, l’article du catalogue 500 mg',
      detail: 'Le nom du médicament et son article du catalogue indiquent deux dosages différents.',
      indicator: 'critical',
      hardStop: true,
      uuid: 'ordered-strength-agreement:1',
      source: { label: 'Contrôle du dosage e-Keneya' },
      suggestions: [
        {
          label: 'Utiliser le dosage de l’article du catalogue (500 mg)',
          uuid: 'use-item-strength',
          actions: [
            {
              type: 'update',
              resource: {
                medicationCatalogItemId: 'cat-500',
                medicationName: 'Paracétamol 500 mg',
              },
            },
          ],
        },
        {
          label: 'Choisir un autre article',
          uuid: 'choose-other-item',
          actions: [{ type: 'update', resource: { search: 'Paracétamol' } }],
        },
        {
          label: 'Prescrire sans article du catalogue',
          uuid: 'without-catalogue-item',
          actions: [],
        },
      ],
    };
    let sent: Record<string, unknown>[];

    /** The first save is refused with the strength alert; the next ones pass. */
    function blockedOnce(): HTMLElement {
      sent = [];
      prescriptionService.create.and.callFake((req) => {
        sent.push({ ...req });
        return sent.length === 1
          ? throwError(
              () =>
                new HttpErrorResponse({
                  status: 400,
                  error: { message: strengthCard.summary, cdsAdvisories: [strengthCard] },
                }),
            )
          : of(rx('rx-9', 'DRAFT'));
      });
      component.openCreate();
      component.form = {
        ...component.form,
        medicationName: 'Paracétamol 1 g',
        frequency: 'q6h',
        quantity: 10,
      } as never;
      component.submitForm();
      fixture.detectChanges();
      return fixture.nativeElement as HTMLElement;
    }

    it('shows both strengths and the three ways out, and offers no override', () => {
      const host = blockedOnce();

      expect(host.querySelector('[data-testid="cds-advisories"]')?.textContent).toContain(
        '1 000 mg',
      );
      expect(host.querySelector('[data-testid="cds-strength-conflict"]')).not.toBeNull();
      expect(host.querySelectorAll('[data-testid="cds-strength-ways-out"] button').length).toBe(3);
      // Not the absolute-maximum sentence, and no override box: no reason passes this alert.
      expect(host.querySelector('[data-testid="cds-hard-stop"]')).toBeNull();
      expect(host.querySelector('[data-testid="cds-force-override"]')).toBeNull();
    });

    it('« use the item’s strength » rewrites the name to the item and clears the alert; the save says so', () => {
      const host = blockedOnce();

      host
        .querySelector<HTMLButtonElement>('[data-testid="cds-strength-use-item-strength"]')
        ?.click();
      fixture.detectChanges();

      expect(component.form.medicationName).toBe('Paracétamol 500 mg');
      expect(component.form.medicationCatalogItemId).toBe('cat-500');
      expect(component.cdsCriticalBlocked()).toBeFalse();
      expect(host.querySelector('[data-testid="cds-strength-conflict"]')).toBeNull();
      // Not saved yet: a dose written as a count now means the item's strength.
      expect(sent.length).toBe(1);
      expect(toast.info).toHaveBeenCalled();

      component.submitForm();
      expect(sent[1]).toEqual(
        jasmine.objectContaining({
          medicationName: 'Paracétamol 500 mg',
          medicationCatalogItemId: 'cat-500',
          strengthConflictResolution: 'USE_ITEM_STRENGTH',
          strengthConflictName: 'Paracétamol 1 g',
          strengthConflictItemId: 'cat-500',
        }),
      );
    });

    /** Every save of « Paracétamol 1 g » on the 500 mg item is refused, as the server refuses it. */
    function blockedWhileTheNameContradicts(extraCards: unknown[] = []): HTMLElement {
      sent = [];
      prescriptionService.create.and.callFake((req) => {
        sent.push({ ...req });
        const linksTheSameItem =
          req.medicationName === 'Paracétamol 1 g' &&
          req.strengthConflictResolution !== 'WITHOUT_CATALOGUE_ITEM';
        return linksTheSameItem
          ? throwError(
              () =>
                new HttpErrorResponse({
                  status: 400,
                  error: {
                    message: strengthCard.summary,
                    cdsAdvisories: [strengthCard, ...extraCards],
                  },
                }),
            )
          : of(rx('rx-9', 'DRAFT'));
      });
      component.openCreate();
      component.form = {
        ...component.form,
        medicationName: 'Paracétamol 1 g',
        frequency: 'q6h',
        quantity: 10,
      } as never;
      component.submitForm();
      fixture.detectChanges();
      return fixture.nativeElement as HTMLElement;
    }

    const tablet500 = { id: 'cat-500', nameFr: 'Paracétamol', strength: '500', strengthUnit: 'mg' };
    const tablet1000 = { id: 'cat-1000', nameFr: 'Paracétamol', strength: '1', strengthUnit: 'g' };

    it('« choose another item » opens the catalogue and leaves the name, the item and the alert as they are', () => {
      const host = blockedWhileTheNameContradicts();

      host
        .querySelector<HTMLButtonElement>('[data-testid="cds-strength-choose-other-item"]')
        ?.click();
      fixture.detectChanges();

      // The search text is the medicine; the prescribed name still states its strength.
      expect(component.form.medicationName).toBe('Paracétamol 1 g');
      expect(component.catalogSearchState()).toBe('loading');
      expect(component.form.strengthConflictResolution).toBeUndefined();
      expect(component.cdsCriticalBlocked()).toBeTrue();
      expect(host.querySelector('[data-testid="cds-strength-conflict"]')).not.toBeNull();
      expect(host.querySelector('[data-testid="cds-strength-choosing"]')).not.toBeNull();
      expect(sent.length).toBe(1);
    });

    it('« choose another item » then Save without selecting stays blocked, the stated strength kept', () => {
      const host = blockedWhileTheNameContradicts();
      host
        .querySelector<HTMLButtonElement>('[data-testid="cds-strength-choose-other-item"]')
        ?.click();
      // The only match is the item of the alert, and nothing is picked.
      component.catalogOptions.set([tablet500 as never]);

      component.submitForm();
      fixture.detectChanges();

      // The order went as it was written, with no answer, and was refused again.
      expect(sent.length).toBe(2);
      expect(sent[1]['medicationName']).toBe('Paracétamol 1 g');
      expect(sent[1]['strengthConflictResolution']).toBeUndefined();
      expect(component.cdsCriticalBlocked()).toBeTrue();
      expect(host.querySelector('[data-testid="cds-strength-conflict"]')).not.toBeNull();
      expect(prescriptionService.create.calls.count()).toBe(2);
    });

    it('picking a different item answers the alert; the save says which item it was raised on', () => {
      const host = blockedWhileTheNameContradicts();
      host
        .querySelector<HTMLButtonElement>('[data-testid="cds-strength-choose-other-item"]')
        ?.click();
      component.catalogOptions.set([tablet500 as never, tablet1000 as never]);

      component.selectCatalogItem('cat-1000');
      fixture.detectChanges();

      expect(component.form.medicationCatalogItemId).toBe('cat-1000');
      expect(component.form.strengthConflictResolution).toBe('CHOOSE_OTHER_ITEM');
      expect(component.cdsCriticalBlocked()).toBeFalse();
      expect(host.querySelector('[data-testid="cds-strength-conflict"]')).toBeNull();

      component.submitForm();
      expect(sent[1]).toEqual(
        jasmine.objectContaining({
          medicationCatalogItemId: 'cat-1000',
          strengthConflictResolution: 'CHOOSE_OTHER_ITEM',
          strengthConflictName: 'Paracétamol 1 g',
          strengthConflictItemId: 'cat-500',
        }),
      );
    });

    it('picking the item of the alert itself is « use the item’s strength », never « another item »', () => {
      blockedWhileTheNameContradicts();
      component.resolveStrengthConflict(strengthCard.suggestions[1] as never);
      component.catalogOptions.set([tablet500 as never]);

      component.selectCatalogItem('cat-500');

      expect(component.form.medicationName).not.toBe('Paracétamol 1 g');
      expect(component.form.medicationCatalogItemId).toBe('cat-500');
      expect(component.form.strengthConflictResolution).toBe('USE_ITEM_STRENGTH');
      expect(component.form.strengthConflictName).toBe('Paracétamol 1 g');
      expect(toast.info).toHaveBeenCalled();
    });

    it('an item picked with no alert being answered says nothing of the strength alert', () => {
      component.openCreate();
      component.catalogOptions.set([tablet1000 as never]);

      component.selectCatalogItem('cat-1000');

      expect(component.form.strengthConflictResolution).toBeUndefined();
      expect(component.strengthAnswerPending()).toBeFalse();
    });

    it('answering the strength alert leaves another hard stop standing until the save has checked again', () => {
      const maximum = {
        summary: 'Dose au-dessus du maximum absolu',
        indicator: 'critical',
        hardStop: true,
        uuid: 'paediatric-dose:hard',
        source: { label: 'x' },
      };
      const host = blockedWhileTheNameContradicts([maximum]);

      host
        .querySelector<HTMLButtonElement>('[data-testid="cds-strength-use-item-strength"]')
        ?.click();
      fixture.detectChanges();

      // Only the strength alert went: the other hard stop is still shown and still blocks.
      expect(component.cdsAdvisories().map((card) => card.uuid)).toEqual(['paediatric-dose:hard']);
      expect(component.cdsCriticalBlocked()).toBeTrue();
      expect(host.querySelector('[data-testid="cds-strength-conflict"]')).toBeNull();
      expect(host.querySelector('[data-testid="cds-hard-stop"]')).not.toBeNull();
      expect(host.querySelector('[data-testid="cds-force-override"]')).toBeNull();
      expect(host.querySelector('[data-testid="cds-recheck-pending"]')).not.toBeNull();
    });

    it('answering the strength alert keeps a critical card and its override, and a warning without a block', () => {
      const critical = {
        summary: 'Interaction',
        indicator: 'critical',
        uuid: 'ddi:1',
        source: { label: 'x' },
      };
      const host = blockedWhileTheNameContradicts([critical]);
      component.resolveStrengthConflict(strengthCard.suggestions[2] as never);
      fixture.detectChanges();

      expect(component.cdsCriticalBlocked()).toBeTrue();
      expect(host.querySelector('[data-testid="cds-force-override"]')).not.toBeNull();

      const warning = {
        summary: 'Doublon',
        indicator: 'warning',
        uuid: 'dup:1',
        source: { label: 'x' },
      };
      const again = blockedWhileTheNameContradicts([warning]);
      component.resolveStrengthConflict(strengthCard.suggestions[2] as never);
      fixture.detectChanges();

      expect(component.cdsAdvisories().length).toBe(1);
      expect(component.cdsCriticalBlocked()).toBeFalse();
      expect(again.querySelector('[data-testid="cds-recheck-pending"]')).not.toBeNull();
    });

    it('« prescribe without a catalogue item » keeps the typed name; the save says so', () => {
      const host = blockedOnce();
      component.form.medicationCatalogItemId = 'cat-500';
      // QA R117-RT-G-4: the alert was raised on an item picked before the name was edited.
      component.form.pickedCatalogItemId = 'cat-500';

      host
        .querySelector<HTMLButtonElement>('[data-testid="cds-strength-without-catalogue-item"]')
        ?.click();
      fixture.detectChanges();

      // The explicit way to leave the item ends the pick too.
      expect(component.form.pickedCatalogItemId).toBeNull();
      expect(component.cdsCriticalBlocked()).toBeFalse();
      expect(host.querySelector('[data-testid="cds-strength-conflict"]')).toBeNull();
      expect(toast.info).toHaveBeenCalled();
      expect(sent.length).toBe(1);

      component.submitForm();
      expect(sent.length).toBe(2);
      expect(sent[1]).toEqual(
        jasmine.objectContaining({
          medicationName: 'Paracétamol 1 g',
          medicationCatalogItemId: null,
          strengthConflictResolution: 'WITHOUT_CATALOGUE_ITEM',
        }),
      );
      // Said once: the form no longer carries the answer after the save.
      expect(component.form.strengthConflictResolution).toBeUndefined();
    });

    it('a name typed again drops the answer, and the choice of another item with it', () => {
      blockedOnce();
      component.resolveStrengthConflict(strengthCard.suggestions[0] as never);
      component.onMedicationNameChange('Ibuprofène');
      expect(component.form.strengthConflictResolution).toBeUndefined();

      blockedOnce();
      component.resolveStrengthConflict(strengthCard.suggestions[1] as never);
      component.onMedicationNameChange('Ibuprofène');
      component.catalogOptions.set([tablet1000 as never]);
      component.selectCatalogItem('cat-1000');
      expect(component.choosingOtherItem()).toBeNull();
      expect(component.form.strengthConflictResolution).toBeUndefined();
    });

    it('the absolute-maximum hard stop keeps its own sentence and no way out', () => {
      const stop = {
        summary: 'Above',
        indicator: 'critical',
        hardStop: true,
        source: { label: 'x' },
      };
      prescriptionService.create.and.returnValue(
        throwError(
          () =>
            new HttpErrorResponse({ status: 400, error: { message: 'x', cdsAdvisories: [stop] } }),
        ),
      );
      component.openCreate();
      component.form = {
        ...component.form,
        medicationName: 'X',
        frequency: 'q6h',
        quantity: 1,
      } as never;
      component.submitForm();
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;

      expect(host.querySelector('[data-testid="cds-hard-stop"]')).not.toBeNull();
      expect(host.querySelector('[data-testid="cds-strength-ways-out"]')).toBeNull();
    });
  });

  // QA D1345 (round 30): a create the server accepted with an advisory
  // ("Doublon possible") left the dialog in create mode, so a second press of
  // Créer posted a duplicate order. The dialog now stays to show the cards,
  // locked, with Close as its only action.
  it('QA D1345: after a create with an advisory the dialog cannot create the order again', async () => {
    const duplicate = {
      summary: 'Doublon possible',
      indicator: 'warning',
      source: { label: 'HMS' },
    };
    prescriptionService.create.and.returnValue(
      of({ ...rx('rx-dup', 'DRAFT'), cdsAdvisories: [duplicate] } as PrescriptionResponse),
    );
    component.openCreate();
    component.form = {
      ...component.form,
      medicationName: 'Paracétamol 500 mg',
      frequency: 'q6h',
      quantity: 9,
    } as never;
    component.submitForm();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    expect(component.createdWithAdvisories()).toBeTrue();
    expect(host.querySelector('[data-testid="cds-advisories"]')?.textContent).toContain(
      'Doublon possible',
    );
    const hint = host.querySelector<HTMLElement>('[data-testid="rx-created-hint"]')!;
    expect(hint.hidden).withContext('the locked form says why').toBeFalse();
    expect(hint.textContent).toContain('PRESCRIPTIONS.CREATED_WITH_ADVISORIES');
    const fields = host.querySelector<HTMLFieldSetElement>('[data-testid="rx-form-fields"]')!;
    expect(fields.disabled).withContext('every field is locked').toBeTrue();
    const buttons = Array.from(host.querySelectorAll<HTMLButtonElement>('.modal-actions button'));
    expect(buttons.map((b) => b.getAttribute('data-testid'))).toEqual(['rx-created-close']);
    // QA R117-D-02: focus is on the alert itself (Close is the next stop), so it is in view.
    expect(document.activeElement?.getAttribute('data-testid')).toBe('cds-advisories');
    const label = document.activeElement?.getAttribute('aria-labelledby') ?? '';
    expect(host.querySelector(`#${label}`)?.textContent).toContain('CDS.SECTION_LABEL');

    // A second submit (a double press, Enter) never posts again.
    component.submitForm();
    expect(prescriptionService.create).toHaveBeenCalledTimes(1);

    buttons[0].click();
    fixture.detectChanges();
    expect(component.showModal()).toBeFalse();
    expect(component.createdWithAdvisories()).toBeFalse();
    component.openCreate();
    expect(component.createdWithAdvisories())
      .withContext('a new form is a create form again')
      .toBeFalse();
  });

  it('QA D1345: an edit with an advisory keeps its own Update (not a create, nothing to duplicate)', () => {
    const card = { summary: 'Interaction', indicator: 'info', source: { label: 'HMS' } };
    prescriptionService.update.and.returnValue(
      of({ ...rx('rx-1', 'DRAFT'), cdsAdvisories: [card] } as PrescriptionResponse),
    );
    component.openEdit(rx('rx-1', 'DRAFT'));
    component.form.quantity = 5;
    component.submitForm();
    expect(component.createdWithAdvisories()).toBeFalse();
  });

  // QA round 30 (user decision 2026-11-02) / QA D1378 (round 32): an order
  // the prescriber TICKS as needed states the minimum interval between two
  // doses; the field shows from the tick (never from the frequency text), is
  // refused on itself when blank, and is never sent on an order not ticked.
  describe('QA round 30 / D1378: the PRN tick and its minimum interval', () => {
    const host = () => fixture.nativeElement as HTMLElement;
    const field = () => host().querySelector<HTMLInputElement>('#rx-prnMinIntervalHours');
    const tick = () => host().querySelector<HTMLInputElement>('#rx-asNeeded');

    it('is asked of an order ticked as needed, refused blank, and sent with the tick', () => {
      prescriptionService.create.and.returnValue(of(rx('rx-prn', 'DRAFT')));
      component.openCreate();
      component.form = {
        ...component.form,
        medicationName: 'Paracétamol',
        quantity: 10,
        frequency: 'SOS',
      } as never;
      fixture.detectChanges();
      expect(tick()).withContext('the explicit tick').not.toBeNull();
      expect(tick()!.getAttribute('data-server-field')).toBe('asNeeded');
      expect(field()).withContext('no field from the text alone, even "SOS"').toBeNull();
      component.onAsNeededChange(true);
      fixture.detectChanges();
      expect(field()).not.toBeNull();

      component.submitForm();
      fixture.detectChanges();
      expect(prescriptionService.create).not.toHaveBeenCalled();
      expect(field()!.getAttribute('aria-invalid')).toBe('true');

      component.form.prnMinIntervalHours = 0;
      component.submitForm();
      expect(prescriptionService.create).not.toHaveBeenCalled();

      component.form.prnMinIntervalHours = 4;
      component.submitForm();
      expect(prescriptionService.create).toHaveBeenCalledTimes(1);
      expect(prescriptionService.create.calls.mostRecent().args[0]).toEqual(
        jasmine.objectContaining({ frequency: 'SOS', asNeeded: true, prnMinIntervalHours: 4 }),
      );
    });

    it('QA D1491: a new order states its frequency; an older order written with none stays editable', () => {
      prescriptionService.create.calls.reset();
      prescriptionService.update.calls.reset();
      prescriptionService.update.and.returnValue(of(rx('rx-old', 'DRAFT')));
      component.openCreate();
      fixture.detectChanges();
      expect(host().querySelector('label[for="rx-frequency"]')?.textContent).toContain('*');
      component.form = {
        ...component.form,
        medicationName: 'Amoxicilline',
        quantity: 3,
        frequency: '   ',
      } as never;
      component.submitForm();
      expect(prescriptionService.create).not.toHaveBeenCalled();
      expect(component['formError']()).toBe('PRESCRIPTIONS.FREQUENCY_REQUIRED');

      component.openEdit({ ...rx('rx-old', 'DRAFT'), frequency: undefined } as never);
      component.submitForm();
      expect(prescriptionService.update).withContext('as it was').toHaveBeenCalled();

      prescriptionService.update.calls.reset();
      component.openEdit({ ...rx('rx-old', 'DRAFT'), frequency: 'q6h' } as never);
      component.form.frequency = '';
      component.submitForm();
      expect(prescriptionService.update).withContext('emptied').not.toHaveBeenCalled();
    });

    it('QA D1406: ticking clears the refusal that asked for the tick, and so does a new frequency', () => {
      prescriptionService.create.and.returnValue(
        throwError(() => ({
          status: 400,
          error: { message: 'Cette fréquence se lit « si besoin ».' },
        })),
      );
      component.openCreate();
      component.form = {
        ...component.form,
        medicationName: 'Paracétamol',
        quantity: 10,
        frequency: 'SOS',
      } as never;
      component.submitForm();
      expect(component['formError']()).toContain('si besoin');

      component.onAsNeededChange(true);
      expect(component['formError']()).withContext('the tick answers it').toBe('');

      component['formError'].set('old refusal');
      component.onFrequencyChange('q6h');
      expect(component.form.frequency).toBe('q6h');
      expect(component['formError']()).withContext('a new frequency answers it').toBe('');
    });

    it('QA D1391 / D1395: the hint under the frequency says what the server will answer', () => {
      component.openCreate();
      component.form.frequency = 'q6h';
      expect(component.frequencyHintKey()).toBeNull();
      component.form.frequency = 'TPI-SP';
      expect(component.frequencyHintKey()).withContext('D1391: a regimen is a schedule').toBeNull();
      component.form.frequency = 'pour douleur';
      expect(component.frequencyHintKey()).toBe('PRESCRIPTIONS.FREQUENCY_READS_AS_NEEDED');
      component.form.frequency = 'max 4/j';
      expect(component.frequencyHintKey()).toBe('PRESCRIPTIONS.FREQUENCY_UNREADABLE');
      component.form.asNeeded = true;
      expect(component.frequencyHintKey()).withContext('ticked: nothing to say').toBeNull();
    });

    describe('QA D1419 / D1440: a wording the MAR cannot schedule is a question', () => {
      const asked = {
        status: 400,
        error: {
          message: 'Cette formulation ne peut pas être planifiée',
          fieldErrors: { frequencyConfirmed: 'Cette formulation ne peut pas être planifiée' },
        },
      };

      function submit(frequency: string): void {
        component.openCreate();
        component.form = {
          ...component.form,
          medicationName: 'Fansidar',
          quantity: 3,
          frequency,
        } as never;
        component.submitForm();
        fixture.detectChanges();
      }

      it('the first refusal shows the box, in one place, and the answer creates the order', () => {
        prescriptionService.create.and.returnValue(throwError(() => asked));
        const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;
        toast.error.calls.reset();
        submit('SP + AQ');

        const el = fixture.nativeElement as HTMLElement;
        const box = el.querySelector<HTMLInputElement>('[data-testid="rx-frequency-confirmed"]');
        expect(box).withContext('the box appears on the refusal').not.toBeNull();
        expect(box?.getAttribute('data-server-field')).toBe('frequencyConfirmed');
        expect(
          prescriptionService.create.calls.mostRecent().args[0].frequencyConfirmed,
        ).toBeFalse();
        // One clear message, at the field: no hint, no banner, no toast over Create.
        expect(el.querySelector('[data-testid="rx-frequency-hint"]')).toBeNull();
        expect(el.querySelector('[data-testid="rx-form-error"]')).toBeNull();
        expect(toast.error).not.toHaveBeenCalled();

        prescriptionService.create.and.returnValue(of(rx('rx-sp', 'DRAFT')));
        component.form.frequencyConfirmed = true;
        component.submitForm();
        const sent = prescriptionService.create.calls.mostRecent().args[0];
        expect(sent.frequencyConfirmed).toBeTrue();
        expect(sent.asNeeded).withContext('never nudged into as-needed').toBeFalse();
      });

      it('a new wording drops the question and its answer', () => {
        prescriptionService.create.and.returnValue(throwError(() => asked));
        submit('SP + AQ');
        component.form.frequencyConfirmed = true;
        component.onFrequencyChange('q6h');
        fixture.detectChanges();
        expect(component.frequencyConfirmAsked()).toBeFalse();
        expect(component.form.frequencyConfirmed).toBeFalse();
      });

      it('a condition is refused on the tick, with no box and one message', () => {
        prescriptionService.create.and.returnValue(
          throwError(() => ({
            status: 400,
            error: { message: 'si besoin', fieldErrors: { asNeeded: 'si besoin' } },
          })),
        );
        const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;
        toast.error.calls.reset();
        submit('pour douleur');
        const el = fixture.nativeElement as HTMLElement;
        expect(el.querySelector('[data-testid="rx-frequency-confirmed"]')).toBeNull();
        expect(el.querySelector('[data-testid="rx-frequency-hint"]')).toBeNull();
        expect(el.querySelector('[data-testid="rx-form-error"]')).toBeNull();
        expect(toast.error).not.toHaveBeenCalled();
      });

      it('a refusal naming the question and another field still shows the box', () => {
        prescriptionService.create.and.returnValue(
          throwError(() => ({
            status: 400,
            error: {
              message: 'both',
              fieldErrors: { frequencyConfirmed: 'asked', dosage: 'dose' },
            },
          })),
        );
        submit('SP + AQ');
        expect(component.frequencyConfirmAsked()).toBeTrue();
        expect(component['formError']()).toBe('both');
      });

      it('a refusal that names another field keeps its banner', () => {
        prescriptionService.create.and.returnValue(
          throwError(() => ({
            status: 400,
            error: { message: 'dose', fieldErrors: { dosage: 'dose' } },
          })),
        );
        submit('q6h');
        expect(component['formError']()).toBe('dose');
      });
    });

    it('QA D1391: unticking an order is told about its frequency, which the server now judges', () => {
      component.openEdit({ ...rx('rx-old', 'DRAFT'), frequency: 'si douleur', asNeeded: true });
      component.onAsNeededChange(false);
      expect(component.frequencyHintKey()).toBe('PRESCRIPTIONS.FREQUENCY_READS_AS_NEEDED');
    });

    it('QA D1391: an edit is not told about the frequency the order already carries', () => {
      component.openEdit({ ...rx('rx-old', 'DRAFT'), frequency: 'SOS' });
      expect(component.frequencyHintKey()).toBeNull();
      component.form.frequency = 'pour douleur';
      expect(component.frequencyHintKey()).toBe('PRESCRIPTIONS.FREQUENCY_READS_AS_NEEDED');
    });

    it('unticking hides the field and sends no interval, the tick false', () => {
      prescriptionService.create.and.returnValue(of(rx('rx-tid', 'DRAFT')));
      component.openCreate();
      component.form = {
        ...component.form,
        medicationName: 'Amoxicilline',
        quantity: 21,
        frequency: '3 fois par jour',
      } as never;
      component.onAsNeededChange(true);
      component.form.prnMinIntervalHours = 6;
      component.onAsNeededChange(false);
      fixture.detectChanges();
      expect(field()).toBeNull();
      component.submitForm();
      const sent = prescriptionService.create.calls.mostRecent().args[0];
      expect(sent.prnMinIntervalHours).toBeNull();
      expect(sent.asNeeded).toBeFalse();
    });

    it('an edit opens with the tick and the interval the order carries', () => {
      component.openEdit({
        ...rx('rx-1', 'DRAFT'),
        frequency: 'PRN',
        asNeeded: true,
        prnMinIntervalHours: 8,
      });
      expect(component.form.prnMinIntervalHours).toBe(8);
      expect(component.form.asNeeded).toBeTrue();
      expect(component.prnIntervalShown()).toBeTrue();
      component.openEdit({ ...rx('rx-2', 'DRAFT'), frequency: 'SOS' });
      expect(component.form.asNeeded).toBeFalse();
      expect(component.prnIntervalShown()).toBeFalse();
    });
  });

  it('a non-403 failure without a body falls back to the generic sign failure', () => {
    const translate = TestBed.inject(TranslateService);
    spyOn(translate, 'instant').and.callFake(((key: string) => `t:${key}`) as never);
    prescriptionService.sign.and.returnValue(
      throwError(() => ({ status: 500, message: 'Http failure response', error: null }) as unknown),
    );

    component.signPrescription(rx('rx-1', 'DRAFT'));

    expect(toast.error).toHaveBeenCalledWith('t:PRESCRIPTIONS.TOAST.SIGN_FAILED');
  });

  it('QA D1142: a refused signature re-reads the order, so an infant order newly awaiting its dose review offers the review', () => {
    const legacy = { ...rx('rx-infant', 'DRAFT'), pediatricDoseReviewRequired: false };
    component.prescriptions.set([legacy as PrescriptionResponse]);
    prescriptionService.sign.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { message: 'Enregistrez la revue de dose avant de signer.' },
          }),
      ),
    );
    prescriptionService.getById.and.returnValue(
      of({ ...legacy, pediatricDoseReviewRequired: true } as PrescriptionResponse),
    );

    component.signPrescription(legacy as PrescriptionResponse);

    expect(prescriptionService.getById).toHaveBeenCalledWith('rx-infant');
    const row = component.prescriptions().find((r) => r.id === 'rx-infant')!;
    expect(component.awaitsDoseReview(row)).toBeTrue();
  });

  it('QA D1142: a refusal that is not a business rule (403) leaves the list as it was', () => {
    prescriptionService.sign.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 403, error: { message: 'Accès refusé' } })),
    );
    component.signPrescription(rx('rx-2', 'DRAFT'));
    expect(prescriptionService.getById).not.toHaveBeenCalled();
  });
});

/**
 * Pharmacist verification (Tier 2 item 33).
 *
 * The check that stands between a prescriber and a nurse giving a controlled
 * drug. The backend owns the rule; these guard the surface — that the action
 * is offered exactly when the endpoint would accept it, that the refusals a
 * pharmacist needs to read are not collapsed into a generic string, and that
 * the optional note actually reaches the wire rather than being a field
 * nothing sends.
 */
describe('PrescriptionsComponent — pharmacist verification', () => {
  let fixture: ComponentFixture<PrescriptionsComponent>;
  let component: PrescriptionsComponent;
  let prescriptionService: jasmine.SpyObj<PrescriptionService>;
  let toast: jasmine.SpyObj<ToastService>;
  let activeRoles: string[];

  function rx(id: string, status: string, extra: Partial<PrescriptionResponse> = {}) {
    return { id, status, ...extra } as PrescriptionResponse;
  }

  /** In scope for the gate, signed, and nobody has verified it yet. */
  function verifiable(id = 'rx-1'): PrescriptionResponse {
    return rx(id, 'SIGNED', { requiresPharmacistVerification: true });
  }

  beforeEach(async () => {
    activeRoles = ['ROLE_PHARMACIST'];

    prescriptionService = jasmine.createSpyObj<PrescriptionService>('PrescriptionService', [
      'list',
      'page',
      'pharmacistVerify',
      'recordPediatricDoseReview',
    ]);
    pageFromList(prescriptionService);
    prescriptionService.list.and.returnValue(of([]));
    prescriptionService.pharmacistVerify.and.returnValue(of(verifiable()));
    prescriptionService.recordPediatricDoseReview.and.returnValue(of(verifiable()));

    const staffService = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staffService.list.and.returnValue(of([]));

    const patientService = jasmine.createSpyObj<PatientService>('PatientService', ['list']);
    patientService.list.and.returnValue(of([]));

    const communityPharmacyService = jasmine.createSpyObj<CommunityPharmacyService>(
      'CommunityPharmacyService',
      ['list'],
    );
    communityPharmacyService.list.and.returnValue(of([]));

    const scopeUrl = jasmine.createSpyObj<HospitalScopeUrlService>('HospitalScopeUrlService', [
      'applyUrlScopeSync',
    ]);

    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);

    await TestBed.configureTestingModule({
      imports: [PrescriptionsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PrescriptionService, useValue: prescriptionService },
        { provide: StaffService, useValue: staffService },
        { provide: PatientService, useValue: patientService },
        { provide: CommunityPharmacyService, useValue: communityPharmacyService },
        { provide: HospitalScopeUrlService, useValue: scopeUrl },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: signal(false),
            globalView: signal(false),
            activeHospitalId: 'h-1',
            effectiveHospitalIdForRequest: signal('h-1'),
            // Mirrors the real service: the caller's active role decides.
            hasAnyActiveRole: (roles: string[]) => roles.some((r) => activeRoles.includes(r)),
            get activeRoles() {
              return activeRoles;
            },
            // As the real service does: a single active role is pinned only
            // when the account holds exactly one.
            get activeRole() {
              return activeRoles.length === 1 ? activeRoles[0] : null;
            },
          },
        },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { queryParamMap: convertToParamMap({}) },
            queryParamMap: of(convertToParamMap({})),
          },
        },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(PrescriptionsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('QA D427: a pharmacist is offered no New, Edit or Delete, which the API refuses', () => {
    prescriptionService.list.and.returnValue(of([verifiable()]));
    component.ngOnInit();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('.page-actions .btn-primary')).toBeNull();
    expect(host.querySelector('.edit-link')).toBeNull();
    expect(host.querySelector('.delete-link')).toBeNull();
  });

  for (const role of ['ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_HOSPITAL_ADMIN']) {
    it(`QA D670: ${role} is not offered Edit on a doctor's signed prescription`, () => {
      activeRoles = [role];
      prescriptionService.list.and.returnValue(
        of([rx('eda77c51', 'SIGNED', { staffId: 'staff-doctor-a' })]),
      );
      component.ngOnInit();
      fixture.detectChanges();
      expect((fixture.nativeElement as HTMLElement).querySelector('.edit-link')).toBeNull();
    });
  }

  for (const role of ['ROLE_DOCTOR']) {
    it(`QA D670: ${role} is offered the withdrawal of another prescriber's signed order`, () => {
      activeRoles = [role];
      prescriptionService.list.and.returnValue(
        of([rx('eda77c51', 'SIGNED', { staffId: 'staff-doctor-a' })]),
      );
      component.ngOnInit();
      fixture.detectChanges();
      expect((fixture.nativeElement as HTMLElement).querySelector('.edit-link')).not.toBeNull();
    });
  }

  it('QA D660: a doctor is offered no Edit on a withdrawn prescription', () => {
    activeRoles = ['ROLE_DOCTOR'];
    prescriptionService.list.and.returnValue(
      of([rx('eda77c51', 'DISCONTINUED', { staffId: 'staff-doctor-a' })]),
    );
    component.ngOnInit();
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).querySelector('.edit-link')).toBeNull();
  });

  it('offers verification only for an in-scope prescription that reached SIGNED', () => {
    expect(component.canPharmacistVerify(verifiable())).toBeTrue();
    expect(
      component.canPharmacistVerify(
        rx('b', 'TRANSMITTED', { requiresPharmacistVerification: true }),
      ),
    ).toBeTrue();

    // Out of scope entirely — everything else administers as before.
    expect(component.canPharmacistVerify(rx('c', 'SIGNED'))).toBeFalse();

    // A draft is still freely rewritable, and the edit would clear the stamp
    // the moment it happened.
    expect(
      component.canPharmacistVerify(rx('d', 'DRAFT', { requiresPharmacistVerification: true })),
    ).toBeFalse();

    // Already verified — the backend refuses a second verification.
    expect(
      component.canPharmacistVerify(
        rx('e', 'SIGNED', {
          requiresPharmacistVerification: true,
          pharmacistVerifiedAt: '2026-08-26T09:00:00',
        }),
      ),
    ).toBeFalse();
  });

  it('does not offer verification to a role the endpoint would reject', () => {
    activeRoles = ['ROLE_DOCTOR'];
    expect(component.canPharmacistVerify(verifiable())).toBeFalse();

    activeRoles = ['ROLE_NURSE'];
    expect(component.canPharmacistVerify(verifiable())).toBeFalse();

    // The seeded pharmacy-verifier role is on the backend endpoint and must
    // reach the action here too — it is the role that exists to do this job.
    activeRoles = ['ROLE_PHARMACY_VERIFIER'];
    expect(component.canPharmacistVerify(verifiable())).toBeTrue();
  });

  it('renders the verify button only on verifiable rows', () => {
    component.filtered.set([verifiable('rx-1'), rx('rx-2', 'SIGNED')]);
    fixture.detectChanges();

    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-pharmacist-verify-rx-1"]'),
    ).not.toBeNull();
    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-pharmacist-verify-rx-2"]'),
    ).toBeNull();
  });

  it('sends the optional note to the ceremony endpoint and reloads', () => {
    component.openVerifyModal(verifiable());
    component.verifyNote = 'Dose confirmed against the ward protocol.';

    component.submitPharmacistVerify();

    expect(prescriptionService.pharmacistVerify).toHaveBeenCalledWith(
      'rx-1',
      'Dose confirmed against the ward protocol.',
    );
    expect(toast.success).toHaveBeenCalled();
    expect(component.showVerifyModal()).toBeFalse();
    expect(component.verifying()).toBeFalse();
  });

  it('Policy 4: an allergy hold shows the card and who was notified, and sends no reason of its own', () => {
    const refusal = {
      status: 400,
      error: {
        field: 'allergyPrescriberReview',
        message: 'Allergy conflict awaiting prescriber review. Allergy alert Notified: Awa Traore.',
        cdsAdvisories: [
          {
            summary: 'Allergy alert',
            indicator: 'critical',
            source: { label: 'HMS' },
            exceptionKey: 'allergy:tok',
          },
        ],
      },
    };
    prescriptionService.pharmacistVerify.and.returnValue(throwError(() => refusal as unknown));

    component.openVerifyModal(verifiable());
    component.submitPharmacistVerify();

    expect(component.allergyHold()?.why).toContain('Notified: Awa Traore');
    expect(component.allergyHold()?.cards.length).toBe(1);
    expect(toast.error).not.toHaveBeenCalled();
    // Nothing on the component sends a staff reason: the only release is the prescriber's review.
    expect((component as unknown as Record<string, unknown>)['confirmAllergyAck']).toBeUndefined();
    expect(prescriptionService.pharmacistVerify).toHaveBeenCalledTimes(1);
  });

  it('Policy 4: the review action is offered on a signed order of this hospital to the prescriber roles only', () => {
    const signed = verifiable();
    // A pharmacist is never a reviewer by role (the server checks prescribing authority).
    expect(component.canReviewAllergy(signed)).toBeFalse();
    expect(component.canReviewAllergy({ ...signed, status: 'DRAFT' })).toBeFalse();
    expect(component.canReviewAllergy({ ...signed, status: 'CANCELLED' })).toBeFalse();
  });

  it('QA D2264: the allergy review is offered on an allergy override or a conflict the server finds, never on a dose exception', () => {
    activeRoles = ['ROLE_DOCTOR'];
    const conflict = jasmine.createSpy('getAllergyConflict');
    (prescriptionService as unknown as Record<string, unknown>)['getAllergyConflict'] = conflict;
    const dose = rx('rx-dose', 'SIGNED', { allergyOverride: false, overrideReason: 'dose' });
    const allergy = rx('rx-allergy', 'SIGNED', { allergyOverride: true, overrideReason: 'known' });
    const later = rx('rx-later', 'SIGNED', { allergyOverride: false });

    conflict.and.returnValue(of({ conflict: false, cards: [], reviewCurrent: false }));
    component.viewDetail(dose);
    expect(component.canReviewAllergy(dose)).toBeFalse();

    expect(component.canReviewAllergy(allergy)).toBeTrue();

    conflict.and.returnValue(of({ conflict: true, cards: [], reviewCurrent: false }));
    component.viewDetail(later);
    expect(component.canReviewAllergy(later)).toBeTrue();
  });

  it('surfaces the backend refusal verbatim rather than a generic failure', () => {
    // "A prescription cannot be verified by the clinician who prescribed it"
    // tells a pharmacist to fetch a colleague; "Verification failed" does not.
    const message = 'A prescription cannot be verified by the clinician who prescribed it.';
    prescriptionService.pharmacistVerify.and.returnValue(
      throwError(() => ({ error: { message } }) as unknown),
    );

    component.openVerifyModal(verifiable());
    component.submitPharmacistVerify();

    expect(toast.error).toHaveBeenCalledWith(message);
    // The modal stays open on failure — closing it would discard a note the
    // pharmacist may want to keep while they resolve the refusal.
    expect(component.showVerifyModal()).toBeTrue();
    expect(component.verifying()).toBeFalse();
  });

  /* ── QA D1096: the paediatric dose review ─────────────────────────── */

  function awaitingReview(id = 'rx-neo'): PrescriptionResponse {
    return rx(id, 'PENDING_SIGNATURE', {
      pediatricDoseReviewRequired: true,
      staffId: 'staff-prescriber',
    });
  }

  it('QA D1096: a pharmacist and a physician are offered the dose review; a nurse is not', () => {
    expect(component.canRecordDoseReview(awaitingReview())).toBeTrue();
    activeRoles = ['ROLE_DOCTOR'];
    expect(component.canRecordDoseReview(awaitingReview())).toBeTrue();
    activeRoles = ['ROLE_NURSE'];
    expect(component.canRecordDoseReview(awaitingReview())).toBeFalse();
    activeRoles = ['ROLE_PHARMACIST'];
    expect(
      component.canRecordDoseReview(
        rx('done', 'PENDING_SIGNATURE', {
          pediatricDoseReviewRequired: true,
          pediatricDoseReviewedAt: '2026-10-31T10:00:00',
        }),
      ),
    ).toBeFalse();
    expect(
      component.canRecordDoseReview(rx('gone', 'CANCELLED', { pediatricDoseReviewRequired: true })),
    ).toBeFalse();
  });

  it('QA r126 A-02: the dose review and the verification name the patient and show the age and weight band', () => {
    const storyboard = TestBed.inject(StoryboardService);
    const chart = spyOn(storyboard, 'getStoryboard').and.returnValue(
      of({
        patient: { id: 'pat-1', ageYears: 4, latestWeightKg: null },
        allergies: [],
      } as unknown as PatientStoryboard),
    );
    const strip = spyOn(storyboard, 'getDispenseStrip').and.returnValue(
      of({
        patient: { id: 'pat-1', ageYears: 4, latestWeightKg: 16.5 },
        allergies: [],
        allergiesWithheld: false,
      } as unknown as PatientSafetySummary),
    );
    const host = fixture.nativeElement as HTMLElement;
    const child = { patientId: 'pat-1', patientFullName: 'Enfant Fictif' };

    // A pharmacist reads the chart's own header: here the child has no weight on file, and it says so.
    component.openDoseReview({ ...awaitingReview(), ...child });
    fixture.detectChanges();
    const review = host.querySelector('[data-testid="rx-dose-review-modal"]') as HTMLElement;
    expect(review.querySelector('[data-testid="rx-dose-review-patient"]')?.textContent).toContain(
      'Enfant Fictif',
    );
    expect(review.querySelector('[data-testid="patient-safety-age"]')).not.toBeNull();
    expect(review.querySelector('[data-testid="patient-safety-weight"]')?.textContent).toContain(
      'PATIENT_SAFETY.NOT_WEIGHED',
    );
    expect(chart).toHaveBeenCalledWith('pat-1', undefined);
    expect(strip).not.toHaveBeenCalled();
    component.closeDoseReview();
    fixture.detectChanges();

    // The pharmacy verifier is refused the chart: the order's own strip, never the storyboard.
    chart.calls.reset();
    activeRoles = ['ROLE_PHARMACY_VERIFIER'];
    component.openDoseReview({ ...awaitingReview(), ...child });
    fixture.detectChanges();
    expect(strip).toHaveBeenCalledWith('rx-neo', 'pat-1');
    expect(chart).not.toHaveBeenCalled();
    expect(
      host.querySelector(
        '[data-testid="rx-dose-review-modal"] [data-testid="patient-safety-weight"]',
      )?.textContent,
    ).toContain('PATIENT_SAFETY.WEIGHT_KG');
    component.closeDoseReview();

    // The same band on the pharmacist's verification of a signed order.
    strip.calls.reset();
    component.openVerifyModal({ ...verifiable(), ...child });
    fixture.detectChanges();
    const verify = host.querySelector('[data-testid="rx-verify-modal"]') as HTMLElement;
    expect(verify.querySelector('[data-testid="rx-verify-patient"]')?.textContent).toContain(
      'Enfant Fictif',
    );
    expect(verify.querySelector('[data-testid="patient-safety-header"]')).not.toBeNull();
    expect(strip).toHaveBeenCalledWith('rx-1', 'pat-1');
  });

  it('QA D1096: the row says the review is due and offers the action', () => {
    component.filtered.set([awaitingReview('rx-neo'), rx('rx-plain', 'PENDING_SIGNATURE')]);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="rx-dose-review-due-rx-neo"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="rx-dose-review-rx-neo"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="rx-dose-review-rx-plain"]')).toBeNull();
  });

  it('QA D1096: a missing reason is said in the dialog, the button stays usable, nothing is sent', () => {
    component.openDoseReview(awaitingReview());
    fixture.detectChanges();
    const submit = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="rx-dose-review-submit"]',
    ) as HTMLButtonElement;
    expect(submit.disabled).toBeFalse();
    submit.click();
    fixture.detectChanges();
    expect(prescriptionService.recordPediatricDoseReview).not.toHaveBeenCalled();
    // QA D1143: the message is said once, under the reason box (it was also
    // repeated in the dialog-level alert).
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('#rx-dose-review-reason-invalid-msg')).not.toBeNull();
    expect(host.querySelector('[data-testid="rx-dose-review-error"]')).toBeNull();
    const dialog = host.querySelector('[data-testid="rx-dose-review-modal"]') as HTMLElement;
    expect(dialog.querySelectorAll('[role="alert"]').length).toBe(1);
    // ... and the label sits above its box (the field is stacked, not inline).
    const label = host.querySelector('label[for="rx-dose-review-reason"]');
    expect(label?.parentElement?.classList).toContain('form-field--stacked');
  });

  it('QA D1096: the review is sent with its reason; a refusal stays in the dialog', () => {
    component.openDoseReview(awaitingReview());
    component.doseReviewReason = 'Neonatal dose checked: 10 mg/kg q6h';
    component.submitDoseReview();
    expect(prescriptionService.recordPediatricDoseReview).toHaveBeenCalledWith(
      'rx-neo',
      'Neonatal dose checked: 10 mg/kg q6h',
    );
    expect(component.doseReviewTarget()).toBeNull();

    const message =
      'The prescriber cannot review their own order: ask a pharmacist or another physician.';
    prescriptionService.recordPediatricDoseReview.and.returnValue(
      throwError(() => ({ error: { message } }) as unknown),
    );
    component.openDoseReview(awaitingReview());
    component.doseReviewReason = 'ok';
    component.submitDoseReview();
    expect(component.doseReviewError()).toBe(message);
    expect(component.doseReviewTarget()).not.toBeNull();
  });

  /* ── QA D1101: the override reason is shown again ─────────────────── */

  it('QA D1101: the detail and the verification dialog show why the alert was passed', () => {
    const overridden = rx('rx-over', 'SIGNED', {
      requiresPharmacistVerification: true,
      overrideReason: 'Severe malaria, dose confirmed with the paediatrician',
      allergyOverride: false,
    });
    component.selectedPrescription.set(overridden);
    fixture.detectChanges();
    const detail = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="rx-override-reason"]',
    ) as HTMLElement;
    expect(detail.textContent).toContain('Severe malaria, dose confirmed with the paediatrician');
    expect(detail.textContent).toContain('PRESCRIPTIONS.OVERRIDE.CDS_REASON');

    component.selectedPrescription.set(null);
    component.openVerifyModal(overridden);
    fixture.detectChanges();
    const inDialog = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="rx-verify-override-reason"]',
    ) as HTMLElement;
    expect(inDialog.textContent).toContain('Severe malaria');
  });

  it('QA R101-02: the verification dialog shows the route, and the warning when the form cannot be given by it', () => {
    const mismatched = rx('rx-route', 'SIGNED', {
      requiresPharmacistVerification: true,
      route: 'PO',
      routeFormMismatch: true,
    });
    component.openVerifyModal(mismatched);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="rx-verify-route"]')?.textContent).toContain(
      'PRESCRIPTIONS.ROUTE',
    );
    expect(host.querySelector('[data-testid="rx-verify-route-mismatch"]')).not.toBeNull();

    component.closeVerifyModal();
    component.openVerifyModal(
      rx('rx-ok', 'SIGNED', { requiresPharmacistVerification: true, route: 'IV' }),
    );
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="rx-verify-route"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="rx-verify-route-mismatch"]')).toBeNull();
  });

  it('the verification dialog says when the strength was not confirmed', () => {
    const host = fixture.nativeElement as HTMLElement;
    // A name and a catalogue item that state two strengths.
    component.openVerifyModal(
      rx('rx-conflict', 'SIGNED', {
        requiresPharmacistVerification: true,
        medicationCatalogItemId: 'cat-500',
        strengthInName: '1 000 mg',
        strengthOfCatalogItem: '500 mg',
      }),
    );
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="rx-verify-strength-conflict"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="rx-verify-no-catalogue-item"]')).toBeNull();

    // An order written without a catalogue item.
    component.closeVerifyModal();
    component.openVerifyModal(rx('rx-free', 'SIGNED', { requiresPharmacistVerification: true }));
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="rx-verify-no-catalogue-item"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="rx-verify-strength-conflict"]')).toBeNull();

    // An order linked to its item, name and item in agreement: neither.
    component.closeVerifyModal();
    component.openVerifyModal(
      rx('rx-ok', 'SIGNED', {
        requiresPharmacistVerification: true,
        medicationCatalogItemId: 'cat-500',
      }),
    );
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="rx-verify-no-catalogue-item"]')).toBeNull();
    expect(host.querySelector('[data-testid="rx-verify-strength-conflict"]')).toBeNull();
  });

  it('renders the verification state in the detail panel, pending included', () => {
    component.selectedPrescription.set(verifiable());
    fixture.detectChanges();

    const field = fixture.nativeElement.querySelector(
      '[data-testid="rx-pharmacist-verification"]',
    ) as HTMLElement;
    expect(field)
      .withContext('a nurse needs to see PENDING — it is the state that refuses the dose')
      .not.toBeNull();
  });
});
/**
 * Gaps G7, G10 and G11 — what the prescriber can see once the pharmacy has
 * the order.
 *
 * All three were the same defect wearing three hats: wave 1 gave the backend a
 * hospital→pharmacy round trip, and the prescriber's screen kept rendering the
 * four statuses it knew in August. A refused prescription vanished from every
 * tab, the response's pharmacy columns were never read, and two endpoints that
 * admit DOCTOR had no client at all.
 */
describe('PrescriptionsComponent — prescriber pharmacy visibility (G7/G10/G11)', () => {
  let fixture: ComponentFixture<PrescriptionsComponent>;
  let component: PrescriptionsComponent;
  let pharmacyService: jasmine.SpyObj<PharmacyService>;
  let prescriptionServiceSpy: jasmine.SpyObj<PrescriptionService>;
  let staffServiceSpy: jasmine.SpyObj<StaffService>;

  function makeRx(over: Partial<PrescriptionResponse> = {}): PrescriptionResponse {
    return {
      id: 'rx-1',
      patientId: 'p-1',
      patientFullName: 'Ada Lovelace',
      patientEmail: 'ada@example.test',
      staffId: 's-1',
      staffFullName: 'Dr Grace Hopper',
      encounterId: 'e-1',
      hospitalId: 'h-1',
      medicationName: 'Amoxicillin',
      medicationDisplayName: 'Amoxicillin 500 mg',
      dosage: '500 mg',
      frequency: 'BD',
      duration: '7 days',
      notes: '',
      status: 'SIGNED',
      createdAt: '2026-09-01T10:00:00',
      updatedAt: '2026-09-01T10:00:00',
      ...over,
    };
  }

  function makeDispense(over: Partial<DispenseResponse> = {}): DispenseResponse {
    return {
      id: 'd-1',
      prescriptionId: 'rx-1',
      patientId: 'p-1',
      pharmacyId: 'ph-1',
      dispensedBy: 'u-1',
      medicationName: 'Amoxicillin',
      quantityRequested: 30,
      quantityDispensed: 30,
      unit: 'tablets',
      substitution: false,
      status: 'COMPLETED',
      dispensedAt: '2026-09-02T09:00:00',
      createdAt: '2026-09-02T09:00:00',
      updatedAt: '2026-09-02T09:00:00',
      ...over,
    };
  }

  function makeRouting(over: Partial<RoutingDecisionResponse> = {}): RoutingDecisionResponse {
    return {
      id: 'rd-1',
      prescriptionId: 'rx-1',
      routingType: 'PARTNER',
      decidedByUserId: 'u-1',
      patientId: 'p-1',
      status: 'PENDING',
      decidedAt: '2026-09-02T08:00:00',
      createdAt: '2026-09-02T08:00:00',
      updatedAt: '2026-09-02T08:00:00',
      ...over,
    };
  }

  function page<T>(content: T[], totalElements = content.length): ApiResponse<Page<T>> {
    return {
      data: { content, totalElements, totalPages: 1, size: 20, number: 0 },
    };
  }

  interface SetupOptions {
    list?: PrescriptionResponse[];
    /** The whole list read, when it must fail or arrive late; overrides `list`. */
    list$?: Observable<PrescriptionResponse[]>;
    roles?: string[];
    superAdmin?: boolean;
    globalView?: boolean;
    dispenses?: Observable<ApiResponse<Page<DispenseResponse>>>;
    routings?: Observable<ApiResponse<Page<RoutingDecisionResponse>>>;
  }

  async function setup(opts: SetupOptions = {}): Promise<void> {
    const roles = opts.roles ?? ['ROLE_DOCTOR'];

    const prescriptionService = jasmine.createSpyObj<PrescriptionService>('PrescriptionService', [
      'list',
      'page',
      'getAllergyConflict',
    ]);
    pageFromList(prescriptionService);
    // QA D2264: opening a doctor's detail asks whether the order meets an allergy conflict now.
    prescriptionService.getAllergyConflict.and.returnValue(
      of({ conflict: false, cards: [], reviewCurrent: false }),
    );
    // QA D1347: `list` reads EVERY page (its own spec proves that), so the
    // page asks for it once, unfiltered.
    prescriptionService.list.and.callFake(() => opts.list$ ?? of(opts.list ?? []));

    prescriptionServiceSpy = prescriptionService;

    const staffService = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staffService.list.and.returnValue(of([]));
    staffServiceSpy = staffService;

    const patientService = jasmine.createSpyObj<PatientService>('PatientService', ['list']);
    patientService.list.and.returnValue(of([]));

    const communityPharmacyService = jasmine.createSpyObj<CommunityPharmacyService>(
      'CommunityPharmacyService',
      ['list'],
    );
    communityPharmacyService.list.and.returnValue(of([]));

    pharmacyService = jasmine.createSpyObj<PharmacyService>('PharmacyService', [
      'listDispensesByPrescription',
      'listRoutingDecisionsByPrescription',
    ]);
    pharmacyService.listDispensesByPrescription.and.returnValue(opts.dispenses ?? of(page([])));
    pharmacyService.listRoutingDecisionsByPrescription.and.returnValue(
      opts.routings ?? of(page([])),
    );

    const scopeUrl = jasmine.createSpyObj<HospitalScopeUrlService>('HospitalScopeUrlService', [
      'applyUrlScopeSync',
    ]);

    await TestBed.configureTestingModule({
      imports: [PrescriptionsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PrescriptionService, useValue: prescriptionService },
        { provide: StaffService, useValue: staffService },
        { provide: PatientService, useValue: patientService },
        { provide: CommunityPharmacyService, useValue: communityPharmacyService },
        { provide: PharmacyService, useValue: pharmacyService },
        { provide: HospitalScopeUrlService, useValue: scopeUrl },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: signal(opts.superAdmin ?? false),
            globalView: signal(opts.globalView ?? false),
            activeHospitalId: opts.globalView ? null : 'h-1',
            effectiveHospitalIdForRequest: signal(opts.globalView ? null : 'h-1'),
            // Mirrors RoleContextService.hasAnyActiveRole: when an active
            // role is set, only THAT role counts. A stub answering off the
            // whole held set makes every active-role gate on this page
            // permissive, and untestable.
            hasAnyActiveRole: (wanted: string[]) => {
              const active = roles.length === 1 ? roles[0] : null;
              return active ? wanted.includes(active) : wanted.some((r) => roles.includes(r));
            },
            get activeRoles() {
              return roles;
            },
            get activeRole() {
              return roles.length === 1 ? roles[0] : null;
            },
          },
        },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { queryParamMap: convertToParamMap({}) },
            queryParamMap: of(convertToParamMap({})),
          },
        },
      ],
    }).compileComponents();

    // The interpolating keys in this block, loaded for real so the assertions
    // below test the PARAMETER NAMES too: ngx-translate renders a missing key
    // as the key itself, which would pass either way.
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation(
      'en',
      {
        PRESCRIPTIONS: {
          PHARMACY: { AT: 'at {{pharmacy}}' },
          QUANTITY_VALUE: '{{value}} {{unit}}',
          REFILLS_VALUE: '{{remaining}} of {{allowed}} remaining',
        },
      },
      true,
    );
    translate.use('en');

    fixture = TestBed.createComponent(PrescriptionsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  function el(selector: string): HTMLElement | null {
    return fixture.nativeElement.querySelector(selector) as HTMLElement | null;
  }

  /* ── G10: no status falls outside every tab ────────────────────── */

  it('explains why signed prescription totals differ from the dispensing queue', async () => {
    await setup({ list: [makeRx({ status: 'SIGNED' })] });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', enLabels, true);
    fixture.detectChanges();
    expect(component.countInTab('inPharmacy')).toBe(1);
    expect(el('[data-testid="rx-queue-difference"]')?.textContent).toContain('ended stays');
  });

  it('files EVERY PrescriptionStatus under exactly one tab', async () => {
    // The whole enum, not a sample: the defect was that thirteen of seventeen
    // statuses matched no filter, and any sample small enough to hand-pick
    // would have missed most of them.
    await setup({
      list: PRESCRIPTION_STATUSES.map((status, i) => makeRx({ id: 'rx-' + i, status })),
    });

    const buckets = PRESCRIPTION_TABS.map((t) => t.id).filter((id) => id !== 'all');

    for (const status of PRESCRIPTION_STATUSES) {
      const hits = buckets.filter((bucket) => {
        component.setTab(bucket);
        return component.filtered().some((p) => p.status === status);
      });
      expect(hits.length)
        .withContext(`${status} is reachable from ${hits.length} tab(s): [${hits.join(', ')}]`)
        .toBe(1);
    }
  });

  it('keeps a status this build has never heard of visible instead of dropping it', async () => {
    await setup({ list: [makeRx({ status: 'SOME_STATUS_SHIPPED_AFTER_THIS_BUILD' })] });

    component.setTab('attention');
    expect(component.filtered().length).toBe(1);
    expect(component.attentionReasonKey(component.filtered()[0])).toBe(
      'PRESCRIPTIONS.ATTENTION.UNRECOGNISED_STATUS',
    );
  });

  it('gives a reason to exactly the statuses the attention tab holds', async () => {
    await setup();

    const attentionStatuses = PRESCRIPTION_STATUSES.filter(
      (s) => TAB_BY_STATUS[s] === 'attention',
    ).sort();
    expect(ATTENTION_REASONS.map((r) => r.status).sort())
      .withContext('the reason map and the attention bucket must not drift apart')
      .toEqual(attentionStatuses);

    for (const status of PRESCRIPTION_STATUSES) {
      const key = component.attentionReasonKey(makeRx({ status }));
      if (TAB_BY_STATUS[status] === 'attention') {
        expect(key)
          .withContext(`${status} needs a reason`)
          .toMatch(/^PRESCRIPTIONS\.ATTENTION\./);
      } else {
        expect(key).withContext(`${status} must not claim to need attention`).toBeNull();
      }
    }
  });

  it('renders the Needs attention tab for a prescriber and collects the states waiting on them', async () => {
    await setup({
      list: [
        makeRx({ id: 'a', status: 'PARTNER_REJECTED' }),
        makeRx({ id: 'b', status: 'PENDING_CLARIFICATION' }),
        makeRx({ id: 'c', status: 'DISPENSED' }),
      ],
    });

    const tab = el('[data-testid="rx-tab-attention"]');
    expect(tab).withContext('the prescriber has no way to reach the tab').not.toBeNull();
    expect(tab!.textContent).toContain('2');

    component.setTab('attention');
    fixture.detectChanges();
    expect(component.filtered().map((p) => p.id)).toEqual(['a', 'b']);
    expect(el('[data-testid="rx-attention-count"]')!.textContent!.trim()).toBe('2');
  });

  it('never puts a raw enum name on screen for a pharmacy status', async () => {
    await setup({ list: [makeRx({ status: 'PARTNER_REJECTED' })] });

    const badge = el('.status-badge')!;
    expect(badge.textContent!.trim()).not.toBe('PARTNER_REJECTED');
    expect(badge.textContent!.trim()).toBe('Partner Rejected');
  });

  /* ── G7: where the order went ────────────────────────────── */

  it('names the pharmacy holding the order, and why the row needs attention, on the row', async () => {
    await setup({
      list: [makeRx({ id: 'a', status: 'PENDING_STOCK', pharmacyName: 'Pharmacie du Marché' })],
    });

    expect(el('[data-testid="rx-pharmacy-a"]')!.textContent).toContain('Pharmacie du Marché');
    expect(el('[data-testid="rx-attention-a"]')).not.toBeNull();
  });

  it('shows the recorded withdrawal reason for a cancelled prescription', async () => {
    const rx = makeRx({ status: 'CANCELLED', withdrawalReason: 'Treatment changed' });
    await setup({ list: [rx] });
    component.viewDetail(rx);
    fixture.detectChanges();
    expect(el('[data-testid="rx-withdrawal-reason"]')?.textContent).toContain('Treatment changed');
  });

  it('shows the recorded administration route in the prescription details', async () => {
    const rx = makeRx({ route: 'PO' });
    await setup({ list: [rx] });
    TestBed.inject(TranslateService).setTranslation(
      'en',
      { PRESCRIPTIONS: { ROUTES: { PO: 'By mouth' } } },
      true,
    );
    component.viewDetail(rx);
    fixture.detectChanges();
    expect(el('[data-testid="rx-detail-route"]')?.textContent).toContain('By mouth');
  });

  it('renders the pharmacy and dispatch columns the response has always carried', async () => {
    const rx = makeRx({
      status: 'SENT_TO_PARTNER',
      pharmacyName: 'Pharmacie du Marché',
      pharmacyContact: '+226 70 00 00 00',
      dispatchChannel: 'SMS',
      dispatchStatus: 'SENT',
      dispatchedAt: '2026-09-02T08:30:00',
      lastPharmacyEvent: 'SENT_TO_PARTNER',
      lastPharmacyEventAt: '2026-09-02T08:30:00',
    });
    await setup({ list: [rx] });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(el('[data-testid="rx-pharmacy-name"]')!.textContent).toContain('Pharmacie du Marché');
    expect(el('[data-testid="rx-dispatched-at"]')!.textContent!.trim()).not.toBe('');
    expect(el('[data-testid="rx-dispatch-state"]')!.textContent!.trim()).not.toContain('SENT');
    expect(el('[data-testid="rx-last-pharmacy-event"]')!.textContent).toContain('Sent to Partner');
  });

  it('names the partner that refused, which the prescription itself no longer carries', async () => {
    const rx = makeRx({ status: 'PARTNER_REJECTED', pharmacyName: null });
    await setup({
      list: [rx],
      routings: of(
        page([
          makeRouting({
            id: 'rd-2',
            status: 'REJECTED',
            targetPharmacyName: 'Pharmacie Centrale',
            decidedAt: '2026-09-03T08:00:00',
          }),
          makeRouting({ id: 'rd-1', status: 'COMPLETED', decidedAt: '2026-09-01T08:00:00' }),
        ]),
      ),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.lastRefusedBy()).toBe('Pharmacie Centrale');
    expect(el('[data-testid="rx-last-refused-by"]')!.textContent).toContain('Pharmacie Centrale');
  });

  it('shows what is still owed, as the server computed it on the routing decision', async () => {
    const rx = makeRx({ status: 'PENDING_STOCK' });
    await setup({
      list: [rx],
      routings: of(
        page([
          makeRouting({
            routingType: 'BACKORDER',
            remainingQuantity: 20,
            decidedAt: '2026-09-05T08:00:00',
          }),
        ]),
      ),
      dispenses: of(
        page([makeDispense({ quantityDispensed: 10, dispensedAt: '2026-09-04T08:00:00' })]),
      ),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBe(20);
    expect(el('[data-testid="rx-outstanding-quantity"]')!.textContent).toContain('20');
  });

  it('stops claiming a remainder once the order is complete', async () => {
    // Regression guard. An earlier draft summed (requested − dispensed) per
    // dispense row, but the backend records every fill as a NEW row and
    // compares the SUM of quantityDispensed against the lifetime expected
    // quantity. A 10-of-30 partial followed by a 20-of-20 second fill
    // completes the order — and left the first row's shortfall of 20 in the
    // client's sum forever, so a DISPENSED prescription went on saying that
    // 20 tablets were owed.
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({
      list: [rx],
      routings: of(page([makeRouting({ remainingQuantity: 20 })])),
      dispenses: of(
        page([
          makeDispense({
            id: 'd-2',
            quantityRequested: 20,
            quantityDispensed: 20,
            dispensedAt: '2026-09-06T08:00:00',
          }),
          makeDispense({
            id: 'd-1',
            quantityRequested: 30,
            quantityDispensed: 10,
            dispensedAt: '2026-09-04T08:00:00',
          }),
        ]),
      ),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBeNull();
    expect(el('[data-testid="rx-outstanding-quantity"]')).toBeNull();
  });

  /* ── G13: the remainder off the prescription, with its unit ───────── */

  it('computes the remainder from the order itself and renders its unit', async () => {
    // 30 ordered, one refill released, so 60 are expected over the order's
    // life; 25 have been dispensed. The routing snapshot deliberately
    // disagrees — the live balance is what must win.
    const rx = makeRx({
      status: 'PARTIALLY_FILLED',
      quantity: 30,
      quantityUnit: 'comprimés',
      refillsUsed: 1,
    });
    await setup({
      list: [rx],
      routings: of(page([makeRouting({ remainingQuantity: 99 })])),
      dispenses: of(page([makeDispense({ quantityDispensed: 25, unit: 'comprimés' })])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBe(35);
    expect(component.outstandingQuantityUnit()).toBe('comprimés');
    const rendered = el('[data-testid="rx-outstanding-quantity"]')!.textContent!;
    expect(rendered).toContain('35');
    expect(rendered)
      .withContext('a bare number could as easily be millilitres as tablets')
      .toContain('comprimés');
  });

  it('will not subtract a fill with a unit from an order that declares none', async () => {
    const rx = makeRx({ status: 'PARTIALLY_FILLED', quantity: 200, quantityUnit: null });
    await setup({
      list: [rx],
      routings: of(
        page([
          makeRouting({
            remainingQuantity: 100,
            decidedAt: '2026-09-10T08:00:00',
            createdAt: '2026-09-10T08:00:00',
          }),
        ]),
      ),
      dispenses: of(page([makeDispense({ quantityDispensed: 2, unit: 'flacon' })])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity())
      .withContext('a missing order unit is not a licence to subtract bottles from millilitres')
      .toBe(100);
  });

  it('uses the server figure when the fills already exceed the quantity on the row', async () => {
    // The fills are fetched when the panel opens; quantity/refillsUsed came
    // with the list. A refill approved and filled in between leaves
    // refillsUsed behind, and "nothing owed" would hide a real remainder.
    const rx = makeRx({
      status: 'PARTIALLY_FILLED',
      quantity: 30,
      quantityUnit: 'comprimés',
      refillsUsed: 0,
    });
    await setup({
      list: [rx],
      routings: of(
        page([
          makeRouting({
            remainingQuantity: 25,
            decidedAt: '2026-09-10T08:00:00',
            createdAt: '2026-09-10T08:00:00',
          }),
        ]),
      ),
      dispenses: of(page([makeDispense({ quantityDispensed: 35, unit: 'comprimés' })])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBe(25);
  });

  it('hides the refills row when the row does not say how many are left', async () => {
    const rx = makeRx({ status: 'SIGNED', refillsAllowed: 2, refillsRemaining: null });
    await setup({ list: [rx] });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.hasRefills(rx)).toBeFalse();
    expect(el('[data-testid="rx-refills"]')).toBeNull();
  });

  it('will not sum a fill list the server has more of', async () => {
    // The fills are fetched 20 at a time. Summing the page would understate
    // what has been dispensed and overstate what is owed — and this figure
    // reads as an authoritative balance, not a snapshot.
    const rx = makeRx({ status: 'PARTIALLY_FILLED', quantity: 300, quantityUnit: 'comprimés' });
    await setup({
      list: [rx],
      // Decided after the fill, so the snapshot is not stale and the
      // fallback has something to report.
      routings: of(
        page([
          makeRouting({
            remainingQuantity: 7,
            decidedAt: '2026-09-10T08:00:00',
            createdAt: '2026-09-10T08:00:00',
          }),
        ]),
      ),
      dispenses: of(page([makeDispense({ quantityDispensed: 20, unit: 'comprimés' })], 40)),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity())
      .withContext('the routing snapshot, not 300 − 20')
      .toBe(7);
  });

  it('will not subtract a fill counted in a different unit', async () => {
    // 200 ml dispensed as 2 bottles is not "198 ml outstanding".
    const rx = makeRx({ status: 'PARTIALLY_FILLED', quantity: 200, quantityUnit: 'ml' });
    await setup({
      list: [rx],
      routings: of(
        page([
          makeRouting({
            remainingQuantity: 100,
            decidedAt: '2026-09-10T08:00:00',
            createdAt: '2026-09-10T08:00:00',
          }),
        ]),
      ),
      dispenses: of(page([makeDispense({ quantityDispensed: 2, unit: 'flacon' })])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBe(100);
  });

  it('claims no remainder on an order nothing has been filled against', async () => {
    // "Expected minus nothing" is the whole order, which would put an
    // outstanding row on every signed prescription and flash onto the panel
    // while the fill list was still in flight.
    const rx = makeRx({ status: 'SIGNED', quantity: 30, quantityUnit: 'comprimés' });
    await setup({ list: [rx] });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBeNull();
    expect(el('[data-testid="rx-outstanding-quantity"]')).toBeNull();
  });

  it('ignores a cancelled fill when computing the remainder', async () => {
    const rx = makeRx({ status: 'PARTIALLY_FILLED', quantity: 30, quantityUnit: 'comprimés' });
    await setup({
      list: [rx],
      dispenses: of(
        page([
          makeDispense({ id: 'd-1', quantityDispensed: 10, unit: 'comprimés' }),
          makeDispense({
            id: 'd-2',
            quantityDispensed: 20,
            unit: 'comprimés',
            status: 'CANCELLED',
          }),
        ]),
      ),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    // The backend excludes a cancelled fill from the dispensed total too;
    // counting it here would hide 20 tablets that are genuinely still owed.
    expect(component.outstandingQuantity()).toBe(20);
  });

  it('ignores a PENDING (prepared, not collected) fill when computing the remainder', async () => {
    // G15: a PENDING row is a fill prepared and waiting for collection.
    // Nothing has been handed over, and the backend leaves it out of the
    // dispensed total too.
    const rx = makeRx({ status: 'PARTIALLY_FILLED', quantity: 30, quantityUnit: 'comprimés' });
    await setup({
      list: [rx],
      dispenses: of(
        page([
          makeDispense({ id: 'd-1', quantityDispensed: 10, unit: 'comprimés' }),
          makeDispense({
            id: 'd-2',
            quantityDispensed: 20,
            unit: 'comprimés',
            status: 'PENDING',
            dispensedAt: null,
          }),
        ]),
      ),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBe(20);
  });

  it('falls back to the routing snapshot when the fills could not be loaded', async () => {
    // "Expected minus nothing" would claim the whole order is outstanding on
    // a prescription that may be nearly complete.
    const rx = makeRx({ status: 'PENDING_STOCK', quantity: 30, quantityUnit: 'comprimés' });
    await setup({
      list: [rx],
      routings: of(page([makeRouting({ remainingQuantity: 12 })])),
      dispenses: throwError(() => new Error('boom')),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBe(12);
    // The unit is the ORDER's, so it labels the snapshot just as correctly.
    expect(el('[data-testid="rx-outstanding-quantity"]')!.textContent).toContain('comprimés');
  });

  it('shows the ordered quantity and the refills granted', async () => {
    const rx = makeRx({
      status: 'SIGNED',
      quantity: 30,
      quantityUnit: 'comprimés',
      refillsAllowed: 2,
      refillsRemaining: 1,
    });
    await setup({ list: [rx] });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(el('[data-testid="rx-quantity"]')!.textContent).toContain('comprimés');
    expect(component.hasRefills(rx)).toBeTrue();
    expect(el('[data-testid="rx-refills"]')).not.toBeNull();
  });

  it('hides the refills row when none were granted', async () => {
    const rx = makeRx({ status: 'SIGNED', quantity: 30, refillsAllowed: 0 });
    await setup({ list: [rx] });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.hasRefills(rx)).toBeFalse();
    expect(el('[data-testid="rx-refills"]')).toBeNull();
  });

  it('does not ask for the staff list as a role the /staff matcher rejects', async () => {
    // SecurityConfig's GET /staff matcher admits neither PHARMACIST nor
    // PHARMACY_VERIFIER, and matchers are terminal. Firing it anyway is a 403
    // on page open for every verifier the G9 nav entry sends here.
    await setup({ roles: ['ROLE_PHARMACY_VERIFIER'] });

    expect(staffServiceSpy.list).not.toHaveBeenCalled();
    expect(component.staffMembers()).toEqual([]);
  });

  it('still asks for the staff list as a prescriber', async () => {
    await setup({ roles: ['ROLE_DOCTOR'] });

    expect(staffServiceSpy.list).toHaveBeenCalled();
  });

  it('offers only the caller as prescriber, never a nurse or another colleague (QA D176)', async () => {
    // The server refuses an order written under anyone else's name, so the
    // whole team (nurses included) in the picker only led to that refusal.
    await setup({ roles: ['ROLE_DOCTOR'] });
    const auth = TestBed.inject(AuthService);
    spyOn(auth, 'getUserProfile').and.returnValue({ id: 'u-me' } as LoginUserProfile);
    staffServiceSpy.list.and.returnValue(
      of([
        { id: 'st-nurse', userId: 'u-n', roleCode: 'ROLE_NURSE' },
        { id: 'st-doc', userId: 'u-d', roleCode: 'ROLE_DOCTOR' },
        { id: 'st-me', userId: 'u-me', roleCode: 'ROLE_DOCTOR' },
      ] as StaffResponse[]),
    );

    component.onScopeChange('h-2');

    expect(component.staffMembers().map((s) => s.id)).toEqual(['st-me']);
  });

  it('selects the signed-in prescriber when the staff response arrives after the form opens', async () => {
    await setup({ roles: ['ROLE_DOCTOR'] });
    const auth = TestBed.inject(AuthService);
    spyOn(auth, 'getUserProfile').and.returnValue({ id: 'u-me' } as LoginUserProfile);
    const late = new Subject<StaffResponse[]>();
    staffServiceSpy.list.and.returnValue(late);
    component.openCreate();
    component.onScopeChange('h-2');
    expect(component.form.staffId).toBe('');
    late.next([{ id: 'st-me', userId: 'u-me', roleCode: 'ROLE_DOCTOR' }] as StaffResponse[]);
    expect(component.form.staffId).toBe('st-me');
  });

  it('re-asks for the staff list on a scope change', async () => {
    // canReadStaff is read live so a scope switch can change the answer, and
    // it only ever ran at ngOnInit: someone who opened the page as a
    // pharmacist and switched to their doctor role kept the empty prescriber
    // dropdown they started with.
    await setup({ roles: ['ROLE_DOCTOR'] });
    const before = staffServiceSpy.list.calls.count();

    component.onScopeChange('h-2');

    expect(staffServiceSpy.list.calls.count()).toBe(before + 1);
  });

  it('re-requests staff after a scope change and drops the prior scope response', async () => {
    await setup({ roles: ['ROLE_DOCTOR'] });
    spyOn(TestBed.inject(AuthService), 'getUserProfile').and.returnValue({
      id: 'u-me',
    } as LoginUserProfile);
    const oldStaff = new Subject<StaffResponse[]>();
    const newStaff = new Subject<StaffResponse[]>();
    staffServiceSpy.list.and.returnValues(oldStaff, newStaff);
    component.onScopeChange('h-1');
    const scope = TestBed.inject(RoleContextService).effectiveHospitalIdForRequest as unknown as {
      set(value: string): void;
    };
    scope.set('h-2');
    component.onScopeChange('h-2');
    newStaff.next([{ id: 'new', userId: 'u-me', roleCode: 'ROLE_DOCTOR' }] as StaffResponse[]);
    oldStaff.next([{ id: 'old', userId: 'u-me', roleCode: 'ROLE_DOCTOR' }] as StaffResponse[]);
    expect(component.staffMembers().map((staff) => staff.id)).toEqual(['new']);
  });

  it('asks for the staff list as a physician, who IS a doctor', async () => {
    // Role audit C2. The JWT carries ROLE_PHYSICIAN and the backend adds
    // ROLE_DOCTOR before its matcher runs, so the request is served — a
    // literal role check here would leave the prescriber dropdown empty for
    // exactly the population that writes prescriptions.
    await setup({ roles: ['ROLE_PHYSICIAN'] });

    expect(staffServiceSpy.list).toHaveBeenCalled();
  });

  /* ── G12: the status filter ───────────────────────────────────────── */

  it('QA D1412: reads one page and the server total of each tab, never the whole list', async () => {
    await setup();

    expect(prescriptionServiceSpy.list.calls.allArgs().filter((args) => args.length > 0))
      .withContext('no whole-list read without a search')
      .toEqual([]);
    const rowsRead = prescriptionServiceSpy.page.calls
      .allArgs()
      .filter(([, , size]) => size === PrescriptionsComponent.PAGE_ROWS);
    expect(rowsRead.length).toBe(1);
    expect(rowsRead[0][0].statuses).toEqual([]);
    const counted = prescriptionServiceSpy.page.calls.allArgs().filter(([, , size]) => size === 1);
    expect(counted.length).withContext('one count per tab').toBe(6);
  });

  /** The search box, its wait for the next keystroke over. */
  function search(term: string): void {
    jasmine.clock().install();
    try {
      component.searchTerm = term;
      component.onSearchInput();
      jasmine.clock().tick(PrescriptionsComponent.SEARCH_DELAY_MS);
    } finally {
      jasmine.clock().uninstall();
    }
  }

  it('QA D1441: a search hides the unfiltered rows and says it is searching until the answer is known', async () => {
    const rows = Array.from({ length: 60 }, (_, i) =>
      makeRx({ id: 'rx-' + i, status: 'SIGNED', createdAt: '2026-09-20T08:00:00' }),
    );
    await setup({ list: rows });
    fixture.detectChanges();
    expect(component.filtered().length).toBe(50);

    const answer$ = new Subject<PrescriptionResponse[]>();
    prescriptionServiceSpy.list.and.returnValue(answer$);
    search('zzzzzz');
    fixture.detectChanges();

    expect(component.filtered()).withContext('no stale rows').toEqual([]);
    expect(el('[data-testid="rx-list-pager"]')).withContext('no stale total').toBeNull();
    expect(el('[data-testid="rx-list-loading"]')?.textContent).toContain('PRESCRIPTIONS.SEARCHING');

    answer$.next(rows);
    answer$.complete();
    fixture.detectChanges();
    expect(component.filtered()).toEqual([]);
    expect(component.listTotal()).toBe(0);
    expect(el('[data-testid="rx-list-loading"]')).toBeNull();
  });

  it('QA D1441: a search whose read fails leaves the list as it was', async () => {
    const rows = Array.from({ length: 60 }, (_, i) =>
      makeRx({ id: 'rx-' + i, status: 'SIGNED', createdAt: '2026-09-20T08:00:00' }),
    );
    await setup({ list: rows });
    fixture.detectChanges();
    const total = component.listTotal();

    prescriptionServiceSpy.list.and.returnValue(throwError(() => new Error('down')));
    search('zzzzzz');
    fixture.detectChanges();

    expect(component.filtered().length).toBe(50);
    expect(component.listTotal()).toBe(total);
  });

  it('QA D1314: a failed search puts back the page it hid, under the pager of that page', async () => {
    const rows = Array.from({ length: 120 }, (_, i) => makeRx({ id: 'rx-' + i, status: 'SIGNED' }));
    await setup({ list: rows });
    component.onListPage(1);
    const shown = component.filtered().map((p) => p.id);

    prescriptionServiceSpy.list.and.returnValue(throwError(() => new Error('down')));
    search('zzzzzz');

    expect(component.filtered().map((p) => p.id)).toEqual(shown);
    expect(component.listPage()).toBe(1);
  });

  it('review of #1831: a new search that could not be read says the rows are the list from before it, and « Réessayer » asks for the search from its first page', async () => {
    const rows = Array.from({ length: 120 }, (_, i) => makeRx({ id: 'rx-' + i, status: 'SIGNED' }));
    await setup({ list: rows });
    component.onListPage(1);
    const before = component.filtered().map((p) => p.id);

    prescriptionServiceSpy.list.and.returnValue(throwError(() => new Error('down')));
    search('zzzzzz');
    fixture.detectChanges();
    // The rows are back (QA D1441 / D1314), and the notice does not offer them as the search's.
    expect(component.filtered().map((p) => p.id)).toEqual(before);
    const notice = (): string => el('[data-testid="rx-list-load-failed"]')?.textContent ?? '';
    expect(notice()).toContain('PRESCRIPTIONS.SEARCH_READ_FAILED');
    expect(notice()).not.toContain('COMMON.LIST_STALE');

    const answer$ = new Subject<PrescriptionResponse[]>();
    prescriptionServiceSpy.list.and.returnValue(answer$);
    prescriptionServiceSpy.page.calls.reset();
    (el('[data-testid="rx-list-load-failed"] button') as HTMLButtonElement).click();
    fixture.detectChanges();
    const asked = prescriptionServiceSpy.page.calls
      .allArgs()
      .filter(([, , size]) => size === PrescriptionsComponent.PAGE_ROWS);
    expect(asked.length).toBe(1);
    expect(asked[0][0].search).toBe('zzzzzz');
    expect(asked[0][1]).withContext('the first page of the search, not the old page').toBe(0);
    // In flight: the earlier rows step aside, the failure stays with its busy button.
    expect(component.filtered()).toEqual([]);
    expect(el('[data-testid="rx-list-load-failed"]')).not.toBeNull();
    expect(el('[data-testid="rx-list-empty"]')).toBeNull();

    answer$.next([makeRx({ id: 'hit', status: 'SIGNED', medicationName: 'zzzzzz 500 mg' })]);
    answer$.complete();
    fixture.detectChanges();
    expect(component.filtered().map((p) => p.id)).toEqual(['hit']);
    expect(component.listPage()).toBe(0);
    expect(el('[data-testid="rx-list-load-failed"]')).toBeNull();

    // A refresh of the same list that fails is the ordinary stale notice.
    prescriptionServiceSpy.list.and.returnValue(throwError(() => new Error('down')));
    component.load();
    fixture.detectChanges();
    expect(notice()).toContain('COMMON.LIST_STALE');
  });

  it('review of #1831: counts that could not be read after a hospital change are a dash, never the hospital before', async () => {
    const rows = Array.from({ length: 3 }, (_, i) => makeRx({ id: 'rx-' + i, status: 'SIGNED' }));
    await setup({ list: rows });
    expect(component.countInTab('all')).toBe(3);

    prescriptionServiceSpy.list.and.returnValue(throwError(() => new Error('down')));
    component.onScopeChange('h-2');
    expect(component.countInTab('all')).toBe('—');
  });

  it('QA D1314: a search at the last hospital never comes back under the next one', async () => {
    const rows = Array.from({ length: 60 }, (_, i) => makeRx({ id: 'rx-' + i, status: 'SIGNED' }));
    await setup({ list: rows });

    jasmine.clock().install();
    try {
      component.searchTerm = 'zzzzzz';
      component.onSearchInput();
      prescriptionServiceSpy.list.and.returnValue(throwError(() => new Error('down')));
      component.onScopeChange('other-hospital');
      prescriptionServiceSpy.page.calls.reset();
      jasmine.clock().tick(PrescriptionsComponent.SEARCH_DELAY_MS);
    } finally {
      jasmine.clock().uninstall();
    }

    expect(component.filtered()).withContext("none of the last hospital's rows").toEqual([]);
    expect(prescriptionServiceSpy.page.calls.count())
      .withContext('the delay was cancelled')
      .toBe(0);
  });

  it('QA D1412: the pager shows the server total and every row is reachable', async () => {
    const rows = Array.from({ length: 120 }, (_, i) =>
      makeRx({ id: 'rx-' + i, status: 'SIGNED', createdAt: '2026-09-20T08:00:00' }),
    );
    await setup({ list: rows });
    fixture.detectChanges();

    expect(component.filtered().length).toBe(50);
    expect(component.listTotal()).toBe(120);
    expect(document.querySelectorAll('.data-row').length).toBeLessThanOrEqual(50);
    expect(el('[data-testid="rx-list-pager"]')).not.toBeNull();

    const seen = new Set(component.filtered().map((p) => p.id));
    component.onListPage(1);
    component.filtered().forEach((p) => seen.add(p.id));
    component.onListPage(2);
    component.filtered().forEach((p) => seen.add(p.id));
    expect(seen.size).withContext('every row, page by page').toBe(120);
  });

  it('QA D1412: a tab pages its own status from the server, from its first page', async () => {
    const rows = [
      ...Array.from({ length: 60 }, (_, i) => makeRx({ id: 's' + i, status: 'SIGNED' })),
      makeRx({ id: 'd1', status: 'DRAFT' }),
    ];
    await setup({ list: rows });
    component.onListPage(1);
    component.setTab('draft');

    expect(component.listPage()).toBe(0);
    expect(component.filtered().map((p) => p.id)).toEqual(['d1']);
    expect(component.listTotal()).toBe(1);
    expect(component.countInTab('all')).toBe(61);
  });

  it('QA D1412: the search reaches a row on any page, then the pages come back', async () => {
    const rows = Array.from({ length: 120 }, (_, i) =>
      makeRx({
        id: 'rx-' + i,
        status: 'SIGNED',
        medicationName: i === 110 ? 'Morphine' : 'Paracetamol',
      }),
    );
    await setup({ list: rows });
    expect(component.filtered().map((p) => p.id)).not.toContain('rx-110');

    search('morph');
    expect(component.filtered().map((p) => p.id)).toEqual(['rx-110']);
    expect(component.listTotal()).toBe(1);

    search('');
    expect(component.filtered().length).toBe(50);
    expect(component.listTotal()).toBe(120);
  });

  it('QA D1314: a search asks the server for one page of matches, never the whole tab', async () => {
    await setup({ list: [makeRx({ id: 'a', status: 'SIGNED', medicationName: 'Morphine' })] });
    prescriptionServiceSpy.list.calls.reset();
    prescriptionServiceSpy.page.calls.reset();

    component.setTab('inPharmacy');
    prescriptionServiceSpy.page.calls.reset();
    search('Morph');

    const [filters, page, size] = prescriptionServiceSpy.page.calls.mostRecent().args;
    expect(filters.search).toBe('Morph');
    expect(filters.statuses?.length).withContext("the tab's statuses").toBeGreaterThan(0);
    expect(page).toBe(0);
    expect(size).toBe(PrescriptionsComponent.PAGE_ROWS);
    expect(prescriptionServiceSpy.page.calls.count()).toBe(1);
  });

  it('QA D1314: a burst of keystrokes asks once, for what was typed last', async () => {
    await setup({ list: [makeRx({ id: 'a', status: 'SIGNED', medicationName: 'Morphine' })] });
    prescriptionServiceSpy.page.calls.reset();

    jasmine.clock().install();
    try {
      for (const typed of ['M', 'Mo', 'Mor']) {
        component.searchTerm = typed;
        component.onSearchInput();
        jasmine.clock().tick(PrescriptionsComponent.SEARCH_DELAY_MS - 1);
      }
      expect(prescriptionServiceSpy.page.calls.count()).withContext('still typing').toBe(0);
      jasmine.clock().tick(1);
    } finally {
      jasmine.clock().uninstall();
    }
    expect(prescriptionServiceSpy.page.calls.count()).toBe(1);
    expect(prescriptionServiceSpy.page.calls.mostRecent().args[0].search).toBe('Mor');
  });

  it('QA D1314: a page move inside a search reads that page of the matches', async () => {
    const rows = Array.from({ length: 60 }, (_, i) =>
      makeRx({ id: 'rx-' + i, status: 'SIGNED', medicationName: 'Morphine' }),
    );
    await setup({ list: rows });
    search('morph');
    prescriptionServiceSpy.page.calls.reset();

    component.onListPage(1);

    const [filters, page] = prescriptionServiceSpy.page.calls.mostRecent().args;
    expect(filters.search).toBe('morph');
    expect(page).toBe(1);
    expect(component.filtered().length).toBe(10);
  });

  it('QA D1412: a search past its last page shows the page that is left', async () => {
    const rows = Array.from({ length: 51 }, (_, i) =>
      makeRx({ id: 'rx-' + i, status: 'SIGNED', medicationName: 'Morphine' }),
    );
    await setup({ list: rows });
    search('morph');
    component.onListPage(1);
    expect(component.filtered().length).toBe(1);

    prescriptionServiceSpy.list.and.returnValue(of(rows.slice(0, 50)));
    component.load();

    expect(component.listPage()).toBe(0);
    expect(component.filtered().length).toBe(50);
  });

  it('QA D1412: a page move that fails stays on the page shown', async () => {
    const rows = Array.from({ length: 60 }, (_, i) => makeRx({ id: 'rx-' + i, status: 'SIGNED' }));
    await setup({ list: rows });
    prescriptionServiceSpy.list.and.returnValue(throwError(() => new Error('down')));

    component.onListPage(1);

    expect(component.listPage()).toBe(0);
    expect(component.filtered().length).toBe(50);
  });

  it('QA D1412: no row of the last scope or tab stays on screen while the next reads or fails', async () => {
    await setup({ list: [makeRx({ id: 'rx-a', status: 'SIGNED' })] });
    prescriptionServiceSpy.list.and.returnValue(throwError(() => new Error('down')));

    component.setTab('draft');
    expect(component.filtered()).toEqual([]);

    prescriptionServiceSpy.list.and.returnValue(of([makeRx({ id: 'rx-a', status: 'SIGNED' })]));
    component.setTab('all');
    expect(component.filtered().length).toBe(1);
    prescriptionServiceSpy.list.and.returnValue(throwError(() => new Error('down')));
    component.onScopeChange('other-hospital');
    expect(component.filtered()).toEqual([]);
  });

  it('QA D1452: a draft the MAR cannot schedule says so to its prescriber', async () => {
    await setup({
      list: [
        makeRx({ id: 'asked', status: 'DRAFT', frequencyUnread: true }),
        makeRx({ id: 'read', status: 'DRAFT', frequencyUnread: false }),
      ],
    });
    fixture.detectChanges();

    const notes = (fixture.nativeElement as HTMLElement).querySelectorAll(
      '[data-testid="rx-row-frequency-unread"]',
    );
    expect(notes.length).toBe(1);
  });

  it('QA D1412: when the only row of a page leaves its tab, the tab is read again', async () => {
    const rows = [makeRx({ id: 'd1', status: 'DRAFT' }), makeRx({ id: 'd2', status: 'DRAFT' })];
    await setup({ list: rows });
    component.setTab('draft');
    prescriptionServiceSpy.list.and.returnValue(of([rows[1]]));
    component.prescriptions.set([{ ...rows[0], status: 'SIGNED' }]);

    component.applyFilter();

    expect(component.filtered().map((p) => p.id)).toEqual(['d2']);
  });

  it('QA D1412: past the last page (the last row went) the page before is shown', async () => {
    const rows = Array.from({ length: 51 }, (_, i) => makeRx({ id: 'rx-' + i, status: 'SIGNED' }));
    await setup({ list: rows });
    component.onListPage(1);
    expect(component.filtered().length).toBe(1);

    prescriptionServiceSpy.list.and.returnValue(of(rows.slice(0, 50)));
    component.load();

    expect(component.listPage()).toBe(0);
    expect(component.filtered().length).toBe(50);
  });

  it('QA D1347: counts every prescription of a list longer than one page, with no "minimum" banner', async () => {
    // The defect: the tabs counted the newest 200, so an older order waiting
    // on the prescriber was neither listed nor counted.
    const rows = Array.from({ length: 450 }, (_, i) =>
      makeRx({ id: 'rx-' + i, status: 'SIGNED', createdAt: '2026-09-20T08:00:00' }),
    );
    rows.push(
      makeRx({ id: 'rx-old', status: 'PENDING_CLARIFICATION', createdAt: '2026-01-02T08:00:00' }),
    );
    await setup({ list: rows });

    expect(component.countInTab('all')).toBe(451);
    expect(component.countInTab('attention')).toBe(1);
    component.setTab('attention');
    expect(component.filtered().map((p) => p.id)).toEqual(['rx-old']);
    expect(el('[data-testid="rx-list-truncated"]')).toBeNull();
  });

  it('QA D1347: a reload cancels the read still in flight, so a stale list never lands last', async () => {
    const stale = new Subject<PrescriptionResponse[]>();
    await setup({ list$: stale });
    prescriptionServiceSpy.list.and.returnValue(of([makeRx({ id: 'rx-new', status: 'SIGNED' })]));
    component.load();

    stale.next([makeRx({ id: 'rx-stale', status: 'SIGNED' })]);

    expect(stale.observed).withContext('the first read is cancelled').toBeFalse();
    expect(component.prescriptions().map((p) => p.id)).toEqual(['rx-new']);
  });

  it('QA D1347: says the load failed and keeps the list when the read fails (never a partial list)', async () => {
    const list$ = new Subject<PrescriptionResponse[]>();
    await setup({ list$ });
    list$.next([makeRx({ id: 'rx-1', status: 'SIGNED' })]);
    list$.complete();
    expect(component.prescriptions().map((p) => p.id)).toEqual(['rx-1']);

    // A reload past the paging helper's ceiling fails: the toast says so and
    // nothing already listed is replaced by a part of the list.
    prescriptionServiceSpy.list.and.returnValue(throwError(() => new Error('more than 200 pages')));
    component.load();

    const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;
    expect(toast.error).toHaveBeenCalledWith('PRESCRIPTIONS.TOAST.LOAD_FAILED');
    expect(component.prescriptions().map((p) => p.id)).toEqual(['rx-1']);
    expect(component.loading()).toBeFalse();
  });

  it('drops a routing remainder that a later fill has made stale', async () => {
    const rx = makeRx({ status: 'PARTIALLY_FILLED' });
    await setup({
      list: [rx],
      routings: of(
        page([makeRouting({ remainingQuantity: 20, decidedAt: '2026-09-04T08:00:00' })]),
      ),
      dispenses: of(page([makeDispense({ dispensedAt: '2026-09-06T08:00:00' })])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    // The server's figure is a snapshot, not a live balance: it has not been
    // recomputed since the fill, and guessing is what the row above forbids.
    expect(component.outstandingQuantity()).toBeNull();
  });

  it('asks for the NEWEST page, because neither endpoint orders its results', async () => {
    // Both repository methods are unordered derived queries and the
    // controllers' @PageableDefault sets no sort, so page 0 is an arbitrary
    // subset: without this the table can omit the newest fill and present
    // older ones as current.
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({ list: [rx] });

    component.viewDetail(rx);

    // QA D1347: page 0 of an every-page read (transfer size 200), and the
    // routing decisions carry an id tiebreak so no row moves between pages.
    expect(pharmacyService.listDispensesByPrescription).toHaveBeenCalledWith(
      'rx-1',
      0,
      200,
      'dispensedAt,desc',
    );
    expect(pharmacyService.listRoutingDecisionsByPrescription).toHaveBeenCalledWith(
      'rx-1',
      0,
      200,
      ['decidedAt,desc', 'id,desc'],
    );
  });

  /** Page `number` of `totalPages`, as the Spring endpoint answers it. */
  function pageOf<T>(
    content: T[],
    number: number,
    totalPages: number,
    totalElements: number,
  ): ApiResponse<Page<T>> {
    return { data: { content, totalElements, totalPages, size: 200, number } };
  }

  it('QA D1347: reads EVERY page of the fills and sums them all into the balance', async () => {
    // 30 ordered; 10 on the first page and 15 on the second. One page read
    // would report 20 owed; the whole list says 5.
    const rx = makeRx({ status: 'PARTIALLY_FILLED', quantity: 30, quantityUnit: 'tablets' });
    await setup({ list: [rx] });
    pharmacyService.listDispensesByPrescription.and.callFake((_id: string, pageIndex = 0) =>
      of(
        pageIndex === 0
          ? pageOf([makeDispense({ id: 'd-1', quantityDispensed: 10 })], 0, 2, 2)
          : pageOf(
              [
                makeDispense({
                  id: 'd-2',
                  quantityDispensed: 15,
                  dispensedAt: '2026-09-01T09:00:00',
                }),
              ],
              1,
              2,
              2,
            ),
      ),
    );

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(pharmacyService.listDispensesByPrescription.calls.allArgs().map((a) => a[1])).toEqual([
      0, 1,
    ]);
    expect(component.dispenseHistory().map((d) => d.id)).toEqual(['d-1', 'd-2']);
    expect(component.dispenseError()).toBeFalse();
    expect(component.outstandingQuantity()).withContext('30 − 10 − 15').toBe(5);
  });

  it('QA D1347: reads EVERY page of the routing decisions', async () => {
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({ list: [rx] });
    pharmacyService.listRoutingDecisionsByPrescription.and.callFake((_id: string, pageIndex = 0) =>
      of(
        pageIndex === 0
          ? pageOf([makeRouting({ id: 'rd-new', decidedAt: '2026-09-03T08:00:00' })], 0, 2, 2)
          : pageOf([makeRouting({ id: 'rd-old', decidedAt: '2026-09-01T08:00:00' })], 1, 2, 2),
      ),
    );

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(
      pharmacyService.listRoutingDecisionsByPrescription.calls.allArgs().map((a) => a[1]),
    ).toEqual([0, 1]);
    expect(component.routingHistory().map((r) => r.id)).toEqual(['rd-new', 'rd-old']);
    expect(component.routingError()).toBeFalse();
  });

  it('QA D1347: past the paging ceiling the fills say they failed to load — no partial balance', async () => {
    // A server that always claims another page: the helper fails rather than
    // return the part it read, and the panel says the fills did not load.
    const rx = makeRx({ status: 'PARTIALLY_FILLED', quantity: 30, quantityUnit: 'tablets' });
    await setup({ list: [rx] });
    pharmacyService.listDispensesByPrescription.and.callFake((_id: string, pageIndex = 0) =>
      of(
        pageOf(
          [makeDispense({ id: 'd-' + pageIndex, quantityDispensed: 1 })],
          pageIndex,
          100000,
          100000,
        ),
      ),
    );

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.dispenseError()).toBeTrue();
    expect(component.dispenseHistory()).toEqual([]);
    expect(component.outstandingQuantity())
      .withContext('no snapshot, and never 30 minus the fills read so far')
      .toBeNull();
  });

  it('cancels the in-flight history when another prescription is opened', async () => {
    const a = makeRx({ id: 'rx-a', status: 'DISPENSED' });
    const b = makeRx({ id: 'rx-b', status: 'DISPENSED' });
    const first = new Subject<ApiResponse<Page<DispenseResponse>>>();
    const second = new Subject<ApiResponse<Page<DispenseResponse>>>();
    await setup({ list: [a, b] });
    pharmacyService.listDispensesByPrescription.and.returnValues(first, second);

    component.viewDetail(a);
    expect(first.observed).toBeTrue();

    component.viewDetail(b);
    expect(first.observed)
      .withContext('opening B must cancel A, not leave two histories racing')
      .toBeFalse();
  });

  it('never lands one prescription history under another', async () => {
    // switchMap cannot cancel what never emitted: opening a DRAFT fires no
    // request at all, so A's response would still have arrived and filled the
    // panel with another order's dispense records.
    const a = makeRx({ id: 'rx-a', status: 'DISPENSED' });
    const draft = makeRx({ id: 'rx-b', status: 'DRAFT' });
    const slow = new Subject<ApiResponse<Page<DispenseResponse>>>();
    await setup({ list: [a, draft] });
    pharmacyService.listDispensesByPrescription.and.returnValue(slow);

    component.viewDetail(a);
    component.viewDetail(draft);

    slow.next(page([makeDispense({ id: 'd-a' })]));
    slow.complete();

    expect(component.dispenseHistory()).toEqual([]);
    expect(component.historyLoading()).toBeFalse();
  });

  /* ── G11: the dispense and routing history ──────────────────── */

  it('R117-D-12: the prescriber sees that a fill was a substitution, the product given and why', async () => {
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({
      list: [rx],
      dispenses: of(
        page([
          makeDispense({
            id: 'd-sub',
            medicationName: 'Amoxicilline 500 mg comprimé',
            substitution: true,
            substitutionReason: 'Gélules en rupture',
          }),
          makeDispense({ id: 'd-plain' }),
        ]),
      ),
      routings: of(page([])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    const history = el('[data-testid="rx-dispense-history"]')!;
    expect(history.querySelectorAll('[data-testid="rx-dispense-substitution"]').length).toBe(1);
    const cell = history.querySelector('[data-testid="rx-dispense-substitution"]')!.closest('td')!;
    expect(cell.textContent).toContain('Amoxicilline 500 mg comprimé');
    expect(cell.textContent).toContain('Gélules en rupture');
  });

  it('renders both histories in the detail panel for a prescriber', async () => {
    const rx = makeRx({ status: 'PARTNER_DISPENSED' });
    await setup({
      list: [rx],
      dispenses: of(page([makeDispense()])),
      routings: of(page([makeRouting({ status: 'COMPLETED', remainingQuantity: 12 })])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(el('[data-testid="rx-pharmacy-history"]')).not.toBeNull();
    expect(el('[data-testid="rx-dispense-history"]')).not.toBeNull();
    expect(el('[data-testid="rx-routing-history"]')).not.toBeNull();
    expect(el('[data-testid="rx-routing-history"]')!.textContent).toContain('12');
    // The routing type and decision status are labels, never wire tokens.
    expect(el('[data-testid="rx-routing-history"]')!.textContent).toContain('Partner pharmacy');
    expect(el('[data-testid="rx-routing-history"]')!.textContent).not.toContain('BACKORDER');
  });

  it("says a partner never delivered in the reader's language, not in stored English", async () => {
    // The server used to compose "Partner no-show: " into the reason column
    // and a French or Spanish prescriber read it in English. It now arrives
    // as a flag plus whatever the pharmacist actually typed.
    const rx = makeRx({ status: 'SIGNED' });
    await setup({
      list: [rx],
      routings: of(
        page([
          makeRouting({
            status: 'CANCELLED',
            partnerNoShow: true,
            noShowReason: 'nobody at the counter',
            reason: 'Nearest partner has stock',
          }),
        ]),
      ),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    const history = el('[data-testid="rx-routing-history"]')!;
    expect(el('[data-testid="rx-routing-no-show-rd-1"]')).not.toBeNull();
    expect(history.textContent).toContain('PRESCRIPTIONS.HISTORY.PARTNER_NO_SHOW');
    expect(history.textContent).toContain('nobody at the counter');
    expect(history.textContent).not.toContain('Partner no-show:');
  });

  it('hides the history from a role the endpoints refuse, instead of 403-ing at them', async () => {
    // The prescriptions ROUTE admits nurses; neither history endpoint does.
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({ list: [rx], roles: ['ROLE_NURSE'] });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(el('[data-testid="rx-pharmacy-history"]')).toBeNull();
    expect(pharmacyService.listDispensesByPrescription).not.toHaveBeenCalled();
    expect(pharmacyService.listRoutingDecisionsByPrescription).not.toHaveBeenCalled();
  });

  it('says so when there is no history rather than leaving the panel blank', async () => {
    const rx = makeRx({ status: 'SIGNED' });
    await setup({ list: [rx] });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(el('[data-testid="rx-history-empty"]')).not.toBeNull();
    expect(el('[data-testid="rx-history-error"]')).toBeNull();
  });

  it('renders a refusal or an outage as an error, NEVER as an empty history', async () => {
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({
      list: [rx],
      dispenses: throwError(() => ({ status: 403 })),
      routings: throwError(() => ({ status: 403 })),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(el('[data-testid="rx-history-error"]')).not.toBeNull();
    expect(el('[data-testid="rx-history-empty"]'))
      .withContext('a 403 rendered as "no fills recorded" is the defect, not the fallback')
      .toBeNull();

    // And it is retryable rather than terminal.
    pharmacyService.listDispensesByPrescription.and.returnValue(of(page([makeDispense()])));
    pharmacyService.listRoutingDecisionsByPrescription.and.returnValue(of(page([])));
    el('[data-testid="rx-history-retry"]')!.click();
    fixture.detectChanges();
    expect(el('[data-testid="rx-history-error"]')).toBeNull();
    expect(el('[data-testid="rx-history-partial-error"]')).toBeNull();
    expect(el('[data-testid="rx-dispense-history"]')).not.toBeNull();
  });

  it('does not spend two requests opening a draft, which can have no history', async () => {
    const rx = makeRx({ status: 'DRAFT' });
    await setup({ list: [rx] });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(pharmacyService.listDispensesByPrescription).not.toHaveBeenCalled();
    expect(el('[data-testid="rx-pharmacy-history"]')).toBeNull();
  });

  it('loads the history in global view — the services no longer 500 without a hospital', async () => {
    // Both services used to open with roleValidator.requireActiveHospitalId()
    // and dereference its result, which is NULL for a super-admin in global
    // view: two 500s on a page that is explicitly cross-tenant. #740 made them
    // treat that caller the way the rest of the read surface does, so the panel
    // fires its calls instead of asking for a hospital.
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({
      list: [rx],
      roles: ['ROLE_SUPER_ADMIN'],
      superAdmin: true,
      globalView: true,
      dispenses: of(page([makeDispense()])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(pharmacyService.listDispensesByPrescription).toHaveBeenCalled();
    expect(pharmacyService.listRoutingDecisionsByPrescription).toHaveBeenCalled();
    expect(el('[data-testid="rx-dispense-history"]')).not.toBeNull();
  });

  it('loads the history for a super-admin who has picked a hospital', async () => {
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({
      list: [rx],
      roles: ['ROLE_SUPER_ADMIN'],
      superAdmin: true,
      globalView: false,
      dispenses: of(page([makeDispense()])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(el('[data-testid="rx-dispense-history"]')).not.toBeNull();
  });

  it('claims no remainder on a prescription printed for the patient to take away', async () => {
    // printForPatient writes remainingQuantity on its PRINT decision and
    // creates no dispense row at all, so nothing could ever clear it: the
    // guard is the tab bucket, not a pair of status names.
    const rx = makeRx({ status: 'PRINTED_FOR_PATIENT' });
    await setup({
      list: [rx],
      routings: of(page([makeRouting({ routingType: 'PRINT', remainingQuantity: 30 })])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBeNull();
    expect(el('[data-testid="rx-outstanding-quantity"]')).toBeNull();
  });

  it('claims no remainder on a prescription the prescriber has cancelled', async () => {
    const rx = makeRx({ status: 'CANCELLED' });
    await setup({
      list: [rx],
      routings: of(page([makeRouting({ routingType: 'BACKORDER', remainingQuantity: 30 })])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBeNull();
  });

  it('does not let a CANCELLED fill hide a remainder that is still owed', async () => {
    // A cancelled dispense is reversed: the backend leaves the row in the
    // list but excludes it from the dispensed total, so it cannot make the
    // routing decision's remainder stale either.
    const rx = makeRx({ status: 'PENDING_STOCK' });
    await setup({
      list: [rx],
      routings: of(
        page([makeRouting({ remainingQuantity: 30, decidedAt: '2026-09-04T08:00:00' })]),
      ),
      dispenses: of(
        page([
          makeDispense({
            id: 'd-cancelled',
            status: 'CANCELLED',
            dispensedAt: '2026-09-06T08:00:00',
          }),
        ]),
      ),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBe(30);
  });

  it('does not let a PENDING (prepared) fill hide a remainder that is still owed', async () => {
    // G15: a prepared fill is not a fill until it is handed over, so it
    // cannot make the routing decision's remainder stale either.
    const rx = makeRx({ status: 'PENDING_STOCK' });
    await setup({
      list: [rx],
      routings: of(
        page([makeRouting({ remainingQuantity: 30, decidedAt: '2026-09-04T08:00:00' })]),
      ),
      dispenses: of(
        page([
          makeDispense({
            id: 'd-prepared',
            status: 'PENDING',
            dispensedAt: null,
            createdAt: '2026-09-06T08:00:00',
          }),
        ]),
      ),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.outstandingQuantity()).toBe(30);
  });

  it('counts the same thing in the summary card as in the tab beside it', async () => {
    await setup({
      list: [
        makeRx({ id: 'a', status: 'DRAFT' }),
        makeRx({ id: 'b', status: 'PENDING_SIGNATURE' }),
      ],
    });

    expect(el('[data-testid="rx-draft-count"]')!.textContent!.trim()).toBe('2');
    expect(el('[data-testid="rx-tab-draft"]')!.textContent).toContain('2');
  });

  // r96: at 1440–1568 px five counters shared a row and « Total » sat alone on a second one.
  it('lays the six counters on one row on a desktop, and in even rows below', async () => {
    await setup({ list: [makeRx({ id: 'a', status: 'DRAFT' })] });
    const grid = el('.summary-cards')!;
    const perRow = (width: number): number[] => {
      grid.style.width = `${width}px`;
      const rows = new Map<number, number>();
      for (const card of Array.from(grid.querySelectorAll<HTMLElement>('.summary-card'))) {
        const top = Math.round(card.getBoundingClientRect().top);
        rows.set(top, (rows.get(top) ?? 0) + 1);
      }
      return [...rows.values()];
    };
    // The width the grid has on a 1440-px and a 1568-px screen, beside the side menu.
    expect(perRow(1130)).toEqual([6]);
    expect(perRow(1280)).toEqual([6]);
    expect(perRow(1024)).toEqual([6]);
    expect(perRow(900)).toEqual([3, 3]);
    expect(perRow(600)).toEqual([3, 3]);
    expect(perRow(358)).toEqual([2, 2, 2]);
  });

  it('colours the badge by the tab, so the two can never disagree', async () => {
    // A seventeen-case switch put TRANSMITTED (untouched in the pharmacy
    // queue) in the same green as DISPENSED, and PARTNER_REJECTED (a live
    // order to re-route) in the same red as CANCELLED. A prescriber scanning
    // a list of controlled drugs reads colour before text.
    await setup();

    const classByTab: Record<string, string> = {};
    for (const status of PRESCRIPTION_STATUSES) {
      const tab = TAB_BY_STATUS[status];
      const cls = component.getStatusClass(status);
      expect(cls).withContext(`${status} renders an unstyled badge`).toBeTruthy();
      if (classByTab[tab]) {
        expect(cls).withContext(`${status} disagrees with its own tab`).toBe(classByTab[tab]);
      } else {
        classByTab[tab] = cls;
      }
    }
    // Five buckets, five distinct colours — no two tabs share one.
    expect(new Set(Object.values(classByTab)).size).toBe(Object.keys(classByTab).length);
  });

  it('keeps the clarification exchange readable after the prescriber answers it', async () => {
    // resolveClarification restores the status the prescription held BEFORE
    // the query — often SIGNED, which is not pharmacy-owned, so every
    // pharmacy column goes back to null.
    const rx = makeRx({
      status: 'SIGNED',
      clarificationReason: 'Dose looks high for this weight',
      clarificationResponse: 'Confirmed, weight-based dosing is intended',
    });
    await setup({ list: [rx] });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(el('[data-testid="rx-pharmacy-state"]')).not.toBeNull();
    expect(el('[data-testid="rx-clarification-reason"]')!.textContent).toContain('Dose looks high');
    expect(el('[data-testid="rx-clarification-response"]')!.textContent).toContain('Confirmed');
  });

  it('keeps the fill history when only the routing half fails, and says so', async () => {
    // forkJoin is all-or-nothing, so a transient 500 on the routing decisions
    // used to discard a fill list that had loaded perfectly well. On a
    // controlled drug the fills are the half that matters most.
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({
      list: [rx],
      dispenses: of(page([makeDispense()])),
      routings: throwError(() => ({ status: 500 })),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(el('[data-testid="rx-dispense-history"]')).not.toBeNull();
    expect(el('[data-testid="rx-history-partial-error"]'))
      .withContext('a missing half must say so, not read as "nothing recorded"')
      .not.toBeNull();
    expect(el('[data-testid="rx-history-empty"]')).toBeNull();
    expect(el('[data-testid="rx-history-error"]')).toBeNull();
    expect(component.historyError()).toBeFalse();
  });

  it('labels a dispatch the pharmacy has since refused as past, not current', async () => {
    // clearPharmacy nulls the three pharmacy columns on a refusal but leaves
    // dispatchChannel / dispatchStatus / dispatchedAt as the SMS path wrote
    // them, so a flat render reads as a live, successful dispatch.
    const rx = makeRx({
      status: 'PARTNER_REJECTED',
      pharmacyName: null,
      dispatchChannel: 'SMS',
      dispatchStatus: 'SENT',
      dispatchedAt: '2026-09-02T08:30:00',
    });
    await setup({ list: [rx] });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.dispatchIsCurrent(rx)).toBeFalse();
    expect(el('[data-testid="rx-dispatched-at"]')).not.toBeNull();
    const labels = Array.from(
      fixture.nativeElement.querySelectorAll('[data-testid="rx-pharmacy-state"] .field-label'),
    ).map((n) => (n as HTMLElement).textContent!.trim());
    expect(labels).toContain('PRESCRIPTIONS.PHARMACY.LAST_DISPATCHED_AT');
    expect(labels).toContain('PRESCRIPTIONS.PHARMACY.LAST_DISPATCH');
    expect(labels).not.toContain('PRESCRIPTIONS.PHARMACY.DISPATCHED_AT');
  });

  it('labels a live dispatch as current', async () => {
    const rx = makeRx({
      status: 'SENT_TO_PARTNER',
      pharmacyName: 'Pharmacie du Marché',
      dispatchChannel: 'SMS',
      dispatchStatus: 'SENT',
      dispatchedAt: '2026-09-02T08:30:00',
    });
    await setup({ list: [rx] });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.dispatchIsCurrent(rx)).toBeTrue();
    const labels = Array.from(
      fixture.nativeElement.querySelectorAll('[data-testid="rx-pharmacy-state"] .field-label'),
    ).map((n) => (n as HTMLElement).textContent!.trim());
    expect(labels).toContain('PRESCRIPTIONS.PHARMACY.DISPATCHED_AT');
    expect(labels).not.toContain('PRESCRIPTIONS.PHARMACY.LAST_DISPATCHED_AT');
  });

  it('treats a dispatch older than the latest re-route as past, not current', async () => {
    // routeToPartner sets the pharmacy columns to the NEW partner and never
    // touches the dispatch ones, so "Held by B / Dispatched T1 / SMS Sent"
    // would say B had been SMS'd at a time that belongs to A.
    const rx = makeRx({
      status: 'PARTNER_ACCEPTED',
      pharmacyName: 'Pharmacie B',
      dispatchChannel: 'SMS',
      dispatchStatus: 'SENT',
      dispatchedAt: '2026-09-02T08:30:00',
    });
    await setup({
      list: [rx],
      routings: of(page([makeRouting({ decidedAt: '2026-09-05T09:00:00' })])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(component.dispatchIsCurrent(rx)).toBeFalse();
    const labels = Array.from(
      fixture.nativeElement.querySelectorAll('[data-testid="rx-pharmacy-state"] .field-label'),
    ).map((n) => (n as HTMLElement).textContent!.trim());
    expect(labels).toContain('PRESCRIPTIONS.PHARMACY.LAST_DISPATCHED_AT');
  });

  it('names the half of the history that is missing', async () => {
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({
      list: [rx],
      dispenses: throwError(() => ({ status: 500 })),
      routings: of(page([makeRouting()])),
    });

    component.viewDetail(rx);
    fixture.detectChanges();

    expect(el('[data-testid="rx-history-partial-error"]')!.textContent).toContain(
      'PRESCRIPTIONS.HISTORY.PARTIAL_ERROR_DISPENSES',
    );
  });

  it('keeps the half that already loaded when a retry loses the other one', async () => {
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({
      list: [rx],
      dispenses: of(page([makeDispense()])),
      routings: throwError(() => ({ status: 500 })),
    });

    component.viewDetail(rx);
    fixture.detectChanges();
    expect(component.dispenseHistory().length).toBe(1);

    // The session is expiring: this time it is the fills that fail.
    pharmacyService.listDispensesByPrescription.and.returnValue(
      throwError(() => ({ status: 500 })),
    );
    pharmacyService.listRoutingDecisionsByPrescription.and.returnValue(of(page([makeRouting()])));
    component.retryPharmacyHistory();
    fixture.detectChanges();

    expect(component.dispenseHistory().length)
      .withContext('rows the prescriber could read a second ago must not vanish on a retry')
      .toBe(1);
    expect(component.routingHistory().length).toBe(1);
  });

  it('drops the previous prescription history when the panel closes', async () => {
    const rx = makeRx({ status: 'DISPENSED' });
    await setup({ list: [rx], dispenses: of(page([makeDispense()])) });

    component.viewDetail(rx);
    fixture.detectChanges();
    expect(component.dispenseHistory().length).toBe(1);

    component.closeDetail();
    fixture.detectChanges();
    expect(component.dispenseHistory()).toEqual([]);
    expect(component.routingHistory()).toEqual([]);
    expect(component.historyError()).toBeFalse();
  });
});
/**
 * `GET /prescriptions` declares no `@PageableDefault`, so Spring served page 0
 * of 20 from an unordered derived query. That was survivable while the page
 * only listed what it had; it stopped being survivable when the tabs started
 * counting, because "Needs attention 0" is a confident claim that nothing is
 * waiting.
 */
describe('PrescriptionService — list paging', () => {
  let service: PrescriptionService;
  let httpMock: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withXhr()), provideHttpClientTesting()],
    });
    service = TestBed.inject(PrescriptionService);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => httpMock.verify());

  it('asks for a real page of the newest prescriptions, with an id tiebreak', () => {
    service.list().subscribe();

    const req = httpMock.expectOne((r) => r.url === '/prescriptions');
    expect(req.request.params.get('size')).toBe(String(PrescriptionService.LIST_PAGE_SIZE));
    expect(req.request.params.get('page')).toBe('0');
    expect(req.request.params.getAll('sort')).toEqual(['createdAt,desc', 'id,desc']);
    req.flush({ content: [] });
  });

  it('QA D1347: reads EVERY page, keeping the filters on each, and returns every row', () => {
    let rows: PrescriptionResponse[] | undefined;
    service
      .list({ patientId: 'p-1', statuses: ['SIGNED', 'PENDING_CLARIFICATION'] })
      .subscribe((r) => (rows = r));

    const first = httpMock.expectOne((r) => r.url === '/prescriptions');
    expect(first.request.params.get('page')).toBe('0');
    first.flush({
      content: [{ id: 'rx-1' }, { id: 'rx-2' }],
      totalElements: 3,
      totalPages: 2,
      number: 0,
      last: false,
    });
    expect(rows).withContext('not the first page alone').toBeUndefined();

    const second = httpMock.expectOne((r) => r.url === '/prescriptions');
    expect(second.request.params.get('page')).toBe('1');
    expect(second.request.params.get('patientId')).toBe('p-1');
    expect(second.request.params.getAll('status')).toEqual(['SIGNED', 'PENDING_CLARIFICATION']);
    expect(second.request.params.getAll('sort')).toEqual(['createdAt,desc', 'id,desc']);
    second.flush({
      content: [{ id: 'rx-3' }],
      totalElements: 3,
      totalPages: 2,
      number: 1,
      last: true,
    });

    expect(rows!.map((r) => r.id)).toEqual(['rx-1', 'rx-2', 'rx-3']);
  });

  it('QA D1347: fails instead of returning a partial list when one page fails', () => {
    let failed = false;
    let rows: PrescriptionResponse[] | undefined;
    service.list().subscribe({ next: (r) => (rows = r), error: () => (failed = true) });

    httpMock
      .expectOne((r) => r.url === '/prescriptions')
      .flush({ content: [{ id: 'rx-1' }], totalElements: 2, totalPages: 2, number: 0 });
    httpMock
      .expectOne((r) => r.url === '/prescriptions')
      .flush('boom', { status: 500, statusText: 'Server Error' });

    expect(failed).toBeTrue();
    expect(rows).toBeUndefined();
  });
});

/**
 * Gap G5, prescriber half. The pharmacist's question arrives as a
 * PENDING_CLARIFICATION row on this list, and until now the only way out of
 * that status was a client-asserted PUT no pharmacist could call. The control
 * is `<app-prescription-clarification>` in PRESCRIBER mode; its own spec
 * covers the dialog, so what is guarded here is that the list row wires it
 * and that only a doctor is offered it.
 */
describe('PrescriptionsComponent — answering a pharmacist clarification', () => {
  let fixture: ComponentFixture<PrescriptionsComponent>;
  let component: PrescriptionsComponent;
  let prescriptionService: jasmine.SpyObj<PrescriptionService>;
  let activeRoles: string[];

  function pendingClarification(): PrescriptionResponse {
    return {
      id: 'rx-1',
      status: 'PENDING_CLARIFICATION',
      medicationName: 'Metformin',
      clarificationReason: 'Is the 1 g strength intended for this weight?',
      clarificationRequestedAt: '2026-09-20T09:00:00',
    } as PrescriptionResponse;
  }

  async function render(roles: string[]): Promise<void> {
    activeRoles = roles;
    prescriptionService = jasmine.createSpyObj<PrescriptionService>('PrescriptionService', [
      'list',
      'page',
      'resolveClarification',
      'getById',
    ]);
    pageFromList(prescriptionService);
    prescriptionService.list.and.returnValue(of([pendingClarification()]));
    prescriptionService.resolveClarification.and.returnValue(of(pendingClarification()));

    const staffService = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staffService.list.and.returnValue(of([]));
    const patientService = jasmine.createSpyObj<PatientService>('PatientService', ['list']);
    patientService.list.and.returnValue(of([]));
    const communityPharmacyService = jasmine.createSpyObj<CommunityPharmacyService>(
      'CommunityPharmacyService',
      ['list'],
    );
    communityPharmacyService.list.and.returnValue(of([]));
    const scopeUrl = jasmine.createSpyObj<HospitalScopeUrlService>('HospitalScopeUrlService', [
      'applyUrlScopeSync',
    ]);

    await TestBed.configureTestingModule({
      imports: [PrescriptionsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PrescriptionService, useValue: prescriptionService },
        { provide: StaffService, useValue: staffService },
        { provide: PatientService, useValue: patientService },
        { provide: CommunityPharmacyService, useValue: communityPharmacyService },
        { provide: HospitalScopeUrlService, useValue: scopeUrl },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: signal(false),
            globalView: signal(false),
            activeHospitalId: 'h-1',
            effectiveHospitalIdForRequest: signal('h-1'),
            hasAnyActiveRole: (wanted: string[]) => wanted.some((r) => activeRoles.includes(r)),
            get activeRoles() {
              return activeRoles;
            },
            get activeRole() {
              return activeRoles.length === 1 ? activeRoles[0] : null;
            },
          },
        },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { queryParamMap: convertToParamMap({}) },
            queryParamMap: of(convertToParamMap({})),
          },
        },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(PrescriptionsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  afterEach(() => TestBed.resetTestingModule());

  it('offers the answer control to a doctor on a PENDING_CLARIFICATION row', async () => {
    await render(['ROLE_DOCTOR']);

    expect(component.filtered().length).toBe(1);
    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-clarification-open-rx-1"]'),
    ).not.toBeNull();
  });

  it('withholds it from a nurse — /resolve-clarification is ROLE_DOCTOR only', async () => {
    await render(['ROLE_NURSE']);

    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-clarification-open-rx-1"]'),
    ).toBeNull();
  });

  it('shows the pharmacist question and sends the answer', async () => {
    await render(['ROLE_DOCTOR']);

    (
      fixture.nativeElement.querySelector(
        '[data-testid="rx-clarification-open-rx-1"]',
      ) as HTMLElement
    ).click();
    fixture.detectChanges();

    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-clarification-question"]').textContent,
    ).toContain('Is the 1 g strength intended for this weight?');

    const textarea = fixture.nativeElement.querySelector(
      '[data-testid="rx-clarification-text-rx-1"]',
    ) as HTMLTextAreaElement;
    textarea.value = 'Yes — 1 g is intended, the weight on file is stale.';
    textarea.dispatchEvent(new Event('input'));
    fixture.detectChanges();

    (
      fixture.nativeElement.querySelector(
        '[data-testid="rx-clarification-submit-rx-1"]',
      ) as HTMLElement
    ).click();
    fixture.detectChanges();

    expect(prescriptionService.resolveClarification).toHaveBeenCalledWith(
      'rx-1',
      'Yes — 1 g is intended, the weight on file is stale.',
    );
    // The list reloads so the row leaves PENDING_CLARIFICATION on screen too.
    expect(prescriptionService.list.calls.count()).toBeGreaterThan(1);
  });
});

/**
 * QA D611/D677/D678 (round-9 re-test 3, r3/uisign.js and ui.js): the row
 * actions follow the role POST /prescriptions/{id}/sign admits (ROLE_DOCTOR,
 * mirrored by ActionPermissionsMirrorTest) and the row status.
 */
describe('PrescriptionsComponent — row actions per role and status (QA D611/D677)', () => {
  const DRAFT_ID = '8b3ca231-1f81-4ad0-9293-f88703c401c4';
  const PENDING_ID = 'pending-row';
  const DISPENSED_ID = 'f98f8393-bfb5-4d4c-854e-a75c6384bd31';

  async function render(
    role: string,
    scope: string | null = 'h-1',
    patientId?: string,
    query: Record<string, string> = {},
  ) {
    const queryParamMap = new BehaviorSubject(
      convertToParamMap({ ...(patientId ? { patientId } : {}), ...query }),
    );
    const prescriptionService = jasmine.createSpyObj<PrescriptionService>('PrescriptionService', [
      'list',
      'page',
      'sign',
      'cosign',
      'update',
    ]);
    pageFromList(prescriptionService);
    prescriptionService.list.and.returnValue(of([]));
    const staffService = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staffService.list.and.returnValue(of([]));
    const patientService = jasmine.createSpyObj<PatientService>('PatientService', ['list']);
    patientService.list.and.returnValue(of([]));
    const pharmacies = jasmine.createSpyObj<CommunityPharmacyService>('CommunityPharmacyService', [
      'list',
    ]);
    pharmacies.list.and.returnValue(of([]));
    const scopeUrl = jasmine.createSpyObj<HospitalScopeUrlService>('HospitalScopeUrlService', [
      'applyUrlScopeSync',
    ]);
    const toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);
    TestBed.resetTestingModule();
    await TestBed.configureTestingModule({
      imports: [PrescriptionsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PrescriptionService, useValue: prescriptionService },
        { provide: StaffService, useValue: staffService },
        { provide: PatientService, useValue: patientService },
        { provide: CommunityPharmacyService, useValue: pharmacies },
        { provide: HospitalScopeUrlService, useValue: scopeUrl },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: signal(false),
            globalView: signal(false),
            activeHospitalId: 'h-1',
            effectiveHospitalIdForRequest: signal(scope),
            hasAnyActiveRole: (roles: string[]) => roles.includes(role),
            activeRoles: [role],
            activeRole: role,
          },
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: queryParamMap.value }, queryParamMap },
        },
      ],
    }).compileComponents();
    const fixture = TestBed.createComponent(PrescriptionsComponent);
    fixture.detectChanges();
    fixture.componentInstance.loading.set(false);
    fixture.componentInstance.filtered.set([
      { id: DRAFT_ID, status: 'DRAFT', requiresCosign: true } as PrescriptionResponse,
      { id: PENDING_ID, status: 'PENDING_SIGNATURE' } as PrescriptionResponse,
      { id: DISPENSED_ID, status: 'DISPENSED' } as PrescriptionResponse,
    ]);
    fixture.detectChanges();
    return {
      fixture,
      prescriptionService,
      queryParamMap,
      toast,
      el: fixture.nativeElement as HTMLElement,
    };
  }

  for (const role of ['ROLE_NURSE', 'ROLE_MIDWIFE']) {
    it(`${role} is offered no Sign or Co-sign on a doctor's draft or pending row`, async () => {
      const { el } = await render(role);
      for (const id of [DRAFT_ID, PENDING_ID]) {
        expect(el.querySelector(`[data-testid="rx-sign-${id}"]`))
          .withContext(id)
          .toBeNull();
        expect(el.querySelector(`[data-testid="rx-cosign-${id}"]`))
          .withContext(id)
          .toBeNull();
      }
    });
  }

  it("policy 2026-11-09: another hospital's signed order names its origin and offers no write action", async () => {
    const { fixture, el } = await render('ROLE_DOCTOR');
    fixture.componentInstance.filtered.set([
      {
        id: 'foreign-rx',
        status: 'SIGNED',
        hospitalId: 'h-2',
        hospitalName: 'Hôpital B',
        staffFullName: 'Dr B',
        signedAt: '2026-11-01T10:00:00',
        requiresPharmacistVerification: true,
      } as PrescriptionResponse,
    ]);
    fixture.detectChanges();
    expect(el.querySelector('[data-testid="rx-foreign-origin-foreign-rx"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="rx-foreign-signed-foreign-rx"]')).not.toBeNull();
    expect(el.querySelector('.edit-link')).toBeNull();
    expect(el.querySelector('[data-testid="rx-dispatch-sms-foreign-rx"]')).toBeNull();
    expect(el.querySelector('[data-testid="rx-pharmacist-verify-foreign-rx"]')).toBeNull();
    expect(el.querySelector('.view-link')).not.toBeNull();
  });

  it('QA r97 R97-05: ?new=1&encounterId=… links the prescription to the visit the link names', async () => {
    spyOn(EncounterService.prototype, 'list').and.returnValue(
      of([
        { id: 'enc-latest', status: 'IN_PROGRESS', encounterDate: '2026-12-12T10:00:00' },
        { id: 'enc-asked', status: 'TRIAGE', encounterDate: '2026-12-12T08:00:00' },
      ] as EncounterResponse[]),
    );
    const { fixture } = await render('ROLE_DOCTOR', 'h-1', 'p-1', {
      new: '1',
      encounterId: 'enc-asked',
    });
    const page = fixture.componentInstance;
    expect(page.showModal()).toBeTrue();
    page.selectPatient({ id: 'p-1' } as PatientResponse);
    expect(page.form.encounterId).toBe('enc-asked');
    // The link's visit is chosen once: another patient picked afterwards keeps the form's own choice.
    page.form.encounterId = undefined;
    page.selectPatient({ id: 'p-1' } as PatientResponse);
    expect(page.form.encounterId).toBeUndefined();
  });

  it('updates patient context on reused-route navigation and restores the tenant list when removed', async () => {
    const { fixture, prescriptionService, queryParamMap } = await render(
      'ROLE_DOCTOR',
      'h-1',
      'p-1',
    );
    expect(prescriptionService.list).toHaveBeenCalledWith(
      jasmine.objectContaining({ patientId: 'p-1' }),
    );
    prescriptionService.list.calls.reset();
    queryParamMap.next(convertToParamMap({ patientId: 'p-2' }));
    expect(prescriptionService.list).toHaveBeenCalledWith(
      jasmine.objectContaining({ patientId: 'p-2' }),
    );
    prescriptionService.page.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 50, last: true }),
    );
    prescriptionService.list.calls.reset();
    prescriptionService.page.calls.reset();
    queryParamMap.next(convertToParamMap({}));
    expect(prescriptionService.list).not.toHaveBeenCalled();
    expect(prescriptionService.page).toHaveBeenCalledWith(
      jasmine.objectContaining({ search: '' }),
      0,
      50,
    );
    expect(fixture.componentInstance.listPage()).toBe(0);
  });

  it('keeps a successful empty prescription search when a verifier cannot list patient charts', async () => {
    const { fixture, prescriptionService, toast } = await render('ROLE_PHARMACY_VERIFIER');
    const patientService = TestBed.inject(PatientService) as jasmine.SpyObj<PatientService>;
    patientService.list.and.returnValue(throwError(() => new HttpErrorResponse({ status: 403 })));
    prescriptionService.page.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 50, last: true }),
    );
    toast.error.calls.reset();
    fixture.componentInstance.searchTerm = 'no match';
    fixture.componentInstance.load();
    expect(patientService.list).not.toHaveBeenCalled();
    expect(toast.error).not.toHaveBeenCalled();
    expect(fixture.componentInstance.filtered()).toEqual([]);
    expect(fixture.componentInstance.listTotal()).toBe(0);
    expect(fixture.componentInstance.loading()).toBeFalse();
  });

  it('keeps an empty prescription result if the optional patient lookup fails', async () => {
    const { fixture, prescriptionService, toast } = await render('ROLE_DOCTOR');
    const patientService = TestBed.inject(PatientService) as jasmine.SpyObj<PatientService>;
    patientService.list.and.returnValue(throwError(() => new HttpErrorResponse({ status: 503 })));
    prescriptionService.page.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 50, last: true }),
    );
    toast.error.calls.reset();
    fixture.componentInstance.searchTerm = 'no match';
    fixture.componentInstance.load();
    expect(patientService.list).toHaveBeenCalled();
    expect(toast.error).not.toHaveBeenCalled();
    expect(fixture.componentInstance.filtered()).toEqual([]);
    expect(fixture.componentInstance.loading()).toBeFalse();
  });

  // D1573: a list filtered to one patient reads the patient's orders, other hospitals' included.
  it('D1573: a search naming one patient reads their orders by patient and shows the foreign signed one read-only', async () => {
    const { fixture, prescriptionService, el } = await render('ROLE_DOCTOR');
    const own = {
      id: 'own-rx',
      patientId: 'p-1',
      patientFullName: 'Awa Kaboré',
      status: 'SIGNED',
      hospitalId: 'h-1',
    } as PrescriptionResponse;
    const foreign = {
      id: 'foreign-rx',
      patientId: 'p-1',
      patientFullName: 'Awa Kaboré',
      status: 'SIGNED',
      hospitalId: 'h-2',
      hospitalName: 'Hôpital A',
      staffFullName: 'Dr A',
      signedAt: '2026-11-01T10:00:00',
    } as PrescriptionResponse;
    prescriptionService.page.and.returnValue(
      of({ content: [own], totalElements: 1, totalPages: 1, number: 0, size: 50, last: true }),
    );
    prescriptionService.list.and.returnValue(of([own, foreign]));
    prescriptionService.list.calls.reset();
    fixture.componentInstance.searchTerm = 'awa';
    fixture.componentInstance.load();
    fixture.detectChanges();
    expect(prescriptionService.list).toHaveBeenCalledWith(
      jasmine.objectContaining({ patientId: 'p-1' }),
    );
    expect(el.querySelector('[data-testid="rx-foreign-origin-foreign-rx"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="rx-foreign-signed-foreign-rx"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="rx-foreign-origin-own-rx"]')).toBeNull();
    const foreignRow = el
      .querySelector('[data-testid="rx-foreign-origin-foreign-rx"]')
      ?.closest('tr');
    expect(foreignRow).not.toBeNull();
    expect(foreignRow?.querySelector('.edit-link')).toBeNull();
    expect(
      foreignRow?.querySelector(
        '[data-testid^="rx-sign-"], [data-testid^="rx-cosign-"], [data-testid^="rx-dispatch-sms-"], [data-testid^="rx-pharmacist-verify-"]',
      ),
    ).toBeNull();
  });

  it('keeps the resolved patient when paging through foreign orders and resets on a new search', async () => {
    const { fixture, prescriptionService } = await render('ROLE_DOCTOR');
    const component = fixture.componentInstance;
    const own = {
      id: 'own',
      patientId: 'p-1',
      patientFullName: 'Awa Kaboré',
      status: 'SIGNED',
      hospitalId: 'h-1',
    } as PrescriptionResponse;
    const foreign = Array.from({ length: 50 }, (_, i) => ({
      ...own,
      id: `foreign-${i}`,
      hospitalId: 'h-2',
    }));
    prescriptionService.page.and.returnValue(
      of({ content: [own], totalElements: 1, totalPages: 1, number: 0, size: 50, last: true }),
    );
    prescriptionService.list.and.returnValue(of([own, ...foreign]));
    component.searchTerm = 'awa';
    component.load();
    prescriptionService.page.calls.reset();
    component.onListPage(1);
    expect(prescriptionService.page).not.toHaveBeenCalled();
    expect(component.listPage()).toBe(1);
    expect(component.listTotal()).toBe(51);
    expect(component.filtered().map((row) => row.id)).toEqual(['foreign-49']);

    component.searchTerm = 'paracetamol';
    component.load();
    expect(prescriptionService.page).toHaveBeenCalled();
    prescriptionService.page.calls.reset();
    component.searchTerm = 'awa';
    component.onScopeChange('h-3');
    expect(prescriptionService.page).toHaveBeenCalled();
  });

  it('does not narrow a multi-page name search to the patient on its first page', async () => {
    const { fixture, prescriptionService } = await render('ROLE_DOCTOR');
    const rows = Array.from(
      { length: 50 },
      (_, i) =>
        ({
          id: `rx-${i}`,
          patientId: 'p-1',
          patientFullName: 'Awa Kaboré',
          status: 'SIGNED',
        }) as PrescriptionResponse,
    );
    prescriptionService.page.and.returnValue(
      of({ content: rows, totalElements: 51, totalPages: 2, number: 0, size: 50, last: false }),
    );
    prescriptionService.list.calls.reset();
    fixture.componentInstance.searchTerm = 'awa';
    fixture.componentInstance.load();
    expect(prescriptionService.list).not.toHaveBeenCalled();
    expect(fixture.componentInstance.listTotal()).toBe(51);
  });

  it('D1573: a drug search that hits one patient stays a drug search', async () => {
    const { fixture, prescriptionService } = await render('ROLE_DOCTOR');
    const own = {
      id: 'own-rx',
      patientId: 'p-1',
      patientFullName: 'Awa Kaboré',
      medicationName: 'Paracetamol',
      status: 'SIGNED',
    } as PrescriptionResponse;
    prescriptionService.page.and.returnValue(
      of({ content: [own], totalElements: 1, totalPages: 1, number: 0, size: 50, last: true }),
    );
    prescriptionService.list.calls.reset();
    fixture.componentInstance.searchTerm = 'paracetamol';
    fixture.componentInstance.load();
    fixture.detectChanges();
    expect(prescriptionService.list).not.toHaveBeenCalled();
  });

  it('D1573: a search with no local row resolves a single patient and lists their foreign orders', async () => {
    const { fixture, prescriptionService, el } = await render('ROLE_DOCTOR');
    const patientService = TestBed.inject(PatientService) as jasmine.SpyObj<PatientService>;
    patientService.list.and.returnValue(of([{ id: 'p-9' } as PatientResponse]));
    prescriptionService.page.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 50, last: true }),
    );
    prescriptionService.list.and.returnValue(
      of([
        {
          id: 'foreign-only',
          patientId: 'p-9',
          status: 'SIGNED',
          hospitalId: 'h-2',
          hospitalName: 'Hôpital A',
        } as PrescriptionResponse,
      ]),
    );
    prescriptionService.list.calls.reset();
    fixture.componentInstance.searchTerm = 'zongo';
    fixture.componentInstance.load();
    fixture.detectChanges();
    expect(prescriptionService.list).toHaveBeenCalledWith(
      jasmine.objectContaining({ patientId: 'p-9' }),
    );
    expect(el.querySelector('[data-testid="rx-foreign-origin-foreign-only"]')).not.toBeNull();
  });

  for (const [label, scope, foreign] of [
    ['a scoped super-admin (home h-1) who selected h-2: h-2 rows are theirs', 'h-2', false],
    ['global view: no row is elsewhere', null, false],
    ['a normal user at h-1: an h-2 row is foreign', 'h-1', true],
  ] as const) {
    it(`isForeign for an h-2 row: ${label}`, async () => {
      const { fixture } = await render('ROLE_DOCTOR', scope);
      expect(
        fixture.componentInstance.isForeign({ id: 'x', hospitalId: 'h-2' } as PrescriptionResponse),
      ).toBe(foreign);
    });
  }

  it('ROLE_DOCTOR keeps Sign on draft and pending rows', async () => {
    const { el } = await render('ROLE_DOCTOR');
    expect(el.querySelector(`[data-testid="rx-sign-${DRAFT_ID}"]`)).not.toBeNull();
    expect(el.querySelector(`[data-testid="rx-sign-${PENDING_ID}"]`)).not.toBeNull();
    expect(el.querySelector(`[data-testid="rx-cosign-${DRAFT_ID}"]`)).not.toBeNull();
  });

  for (const role of ['ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_DOCTOR']) {
    it(`QA D678: ${role} sees no Edit on a dispensed row, but keeps it on a draft`, async () => {
      const { fixture } = await render(role);
      const rows = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr'),
      ) as HTMLElement[];
      const edit = (r: HTMLElement) => r.querySelector('.edit-link');
      expect(rows.length).toBe(3);
      expect(edit(rows[0])).withContext('draft').not.toBeNull();
      expect(edit(rows[2])).withContext('dispensed').toBeNull();
    });
  }

  /**
   * QA D611/D677 re-test: a nurse or midwife was offered Edit on a doctor's
   * draft, the form put them in as prescriber, and every save failed. The
   * server keeps the prescriber of record and accepts the edit only from
   * that prescriber, so a second doctor is refused too.
   */
  const PERSONAS: {
    name: string;
    role: string;
    userId: string;
    staffId: string;
    edits: boolean;
  }[] = [
    {
      name: 'DOCTOR_A',
      role: 'ROLE_DOCTOR',
      userId: 'u-doc-a',
      staffId: 'staff-doc-a',
      edits: true,
    },
    {
      name: 'DOCTOR2_A',
      role: 'ROLE_DOCTOR',
      userId: 'u-doc-b',
      staffId: 'staff-doc-b',
      edits: false,
    },
    {
      name: 'NURSE_A',
      role: 'ROLE_NURSE',
      userId: 'u-nurse',
      staffId: 'staff-nurse',
      edits: false,
    },
    { name: 'MIDWIFE_A', role: 'ROLE_MIDWIFE', userId: 'u-mw', staffId: 'staff-mw', edits: false },
  ];

  async function renderAs(persona: (typeof PERSONAS)[number]) {
    const out = await render(persona.role);
    spyOn(TestBed.inject(AuthService), 'getUserProfile').and.returnValue({
      id: persona.userId,
    } as LoginUserProfile);
    const c = out.fixture.componentInstance;
    c.staffMembers.set([
      { id: persona.staffId, userId: persona.userId, name: persona.name } as StaffResponse,
    ]);
    c.filtered.set([
      {
        id: DRAFT_ID,
        status: 'DRAFT',
        staffId: 'staff-doc-a',
        staffFullName: 'Dr Awa Diallo',
      } as PrescriptionResponse,
      {
        id: PENDING_ID,
        status: 'PENDING_SIGNATURE',
        staffId: 'staff-doc-a',
        staffFullName: 'Dr Awa Diallo',
      } as PrescriptionResponse,
    ]);
    out.fixture.detectChanges();
    return out;
  }

  it('treats an order written under a record since moved as the prescriber own (review of #1788)', async () => {
    const out = await render('ROLE_DOCTOR');
    spyOn(TestBed.inject(AuthService), 'getUserProfile').and.returnValue({
      id: 'u-me',
      staffRecords: [
        { hospitalId: 'h1', staffId: 'staff-here' },
        { hospitalId: 'h2', staffId: 'staff-moved' },
      ],
    } as LoginUserProfile);
    const c = out.fixture.componentInstance;
    c.staffMembers.set([{ id: 'staff-here', userId: 'u-me', name: 'Moi' } as StaffResponse]);
    const row = (staffId: string): PrescriptionResponse =>
      ({ id: 'rx', status: 'DRAFT', staffId, requiresCosign: true }) as PrescriptionResponse;

    expect(c.canEditRow(row('staff-moved'))).toBeTrue();
    expect(c.canSign(row('staff-moved'))).toBeTrue();
    expect(c.canCosign(row('staff-moved')))
      .withContext('never its own co-signer')
      .toBeFalse();
    expect(c.canEditRow(row('staff-other'))).toBeFalse();
    expect(c.canSign(row('staff-other'))).toBeFalse();
    // The server knows a record the session does not list.
    const unlisted = { ...row('staff-unlisted'), writtenByCaller: true };
    expect(c.canEditRow(unlisted)).toBeTrue();
    expect(c.canSign(unlisted)).toBeTrue();
    expect(c.canCosign(unlisted)).toBeFalse();
  });

  for (const persona of PERSONAS) {
    it(`QA D677: ${persona.name} ${persona.edits ? 'keeps' : 'is offered no'} Edit on DOCTOR_A's draft and pending rows`, async () => {
      const { el } = await renderAs(persona);
      const rows = Array.from(el.querySelectorAll('tbody tr')) as HTMLElement[];
      expect(rows.length).toBe(2);
      for (const [i, status] of ['DRAFT', 'PENDING_SIGNATURE'].entries()) {
        const edit = rows[i].querySelector('.edit-link');
        if (persona.edits) {
          expect(edit).withContext(status).not.toBeNull();
        } else {
          expect(edit).withContext(status).toBeNull();
        }
      }
    });
  }

  it("QA D677: DOCTOR_A's edit form shows the real prescriber, read-only, never a substitute", async () => {
    const { fixture, el } = await renderAs(PERSONAS[0]);
    fixture.componentInstance.openEdit(fixture.componentInstance.filtered()[0]);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const field = el.querySelector('#rx-staffId') as HTMLInputElement;
    expect(field.tagName).toBe('INPUT');
    expect(field.readOnly).toBeTrue();
    expect(field.value).toBe('Dr Awa Diallo');
    expect(fixture.componentInstance.form.staffId).toBe('staff-doc-a');
  });

  it('QA D677: a refused save is shown translated inside the form', async () => {
    const { fixture, prescriptionService, el } = await renderAs(PERSONAS[0]);
    TestBed.inject(TranslateService).setTranslation('fr', {
      PRESCRIPTIONS: { TOAST: { ACTION_FORBIDDEN: 'Action non autorisée' } },
    });
    TestBed.inject(TranslateService).use('fr');
    prescriptionService.update.and.returnValue(throwError(() => ({ status: 403, error: {} })));
    const c = fixture.componentInstance;
    c.openEdit(c.filtered()[0]);
    c.submitForm();
    fixture.detectChanges();
    expect(el.textContent).toContain('Action non autorisée');
  });

  it('QA D677: a refused sign is shown translated inside the page, not only as a toast', async () => {
    const { fixture, prescriptionService, el } = await render('ROLE_DOCTOR');
    TestBed.inject(TranslateService).setTranslation('fr', {
      PRESCRIPTIONS: { TOAST: { ACTION_FORBIDDEN: 'Action non autorisée' } },
    });
    TestBed.inject(TranslateService).use('fr');
    prescriptionService.sign.and.returnValue(
      throwError(() => ({
        status: 403,
        error: { message: 'Accès refusé', code: 'ACCESS_DENIED' },
      })),
    );
    fixture.componentInstance.signPrescription({
      id: DRAFT_ID,
      status: 'DRAFT',
    } as PrescriptionResponse);
    fixture.detectChanges();
    expect(el.querySelector('[data-testid="rx-action-error"]')?.textContent?.trim()).toBe(
      'Action non autorisée',
    );
  });
});

it('explains which records are included in the total', () => {
  expect(enLabels.PRESCRIPTIONS.QUEUE_DIFFERENCE).toContain('drafts and closed prescriptions');
});

it('explains strength unverified in the prescription form', () => {
  expect(enLabels.PRESCRIPTIONS.NO_CATALOGUE_ITEM_SHORT).toContain('strength unverified');
});

it('explains two-factor verification in the prescription form', () => {
  expect(enLabels.PRESCRIPTIONS.CONTROLLED_SUBSTANCE).toContain('two-factor verification');
});
