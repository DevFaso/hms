import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, throwError } from 'rxjs';

import { EncounterService, EncounterResponse } from '../services/encounter.service';
import { MicroCultureResponse, MicroService } from '../services/micro.service';
import { LabComponent } from './lab';
import {
  EXPECTED_PICKER_SUBLINES,
  renderPickerSublines,
} from '../testing/patient-subline.fixtures';
import {
  LabService,
  LabOrderResponse,
  LabSpecimen,
  LabTestDefinition,
  PerformingLab,
} from '../services/lab.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import { ProfileService } from '../services/profile.service';
import { ToastService } from '../core/toast.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { RoleContextService } from '../core/role-context.service';
import { AuthService } from '../auth/auth.service';
import { PrintLabelService } from '../services/print-label.service';
import { RoleContextStub, roleContextStub } from '../testing/role-context.stub';
import { isSubmitBlocked } from '../shared/forms/submit-guard.testing';
import { toLocalInputValue, toServerDateTime } from '../shared/date-utils';
import { expectReadableSeparator } from '../testing/readable-separators';
import { installFocusRescue, uninstallFocusRescue } from '../shared/a11y/focus-rescue';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * Audit gap B1 on the order form and the worklist: a provider can send an
 * order to another hospital's laboratory, the laboratory sees who ordered
 * it, and the ordering hospital sees where it went.
 */
