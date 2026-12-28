import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { By } from '@angular/platform-browser';
import { TranslateService } from '@ngx-translate/core';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import { EMPTY, of, throwError } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import { expectEmptySubmitRefusal } from '../testing/form-refusal-behaviour';

import { UserListComponent } from './user-list';
import { UserService, UserDetail } from '../services/user.service';
import { RoleResponse, RoleService } from '../services/role.service';
import { HospitalService } from '../services/hospital.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { AuthService } from '../auth/auth.service';
import {
  ImpersonationIdentityChangedError,
  ImpersonationService,
} from '../services/impersonation.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * Registration: no username or password is asked (the server generates
 * one-time credentials), the licence number is never required, e-mail is
 * optional for a patient-only registration, and a phone is validated.
 */
describe('UserListComponent registration', () => {
  let fixture: ComponentFixture<UserListComponent>;
  let component: UserListComponent;
  let users: jasmine.SpyObj<UserService>;
  let toast: jasmine.SpyObj<ToastService>;

  const page = { content: [], number: 0, totalPages: 0, totalElements: 0 };

  beforeEach(() => {
    users = jasmine.createSpyObj<UserService>('UserService', [
      'list',
      'search',
      'adminRegister',
      'update',
      'getById',
    ]);
    users.list.and.returnValue(of(page) as never);
    users.search.and.returnValue(of(page) as never);
    users.adminRegister.and.returnValue(of({ id: 'u1' } as UserDetail));
    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'warning',
      'info',
    ]);

    TestBed.configureTestingModule({
      imports: [UserListComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        provideRouter([]),
        { provide: UserService, useValue: users },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: HospitalService,
          useValue: { list: () => of({ content: [] }), getMyHospitalAsResponse: () => of(null) },
        },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: { isSuperAdmin: () => true, hasAnyActiveRole: () => true },
        },
        { provide: ImpersonationService, useValue: { active: () => null } },
      ],
    });
    fixture = TestBed.createComponent(UserListComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  function openCreateWith(roles: string[]): void {
    component.openCreate();
    component.selectedRoles = roles;
    component.createForm.firstName = 'Awa';
    component.createForm.lastName = 'Traoré';
    component.createForm.phoneNumber = '70202020';
    fixture.detectChanges();
  }

  it('support sessions use server eligibility even when a super-admin displays a nurse role', () => {
    const target = {
      id: 'platform-admin',
      username: 'platform',
      email: '',
      firstName: 'Synthetic',
      lastName: 'Admin',
      active: true,
      accessActive: true,
      deleted: false,
      roleName: 'ROLE_NURSE',
      roleCount: 1,
      profileType: 'STAFF',
      impersonationEligible: false,
    };
    expect(component.canImpersonate(target)).toBeFalse();
    expect(component.canImpersonate({ ...target, impersonationEligible: true })).toBeTrue();
    expect(component.canImpersonate({ ...target, impersonationEligible: undefined })).toBeFalse();
  });

  it('support session: the target role is chosen as at sign-in, and sent with the start', () => {
    const impersonation = TestBed.inject(ImpersonationService) as unknown as Record<
      string,
      unknown
    >;
    const start = jasmine.createSpy('start').and.returnValue(of({}));
    impersonation['selectableRoles'] = jasmine
      .createSpy('selectableRoles')
      .and.returnValue(of(['ROLE_NURSE', 'ROLE_HOSPITAL_ADMIN']));
    impersonation['start'] = start;
    const target = {
      id: 'multi',
      username: 'multi.role',
      email: '',
      firstName: 'Synthetic',
      lastName: 'Staff',
      active: true,
      accessActive: true,
      deleted: false,
      roleName: 'ROLE_NURSE',
      roleCount: 2,
      profileType: 'STAFF',
      impersonationEligible: true,
    };

    component.openImpersonate(target);
    fixture.detectChanges();
    const select = fixture.nativeElement.querySelector(
      '[data-test="impersonate-role"]',
    ) as HTMLSelectElement;
    expect(select).withContext('several roles: a choice is offered').not.toBeNull();
    expect(Array.from(select.options).map((o) => o.value)).toEqual([
      '',
      'ROLE_NURSE',
      'ROLE_HOSPITAL_ADMIN',
    ]);

    component.impersonateReason = 'Reproducing a reported issue';
    component.submitImpersonate();
    expect(start).withContext('no role chosen: refused before the server').not.toHaveBeenCalled();

    component.impersonateRole = 'ROLE_HOSPITAL_ADMIN';
    component.submitImpersonate();
    expect(start).toHaveBeenCalledWith(
      {
        targetUserId: 'multi',
        reason: 'Reproducing a reported issue',
        role: 'ROLE_HOSPITAL_ADMIN',
      },
      undefined,
    );
  });

  it('R115: the support-session dialog is a house modal whose actions stay on screen', () => {
    const impersonation = TestBed.inject(ImpersonationService) as unknown as Record<
      string,
      unknown
    >;
    impersonation['selectableRoles'] = jasmine
      .createSpy('selectableRoles')
      .and.returnValue(of(['ROLE_NURSE', 'ROLE_HOSPITAL_ADMIN']));
    component.openImpersonate({
      id: 'multi',
      username: 'multi.role',
      email: '',
      firstName: 'Synthetic',
      lastName: 'Staff',
      active: true,
      accessActive: true,
      deleted: false,
      roleName: 'ROLE_NURSE',
      roleCount: 2,
      profileType: 'STAFF',
      impersonationEligible: true,
    });
    fixture.detectChanges();

    const backdrop = fixture.nativeElement.querySelector(
      '[data-test="impersonate-modal"]',
    ) as HTMLElement;
    const dialog = backdrop.querySelector('dialog') as HTMLElement;
    // The same classes as the other dialogs of this page, not ones nothing styles.
    expect(backdrop.classList).toContain('modal-backdrop');
    expect(dialog.classList).toContain('modal');
    expect(dialog.getAttribute('aria-modal')).toBe('true');
    expect(dialog.hasAttribute('appdialogfocus')).withContext('focus is kept inside').toBeTrue();
    // An overlay over the page, and a dialog that fits the viewport with its buttons in view.
    expect(getComputedStyle(backdrop).position).toBe('fixed');
    const start = dialog.querySelector('.modal-actions .btn-danger') as HTMLElement;
    const box = dialog.getBoundingClientRect();
    const button = start.getBoundingClientRect();
    expect(box.bottom).toBeLessThanOrEqual(window.innerHeight);
    expect(box.right).toBeLessThanOrEqual(window.innerWidth);
    expect(button.bottom)
      .withContext('the start button is on screen')
      .toBeLessThanOrEqual(window.innerHeight);
    expect(button.top).toBeGreaterThanOrEqual(0);
  });

  it('support session of a single-role target: no choice, that role is sent', () => {
    const impersonation = TestBed.inject(ImpersonationService) as unknown as Record<
      string,
      unknown
    >;
    const start = jasmine.createSpy('start').and.returnValue(of({}));
    impersonation['selectableRoles'] = jasmine
      .createSpy('selectableRoles')
      .and.returnValue(of(['ROLE_NURSE']));
    impersonation['start'] = start;

    component.openImpersonate({
      id: 'single',
      username: 'single.role',
      email: '',
      firstName: 'Synthetic',
      lastName: 'Nurse',
      active: true,
      accessActive: true,
      deleted: false,
      roleName: 'ROLE_NURSE',
      roleCount: 1,
      profileType: 'STAFF',
      impersonationEligible: true,
    });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-test="impersonate-role"]')).toBeNull();
    expect(
      fixture.nativeElement.querySelector('[data-test="impersonate-single-role"]'),
    ).not.toBeNull();

    component.impersonateReason = 'Reproducing a reported issue';
    component.submitImpersonate();
    expect(start).toHaveBeenCalledWith(
      { targetUserId: 'single', reason: 'Reproducing a reported issue', role: 'ROLE_NURSE' },
      undefined,
    );
  });

  it('review of #1742: a start dropped by an identity change leaves "starting" and shows why', () => {
    const impersonation = TestBed.inject(ImpersonationService) as unknown as Record<
      string,
      unknown
    >;
    impersonation['selectableRoles'] = jasmine
      .createSpy('selectableRoles')
      .and.returnValue(of(['ROLE_NURSE']));
    impersonation['start'] = jasmine
      .createSpy('start')
      .and.returnValue(throwError(() => new ImpersonationIdentityChangedError()));
    const translate = TestBed.inject(TranslateService);
    spyOn(translate, 'instant').and.callFake((key: string | string[]) => `t:${key}`);

    component.openImpersonate({
      id: 'single',
      username: 'single.role',
      email: '',
      firstName: 'Synthetic',
      lastName: 'Nurse',
      active: true,
      accessActive: true,
      deleted: false,
      roleName: 'ROLE_NURSE',
      roleCount: 1,
      profileType: 'STAFF',
      impersonationEligible: true,
    });
    component.impersonateReason = 'Reproducing a reported issue';
    component.submitImpersonate();

    expect(component.impersonating()).toBeFalse();
    expect(component.impersonateError()).toBe('t:IMPERSONATION.IDENTITY_CHANGED');
  });

  it('review of #1742: a start ended quietly by a sign-out leaves "starting" with no error', () => {
    const impersonation = TestBed.inject(ImpersonationService) as unknown as Record<
      string,
      unknown
    >;
    impersonation['selectableRoles'] = jasmine
      .createSpy('selectableRoles')
      .and.returnValue(of(['ROLE_NURSE']));
    impersonation['start'] = jasmine.createSpy('start').and.returnValue(EMPTY);

    component.openImpersonate({
      id: 'single',
      username: 'single.role',
      email: '',
      firstName: 'Synthetic',
      lastName: 'Nurse',
      active: true,
      accessActive: true,
      deleted: false,
      roleName: 'ROLE_NURSE',
      roleCount: 1,
      profileType: 'STAFF',
      impersonationEligible: true,
    });
    component.impersonateReason = 'Reproducing a reported issue';
    component.submitImpersonate();

    expect(component.impersonating()).toBeFalse();
    expect(component.impersonateError()).toBeNull();
  });

  it('D4021: an enabled account with revoked scoped access appears in the inactive filter', () => {
    const retired = {
      id: 'retired',
      active: true,
      accessActive: false,
      deleted: false,
      reactivationAssignmentId: '00000000-0000-0000-0000-000000004021',
    } as never;
    const working = { id: 'working', active: true, accessActive: true, deleted: false } as never;
    component.users.set([retired, working]);
    component.applyFilter();
    expect(component.isDirectoryActive(retired)).toBeFalse();
    expect(component.isDirectoryActive(working)).toBeTrue();
    expect(component.reactivationHref(retired)).toContain('/admin-assignments?reactivate=');
    expect(component.reactivationHref(working)).toBeNull();
  });

  it('QA D6302: the Actif / Inactif chips are the server query, so the page, total and pager agree', () => {
    users.list.calls.reset();
    users.search.calls.reset();
    component.statusFilter = 'active';
    component.onStatusFilterChange();
    expect(users.list.calls.mostRecent().args[5]).toBe('ACTIVE');

    component.statusFilter = 'inactive';
    component.onStatusFilterChange();
    expect(users.list.calls.mostRecent().args[5]).toBe('INACTIVE');

    component.searchTerm = 'awa';
    component.loadUsers(0);
    expect(users.search.calls.mostRecent().args[2]).toEqual(
      jasmine.objectContaining({ name: 'awa', status: 'INACTIVE' }),
    );

    component.searchTerm = '';
    component.statusFilter = '';
    component.onStatusFilterChange();
    expect(users.list.calls.mostRecent().args[5]).toBeNull();

    // The loaded page is shown as the server sent it: no second, client-side status filter.
    const row = { id: 'r', active: true, accessActive: false, deleted: false } as never;
    component.statusFilter = 'active';
    component.users.set([row]);
    component.applyFilter();
    expect(component.filtered()).toEqual([row]);
  });

  it('offers scoped assignment recovery independently of global account edit rights', () => {
    const retired = {
      id: 'scoped-retired',
      active: true,
      accessActive: false,
      manageable: false,
      deleted: false,
      reactivationAssignmentId: 'local-assignment',
    } as never;
    component.users.set([retired]);
    component.applyFilter();
    fixture.detectChanges();
    expect(component.isManageable(retired)).toBeFalse();
    const link = fixture.nativeElement.querySelector('[data-testid="user-reactivate-access"]');
    expect(link?.getAttribute('href')).toBe('/admin-assignments?reactivate=local-assignment');
  });

  it('requires an explicit hospital and role choice for ambiguous retired assignments', () => {
    const retired = {
      id: 'ambiguous',
      active: true,
      accessActive: false,
      manageable: false,
      deleted: false,
      reactivationOptions: [
        { assignmentId: 'a', hospitalName: 'Hospital A', roleCode: 'ROLE_NURSE' },
        { assignmentId: 'b', hospitalName: 'Hospital B', roleCode: 'ROLE_MIDWIFE' },
      ],
    } as never;
    component.users.set([retired]);
    component.applyFilter();
    fixture.detectChanges();
    expect(component.reactivationHref(retired)).toBeNull();
    const trigger: HTMLButtonElement = fixture.nativeElement.querySelector(
      '[data-testid="user-recovery-options"]',
    );
    expect(trigger.getAttribute('aria-haspopup')).toBe('menu');
    trigger.click();
    fixture.detectChanges();
    // The choices open in an overlay above the table, not inside the row.
    const choice = document.querySelector('[data-testid="user-recovery-menu"]');
    expect(choice?.textContent).toContain('Hospital A');
    expect(choice?.textContent).toContain('Hospital B');
    expect(choice?.querySelectorAll('a[role="menuitem"]').length).toBe(2);
    expect(users.update).not.toHaveBeenCalled();
  });

  it('ends the delete confirmation with no doubled question mark (D192)', () => {
    component.confirmDelete({ id: 'u7', firstName: 'Awa', lastName: 'Traoré' } as never);
    fixture.detectChanges();
    const strong = fixture.debugElement.query(By.css('.warning-icon + p strong'));
    expect(strong).not.toBeNull();
    const paragraph = (strong.nativeElement as HTMLElement).parentElement as HTMLElement;
    expect(paragraph.textContent?.trim().endsWith('Traoré')).toBeTrue();
    expect(paragraph.textContent).not.toContain('?');
  });

  it('never opens the edit dialog on a deleted account (D126)', () => {
    component.openEdit({ id: 'u9', username: 'gone', deleted: true } as never);
    expect(component.editing()).toBeNull();
    expect(users.getById).not.toHaveBeenCalled();
  });

  it('D765: the edit dialog lists every role read-only and never sends roles', () => {
    users.getById.and.returnValue(
      of({
        id: 'u5',
        phoneNumber: '+22670202020',
        roles: [{ code: 'ROLE_NURSE' }, { code: 'ROLE_MIDWIFE' }],
      } as unknown as UserDetail),
    );
    users.update.and.returnValue(of({ id: 'u5' } as UserDetail));
    component.openEdit({
      id: 'u5',
      username: 'awa',
      email: 'awa@hopital.bf',
      firstName: 'Awa',
      lastName: 'Traoré',
      roleName: 'ROLE_NURSE',
      deleted: false,
    } as never);
    fixture.detectChanges();
    expect(component.editRoles()).toEqual(['ROLE_NURSE', 'ROLE_MIDWIFE']);
    const chips = fixture.debugElement.queryAll(By.css('[data-testid="edit-roles"] .role-chip'));
    expect(chips.length).toBe(2);
    expect(fixture.debugElement.query(By.css('.role-checkbox input'))).toBeNull();

    component.submitCreate();
    expect(users.update).toHaveBeenCalledTimes(1);
    expect(users.update.calls.mostRecent().args[1].roleNames).toBeUndefined();
  });

  it('QA D838: the edit dialog shows the registered hospital, job title and employment type, read-only', () => {
    users.getById.and.returnValue(
      of({
        id: 'u7',
        phoneNumber: '+22670303030',
        roles: [{ code: 'ROLE_NURSE' }],
        staffHospitalId: 'h-wp',
        staffHospitalName: 'Wend-Panga',
        jobTitle: 'NURSE',
        employmentType: 'FULL_TIME',
      } as unknown as UserDetail),
    );
    users.update.and.returnValue(of({ id: 'u7' } as UserDetail));
    component.openEdit({
      id: 'u7',
      username: 'boukary',
      email: 'b@hopital.bf',
      firstName: 'Boukary',
      lastName: 'Sawadogo',
      roleName: 'ROLE_NURSE',
      deleted: false,
    } as never);
    fixture.detectChanges();

    expect(component.createForm.jobTitle).toBe('NURSE');
    expect(component.createForm.employmentType).toBe('FULL_TIME');
    expect(component.createForm.hospitalId).toBe('h-wp');
    const hospital = fixture.debugElement.query(By.css('[data-testid="edit-staff-hospital"]'));
    expect(hospital.nativeElement.textContent).toContain('Wend-Panga');

    // Editing only the phone sends none of them: PUT /users does not change them.
    component.createForm.phoneNumber = '+22670404040';
    component.submitCreate();
    const sent = users.update.calls.mostRecent().args[1];
    expect(sent.phoneNumber).toBe('+22670404040');
    expect(sent.jobTitle).toBeUndefined();
    expect(sent.employmentType).toBeUndefined();
    expect(sent.hospitalId).toBeUndefined();
  });

  it('does not show staff-only fields when editing a patient profile', () => {
    users.getById.and.returnValue(of({ id: 'p1', roles: ['ROLE_PATIENT'] } as UserDetail));
    component.openEdit({
      id: 'p1',
      firstName: 'A',
      lastName: 'B',
      profileType: 'PATIENT',
    } as never);
    fixture.detectChanges();
    expect(fixture.debugElement.query(By.css('[data-testid="edit-staff-hospital"]'))).toBeNull();
    expect(fixture.debugElement.query(By.css('#jobTitle'))).toBeNull();
    expect(fixture.debugElement.query(By.css('#employmentType'))).toBeNull();
  });

  it('D765 path re-verified: create still offers role checkboxes and sends the roles', () => {
    openCreateWith(['ROLE_DOCTOR']);
    component.createForm.email = 'awa@hopital.bf';
    component.submitCreate();
    expect(users.adminRegister.calls.mostRecent().args[0].roleNames).toEqual(['ROLE_DOCTOR']);
  });

  it('asks for neither username nor password on create', () => {
    openCreateWith(['ROLE_DOCTOR']);
    expect(fixture.debugElement.query(By.css('#username'))).toBeNull();
    expect(fixture.debugElement.query(By.css('#password'))).toBeNull();
  });

  it('shows the licence field without an asterisk or required attribute', () => {
    openCreateWith(['ROLE_DOCTOR']);
    const label = fixture.debugElement.query(By.css('label[for="licenseNumber"]'));
    const input = fixture.debugElement.query(By.css('#licenseNumber'));
    expect(label.nativeElement.textContent).not.toContain('*');
    expect(input.nativeElement.required).toBeFalse();
  });

  it('registers a doctor without licence, username or password', () => {
    openCreateWith(['ROLE_DOCTOR']);
    component.createForm.email = 'awa@hopital.bf';
    component.createForm.username = 'leftover';
    component.createForm.password = 'leftover';
    component.submitCreate();
    expect(users.adminRegister).toHaveBeenCalled();
    const payload = users.adminRegister.calls.mostRecent().args[0];
    expect(payload.username).toBeUndefined();
    expect(payload.password).toBeUndefined();
    expect(payload.licenseNumber).toBeUndefined();
  });

  it('lets a patient register without e-mail but not a staff member', () => {
    openCreateWith(['ROLE_PATIENT']);
    expect(component.emailRequired).toBeFalse();
    component.submitCreate();
    expect(users.adminRegister).toHaveBeenCalledTimes(1);
    expect(users.adminRegister.calls.mostRecent().args[0].email).toBeUndefined();

    openCreateWith(['ROLE_NURSE']);
    expect(component.emailRequired).toBeTrue();
    component.submitCreate();
    expect(users.adminRegister).toHaveBeenCalledTimes(1);
    expect(toast.error).toHaveBeenCalled();
  });

  it('refuses a phone that cannot be a number', () => {
    openCreateWith(['ROLE_PATIENT']);
    component.createForm.phoneNumber = '70-ab';
    component.submitCreate();
    expect(users.adminRegister).not.toHaveBeenCalled();
    expect(component.fieldErrors()['phoneNumber']).toBeTruthy();
  });

  it('QA D522: a multi-role registration says the activation went out by e-mail', () => {
    users.adminRegister.and.returnValue(
      of({
        id: 'u1',
        activationDelivery: [
          { channel: 'SMS', purpose: 'ACTIVATION', outcome: 'FAILED' },
          { channel: 'EMAIL', purpose: 'ACTIVATION', outcome: 'QUEUED' },
        ],
      } as unknown as UserDetail),
    );
    openCreateWith(['ROLE_DOCTOR', 'ROLE_NURSE']);
    component.createForm.email = 'awa@hopital.bf';
    component.submitCreate();
    expect(toast.warning).toHaveBeenCalledWith('DELIVERY.SMS_FAILED');
    expect(toast.info).toHaveBeenCalledWith('DELIVERY.ACTIVATION_EMAIL_QUEUED');
  });

  it('shows undeliverable generated credentials once, then forgets them', () => {
    users.adminRegister.and.returnValue(
      of({
        id: 'u1',
        temporaryUsername: 'awa.traore1234',
        temporaryPassword: 'X9!a',
      } as UserDetail),
    );
    openCreateWith(['ROLE_PATIENT']);
    component.submitCreate();
    fixture.detectChanges();
    const shown = fixture.debugElement.query(By.css('[data-test="issued-password"]'));
    expect(shown.nativeElement.textContent).toContain('X9!a');

    component.dismissCredentials();
    fixture.detectChanges();
    expect(fixture.debugElement.query(By.css('[data-test="issued-credentials"]'))).toBeNull();
  });
});

