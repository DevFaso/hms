import { mouseClick } from '../testing/mouse-click';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';

import { AdminAssignmentsComponent } from './admin-assignments';
import { AssignmentAdminService, AssignmentResponse } from '../services/assignment-admin.service';
import { HospitalService } from '../services/hospital.service';
import { RoleResponse, RoleService } from '../services/role.service';
import { RoleContextService } from '../core/role-context.service';
import { AuthService } from '../auth/auth.service';
import { ToastService } from '../core/toast.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA D194: a PATIENT assignment is activated by the patient's verification,
 * so the server refuses active=true; the create form had Actif checked by
 * default and sent it, which the server refused.
 */
describe('AdminAssignmentsComponent — patient assignments start inactive (QA D194)', () => {
  let component: AdminAssignmentsComponent;
  let service: jasmine.SpyObj<AssignmentAdminService>;

  beforeEach(() => {
    service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'create',
      'update',
    ]);
    service.create.and.returnValue(of({} as AssignmentResponse));
    TestBed.configureTestingModule({
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: {} },
        { provide: RoleService, useValue: {} },
        { provide: RoleContextService, useValue: { hasAnyActiveRole: () => true } },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: TranslateService, useValue: { instant: (k: string) => k } },
        { provide: ActivatedRoute, useValue: {} },
      ],
    });
    component = TestBed.runInInjectionContext(() => new AdminAssignmentsComponent());
    spyOn(component, 'load');
    component.roles.set([
      { id: 'r-patient', code: 'ROLE_PATIENT' } as RoleResponse,
      { id: 'r-nurse', code: 'ROLE_NURSE' } as RoleResponse,
    ]);
    component.formUserIdentifier.set('qa.user');
  });

  it('sends a patient assignment inactive even though Actif defaults to checked', () => {
    component.formActive.set(true);
    component.formRoleId.set('r-patient');
    expect(component.patientRoleSelected()).toBeTrue();
    component.submitCreate();
    expect(service.create.calls.mostRecent().args[0].active).toBeFalse();
  });

  it('keeps the chosen state for any other role', () => {
    component.formActive.set(true);
    component.formRoleId.set('r-nurse');
    expect(component.patientRoleSelected()).toBeFalse();
    component.submitCreate();
    expect(service.create.calls.mostRecent().args[0].active).toBeTrue();
  });
});

/**
 * QA D664 replay (rendered): HOSPITAL_ADMIN_A opens /admin-assignments and
 * "Nouvelle affectation". The role dropdown offered Patient(e), Super
 * administrateur, Administrateur and Administrateur hôpital, each refused by
 * the server on submit. It now lists only what the caller may grant.
 */
