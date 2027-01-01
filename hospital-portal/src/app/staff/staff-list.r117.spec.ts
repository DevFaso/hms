import { provideRouter } from '@angular/router';
import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';

import { StaffListComponent } from './staff-list';
import { StaffResponse, StaffService } from '../services/staff.service';
import { HospitalService } from '../services/hospital.service';
import { UserService } from '../services/user.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { PermissionService } from '../core/permission.service';
import { AuthService } from '../auth/auth.service';
import { DepartmentLookupService } from '../services/department-lookup.service';
import fr from '../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA r117 (RT-J): « Modifier le personnel » moved a person to another hospital on a plain save, and
 * they lost their work context at the first one. The dialog now says what a change of hospital does,
 * points at the assignments page for a second hospital, and saves only once the move is confirmed.
 */
describe('QA r117: the staff edit dialog never moves a person to another hospital silently', () => {
  const MEMBER = {
    id: 's-1',
    userId: 'u-1',
    name: 'Essai FICTIF',
    hospitalName: 'Clinique A FICTIF',
    jobTitle: 'NURSE',
    roleCode: 'ROLE_NURSE',
    active: true,
  } as unknown as StaffResponse;

  function setUp() {
    const staff = jasmine.createSpyObj<StaffService>('StaffService', [
      'list',
      'update',
      'eligibleUsers',
    ]);
    staff.list.and.returnValue(of([MEMBER]));
    staff.update.and.returnValue(of(MEMBER));
    staff.eligibleUsers.and.returnValue(of([]));
    const toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    const hospitals = [
      { id: 'h-1', name: 'Clinique A FICTIF' },
      { id: 'h-2', name: 'Clinique B FICTIF' },
    ];
    TestBed.configureTestingModule({
      imports: [StaffListComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: StaffService, useValue: staff },
        { provide: HospitalService, useValue: { list: () => of(hospitals) } },
        { provide: UserService, useValue: jasmine.createSpyObj('UserService', ['list', 'search']) },
        { provide: DepartmentLookupService, useValue: { getActiveDepartments: () => of([]) } },
        { provide: ToastService, useValue: toast },
        { provide: RoleContextService, useValue: { isSuperAdmin: () => true } },
        {
          provide: AuthService,
          useValue: { getUserProfile: () => ({ id: 'me' }), getUserId: () => 'me' },
        },
        { provide: PermissionService, useValue: { hasPermission: () => true } },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    const fixture = TestBed.createComponent(StaffListComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    component.openEdit(MEMBER);
    fixture.detectChanges();
    return { fixture, component, staff, toast, root: fixture.nativeElement as HTMLElement };
  }

  const warning = (root: HTMLElement) =>
    root.querySelector<HTMLElement>('[data-test="staff-move-warning"]');
  const save = (root: HTMLElement) =>
    root.querySelector<HTMLButtonElement>('[data-test="staff-save"]')!;

  afterEach(() => TestBed.resetTestingModule());

  it('an edit that keeps the hospital shows no warning and sends no confirmation', () => {
    const { component, staff, root } = setUp();

    expect(warning(root)).toBeNull();
    expect(save(root).disabled).toBeFalse();
    component.submitForm();

    expect(staff.update).toHaveBeenCalledTimes(1);
    const payload = staff.update.calls.mostRecent().args[1];
    expect(payload.hospitalName).toBe('Clinique A FICTIF');
    expect('confirmHospitalMove' in payload).toBeFalse();
  });

  it('another hospital shows what the move does, in French, and blocks the save until confirmed', () => {
    const { fixture, component, staff, toast, root } = setUp();

    component.form.hospitalName = 'Clinique B FICTIF';
    component.onHospitalChange('Clinique B FICTIF');
    fixture.detectChanges();

    const text = warning(root)!.textContent!.replace(/\s+/g, ' ');
    expect(text).toContain('de Clinique A FICTIF vers Clinique B FICTIF');
    expect(text).toContain('La personne ne travaillera plus à Clinique A FICTIF');
    expect(text).toContain('Administration des affectations');
    expect(warning(root)!.querySelector('a')!.getAttribute('href')).toBe('/admin-assignments');

    // Saving without the confirmation sends nothing, says why and marks the box.
    component.submitForm();
    expect(staff.update).not.toHaveBeenCalled();
    expect(root.querySelector('#sMoveConfirm')!.getAttribute('aria-invalid')).toBe('true');
    expect(toast.error).toHaveBeenCalledWith(
      'Confirmez le déplacement vers un autre hôpital avant d’enregistrer.',
    );
  });

  it('the confirmed move is saved with the explicit confirmation the server requires', () => {
    const { fixture, component, staff, root } = setUp();
    component.form.hospitalName = 'Clinique B FICTIF';
    component.onHospitalChange('Clinique B FICTIF');
    fixture.detectChanges();

    const box = root.querySelector<HTMLInputElement>('[data-test="staff-move-confirm"]')!;
    box.click();
    fixture.detectChanges();
    expect(component.moveConfirmed()).toBeTrue();
    component.submitForm();

    const [id, payload] = staff.update.calls.mostRecent().args;
    expect(id).toBe('s-1');
    expect(payload.hospitalName).toBe('Clinique B FICTIF');
    expect(payload.confirmHospitalMove).toBeTrue();
  });

  it('a confirmation never carries over: to another destination, back to the same hospital, or to the next edit', () => {
    const { fixture, component, staff, root } = setUp();
    component.form.hospitalName = 'Clinique B FICTIF';
    component.onHospitalChange('Clinique B FICTIF');
    component.moveConfirmed.set(true);

    // Back to the record's own hospital: no move, no flag.
    component.form.hospitalName = 'Clinique A FICTIF';
    component.onHospitalChange('Clinique A FICTIF');
    fixture.detectChanges();
    expect(component.moveConfirmed()).toBeFalse();
    expect(warning(root)).toBeNull();
    component.submitForm();
    expect('confirmHospitalMove' in staff.update.calls.mostRecent().args[1]).toBeFalse();

    component.openEdit(MEMBER);
    component.moveConfirmed.set(true);
    component.closeModal();
    component.openEdit(MEMBER);
    expect(component.moveConfirmed()).toBeFalse();
  });
});