describe('UserListComponent create modal as a hospital admin (QA D189, D195)', () => {
  let fixture: ComponentFixture<UserListComponent>;
  let component: UserListComponent;
  const page = { content: [], number: 0, totalPages: 0, totalElements: 0 };
  const roles = [
    { id: 'r1', code: 'ROLE_SUPER_ADMIN', name: 'ROLE_SUPER_ADMIN' },
    { id: 'r2', code: 'ROLE_HOSPITAL_ADMIN', name: 'HOSPITAL_ADMIN' },
    { id: 'r3', code: 'ROLE_PATIENT', name: 'PATIENT' },
    { id: 'r4', code: 'ROLE_NURSE', name: 'NURSE' },
    { id: 'r5', code: 'ROLE_RECEPTIONIST', name: 'RECEPTIONIST' },
    { id: 'r6', code: 'ROLE_ADMIN', name: 'ADMIN' },
  ];

  beforeEach(() => {
    const users = jasmine.createSpyObj<UserService>('UserService', ['list', 'search']);
    users.list.and.returnValue(of(page) as never);
    users.search.and.returnValue(of(page) as never);
    TestBed.configureTestingModule({
      imports: [UserListComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        provideRouter([]),
        { provide: UserService, useValue: users },
        { provide: RoleService, useValue: { list: () => of(roles) } },
        {
          provide: HospitalService,
          useValue: {
            list: () => of({ content: [] }),
            getMyHospitalAsResponse: () => of({ id: 'h1', name: 'A' }),
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'warning',
          ]),
        },
        {
          provide: RoleContextService,
          useValue: { isSuperAdmin: () => false, hasAnyActiveRole: () => true },
        },
        { provide: ImpersonationService, useValue: { active: () => null } },
      ],
    });
    fixture = TestBed.createComponent(UserListComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('offers local staff including administrators in the hospital role filter', () => {
    component.showFilters.set(true);
    fixture.detectChanges();
    const select = fixture.nativeElement.querySelector('#userRoleFilter') as HTMLSelectElement;
    expect(Array.from(select.options, (option) => option.value)).toEqual([
      '',
      'HOSPITAL_ADMIN',
      'NURSE',
      'RECEPTIONIST',
      'ADMIN',
    ]);
  });

  it('offers staff roles only: no super-admin, admin or patient', () => {
    expect(component.grantableRoles().map((r) => r.code)).toEqual([
      'ROLE_NURSE',
      'ROLE_RECEPTIONIST',
    ]);
  });

  it('QA D626: never offers the patient role, however the row names it, even to a super-admin', () => {
    const row = (code: string, name: string, authority = '') =>
      ({ id: code + name, code, name, authority }) as unknown as RoleResponse;
    component.availableRoles.set([
      row('', 'ROLE_PATIENT'),
      row('PATIENT', 'Patient'),
      row('', 'Patient(e)', 'ROLE_PATIENT'),
      row('ROLE_NURSE', 'ROLE_NURSE'),
    ]);
    expect(component.grantableRoles().map((r) => r.code)).toEqual(['ROLE_NURSE']);
    (
      TestBed.inject(RoleContextService) as unknown as { isSuperAdmin: () => boolean }
    ).isSuperAdmin = () => true;
    component.availableRoles.set([...component.availableRoles()]);
    expect(component.grantableRoles().map((r) => r.code)).toEqual(['ROLE_NURSE']);
  });

  it('asks a medical specialization for a doctor, not for a nurse', () => {
    component.openCreate();
    component.onRoleToggle('ROLE_NURSE', true);
    fixture.detectChanges();
    expect(component.specializationApplicable).toBeFalse();
    expect(fixture.debugElement.query(By.css('#specialization'))).toBeNull();

    component.onRoleToggle('ROLE_DOCTOR', true);
    fixture.detectChanges();
    expect(component.specializationApplicable).toBeTrue();
    expect(fixture.debugElement.query(By.css('#specialization'))).not.toBeNull();
  });
});

describe('UserListComponent onboarding as a hospital admin (D201)', () => {
  it('sends the admin hospital after the modal resets the form', () => {
    const users = jasmine.createSpyObj<UserService>('UserService', [
      'list',
      'search',
      'adminRegister',
      'update',
      'getById',
    ]);
    const page = { content: [], number: 0, totalPages: 0, totalElements: 0 };
    users.list.and.returnValue(of(page) as never);
    users.search.and.returnValue(of(page) as never);
    users.adminRegister.and.returnValue(of({ id: 'u1' } as UserDetail));
    TestBed.configureTestingModule({
      imports: [UserListComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        provideRouter([]),
        { provide: UserService, useValue: users },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: HospitalService,
          useValue: {
            list: () => of([]),
            getMyHospitalAsResponse: () => of({ id: 'h-a', name: 'QA Hôpital A' }),
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'warning']),
        },
        {
          provide: RoleContextService,
          useValue: { isSuperAdmin: () => false, hasAnyActiveRole: () => true },
        },
        { provide: ImpersonationService, useValue: { active: () => null } },
      ],
    });
    const fixture = TestBed.createComponent(UserListComponent);
    const component = fixture.componentInstance;
    fixture.detectChanges();

    component.openCreate();
    component.selectedRoles = ['ROLE_NURSE'];
    component.createForm.firstName = 'Awa';
    component.createForm.lastName = 'Traoré';
    component.createForm.email = 'awa@hopital.bf';
    component.createForm.phoneNumber = '70202020';
    component.submitCreate();

    expect(users.adminRegister).toHaveBeenCalled();
    expect(users.adminRegister.calls.mostRecent().args[0].hospitalId).toBe('h-a');
  });
});

