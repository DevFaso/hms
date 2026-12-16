import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { Subject, of, throwError } from 'rxjs';

import { OnCallComponent } from './on-call';
import { OnCallService, OnCallScheduleResponse } from '../services/on-call.service';
import { StaffResponse, StaffService } from '../services/staff.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { RoleContextStub, roleContextStub } from '../testing/role-context.stub';
import { AuthService } from '../auth/auth.service';

/**
 * The on-call rota (P2 #13) — first writer for the table behind the
 * dashboard's on-call pill, which could only ever say "Off duty" before this
 * page existed.
 */
describe('OnCallComponent', () => {
  let fixture: ComponentFixture<OnCallComponent>;
  let component: OnCallComponent;
  let onCallService: jasmine.SpyObj<OnCallService>;
  let toast: jasmine.SpyObj<ToastService>;
  let roleCtx: RoleContextStub;

  function entry(overrides: Partial<OnCallScheduleResponse>): OnCallScheduleResponse {
    return {
      id: 'oc-1',
      staffId: 's-1',
      staffName: 'Dr. Awa Traoré',
      startTime: '2026-08-22T08:00:00Z',
      endTime: '2026-08-22T20:00:00Z',
      currentlyOnCall: false,
      ...overrides,
    };
  }

  function setup(activeRoles: string[], entries: OnCallScheduleResponse[], activeRole?: string) {
    onCallService = jasmine.createSpyObj<OnCallService>('OnCallService', [
      'list',
      'listForStaff',
      'create',
      'update',
      'delete',
      'listDepartments',
    ]);
    onCallService.list.and.returnValue(of(entries));
    onCallService.listDepartments.and.returnValue(of([]));

    const staffService = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staffService.list.and.returnValue(of([]));

    const auth = jasmine.createSpyObj<AuthService>('AuthService', ['getHospitalId']);
    auth.getHospitalId.and.returnValue('h-1');

    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);
    roleCtx = roleContextStub({
      superAdmin: false,
      hospitalId: 'h-1',
      roles: activeRoles,
      activeRole,
    });

    TestBed.configureTestingModule({
      imports: [OnCallComponent, TranslateModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: OnCallService, useValue: onCallService },
        { provide: StaffService, useValue: staffService },
        { provide: AuthService, useValue: auth },
        { provide: ToastService, useValue: toast },
        { provide: RoleContextService, useValue: roleCtx },
      ],
    });

    fixture = TestBed.createComponent(OnCallComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  it('r101 follow-up: Refresh and Retry never read the rota while a filter date shows a day the field refuses; a save re-reads', () => {
    setup(['ROLE_HOSPITAL_ADMIN'], [entry({})]);
    const el = fixture.nativeElement as HTMLElement;
    const input = el.querySelector<HTMLInputElement>('#oncall-from')!;
    const type = (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    type(input, '31/02/2026');
    const before = onCallService.list.calls.count();
    el.querySelector<HTMLButtonElement>('.btn-refresh')!.click();
    expect(onCallService.list.calls.count()).toBe(before);
    expect(input.getAttribute('aria-invalid')).toBe('true');
    component.reloadAfterChange();
    expect(onCallService.list.calls.count()).toBe(before + 1);
    type(input, '01/02/2026');
    el.querySelector<HTMLButtonElement>('.btn-refresh')!.click();
    expect(onCallService.list.calls.count()).toBe(before + 2);
    expect(onCallService.list.calls.mostRecent().args[0]).toBe(
      new Date('2026-02-01T00:00:00').toISOString(),
    );
  });

  it('follow-up to #1674: « Du » moved past a stored « Au » is refused on « Au » and never sent; a save re-reads the rota it shows', async () => {
    setup(['ROLE_HOSPITAL_ADMIN'], [entry({})]);
    const el = fixture.nativeElement as HTMLElement;
    component.filterFrom = '2026-02-01';
    component.filterTo = '2026-02-10';
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    component.load();
    const applied = onCallService.list.calls.mostRecent().args;
    const before = onCallService.list.calls.count();

    const from = el.querySelector<HTMLInputElement>('#oncall-from')!;
    from.value = '20/02/2026';
    from.dispatchEvent(new Event('input'));
    from.dispatchEvent(new Event('blur'));
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(component.filterFrom).toBe('2026-02-20');
    component.load();
    fixture.detectChanges();
    const to = el.querySelector<HTMLInputElement>('#oncall-to')!;
    expect(onCallService.list.calls.count()).toBe(before);
    expect(to.getAttribute('aria-invalid')).toBe('true');
    expect(document.getElementById(to.getAttribute('aria-describedby') ?? '')).not.toBeNull();

    component.reloadAfterChange();
    expect(onCallService.list.calls.count()).toBe(before + 1);
    expect(onCallService.list.calls.mostRecent().args).toEqual(applied);
  });

  it('review of #1682: an earlier answer arriving last is dropped; a failed window is the one a save re-reads', () => {
    setup(['ROLE_HOSPITAL_ADMIN'], [entry({})]);
    const first = new Subject<OnCallScheduleResponse[]>();
    const second = new Subject<OnCallScheduleResponse[]>();
    onCallService.list.and.returnValues(first, second);
    component.filterFrom = '2026-02-01';
    component.filterTo = '2026-02-10';
    component.load();
    component.filterFrom = '2026-03-01';
    component.filterTo = '2026-03-10';
    component.load();
    second.next([entry({ id: 'march' })]);
    first.next([entry({ id: 'february' })]);
    expect(component.entries().map((e) => e.id)).toEqual(['march']);
    expect(component.loading()).toBeFalse();
    onCallService.list.and.returnValue(of([]));
    component.reloadAfterChange();
    expect(onCallService.list.calls.mostRecent().args[0]).toBe(
      new Date('2026-03-01T00:00:00').toISOString(),
    );

    // A window whose read fails is the one on screen (its error): a save re-reads it, not March.
    onCallService.list.and.returnValue(throwError(() => ({ error: { message: 'refusé' } })));
    component.filterFrom = '2026-04-01';
    component.filterTo = '2026-04-10';
    component.load();
    expect(component.error()).toBe('refusé');
    onCallService.list.and.returnValue(of([]));
    component.reloadAfterChange();
    expect(onCallService.list.calls.mostRecent().args[0]).toBe(
      new Date('2026-04-01T00:00:00').toISOString(),
    );
  });

  it('review of #1682: a save that completes while a newer window is still being read re-reads that window, and its rows are what stays', () => {
    setup(['ROLE_HOSPITAL_ADMIN'], [entry({})]);
    const pending = new Subject<OnCallScheduleResponse[]>();
    const refresh = new Subject<OnCallScheduleResponse[]>();
    onCallService.list.and.returnValues(of([entry({ id: 'february' })]), pending, refresh);
    component.filterFrom = '2026-02-01';
    component.filterTo = '2026-02-10';
    component.load();
    component.filterFrom = '2026-03-01';
    component.filterTo = '2026-03-10';
    component.load();
    onCallService.list.calls.reset();
    component.reloadAfterChange();
    expect(onCallService.list.calls.count()).toBe(1);
    expect(onCallService.list.calls.mostRecent().args[0]).toBe(
      new Date('2026-03-01T00:00:00').toISOString(),
    );
    pending.next([entry({ id: 'march-before-save' })]);
    refresh.next([entry({ id: 'march' })]);
    expect(component.entries().map((e) => e.id)).toEqual(['march']);
  });

  it('loads the rota and marks who is on call right now', () => {
    setup(['ROLE_DOCTOR'], [entry({ id: 'oc-1', currentlyOnCall: true }), entry({ id: 'oc-2' })]);

    expect(onCallService.list).toHaveBeenCalled();
    expect(fixture.nativeElement.querySelector('[data-testid="oncall-row-oc-1"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="oncall-now-badge"]')).not.toBeNull();
  });

  it('offers write controls only to the backend WRITE roles', () => {
    // READ_ROLES spans six roles; WRITE_ROLES is HOSPITAL_ADMIN/SUPER_ADMIN.
    // A doctor seeing an Add button that 403s is the defect class this
    // initiative keeps finding — gate it in-component.
    setup(['ROLE_DOCTOR'], [entry({})]);
    expect(fixture.nativeElement.querySelector('[data-testid="oncall-add"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="oncall-edit-oc-1"]')).toBeNull();
  });

  it('shows write controls for a hospital admin', () => {
    setup(['ROLE_HOSPITAL_ADMIN'], [entry({})]);
    expect(fixture.nativeElement.querySelector('[data-testid="oncall-add"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="oncall-edit-oc-1"]')).not.toBeNull();
  });

  it('labels each staff option with the translated job title', () => {
    // `{{ s.name }}{{ s.jobTitle ? ' — ' + s.jobTitle : '' }}` put the JobTitle
    // token in the picker verbatim: "Dr. Awa Traoré — MIDWIFE".
    setup(['ROLE_HOSPITAL_ADMIN'], []);
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', { PORTAL: { ENUM: { JOB_TITLE: { MIDWIFE: 'Sage-femme' } } } });
    translate.use('fr');
    (TestBed.inject(StaffService) as jasmine.SpyObj<StaffService>).list.and.returnValue(
      of([{ id: 's-1', name: 'Dr. Awa Traoré', jobTitle: 'MIDWIFE' } as StaffResponse]),
    );

    component.openCreate();
    fixture.detectChanges();

    const options = Array.from(
      fixture.nativeElement.querySelectorAll('#oncall-staff option') as NodeListOf<HTMLElement>,
    ).map((o) => (o.textContent ?? '').trim());
    expect(options).toContain('Dr. Awa Traoré — Sage-femme');
    expect(options.join(' ')).not.toContain('MIDWIFE');
  });

  it('offers only staff the server will roster (D242)', () => {
    setup(['ROLE_HOSPITAL_ADMIN'], []);
    (TestBed.inject(StaffService) as jasmine.SpyObj<StaffService>).list.and.returnValue(
      of([
        { id: 's-1', name: 'Awa', jobTitle: 'NURSE', active: true } as StaffResponse,
        { id: 's-2', name: 'Kofi', jobTitle: 'RECEPTIONIST', active: true } as StaffResponse,
        { id: 's-3', name: 'Ali', jobTitle: 'DOCTOR', active: false } as StaffResponse,
        { id: 's-4', name: 'Sali', active: true } as StaffResponse,
      ]),
    );
    component.openCreate();
    expect(component.staffOptions().map((s) => s.id)).toEqual(['s-1']);
  });

  it('gates on the role picked at login, and re-renders when it changes', () => {
    // A hospital admin who is also a doctor and signed in as the doctor must
    // not see the admin's write controls: only the picked role counts. The
    // stub is signal-backed, so moving the role after the first render must
    // move the computed gate and the template with it — a plain-value stub
    // would leave canManage() cached on its first read.
    setup(['ROLE_HOSPITAL_ADMIN', 'ROLE_DOCTOR'], [entry({})], 'ROLE_DOCTOR');
    expect(fixture.nativeElement.querySelector('[data-testid="oncall-add"]')).toBeNull();

    roleCtx.set({ activeRole: 'ROLE_HOSPITAL_ADMIN' });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="oncall-add"]')).not.toBeNull();

    roleCtx.set({ activeRole: 'ROLE_DOCTOR' });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="oncall-add"]')).toBeNull();
  });

  it('refuses a shift that ends before it starts, before any request is made', () => {
    setup(['ROLE_HOSPITAL_ADMIN'], []);
    component.form = {
      staffId: 's-1',
      departmentId: '',
      startLocal: '2026-08-22T20:00',
      endLocal: '2026-08-22T08:00',
      notes: '',
    };

    component.submit();

    expect(toast.error).toHaveBeenCalled();
    expect(onCallService.create).not.toHaveBeenCalled();
  });

  it('QA D1306: a reversed shift marks the end field, not only a toast', () => {
    setup(['ROLE_HOSPITAL_ADMIN'], []);
    component.openCreate();
    fixture.detectChanges();
    component.form = {
      staffId: 's-1',
      departmentId: '',
      startLocal: '2026-08-22T20:00',
      endLocal: '2026-08-22T08:00',
      notes: '',
    };

    component.submit();

    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('#oncall-end')?.getAttribute('aria-invalid')).toBe('true');
    expect(el.querySelector('#oncall-start')?.hasAttribute('aria-invalid')).toBeFalse();
    expect(onCallService.create).not.toHaveBeenCalled();
  });

  it('sends ISO timestamps and omits departmentId for a hospital-wide entry', () => {
    setup(['ROLE_HOSPITAL_ADMIN'], []);
    onCallService.create.and.returnValue(of(entry({})));
    component.form = {
      staffId: 's-1',
      departmentId: '',
      startLocal: '2026-08-22T08:00',
      endLocal: '2026-08-22T20:00',
      notes: '',
    };

    component.submit();

    const request = onCallService.create.calls.mostRecent().args[0];
    expect(request.staffId).toBe('s-1');
    expect(request.departmentId).toBeUndefined();
    expect(request.startTime).toMatch(/Z$/);
    expect(toast.success).toHaveBeenCalled();
  });

  it('surfaces the overlap refusal verbatim instead of a generic failure', () => {
    setup(['ROLE_HOSPITAL_ADMIN'], []);
    const backendMessage = 'This staff member is already on call over part of that window.';
    onCallService.create.and.returnValue(
      throwError(() => ({ error: { message: backendMessage } }) as unknown),
    );
    component.form = {
      staffId: 's-1',
      departmentId: '',
      startLocal: '2026-08-22T08:00',
      endLocal: '2026-08-22T20:00',
      notes: '',
    };

    component.submit();

    expect(toast.error).toHaveBeenCalledWith(backendMessage);
  });

  it('deletes only after confirmation, then reloads', () => {
    const row = entry({ id: 'oc-9' });
    setup(['ROLE_HOSPITAL_ADMIN'], [row]);
    onCallService.delete.and.returnValue(of(void 0));

    component.confirmDelete(row);
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="oncall-delete-modal"]'),
    ).not.toBeNull();

    component.executeDelete();

    expect(onCallService.delete).toHaveBeenCalledWith('oc-9');
    expect(onCallService.list).toHaveBeenCalledTimes(2);
  });
});
