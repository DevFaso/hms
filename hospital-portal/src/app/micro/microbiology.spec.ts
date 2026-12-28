import { TestBed, ComponentFixture } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { of, throwError } from 'rxjs';
import { MicrobiologyComponent } from './microbiology';
import { MicroCultureResponse, MicroService } from '../services/micro.service';
import { LabOrderResponse, LabService } from '../services/lab.service';
import { toLocalInputValue } from '../shared/date-utils';
import { expectEmptySubmitRefusal } from '../testing/form-refusal-behaviour';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { RoleContextStub, roleContextStub } from '../testing/role-context.stub';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('MicrobiologyComponent', () => {
  const EVERY_ROLE = [
    'ROLE_SUPER_ADMIN',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_LAB_TECHNICIAN',
    'ROLE_LAB_MANAGER',
    'ROLE_PHARMACIST',
    'ROLE_RECEPTIONIST',
  ];
  let fixture: ComponentFixture<MicrobiologyComponent>;
  let component: MicrobiologyComponent;
  let microServiceSpy: jasmine.SpyObj<MicroService>;
  let labServiceSpy: jasmine.SpyObj<LabService>;
  let toastSpy: jasmine.SpyObj<ToastService>;
  let scope: RoleContextStub;

  const culture = (overrides: Partial<MicroCultureResponse>): MicroCultureResponse => ({
    id: 'c1',
    labOrderId: 'o1',
    labOrderCode: 'o1',
    labTestName: 'Blood Culture',
    patientId: 'p1',
    patientName: 'Awa Kaboré',
    hospitalId: 'h1',
    hospitalName: 'CHU',
    specimenId: null,
    specimenAccessionNumber: null,
    specimenSource: 'Blood',
    collectedAt: null,
    status: 'PRELIMINARY',
    growthResult: null,
    gramStain: null,
    finalizedAt: null,
    finalizedByName: null,
    correctedAt: null,
    correctionReason: null,
    reportedByName: null,
    notes: null,
    createdAt: '2026-08-22T10:00:00',
    updatedAt: null,
    isolates: [],
    ...overrides,
  });

  const page = (content: MicroCultureResponse[]) => ({
    content,
    totalElements: content.length,
    totalPages: 1,
    number: 0,
  });

  beforeEach(async () => {
    microServiceSpy = jasmine.createSpyObj('MicroService', [
      'list',
      'create',
      'update',
      'finalize',
      'addIsolate',
      'deleteIsolate',
      'addSusceptibility',
      'deleteSusceptibility',
    ]);
    microServiceSpy.list.and.returnValue(of(page([])));
    labServiceSpy = jasmine.createSpyObj('LabService', ['listOrders']);
    labServiceSpy.listOrders.and.returnValue(of([]));
    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error', 'info']);
    scope = roleContextStub({ superAdmin: false, hospitalId: 'h1', roles: EVERY_ROLE });

    await TestBed.configureTestingModule({
      imports: [MicrobiologyComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: MicroService, useValue: microServiceSpy },
        { provide: LabService, useValue: labServiceSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: RoleContextService, useValue: scope },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(MicrobiologyComponent);
    component = fixture.componentInstance;
  });

  it('r94: selection reads the report first, editing is explicit and cannot expand authority', () => {
    microServiceSpy.list.and.returnValue(
      of(page([culture({ gramStain: 'Observation démo', notes: 'Note démo' })])),
    );
    fixture.detectChanges();
    component.select(component.cultures()[0]);
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="culture-reading"]').textContent,
    ).toContain('Observation démo');
    expect(fixture.nativeElement.querySelector('[data-testid="save-culture"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="finalize-culture"]')).toBeNull();
    (
      fixture.nativeElement.querySelector('[data-testid="edit-culture"]') as HTMLButtonElement
    ).click();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="save-culture"]')).not.toBeNull();
    component.select(culture({ status: 'FINAL' }));
    scope.set({ roles: ['ROLE_DOCTOR'] });
    component.beginEdit();
    fixture.detectChanges();
    expect(component.editing()).toBeFalse();
    expect(fixture.nativeElement.querySelector('[data-testid="save-culture"]')).toBeNull();
  });

  it('lists cultures and selects one into the detail panel', () => {
    microServiceSpy.list.and.returnValue(of(page([culture({}), culture({ id: 'c2' })])));
    fixture.detectChanges();

    const rows = fixture.nativeElement.querySelectorAll('[data-testid="cultures-table"] tbody tr');
    expect(rows.length).toBe(2);

    rows[0].click();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="culture-detail"]')).toBeTruthy();
  });

  it('hides the resulting controls without a backend-authorized role', () => {
    scope.set({ roles: [] });
    microServiceSpy.list.and.returnValue(of(page([culture({})])));
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="new-culture"]')).toBeNull();
  });

  it('shows finalize only on preliminary reports and only to the finalize tier', () => {
    // Finalize tier excludes LAB_TECHNICIAN: mirror by refusing its role list.
    scope.set({ roles: ['ROLE_LAB_TECHNICIAN'] });
    microServiceSpy.list.and.returnValue(of(page([culture({})])));
    fixture.detectChanges();
    component.select(component.cultures()[0]);
    component.beginEdit();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="finalize-culture"]')).toBeNull();
  });

  const finalWithAntibiogram = () =>
    culture({
      status: 'FINAL',
      growthResult: 'GROWTH',
      isolates: [
        {
          id: 'i1',
          isolateNumber: 1,
          organismName: 'E. coli',
          organismCode: null,
          growthQuantity: null,
          notes: null,
          susceptibilities: [
            {
              id: 's1',
              antibioticName: 'Ciprofloxacine',
              antibioticCode: null,
              method: null,
              micValue: null,
              interpretation: 'SUSCEPTIBLE',
              notes: null,
            },
          ],
        },
      ],
    });

  const editControls = [
    'new-culture',
    'correction-reason',
    'save-culture',
    'add-isolate',
    'add-susceptibility',
    'delete-susceptibility',
  ];

  it('QA D3902: a doctor, nurse or midwife reads a final report with no edit control at all', () => {
    scope.set({ roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE'] });
    microServiceSpy.list.and.returnValue(of(page([finalWithAntibiogram()])));
    fixture.detectChanges();
    component.select(component.cultures()[0]);
    component.beginEdit();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="culture-detail"]')).toBeTruthy();
    for (const id of editControls) {
      expect(fixture.nativeElement.querySelector(`[data-testid="${id}"]`))
        .withContext(id)
        .toBeNull();
    }
  });

  it('QA D3902: a lab technician edits a preliminary report but not a final one', () => {
    scope.set({ roles: ['ROLE_LAB_TECHNICIAN'] });
    microServiceSpy.list.and.returnValue(of(page([finalWithAntibiogram()])));
    fixture.detectChanges();
    component.select(component.cultures()[0]);
    component.beginEdit();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="save-culture"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="correction-lab-only"]')).toBeTruthy();

    component.select(culture({ id: 'c2' }));
    component.beginEdit();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="save-culture"]')).toBeTruthy();
    expect(fixture.nativeElement.querySelector('[data-testid="correction-lab-only"]')).toBeNull();
  });

  it('QA D3902: the scientist tier corrects a final report, and the banner names who corrected it', () => {
    scope.set({ roles: ['ROLE_LAB_SCIENTIST'] });
    microServiceSpy.list.and.returnValue(
      of(
        page([
          culture({
            status: 'CORRECTED',
            correctedAt: '2026-11-25T10:00:00',
            correctionReason: 'Re-read',
            correctedByName: 'Test Biologiste A',
          }),
        ]),
      ),
    );
    fixture.detectChanges();
    component.select(component.cultures()[0]);
    component.beginEdit();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="correction-reason"]')).toBeTruthy();
    expect(fixture.nativeElement.querySelector('[data-testid="save-culture"]')).toBeTruthy();
    const banner = fixture.nativeElement.querySelector('[data-testid="correction-banner"]');
    expect(banner?.textContent).toContain('Test Biologiste A');
  });

  it('refuses a locked-report mutation client-side until a correction reason is given', () => {
    microServiceSpy.list.and.returnValue(of(page([culture({ status: 'FINAL' })])));
    fixture.detectChanges();
    component.select(component.cultures()[0]);
    component.beginEdit();

    component.saveCulture();

    expect(toastSpy.error).toHaveBeenCalled();
    expect(microServiceSpy.update).not.toHaveBeenCalled();

    component.correctionReason.set('Stain re-read');
    microServiceSpy.update.and.returnValue(of(culture({ status: 'CORRECTED' })));
    component.saveCulture();

    expect(microServiceSpy.update).toHaveBeenCalledWith(
      'c1',
      jasmine.objectContaining({ correctionReason: 'Stain re-read' }),
    );
  });

  it('asks the reason only for a sample collected before its order, and sends it', () => {
    fixture.detectChanges();
    component.openCreateModal();
    component.orders.set([
      { id: 'o1', orderDatetime: '2026-12-01T09:10:42' } as unknown as LabOrderResponse,
    ]);
    component.formOrderId.set('o1');
    const reason = () => fixture.nativeElement.querySelector('#create-before-order');

    component.formCollectedAt.set(toLocalInputValue('2026-12-01T09:30:00'));
    fixture.detectChanges();
    expect(reason()).toBeNull();

    component.formCollectedAt.set(toLocalInputValue('2026-12-01T08:55:00'));
    fixture.detectChanges();
    expect(reason()).toBeTruthy();
    const marked = expectEmptySubmitRefusal(fixture, { button: '[data-testid="create-save"]' });
    expect(marked).toEqual(['create-before-order']);
    expect(microServiceSpy.create).not.toHaveBeenCalled();

    component.formBeforeOrderReason.set('  Emergency, ordered afterwards ');
    microServiceSpy.create.and.returnValue(of(culture({})));
    component.submitCreate();
    expect(microServiceSpy.create).toHaveBeenCalledOnceWith(
      jasmine.objectContaining({ collectedBeforeOrderReason: 'Emergency, ordered afterwards' }),
    );
  });

  it('Create marks the order left blank', () => {
    fixture.detectChanges();
    component.openCreateModal();
    fixture.detectChanges();
    const marked = expectEmptySubmitRefusal(fixture, { button: '[data-testid="create-save"]' });
    expect(marked).toEqual(['create-order']);
    expect(microServiceSpy.create).not.toHaveBeenCalled();
  });

  it('creating a culture requires an order and guards double submit', () => {
    fixture.detectChanges();
    component.openCreateModal();

    component.submitCreate();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(microServiceSpy.create).not.toHaveBeenCalled();

    component.formOrderId.set('o1');
    microServiceSpy.create.and.returnValue(of(culture({})));
    component.submitCreate();
    expect(microServiceSpy.create).toHaveBeenCalledTimes(1);
  });

  it('QA D4176: the culture form offers only open orders of a culture test, with code and date', () => {
    const order = (over: Record<string, unknown>) =>
      ({
        id: 'o',
        labOrderCode: 'LAB-000025',
        patientFullName: 'Boukary BTest',
        labTestName: 'ECBU',
        orderDatetime: '2026-11-27T05:20:00',
        status: 'RECEIVED',
        labTestCulture: true,
        ...over,
      }) as never;
    labServiceSpy.listOrders.and.returnValue(
      of([
        order({ id: 'culture-open' }),
        order({ id: 'culture-done', status: 'COMPLETED' }),
        // R117-D-06: never collected, the server refuses its report.
        order({ id: 'culture-ordered', status: 'ORDERED' }),
        order({ id: 'culture-pending', status: 'PENDING' }),
        order({ id: 'culture-void', status: 'ENTERED_IN_ERROR' }),
        order({ id: 'glycaemia', labTestName: 'Glycémie à jeun', labTestCulture: false }),
        order({ id: 'old-server', labTestName: 'Kaliémie', labTestCulture: undefined }),
      ]),
    );
    fixture.detectChanges();
    component.openCreateModal();
    fixture.detectChanges();

    expect(component.orders().map((o) => o.id)).toEqual(['culture-open']);
    const el: HTMLElement = fixture.nativeElement;
    const options = Array.from(el.querySelectorAll('#create-order option')).slice(1);
    expect(options.length).toBe(1);
    expect(options[0].textContent).toContain('LAB-000025');
    expect(options[0].textContent).toContain('2026');
    expect(options[0].textContent).toContain('Boukary BTest — ECBU');
    expect(el.querySelector('[data-testid="create-order-hint"]')?.textContent).toContain(
      'MICRO.ORDERS_CULTURE_ONLY',
    );
  });

  it('QA D4176: with no open culture order the form says so', () => {
    labServiceSpy.listOrders.and.returnValue(of([]));
    fixture.detectChanges();
    component.openCreateModal();
    fixture.detectChanges();

    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('[data-testid="create-order-hint"]')?.textContent).toContain(
      'MICRO.ORDERS_NONE_OPEN',
    );
  });

  it('adds a susceptibility row with the chosen interpretation', () => {
    microServiceSpy.list.and.returnValue(
      of(
        page([
          culture({
            growthResult: 'GROWTH',
            isolates: [
              {
                id: 'i1',
                isolateNumber: 1,
                organismName: 'E. coli',
                organismCode: null,
                growthQuantity: null,
                notes: null,
                susceptibilities: [],
              },
            ],
          }),
        ]),
      ),
    );
    fixture.detectChanges();
    component.select(component.cultures()[0]);
    component.beginEdit();
    component.openSuscModal('i1');
    component.suscAntibiotic.set('Ciprofloxacin');
    component.suscInterpretation.set('SUSCEPTIBLE');
    microServiceSpy.addSusceptibility.and.returnValue(of(culture({})));

    component.submitSusc();

    expect(microServiceSpy.addSusceptibility).toHaveBeenCalledWith(
      'c1',
      'i1',
      jasmine.objectContaining({
        antibioticName: 'Ciprofloxacin',
        interpretation: 'SUSCEPTIBLE',
      }),
    );
  });

  it('a report with pending growth is not finalised: the reason is shown and nothing is sent', () => {
    microServiceSpy.list.and.returnValue(of(page([culture({})])));
    fixture.detectChanges();
    component.select(component.cultures()[0]);
    component.beginEdit();
    fixture.detectChanges();

    expect(component.finalizeBlockedKey()).toBe('MICRO.FINALIZE_NEEDS_OUTCOME');
    expect(
      fixture.nativeElement.querySelector('[data-testid="finalize-blocked"]').textContent,
    ).toContain('MICRO.FINALIZE_NEEDS_OUTCOME');
    component.finalize();

    expect(microServiceSpy.finalize).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('MICRO.FINALIZE_NEEDS_OUTCOME');
  });

  it('a growth with no organism is not finalised either; no growth, or growth with one, is', () => {
    const isolate = { id: 'i1' } as MicroCultureResponse['isolates'][number];
    microServiceSpy.list.and.returnValue(
      of(
        page([
          culture({ id: 'growth-empty', growthResult: 'GROWTH' }),
          culture({ id: 'growth-named', growthResult: 'GROWTH', isolates: [isolate] }),
          culture({ id: 'no-growth', growthResult: 'NO_GROWTH' }),
        ]),
      ),
    );
    fixture.detectChanges();

    component.select(component.cultures()[0]);
    expect(component.finalizeBlockedKey()).toBe('MICRO.FINALIZE_NEEDS_ORGANISM');
    component.select(component.cultures()[1]);
    expect(component.finalizeBlockedKey()).toBeNull();
    component.select(component.cultures()[2]);
    component.beginEdit();
    fixture.detectChanges();
    expect(component.finalizeBlockedKey()).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="finalize-blocked"]')).toBeNull();
  });

  it('a report already final without an outcome is flagged in the list and in its detail', () => {
    microServiceSpy.list.and.returnValue(
      of(
        page([
          culture({ id: 'empty-final', status: 'FINAL' }),
          culture({ id: 'sound-final', status: 'FINAL', growthResult: 'NO_GROWTH' }),
        ]),
      ),
    );
    fixture.detectChanges();

    expect(
      fixture.nativeElement.querySelectorAll('[data-testid="row-final-without-outcome"]').length,
    ).toBe(1);
    component.select(component.cultures()[0]);
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="final-without-outcome"]'),
    ).not.toBeNull();
    component.select(component.cultures()[1]);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="final-without-outcome"]')).toBeNull();
  });

  it('asks before finalizing and surfaces backend refusals verbatim', async () => {
    const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
    microServiceSpy.list.and.returnValue(of(page([culture({ growthResult: 'NO_GROWTH' })])));
    fixture.detectChanges();
    component.select(component.cultures()[0]);
    component.beginEdit();
    microServiceSpy.finalize.and.returnValue(
      throwError(() => ({
        error: { message: 'A growth result is required before the report can be finalized.' },
      })),
    );

    await component.finalize();
    expect(microServiceSpy.finalize).not.toHaveBeenCalled();
    expect(ask).toHaveBeenCalledWith(
      jasmine.objectContaining({ messageKey: 'MICRO.CONFIRM_FINAL' }),
    );
    ask.and.resolveTo(true);
    await component.finalize();

    expect(toastSpy.error).toHaveBeenCalledWith(
      'A growth result is required before the report can be finalized.',
    );
  });

  it('QA CX-010: removing an isolate or a susceptibility asks first; the reason is not the question', async () => {
    microServiceSpy.list.and.returnValue(of(page([culture({})])));
    fixture.detectChanges();
    component.select(component.cultures()[0]);
    component.beginEdit();
    const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);

    await component.deleteIsolate('i1');
    await component.deleteSusceptibility('i1', 's1');
    expect(ask).toHaveBeenCalledTimes(2);
    expect(microServiceSpy.deleteIsolate).not.toHaveBeenCalled();
    expect(microServiceSpy.deleteSusceptibility).not.toHaveBeenCalled();

    ask.and.resolveTo(true);
    microServiceSpy.deleteIsolate.and.returnValue(of(culture({})));
    microServiceSpy.deleteSusceptibility.and.returnValue(of(culture({})));
    await component.deleteIsolate('i1');
    await component.deleteSusceptibility('i1', 's1');
    expect(microServiceSpy.deleteIsolate).toHaveBeenCalledTimes(1);
    expect(microServiceSpy.deleteSusceptibility).toHaveBeenCalledTimes(1);
  });

  describe('QA CX-009: correcting a validated report to no growth', () => {
    const isolate = {
      id: 'i1',
      isolateNumber: 1,
      organismName: 'Escherichia coli',
      susceptibilities: [],
    } as unknown as MicroCultureResponse['isolates'][number];
    const validated = () =>
      culture({ status: 'FINAL', growthResult: 'GROWTH', isolates: [isolate] });

    const open = (report: MicroCultureResponse) => {
      microServiceSpy.list.and.returnValue(of(page([report])));
      fixture.detectChanges();
      component.select(report);
      component.beginEdit();
      component.correctionReason.set('Contamination');
      component.editGrowthResult.set('NO_GROWTH');
    };

    it('asks first, says what leaves, and only then sends the removal', () => {
      open(validated());
      component.saveCulture();
      expect(microServiceSpy.update).not.toHaveBeenCalled();
      expect(component.confirmingNoGrowth()).toBeTrue();

      microServiceSpy.update.and.returnValue(
        of(culture({ status: 'CORRECTED', growthResult: 'NO_GROWTH', isolates: [] })),
      );
      component.confirmNoGrowth();
      expect(microServiceSpy.update.calls.mostRecent().args[1]).toEqual(
        jasmine.objectContaining({ growthResult: 'NO_GROWTH', removeIsolates: true }),
      );
      expect(component.confirmingNoGrowth()).toBeFalse();
    });

    it('no organism on it: nothing to confirm, no removal asked', () => {
      open(culture({ status: 'FINAL', growthResult: 'GROWTH', isolates: [] }));
      microServiceSpy.update.and.returnValue(of(culture({ status: 'CORRECTED' })));
      component.saveCulture();
      expect(component.confirmingNoGrowth()).toBeFalse();
      expect(microServiceSpy.update.calls.mostRecent().args[1].removeIsolates).toBeUndefined();
    });

    it('a preliminary report saves as it always did: the server refuses, its reason is shown', () => {
      open(culture({ isolates: [isolate] }));
      microServiceSpy.update.and.returnValue(
        throwError(() => ({ error: { message: 'Retirez les isolats' } })),
      );
      component.saveCulture();
      expect(component.confirmingNoGrowth()).toBeFalse();
      expect(microServiceSpy.update.calls.mostRecent().args[1].removeIsolates).toBeUndefined();
      expect(toastSpy.error).toHaveBeenCalledWith('Retirez les isolats');
    });

    it('a refused last-isolate removal shows the server reason through the existing path', async () => {
      open(validated());
      component.correctionReason.set('Erreur');
      spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
      microServiceSpy.deleteIsolate.and.returnValue(
        throwError(() => ({ error: { message: 'Seul germe' } })),
      );
      await component.deleteIsolate('i1');
      expect(toastSpy.error).toHaveBeenCalledWith('Seul germe');
    });

    it('after an organism turned the report to growth, the next save does not offer to remove it', () => {
      open(culture({ status: 'FINAL', growthResult: 'NO_GROWTH', isolates: [] }));
      component.editGrowthResult.set('NO_GROWTH');
      microServiceSpy.addIsolate.and.returnValue(
        of(culture({ status: 'CORRECTED', growthResult: 'GROWTH', isolates: [isolate] })),
      );
      component.isoOrganism.set('Escherichia coli');
      component.submitIsolate();
      expect(component.editGrowthResult()).toBe('GROWTH');

      component.correctionReason.set('Note');
      microServiceSpy.update.and.returnValue(of(culture({ status: 'CORRECTED' })));
      component.saveCulture();
      expect(component.confirmingNoGrowth()).toBeFalse();
      expect(microServiceSpy.update.calls.mostRecent().args[1].growthResult).toBe('GROWTH');
    });

    it('adding an organism keeps what the lab typed and has not saved', () => {
      const preliminary = culture({ isolates: [] });
      microServiceSpy.list.and.returnValue(of(page([preliminary])));
      fixture.detectChanges();
      component.select(preliminary);
      component.beginEdit();
      component.editGrowthResult.set('GROWTH');
      component.editNotes.set('Pas encore enregistre');
      microServiceSpy.addIsolate.and.returnValue(of(culture({ isolates: [isolate] })));
      component.isoOrganism.set('Escherichia coli');
      component.submitIsolate();
      expect(component.editGrowthResult()).toBe('GROWTH');
      expect(component.editNotes()).toBe('Pas encore enregistre');
    });

    it('shows what the report said before each correction', () => {
      const corrected = culture({
        status: 'CORRECTED',
        growthResult: 'NO_GROWTH',
        isolates: [],
        corrections: [
          {
            id: 'k1',
            correctedAt: '2026-11-06T10:00:00',
            correctedByName: null,
            reason: 'Contamination',
            statusBefore: 'FINAL',
            growthBefore: 'GROWTH',
            gramStainBefore: null,
            notesBefore: null,
            isolatesBefore: '#1 Escherichia coli',
          },
        ],
      });
      open(corrected);
      fixture.detectChanges();
      const history = fixture.nativeElement.querySelector('[data-testid="correction-history"]');
      expect(history).toBeTruthy();
      expect(history.textContent).toContain('Escherichia coli');
    });
  });
});