/** QA D528/D663 replay: HOSPITAL_ADMIN_A opens /users in FR, then ES; the Profil column read STAFF / PATIENT. */
describe('UserListComponent — the Profil column is labelled (QA D528/D663)', () => {
  function cellsIn(lang: 'fr' | 'es'): string[] {
    const page = {
      content: [
        { id: 'u1', firstName: 'Awa', lastName: 'Traoré', profileType: 'STAFF', roles: [] },
        { id: 'u2', firstName: 'Ali', lastName: 'Sow', profileType: 'PATIENT', roles: [] },
      ],
      number: 0,
      totalPages: 1,
      totalElements: 2,
    };
    const users = jasmine.createSpyObj<UserService>('UserService', ['list', 'search']);
    users.list.and.returnValue(of(page) as never);
    users.search.and.returnValue(of(page) as never);
    TestBed.configureTestingModule({
      imports: [UserListComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        provideRouter([]),
        { provide: UserService, useValue: users },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: HospitalService,
          useValue: { list: () => of({ content: [] }), getMyHospitalAsResponse: () => of(null) },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'warning', 'info']),
        },
        {
          provide: RoleContextService,
          useValue: { isSuperAdmin: () => false, hasAnyActiveRole: () => true },
        },
        { provide: ImpersonationService, useValue: { active: () => null } },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.setTranslation('es', es);
    translate.use(lang);
    const fixture = TestBed.createComponent(UserListComponent);
    fixture.detectChanges();
    return Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('tbody td')).map(
      (td) => td.textContent?.trim() ?? '',
    );
  }

  it('shows Personnel and Patient(e) in French, never STAFF or PATIENT', () => {
    const cells = cellsIn('fr');
    expect(cells).toContain('Personnel');
    expect(cells).toContain('Patient(e)');
    expect(cells).not.toContain('STAFF');
    expect(cells).not.toContain('PATIENT');
  });

  it('shows Personal and Paciente in Spanish', () => {
    const cells = cellsIn('es');
    expect(cells).toContain('Personal');
    expect(cells).toContain('Paciente');
    expect(cells).not.toContain('STAFF');
  });
});

