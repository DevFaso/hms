import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';

import { StaffInvitePanelComponent } from './staff-invite-panel';
import { StaffInvitationService } from '../services/staff-invitation.service';
import { DepartmentLookupService } from '../services/department-lookup.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { expectEmptySubmitRefusal, expectFieldsMarked } from '../testing/form-refusal-behaviour';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('StaffInvitePanelComponent (V755)', () => {
  let service: jasmine.SpyObj<StaffInvitationService>;
  let departments: jasmine.SpyObj<DepartmentLookupService>;
  let toast: jasmine.SpyObj<ToastService>;
  let roleContext: RoleContextService;

  function setup(roles: string[], hospitalId: string | null) {
    TestBed.configureTestingModule({
      imports: [StaffInvitePanelComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: StaffInvitationService, useValue: service },
        { provide: DepartmentLookupService, useValue: departments },
        { provide: ToastService, useValue: toast },
      ],
    });
    roleContext = TestBed.inject(RoleContextService);
    spyOn(roleContext, 'hasAnyActiveRole').and.callFake((wanted: string[]) =>
      wanted.some((r) => roles.includes(r)),
    );
    (roleContext as any)._activeHospitalId.set(hospitalId);
    const fixture = TestBed.createComponent(StaffInvitePanelComponent);
    fixture.componentRef.setInput('roles', [
      { id: 'r-doc', name: 'ROLE_DOCTOR', code: 'ROLE_DOCTOR' },
    ]);
    fixture.detectChanges();
    return fixture;
  }

  beforeEach(() => {
    service = jasmine.createSpyObj<StaffInvitationService>('StaffInvitationService', [
      'invite',
      'listSent',
      'withdraw',
    ]);
    departments = jasmine.createSpyObj<DepartmentLookupService>('DepartmentLookupService', [
      'getActiveDepartments',
    ]);
    departments.getActiveDepartments.and.returnValue(of([{ id: 'd-1', name: 'Maternité' }]));
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
  });

  afterEach(() => TestBed.resetTestingModule());

  it('is offered to a hospital admin acting at a hospital only', () => {
    expect(
      setup(['ROLE_NURSE'], 'h-c').nativeElement.querySelector(
        '[data-testid="staff-invite-panel"]',
      ),
    ).toBeNull();
    TestBed.resetTestingModule();
    expect(
      setup(['ROLE_HOSPITAL_ADMIN'], null).nativeElement.querySelector(
        '[data-testid="staff-invite-panel"]',
      ),
    ).toBeNull();
    TestBed.resetTestingModule();
    expect(
      setup(['ROLE_HOSPITAL_ADMIN'], 'h-c').nativeElement.querySelector(
        '[data-testid="staff-invite-panel"]',
      ),
    ).not.toBeNull();
  });

  it('sends the exact identifier with the role and department, and shows the answer as sent', () => {
    service.invite.and.returnValue(of({ message: 'Si un compte correspond, une invitation…' }));
    const fixture = setup(['ROLE_HOSPITAL_ADMIN'], 'h-c');
    const panel = fixture.componentInstance;
    panel.openDialog();
    expect(departments.getActiveDepartments).toHaveBeenCalledWith('h-c');
    panel.identifier.set('  awa@example.org ');
    panel.roleId.set('r-doc');
    panel.departmentId.set('d-1');
    panel.submit();
    expect(service.invite).toHaveBeenCalledWith({
      identifier: 'awa@example.org',
      roleId: 'r-doc',
      departmentId: 'd-1',
    });
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="staff-invite-answer"]').textContent,
    ).toContain('Si un compte correspond');
  });

  it('cannot send without an identifier and a role', () => {
    const fixture = setup(['ROLE_HOSPITAL_ADMIN'], 'h-c');
    const panel = fixture.componentInstance;
    panel.openDialog();
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    expect(
      expectEmptySubmitRefusal(fixture, { button: '[data-testid="staff-invite-submit"]' }),
    ).toEqual(['staff-invite-identifier', 'staff-invite-role']);
    (fixture.nativeElement as HTMLElement).remove();
    panel.identifier.set('awa');
    panel.submit();
    panel.roleId.set('r-doc');
    panel.identifier.set('   ');
    panel.submit();
    expect(service.invite).not.toHaveBeenCalled();
  });

  it('takes back a waiting invitation once confirmed, and only a waiting one', async () => {
    service.listSent.and.returnValue(
      of({
        content: [
          { id: 'i-1', roleName: 'ROLE_DOCTOR', status: 'PENDING' },
          { id: 'i-2', roleName: 'ROLE_DOCTOR', status: 'ACCEPTED' },
          { id: 'i-3', roleName: 'ROLE_DOCTOR', status: 'WITHDRAWN' },
        ],
        totalElements: 3,
        totalPages: 1,
        number: 0,
        size: 50,
      }),
    );
    service.withdraw.and.returnValue(of({ id: 'i-1', status: 'WITHDRAWN' }));
    const fixture = setup(['ROLE_HOSPITAL_ADMIN'], 'h-c');
    const panel = fixture.componentInstance;
    panel.toggleSent();
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelectorAll('[data-testid="staff-invite-withdraw"]').length,
    ).toBe(1);
    const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
    await panel.withdraw(panel.sent()[0]);
    expect(service.withdraw).not.toHaveBeenCalled();
    ask.and.resolveTo(true);
    await panel.withdraw(panel.sent()[0]);
    expect(service.withdraw).toHaveBeenCalledOnceWith('i-1');
    expect(toast.success).toHaveBeenCalled();
    expect(service.listSent).toHaveBeenCalledTimes(2);
  });

  it('a department the server refuses is marked at its field', () => {
    const message = 'Ce service n’existe pas dans cet établissement.';
    service.invite.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { message, fieldErrors: { departmentId: message } },
          }),
      ),
    );
    const fixture = setup(['ROLE_HOSPITAL_ADMIN'], 'h-c');
    document.body.appendChild(fixture.nativeElement);
    const panel = fixture.componentInstance;
    panel.openDialog();
    panel.identifier.set('awa');
    panel.roleId.set('r-doc');
    fixture.detectChanges();
    panel.submit();
    fixture.detectChanges();
    expectFieldsMarked(fixture, { 'staff-invite-department': message });
    (fixture.nativeElement as HTMLElement).remove();
  });

  it('a refusal (limit reached) is said in a toast', () => {
    service.invite.and.returnValue(
      throwError(() => ({ status: 400, error: { message: 'Limite atteinte' } })),
    );
    const fixture = setup(['ROLE_HOSPITAL_ADMIN'], 'h-c');
    const panel = fixture.componentInstance;
    panel.openDialog();
    panel.identifier.set('awa');
    panel.roleId.set('r-doc');
    panel.submit();
    expect(toast.error).toHaveBeenCalled();
    expect(panel.answer()).toBeNull();
  });

  it('lists the invitations sent with their state, naming only accepted people', () => {
    service.listSent.and.returnValue(
      of({
        content: [
          { id: 'i-1', roleName: 'ROLE_DOCTOR', status: 'PENDING' },
          { id: 'i-2', roleName: 'ROLE_DOCTOR', status: 'ACCEPTED', acceptedByName: 'Awa Traoré' },
        ],
        totalElements: 2,
        totalPages: 1,
        number: 0,
        size: 50,
      }),
    );
    const fixture = setup(['ROLE_HOSPITAL_ADMIN'], 'h-c');
    fixture.componentInstance.toggleSent();
    fixture.detectChanges();
    const table = fixture.nativeElement.querySelector('[data-testid="staff-invite-sent"]');
    expect(table.querySelectorAll('tbody tr').length).toBe(2);
    expect(table.textContent).toContain('Awa Traoré');
    expect(fixture.componentInstance.statusKey('EXPIRED')).toBe('STAFF_INVITE.STATUS.EXPIRED');
    expect(fixture.componentInstance.statusKey('DECLINED')).toBe('STAFF_INVITE.STATUS.PENDING');
  });

  it('reads every page of the sent list, not only the first', () => {
    service.listSent.and.callFake((page: number) =>
      of({
        content: [{ id: `i-${page}`, roleName: 'ROLE_NURSE', status: 'PENDING' }],
        totalElements: 2,
        totalPages: 2,
        number: page,
        size: 1,
      }),
    );
    const fixture = setup(['ROLE_HOSPITAL_ADMIN'], 'h-c');
    fixture.componentInstance.toggleSent();
    expect(service.listSent).toHaveBeenCalledTimes(2);
    expect(fixture.componentInstance.sent().map((row) => row.id)).toEqual(['i-0', 'i-1']);
  });
});