describe('LabComponent — performing laboratory', () => {
  const HOSPITAL_A = 'hosp-a';
  const LAB_B = 'lab-b';

  let fixture: ComponentFixture<LabComponent>;
  let component: LabComponent;
  let labService: jasmine.SpyObj<LabService>;
  let auth: jasmine.SpyObj<AuthService>;
  let scope: RoleContextStub;
  let toast: jasmine.SpyObj<ToastService>;
  let profileService: jasmine.SpyObj<ProfileService>;
  /** R118 M-1: what GET /me/assignments answers when the page opens (set before `setup`). */
  let assignmentsAtOpen: () => ReturnType<ProfileService['getAssignments']>;

  const labs: PerformingLab[] = [
    { id: LAB_B, name: 'Central Laboratory B', code: 'LABB' },
    { id: 'lab-c', name: 'Regional Laboratory C', code: 'LABC' },
  ];

  function order(overrides: Partial<LabOrderResponse>): LabOrderResponse {
    return {
      id: 'o-1',
      labOrderCode: 'o-1',
      patientId: 'p-1',
      patientFullName: 'Aminata Diallo',
      patientEmail: 'aminata@example.test',
      hospitalId: HOSPITAL_A,
      hospitalName: 'Ordering Hospital A',
      performingHospitalId: null,
      performingHospitalName: null,
      labTestName: 'CBC',
      labTestCode: 'CBC',
      orderDatetime: '2026-09-22T08:00:00',
      status: 'ORDERED',
      clinicalIndication: 'Fatigue',
      medicalNecessityNote: 'Rule out anaemia',
      notes: '',
      primaryDiagnosisCode: 'D64.9',
      additionalDiagnosisCodes: [],
      orderChannel: 'PORTAL',
      createdAt: '2026-09-22T08:00:00',
      updatedAt: '2026-09-22T08:00:00',
      ...overrides,
    };
  }

  let patientService: jasmine.SpyObj<PatientService>;

  /** Whether the caller holds a lab role at the hospital (the server's labQualityWrite flag). */
  let labQualityHere = true;
  beforeEach(() => (labQualityHere = true));

  async function setup(
    roles: string[],
    orders: LabOrderResponse[],
    hospitalId = HOSPITAL_A,
    query: Record<string, string> = {},
  ) {
    scope = roleContextStub({
      superAdmin: roles.includes('ROLE_SUPER_ADMIN'),
      hospitalId,
      roles,
    });

    labService = jasmine.createSpyObj<LabService>('LabService', [
      'listOrders',
      'listTestDefinitions',
      'listPerformingLabs',
      'checkDuplicates',
      'createOrder',
      'updateOrder',
      'deleteOrder',
      'voidOrder',
      'cancelOrder',
      'listSpecimens',
      'createSpecimen',
      'receiveSpecimen',
      'rejectSpecimen',
      'submitApprovalAction',
      'getOrder',
      'listOrderResults',
    ]);
    labService.listOrders.and.returnValue(of(orders));
    labService.listSpecimens.and.returnValue(of([]));
    labService.getOrder.and.callFake((id: string) =>
      of(orders.find((o) => o.id === id) ?? order({ id })),
    );
    labService.listOrderResults.and.returnValue(of([]));
    labService.listTestDefinitions.and.returnValue(of([]));
    labService.listPerformingLabs.and.returnValue(of(labs));
    labService.checkDuplicates.and.returnValue(of([]));
    labService.createOrder.and.returnValue(of(orders[0] ?? order({})));
    labService.updateOrder.and.returnValue(of(orders[0] ?? order({})));

    const hospitalService = jasmine.createSpyObj<HospitalService>('HospitalService', [
      'list',
      'getMyHospitalAsResponse',
    ]);
    hospitalService.list.and.returnValue(of([]));
    hospitalService.getMyHospitalAsResponse.and.returnValue(
      of({ id: hospitalId, name: 'Ordering Hospital A' } as unknown as HospitalResponse),
    );
    patientService = jasmine.createSpyObj<PatientService>('PatientService', ['list', 'getById']);
    patientService.list.and.returnValue(of([]));
    patientService.getById.and.returnValue(
      of({ id: query['patientId'] ?? 'none', firstName: 'Awa', lastName: 'O' } as PatientResponse),
    );
    profileService = jasmine.createSpyObj<ProfileService>('ProfileService', ['getAssignments']);
    profileService.getAssignments.and.callFake(
      assignmentsAtOpen ?? (() => of([{ id: 'assign-1', active: true }])),
    );
    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);
    const printService = jasmine.createSpyObj<PrintLabelService>('PrintLabelService', [
      'getSpecimenLabelPdf',
      'printPdf',
    ]);
    printService.printPdf.and.callFake((request) => request);
    auth = jasmine.createSpyObj<AuthService>('AuthService', ['hasAnyRole', 'getUserProfile']);
    auth.hasAnyRole.and.callFake((expected: string[]) => expected.some((r) => roles.includes(r)));
    auth.getUserProfile.and.returnValue({
      staffId: 'staff-1',
    } as unknown as ReturnType<AuthService['getUserProfile']>);

    await TestBed.configureTestingModule({
      imports: [LabComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: LabService, useValue: labService },
        { provide: HospitalService, useValue: hospitalService },
        { provide: PatientService, useValue: patientService },
        { provide: ProfileService, useValue: profileService },
        { provide: ToastService, useValue: toast },
        { provide: PrintLabelService, useValue: printService },
        { provide: AuthService, useValue: auth },
        { provide: RoleContextService, useValue: scope },
        // The hospital's write capabilities follow the roles held there; `labQualityHere` turns them off.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => labQualityHere, refresh: () => undefined },
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap(query) } },
        },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(LabComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  it('clears the request for another sample after receipt of a replacement', async () => {
    await setup(['ROLE_LAB_SCIENTIST'], []);
    const rejected = { id: 'first', status: 'REJECTED' } as LabSpecimen;
    component.detailSpecimens.set([rejected]);
    expect(component.rejectedDetailSpecimens()).toEqual([rejected]);
    component.detailSpecimens.set([rejected, { id: 'next', status: 'RECEIVED' } as LabSpecimen]);
    expect(component.rejectedDetailSpecimens()).toEqual([]);
  });

  it('QA r117: orders that could not be read are not « no order »; a failed refresh keeps the rows', async () => {
    await setup(['ROLE_LAB_SCIENTIST'], []);
    const el = fixture.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(shown('lab-orders-empty')).not.toBeNull();

    labService.listOrders.and.returnValue(throwError(() => ({ status: 504 })) as never);
    component.loadOrders();
    fixture.detectChanges();
    expect(shown('lab-orders-load-failed')).not.toBeNull();
    expect(shown('lab-orders-empty')).toBeNull();

    labService.listOrders.and.returnValue(of([order({ id: 'o-1' })]));
    shown('lab-orders-load-failed')!.querySelector('button')!.click();
    fixture.detectChanges();
    expect(shown('lab-orders-load-failed')).toBeNull();
    expect(component.orders().length).toBe(1);

    labService.listOrders.and.returnValue(throwError(() => ({ status: 504 })) as never);
    component.loadOrders();
    fixture.detectChanges();
    expect(component.orders().length).toBe(1);
    expect(shown('lab-orders-load-failed')!.textContent).toContain('COMMON.LIST_STALE');
  });

  it('a specimen label is saved as a specimen label when the browser blocks its print tab', async () => {
    await setup(['ROLE_LAB_SCIENTIST'], []);
    const print = fixture.debugElement.injector.get(
      PrintLabelService,
    ) as jasmine.SpyObj<PrintLabelService>;
    const pdf = new Blob(['%PDF-1.4'], { type: 'application/pdf' });
    print.getSpecimenLabelPdf.and.returnValue(of(pdf));
    component.printSpecimenLabel({ id: 'sp-0042abcd-77' } as LabSpecimen);
    expect(print.printPdf).toHaveBeenCalledWith(
      jasmine.anything(),
      'etiquette-prelevement-sp-0042abcd-77.pdf',
    );
  });

  it('pages the complete priority-sorted list without changing its counters', async () => {
    const rows = Array.from({ length: 48 }, (_, i) =>
      order({ id: 'paged-' + i, priority: i === 47 ? 'STAT' : 'ROUTINE' }),
    );
    await setup(['ROLE_DOCTOR'], rows);
    expect(component.pagedOrders().length).toBe(20);
    expect(component.pagedOrders()[0].id).toBe('paged-47');
    const seen: string[] = [];
    for (const page of [0, 1, 2]) {
      component.setOrderPage(page);
      seen.push(...component.pagedOrders().map((row) => row.id));
    }
    expect(new Set(seen).size).toBe(48);
    expect(component.pagedOrders().length).toBe(8);
    expect(component.orders().length).toBe(48);
    expect(component.stats().total).toBe(48);
    component.setOrderPage(99);
    expect(component.orderPage()).toBe(2);
  });

  it('searches every loaded order before paging and resets the display page', async () => {
    const rows = Array.from({ length: 45 }, (_, i) =>
      order({ id: 'search-' + i, labTestName: i === 44 ? 'Rare marker' : 'Common test' }),
    );
    await setup(['ROLE_DOCTOR'], rows);
    component.setOrderPage(2);
    component.searchTerm = 'Rare marker';
    component.applyFilter();
    expect(component.orderPage()).toBe(0);
    expect(component.pagedOrders().map((row) => row.id)).toEqual(['search-44']);
    expect(component.stats().total).toBe(45);
    component.searchTerm = '';
    component.applyFilter();
    expect(component.pagedOrders().length).toBe(20);
  });

  it('keeps the display page across a reload after an action, clamped to the new list', async () => {
    const rows = Array.from({ length: 45 }, (_, i) => order({ id: 'reload-' + i }));
    await setup(['ROLE_DOCTOR'], rows);
    component.setOrderPage(1);
    component.loadOrders();
    expect(component.orderPage()).toBe(1);
    labService.listOrders.and.returnValue(of(rows.slice(0, 5)));
    component.loadOrders();
    expect(component.orderPage()).toBe(0);
  });

  it('reveals a deep-linked order on its display page before opening the drawer', async () => {
    const rows = Array.from({ length: 45 }, (_, i) => order({ id: 'linked-' + i }));
    await setup(['ROLE_DOCTOR'], rows, HOSPITAL_A, { order: 'linked-43' });
    expect(component.orderPage()).toBe(2);
    expect(component.pagedOrders().some((row) => row.id === 'linked-43')).toBeTrue();
    expect(component.selectedOrder()?.id).toBe('linked-43');
  });

  it('QA D956: /lab?new=1&patientId=… opens the order form on that patient', async () => {
    await setup(['ROLE_DOCTOR'], [], HOSPITAL_A, { new: '1', patientId: 'pat-awa' });
    expect(component.showModal()).toBeTrue();
    expect(patientService.getById).toHaveBeenCalledWith('pat-awa', jasmine.anything());
    expect(component.form.patientId).toBe('pat-awa');
  });

  it('QA r97 R97-05: …&encounterId=… links the order to the visit the link names', async () => {
    spyOn(EncounterService.prototype, 'list').and.returnValue(
      of([
        { id: 'enc-latest', status: 'IN_PROGRESS', encounterDate: '2026-12-12T10:00:00' },
        { id: 'enc-asked', status: 'TRIAGE', encounterDate: '2026-12-12T08:00:00' },
      ] as EncounterResponse[]),
    );
    await setup(['ROLE_DOCTOR'], [], HOSPITAL_A, {
      new: '1',
      patientId: 'pat-awa',
      encounterId: 'enc-asked',
    });
    expect(component.form.encounterId).toBe('enc-asked');
  });

  it('QA r97 R97-05: a visit the patient does not have open is not chosen', async () => {
    spyOn(EncounterService.prototype, 'list').and.returnValue(
      of([
        { id: 'enc-open', status: 'IN_PROGRESS', encounterDate: '2026-12-12T10:00:00' },
      ] as EncounterResponse[]),
    );
    await setup(['ROLE_DOCTOR'], [], HOSPITAL_A, {
      new: '1',
      patientId: 'pat-awa',
      encounterId: 'enc-closed',
    });
    expect(component.form.encounterId).toBe('');
  });

  it('describes the lab patient picker with the word-prefix hint', async () => {
    await setup(['ROLE_DOCTOR'], []);
    component.showModal.set(true);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('#lab-patient-search-help')?.textContent).toContain(
      'COMMON.NAME_WORD_PREFIX_HINT',
    );
    expect(root.querySelector('#lab-patientSearch')?.getAttribute('aria-describedby')).toBe(
      'lab-patient-search-help',
    );
  });

  it('/lab?order=<id> opens the drawer of that order once the list has loaded', async () => {
    const linked = order({ id: 'o-linked', status: 'COMPLETED' });
    await setup(['ROLE_DOCTOR'], [order({ id: 'o-other' }), linked], HOSPITAL_A, {
      order: 'o-linked',
    });
    expect(component.selectedOrder()?.id).toBe('o-linked');
    expect(component.filtered().some((o) => o.id === 'o-linked')).toBeTrue();
    expect(toast.error).not.toHaveBeenCalled();
  });

  it('/lab?order=<id> for an order out of scope says so and opens nothing', async () => {
    await setup(['ROLE_DOCTOR'], [order({ id: 'o-other' })], HOSPITAL_A, { order: 'o-missing' });
    expect(component.selectedOrder()).toBeNull();
    expect(toast.error).toHaveBeenCalledWith('LAB.LINKED_ORDER_NOT_FOUND');
  });

  it('QA D956: a plain /lab opens no form', async () => {
    await setup(['ROLE_DOCTOR'], []);
    expect(component.showModal()).toBeFalse();
  });

  it('does not offer a midwife the order form the server refuses her (D106)', async () => {
    await setup(['ROLE_MIDWIFE'], []);

    expect(component.canCreateOrder()).toBeFalse();
    expect(labService.listPerformingLabs).not.toHaveBeenCalled();
  });

  // QA D903/D912: the chip showed the email, or an empty line for a
  // phone-only patient, instead of this hospital's MRN.
  it('names the patient by MRN in the chip and the options (QA D912)', async () => {
    await setup(['ROLE_DOCTOR'], []);
    component.openCreate();
    fixture.detectChanges();
    expect(renderPickerSublines(fixture, component)).toEqual(EXPECTED_PICKER_SUBLINES);
  });

  it('D3357: the required attestation states what the clinician confirms', async () => {
    await setup(['ROLE_DOCTOR'], []);
    component.openCreate();
    fixture.detectChanges();
    const label = fixture.nativeElement.querySelector('.checkbox-label') as HTMLElement;
    expect(label.textContent).toContain('LAB.ATTESTATION_MEANING');
    expect(label.querySelector('input[required]')).not.toBeNull();
  });

  it('QA D1257 (round 26): an empty "Créer" names the patient with the other blank fields', async () => {
    await setup(['ROLE_DOCTOR'], []);
    const cmp = component;
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation(
      'en',
      { COMMON: { MISSING_REQUIRED_FIELDS: 'Missing: {{fields}}' } },
      true,
    );
    translate.use('en');
    cmp.openCreate();
    fixture.detectChanges();
    const create = fixture.nativeElement.querySelector(
      '.modal-actions .btn-primary',
    ) as HTMLButtonElement;
    create.click();
    fixture.detectChanges();
    const reason = fixture.nativeElement.querySelector('[data-testid="submit-guard-reason"]');
    expect(reason?.textContent).toContain('PATIENTS.PATIENT_NAME');
    expect(reason?.textContent).toContain('LAB.LAB_TEST');
  });

  it('offers a provider the performing laboratories, defaulting to this hospital', async () => {
    await setup(['ROLE_DOCTOR'], []);

    expect(labService.listPerformingLabs).toHaveBeenCalled();
    expect(component.performingLabs()).toEqual(labs);

    component.openCreate();
    fixture.detectChanges();

    const select: HTMLSelectElement = fixture.nativeElement.querySelector('#lab-performingLab');
    expect(select).withContext('performing laboratory select').not.toBeNull();
    const options = Array.from(select.options).map((o) => o.value);
    expect(options).toEqual(['', LAB_B, 'lab-c']);
    expect(select.value).toBe('');
    expect(component.form.performingHospitalId).toBe('');
  });

  it('D48: offers only ACTIVE definitions to order, keeping the one an edited order names', async () => {
    await setup(['ROLE_DOCTOR'], []);
    const def = (
      id: string,
      approvalStatus: LabTestDefinition['approvalStatus'],
      isActive = true,
    ) => ({ id, testCode: id, testName: id, isActive, approvalStatus }) as LabTestDefinition;
    component.labTestDefs.set([
      def('active', 'ACTIVE'),
      def('draft', 'DRAFT'),
      def('approved', 'APPROVED'),
      def('switched-off', 'ACTIVE', false),
      def('retired', 'RETIRED'),
    ]);

    component.form.labTestDefinitionId = '';
    expect(component.orderableTestDefs().map((d) => d.id)).toEqual(['active']);

    component.form.labTestDefinitionId = 'retired';
    expect(component.orderableTestDefs().map((d) => d.id)).toEqual(['active', 'retired']);
  });

  it('QA D177: the specimen form starts from the test definition sample type', async () => {
    await setup(['ROLE_LAB_SCIENTIST'], []);
    labService.listSpecimens.and.returnValue(of([]));
    component.labTestDefs.set([
      {
        id: 'cbc',
        testCode: 'CBC',
        testName: 'CBC',
        sampleType: 'Sang total EDTA',
      } as LabTestDefinition,
    ]);

    component.openSpecimens(order({ labTestCode: 'CBC' }));

    expect(component.specimenForm.specimenType).toBe('Sang total EDTA');
    labService.createSpecimen.and.returnValue(of({ id: 's1' } as LabSpecimen));
    labService.listSpecimens.and.returnValue(
      of([{ id: 's1', status: 'COLLECTED' } as LabSpecimen]),
    );
    component.collectSpecimen();
    fixture.detectChanges();
    expect(component.specimenForm.specimenType).toBe('Sang total EDTA');
    expect(
      fixture.nativeElement.querySelector('[data-testid="existing-specimens-warning"]'),
    ).not.toBeNull();
  });

  it('D2622: the complete worklist puts STAT then URGENT first without reordering equal priorities', async () => {
    await setup(
      ['ROLE_LAB_SCIENTIST'],
      [
        order({ id: 'routine', priority: 'ROUTINE' }),
        order({ id: 'urgent1', priority: 'URGENT' }),
        order({ id: 'stat', priority: 'STAT' }),
        order({ id: 'urgent2', priority: 'URGENT' }),
      ],
    );
    expect(component.filtered().map((o) => o.id)).toEqual([
      'stat',
      'urgent1',
      'urgent2',
      'routine',
    ]);
  });

  it('QA D1428 class: a resulted or cancelled order offers no edit', async () => {
    await setup(['ROLE_LAB_SCIENTIST'], []);
    const row = (status: string) => ({ status }) as unknown as LabOrderResponse;
    for (const status of ['VERIFIED', 'COMPLETED', 'CANCELLED', 'ENTERED_IN_ERROR']) {
      expect(component.isEditable(row(status)))
        .withContext(status)
        .toBeFalse();
    }
    expect(component.isEditable(row('ORDERED'))).toBeTrue();
  });

  it('QA D820: a voided order offers neither Receive nor Collect in its specimens modal', async () => {
    await setup(['ROLE_LAB_SCIENTIST'], []);
    const collected = {
      id: 'sp-1',
      labOrderId: 'o-void',
      accessionNumber: 'ACC-1',
      barcodeValue: 'LAB-ACC-1',
      specimenType: 'BLOOD',
      collectedAt: null,
      receivedAt: null,
      currentLocation: null,
      status: 'COLLECTED',
      notes: null,
    } as LabSpecimen;
    labService.listSpecimens.and.returnValue(of([collected]));
    const receiveLabel = (): HTMLElement | undefined =>
      Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLElement>('.modal-body button'),
      ).find((b) => b.textContent?.includes('LAB.RECEIVE'));

    component.openSpecimens(order({ id: 'o-void', status: 'ENTERED_IN_ERROR' }));
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(component.canReceive(collected)).toBeFalse();
    expect(receiveLabel())
      .withContext('receive answers 400 and would queue an OML')
      .toBeUndefined();
    expect(host.querySelector('#specimen-type')).withContext('no collect form').toBeNull();
    expect(host.querySelector('.modal-actions .btn-primary')).withContext('no Collect').toBeNull();
    component.specimenForm.specimenType = 'BLOOD';
    component.collectSpecimen();
    expect(labService.createSpecimen).not.toHaveBeenCalled();

    // The same specimen on an open order is still received, and the form shown.
    component.closeSpecimens();
    component.openSpecimens(order({ id: 'o-open', status: 'COLLECTED' }));
    fixture.detectChanges();
    expect(component.canReceive(collected)).toBeTrue();
    expect(receiveLabel()).toBeDefined();
    expect(host.querySelector('#specimen-type')).not.toBeNull();
  });

  it('QA D1109: an answered or cancelled order offers no Collect, and says why', async () => {
    await setup(['ROLE_LAB_SCIENTIST'], []);
    labService.listSpecimens.and.returnValue(of([]));
    const host = fixture.nativeElement as HTMLElement;

    for (const status of ['RESULTED', 'VERIFIED', 'COMPLETED', 'CANCELLED']) {
      component.openSpecimens(order({ id: 'o-' + status, status }));
      fixture.detectChanges();
      expect(component.specimensOrderAcceptsSpecimens()).withContext(status).toBeFalse();
      expect(host.querySelector('#specimen-type'))
        .withContext(status + ': no collect form')
        .toBeNull();
      expect(host.querySelector('[data-testid="specimen-order-closed"]'))
        .withContext(status + ': the reason is shown')
        .not.toBeNull();
      component.closeSpecimens();
    }

    for (const status of ['ORDERED', 'PENDING', 'COLLECTED', 'RECEIVED', 'IN_PROGRESS']) {
      component.openSpecimens(order({ id: 'o-' + status, status }));
      fixture.detectChanges();
      expect(component.specimensOrderAcceptsSpecimens()).withContext(status).toBeTrue();
      expect(host.querySelector('#specimen-type')).withContext(status).not.toBeNull();
      component.closeSpecimens();
    }
  });

  describe('QA D963: priority and channel are labelled, and STAT stands out', () => {
    it('offers exactly the priorities the server accepts, labelled, never the raw code', async () => {
      await setup(['ROLE_DOCTOR'], []);
      component.openCreate();
      fixture.detectChanges();
      const options = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLOptionElement>(
          '#lab-priority option',
        ),
      ).filter((o) => o.value);
      expect(options.map((o) => o.value)).toEqual(['ROUTINE', 'URGENT', 'STAT']);
      // Labelled through the labOrderPriority domain (the English fallback
      // here, with no locale loaded), never the wire code; ASAP is gone.
      expect(options.find((o) => o.value === 'ROUTINE')?.textContent?.trim()).not.toBe('ROUTINE');
      expect(options.find((o) => o.value === 'URGENT')?.textContent?.trim()).not.toBe('URGENT');
      const channels = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLOptionElement>(
          '#lab-orderChannel option',
        ),
      );
      expect(channels.find((c) => c.value === 'PORTAL')?.textContent?.trim()).not.toBe('PORTAL');
    });

    it('badges a STAT order on the worklist and in the detail, and reads the channel', async () => {
      const stat = order({ id: 'o-stat', priority: 'STAT' });
      const routine = order({ id: 'o-routine', priority: 'ROUTINE' });
      await setup(['ROLE_LAB_TECHNICIAN'], [stat, routine]);
      const host = fixture.nativeElement as HTMLElement;
      const statBadge = host.querySelector('[data-testid="lab-priority-o-stat"]');
      expect(statBadge?.classList.contains('priority-stat')).toBeTrue();
      // Lab requests: ROUTINE is the same badge on every row, neutral.
      const routineBadge = host.querySelector('[data-testid="lab-priority-o-routine"]');
      expect(routineBadge?.classList.contains('priority-routine')).toBeTrue();
      expect(routineBadge?.classList.contains('priority-stat')).toBeFalse();

      component.viewOrder(stat);
      fixture.detectChanges();
      const priority = host.querySelector('[data-testid="detail-priority"] .priority-badge');
      expect(priority?.classList.contains('priority-stat')).toBeTrue();
      // Sized to its text, not stretched across the field.
      expect(priority?.classList.contains('fit-content')).toBeTrue();
      expect(host.querySelector('.detail-panel')?.textContent).not.toContain('PORTAL');
      // The channel is a secondary detail, not a main field.
      expect(host.querySelector('[data-testid="detail-secondary"]')).not.toBeNull();
    });
  });

  describe('QA D962: reject a specimen', () => {
    const received = {
      id: 'sp-9',
      labOrderId: 'o-1',
      accessionNumber: 'ACC-9',
      barcodeValue: 'LAB-ACC-9',
      specimenType: 'BLOOD',
      collectedAt: null,
      receivedAt: null,
      currentLocation: null,
      status: 'RECEIVED',
      notes: null,
    } as LabSpecimen;

    it('separates receive and reject actions on a collected specimen', async () => {
      await setup(['ROLE_LAB_TECHNICIAN'], [order({ status: 'COLLECTED' })]);
      labService.listSpecimens.and.returnValue(of([{ ...received, status: 'COLLECTED' }]));
      component.openSpecimens(order({ status: 'COLLECTED' }));
      fixture.detectChanges();
      const actions = fixture.nativeElement.querySelector('.specimen-actions') as HTMLElement;
      const buttons = actions.querySelectorAll('button');
      expect(buttons.length).toBeGreaterThanOrEqual(2);
      expectReadableSeparator(buttons.item(0), buttons.item(1));
    });

    it('reloads the order list when a specimen is received', async () => {
      await setup(['ROLE_LAB_TECHNICIAN'], [order({ status: 'COLLECTED' })]);
      labService.listSpecimens.and.returnValue(of([received]));
      labService.receiveSpecimen.and.returnValue(of(received));
      component.openSpecimens(order({ status: 'COLLECTED' }));
      labService.listOrders.calls.reset();
      component.receiveSpecimen({ ...received, status: 'COLLECTED' });
      expect(labService.listOrders).toHaveBeenCalled();
    });

    it('the bench rejects a received specimen with a reason; the list reloads', async () => {
      await setup(['ROLE_LAB_TECHNICIAN'], [order({ status: 'RECEIVED' })]);
      labService.listSpecimens.and.returnValue(of([received]));
      labService.rejectSpecimen.and.returnValue(
        of({ ...received, status: 'REJECTED', rejectionReason: 'Hémolysé' }),
      );
      component.openSpecimens(order({ status: 'RECEIVED' }));
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;

      host.querySelector<HTMLButtonElement>('[data-testid="reject-specimen-sp-9"]')!.click();
      fixture.detectChanges();
      const confirm = host.querySelector<HTMLButtonElement>('[data-testid="lab-reject-confirm"]')!;
      expect(isSubmitBlocked(confirm)).withContext('a reason is mandatory').toBeTrue();
      const reason = host.querySelector<HTMLTextAreaElement>('[data-testid="lab-reject-reason"]')!;
      reason.value = '  Hémolysé ';
      reason.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      confirm.click();

      expect(labService.rejectSpecimen).toHaveBeenCalledWith('sp-9', 'Hémolysé');
      expect(labService.listOrders.calls.count()).toBeGreaterThan(1);
      expect(component.rejectingSpecimen()).toBeNull();
    });

    it('is not offered on an analysed or already rejected specimen, nor to the ordering doctor', async () => {
      await setup(['ROLE_LAB_TECHNICIAN'], []);
      component.openSpecimens(order({ status: 'RECEIVED' }));
      expect(component.canReject(received)).toBeTrue();
      expect(component.canReject({ ...received, status: 'PROCESSING' })).toBeFalse();
      expect(component.canReject({ ...received, status: 'REJECTED' })).toBeFalse();
      // Review of #975: once the order has a result the server refuses the rejection.
      for (const status of ['RESULTED', 'VERIFIED', 'COMPLETED', 'ENTERED_IN_ERROR', 'CANCELLED']) {
        component.openSpecimens(order({ status }));
        expect(component.canReject(received)).withContext(status).toBeFalse();
      }
      TestBed.resetTestingModule();
      await setup(['ROLE_DOCTOR'], []);
      component.openSpecimens(order({ status: 'RECEIVED' }));
      expect(component.canReject(received)).toBeFalse();
    });

    it('the order detail shows the doctor why a specimen was rejected', async () => {
      const o = order({ status: 'ORDERED' });
      await setup(['ROLE_DOCTOR'], [o]);
      labService.listSpecimens.and.returnValue(
        of([{ ...received, status: 'REJECTED', rejectionReason: 'Tube inadapté' } as LabSpecimen]),
      );

      component.viewOrder(o);
      fixture.detectChanges();

      expect(
        (fixture.nativeElement as HTMLElement).querySelector(
          '[data-testid="lab-order-rejected-sp-9"]',
        )?.textContent,
      ).toContain('Tube inadapté');
    });
  });

  // QA D4145 (r81, r82): a completed culture order showed no result and no link to its report.
  it('QA D4145 — a culture order shows its report, the organisms and a link to Microbiologie', async () => {
    const o = order({ status: 'COMPLETED', labTestCulture: true, patientId: 'pat-1' });
    await setup(['ROLE_DOCTOR'], [o]);
    labService.listSpecimens.and.returnValue(of([]));
    const micro = TestBed.inject(MicroService);
    spyOn(micro, 'listForPatient').and.returnValue(
      of([
        {
          id: 'cul-1',
          labOrderId: o.id,
          status: 'FINAL',
          growthResult: 'GROWTH',
          createdAt: '2026-11-28T10:00:00',
          finalizedAt: '2026-11-28T16:00:00',
          isolates: [{ id: 'i-1', organismName: 'Escherichia coli' }],
        },
        { id: 'cul-other', labOrderId: 'another-order', status: 'FINAL', isolates: [] },
      ] as unknown as MicroCultureResponse[]),
    );

    component.viewOrder(o);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(micro.listForPatient).toHaveBeenCalledWith('pat-1');
    expect(host.querySelector('[data-testid="detail-culture-cul-1"]')?.textContent).toContain(
      'Escherichia coli',
    );
    expect(host.querySelector('[data-testid="detail-culture-link-cul-1"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="detail-culture-cul-other"]')).toBeNull();
  });

  it('QA D227: the specimens modal names the order by its short code, not the raw UUID', async () => {
    await setup(['ROLE_LAB_SCIENTIST'], []);
    labService.listSpecimens.and.returnValue(of([]));
    const uuid = '3f2a9c1e-7b4d-4e8a-9c21-0d5e6f7a8b9c';

    component.openSpecimens(order({ labOrderCode: uuid }));
    fixture.detectChanges();

    const title =
      (fixture.nativeElement as HTMLElement).querySelector('.modal-header h2')?.textContent ?? '';
    expect(title).toContain('#3F2A9C1E');
    expect(title).not.toContain(uuid);
  });

  it('QA D177: picking a patient lists their encounters instead of asking for an id', async () => {
    await setup(['ROLE_DOCTOR'], []);
    const encounters = TestBed.inject(EncounterService);
    spyOn(encounters, 'list').and.returnValue(
      of([
        { id: 'e-old', encounterDate: '2026-09-01T08:00:00' },
        { id: 'e-new', encounterDate: '2026-10-01T08:00:00' },
      ] as EncounterResponse[]),
    );

    component.selectPatient({ id: 'p-1', firstName: 'A', lastName: 'D' } as PatientResponse);

    expect(encounters.list).toHaveBeenCalledWith(jasmine.objectContaining({ patientId: 'p-1' }));
    expect(component.patientEncounters().map((e) => e.id)).toEqual(['e-new', 'e-old']);
  });

  describe('R118 M-1: the order form after a failed read of the assignments', () => {
    afterEach(() => {
      assignmentsAtOpen = undefined as never;
    });

    it('is not refused until a reload: the next submit reads again and the order is sent', async () => {
      assignmentsAtOpen = () => throwError(() => ({ status: 0 }));
      await setup(['ROLE_DOCTOR'], []);
      component.openCreate();
      component.form.clinicalIndication = 'typed before the failure';

      // The read is still failing: nothing is sent, the user is told, the form stays as typed.
      component.submitForm();
      expect(labService.createOrder).not.toHaveBeenCalled();
      expect(toast.error).toHaveBeenCalledWith('R118.ASSIGNMENT_NOT_LOADED');
      expect(component.showModal()).toBeTrue();
      expect(component.form.clinicalIndication).toBe('typed before the failure');

      // The network is back: no reload, the same form is sent with the assignment.
      profileService.getAssignments.and.returnValue(of([{ id: 'assign-9', active: true }]));
      component.submitForm();
      expect(labService.createOrder).toHaveBeenCalledWith(
        jasmine.objectContaining({
          assignmentId: 'assign-9',
          clinicalIndication: 'typed before the failure',
        }),
      );
    });

    it('gives a form opened before the answer arrived its assignment', async () => {
      const late = new Subject<{ id: string; active: boolean }[]>();
      assignmentsAtOpen = () => late.asObservable();
      await setup(['ROLE_DOCTOR'], []);
      component.openCreate();
      expect(component.form.assignmentId).toBe('');

      late.next([{ id: 'assign-late', active: true }]);
      late.complete();
      expect(component.form.assignmentId).toBe('assign-late');
    });

    it('sends the assignment held at the acting hospital, not the first active one', async () => {
      assignmentsAtOpen = () =>
        of([
          { id: 'assign-elsewhere', hospitalId: 'another-hospital', active: true },
          { id: 'assign-here', hospitalId: HOSPITAL_A, active: true },
        ]);
      await setup(['ROLE_DOCTOR'], []);
      component.openCreate();
      expect(component.form.assignmentId).toBe('assign-here');
    });
  });

  it('does not fetch the laboratories for a user who cannot place orders', async () => {
    await setup(['ROLE_LAB_SCIENTIST'], []);

    expect(labService.listPerformingLabs).not.toHaveBeenCalled();
    expect(component.performingLabs()).toEqual([]);
  });

  it('sends the chosen laboratory, and an explicit null for an in-house order', async () => {
    await setup(['ROLE_DOCTOR'], []);

    component.openCreate();
    component.form.performingHospitalId = LAB_B;
    component.submitForm();
    expect(labService.createOrder).toHaveBeenCalledWith(
      jasmine.objectContaining({ performingHospitalId: LAB_B }),
    );

    // Null, never absent: the API reads an absent field as "keep the current
    // laboratory", so an omitted one would strand an outsourced order.
    component.openCreate();
    component.form.performingHospitalId = '';
    component.submitForm();
    const payload = labService.createOrder.calls.mostRecent().args[0];
    expect(payload.performingHospitalId).toBeNull();
    expect('performingHospitalId' in payload).toBeTrue();
  });

  describe('multiple test orders', () => {
    function chooseTwo(): void {
      component.openCreate();
      component.form.patientId = 'patient-1';
      component.form.hospitalId = HOSPITAL_A;
      component.labTestDefs.set([
        {
          id: 'test-1',
          testName: 'Test one',
          testCode: 'ONE',
          isActive: true,
          approvalStatus: 'ACTIVE',
        },
        {
          id: 'test-2',
          testName: 'Test two',
          testCode: 'TWO',
          isActive: true,
          approvalStatus: 'ACTIVE',
        },
      ] as LabTestDefinition[]);
      component.form.labTestDefinitionId = 'test-1';
      component.onTestDefChange('test-1');
      component.toggleAdditionalTest('test-2', true);
    }

    afterEach(() => sessionStorage.removeItem('lab.pendingBatch'));

    it('allows cancellation during preview and ignores the late result', async () => {
      await setup(['ROLE_DOCTOR'], []);
      chooseTwo();
      const pending = new Subject<never[]>();
      labService.checkDuplicates.and.returnValue(pending);
      component.submitForm();
      component.toggleAdditionalTest('test-2', false);
      expect(component.additionalTestIds()).toEqual(['test-2']);
      component.closeModal();
      chooseTwo();
      pending.next([]);
      pending.complete();
      expect(labService.createOrder).not.toHaveBeenCalled();
    });

    it('decides each duplicate independently before writing', async () => {
      await setup(['ROLE_DOCTOR'], []);
      chooseTwo();
      const match = {
        orderId: 'previous',
        labOrderCode: 'LAB-1',
        labTestName: 'Test',
        status: 'ORDERED',
      };
      labService.checkDuplicates.and.returnValues(
        of([match]),
        of([{ ...match, orderId: 'other' }]),
      );
      component.submitForm();
      component.skipDuplicate();
      expect(labService.createOrder).not.toHaveBeenCalled();
      component.orderAnyway();
      expect(labService.createOrder).toHaveBeenCalledTimes(1);
      expect(labService.createOrder.calls.first().args[0].acknowledgedDuplicateOrderIds).toEqual([
        'other',
      ]);
    });

    for (const skipFirst of [true, false]) {
      it(
        'keeps a skipped ' +
          (skipFirst ? 'primary' : 'additional') +
          ' test out of a refused retry',
        async () => {
          await setup(['ROLE_DOCTOR'], []);
          chooseTwo();
          const match = {
            orderId: 'earlier',
            labOrderCode: 'LAB-1',
            labTestName: 'Test',
            status: 'ORDERED',
          };
          labService.checkDuplicates.and.returnValues(
            of(skipFirst ? [match] : []),
            of(skipFirst ? [] : [match]),
            throwError(() => ({ status: 0 })),
          );
          labService.createOrder.and.returnValues(
            throwError(() => ({ status: 400 })),
            of(order({})),
          );
          component.submitForm();
          component.skipDuplicate();
          expect(component.showModal()).toBeTrue();
          component.submitForm();
          expect(
            labService.createOrder.calls.allArgs().map((args) => args[0].labTestDefinitionId),
          ).toEqual(Array(2).fill(skipFirst ? 'test-2' : 'test-1'));
        },
      );
    }

    it('keeps a refused first order editable', async () => {
      await setup(['ROLE_DOCTOR'], []);
      chooseTwo();
      labService.createOrder.and.returnValue(throwError(() => ({ status: 400 })));
      component.submitForm();
      expect(component.showModal()).toBeTrue();
      expect(component.saving()).toBeFalse();
      expect(sessionStorage.getItem('lab.pendingBatch')).toBeNull();
    });

    it('restores a generic warning after reload', async () => {
      sessionStorage.setItem('lab.pendingBatch', '1');
      await setup(['ROLE_DOCTOR'], []);
      expect(component.batchOutcomeError()).toBe('LAB.MULTI.CHECK_ORDERS');
      component.dismissBatchOutcome();
      expect(sessionStorage.getItem('lab.pendingBatch')).toBeNull();
    });

    it('checks each selected test and creates a separate order with its own definition', async () => {
      await setup(['ROLE_DOCTOR'], []);
      chooseTwo();
      component.submitForm();
      expect(labService.checkDuplicates).toHaveBeenCalledTimes(2);
      expect(labService.createOrder).toHaveBeenCalledTimes(2);
      expect(labService.createOrder.calls.argsFor(0)[0]).toEqual(
        jasmine.objectContaining({ labTestDefinitionId: 'test-1', testCode: 'ONE' }),
      );
      expect(labService.createOrder.calls.argsFor(1)[0]).toEqual(
        jasmine.objectContaining({ labTestDefinitionId: 'test-2', testCode: 'TWO' }),
      );
    });

    it('waits for duplicate acknowledgement and attaches it only to the matching test', async () => {
      await setup(['ROLE_DOCTOR'], []);
      chooseTwo();
      const duplicate = {
        orderId: 'previous',
        labOrderCode: 'LAB-1',
        labTestName: 'Test two',
        status: 'ORDERED',
      };
      labService.checkDuplicates.and.returnValues(of([]), of([duplicate]));
      component.submitForm();
      expect(labService.createOrder).not.toHaveBeenCalled();
      component.orderAnyway();
      expect(
        labService.createOrder.calls.argsFor(0)[0].acknowledgedDuplicateOrderIds,
      ).toBeUndefined();
      expect(labService.createOrder.calls.argsFor(1)[0].acknowledgedDuplicateOrderIds).toEqual([
        'previous',
      ]);
    });

    it('stops after an uncertain failure and tells the user to check created orders', async () => {
      await setup(['ROLE_DOCTOR'], []);
      chooseTwo();
      labService.createOrder.and.returnValues(
        of(order({})),
        throwError(() => ({ status: 0 })),
      );
      component.submitForm();
      expect(labService.createOrder).toHaveBeenCalledTimes(2);
      expect(toast.error).toHaveBeenCalledWith('LAB.MULTI.PARTIAL_OR_UNKNOWN');
      expect(component.showModal()).toBeFalse();
      fixture.detectChanges();
      expect(
        fixture.nativeElement.querySelector('[data-testid="lab-batch-outcome-error"]')?.textContent,
      ).toContain('LAB.MULTI.PARTIAL_OR_UNKNOWN');
    });

    it('keeps the partial outcome and server refusal visible after closing the form', async () => {
      await setup(['ROLE_DOCTOR'], []);
      chooseTwo();
      labService.createOrder.and.returnValues(
        of(order({})),
        throwError(() => ({ status: 400, error: { message: 'Synthetic refusal' } })),
      );
      component.submitForm();
      fixture.detectChanges();
      const alert = fixture.nativeElement.querySelector('[data-testid="lab-batch-outcome-error"]');
      expect(alert?.getAttribute('role')).toBe('alert');
      expect(alert?.textContent).toContain('LAB.MULTI.PARTIAL_OR_UNKNOWN');
      expect(alert?.textContent).toContain('Synthetic refusal');
    });

    it('retains the partial outcome through opening and cancelling a retry until dismissed', async () => {
      await setup(['ROLE_DOCTOR'], []);
      chooseTwo();
      labService.createOrder.and.returnValues(
        of(order({})),
        throwError(() => ({ status: 400, error: { message: 'Synthetic refusal' } })),
      );
      component.submitForm();
      fixture.detectChanges();
      component.openCreate();
      fixture.detectChanges();
      const modalAlert = fixture.nativeElement.querySelector(
        '[data-testid="lab-batch-outcome-modal"]',
      );
      expect(modalAlert?.getAttribute('role')).toBe('alert');
      expect(modalAlert?.textContent).toContain('Synthetic refusal');
      component.closeModal();
      fixture.detectChanges();
      const pageAlert = fixture.nativeElement.querySelector(
        '[data-testid="lab-batch-outcome-error"]',
      );
      expect(pageAlert?.textContent).toContain('Synthetic refusal');
      pageAlert.querySelector('button').click();
      fixture.detectChanges();
      expect(component.batchOutcomeError()).toBe('');
      expect(
        fixture.nativeElement.querySelector('[data-testid="lab-batch-outcome-error"]'),
      ).toBeNull();
    });

    it('warns instead of reporting success if navigation interrupts an order', async () => {
      await setup(['ROLE_DOCTOR'], []);
      chooseTwo();
      const pending = new Subject<LabOrderResponse>();
      labService.createOrder.and.returnValues(of(order({})), pending);
      component.submitForm();
      fixture.destroy();
      expect(toast.error).toHaveBeenCalledWith('LAB.MULTI.PARTIAL_OR_UNKNOWN');
      expect(toast.success).not.toHaveBeenCalledWith('LAB.MULTI.CREATED');
    });
  });

  describe('the duplicate-order warning', () => {
    const earlier = {
      orderId: 'o-earlier',
      labOrderCode: 'LAB-000023',
      labTestName: 'Fasting glucose',
      status: 'ORDERED',
    };

    it('shows the warning and sends nothing until "Order anyway"', async () => {
      await setup(['ROLE_DOCTOR'], []);
      labService.checkDuplicates.and.returnValue(of([earlier]));

      component.openCreate();
      component.form.patientId = 'p-1';
      component.form.labTestDefinitionId = 'def-glu';
      component.submitForm();

      expect(labService.checkDuplicates).toHaveBeenCalledWith('p-1', 'def-glu', jasmine.anything());
      expect(labService.createOrder).not.toHaveBeenCalled();
      expect(component.duplicateMatches()).toEqual([earlier]);
      fixture.detectChanges();
      const warning = fixture.nativeElement.querySelector('[data-testid="lab-duplicate-warning"]');
      expect(warning?.textContent).toContain('LAB-000023');

      component.orderAnyway();
      expect(labService.createOrder).toHaveBeenCalledOnceWith(
        jasmine.objectContaining({ acknowledgedDuplicateOrderIds: ['o-earlier'] }),
      );
      expect(component.duplicateMatches()).toEqual([]);
    });

    it('sends the order without an acknowledgement when there is no duplicate', async () => {
      await setup(['ROLE_DOCTOR'], []);

      component.openCreate();
      component.submitForm();

      const payload = labService.createOrder.calls.mostRecent().args[0];
      expect('acknowledgedDuplicateOrderIds' in payload).toBeFalse();
    });

    it('never blocks the order when the check itself fails', async () => {
      await setup(['ROLE_DOCTOR'], []);
      labService.checkDuplicates.and.returnValue(throwError(() => new Error('down')));

      component.openCreate();
      component.submitForm();

      expect(labService.createOrder).toHaveBeenCalledTimes(1);
    });

    // Rex on #1150: a late preview reply never places an order.
    it('ignores a preview reply that arrives after the form was closed', async () => {
      await setup(['ROLE_DOCTOR'], []);
      const reply = new Subject<(typeof earlier)[]>();
      labService.checkDuplicates.and.returnValue(reply);

      component.openCreate();
      component.submitForm();
      component.closeModal();
      reply.next([]);

      expect(labService.createOrder).not.toHaveBeenCalled();
      expect(component.saving()).toBeFalse();
    });

    it('ignores a preview reply about a patient or test no longer on the form', async () => {
      await setup(['ROLE_DOCTOR'], []);
      const reply = new Subject<(typeof earlier)[]>();
      labService.checkDuplicates.and.returnValue(reply);

      component.openCreate();
      component.form.labTestDefinitionId = 'def-glu';
      component.submitForm();
      component.form.labTestDefinitionId = 'def-hgb';
      reply.next([]);

      expect(labService.createOrder).not.toHaveBeenCalled();
      expect(component.duplicateMatches()).toEqual([]);
      expect(component.saving()).toBeFalse();
    });

    it('keeps the write lock when the dialog is closed and reopened during a save', async () => {
      // Rex on #1150: closing released the lock, so a reopened form sent a second order.
      await setup(['ROLE_DOCTOR'], []);
      const written = new Subject<LabOrderResponse>();
      labService.createOrder.and.returnValue(written);

      component.openCreate();
      component.submitForm();
      expect(labService.createOrder).toHaveBeenCalledTimes(1);
      component.closeModal();
      expect(component.saving()).toBeTrue();
      component.openCreate();
      component.submitForm();
      component.orderAnyway();
      expect(labService.createOrder).toHaveBeenCalledTimes(1);

      written.next(order({}));
      expect(component.saving()).toBeFalse();
      component.openCreate();
      component.submitForm();
      expect(labService.createOrder).toHaveBeenCalledTimes(2);
    });

    it('tells the clinician about a duplicate the server found when placing the order', async () => {
      // Rex on #1150: the preview saw none (or failed); the server's own check is not dropped.
      await setup(['ROLE_DOCTOR'], []);
      labService.createOrder.and.returnValue(
        of(
          order({
            duplicateOfRecentOrder: true,
            duplicateAcknowledged: false,
            duplicateMatches: [{ orderId: 'o-earlier', labOrderCode: 'LAB-000023' }],
          }),
        ),
      );

      component.openCreate();
      component.submitForm();

      expect(toast.warning).toHaveBeenCalledTimes(1);
    });

    it('says nothing more when the duplicate the server found was the one acknowledged', async () => {
      await setup(['ROLE_DOCTOR'], []);
      labService.createOrder.and.returnValue(
        of(order({ duplicateOfRecentOrder: true, duplicateAcknowledged: true })),
      );

      component.openCreate();
      component.submitForm();

      expect(toast.warning).not.toHaveBeenCalled();
    });

    it('places no order from a preview reply that arrives after leaving the page', async () => {
      // Rex on #1150: the preview's subscription ends with the component.
      await setup(['ROLE_DOCTOR'], []);
      const reply = new Subject<(typeof earlier)[]>();
      labService.checkDuplicates.and.returnValue(reply);

      component.openCreate();
      component.submitForm();
      fixture.destroy();
      reply.next([]);
      reply.error(new Error('late'));

      expect(reply.observed).toBeFalse();
      expect(labService.createOrder).not.toHaveBeenCalled();
    });

    it('ignores the reply of an older check once a newer one was asked', async () => {
      await setup(['ROLE_DOCTOR'], []);
      const first = new Subject<(typeof earlier)[]>();
      const second = new Subject<(typeof earlier)[]>();
      labService.checkDuplicates.and.returnValues(first, second);

      component.openCreate();
      component.submitForm();
      component.submitForm();
      first.next([]);
      expect(labService.createOrder).not.toHaveBeenCalled();

      second.next([earlier]);
      expect(component.duplicateMatches()).toEqual([earlier]);
      expect(labService.createOrder).not.toHaveBeenCalled();
    });

    it('asks again instead of acknowledging a warning about another test', async () => {
      await setup(['ROLE_DOCTOR'], []);
      labService.checkDuplicates.and.returnValue(of([earlier]));

      component.openCreate();
      component.form.labTestDefinitionId = 'def-glu';
      component.submitForm();
      component.form.labTestDefinitionId = 'def-hgb';
      labService.checkDuplicates.and.returnValue(of([]));
      component.orderAnyway();

      expect(labService.checkDuplicates).toHaveBeenCalledTimes(2);
      const payload = labService.createOrder.calls.mostRecent().args[0];
      expect(payload.labTestDefinitionId).toBe('def-hgb');
      expect('acknowledgedDuplicateOrderIds' in payload).toBeFalse();
    });

    it('goes back to the form without ordering', async () => {
      await setup(['ROLE_DOCTOR'], []);
      labService.checkDuplicates.and.returnValue(of([earlier]));

      component.openCreate();
      component.submitForm();
      component.dismissDuplicateWarning();

      expect(component.duplicateMatches()).toEqual([]);
      expect(labService.createOrder).not.toHaveBeenCalled();
    });
  });

  it('brings an outsourced order back in-house from the edit form', async () => {
    const outgoing = order({
      performingHospitalId: LAB_B,
      performingHospitalName: 'Central Laboratory B',
    });
    await setup(['ROLE_DOCTOR'], [outgoing]);

    component.openEdit(outgoing);
    expect(component.form.performingHospitalId).toBe(LAB_B);

    component.form.performingHospitalId = '';
    component.submitForm();

    const payload = labService.updateOrder.calls.mostRecent().args[1];
    expect(payload.performingHospitalId).toBeNull();
  });

  it('tells the laboratory who ordered an incoming external order', async () => {
    const incoming = order({
      hospitalName: 'Ordering Hospital A',
      performingHospitalId: LAB_B,
      performingHospitalName: 'Central Laboratory B',
    });
    await setup(['ROLE_LAB_SCIENTIST'], [incoming], LAB_B);

    expect(component.isIncomingExternal(incoming)).toBeTrue();
    expect(component.isSentOut(incoming)).toBeFalse();
    const hint: HTMLElement = fixture.nativeElement.querySelector(
      '[data-testid="routing-incoming"]',
    );
    expect(hint).withContext('ordered-by hint').not.toBeNull();
    expect(hint.textContent).toContain('Ordering Hospital A');
    expect(fixture.nativeElement.querySelector('[data-testid="routing-outgoing"]')).toBeNull();

    // Each hospital once: the primary line is this laboratory, the hint is
    // who sent the order. Naming the ordering hospital on both lines left
    // the laboratory unnamed and told the reader nothing twice.
    const cell: HTMLElement = fixture.nativeElement.querySelector('.data-row td:nth-child(5)');
    expect(cell.querySelector('.cell-primary')!.textContent).toContain('Central Laboratory B');
    expect(cell.textContent!.match(/Ordering Hospital A/g)!.length).toBe(1);
    expect(component.actingHospitalName(incoming)).toBe('Central Laboratory B');
    expect(component.counterpartHospitalName(incoming)).toBe('Ordering Hospital A');
    expect(component.counterpartLabelKey(incoming)).toBe('LAB.ORDERED_BY');
  });

  it('tells the ordering hospital where an order was sent', async () => {
    const outgoing = order({
      performingHospitalId: LAB_B,
      performingHospitalName: 'Central Laboratory B',
    });
    await setup(['ROLE_DOCTOR'], [outgoing]);

    expect(component.isSentOut(outgoing)).toBeTrue();
    expect(component.isIncomingExternal(outgoing)).toBeFalse();
    const hint: HTMLElement = fixture.nativeElement.querySelector(
      '[data-testid="routing-outgoing"]',
    );
    expect(hint).withContext('sent-to hint').not.toBeNull();
    expect(hint.textContent).toContain('Central Laboratory B');

    // The other side of the same relationship: our hospital on the primary
    // line, the laboratory it went to on the hint, each named once.
    const cell: HTMLElement = fixture.nativeElement.querySelector('.data-row td:nth-child(5)');
    expect(cell.querySelector('.cell-primary')!.textContent).toContain('Ordering Hospital A');
    expect(cell.textContent!.match(/Central Laboratory B/g)!.length).toBe(1);
    expect(component.counterpartLabelKey(outgoing)).toBe('LAB.SENT_TO');

    component.viewOrder(outgoing);
    fixture.detectChanges();
    const detail: HTMLElement = fixture.nativeElement.querySelector(
      '[data-testid="detail-performing-lab"]',
    );
    expect(detail).withContext('detail field').not.toBeNull();
    expect(detail.textContent).toContain('Central Laboratory B');
    // The HOSPITAL field above it names our own hospital, not the lab again.
    const hospitalField = Array.from(
      fixture.nativeElement.querySelectorAll('.detail-field') as NodeListOf<HTMLElement>,
    ).find((f) => f.textContent!.includes('ENCOUNTERS.HOSPITAL'));
    expect(hospitalField!.textContent).toContain('Ordering Hospital A');
    expect(hospitalField!.textContent).not.toContain('Central Laboratory B');
  });

  it('offers the performing laboratory no Edit or Delete on an incoming order', async () => {
    // PUT and DELETE are the ordering hospital's; a button the backend 404s
    // teaches the laboratory to distrust its own worklist.
    const incoming = order({
      performingHospitalId: LAB_B,
      performingHospitalName: 'Central Laboratory B',
    });
    await setup(['ROLE_LAB_SCIENTIST'], [incoming], LAB_B);

    expect(fixture.nativeElement.querySelector('.edit-link')).toBeNull();
    expect(fixture.nativeElement.querySelector('.delete-link')).toBeNull();
    expect(fixture.nativeElement.querySelector('.view-link'))
      .withContext('viewing stays available')
      .not.toBeNull();
  });

  it('keeps Edit for the clinician of the hospital that placed the order', async () => {
    const outgoing = order({
      performingHospitalId: LAB_B,
      performingHospitalName: 'Central Laboratory B',
    });
    await setup(['ROLE_DOCTOR'], [outgoing]);

    expect(fixture.nativeElement.querySelector('.edit-link')).not.toBeNull();
    // QA D527: DELETE /lab-orders/{id} admits ADMIN and SUPER_ADMIN only.
    expect(fixture.nativeElement.querySelector('.delete-link')).toBeNull();
  });

  /** The trash only: the cancel button shares its class. */
  const trash = () =>
    fixture.nativeElement.querySelector('.delete-link:not([data-testid^="lab-cancel-"])');

  it('keeps Delete for a super-admin who is also the lab manager at the hospital', async () => {
    await setup(['ROLE_SUPER_ADMIN', 'ROLE_LAB_MANAGER'], [order({})]);

    expect(trash()).not.toBeNull();
  });

  it('r96: a super-admin alone is not offered Delete, nor a lab manager, nor a role held elsewhere', async () => {
    await setup(['ROLE_SUPER_ADMIN'], [order({})]);
    expect(trash()).toBeNull();

    TestBed.resetTestingModule();
    await setup(['ROLE_LAB_MANAGER'], [order({})]);
    expect(trash()).toBeNull();

    // The lab role is in the token but not held at this hospital: the server refuses there.
    TestBed.resetTestingModule();
    labQualityHere = false;
    await setup(['ROLE_SUPER_ADMIN', 'ROLE_LAB_DIRECTOR'], [order({})]);
    expect(trash()).toBeNull();
  });

  describe('a save answered after its dialog was closed and another opened (Rex P2 on #1150)', () => {
    it('does not close, reset or toast over the dialog opened since, yet refreshes the list', async () => {
      await setup(['ROLE_DOCTOR'], []);
      const reply = new Subject<LabOrderResponse>();
      labService.createOrder.and.returnValue(reply);

      component.openCreate();
      component.submitForm();
      expect(component.saving()).toBeTrue();
      component.closeModal();
      component.openCreate();
      component.form.testName = 'typed in the new dialog';
      labService.listOrders.calls.reset();

      reply.next(order({}));

      expect(component.showModal()).toBeTrue();
      expect(component.form.testName).toBe('typed in the new dialog');
      expect(toast.success).not.toHaveBeenCalled();
      expect(component.saving()).withContext('the write lock is released').toBeFalse();
      expect(labService.listOrders).toHaveBeenCalled();
    });

    it('names the operation that finished, not the one now open', async () => {
      await setup(['ROLE_DOCTOR'], []);
      const reply = new Subject<LabOrderResponse>();
      labService.updateOrder.and.returnValue(reply);

      component.openEdit(order({ id: 'o-1' }));
      component.submitForm();
      reply.next(order({ id: 'o-1' }));

      expect(toast.success).toHaveBeenCalledOnceWith('LAB.TOAST.UPDATED');
      expect(component.showModal()).toBeFalse();
    });

    it('does not show an old failure over the dialog opened since', async () => {
      await setup(['ROLE_DOCTOR'], []);
      const reply = new Subject<LabOrderResponse>();
      labService.createOrder.and.returnValue(reply);

      component.openCreate();
      component.submitForm();
      component.closeModal();
      component.openEdit(order({ id: 'o-1' }));
      reply.error({ status: 500 });

      expect(toast.error).not.toHaveBeenCalled();
      expect(component.showModal()).toBeTrue();
      expect(component.saving()).toBeFalse();
    });

    it('a void answered late leaves the next void dialog open and silent', async () => {
      await setup(['ROLE_LAB_DIRECTOR'], []);
      const reply = new Subject<LabOrderResponse>();
      labService.voidOrder.and.returnValue(reply);
      const a = order({ id: 'o-a', status: 'COMPLETED' });
      const b = order({ id: 'o-b', status: 'COMPLETED' });

      component.openVoid(a);
      component.voidReason.set('Wrong patient');
      component.executeVoid();
      component.closeVoid();
      component.openVoid(b);
      reply.next(order({ id: 'o-a' }));

      expect(component.voidingOrder()).toBe(b);
      expect(toast.success).not.toHaveBeenCalled();
      expect(component.voiding()).toBeFalse();
    });

    it('a delete answered late leaves the next confirmation open and silent', async () => {
      await setup(['ROLE_DOCTOR'], []);
      const reply = new Subject<void>();
      labService.deleteOrder.and.returnValue(reply);
      const a = order({ id: 'o-a' });
      const b = order({ id: 'o-b' });

      component.confirmDelete(a);
      component.executeDelete();
      component.cancelDelete();
      component.confirmDelete(b);
      reply.next();

      expect(component.deletingOrder()).toBe(b);
      expect(component.showDeleteConfirm()).toBeTrue();
      expect(toast.success).not.toHaveBeenCalled();
    });

    it('an approval answered late leaves the next approval dialog open and silent', async () => {
      await setup(['ROLE_LAB_DIRECTOR'], []);
      const reply = new Subject<LabTestDefinition>();
      labService.submitApprovalAction.and.returnValue(reply);
      const a = { id: 'def-a' } as LabTestDefinition;
      const b = { id: 'def-b' } as LabTestDefinition;

      component.openApprovalModal(a);
      component.approvalAction.set('APPROVE');
      component.submitApprovalAction();
      component.closeApprovalModal();
      component.openApprovalModal(b);
      reply.next({ id: 'def-a', approvalStatus: 'APPROVED' } as LabTestDefinition);

      expect(component.approvalTarget()).toBe(b);
      expect(component.showApprovalModal()).toBeTrue();
      expect(toast.success).not.toHaveBeenCalled();
      expect(component.processingApproval()).toBeFalse();
    });

    it('asks the reason only for a sample collected before its order, and sends it', async () => {
      await setup(['ROLE_LAB_TECH'], []);
      labService.createSpecimen.and.returnValue(new Subject<LabSpecimen>());
      component.openSpecimens(
        order({ id: 'o-a', status: 'ORDERED', orderDatetime: '2026-12-01T09:10:42' }),
      );
      component.specimenForm.specimenType = 'BLOOD';
      const reason = () => fixture.nativeElement.querySelector('#specimen-before-order');

      component.specimenForm.collectedAt = toLocalInputValue('2026-12-01T09:30:00');
      fixture.detectChanges();
      expect(reason()).toBeNull();
      expect(component.specimenRefusal()).toBeFalse();

      component.specimenForm.collectedAt = toLocalInputValue('2026-12-01T08:55:00');
      fixture.detectChanges();
      expect(reason()).toBeTruthy();
      expect(component.specimenRefusal()).toBeTrue();
      component.collectSpecimen();
      expect(labService.createSpecimen).not.toHaveBeenCalled();

      component.specimenForm.collectedBeforeOrderReason = '  Emergency, ordered afterwards ';
      component.collectSpecimen();
      expect(labService.createSpecimen).toHaveBeenCalledOnceWith(
        'o-a',
        jasmine.objectContaining({
          collectedAt: toServerDateTime(component.specimenForm.collectedAt),
          collectedBeforeOrderReason: 'Emergency, ordered afterwards',
        }),
      );
    });

    it('a specimen collected late does not reset or reload another order specimens', async () => {
      await setup(['ROLE_LAB_TECH'], []);
      const reply = new Subject<LabSpecimen>();
      labService.createSpecimen.and.returnValue(reply);

      component.openSpecimens(order({ id: 'o-a', status: 'ORDERED' }));
      component.specimenForm.specimenType = 'BLOOD';
      component.collectSpecimen();
      component.closeSpecimens();
      component.openSpecimens(order({ id: 'o-b', status: 'ORDERED' }));
      component.specimenForm.specimenType = 'typed for b';
      labService.listSpecimens.calls.reset();

      reply.next({ id: 's-1' } as LabSpecimen);

      expect(component.specimenForm.specimenType).toBe('typed for b');
      expect(labService.listSpecimens).not.toHaveBeenCalled();
      expect(toast.success).not.toHaveBeenCalled();
      expect(component.specimenSaving()).toBeFalse();
    });

    it('a rejection answered late leaves the next rejection dialog open and silent', async () => {
      await setup(['ROLE_LAB_TECH'], []);
      const reply = new Subject<LabSpecimen>();
      labService.rejectSpecimen.and.returnValue(reply);
      const sa = { id: 's-a', status: 'COLLECTED' } as LabSpecimen;
      const sb = { id: 's-b', status: 'COLLECTED' } as LabSpecimen;

      component.openSpecimens(order({ id: 'o-a', status: 'COLLECTED' }));
      component.openReject(sa);
      component.rejectReason.set('Hemolysed');
      component.executeReject();
      component.closeReject();
      component.openReject(sb);
      labService.listOrders.calls.reset();
      reply.next(sa);

      expect(component.rejectingSpecimen()).toBe(sb);
      expect(toast.success).not.toHaveBeenCalled();
      expect(component.rejecting()).toBeFalse();
      expect(labService.listOrders).toHaveBeenCalled();
    });
  });

  describe('QA D4148: an order is cancelled by its prescriber before collection, then by the lab', () => {
    const cancelButton = (id: string) =>
      fixture.nativeElement.querySelector(
        `[data-testid="lab-cancel-${id}"]`,
      ) as HTMLButtonElement | null;
    const signedInAs = (id: string) =>
      auth.getUserProfile.and.returnValue({
        id,
        staffId: 'staff-1',
      } as unknown as ReturnType<AuthService['getUserProfile']>);

    it('the prescriber is offered « annuler » on their own order while nothing was collected', async () => {
      await setup(['ROLE_DOCTOR'], [order({ id: 'mine', orderingStaffUserId: 'dr-me' })]);
      signedInAs('dr-me');

      for (const status of ['ORDERED', 'PENDING']) {
        expect(component.canCancelOrder(order({ status, orderingStaffUserId: 'dr-me' })))
          .withContext(status)
          .toBeTrue();
      }
      for (const status of ['COLLECTED', 'RECEIVED', 'IN_PROGRESS', 'RESULTED', 'COMPLETED']) {
        expect(component.canCancelOrder(order({ status, orderingStaffUserId: 'dr-me' })))
          .withContext(status)
          .toBeFalse();
      }
      expect(component.canCancelOrder(order({ orderingStaffUserId: 'a-colleague' })))
        .withContext('a colleague’s order')
        .toBeFalse();
      expect(component.canCancelOrder(order({ orderingStaffUserId: null })))
        .withContext('no prescriber account on the order')
        .toBeFalse();
    });

    it('the laboratory manager cancels until a result exists, with a reason', async () => {
      await setup(
        ['ROLE_LAB_MANAGER'],
        [order({ id: 'received', status: 'RECEIVED' }), order({ id: 'done', status: 'COMPLETED' })],
      );
      labService.cancelOrder.and.returnValue(of(order({ id: 'received', status: 'CANCELLED' })));

      expect(cancelButton('done'))
        .withContext('a completed order is voided, not cancelled')
        .toBeNull();
      cancelButton('received')!.click();
      fixture.detectChanges();
      expect(component.cancellingOrder()?.id).toBe('received');
      expect(fixture.nativeElement.querySelector('app-reason-dialog')).not.toBeNull();

      labService.listOrders.calls.reset();
      component.confirmCancelOrder(component.cancellingOrder()!, 'Tube hémolysé');

      expect(labService.cancelOrder).toHaveBeenCalledOnceWith('received', 'Tube hémolysé');
      expect(toast.success).toHaveBeenCalled();
      expect(component.cancellingOrder()).toBeNull();
      expect(labService.listOrders).toHaveBeenCalled();
    });

    it('a refusal keeps the dialog open and shows the server’s reason', async () => {
      await setup(['ROLE_LAB_MANAGER'], [order({ id: 'received', status: 'RECEIVED' })]);
      labService.cancelOrder.and.returnValue(
        throwError(() => ({ status: 400, error: { message: 'Seul le prescripteur…' } })),
      );
      component.cancellingOrder.set(order({ id: 'received', status: 'RECEIVED' }));

      component.confirmCancelOrder(component.cancellingOrder()!, 'x');

      expect(toast.error).toHaveBeenCalledWith('Seul le prescripteur…');
      expect(component.cancellingOrder()).not.toBeNull();
      expect(component.cancelBusy()).toBeFalse();
    });

    it('a performing laboratory is never offered the cancellation of another hospital’s order', async () => {
      await setup(
        ['ROLE_LAB_MANAGER'],
        [order({ id: 'incoming', performingHospitalId: HOSPITAL_A, hospitalId: 'elsewhere' })],
      );

      expect(cancelButton('incoming')).toBeNull();
    });
  });

  describe('QA D820: void a COMPLETED order as entered in error', () => {
    const voidButton = (id: string) =>
      fixture.nativeElement.querySelector(
        `[data-testid="lab-void-${id}"]`,
      ) as HTMLButtonElement | null;

    it('the lab director voids the COMPLETED order, with a reason, never a delete', async () => {
      await setup(['ROLE_LAB_DIRECTOR'], [order({ id: 'lab-35', status: 'COMPLETED' })]);
      labService.voidOrder.and.returnValue(of(order({ id: 'lab-35', status: 'ENTERED_IN_ERROR' })));

      voidButton('lab-35')!.click();
      fixture.detectChanges();
      const confirm = fixture.nativeElement.querySelector(
        '[data-testid="lab-void-confirm"]',
      ) as HTMLButtonElement;
      expect(isSubmitBlocked(confirm)).withContext('no reason yet').toBeTrue();

      const reason = fixture.nativeElement.querySelector(
        '[data-testid="lab-void-reason"]',
      ) as HTMLTextAreaElement;
      reason.value = '   ';
      reason.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      expect(isSubmitBlocked(confirm)).withContext('spaces are no reason').toBeTrue();

      reason.value = '  Wrong patient  ';
      reason.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      expect(isSubmitBlocked(confirm)).toBeFalse();
      labService.listOrders.calls.reset();
      confirm.click();
      fixture.detectChanges();

      expect(labService.voidOrder).toHaveBeenCalledOnceWith('lab-35', 'Wrong patient');
      expect(labService.deleteOrder).not.toHaveBeenCalled();
      expect(toast.success).toHaveBeenCalled();
      expect(labService.listOrders).toHaveBeenCalled();
      expect(component.voidingOrder()).toBeNull();
    });

    // QA D1284 (round 27; the D1270 sibling): the void reloads the worklist
    // under the loading flag, the row's void button left with the table, and
    // focus fell to APP-LAB. It now waits on the active tab (the table names
    // it) and comes back to the order's row when the list is back.
    it('QA D1284: after a void focus returns to the order row, never the page host', async () => {
      installFocusRescue(document);
      try {
        const settle = async () => {
          await new Promise((resolve) => setTimeout(resolve, 0));
          await new Promise((resolve) => setTimeout(resolve, 0));
        };
        const listed = [
          order({ id: 'lab-35', labOrderCode: 'LAB-000171', status: 'COMPLETED' }),
          order({ id: 'lab-36', labOrderCode: 'LAB-000172', status: 'COMPLETED' }),
        ];
        await setup(['ROLE_LAB_DIRECTOR'], listed);
        const page = fixture.nativeElement as HTMLElement;
        if (!page.isConnected) document.body.appendChild(page);
        const reload = new Subject<LabOrderResponse[]>();
        labService.listOrders.and.returnValue(reload.asObservable());
        labService.voidOrder.and.returnValue(
          of(order({ id: 'lab-35', status: 'ENTERED_IN_ERROR' })),
        );
        const opener = voidButton('lab-35')!;
        opener.focus();
        opener.click();
        fixture.detectChanges();
        await settle();
        const reason = page.querySelector<HTMLTextAreaElement>('[data-testid="lab-void-reason"]')!;
        reason.value = 'Wrong patient';
        reason.dispatchEvent(new Event('input'));
        fixture.detectChanges();
        page.querySelector<HTMLButtonElement>('[data-testid="lab-void-confirm"]')!.click();
        fixture.detectChanges();
        await settle();
        expect(document.activeElement).not.toBe(page);
        expect(document.activeElement).not.toBe(document.body);
        expect(document.activeElement).toBe(page.querySelector('.tabs .tab.active'));

        reload.next([order({ ...listed[0], status: 'ENTERED_IN_ERROR' }), listed[1]]);
        reload.complete();
        fixture.detectChanges();
        await settle();
        const row = [...page.querySelectorAll<HTMLTableRowElement>('tr.data-row')].find(
          (r) => r.cells[0]?.getAttribute('title') === 'LAB-000171',
        );
        if (row) {
          expect(row.contains(document.activeElement)).withContext('the order row').toBeTrue();
        } else {
          expect(document.activeElement).toBe(page.querySelector('.tabs .tab.active'));
        }
      } finally {
        uninstallFocusRescue();
      }
    });

    it('a lab manager is offered it too; a super-admin alone is not (r96)', async () => {
      await setup(['ROLE_LAB_MANAGER'], [order({ id: 'o-1', status: 'COMPLETED' })]);
      expect(voidButton('o-1')).not.toBeNull();
      TestBed.resetTestingModule();
      await setup(['ROLE_SUPER_ADMIN'], [order({ id: 'o-1', status: 'COMPLETED' })]);
      expect(voidButton('o-1')).toBeNull();
    });

    it('the ordering clinician and the bench are not, as the endpoint refuses them', async () => {
      for (const role of [
        'ROLE_DOCTOR',
        'ROLE_NURSE',
        'ROLE_LAB_TECHNICIAN',
        'ROLE_LAB_SCIENTIST',
      ]) {
        TestBed.resetTestingModule();
        await setup([role], [order({ id: 'o-1', status: 'COMPLETED' })]);
        expect(voidButton('o-1')).withContext(role).toBeNull();
      }
    });

    it('a voided order is not voided again, and reads as entered in error', async () => {
      await setup(
        ['ROLE_LAB_DIRECTOR'],
        [order({ id: 'o-v', status: 'ENTERED_IN_ERROR', cancellationReason: 'Wrong patient' })],
      );
      expect(voidButton('o-v')).toBeNull();
      expect(component.getStatusClass('ENTERED_IN_ERROR')).toBe('status-badge status-cancelled');
      component.viewOrder(component.orders()[0]);
      fixture.detectChanges();
      expect(
        (fixture.nativeElement.querySelector('[data-testid="lab-order-reason"]') as HTMLElement)
          .textContent,
      ).toContain('Wrong patient');
    });

    it('a cancelled order is not offered a void', async () => {
      await setup(['ROLE_LAB_DIRECTOR'], [order({ id: 'o-c', status: 'CANCELLED' })]);
      expect(voidButton('o-c')).toBeNull();
    });

    it("the performing laboratory does not void another hospital's order", async () => {
      await setup(
        ['ROLE_LAB_DIRECTOR'],
        [order({ id: 'o-in', status: 'COMPLETED', performingHospitalId: LAB_B })],
        LAB_B,
      );
      expect(voidButton('o-in')).toBeNull();
    });

    it('shows the server refusal as written', async () => {
      await setup(['ROLE_LAB_DIRECTOR'], [order({ id: 'o-1', status: 'COMPLETED' })]);
      labService.voidOrder.and.returnValue(
        throwError(() => ({ error: { message: 'Déjà déclarée saisie par erreur.' } })),
      );
      component.openVoid(component.orders()[0]);
      component.voidReason.set('Wrong test');
      component.executeVoid();
      expect(toast.error).toHaveBeenCalledWith('Déjà déclarée saisie par erreur.');
      expect(component.voidingOrder()).not.toBeNull();
    });
  });

  it('QA D616: the lab technician sees no trash icon on an ORDERED or a COMPLETED order', async () => {
    await setup(
      ['ROLE_LAB_TECHNICIAN'],
      [order({ id: 'o-ordered', status: 'ORDERED' }), order({ id: 'o-done', status: 'COMPLETED' })],
    );

    expect(fixture.nativeElement.querySelectorAll('tbody tr').length)
      .withContext('both orders are rendered')
      .toBeGreaterThanOrEqual(2);
    expect(fixture.nativeElement.querySelector('.delete-link')).toBeNull();
  });

  it('QA D601/D616: delete is offered on an ORDERED order but never on a COMPLETED one', async () => {
    const admin = ['ROLE_SUPER_ADMIN', 'ROLE_LAB_MANAGER'];
    await setup(admin, [order({ id: 'o-done', status: 'COMPLETED' })]);
    expect(trash()).withContext('an order with results is part of the chart').toBeNull();

    TestBed.resetTestingModule();
    await setup(admin, [order({ id: 'o-ordered', status: 'ORDERED' })]);
    expect(trash()).not.toBeNull();
  });

  it('QA D820: a voided order offers neither Edit nor Delete, which the server refuses', async () => {
    // Voided before any result: the results-stage check alone let the trash through (409).
    // A doctor and lab manager who is also a super-admin has both the edit (labOrderUpdate) and
    // the delete; a super-admin alone no longer edits an order (QA D2120) nor deletes one (r96).
    await setup(
      ['ROLE_DOCTOR', 'ROLE_LAB_MANAGER', 'ROLE_SUPER_ADMIN'],
      [order({ id: 'o-void', status: 'ENTERED_IN_ERROR' })],
    );
    expect(fixture.nativeElement.querySelectorAll('tbody tr').length)
      .withContext('the voided order is rendered')
      .toBeGreaterThanOrEqual(1);
    expect(fixture.nativeElement.querySelector('.edit-link'))
      .withContext('edit answers 400 lab.order.enteredInError')
      .toBeNull();
    expect(trash()).withContext('delete answers 409 lab.order.deleteClosed').toBeNull();

    // The same caller on an open order is still offered both.
    TestBed.resetTestingModule();
    await setup(
      ['ROLE_DOCTOR', 'ROLE_LAB_MANAGER', 'ROLE_SUPER_ADMIN'],
      [order({ id: 'o-ordered', status: 'ORDERED' })],
    );
    expect(fixture.nativeElement.querySelector('.edit-link')).not.toBeNull();
    expect(trash()).not.toBeNull();
  });

  it('QA D2120: a super-admin alone is not offered the edit of a lab order', async () => {
    await setup(['ROLE_SUPER_ADMIN'], [order({ id: 'o-ordered', status: 'ORDERED' })]);
    expect(fixture.nativeElement.querySelector('.edit-link')).toBeNull();
  });

  it('QA D616, after the platform admin rules of 2026-11-20: ROLE_ADMIN held alongside no longer brings the trash', async () => {
    // The reported case was a technician who also held ROLE_ADMIN: that role deleted lab
    // orders. It is the organisation's administrator now and neither reads nor writes clinical
    // data (the server refuses the delete), so the icon is the super-admin's alone.
    await setup(
      ['ROLE_LAB_TECHNICIAN', 'ROLE_ADMIN'],
      [order({ id: 'o-ordered', status: 'ORDERED' })],
    );
    expect(fixture.nativeElement.querySelector('.delete-link')).toBeNull();
  });

  it('QA D527: a lab technician is offered no Edit or Delete on her own hospital order', async () => {
    await setup(['ROLE_LAB_TECHNICIAN'], [order({})]);

    expect(fixture.nativeElement.querySelector('.edit-link')).toBeNull();
    expect(fixture.nativeElement.querySelector('.delete-link')).toBeNull();
    expect(fixture.nativeElement.querySelector('.specimen-link'))
      .withContext('the bench keeps its specimen action')
      .not.toBeNull();
  });

  it('QA D645: an order whose test was deleted shows the API label, not a dash', async () => {
    await setup(
      ['ROLE_LAB_TECHNICIAN'],
      [order({ labTestName: 'Examen supprimé', labTestCode: '', labTestDefinitionMissing: true })],
    );

    expect((fixture.nativeElement as HTMLElement).querySelector('tbody')?.textContent).toContain(
      'Examen supprimé',
    );
  });

  it('QA D527: the worklist and the detail panel never show the patient e-mail', async () => {
    const o = order({});
    await setup(['ROLE_LAB_TECHNICIAN'], [o]);
    component.viewOrder(o);
    fixture.detectChanges();

    expect((fixture.nativeElement as HTMLElement).textContent).not.toContain(
      'aminata@example.test',
    );
  });

  it('labels the worklist by the hospital the chip is pinned to, not the primary one', async () => {
    // A super-admin whose primary hospital is A, scoped to laboratory B: the
    // order is incoming from B's point of view. Reading activeHospitalId
    // instead of the effective id called it outgoing, put hospital A on the
    // primary line and offered Edit and Delete the backend refuses.
    const incoming = order({
      performingHospitalId: LAB_B,
      performingHospitalName: 'Central Laboratory B',
    });
    await setup(['ROLE_SUPER_ADMIN'], [incoming], HOSPITAL_A);
    scope.set({ superAdmin: true });
    TestBed.inject(RoleContextService).scopeToHospital(LAB_B);
    fixture.detectChanges();

    expect(component.isIncomingExternal(incoming)).toBeTrue();
    expect(component.isSentOut(incoming)).toBeFalse();
    expect(component.actingHospitalName(incoming)).toBe('Central Laboratory B');
    expect(component.counterpartLabelKey(incoming)).toBe('LAB.ORDERED_BY');
    expect(fixture.nativeElement.querySelector('[data-testid="routing-incoming"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.edit-link')).toBeNull();
    expect(fixture.nativeElement.querySelector('.delete-link')).toBeNull();
  });

  it('shows no routing hint for an in-house order', async () => {
    await setup(['ROLE_DOCTOR'], [order({})]);

    expect(fixture.nativeElement.querySelector('[data-testid="routing-incoming"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="routing-outgoing"]')).toBeNull();
  });
});