describe('AdminAssignmentsComponent — the role dropdown lists only grantable roles (QA D664)', () => {
  const roleRows = [
    { id: 'r-patient', code: 'ROLE_PATIENT', name: 'ROLE_PATIENT', authority: 'ROLE_PATIENT' },
    {
      id: 'r-super',
      code: 'ROLE_SUPER_ADMIN',
      name: 'ROLE_SUPER_ADMIN',
      authority: 'ROLE_SUPER_ADMIN',
    },
    { id: 'r-admin', code: 'ROLE_ADMIN', name: 'ROLE_ADMIN', authority: 'ROLE_ADMIN' },
    {
      id: 'r-hadmin',
      code: 'ROLE_HOSPITAL_ADMIN',
      name: 'ROLE_HOSPITAL_ADMIN',
      authority: 'ROLE_HOSPITAL_ADMIN',
    },
    { id: 'r-nurse', code: 'ROLE_NURSE', name: 'ROLE_NURSE', authority: 'ROLE_NURSE' },
  ] as RoleResponse[];

  /** The caller works at both; the request acts at hosp-a. */
  const heldHospitals = [
    { id: 'hosp-a', name: 'A' },
    { id: 'hosp-b', name: 'B' },
  ];
  let offeredHospitals: string[] = [];

  function render(superAdmin: boolean) {
    const service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'list',
    ]);
    service.list.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0 }) as never,
    );
    TestBed.configureTestingModule({
      imports: [AdminAssignmentsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: { list: () => of(heldHospitals) } },
        { provide: RoleService, useValue: { list: () => of(roleRows) } },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => superAdmin,
            // The caller is a super-admin, or else a hospital admin.
            hasAnyActiveRole: (roles: string[]) =>
              superAdmin || roles.includes('ROLE_HOSPITAL_ADMIN'),
            activeHospitalId: 'hosp-a',
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({}) } },
        },
      ],
    });
    const fixture = TestBed.createComponent(AdminAssignmentsComponent);
    fixture.detectChanges();
    offeredHospitals = fixture.componentInstance.hospitals().map((h) => h.id);
    fixture.componentInstance.openCreate();
    fixture.detectChanges();
    const select = (fixture.nativeElement as HTMLElement).querySelector(
      '[role="dialog"] select',
    ) as HTMLSelectElement;
    return Array.from(select.options)
      .map((o) => o.value)
      .filter((v) => v !== '');
  }

  it('offers a hospital admin neither the patient role nor any admin role', () => {
    expect(render(false)).toEqual(['r-nurse']);
  });

  it('offers a hospital admin of two hospitals the one acted at, a super-admin every hospital', () => {
    render(false);
    expect(offeredHospitals).toEqual(['hosp-a']);
    TestBed.resetTestingModule();
    render(true);
    expect(offeredHospitals).toEqual(['hosp-a', 'hosp-b']);
  });

  it('offers a super-admin the admin roles, but never the patient role', () => {
    expect(render(true)).toEqual(['r-super', 'r-admin', 'r-hadmin', 'r-nurse']);
  });
});

/**
 * QA D818: "Nouvelle affectation" offered the archived hospital, which the
 * server then refused with 409. Every picker that grants a role offers only
 * open hospitals; the list filter still finds old rows at an archived one.
 */
describe('AdminAssignmentsComponent — no archived hospital in a granting picker (QA D818)', () => {
  const hospitals = [
    { id: 'h-open', name: 'CMA Pissy', lifecycleState: 'ACTIVE' },
    { id: 'h-suspended', name: 'CSPS Tanghin', lifecycleState: 'SUSPENDED' },
    { id: 'h-archived', name: 'Ancien CMA', lifecycleState: 'ARCHIVED' },
    { id: 'h-purge', name: 'CMA à purger', lifecycleState: 'PENDING_PURGE' },
    { id: 'h-legacy', name: 'Sans état' },
  ];

  function render() {
    const service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'list',
    ]);
    service.list.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0 }) as never,
    );
    TestBed.configureTestingModule({
      imports: [AdminAssignmentsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: { list: () => of(hospitals) } },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => true,
            hasAnyActiveRole: () => true,
            activeHospitalId: null,
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({}) } },
        },
      ],
    });
    const fixture = TestBed.createComponent(AdminAssignmentsComponent);
    fixture.detectChanges();
    return fixture;
  }

  const OPEN = ['h-open', 'h-suspended', 'h-legacy'];
  const optionValues = (select: Element | null) =>
    Array.from((select as HTMLSelectElement).options)
      .map((o) => o.value)
      .filter((v) => v !== '');

  it('the new-assignment hospital picker offers only open hospitals', () => {
    const fixture = render();
    fixture.componentInstance.openCreate();
    fixture.detectChanges();
    const selects = (fixture.nativeElement as HTMLElement).querySelectorAll(
      '[role="dialog"] select',
    );
    // [0] is the role, [1] the hospital.
    expect(optionValues(selects[1])).toEqual(OPEN);
  });

  it('the list filter still lists the archived hospital, for its old rows', () => {
    const fixture = render();
    const filter = (fixture.nativeElement as HTMLElement).querySelector('select.filter-select');
    expect(optionValues(filter)).toContain('h-archived');
  });

  it('a list filtered on an archived hospital does not preselect it in a new assignment', () => {
    const fixture = render();
    fixture.componentInstance.filterHospitalId.set('h-archived');
    fixture.componentInstance.openCreate();
    expect(fixture.componentInstance.formHospitalId()).toBe('');
    fixture.componentInstance.openImport();
    expect(fixture.componentInstance.importDefaultHospitalId()).toBe('');
    fixture.componentInstance.filterHospitalId.set('h-open');
    fixture.componentInstance.openCreate();
    expect(fixture.componentInstance.formHospitalId()).toBe('h-open');
    fixture.componentInstance.openImport();
    expect(fixture.componentInstance.importDefaultHospitalId()).toBe('h-open');
  });

  it('the multi-assign checkboxes offer only open hospitals', () => {
    const fixture = render();
    fixture.componentInstance.openMulti();
    fixture.detectChanges();
    const labels = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('[role="dialog"] .check-field'),
    ).map((l) => l.textContent!.trim());
    expect(labels).toContain('CMA Pissy');
    expect(labels).not.toContain('Ancien CMA');
    expect(labels).not.toContain('CMA à purger');
  });

  it('the import default hospital offers only open hospitals', () => {
    const fixture = render();
    fixture.componentInstance.openImport();
    fixture.detectChanges();
    const hospitalSelects = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('[role="dialog"] select'),
    ).filter((sel) => optionValues(sel).includes('h-open'));
    expect(hospitalSelects.length).toBe(1);
    expect(optionValues(hospitalSelects[0])).toEqual(OPEN);
  });

  it('editing a row at a hospital archived since still shows that hospital', () => {
    const fixture = render();
    fixture.componentInstance.openEdit({
      id: 'a-1',
      roleId: 'r-nurse',
      hospitalId: 'h-archived',
      active: false,
    } as AssignmentResponse);
    expect(fixture.componentInstance.formHospitalOptions().map((h) => h.id)).toEqual([
      ...OPEN,
      'h-archived',
    ]);
  });
});