// QA D4145 (r81, r82): the list names the order and the organisms; a link from the lab order opens the report.
describe('MicrobiologyComponent — QA D4145', () => {
  it('lists the order code and the organisms, and opens the report a link names', async () => {
    const micro = jasmine.createSpyObj<MicroService>('MicroService', ['list', 'get']);
    const report = {
      id: 'c9',
      labOrderId: 'o9',
      labOrderCode: 'LAB-000062',
      labTestName: 'ECBU',
      patientId: 'p1',
      patientName: 'Salimata Test',
      status: 'FINAL',
      growthResult: 'GROWTH',
      createdAt: '2026-11-28T10:00:00',
      isolates: [{ id: 'i1', organismName: 'Proteus mirabilis', susceptibilities: [] }],
      corrections: [],
    } as unknown as MicroCultureResponse;
    micro.list.and.returnValue(
      of({ content: [report], totalElements: 1, totalPages: 1, number: 0 }),
    );
    micro.get.and.returnValue(of(report));
    const lab = jasmine.createSpyObj<LabService>('LabService', ['listOrders']);
    lab.listOrders.and.returnValue(of([]));
    await TestBed.configureTestingModule({
      imports: [MicrobiologyComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: MicroService, useValue: micro },
        { provide: LabService, useValue: lab },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'info']),
        },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h1',
            roles: ['ROLE_DOCTOR'],
          }),
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({ culture: 'c9' }) } },
        },
      ],
    }).compileComponents();
    const fixture = TestBed.createComponent(MicrobiologyComponent);
    fixture.detectChanges();

    const row = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="cultures-table"] tbody tr',
    );
    expect(row?.textContent).toContain('LAB-000062');
    expect(row?.querySelector('[data-testid="culture-organisms"]')?.textContent).toContain(
      'Proteus mirabilis',
    );
    expect(micro.get).toHaveBeenCalledWith('c9');
    expect(fixture.componentInstance.selected()?.id).toBe('c9');
  });
});