/** QA D818: a new user's role is never granted at an archived hospital. */
describe('UserListComponent — no archived hospital in the create picker (QA D818)', () => {
  it('lists only open hospitals for a super-admin', () => {
    const users = jasmine.createSpyObj<UserService>('UserService', ['list', 'search']);
    users.list.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 }) as never,
    );
    TestBed.configureTestingModule({
      imports: [UserListComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        provideRouter([]),
        { provide: UserService, useValue: users },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: HospitalService,
          useValue: {
            list: () =>
              of([
                { id: 'h1', name: 'CMA Pissy', lifecycleState: 'ACTIVE' },
                { id: 'h2', name: 'Ancien CMA', lifecycleState: 'ARCHIVED' },
                { id: 'h3', name: 'CMA à purger', lifecycleState: 'PENDING_PURGE' },
              ]),
            getMyHospitalAsResponse: () => of(null),
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'warning',
          ]),
        },
        {
          provide: RoleContextService,
          useValue: { isSuperAdmin: () => true, hasAnyActiveRole: () => true },
        },
        { provide: ImpersonationService, useValue: { active: () => null } },
      ],
    });
    const component = TestBed.createComponent(UserListComponent).componentInstance;
    component.loadHospitals();
    expect(component.availableHospitals().map((h) => h.id)).toEqual(['h1']);
  });
});