/**
 * QA round 14: a 409 on delete said "a staff record still references this
 * assignment" whatever was in the way (a department, encounters...). The
 * server names it in the reader's language; the toast shows that.
 */
describe('AdminAssignmentsComponent — delete refusal names what still uses the assignment', () => {
  let component: AdminAssignmentsComponent;
  let service: jasmine.SpyObj<AssignmentAdminService>;
  let toast: jasmine.SpyObj<ToastService>;
  const row = { id: 'a-1' } as AssignmentResponse;

  beforeEach(() => {
    service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', ['delete']);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    TestBed.configureTestingModule({
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: {} },
        { provide: RoleService, useValue: {} },
        { provide: RoleContextService, useValue: { hasAnyActiveRole: () => true } },
        { provide: ToastService, useValue: toast },
        { provide: TranslateService, useValue: { instant: (k: string) => k } },
        { provide: ActivatedRoute, useValue: {} },
      ],
    });
    component = TestBed.runInInjectionContext(() => new AdminAssignmentsComponent());
    spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
  });

  it("shows the server's sentence on a 409", async () => {
    service.delete.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 409,
            error: { message: 'Impossible de supprimer l’affectation : … des services.' },
          }),
      ),
    );
    await component.delete(row);
    expect(toast.error).toHaveBeenCalledWith(
      'Impossible de supprimer l’affectation : … des services.',
    );
  });

  it('falls back to the generic conflict text when the 409 has no message', async () => {
    service.delete.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 409, error: null })),
    );
    await component.delete(row);
    expect(toast.error).toHaveBeenCalledWith('ASSIGN_ADMIN.DELETE_CONFLICT');
  });

  it('keeps the generic error for anything other than a 409', async () => {
    service.delete.and.returnValue(
      throwError(
        () => new HttpErrorResponse({ status: 500, error: { message: 'Internal Server Error' } }),
      ),
    );
    await component.delete(row);
    expect(toast.error).toHaveBeenCalledWith('ASSIGN_ADMIN.ACTION_ERROR');
  });
});

/**
 * QA D902 replay: the dev super-admin opened /admin-assignments with no
 * filter and clicked the trash icon on the first row, their own global
 * assignment; it was deleted and the account lost super-admin. The own row
 * now offers no delete or deactivate, and the server's 409 reads in words.
 */
