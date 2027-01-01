import { provideRouter } from '@angular/router';
import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject } from 'rxjs';

import { StaffListComponent, joinReasons } from './staff-list';
import { StaffDeactivationImpact, StaffResponse, StaffService } from '../services/staff.service';
import { HospitalService } from '../services/hospital.service';
import { UserService } from '../services/user.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { PermissionService } from '../core/permission.service';
import { AuthService } from '../auth/auth.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

const authStub = { getUserProfile: () => ({ id: 'me' }), getUserId: () => 'me' };

/**
 * QA D195: the specialization list is medical specialties, and the server
 * requires one for doctors and radiologists only. The form required it for
 * pharmacists, nurses and lab staff too, and sent it for them.
 */
describe('StaffListComponent — specialization only for physicians (QA D195)', () => {
  let component: StaffListComponent;
  let staffService: jasmine.SpyObj<StaffService>;

  beforeEach(() => {
    staffService = jasmine.createSpyObj<StaffService>('StaffService', ['create', 'update', 'list']);
    staffService.create.and.returnValue(of({} as StaffResponse));
    staffService.list.and.returnValue(of([]));
    TestBed.configureTestingModule({
      providers: [
        { provide: StaffService, useValue: staffService },
        { provide: HospitalService, useValue: {} },
        { provide: UserService, useValue: {} },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: RoleContextService, useValue: {} },
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
        { provide: TranslateService, useValue: { instant: (k: string) => k } },
      ],
    });
    component = TestBed.runInInjectionContext(() => new StaffListComponent());
    spyOn(component, 'loadStaff');
  });

  for (const title of ['PHARMACIST', 'NURSE', 'LABORATORY_SCIENTIST']) {
    it(`does not ask a ${title} for a specialization, nor send one`, () => {
      component.form = {
        ...component.form,
        userId: 'u-1',
        hospitalName: 'H1',
        jobTitle: title,
        specialization: 'CARDIOLOGY',
        licenseNumber: 'LIC-1',
      } as never;
      expect(component.needsSpecialization).toBeFalse();
      component.submitForm();
      const payload = staffService.create.calls.mostRecent().args[0];
      expect(payload.specialization).toBeUndefined();
      // The licence is still theirs to record.
      expect(payload.licenseNumber).toBe('LIC-1');
    });
  }

  for (const title of ['NURSE', 'DOCTOR', 'RADIOLOGIST']) {
    it(`saves a ${title} with no licence number and sends none`, () => {
      component.form = {
        ...component.form,
        userId: 'u-1',
        hospitalName: 'H1',
        jobTitle: title,
        licenseNumber: '',
      } as never;
      expect(component.needsLicence).toBeTrue();
      component.submitForm();
      expect(staffService.create).toHaveBeenCalled();
      expect(staffService.create.calls.mostRecent().args[0].licenseNumber).toBeUndefined();
    });
  }

  for (const title of ['DOCTOR', 'RADIOLOGIST']) {
    it(`still asks a ${title} for a specialization`, () => {
      component.form = { ...component.form, jobTitle: title } as never;
      expect(component.needsSpecialization).toBeTrue();
    });
  }
});

