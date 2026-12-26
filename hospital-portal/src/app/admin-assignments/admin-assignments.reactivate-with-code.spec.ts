import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { of } from 'rxjs';

import { AdminAssignmentsComponent } from './admin-assignments';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { AssignmentAdminService, AssignmentResponse } from '../services/assignment-admin.service';
import { HospitalService } from '../services/hospital.service';
import { RoleService } from '../services/role.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * R112-06: a member who was deactivated (verified once, now inactive) is brought back by a hospital admin with a new
 * activation code, after which the person verifies again. The screens say « Réactiver », not « Code d'activation »
 * as for an account never activated, and the « Réactiver les accès » link opens that confirmation, never the
 * assignment's details (R113 N3). A super-admin keeps the direct reactivation. Every name is fictional.
 */
describe('AdminAssignmentsComponent — Réactiver with a new code (R112-06)', () => {
  const ID = '11111111-2222-3333-4444-555555555555';

  const deactivated = (actions: string[]): AssignmentResponse =>
    ({
      id: ID,
      assignmentCode: 'ASG-FICTIF',
      userName: 'Essai FICTIF',
      hospitalName: 'Clinique FICTIF',
      roleCode: 'ROLE_DOCTOR',
      active: false,
      confirmationVerified: true,
      availableActions: actions,
    }) as AssignmentResponse;

  function render(row: AssignmentResponse, reactivate: string | null = null) {
    const service = jasmine.createSpyObj<AssignmentAdminService>('AssignmentAdminService', [
      'list',
      'getById',
    ]);
    service.list.and.returnValue(
      of({ content: [row], totalElements: 1, totalPages: 1, size: 20, number: 0 }) as never,
    );
    service.getById.and.returnValue(of(row));
    TestBed.configureTestingModule({
      imports: [AdminAssignmentsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: AuthService,
          useValue: { getUserProfile: () => ({ id: 'me' }), getUserId: () => 'me' },
        },
        { provide: AssignmentAdminService, useValue: service },
        {
          provide: HospitalService,
          useValue: {
            list: () => of([]),
            getMyHospitalAsResponse: () => of({ id: 'h-1', name: 'Clinique FICTIF' }),
          },
        },
        { provide: RoleService, useValue: { list: () => of([]) } },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => false,
            hasAnyActiveRole: () => true,
            activeHospitalId: 'h-1',
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'warning', 'info']),
        },
        { provide: ConfirmService, useValue: { ask: () => Promise.resolve(true) } },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { queryParamMap: convertToParamMap(reactivate ? { reactivate } : {}) },
          },
        },
      ],
    });
    const fixture = TestBed.createComponent(AdminAssignmentsComponent);
    fixture.detectChanges();
    const q = (sel: string) =>
      (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(sel);
    return { fixture, component: fixture.componentInstance, q };
  }

  afterEach(() => TestBed.resetTestingModule());

  it('the « Réactiver les accès » link opens the new-code confirmation, not the details', () => {
    const { fixture, component, q } = render(deactivated(['EDIT', 'REGENERATE_CODE']), ID);
    fixture.detectChanges();

    expect(component.modal()).toBe('regen');
    expect(q('[data-testid="assignment-regen-warning"]')?.textContent).toContain(
      'ASSIGN_ADMIN.REACTIVATE_WITH_CODE_WARNING',
    );
  });

  it('review of #1749: with « Renvoyer la notification » unticked, the warning says to hand the code over', () => {
    const { fixture, component, q } = render(deactivated(['EDIT', 'REGENERATE_CODE']), ID);
    fixture.detectChanges();
    const warning = () => q('[data-testid="assignment-regen-warning"]')?.textContent ?? '';
    expect(warning()).toContain('ASSIGN_ADMIN.REACTIVATE_WITH_CODE_WARNING');

    component.regenResend.set(false);
    fixture.detectChanges();

    expect(warning()).toContain('ASSIGN_ADMIN.REACTIVATE_WITH_CODE_HANDOVER_WARNING');
  });

  it('a super-admin still gets the direct reactivation from the same link', () => {
    const { component } = render(deactivated(['EDIT', 'REGENERATE_CODE', 'REACTIVATE']), ID);

    expect(component.modal()).toBe('reactivate');
  });

  it('the row says « Réactiver » for a deactivated member, and « Code d’activation » for one never activated', () => {
    const { fixture, q } = render(deactivated(['EDIT', 'REGENERATE_CODE']));
    fixture.detectChanges();
    expect(q('[data-test="assignment-reactivate-with-code"]')).not.toBeNull();
    TestBed.resetTestingModule();

    const neverActivated = {
      ...deactivated(['EDIT', 'REGENERATE_CODE']),
      confirmationVerified: false,
    };
    const second = render(neverActivated);
    second.fixture.detectChanges();
    expect(second.q('[data-test="assignment-reactivate-with-code"]')).toBeNull();
  });
});