describe('AdminAssignmentsComponent — the signed-in account cannot remove its own row (QA D902)', () => {
  let component: AdminAssignmentsComponent;
  let service: jasmine.SpyObj<AssignmentAdminService>;
  let toast: jasmine.SpyObj<ToastService>;
  const own = { id: 'a-own', userId: 'u-me', active: true } as AssignmentResponse;
  const other = { id: 'a-other', userId: 'u-other', active: true } as AssignmentResponse;

  beforeEach(() => {
    service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'deactivate',
    ]);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    TestBed.configureTestingModule({
      providers: [
        {
          provide: AuthService,
          useValue: { getUserProfile: () => ({ id: 'u-me' }), getUserId: () => 'u-me' },
        },
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: {} },
        { provide: RoleService, useValue: {} },
        { provide: RoleContextService, useValue: { hasAnyActiveRole: () => true } },
        { provide: ToastService, useValue: toast },
        { provide: TranslateService, useValue: { instant: (k: string) => k } },
        { provide: ActivatedRoute, useValue: {} },
      ],
    });
    component = TestBed.runInInjectionContext(() => new AdminAssignmentsComponent());
  });

  it('treats only the caller’s own row as their own', () => {
    expect(component.isOwnRow(own)).toBeTrue();
    expect(component.isOwnRow(other)).toBeFalse();
    expect(component.isOwnRow({ id: 'a-x' } as AssignmentResponse)).toBeFalse();
  });

  it('QA CX-010: deactivating asks first; a no sends nothing', async () => {
    const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
    await component.deactivate(other);
    expect(ask).toHaveBeenCalledTimes(1);
    expect(service.deactivate).not.toHaveBeenCalled();
  });

  it('shows the server’s sentence when a deactivation is refused with a 409', async () => {
    spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
    const sentence =
      'Cette modification laisserait la plateforme sans aucun super administrateur actif. Attribuez d’abord ce rôle à un autre compte.';
    service.deactivate.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 409, error: { message: sentence } })),
    );
    await component.deactivate(other);
    expect(toast.error).toHaveBeenCalledWith(sentence);
  });
});

describe('AdminAssignmentsComponent — no trash icon on the caller’s own row, rendered (QA D902)', () => {
  it('renders delete on another account’s row and not on the signed-in account’s', () => {
    const rows = [
      // QA R107-07: the server lists no DELETE on the caller's own row (requireNotCallersOwn).
      {
        id: 'a-own',
        userId: 'u-me',
        active: true,
        roleCode: 'ROLE_SUPER_ADMIN',
        availableActions: ['EDIT'],
      },
      {
        id: 'a-other',
        userId: 'u-other',
        active: true,
        roleCode: 'ROLE_NURSE',
        availableActions: ['EDIT', 'DEACTIVATE', 'DELETE'],
      },
    ] as AssignmentResponse[];
    const service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'list',
    ]);
    service.list.and.returnValue(
      of({ content: rows, totalElements: 2, totalPages: 1, number: 0 }) as never,
    );
    TestBed.configureTestingModule({
      imports: [AdminAssignmentsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: AuthService,
          useValue: { getUserProfile: () => ({ id: 'u-me' }), getUserId: () => 'u-me' },
        },
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: { list: () => of([]) } },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => true,
            hasAnyActiveRole: () => true,
            activeHospitalId: null,
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({}) } },
        },
      ],
    });
    const fixture = TestBed.createComponent(AdminAssignmentsComponent);
    fixture.detectChanges();
    const bodyRows = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr'),
    ) as HTMLElement[];
    expect(bodyRows.length).toBe(2);
    expect(bodyRows[0].querySelector('[data-test="assignment-delete"]')).toBeNull();
    expect(bodyRows[1].querySelector('[data-test="assignment-delete"]')).not.toBeNull();
  });
});

/**
 * QA R107-07: « Renvoyer l'activation » and « Nouveau code » were shown from
 * the row's own flags and answered 404 on rows the caller may read but not
 * change. Each row button now follows the server's `availableActions`.
 */