describe('StaffListComponent — one hospital-admin job title (QA D541)', () => {
  let component: StaffListComponent;

  beforeEach(() => {
    const staffService = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staffService.list.and.returnValue(of([]));
    TestBed.configureTestingModule({
      providers: [
        { provide: StaffService, useValue: staffService },
        { provide: HospitalService, useValue: {} },
        { provide: UserService, useValue: {} },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: RoleContextService, useValue: {} },
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
        { provide: TranslateService, useValue: { instant: (k: string) => k } },
      ],
    });
    component = TestBed.runInInjectionContext(() => new StaffListComponent());
  });

  it('offers "hospital admin" once', () => {
    expect(component.jobTitles).toContain('HOSPITAL_ADMIN');
    expect(component.jobTitles).not.toContain('HOSPITAL_ADMINISTRATOR');
  });

  it('still finds the legacy HOSPITAL_ADMINISTRATOR rows under that one filter', () => {
    component.staff.set([
      { id: '1', jobTitle: 'HOSPITAL_ADMINISTRATOR' },
      { id: '2', jobTitle: 'HOSPITAL_ADMIN' },
      { id: '3', jobTitle: 'NURSE' },
    ] as StaffResponse[]);
    component.jobTitleFilter = 'HOSPITAL_ADMIN';
    component.applyFilter();
    expect(component.filtered().map((s) => s.id)).toEqual(['1', '2']);
  });

  it('filters by role and department and sorts the resulting staff by name', () => {
    component.staff.set([
      { id: '1', name: 'Zed', email: '', roleCode: 'NURSE', departmentName: 'Urgences' },
      { id: '2', name: 'Alice', email: '', roleCode: 'NURSE', departmentName: 'Urgences' },
      { id: '3', name: 'Other', email: '', roleCode: 'DOCTOR', departmentName: 'Urgences' },
      { id: '4', name: 'Elsewhere', email: '', roleCode: 'NURSE', departmentName: 'Pédiatrie' },
    ] as StaffResponse[]);
    component.roleFilter = 'NURSE';
    component.deptFilter = 'Urgences';
    component.applyFilter();
    expect(component.sortedStaff().map((s) => s.id)).toEqual(['2', '1']);
    component.sortBy('name');
    expect(component.sortedStaff().map((s) => s.id)).toEqual(['1', '2']);
    expect(component.sortAria('name')).toBe('descending');
    component.onCardSort({ field: 'name', direction: 'asc' });
    expect(component.sortedStaff().map((s) => s.id)).toEqual(['2', '1']);
  });
});

/** QA D818: a new staff member is never placed at an archived hospital. */
describe('StaffListComponent — no archived hospital for a new placement (QA D818)', () => {
  it('offers open hospitals, and an edited member keeps their own closed one', () => {
    TestBed.configureTestingModule({
      providers: [
        { provide: StaffService, useValue: { list: () => of([]) } },
        { provide: HospitalService, useValue: {} },
        { provide: UserService, useValue: {} },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: RoleContextService, useValue: {} },
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
        { provide: TranslateService, useValue: { instant: (k: string) => k } },
      ],
    });
    const component = TestBed.runInInjectionContext(() => new StaffListComponent());
    component.hospitals.set([
      { id: 'h1', name: 'CMA Pissy', lifecycleState: 'ACTIVE' },
      { id: 'h2', name: 'Ancien CMA', lifecycleState: 'ARCHIVED' },
      { id: 'h3', name: 'CSPS Tanghin', lifecycleState: 'SUSPENDED' },
    ] as never);
    expect(component.hospitalOptions().map((h) => h.id)).toEqual(['h1', 'h3']);
    component.editing.set({ id: 's1', hospitalName: 'Ancien CMA' } as StaffResponse);
    expect(component.hospitalOptions().map((h) => h.id)).toEqual(['h1', 'h2', 'h3']);
  });
});

describe('StaffListComponent — no deactivate on your own card (QA D916)', () => {
  it('offers Deactivate on a colleague card only, never on the signed-in account', () => {
    const staffService = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staffService.list.and.returnValue(
      of([
        // QA R107-07: the server lists no DEACTIVATE on the caller's own record (requireNotCallersOwn).
        { id: 's-me', userId: 'me', name: 'Qa Econome', active: true, availableActions: [] },
        {
          id: 's-other',
          userId: 'someone-else',
          name: 'Qa Veilleur',
          active: true,
          availableActions: ['DEACTIVATE'],
        },
      ] as StaffResponse[]),
    );
    TestBed.configureTestingModule({
      imports: [StaffListComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: StaffService, useValue: staffService },
        { provide: HospitalService, useValue: { getMyHospitalAsResponse: () => of(null) } },
        { provide: UserService, useValue: { list: () => of({ content: [] }) } },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: RoleContextService, useValue: { isSuperAdmin: () => false } },
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
      ],
    });
    const fixture = TestBed.createComponent(StaffListComponent);
    fixture.detectChanges();
    const buttons = (fixture.nativeElement as HTMLElement).querySelectorAll(
      '[data-test="staff-deactivate"]',
    );
    expect(buttons.length).toBe(1);
    expect(fixture.componentInstance.isOwnCard({ userId: 'me' } as StaffResponse)).toBeTrue();
  });
});

