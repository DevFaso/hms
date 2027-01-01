import { provideRouter } from '@angular/router';
import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject } from 'rxjs';

import { StaffListComponent } from './staff-list';
import {
  StaffDeactivationImpact,
  StaffEligibleUser,
  StaffResponse,
  StaffService,
} from '../services/staff.service';
import { HospitalService } from '../services/hospital.service';
import { UserService } from '../services/user.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { PermissionService } from '../core/permission.service';
import { AuthService } from '../auth/auth.service';
import { DepartmentLookupService } from '../services/department-lookup.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

const authStub = { getUserProfile: () => ({ id: 'me' }), getUserId: () => 'me' };

const IMPACT: StaffDeactivationImpact = {
  futureAppointments: 1,
  activeTemplates: 2,
  openSlots: 15,
  appointments: [
    {
      id: 'a-1',
      date: '2026-12-20',
      startTime: '09:00:00',
      status: 'SCHEDULED',
      departmentName: 'Consultation FICTIF',
    },
  ],
  templates: [
    {
      id: 't-1',
      dayOfWeek: 7,
      startTime: '08:00:00',
      endTime: '11:00:00',
      visitTypeName: null,
      effectiveFrom: '2026-12-20',
      effectiveTo: '2026-12-31',
    },
    {
      id: 't-2',
      dayOfWeek: 1,
      startTime: '14:00:00',
      endTime: '16:00:00',
      visitTypeName: null,
      effectiveFrom: '2026-12-20',
      effectiveTo: null,
    },
  ],
  firstOpenSlot: '2026-12-20T08:00:00',
  lastOpenSlot: '2026-12-27T10:30:00',
  appliedAt: null,
} as unknown as StaffDeactivationImpact;

function setUp(rows: Partial<StaffResponse>[], extra: Partial<jasmine.SpyObj<StaffService>> = {}) {
  const staff = jasmine.createSpyObj<StaffService>('StaffService', [
    'list',
    'deactivate',
    'deactivationImpact',
    'eligibleUsers',
  ]);
  staff.list.and.returnValue(of(rows as StaffResponse[]));
  staff.deactivate.and.returnValue(of(undefined));
  staff.deactivationImpact.and.returnValue(of(IMPACT));
  staff.eligibleUsers.and.returnValue(of([]));
  Object.assign(staff, extra);
  const toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
  const users = jasmine.createSpyObj('UserService', ['list', 'search']);
  TestBed.configureTestingModule({
    imports: [StaffListComponent, TranslateTestingModule.forRoot()],
    providers: [
      provideRouter([]),
      { provide: StaffService, useValue: staff },
      { provide: HospitalService, useValue: { getMyHospitalAsResponse: () => of(null) } },
      { provide: UserService, useValue: users },
      { provide: DepartmentLookupService, useValue: { getActiveDepartments: () => of([]) } },
      { provide: ToastService, useValue: toast },
      { provide: RoleContextService, useValue: { isSuperAdmin: () => false } },
      { provide: AuthService, useValue: authStub },
      { provide: PermissionService, useValue: { hasPermission: () => true } },
    ],
  });
  const translate = TestBed.inject(TranslateService);
  translate.setTranslation('fr', {
    COMMON: { ACTIVE: 'Actif', INACTIVE: 'Inactif' },
    STAFF: {
      STATUS_PENDING_ACTIVATION: 'En attente d’activation',
      DEACTIVATED: 'Membre du personnel désactivé',
      IMPACT: {
        APPOINTMENTS: '{{count}} rendez-vous futurs',
        TEMPLATES: '{{count}} modèles actifs',
        SLOTS: '{{count}} créneaux libres',
        SHIFTS: 'Créneaux de travail à venir :',
        NOT_CANCELLED: 'Les rendez-vous ne sont pas annulés.',
      },
    },
    SLOT_ADMIN: { DAY_1: 'Lundi', DAY_7: 'Dimanche' },
  });
  translate.use('fr');
  const fixture = TestBed.createComponent(StaffListComponent);
  fixture.detectChanges();
  return { fixture, staff, toast, users, root: fixture.nativeElement as HTMLElement };
}

afterEach(() => TestBed.resetTestingModule());