describe('AdminAssignmentsComponent — row buttons follow the server (QA R107-07)', () => {
  function renderRows(rows: AssignmentResponse[]) {
    const service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'list',
    ]);
    service.list.and.returnValue(
      of({ content: rows, totalElements: rows.length, totalPages: 1, number: 0 }) as never,
    );
    TestBed.configureTestingModule({
      imports: [AdminAssignmentsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: AuthService,
          useValue: { getUserProfile: () => ({ id: 'u-me' }), getUserId: () => 'u-me' },
        },
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: { list: () => of([]) } },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => true,
            hasAnyActiveRole: () => true,
            activeHospitalId: null,
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({}) } },
        },
      ],
    });
    const fixture = TestBed.createComponent(AdminAssignmentsComponent);
    fixture.detectChanges();
    return Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr'),
    ) as HTMLElement[];
  }
  const BUTTONS = [
    'assignment-edit',
    'assignment-regenerate',
    'assignment-resend',
    'assignment-deactivate',
    'assignment-reactivate',
    'assignment-delete',
  ];
  const shown = (tr: HTMLElement) =>
    BUTTONS.filter((test) => tr.querySelector(`[data-test="${test}"]`) !== null);

  afterEach(() => TestBed.resetTestingModule());

  it('a pending row the server lists nothing for offers only the details, whatever its own flags say', () => {
    const [tr] = renderRows([
      {
        id: 'a-1',
        userId: 'u-x',
        active: false,
        confirmationVerified: false,
        availableActions: [],
      },
    ] as AssignmentResponse[]);
    expect(shown(tr)).toEqual([]);
    expect(tr.querySelectorAll('button').length).toBe(1);
  });

  it('a row with no availableActions at all (an older server) offers no action either', () => {
    const [tr] = renderRows([
      { id: 'a-1', userId: 'u-x', active: false, confirmationVerified: false },
    ] as AssignmentResponse[]);
    expect(shown(tr)).toEqual([]);
  });

  it('each listed action gets its button, and only those', () => {
    const [pendingRow, retired] = renderRows([
      {
        id: 'a-1',
        userId: 'u-x',
        active: false,
        confirmationVerified: false,
        availableActions: ['RESEND_ACTIVATION', 'DEACTIVATE'],
      },
      {
        id: 'a-2',
        userId: 'u-y',
        active: false,
        confirmationVerified: true,
        availableActions: ['EDIT', 'REGENERATE_CODE', 'REACTIVATE', 'DELETE'],
      },
    ] as AssignmentResponse[]);
    expect(shown(pendingRow)).toEqual(['assignment-resend', 'assignment-deactivate']);
    expect(shown(retired)).toEqual([
      'assignment-edit',
      'assignment-regenerate',
      'assignment-reactivate',
      'assignment-delete',
    ]);
  });
});

/**
 * QA D915: a hospital admin ticked "Actif" on an inactive row and the server
 * refused it. Only a super-admin switches a row on directly; the form now says
 * so and keeps the row as it is.
 */
describe('AdminAssignmentsComponent — a hospital admin is not offered "Active" on an inactive row (QA D915)', () => {
  let component: AdminAssignmentsComponent;
  let service: jasmine.SpyObj<AssignmentAdminService>;
  let superAdmin: boolean;

  beforeEach(() => {
    superAdmin = false;
    service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', ['update']);
    service.update.and.returnValue(of({} as AssignmentResponse));
    TestBed.configureTestingModule({
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: {} },
        { provide: RoleService, useValue: {} },
        {
          provide: RoleContextService,
          useValue: { isSuperAdmin: () => superAdmin, hasAnyActiveRole: () => true },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: TranslateService, useValue: { instant: (k: string) => k } },
        { provide: ActivatedRoute, useValue: {} },
      ],
    });
    component = TestBed.runInInjectionContext(() => new AdminAssignmentsComponent());
    spyOn(component, 'load');
    component.roles.set([{ id: 'r-nurse', code: 'ROLE_NURSE' } as RoleResponse]);
  });

  const inactiveRow = {
    id: 'a1',
    userId: 'u1',
    roleId: 'r-nurse',
    hospitalId: 'h1',
    active: false,
  } as AssignmentResponse;

  it('locks "Active" for a hospital admin and leaves the state out of the save', () => {
    component.openEdit(inactiveRow);
    expect(component.activationLocked()).toBeTrue();
    component.formActive.set(true);
    component.submitEdit();
    expect(service.update.calls.mostRecent().args[1].active).toBeUndefined();
  });

  it('still offers it on an active row, and to a super-admin', () => {
    component.openEdit({ ...inactiveRow, active: true });
    expect(component.activationLocked()).toBeFalse();
    superAdmin = true;
    component.openEdit(inactiveRow);
    expect(component.activationLocked()).toBeFalse();
    component.formActive.set(true);
    component.submitEdit();
    expect(service.update.calls.mostRecent().args[1].active).toBeTrue();
  });
});