/**
 * The worklist's Pending / Completed tabs against the backend lifecycle.
 *
 * The backend moves an order ORDERED → COLLECTED → RECEIVED on the specimen
 * events and RESULTED → COMPLETED on results (#716). The tabs used to know
 * only PENDING / IN_PROGRESS / ORDERED and COMPLETED / RESULTED, so an order
 * disappeared from both between specimen collection and result entry.
 */
describe('LabComponent worklist tabs', () => {
  let component: LabComponent;

  // Scoped to this block: the sibling suite above has an `order` helper of
  // its own with a different shape.
  function order(status: string): LabOrderResponse {
    return { id: status.toLowerCase(), status } as LabOrderResponse;
  }

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [LabComponent, TranslateTestingModule.forRoot()],
      providers: [provideHttpClient(withXhr()), provideHttpClientTesting(), provideRouter([])],
    });
    // No detectChanges: ngOnInit would fetch; the tabs are pure over orders().
    component = TestBed.createComponent(LabComponent).componentInstance;
  });

  const lifecycle = [
    'ORDERED',
    'PENDING',
    'COLLECTED',
    'RECEIVED',
    'IN_PROGRESS',
    'RESULTED',
    'VERIFIED',
    'COMPLETED',
    'CANCELLED',
    // QA D820
    'ENTERED_IN_ERROR',
  ];

  it('QA D601/D616: never offers delete on an order that carries results', () => {
    for (const st of ['RESULTED', 'VERIFIED', 'COMPLETED']) {
      expect(component.hasResultsStage(order(st)))
        .withContext(st)
        .toBeTrue();
    }
    for (const st of ['ORDERED', 'PENDING', 'COLLECTED', 'CANCELLED']) {
      expect(component.hasResultsStage(order(st)))
        .withContext(st)
        .toBeFalse();
    }
  });

  it('keeps an order In progress until its results are validated', () => {
    component.orders.set(lifecycle.map(order));

    component.setTab('pending');

    // Lab requests: a result entered but not validated (RESULTED, VERIFIED) is not finished.
    expect(component.filtered().map((o) => o.status)).toEqual([
      'ORDERED',
      'PENDING',
      'COLLECTED',
      'RECEIVED',
      'IN_PROGRESS',
      'RESULTED',
      'VERIFIED',
    ]);
  });

  it('shows only validated (COMPLETED) orders on the Completed tab', () => {
    component.orders.set(lifecycle.map(order));

    component.setTab('completed');

    expect(component.filtered().map((o) => o.status)).toEqual(['COMPLETED']);
  });

  it('places every lifecycle state on exactly one tab, cancelled on neither', () => {
    for (const status of lifecycle) {
      const o = order(status);
      const tabs = Number(component.isPending(o)) + Number(component.isCompleted(o));
      expect(tabs).toBe(status === 'CANCELLED' || status === 'ENTERED_IN_ERROR' ? 0 : 1, status);
    }
  });

  it('badges each state once: RESULTED and VERIFIED await validation, never the finished green', () => {
    expect(component.getStatusClass('COLLECTED')).toBe('status-badge status-collected');
    expect(component.getStatusClass('RECEIVED')).toBe('status-badge status-in_progress');
    expect(component.getStatusClass('RESULTED')).toBe('status-badge status-awaiting');
    expect(component.getStatusClass('VERIFIED')).toBe('status-badge status-awaiting');
    expect(component.getStatusClass('COMPLETED')).toBe('status-badge status-completed');
  });

  it('labels every backend status through one state vocabulary', () => {
    for (const status of lifecycle) {
      expect(component.stateKey(status))
        .withContext(status)
        .toMatch(/^LAB\.STATE\./);
    }
    expect(component.stateKey('RESULTED')).toBe('LAB.STATE.AWAITING_VALIDATION');
    expect(component.stateKey('VERIFIED')).toBe('LAB.STATE.AWAITING_VALIDATION');
    expect(component.stateKey('COMPLETED')).toBe('LAB.STATE.COMPLETED');
  });
});