describe('UserListComponent — the onboarding checklist link opens one hospital (QA D3058)', () => {
  it('lists that hospital only, starts « Inscrire » there, and lifts the filter on request', () => {
    const scope = '00000000-0000-0000-0000-0000000000b2';
    const users = jasmine.createSpyObj<UserService>('UserService', ['list', 'search']);
    users.list.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 }) as never,
    );
    TestBed.configureTestingModule({
      imports: [UserListComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({ hospitalId: scope }) } },
        },
        { provide: UserService, useValue: users },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: HospitalService,
          useValue: {
            list: () =>
              of([
                { id: 'h1', name: 'CMA Pissy', lifecycleState: 'ACTIVE' },
                { id: scope, name: 'Clinique B', lifecycleState: 'ACTIVE' },
              ]),
            getMyHospitalAsResponse: () => of(null),
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'warning',
          ]),
        },
        {
          provide: RoleContextService,
          useValue: { isSuperAdmin: () => true, hasAnyActiveRole: () => true },
        },
        { provide: ImpersonationService, useValue: { active: () => null } },
      ],
    });
    const fixture = TestBed.createComponent(UserListComponent);
    const component = fixture.componentInstance;
    fixture.detectChanges();
    expect(users.list.calls.mostRecent().args[4]).toBe(scope);
    component.loadHospitals();
    component.openCreate();
    expect(component.createForm.hospitalId).toBe(scope);
    component.clearHospitalScope();
    expect(users.list.calls.mostRecent().args[4]).toBeNull();
  });
});