describe('joinReasons — one sentence per refused field (QA r41 L2)', () => {
  it('never prints two periods between reasons, whether a reason ends in one or not', () => {
    expect(
      joinReasons(['Nurses must have a start date', 'The end date is before the start date.']),
    ).toBe('Nurses must have a start date. The end date is before the start date.');
  });

  it('answers empty for no reason', () => {
    expect(joinReasons([])).toBe('');
  });
});

describe('D4021: staff deactivation is visible and reactivation follows the assignment workflow', () => {
  it('replaces Deactivate with an inactive badge and a recovery link, and shows the success toast', () => {
    let active = true;
    const assignmentId = '00000000-0000-0000-0000-000000004021';
    const staff = jasmine.createSpyObj<StaffService>('StaffService', [
      'list',
      'deactivate',
      'update',
      'deactivationImpact',
    ]);
    // QA r111 P3-01: the dialog loads what the deactivation does first; nothing here.
    staff.deactivationImpact.and.returnValue(
      of({
        futureAppointments: 0,
        activeTemplates: 0,
        openSlots: 0,
        appointments: [],
        templates: [],
      }),
    );
    staff.list.and.callFake(() =>
      of([
        {
          id: 's-other',
          userId: 'someone-else',
          name: 'Synthetic colleague',
          assignmentId,
          active,
          jobTitle: 'NURSE',
          // What the server lists before and after the switch-off (QA R107-07).
          availableActions: active ? ['DEACTIVATE'] : ['REACTIVATE'],
        } as StaffResponse,
      ]),
    );
    staff.deactivate.and.callFake(() => {
      active = false;
      return of(undefined);
    });
    const toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    TestBed.configureTestingModule({
      imports: [StaffListComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: StaffService, useValue: staff },
        { provide: HospitalService, useValue: { getMyHospitalAsResponse: () => of(null) } },
        { provide: UserService, useValue: { list: () => of({ content: [] }) } },
        { provide: ToastService, useValue: toast },
        { provide: RoleContextService, useValue: { isSuperAdmin: () => false } },
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', {
      COMMON: { ACTIVE: 'Active', INACTIVE: 'Inactive' },
      STAFF: { DEACTIVATED: 'Staff deactivated', REACTIVATE: 'Reactivate' },
    });
    translate.use('en');
    const fixture = TestBed.createComponent(StaffListComponent);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('table[data-testid="staff-table"]')).not.toBeNull();
    expect(root.querySelector('[data-test="staff-deactivate"]')?.textContent).toContain(
      'STAFF.DEACTIVATE',
    );
    (root.querySelector('[data-test="staff-deactivate"]') as HTMLButtonElement).click();
    fixture.componentInstance.executeDelete();
    fixture.detectChanges();
    expect(root.querySelector('.staff-status')?.textContent).toContain('Inactive');
    expect(root.querySelector('[data-test="staff-deactivate"]')).toBeNull();
    expect(root.querySelector('[data-test="staff-reactivate"]')?.getAttribute('href')).toBe(
      '/admin-assignments?reactivate=' + assignmentId,
    );
    expect(toast.success).toHaveBeenCalledWith('Staff deactivated');
    expect(staff.deactivate).toHaveBeenCalledOnceWith('s-other');
    expect(staff.update).not.toHaveBeenCalled();
  });
});

describe('review of #1732: the deactivation preview shows the member whose dialog is open', () => {
  it('ignores a late answer for a member whose dialog was cancelled', () => {
    const answers: Record<string, Subject<StaffDeactivationImpact>> = {
      a: new Subject<StaffDeactivationImpact>(),
      b: new Subject<StaffDeactivationImpact>(),
    };
    const staff = jasmine.createSpyObj<StaffService>('StaffService', [
      'list',
      'deactivationImpact',
    ]);
    staff.list.and.returnValue(of([]));
    staff.deactivationImpact.and.callFake((id: string) => answers[id].asObservable());
    TestBed.configureTestingModule({
      imports: [StaffListComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: StaffService, useValue: staff },
        { provide: HospitalService, useValue: { getMyHospitalAsResponse: () => of(null) } },
        { provide: UserService, useValue: { list: () => of({ content: [] }) } },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: RoleContextService, useValue: { isSuperAdmin: () => false } },
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
      ],
    });
    const component = TestBed.createComponent(StaffListComponent).componentInstance;
    const impact = (n: number): StaffDeactivationImpact => ({
      futureAppointments: n,
      activeTemplates: 0,
      openSlots: 0,
      appointments: [],
      templates: [],
    });

    component.confirmDelete({ id: 'a', name: 'Synthetic A' } as StaffResponse);
    component.cancelDelete();
    component.confirmDelete({ id: 'b', name: 'Synthetic B' } as StaffResponse);
    answers['a'].next(impact(7));
    expect(component.deactivationImpact()).toBeNull();
    expect(component.impactLoading()).toBeTrue();

    answers['b'].next(impact(2));
    expect(component.deactivationImpact()?.futureAppointments).toBe(2);
    expect(component.impactLoading()).toBeFalse();
    expect(answers['a'].observed).toBeFalse();
  });
});

