import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { of, throwError } from 'rxjs';

import { SlotAdminComponent, templateStateKey } from './slot-admin';
import {
  AppointmentSlotResponse,
  SessionTemplateResponse,
  SlotInventoryService,
  VisitTypeResponse,
} from '../services/slot-inventory.service';
import { StaffService } from '../services/staff.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { roleContextStub } from '../testing/role-context.stub';
import { AuthService } from '../auth/auth.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * Slot-inventory administration (P2 #11) — the populator without which
 * generate() answered slotsCreated=0 forever and search always returned [].
 */
describe('SlotAdminComponent', () => {
  let fixture: ComponentFixture<SlotAdminComponent>;
  let component: SlotAdminComponent;
  let slotService: jasmine.SpyObj<SlotInventoryService>;
  let toast: jasmine.SpyObj<ToastService>;

  function visitType(overrides: Partial<VisitTypeResponse>): VisitTypeResponse {
    return {
      id: 'vt-1',
      code: 'NEW_CONSULT',
      name: 'New consultation',
      durationMinutes: 30,
      patientBookable: false,
      active: true,
      ...overrides,
    };
  }

  function template(overrides: Partial<SessionTemplateResponse>): SessionTemplateResponse {
    return {
      id: 'tpl-1',
      staffId: 's-1',
      staffName: 'Dr. Awa Traoré',
      departmentId: 'd-1',
      departmentName: 'Cardiology',
      dayOfWeek: 1,
      startTime: '09:00',
      endTime: '12:00',
      slotMinutes: 20,
      effectiveFrom: '2026-09-01',
      active: true,
      ...overrides,
    };
  }

  function slot(overrides: Partial<AppointmentSlotResponse>): AppointmentSlotResponse {
    return {
      id: 'slot-1',
      staffName: 'Dr. Awa Traoré',
      slotDate: '2026-09-01',
      startAt: '2026-09-01T09:00:00',
      endAt: '2026-09-01T09:20:00',
      status: 'OPEN',
      ...overrides,
    };
  }

  function setup(visitTypes: VisitTypeResponse[] = []) {
    slotService = jasmine.createSpyObj<SlotInventoryService>('SlotInventoryService', [
      'listVisitTypes',
      'createVisitType',
      'updateVisitType',
      'deactivateVisitType',
      'reactivateVisitType',
      'listTemplates',
      'createTemplate',
      'updateTemplate',
      'deactivateTemplate',
      'reactivateTemplate',
      'generate',
      'searchOpenPage',
      'block',
      'release',
      'listDepartments',
    ]);
    slotService.listVisitTypes.and.returnValue(of(visitTypes));
    slotService.listTemplates.and.returnValue(of([]));
    slotService.searchOpenPage.and.returnValue(
      of({ content: [], totalElements: 0, number: 0, size: 50 }),
    );
    slotService.listDepartments.and.returnValue(of([]));

    const staffService = jasmine.createSpyObj<StaffService>('StaffService', ['list']);
    staffService.list.and.returnValue(of([]));

    const auth = jasmine.createSpyObj<AuthService>('AuthService', ['getHospitalId']);
    auth.getHospitalId.and.returnValue('h-1');

    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);

    TestBed.configureTestingModule({
      imports: [SlotAdminComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: SlotInventoryService, useValue: slotService },
        { provide: StaffService, useValue: staffService },
        { provide: AuthService, useValue: auth },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h-1',
            roles: ['ROLE_HOSPITAL_ADMIN'],
          }),
        },
      ],
    });

    fixture = TestBed.createComponent(SlotAdminComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  it('loads the visit-type catalog first — the root of the whole chain', () => {
    setup([visitType({ id: 'vt-1' })]);

    expect(slotService.listVisitTypes).toHaveBeenCalledWith(false);
    expect(fixture.nativeElement.querySelector('[data-testid="vt-row-vt-1"]')).not.toBeNull();
  });

  it('refuses a visit type without code or name before any request', () => {
    setup();
    component.vtForm = { code: '  ', name: '', durationMinutes: 30 };

    component.submitVisitType();

    expect(toast.error).toHaveBeenCalled();
    expect(slotService.createVisitType).not.toHaveBeenCalled();
  });

  it('surfaces the retired-code refusal verbatim so the admin knows to reactivate', () => {
    setup();
    const backendMessage =
      "A visit type with code 'NEW_CONSULT' exists but was retired; reactivate it instead of re-creating it.";
    slotService.createVisitType.and.returnValue(
      throwError(() => ({ error: { message: backendMessage } }) as unknown),
    );
    component.vtForm = { code: 'NEW_CONSULT', name: 'New consultation', durationMinutes: 30 };

    component.submitVisitType();

    expect(toast.error).toHaveBeenCalledWith(backendMessage);
  });

  it('shows a restore toggle instead of edit on retired visit types', () => {
    setup([visitType({ id: 'vt-ret', active: false })]);

    expect(fixture.nativeElement.querySelector('[data-testid="vt-edit-vt-ret"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="vt-toggle-vt-ret"]')).not.toBeNull();
  });

  it('refuses a session template whose window ends before it starts', () => {
    setup();
    component.tplForm = {
      staffId: 's-1',
      departmentId: 'd-1',
      dayOfWeek: 1,
      startTime: '12:00',
      endTime: '09:00',
      slotMinutes: 20,
      effectiveFrom: '2026-09-01',
    };

    component.submitTemplate();

    expect(toast.error).toHaveBeenCalled();
    expect(slotService.createTemplate).not.toHaveBeenCalled();
  });

  it('creates a template and reloads the rota', () => {
    setup();
    slotService.createTemplate.and.returnValue(of(template({})));
    component.section.set('templates');
    component.tplForm = {
      staffId: 's-1',
      departmentId: 'd-1',
      dayOfWeek: 1,
      startTime: '09:00',
      endTime: '12:00',
      slotMinutes: 20,
      effectiveFrom: '2026-09-01',
    };

    component.submitTemplate();

    expect(slotService.createTemplate).toHaveBeenCalled();
    expect(toast.success).toHaveBeenCalled();
    expect(slotService.listTemplates).toHaveBeenCalled();
  });

  it('runs generation and reports what it produced', () => {
    setup();
    slotService.generate.and.returnValue(
      of({
        from: '2026-09-01',
        to: '2026-09-28',
        templatesApplied: 2,
        slotsCreated: 54,
        skippedExisting: 6,
      }),
    );

    component.runGeneration();

    expect(slotService.generate).toHaveBeenCalled();
    expect(component.lastGeneration()?.slotsCreated).toBe(54);
    expect(toast.success).toHaveBeenCalled();
  });

  it('R113S-N1: a run that reopened slots closed by a deactivation says so', () => {
    setup();
    slotService.generate.and.returnValue(
      of({
        from: '2026-09-01',
        to: '2026-09-28',
        templatesApplied: 1,
        slotsCreated: 0,
        skippedExisting: 0,
        slotsReopened: 8,
      }),
    );

    component.setSection('slots');
    component.runGeneration();
    fixture.detectChanges();

    expect(toast.success).toHaveBeenCalledWith('SLOT_ADMIN.GENERATED_REOPENED');
    expect(
      (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="slot-generate-reopened"]',
      ),
    ).not.toBeNull();
  });

  it('r101 follow-up: the slot pager never searches while a filter date shows a day the field refuses; a block still re-reads', async () => {
    setup();
    component.setSection('slots');
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const from = el.querySelector<HTMLInputElement>('#slot-from')!;
    expect(from.closest('.filter-bar')).not.toBeNull();
    from.value = '31/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const before = slotService.searchOpenPage.calls.count();
    // The pager, outside the filter bar, asks for page 2.
    component.searchSlots(1);
    fixture.detectChanges();
    expect(slotService.searchOpenPage.calls.count()).toBe(before);
    expect(from.getAttribute('aria-invalid')).toBe('true');
    // A re-read after a change (a block, a release) is not a read the admin asks for: it goes through.
    component.reloadSlotsAfterChange(0);
    expect(slotService.searchOpenPage.calls.count()).toBe(before + 1);
    // A day the field accepts: the pager reads with it.
    from.value = '01/09/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    component.searchSlots(1);
    expect(slotService.searchOpenPage.calls.count()).toBe(before + 2);
    const [filters, page] = slotService.searchOpenPage.calls.mostRecent().args;
    expect(filters.from).toBe('2026-09-01');
    expect(page).toBe(1);
  });

  it('review of #1674: a block re-reads the search the list came from, never filters edited since without Search', async () => {
    const open = slot({ id: 'slot-1' });
    setup();
    slotService.searchOpenPage.and.returnValue(
      of({ content: [open], totalElements: 1, number: 0, size: 50 }),
    );
    slotService.block.and.returnValue(of({ ...open, status: 'BLOCKED' }));
    component.setSection('slots');
    fixture.detectChanges();
    component.slotFrom = '2026-09-01';
    component.slotTo = '2026-09-30';
    component.searchSlots(0);
    expect(slotService.searchOpenPage.calls.mostRecent().args[0]).toEqual(
      jasmine.objectContaining({ from: '2026-09-01', to: '2026-09-30' }),
    );
    // The range is edited, Search not pressed: the list on screen is still September's.
    component.slotFrom = '2026-10-01';
    component.slotTo = '2026-10-31';
    component.confirmBlock(open);
    component.blockReason = 'Clinic cancelled';
    component.executeBlock();
    expect(slotService.block).toHaveBeenCalled();
    expect(slotService.searchOpenPage.calls.mostRecent().args[0]).toEqual(
      jasmine.objectContaining({ from: '2026-09-01', to: '2026-09-30' }),
    );
  });

  it('blocks an open slot only through the confirm modal, sending the reason', () => {
    const open = slot({ id: 'slot-1' });
    setup();
    slotService.searchOpenPage.and.returnValue(
      of({ content: [open], totalElements: 1, number: 0, size: 50 }),
    );
    slotService.block.and.returnValue(of({ ...open, status: 'BLOCKED' }));
    component.setSection('slots');
    fixture.detectChanges();

    component.confirmBlock(open);
    component.blockReason = 'Clinic cancelled';
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="slot-block-modal"]')).not.toBeNull();

    component.executeBlock();

    expect(slotService.block).toHaveBeenCalledWith('slot-1', 'Clinic cancelled');
  });

  it('QA D1390: pages the open slots with the server total and reads the next page', () => {
    setup();
    const page0 = Array.from({ length: 50 }, (_, i) => slot({ id: `slot-a${i}` }));
    slotService.searchOpenPage.and.callFake((_filter, page: number) =>
      of({
        content: page === 0 ? page0 : [slot({ id: 'slot-last' })],
        totalElements: 285,
        number: page,
        size: 50,
      }),
    );
    component.setSection('slots');
    fixture.detectChanges();
    expect(component.slotTotal()).toBe(285);
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('[data-testid="slot-pager"]')).not.toBeNull();
    (el.querySelector('[data-testid="slot-pager-next"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(slotService.searchOpenPage).toHaveBeenCalledWith(jasmine.any(Object), 1, 50);
    expect(component.slotPage()).toBe(1);
  });

  it('releases a blocked slot back to open', () => {
    const blocked = slot({ id: 'slot-2', status: 'BLOCKED' });
    setup();
    slotService.release.and.returnValue(of({ ...blocked, status: 'OPEN' }));

    component.release(blocked);

    expect(slotService.release).toHaveBeenCalledWith('slot-2');
  });

  it('QA CX-010: retiring asks first and a no sends nothing; restoring asks nothing', async () => {
    setup();
    const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
    await component.toggleVisitTypeActive({
      id: 'v1',
      name: 'Consultation',
      active: true,
    } as never);
    await component.toggleTemplateActive({ id: 't1', active: true } as never);
    expect(ask).toHaveBeenCalledTimes(2);
    expect(slotService.deactivateVisitType).not.toHaveBeenCalled();
    expect(slotService.deactivateTemplate).not.toHaveBeenCalled();
  });
});

describe('templateStateKey (QA D6305)', () => {
  it('a switched-on template past its last day reads « Expiré », by the server flag', () => {
    expect(templateStateKey({ active: true, expired: true })).toBe('SLOT_ADMIN.EXPIRED');
    expect(templateStateKey({ active: true, expired: false })).toBe('SLOT_ADMIN.ACTIVE');
    expect(templateStateKey({ active: true })).toBe('SLOT_ADMIN.ACTIVE');
    expect(templateStateKey({ active: false, expired: true })).toBe('SLOT_ADMIN.RETIRED');
  });
});