describe('D4021: reactivation links use the existing confirmation policy', () => {
  for (const superAdmin of [false, true]) {
    it(`opens a reviewable form without writing, super-admin=${superAdmin}`, () => {
      const id = '00000000-0000-0000-0000-000000004021';
      const service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
        'list',
        'getById',
        'update',
        'create',
        'regenerateCode',
      ]);
      service.list.and.returnValue(
        of({ content: [], number: 0, totalPages: 0, totalElements: 0 }) as never,
      );
      // QA R107-07: the server lists REACTIVATE for a super-admin only, a new code for both.
      service.getById.and.returnValue(
        of({
          id,
          active: false,
          roleId: 'nurse',
          hospitalId: 'hospital',
          availableActions: superAdmin
            ? ['EDIT', 'REGENERATE_CODE', 'REACTIVATE']
            : ['EDIT', 'REGENERATE_CODE'],
        } as AssignmentResponse),
      );
      TestBed.configureTestingModule({
        providers: [
          { provide: AssignmentAdminService, useValue: service },
          { provide: HospitalService, useValue: { list: () => of([]) } },
          { provide: RoleService, useValue: { list: () => of([]) } },
          { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
          {
            provide: RoleContextService,
            useValue: {
              isSuperAdmin: () => superAdmin,
              hasAnyActiveRole: () => true,
              activeHospitalId: 'hospital',
            },
          },
          {
            provide: ToastService,
            useValue: jasmine.createSpyObj('ToastService', ['error', 'success']),
          },
          { provide: TranslateService, useValue: { instant: (key: string) => key } },
          {
            provide: ActivatedRoute,
            useValue: { snapshot: { queryParamMap: convertToParamMap({ reactivate: id }) } },
          },
        ],
      });
      const component = TestBed.runInInjectionContext(() => new AdminAssignmentsComponent());
      spyOn(component, 'load');
      component.ngOnInit();
      expect(service.getById).toHaveBeenCalledOnceWith(id);
      // QA D4319 (r82): a super-administrator gets the reactivation question, not the edit form.
      expect(component.modal()).toBe(superAdmin ? 'reactivate' : 'detail');
      expect(component.selected()?.id).toBe(id);
      expect(service.update).not.toHaveBeenCalled();
      expect(service.create).not.toHaveBeenCalled();
      expect(service.regenerateCode).not.toHaveBeenCalled();
      if (superAdmin) {
        const row = component.selected()!;
        service.update.and.returnValue(of({ ...row, active: true }));
        component.submitReactivate();
        // The same assignment, same role and hospital, switched back on.
        expect(service.update).toHaveBeenCalledOnceWith(
          id,
          jasmine.objectContaining({ roleId: 'nurse', hospitalId: 'hospital', active: true }),
        );
        expect(component.modal()).toBeNull();
      }
      if (!superAdmin) {
        const row = component.selected()!;
        component.openRegen(row);
        expect(component.modal()).toBe('regen');
        expect(service.regenerateCode).not.toHaveBeenCalled();
        service.regenerateCode.and.returnValue(of(row));
        component.submitRegen();
        expect(service.regenerateCode).toHaveBeenCalledOnceWith(id, true);
        expect(service.update).not.toHaveBeenCalled();
      }
    });
  }
});