describe('QA R107-07: staff row actions follow the server', () => {
  it('offers neither « Désactiver » nor « Réactiver » the server would refuse', () => {
    const staff = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staff.list.and.returnValue(
      of([
        // Active, but out of reach (another administrator, a head of department): no switch-off.
        { id: 's-1', userId: 'u-1', name: 'Synthetic A', active: true, availableActions: [] },
        // Switched off, its assignment out of reach: no recovery link.
        {
          id: 's-2',
          userId: 'u-2',
          name: 'Synthetic B',
          active: false,
          assignmentId: '00000000-0000-0000-0000-000000010707',
          availableActions: [],
        },
      ] as Partial<StaffResponse>[] as StaffResponse[]),
    );
    TestBed.configureTestingModule({
      imports: [StaffListComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: StaffService, useValue: staff },
        { provide: HospitalService, useValue: { getMyHospitalAsResponse: () => of(null) } },
        { provide: UserService, useValue: { list: () => of({ content: [] }) } },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['success']) },
        { provide: RoleContextService, useValue: { isSuperAdmin: () => false } },
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
      ],
    });
    const fixture = TestBed.createComponent(StaffListComponent);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('[data-test="staff-deactivate"]')).toBeNull();
    expect(root.querySelector('[data-test="staff-reactivate"]')).toBeNull();
    TestBed.resetTestingModule();
  });
});

describe('r96: the staff directory prints the role once', () => {
  function roleCells(members: Partial<StaffResponse>[]): HTMLElement[] {
    const staff = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staff.list.and.returnValue(of(members as StaffResponse[]));
    TestBed.configureTestingModule({
      imports: [StaffListComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: StaffService, useValue: staff },
        { provide: HospitalService, useValue: { getMyHospitalAsResponse: () => of(null) } },
        { provide: UserService, useValue: { list: () => of({ content: [] }) } },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['success']) },
        { provide: RoleContextService, useValue: { isSuperAdmin: () => false } },
        { provide: AuthService, useValue: authStub },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
      ],
    });
    const fixture = TestBed.createComponent(StaffListComponent);
    fixture.detectChanges();
    return Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('.staff-role-cell'));
  }

  it('drops the job-title line when it repeats the role, keeps it when it adds something', () => {
    const cells = roleCells([
      { id: 's1', name: 'A', roleCode: 'ROLE_NURSE', jobTitle: 'NURSE', active: true },
      {
        id: 's2',
        name: 'B',
        roleCode: 'ROLE_STORE_MANAGER',
        jobTitle: 'ADMINISTRATIVE_STAFF',
        active: true,
      },
    ]);
    expect(cells.length).toBe(2);
    const lines = (cell: HTMLElement) =>
      (cell.innerText ?? '')
        .split('\n')
        .map((line) => line.trim())
        .filter(Boolean);
    // The role and the job title of the first member read the same: one line.
    expect(lines(cells[0]).length).toBe(1);
    expect(cells[0].querySelector('[data-test="staff-job-title"]')).toBeNull();
    // The second member's job title says something else: it keeps its line.
    expect(lines(cells[1]).length).toBe(2);
    expect(lines(cells[1])[0]).not.toBe(lines(cells[1])[1]);
  });

  it('compares the words, not their case or spacing', () => {
    const c = StaffListComponent.prototype.addsToRole;
    expect(c('Infirmier(ère)', ' infirmier(ère) ')).toBeFalse();
    expect(c('Gestionnaire de stock', 'Personnel administratif')).toBeTrue();
    expect(c('Infirmier(ère)', '')).toBeFalse();
  });
});
