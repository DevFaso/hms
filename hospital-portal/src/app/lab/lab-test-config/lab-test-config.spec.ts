import fr from '../../../assets/i18n/fr.json';
import { TestBed, ComponentFixture } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { LabTestConfigComponent } from './lab-test-config';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { LAB_APPROVAL_QUEUE_ROLES } from '../../core/lab-navigation-access';
import { routes } from '../../app.routes';
import { Route } from '@angular/router';
import { expectEmptySubmitRefusal, expectFieldsMarked } from '../../testing/form-refusal-behaviour';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

function mockDefinition(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    id: 'def-1',
    testCode: 'CBC',
    testName: 'Complete Blood Count',
    description: 'Full blood count',
    category: 'Hematology',
    sampleType: 'Blood',
    unit: 'cells/mcL',
    isActive: true,
    approvalStatus: 'ACTIVE',
    approvedById: null,
    approvedAt: null,
    reviewedById: null,
    reviewedAt: null,
    rejectionReason: null,
    preparationInstructions: 'Fasting 12 hours',
    turnaroundTime: 60,
    referenceRanges: [],
    ...overrides,
  };
}

describe('LabTestConfigComponent', () => {
  it('r94: a scalar test names its range count with the right plural', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    fixture.detectChanges();
    flushInit(
      [
        mockDefinition({ referenceRanges: [{}] }),
        mockDefinition({ id: 'four', referenceRanges: [{}, {}, {}, {}] }),
      ],
      2,
    );
    fixture.detectChanges();
    const cells = fixture.nativeElement.querySelectorAll('.range-count');
    expect(cells[0].textContent.trim()).toBe('1 plage');
    expect(cells[1].textContent.trim()).toBe('4 plages');
  });

  it('marks culture definitions in the catalogue without marking other tests', () => {
    fixture.detectChanges();
    flushInit(
      [
        mockDefinition({ id: 'culture', culture: true }),
        mockDefinition({ id: 'numeric', culture: false }),
      ],
      2,
    );
    fixture.detectChanges();
    const rows = (fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr');
    expect(rows[0].querySelector('[data-testid="def-culture"]')?.textContent).toContain(
      'LAB_TEST_CONFIG.CULTURE',
    );
    expect(rows[1].querySelector('[data-testid="def-culture"]')).toBeNull();
  });

  it('keeps approval-link navigation aligned with the actual destination route', () => {
    const find = (items: Route[]): Route | undefined => {
      for (const route of items) {
        if (route.path === 'lab-approval-queue') return route;
        const child = find(route.children ?? []);
        if (child) return child;
      }
      return undefined;
    };
    expect([...LAB_APPROVAL_QUEUE_ROLES]).toEqual(find(routes)?.data?.['roles']);
  });
  it('does not report a definition count when the page failed to load', () => {
    fixture.detectChanges();
    const count = () =>
      fixture.nativeElement.querySelector('.diagnostics-context strong')?.textContent?.trim();
    expect(count()).toBe('\u2014');
    const req = httpMock.expectOne((r) => r.url.includes('/lab-test-definitions/search'));
    req.flush({ message: 'Cdx unavailable' }, { status: 503, statusText: 'Unavailable' });
    flushAssignments();
    fixture.detectChanges();
    expect(component.error()).not.toBeNull();
    expect(count()).toBe('\u2014');
    component.loadDefinitions();
    flushSearch([mockDefinition()], 1);
    fixture.detectChanges();
    expect(count()).toBe('1');
  });
  let fixture: ComponentFixture<LabTestConfigComponent>;
  let component: LabTestConfigComponent;
  let httpMock: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [LabTestConfigComponent, TranslateTestingModule.forRoot()],
      providers: [provideHttpClient(withXhr()), provideHttpClientTesting(), provideRouter([])],
    });

    fixture = TestBed.createComponent(LabTestConfigComponent);
    component = fixture.componentInstance;
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    httpMock.verify();
  });

  function flushSearch(
    content: Record<string, unknown>[] = [mockDefinition()],
    totalElements = 1,
  ): void {
    const req = httpMock.expectOne((r) => r.url.includes('/lab-test-definitions/search'));
    expect(req.request.method).toBe('GET');
    req.flush({ data: { content, totalElements, totalPages: 1, number: 0 }, success: true });
  }

  function flushAssignments(): void {
    const req = httpMock.match((r) => r.url.includes('/assignments'));
    req.forEach((r) => r.flush([{ id: 'assign-1', active: true }]));
  }

  function flushInit(
    content: Record<string, unknown>[] = [mockDefinition()],
    totalElements = 1,
  ): void {
    flushSearch(content, totalElements);
    flushAssignments();
  }

  it('R117-D-15: the lab director and the quality manager see and maintain reflex rules', () => {
    let activeRole = '';
    spyOn(TestBed.inject(RoleContextService), 'hasAnyActiveRole').and.callFake((roles) =>
      roles.includes(activeRole),
    );
    for (const [role, view, edit] of [
      ['ROLE_LAB_DIRECTOR', true, true],
      ['ROLE_QUALITY_MANAGER', true, true],
      ['ROLE_LAB_TECHNICIAN', true, false],
      ['ROLE_DOCTOR', false, false],
    ] as const) {
      activeRole = role;
      // The flags are read when the component is built.
      const built = TestBed.createComponent(LabTestConfigComponent).componentInstance;
      expect(built.canViewReflexRules).withContext(role).toBe(view);
      expect(built.canEditReflexRules).withContext(role).toBe(edit);
    }
  });

  it('offers the approval link only to the active roles allowed into its destination', () => {
    let activeRole = 'ROLE_HOSPITAL_ADMIN';
    spyOn(TestBed.inject(RoleContextService), 'hasAnyActiveRole').and.callFake((roles) =>
      roles.includes(activeRole),
    );
    fixture.detectChanges();
    flushInit([mockDefinition({ approvalStatus: 'DRAFT' })]);
    const link = () =>
      fixture.nativeElement.querySelector('[data-testid="def-approval-next-step"]');
    for (const role of [
      'ROLE_HOSPITAL_ADMIN',
      'ROLE_LAB_TECHNICIAN',
      'ROLE_LAB_DIRECTOR',
      'ROLE_QUALITY_MANAGER',
      'ROLE_LAB_MANAGER',
      'ROLE_LAB_SCIENTIST',
      'ROLE_SUPER_ADMIN',
    ]) {
      activeRole = role;
      fixture.detectChanges();
      expect(!!link())
        .withContext(role)
        .toBe(!['ROLE_HOSPITAL_ADMIN', 'ROLE_LAB_TECHNICIAN'].includes(role));
    }
  });

  it('D3353/D3356: a draft panel links to approval and counts ranges on its components', () => {
    spyOn(TestBed.inject(RoleContextService), 'hasAnyActiveRole').and.returnValue(true);
    fixture.detectChanges();
    flushInit([
      mockDefinition({
        approvalStatus: 'DRAFT',
        components: [
          { code: 'HB', name: 'Haemoglobin', referenceRanges: [{ minValue: 12, maxValue: 16 }] },
          {
            code: 'PLT',
            name: 'Platelets',
            referenceRanges: [
              { minValue: 150, maxValue: 400 },
              { minValue: 100, maxValue: 450 },
            ],
          },
        ],
      }),
    ]);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="def-approval-next-step"]')?.getAttribute('href')).toBe(
      '/lab-approval-queue',
    );
    const panel = host.querySelector('[data-testid="def-component-ranges"]');
    expect(panel?.textContent).toContain('Haemoglobin');
    expect(panel?.textContent).toContain('Platelets');
    expect(component.componentRangeCount(component.definitions()[0])).toBe(3);
  });

  it('QA D617: renders no tune or delete on an ACTIVE row, and both on a DRAFT row', () => {
    fixture.detectChanges();
    flushInit(
      [
        mockDefinition({ id: 'def-active', testCode: 'ACT', approvalStatus: 'ACTIVE' }),
        mockDefinition({ id: 'def-draft', testCode: 'DRF', approvalStatus: 'DRAFT' }),
      ],
      2,
    );
    fixture.detectChanges();

    const rows = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr'),
    ) as HTMLElement[];
    const row = (code: string) =>
      rows.find((r) => r.querySelector('.code-cell')?.textContent?.trim() === code)!;
    const icons = (r: HTMLElement) =>
      Array.from(r.querySelectorAll('.btn-icon .material-symbols-outlined')).map((i) =>
        i.textContent?.trim(),
      );
    expect(icons(row('ACT'))).not.toContain('tune');
    expect(icons(row('ACT'))).not.toContain('delete');
    expect(icons(row('DRF'))).toContain('tune');
    expect(icons(row('DRF'))).toContain('delete');
  });

  it('QA D650: renders no edit button on a RETIRED row, and one on an ACTIVE row', () => {
    fixture.detectChanges();
    flushInit(
      [
        mockDefinition({ id: 'def-active', testCode: 'ACT', approvalStatus: 'ACTIVE' }),
        mockDefinition({ id: 'def-retired', testCode: 'RET', approvalStatus: 'RETIRED' }),
      ],
      2,
    );
    fixture.detectChanges();

    const rows = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr'),
    ) as HTMLElement[];
    const row = (code: string) =>
      rows.find((r) => r.querySelector('.code-cell')?.textContent?.trim() === code)!;
    expect(row('ACT').querySelector('[data-testid="edit-def"]')).not.toBeNull();
    expect(row('RET').querySelector('[data-testid="edit-def"]')).toBeNull();
  });

  it('QA D617: offers range edit and delete only on a draft or rejected definition', () => {
    expect(component.isEditableDraft({ approvalStatus: 'DRAFT' })).toBeTrue();
    expect(component.isEditableDraft({ approvalStatus: 'REJECTED' })).toBeTrue();
    for (const st of [
      'PENDING_QA_REVIEW',
      'PENDING_DIRECTOR_APPROVAL',
      'APPROVED',
      'ACTIVE',
      'RETIRED',
    ]) {
      expect(component.isEditableDraft({ approvalStatus: st }))
        .withContext(st)
        .toBeFalse();
    }
  });

  it('should create the component', () => {
    expect(component).toBeTruthy();
    fixture.detectChanges();
    flushInit();
  });

  it('should load definitions on init', () => {
    fixture.detectChanges();
    flushInit();

    expect(component.loading()).toBeFalse();
    expect(component.definitions().length).toBe(1);
    expect(component.totalElements()).toBe(1);
  });

  it('should set error on load failure', () => {
    fixture.detectChanges();
    const req = httpMock.expectOne((r) => r.url.includes('/lab-test-definitions/search'));
    req.error(new ProgressEvent('error'));
    flushAssignments();

    expect(component.loading()).toBeFalse();
    expect(component.error()).toBeTruthy();
  });

  it('should search on keyword change', () => {
    fixture.detectChanges();
    flushInit();

    component.searchKeyword.set('CBC');
    component.onSearch();

    const req = httpMock.expectOne((r) => r.url.includes('/lab-test-definitions/search'));
    expect(req.request.params.get('keyword')).toBe('CBC');
    req.flush({ data: { content: [mockDefinition()], totalElements: 1 }, success: true });
  });

  it('should open and close range editor', () => {
    fixture.detectChanges();
    flushInit();

    const def = component.definitions()[0];
    component.openRangeEditor(def as never);

    expect(component.editingDef()).toBeTruthy();

    component.closeRangeEditor();
    expect(component.editingDef()).toBeNull();
    expect(component.editRanges().length).toBe(0);
  });

  it('should add and remove ranges', () => {
    fixture.detectChanges();
    flushInit();

    const def = component.definitions()[0];
    component.openRangeEditor(def as never);

    component.addRange();
    expect(component.editRanges().length).toBe(1);

    component.addRange();
    expect(component.editRanges().length).toBe(2);

    component.removeRange(0);
    expect(component.editRanges().length).toBe(1);
  });

  it('should save reference ranges', () => {
    fixture.detectChanges();
    flushInit();

    const def = component.definitions()[0];
    component.openRangeEditor(def as never);
    component.addRange();
    component.saveRanges();

    const req = httpMock.expectOne((r) =>
      r.url.includes('/lab-test-definitions/def-1/reference-ranges'),
    );
    expect(req.request.method).toBe('PUT');
    req.flush({
      data: mockDefinition({ referenceRanges: [{ minValue: 0, maxValue: 10 }] }),
      success: true,
    });

    expect(component.editingDef()).toBeNull();
    expect(component.saving()).toBeFalse();
  });

  it('should export CSV', () => {
    fixture.detectChanges();
    flushInit();

    component.exportCsv();

    const req = httpMock.expectOne(
      (r) => r.url.includes('/lab-test-definitions/export') && !r.url.includes('/pdf'),
    );
    expect(req.request.method).toBe('GET');
    req.flush(new Blob(['test'], { type: 'text/csv' }));
  });

  it('should export PDF', () => {
    fixture.detectChanges();
    flushInit();

    component.exportPdf();

    const req = httpMock.expectOne((r) => r.url.includes('/lab-test-definitions/export/pdf'));
    expect(req.request.method).toBe('GET');
    req.flush(new Blob(['test'], { type: 'application/pdf' }));
  });

  it('should return correct status class', () => {
    expect(component.statusClass('ACTIVE')).toBe('badge-active');
    expect(component.statusClass('APPROVED')).toBe('badge-approved');
    expect(component.statusClass('DRAFT')).toBe('badge-draft');
    expect(component.statusClass('REJECTED')).toBe('badge-rejected');
    expect(component.statusClass('RETIRED')).toBe('badge-retired');
    expect(component.statusClass('PENDING_QA_REVIEW')).toBe('badge-pending');
  });

  it('should navigate pages', () => {
    fixture.detectChanges();
    flushInit([mockDefinition()], 50);

    expect(component.page()).toBe(0);

    component.nextPage();
    flushSearch([mockDefinition({ id: 'def-2' })], 50);
    expect(component.page()).toBe(1);

    component.prevPage();
    flushSearch([mockDefinition()], 50);
    expect(component.page()).toBe(0);

    // prevPage should not go below 0
    component.prevPage();
    flushSearch([mockDefinition()], 50);
    expect(component.page()).toBe(0);
  });

  it('should calculate totalPages', () => {
    fixture.detectChanges();
    flushInit([mockDefinition()], 50);

    expect(component.totalPages()).toBe(3); // ceil(50/20)
  });

  // ── CRUD Tests ──

  it('should open create definition modal', () => {
    fixture.detectChanges();
    flushInit();

    component.openCreateDef();
    expect(component.showDefModal()).toBeTrue();
    expect(component.editingDefCrud()).toBeFalse();
    expect(component.editingDefId()).toBeNull();
    expect(component.defForm.testCode).toBe('');
    expect(component.defForm.testName).toBe('');
  });

  it('should open edit definition modal', () => {
    fixture.detectChanges();
    flushInit();

    const def = component.definitions()[0] as never;
    component.openEditDef(def);

    expect(component.showDefModal()).toBeTrue();
    expect(component.editingDefCrud()).toBeTrue();
    expect(component.editingDefId()).toBe('def-1');
    expect(component.defForm.testCode).toBe('CBC');
    expect(component.defForm.testName).toBe('Complete Blood Count');
  });

  it('preserves configured choices and locks them on an active definition', () => {
    fixture.detectChanges();
    flushInit();
    const base = component.definitions()[0];
    component.openEditDef({
      ...base,
      qualitativeChoices: 'Positive\nNegative',
      approvalStatus: 'ACTIVE',
    } as never);
    fixture.detectChanges();
    expect(component.defForm.qualitativeChoices).toBe('Positive\nNegative');
    const choices = (fixture.nativeElement as HTMLElement).querySelector<HTMLTextAreaElement>(
      '#defQualitativeChoices',
    );
    expect(choices?.readOnly).toBeTrue();
  });

  it('QA D705/D721: locks code, unit, sample and LOINC on a submitted or live definition only', () => {
    fixture.detectChanges();
    flushInit();
    const base = component.definitions()[0];

    component.openEditDef({ ...base, approvalStatus: 'ACTIVE' } as never);
    expect(component.clinicalFieldsLocked()).toBeTrue();
    component.openEditDef({ ...base, approvalStatus: 'PENDING_DIRECTOR_APPROVAL' } as never);
    expect(component.clinicalFieldsLocked()).toBeTrue();
    component.openEditDef({ ...base, approvalStatus: 'DRAFT' } as never);
    expect(component.clinicalFieldsLocked()).toBeFalse();
    component.openEditDef({ ...base, approvalStatus: 'REJECTED' } as never);
    expect(component.clinicalFieldsLocked()).toBeFalse();
    component.openCreateDef();
    expect(component.clinicalFieldsLocked()).toBeFalse();
  });

  it('D3904: the culture setting follows the catalogue approval lock and survives editing', async () => {
    fixture.detectChanges();
    flushInit();
    const base = component.definitions()[0];
    component.openEditDef({ ...base, culture: true, approvalStatus: 'ACTIVE' } as never);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(component.defForm.culture).toBeTrue();
    const culture = fixture.nativeElement.querySelector('#defCulture') as HTMLInputElement;
    expect(culture.checked).toBeTrue();
    expect(culture.disabled).toBeTrue();
    component.openEditDef({ ...base, culture: true, approvalStatus: 'DRAFT' } as never);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(
      (fixture.nativeElement.querySelector('#defCulture') as HTMLInputElement).disabled,
    ).toBeFalse();
    component.openCreateDef();
    expect(component.defForm.culture).toBeFalse();
  });

  it('D3905: the blood-group setting follows the catalogue approval lock and survives editing', async () => {
    fixture.detectChanges();
    flushInit();
    const base = component.definitions()[0];
    component.openEditDef({ ...base, bloodGrouping: true, approvalStatus: 'ACTIVE' } as never);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(component.defForm.bloodGrouping).toBeTrue();
    const grouping = fixture.nativeElement.querySelector('#defBloodGrouping') as HTMLInputElement;
    expect(grouping.checked).toBeTrue();
    expect(grouping.disabled).toBeTrue();
    component.openEditDef({ ...base, bloodGrouping: true, approvalStatus: 'DRAFT' } as never);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(
      (fixture.nativeElement.querySelector('#defBloodGrouping') as HTMLInputElement).disabled,
    ).toBeFalse();
    component.openCreateDef();
    expect(component.defForm.bloodGrouping).toBeFalse();
  });

  it('should close definition modal', () => {
    fixture.detectChanges();
    flushInit();

    component.openCreateDef();
    expect(component.showDefModal()).toBeTrue();

    component.closeDefModal();
    expect(component.showDefModal()).toBeFalse();
  });

  describe('review of #1838: the assignment is taken when the definition is sent', () => {
    function scopedPlatformAdmin(): void {
      const role = TestBed.inject(RoleContextService);
      spyOn(role, 'isSuperAdmin').and.returnValue(true);
      spyOn(role, 'effectiveHospitalIdForRequest').and.returnValue('h1');
    }
    function fill(): void {
      component.openCreateDef();
      component.defForm.testCode = 'HGB';
      component.defForm.testName = 'Hemoglobin';
    }
    const posts = () =>
      httpMock.match((r) => r.url.includes('/lab-test-definitions') && r.method === 'POST');
    const assignmentReads = () => httpMock.match((r) => r.url.includes('/assignments'));

    it('a platform administrator in one hospital whose assignment was not read creates nothing global', () => {
      scopedPlatformAdmin();
      const toast = spyOn(TestBed.inject(ToastService), 'error');
      fixture.detectChanges();
      flushSearch();
      // The read made when the page opened fails.
      assignmentReads().forEach((r) => r.flush('down', { status: 503, statusText: 'down' }));

      fill();
      component.submitDefForm();
      // Nothing is sent without the assignment (it would be saved for every hospital)...
      expect(posts().length).toBe(0);
      expect(toast).toHaveBeenCalledWith('R118.ASSIGNMENT_NEEDED_FOR_HOSPITAL');
      expect(component.showDefModal()).toBeTrue();
      expect(component.defForm.testCode).toBe('HGB');
      // ...and the assignment is read again, with no reload.
      const again = assignmentReads();
      expect(again.length).toBe(1);
      again[0].flush([{ id: 'assign-h1', hospitalId: 'h1', active: true }]);

      component.submitDefForm();
      const sent = posts();
      expect(sent.length).toBe(1);
      expect(sent[0].request.body.assignmentId).toBe('assign-h1');
      sent[0].flush({ data: mockDefinition({ id: 'def-new' }), success: true });
      flushSearch();
    });

    it('a platform administrator who holds no assignment at the hospital is told so, not to try again', () => {
      scopedPlatformAdmin();
      const toast = spyOn(TestBed.inject(ToastService), 'error');
      fixture.detectChanges();
      flushSearch();
      // Only a platform assignment, tied to no hospital: the server refuses it for a definition.
      assignmentReads().forEach((r) => r.flush([{ id: 'assign-platform', active: true }]));

      fill();
      component.submitDefForm();
      expect(posts().length).toBe(0);
      expect(toast).toHaveBeenCalledWith('R118.NO_ASSIGNMENT_AT_HOSPITAL');
      expect(component.defForm.testCode).toBe('HGB');
      // The answer was « none »: it is not read again at each submit.
      expect(assignmentReads().length).toBe(0);
    });

    it('in the every-hospital view a platform administrator sends no assignment', () => {
      const role = TestBed.inject(RoleContextService);
      spyOn(role, 'isSuperAdmin').and.returnValue(true);
      spyOn(role, 'effectiveHospitalIdForRequest').and.returnValue(null);
      fixture.detectChanges();
      flushSearch();
      assignmentReads().forEach((r) => r.flush([{ id: 'assign-platform', active: true }]));

      fill();
      component.submitDefForm();
      const sent = posts();
      expect(sent.length).toBe(1);
      expect(sent[0].request.body.assignmentId).toBeUndefined();
      sent[0].flush({ data: mockDefinition({ id: 'def-new' }), success: true });
      flushSearch();
    });

    it('a form opened before the assignment arrived is sent with it', () => {
      scopedPlatformAdmin();
      fixture.detectChanges();
      flushSearch();
      fill();
      expect(component.defForm.assignmentId).toBeUndefined();
      assignmentReads().forEach((r) =>
        r.flush([{ id: 'assign-h1', hospitalId: 'h1', active: true }]),
      );

      component.submitDefForm();
      const sent = posts();
      expect(sent.length).toBe(1);
      expect(sent[0].request.body.assignmentId).toBe('assign-h1');
      sent[0].flush({ data: mockDefinition({ id: 'def-new' }), success: true });
      flushSearch();
    });

    it('a hospital user with no assignment read is still sent: the server scopes it to the hospital', () => {
      spyOn(TestBed.inject(RoleContextService), 'effectiveHospitalIdForRequest').and.returnValue(
        'h1',
      );
      fixture.detectChanges();
      flushSearch();
      assignmentReads().forEach((r) => r.flush([]));
      fill();
      component.submitDefForm();
      const sent = posts();
      expect(sent.length).toBe(1);
      sent[0].flush({ data: mockDefinition({ id: 'def-new' }), success: true });
      flushSearch();
    });
  });

  it('should submit create definition form', () => {
    fixture.detectChanges();
    flushInit();

    component.openCreateDef();
    component.defForm.testCode = 'HGB';
    component.defForm.testName = 'Hemoglobin';
    component.submitDefForm();

    const req = httpMock.expectOne(
      (r) => r.url.includes('/lab-test-definitions') && r.method === 'POST',
    );
    req.flush({
      data: mockDefinition({ id: 'def-new', testCode: 'HGB', testName: 'Hemoglobin' }),
      success: true,
    });

    // Reload triggered
    flushSearch();

    expect(component.showDefModal()).toBeFalse();
    expect(component.savingDef()).toBeFalse();
  });

  describe('QA D1338 (round 29): the definition dialog marks what is refused', () => {
    afterEach(() => (fixture.nativeElement as HTMLElement).remove());

    function openCreate(): void {
      document.body.appendChild(fixture.nativeElement);
      fixture.detectChanges();
      flushInit();
      component.openCreateDef();
      fixture.detectChanges();
    }

    it('an empty press marks code and name, starred, and sends nothing', () => {
      openCreate();
      const marked = expectEmptySubmitRefusal(fixture, { button: '[data-testid="def-submit"]' });
      expect(marked).toEqual(['defTestCode', 'defTestName']);
      httpMock.expectNone((r) => r.method === 'POST');
    });

    it('a duplicate code (409 with fieldErrors.testCode) marks the code with the server reason', () => {
      openCreate();
      component.defForm.testCode = 'K';
      component.defForm.testName = 'Potassium';
      component.submitDefForm();
      httpMock
        .expectOne((r) => r.url.includes('/lab-test-definitions') && r.method === 'POST')
        .flush(
          {
            message: 'Le code K est déjà utilisé.',
            fieldErrors: { testCode: 'Le code K est déjà utilisé.' },
          },
          { status: 409, statusText: 'Conflict' },
        );
      fixture.detectChanges();
      expectFieldsMarked(fixture, { defTestCode: 'Le code K est déjà utilisé.' });
      expect(
        (fixture.nativeElement as HTMLElement)
          .querySelector('#defTestName')
          ?.getAttribute('aria-invalid'),
      ).toBeNull();
    });

    it('a blank name keyed testName marks the name field', () => {
      openCreate();
      component.defForm.testCode = 'K';
      component.defForm.testName = 'x';
      component.submitDefForm();
      httpMock
        .expectOne((r) => r.url.includes('/lab-test-definitions') && r.method === 'POST')
        .flush(
          { error: 'Validation Failed', fieldErrors: { testName: 'ne doit pas être vide' } },
          { status: 400, statusText: 'Bad Request' },
        );
      fixture.detectChanges();
      expectFieldsMarked(fixture, { defTestName: 'ne doit pas être vide' });
    });
  });

  it('should submit update definition form', () => {
    fixture.detectChanges();
    flushInit();

    const def = component.definitions()[0] as never;
    component.openEditDef(def);
    component.defForm.testName = 'Updated CBC';
    component.submitDefForm();

    const req = httpMock.expectOne(
      (r) => r.url.includes('/lab-test-definitions/def-1') && r.method === 'PUT',
    );
    req.flush({ data: mockDefinition({ testName: 'Updated CBC' }), success: true });

    // Reload triggered
    flushSearch();

    expect(component.showDefModal()).toBeFalse();
    expect(component.savingDef()).toBeFalse();
  });

  it('should confirm and execute delete definition', () => {
    fixture.detectChanges();
    flushInit();

    const def = component.definitions()[0] as never;
    component.confirmDeleteDef(def);
    expect(component.showDeleteDefConfirm()).toBeTrue();

    component.executeDeleteDef();
    const req = httpMock.expectOne(
      (r) => r.url.includes('/lab-test-definitions/def-1') && r.method === 'DELETE',
    );
    req.flush({ data: null, success: true });

    // Reload triggered
    flushSearch();

    expect(component.showDeleteDefConfirm()).toBeFalse();
    expect(component.deletingDefInProgress()).toBeFalse();
  });

  it('should cancel delete definition', () => {
    fixture.detectChanges();
    flushInit();

    const def = component.definitions()[0] as never;
    component.confirmDeleteDef(def);
    expect(component.showDeleteDefConfirm()).toBeTrue();

    component.cancelDeleteDef();
    expect(component.showDeleteDefConfirm()).toBeFalse();
    expect(component.deletingDef()).toBeNull();
  });

  it('flags stored thresholds missing either the operator or the value', () => {
    for (const condition of [{ thresholdValue: 11 }, { thresholdOperator: 'GT' }]) {
      expect(
        component.needsThresholdReview({ condition: JSON.stringify(condition) } as never),
      ).toBeTrue();
    }
  });

  it('shows a numeric threshold without inferring a unit from the trigger', () => {
    component.definitions.set([{ id: 'trigger', unit: 'mmol/L' } as never]);
    const instant = spyOn(TestBed.inject(TranslateService), 'instant').and.callThrough();
    component.describeCondition({
      triggerTestDefinitionId: 'trigger',
      condition: JSON.stringify({ thresholdOperator: 'GT', thresholdValue: 7 }),
    } as never);
    expect((instant.calls.mostRecent().args[1] as { value: string }).value).toBe('7');
  });

  it('review of #975: a reflex threshold that is not a number is shown as stored, never as NaN', () => {
    const translate = TestBed.inject(TranslateService);
    const instant = spyOn(translate, 'instant').and.callThrough();
    component.describeCondition({
      condition: JSON.stringify({ thresholdOperator: '>', thresholdValue: 'abc' }),
    } as never);
    expect((instant.calls.mostRecent().args[1] as { value: string }).value).toBe('abc');
    expect(
      component.needsThresholdReview({
        condition: JSON.stringify({ thresholdOperator: '>', thresholdValue: 2 }),
      } as never),
    ).toBeTrue();
    component.describeCondition({ condition: JSON.stringify({ thresholdOperator: '>' }) } as never);
    expect((instant.calls.mostRecent().args[1] as { value: string }).value).toBe('');
    component.describeCondition({
      condition: JSON.stringify({ thresholdOperator: '>', thresholdValue: 7.5 }),
    } as never);
    expect((instant.calls.mostRecent().args[1] as { value: string }).value).not.toContain('NaN');
  });
});