/**
 * QA D914: a hospital admin saved an account also managed at another hospital
 * and read "user not found". The list now offers no edit or delete on it.
 */
describe('UserListComponent — no edit or delete on an account the caller may not manage (QA D914)', () => {
  function render(superAdmin = false): {
    root: HTMLElement;
    users: jasmine.SpyObj<UserService>;
    fixture: ComponentFixture<UserListComponent>;
    component: UserListComponent;
  } {
    const page = { content: [], number: 0, totalPages: 1, totalElements: 0 };
    const users = jasmine.createSpyObj<UserService>('UserService', ['list', 'search']);
    users.list.and.returnValue(of(page) as never);
    users.search.and.returnValue(of(page) as never);
    TestBed.configureTestingModule({
      imports: [UserListComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        provideRouter([]),
        { provide: UserService, useValue: users },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: HospitalService,
          useValue: { list: () => of({ content: [] }), getMyHospitalAsResponse: () => of(null) },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'warning', 'info']),
        },
        {
          provide: RoleContextService,
          useValue: { isSuperAdmin: () => superAdmin, hasAnyActiveRole: () => true },
        },
        { provide: ImpersonationService, useValue: { active: () => null } },
      ],
    });
    const fixture = TestBed.createComponent(UserListComponent);
    fixture.detectChanges();
    return {
      root: fixture.nativeElement as HTMLElement,
      users,
      fixture,
      component: fixture.componentInstance,
    };
  }

  it('QA D919: a hospital admin is not offered the "Deleted" filter, nor asks for deleted rows', () => {
    const { root, users } = render(false);
    expect(root.querySelector('.deleted-pill')).toBeNull();
    expect(users.list.calls.mostRecent().args[2]).toBeFalse();
    TestBed.resetTestingModule();
    expect(render(true).root.querySelector('.deleted-pill')).not.toBeNull();
  });

  for (const superAdmin of [false, true]) {
    it(`QA D919: delete copy promises restore only to a super-admin (${superAdmin})`, () => {
      const { root, fixture, component } = render(superAdmin);
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('en', {
        USERS: {
          DELETE_WARNING: 'The account can be restored from the deleted list.',
          DELETE_WARNING_NO_RESTORE: 'The account will be deactivated.',
        },
      });
      translate.use('en');
      component.confirmDelete({
        id: 'local',
        username: 'test-account',
        email: 'test@example.test',
        firstName: 'Test',
        lastName: 'Account',
        active: true,
        deleted: false,
        roleName: 'ROLE_NURSE',
        profileType: 'STAFF',
        roleCount: 1,
        manageable: true,
      });
      fixture.detectChanges();
      expect(root.querySelector('.delete-detail')?.textContent?.trim()).toBe(
        superAdmin
          ? 'The account can be restored from the deleted list.'
          : 'The account will be deactivated.',
      );
    });
  }

  function rowButtons(): { edit: number; del: number } {
    const page = {
      content: [
        { id: 'shared', firstName: 'Qa', lastName: 'Sentinelle', active: true, manageable: false },
        { id: 'local', firstName: 'Qa', lastName: 'Veilleur', active: true, manageable: true },
      ],
      number: 0,
      totalPages: 1,
      totalElements: 2,
    };
    const users = jasmine.createSpyObj<UserService>('UserService', ['list', 'search']);
    users.list.and.returnValue(of(page) as never);
    users.search.and.returnValue(of(page) as never);
    TestBed.configureTestingModule({
      imports: [UserListComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuthService, useValue: { getUserProfile: () => null, getUserId: () => null } },
        provideRouter([]),
        { provide: UserService, useValue: users },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: HospitalService,
          useValue: { list: () => of({ content: [] }), getMyHospitalAsResponse: () => of(null) },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'warning', 'info']),
        },
        {
          provide: RoleContextService,
          useValue: { isSuperAdmin: () => false, hasAnyActiveRole: () => true },
        },
        { provide: ImpersonationService, useValue: { active: () => null } },
      ],
    });
    const fixture = TestBed.createComponent(UserListComponent);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    return {
      edit: root.querySelectorAll('button.action-link.edit').length,
      del: root.querySelectorAll('button.action-link.delete').length,
    };
  }

  it('shows edit and delete on the manageable row only', () => {
    expect(rowButtons()).toEqual({ edit: 1, del: 1 });
  });
});