describe('QA r111 P3-01: the deactivation dialog shows the future work before confirming', () => {
  it('lists the future appointments, active templates and free slots, then says what was done', () => {
    const { fixture, staff, toast, root } = setUp([
      {
        id: 's-1',
        userId: 'u-1',
        name: 'Essai FICTIF',
        active: true,
        availableActions: ['DEACTIVATE'],
      },
    ]);
    (root.querySelector('[data-test="staff-deactivate"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(staff.deactivationImpact).toHaveBeenCalledOnceWith('s-1');
    const impact = root.querySelector('[data-test="staff-deactivation-impact"]');
    expect(impact).not.toBeNull();
    expect(root.querySelector('[data-test="impact-appointments"]')?.textContent).toContain('1');
    expect(root.querySelector('[data-test="impact-templates"]')?.textContent).toContain('2');
    expect(root.querySelector('[data-test="impact-slots"]')?.textContent).toContain('15');
    expect(root.querySelectorAll('[data-test="impact-appointment-list"] li').length).toBe(1);
    const templates = root.querySelector('[data-test="impact-template-list"]')?.textContent ?? '';
    expect(templates).toContain('Dimanche');
    expect(templates).toContain('Lundi');
    // Privacy: the list names no patient.
    expect(impact?.textContent).not.toMatch(/patient/i);
    expect(impact?.textContent).toContain('Les rendez-vous ne sont pas annulés.');

    fixture.componentInstance.executeDelete();
    expect(staff.deactivate).toHaveBeenCalledOnceWith('s-1');
    // Review of #1732: the preview's counts may be stale once confirmed; the toast states only what is certain.
    expect(toast.success).toHaveBeenCalledWith('Membre du personnel désactivé');
  });

  it('does not deactivate before the preview has arrived (review of #1732)', () => {
    const { fixture, staff, root } = setUp([
      {
        id: 's-4',
        userId: 'u-4',
        name: 'Attente FICTIF',
        active: true,
        availableActions: ['DEACTIVATE'],
      },
    ]);
    const pending = new Subject<typeof IMPACT>();
    staff.deactivationImpact.and.returnValue(pending.asObservable());
    (root.querySelector('[data-test="staff-deactivate"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    const confirm = root.querySelector(
      '[data-test="staff-deactivate-confirm"]',
    ) as HTMLButtonElement;
    expect(confirm.disabled).toBeTrue();
    fixture.componentInstance.executeDelete();
    expect(staff.deactivate).not.toHaveBeenCalled();

    pending.next(IMPACT);
    fixture.detectChanges();
    expect(confirm.disabled).toBeFalse();
    fixture.componentInstance.executeDelete();
    expect(staff.deactivate).toHaveBeenCalledOnceWith('s-4');
  });

  it('QA r112 R112-03: lists the upcoming shifts a deactivation cancels', () => {
    const { fixture, staff, root } = setUp([
      {
        id: 's-5',
        userId: 'u-5',
        name: 'Garde FICTIF',
        active: true,
        availableActions: ['DEACTIVATE'],
      },
    ]);
    staff.deactivationImpact.and.returnValue(
      of({
        ...IMPACT,
        futureAppointments: 0,
        activeTemplates: 0,
        openSlots: 0,
        appointments: [],
        templates: [],
        futureShifts: 2,
        shifts: [
          { id: 'sh-1', date: '2026-12-22', startTime: '07:00:00', endTime: '15:00:00' },
          {
            id: 'sh-2',
            date: '2026-12-23',
            startTime: '19:00:00',
            endTime: '07:00:00',
            departmentName: 'Urgences FICTIF',
          },
        ],
      }),
    );
    (root.querySelector('[data-test="staff-deactivate"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(root.querySelector('[data-test="impact-none"]'))
      .withContext('shifts alone are upcoming work')
      .toBeNull();
    expect(root.querySelector('[data-test="impact-shifts"]')?.textContent).toContain('2');
    expect(root.querySelectorAll('[data-test="impact-shift-list"] li').length).toBe(2);
    expect(root.querySelector('[data-test="impact-shift-list"]')?.textContent).toContain(
      'Urgences FICTIF',
    );
  });

  it('says nothing is affected when the member has no future work', () => {
    const { fixture, staff, toast, root } = setUp([
      {
        id: 's-2',
        userId: 'u-2',
        name: 'Libre FICTIF',
        active: true,
        availableActions: ['DEACTIVATE'],
      },
    ]);
    staff.deactivationImpact.and.returnValue(
      of({
        ...IMPACT,
        futureAppointments: 0,
        activeTemplates: 0,
        openSlots: 0,
        appointments: [],
        templates: [],
      }),
    );
    (root.querySelector('[data-test="staff-deactivate"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(root.querySelector('[data-test="impact-none"]')).not.toBeNull();
    fixture.componentInstance.executeDelete();
    expect(toast.success).toHaveBeenCalledWith('Membre du personnel désactivé');
  });
});

describe('QA r111 P3-04: a member who has not activated yet reads « En attente d’activation »', () => {
  it('shows the pending status, no « Réactiver », and the activation-code link when the server offers it', () => {
    const { root } = setUp([
      {
        id: 's-3',
        userId: 'u-3',
        name: 'Nouveau FICTIF',
        active: false,
        status: 'PENDING_ACTIVATION',
        assignmentId: '00000000-0000-0000-0000-000000001114',
        availableActions: ['REGENERATE_CODE'],
      },
    ]);
    expect(root.querySelector('[data-test="staff-status"]')?.textContent).toContain(
      'En attente d’activation',
    );
    expect(root.querySelector('[data-test="staff-status"]')?.textContent).not.toContain('Inactif');
    expect(root.querySelector('[data-test="staff-reactivate"]')).toBeNull();
    expect(root.querySelector('[data-test="staff-activation-code"]')).not.toBeNull();
  });

  it('keeps « Inactif » and « Réactiver » for a member who was switched off', () => {
    const { root } = setUp([
      {
        id: 's-4',
        userId: 'u-4',
        name: 'Parti FICTIF',
        active: false,
        status: 'INACTIVE',
        assignmentId: '00000000-0000-0000-0000-000000001115',
        availableActions: ['REACTIVATE'],
      },
    ]);
    expect(root.querySelector('[data-test="staff-status"]')?.textContent).toContain('Inactif');
    expect(root.querySelector('[data-test="staff-reactivate"]')).not.toBeNull();
  });

  it('R112-06: a hospital admin gets « Réactiver » (a new code) for a member who was switched off, not « Code d’activation »', () => {
    const { root } = setUp([
      {
        id: 's-5',
        userId: 'u-5',
        name: 'Parti FICTIF',
        active: false,
        status: 'INACTIVE',
        assignmentId: '00000000-0000-0000-0000-000000001116',
        availableActions: ['REGENERATE_CODE'],
      },
    ]);
    const link = root.querySelector<HTMLAnchorElement>('[data-test="staff-reactivate-with-code"]');
    expect(link).not.toBeNull();
    expect(link?.getAttribute('href')).toContain('reactivate=00000000-0000-0000-0000-000000001116');
    expect(root.querySelector('[data-test="staff-activation-code"]')).toBeNull();
  });
});

describe('QA r111 P3-05 (privacy): the staff form lists eligible accounts by name and username only', () => {
  it('asks the server for the hospital’s eligible accounts and never shows an e-mail address', () => {
    const eligible: StaffEligibleUser[] = [
      { id: 'u-9', name: 'Awa FICTIF', username: 'awa.fictif' },
    ];
    const { fixture, staff, users, root } = setUp([]);
    staff.eligibleUsers.and.returnValue(of(eligible));
    const component = fixture.componentInstance;
    component.hospitals.set([{ id: 'h-1', name: 'Clinique FICTIF' } as never]);
    component.openCreate();
    component.showModal.set(true);
    component.loadDepartmentsFor('Clinique FICTIF');
    fixture.detectChanges();
    expect(staff.eligibleUsers).toHaveBeenCalledWith('h-1');
    // The generic user list (which holds patients and e-mail addresses) is never read.
    expect(users.list).not.toHaveBeenCalled();
    expect(users.search).not.toHaveBeenCalled();
    const options = Array.from(root.querySelectorAll('option')).map((o) => o.textContent ?? '');
    expect(options.some((t) => t.includes('Awa FICTIF (awa.fictif)'))).toBeTrue();
    expect(options.join(' ')).not.toContain('@');
    expect(component.users().every((u) => !('email' in u))).toBeTrue();
  });

  it('sends the account id, and shows no login that is an e-mail address (review of #1732)', () => {
    const { fixture, staff, root } = setUp([]);
    // The server leaves out a login that is an address; the record's own one is hidden here too.
    staff.eligibleUsers.and.returnValue(
      of([{ id: 'u-5', name: 'Mariam FICTIF', username: null }] as StaffEligibleUser[]),
    );
    const component = fixture.componentInstance;
    component.hospitals.set([{ id: 'h-1', name: 'Clinique FICTIF' } as never]);
    component.editing.set({
      id: 's-8',
      userId: 'u-8',
      username: 'oumar@example.test',
      name: 'Oumar FICTIF',
    } as StaffResponse);
    component.showModal.set(true);
    component.loadDepartmentsFor('Clinique FICTIF');
    fixture.detectChanges();
    const options = Array.from(root.querySelectorAll<HTMLOptionElement>('#sUser option'));
    const values = options.map((o) => o.value);
    expect(values).toContain('u-5');
    expect(values).toContain('u-8');
    const labels = options.map((o) => o.textContent ?? '').join(' ');
    expect(labels).toContain('Mariam FICTIF');
    expect(labels).toContain('Oumar FICTIF');
    expect(labels).not.toContain('@');
  });

  it('sends the picked account as userId, never as userEmail (review of #1734)', () => {
    const create = jasmine.createSpy('create').and.returnValue(of({}));
    const { fixture } = setUp([], { create } as never);
    const component = fixture.componentInstance;
    component.hospitals.set([{ id: 'h-1', name: 'Clinique FICTIF' } as never]);
    component.openCreate();
    component.form = {
      ...component.form,
      userId: 'u-5',
      hospitalName: 'Clinique FICTIF',
      jobTitle: 'NURSE',
    };

    component.submitForm();

    const payload = create.calls.mostRecent().args[0];
    expect(payload.userId).toBe('u-5');
    expect('userEmail' in payload).toBeFalse();
  });
});

describe('review of #1732 (round 13): switching hospital never shows the previous hospital’s accounts', () => {
  it('cancels the earlier request and clears the account chosen for the previous hospital', () => {
    const answers: Record<string, Subject<StaffEligibleUser[]>> = {
      'h-1': new Subject<StaffEligibleUser[]>(),
      'h-2': new Subject<StaffEligibleUser[]>(),
    };
    const { fixture, staff } = setUp([]);
    staff.eligibleUsers.and.callFake((id: string) => answers[id].asObservable());
    const component = fixture.componentInstance;
    component.hospitals.set([
      { id: 'h-1', name: 'Clinique A FICTIF' } as never,
      { id: 'h-2', name: 'Clinique B FICTIF' } as never,
    ]);
    component.openCreate();
    component.form.hospitalName = 'Clinique A FICTIF';
    component.onHospitalChange('Clinique A FICTIF');
    component.form.userId = 'awa.fictif';
    component.form.departmentName = 'Consultation FICTIF';

    component.form.hospitalName = 'Clinique B FICTIF';
    component.onHospitalChange('Clinique B FICTIF');
    expect(component.form.userId).toBe('');
    expect(component.form.departmentName).toBe('');
    expect(answers['h-1'].observed).toBeFalse();

    // The first hospital's answer, had it still arrived, is not listened to; the second one is shown.
    answers['h-1'].next([{ id: 'u-1', name: 'Awa FICTIF', username: 'awa.fictif' }]);
    expect(component.users()).toEqual([]);
    answers['h-2'].next([{ id: 'u-2', name: 'Binta FICTIF', username: 'binta.fictif' }]);
    expect(component.users().map((u) => u.username)).toEqual(['binta.fictif']);
  });

  it('keeps the record’s own account when an edit moves to another hospital', () => {
    const { fixture } = setUp([]);
    const component = fixture.componentInstance;
    component.hospitals.set([{ id: 'h-2', name: 'Clinique B FICTIF' } as never]);
    component.editing.set({
      id: 's-1',
      userId: 'u-7',
      username: 'essai.fictif',
      name: 'Essai FICTIF',
    } as StaffResponse);
    component.form.userId = 'u-7';

    component.onHospitalChange('Clinique B FICTIF');

    expect(component.form.userId).toBe('u-7');
  });
});