describe('D4021 rendered recovery dialog hand-off', () => {
  it('a real mouse replaces details with confirmation and sends only after explicit confirmation', async () => {
    const id = '00000000-0000-0000-0000-000000004021';
    const row = {
      id,
      userId: 'colleague',
      active: false,
      confirmationVerified: false,
      roleId: 'nurse',
      roleCode: 'ROLE_NURSE',
      hospitalId: 'hospital',
      availableActions: ['EDIT', 'REGENERATE_CODE', 'RESEND_ACTIVATION', 'DEACTIVATE', 'DELETE'],
    } as AssignmentResponse;
    const service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'list',
      'getById',
      'regenerateCode',
      'update',
    ]);
    service.list.and.returnValue(
      of({ content: [], number: 0, totalPages: 0, totalElements: 0 }) as never,
    );
    service.getById.and.returnValue(of(row));
    service.regenerateCode.and.returnValue(of(row));
    TestBed.configureTestingModule({
      imports: [AdminAssignmentsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: { list: () => of([]) } },
        { provide: RoleService, useValue: { list: () => of([]) } },
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => false,
            hasAnyActiveRole: () => true,
            activeHospitalId: 'hospital',
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['error', 'success', 'warning']),
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({ reactivate: id }) } },
        },
      ],
    });
    const fixture = TestBed.createComponent(AdminAssignmentsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const reinvite = host.querySelector('[data-testid="assignment-reinvite"]') as HTMLButtonElement;
    expect(reinvite).not.toBeNull();
    mouseClick(reinvite);
    fixture.detectChanges();
    await fixture.whenStable();
    expect(host.querySelector('#admin-assignments-dialog-3-title')).toBeNull();
    expect(host.querySelector('#admin-assignments-dialog-2-title')).not.toBeNull();
    expect(service.regenerateCode).not.toHaveBeenCalled();
    const confirm = host.querySelector(
      '[role="dialog"] .modal-actions .btn-primary',
    ) as HTMLButtonElement;
    mouseClick(confirm);
    fixture.detectChanges();
    await fixture.whenStable();
    expect(service.regenerateCode).toHaveBeenCalledOnceWith(id, true);
    expect(service.update).not.toHaveBeenCalled();
    expect(host.querySelector('[role="dialog"]')).toBeNull();
  });
});

/** r101 follow-up (date-guarded loaders): a page, a filter or Retry never reads while a date field shows a day it refuses. */
describe('AdminAssignmentsComponent — date-guarded loaders', () => {
  it('a page asked for while the form shows a refused start date reads nothing; a re-read after a change still does', () => {
    const service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'list',
    ]);
    service.list.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0 }) as never,
    );
    TestBed.configureTestingModule({
      imports: [AdminAssignmentsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: { list: () => of([]) } },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => true,
            hasAnyActiveRole: () => true,
            activeHospitalId: 'hosp-a',
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({}) } },
        },
      ],
    });
    const fixture = TestBed.createComponent(AdminAssignmentsComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.openCreate();
    fixture.detectChanges();
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      '[role="dialog"] input[data-date-field]',
    )!;
    const type = (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    type(input, '31/02/2026');
    const before = service.list.calls.count();
    c.load(0);
    expect(service.list.calls.count()).toBe(before);
    expect(input.getAttribute('aria-invalid')).toBe('true');
    // A save's re-read is unchecked: the list it re-reads was never loaded for the draft.
    c.reloadAfterChange(0);
    expect(service.list.calls.count()).toBe(before + 1);
    type(input, '01/02/2026');
    c.load(0);
    expect(service.list.calls.count()).toBe(before + 2);
  });

  it('review of #1674: a re-read after a change uses the filters the list was read with, never one edited since', () => {
    const service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'list',
    ]);
    service.list.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0 }) as never,
    );
    TestBed.configureTestingModule({
      imports: [AdminAssignmentsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        { provide: AssignmentAdminService, useValue: service },
        { provide: HospitalService, useValue: { list: () => of([]) } },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => true,
            hasAnyActiveRole: () => true,
            activeHospitalId: 'hosp-a',
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({}) } },
        },
      ],
    });
    const fixture = TestBed.createComponent(AdminAssignmentsComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.filterSearch.set('alpha');
    c.applyFilters();
    c.filterSearch.set('edited, never applied');
    c.reloadAfterChange(0);
    expect(service.list.calls.mostRecent().args[2]).toEqual(
      jasmine.objectContaining({ search: 'alpha' }),
    );
  });
});