/** QA r64 (lost phone): an administrator resets a colleague's two-step verification, with a reason. */
describe('UserListComponent — two-step verification reset', () => {
  let fixture: ComponentFixture<UserListComponent>;
  let users: jasmine.SpyObj<UserService>;
  let toast: jasmine.SpyObj<ToastService>;
  const colleague = {
    id: 'u9',
    firstName: 'Awa',
    lastName: 'Traoré',
    username: 'awa',
    email: 'awa@example.test',
    active: true,
    deleted: false,
    roleName: 'ROLE_NURSE',
    profileType: 'STAFF',
    roleCount: 1,
  };

  beforeEach(() => {
    const page = { content: [colleague], number: 0, totalPages: 1, totalElements: 1 };
    users = jasmine.createSpyObj<UserService>('UserService', ['list', 'search', 'resetMfa']);
    users.list.and.returnValue(of(page) as never);
    users.search.and.returnValue(of(page) as never);
    users.resetMfa.and.returnValue(of({ message: 'server says done' }));
    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'warning',
      'info',
    ]);
    TestBed.configureTestingModule({
      imports: [UserListComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: AuthService,
          useValue: { getUserProfile: () => ({ id: 'me' }), getUserId: () => 'me' },
        },
        provideRouter([]),
        { provide: UserService, useValue: users },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: HospitalService,
          useValue: { list: () => of({ content: [] }), getMyHospitalAsResponse: () => of(null) },
        },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: { isSuperAdmin: () => false, hasAnyActiveRole: () => true },
        },
        { provide: ImpersonationService, useValue: { active: () => null } },
      ],
    });
    fixture = TestBed.createComponent(UserListComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
  });

  afterEach(() => fixture.nativeElement.remove());

  const el = (selector: string): HTMLElement | null =>
    (fixture.nativeElement as HTMLElement).querySelector(selector);

  /** The row menu renders in an overlay on the document, outside the component's element. */
  const menuItem = (): HTMLButtonElement | null =>
    document.querySelector('[data-testid="mfa-reset-u9"]');

  function openMenu(): HTMLElement {
    const trigger = el('[data-testid="user-actions-u9"]')!;
    trigger.click();
    fixture.detectChanges();
    return trigger;
  }

  function open(): void {
    openMenu();
    menuItem()!.click();
    fixture.detectChanges();
  }

  it('offers the reset on a colleague, never on the signed-in account', () => {
    expect(el('[data-testid="user-actions-u9"]')).not.toBeNull();
    expect(el('[data-testid="user-actions-me"]')).toBeNull();
    expect(el('details')).toBeNull();
    expect(menuItem()).toBeNull();
    const trigger = openMenu();
    expect(trigger.getAttribute('aria-haspopup')).toBe('menu');
    expect(trigger.getAttribute('aria-expanded')).toBe('true');
    const reset = menuItem()!;
    expect(reset.getAttribute('role')).toBe('menuitem');
    expect(reset.closest('[role="menu"]')).not.toBeNull();
    expect(reset.querySelectorAll('span').length).toBeGreaterThan(1);
  });

  it('closes the menu once the reset is chosen', () => {
    open();
    expect(el('[data-testid="mfa-reset-dialog"]')).not.toBeNull();
    expect(menuItem()).toBeNull();
    expect(el('[data-testid="user-actions-u9"]')!.getAttribute('aria-expanded')).toBe('false');
  });

  it('an empty reason is refused on its field, and nothing is sent', () => {
    open();
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="mfa-reset-confirm"]',
    });
    expect(marked).toContain('mfa-reset-reason');
    expect(users.resetMfa).not.toHaveBeenCalled();
  });

  it('sends the reason and the administrator code, then closes with the server word', () => {
    open();
    fixture.componentInstance.mfaResetReason.set('  Téléphone perdu  ');
    fixture.componentInstance.mfaResetCode.set(' 123456 ');
    fixture.componentInstance.executeMfaReset();
    fixture.detectChanges();

    expect(users.resetMfa).toHaveBeenCalledOnceWith('u9', 'Téléphone perdu', '123456');
    expect(toast.success).toHaveBeenCalledWith('server says done');
    expect(el('[data-testid="mfa-reset-dialog"]')).toBeNull();
  });

  it('a refused reset stays open with the server reason', () => {
    users.resetMfa.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 403,
            error: { code: 'mfa.stepup.invalid', message: 'Ce code n’a pas été accepté.' },
          }),
      ),
    );
    open();
    fixture.componentInstance.mfaResetReason.set('Téléphone perdu');
    fixture.componentInstance.executeMfaReset();
    fixture.detectChanges();

    expect(fixture.componentInstance.mfaResetError()).toBe('Ce code n’a pas été accepté.');
    expect(el('[data-testid="mfa-reset-dialog"]')).not.toBeNull();
  });
});
