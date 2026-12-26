import {
  expectEmptySubmitRefusal,
  expectFieldsMarked,
  fieldErrorsResponse,
} from '../testing/form-refusal-behaviour';
import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { formatClockTime, resetStoredLangForTests } from '../shared/i18n/app-locale';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';

import { SchedulingComponent } from './scheduling';
import {
  StaffSchedulingService,
  StaffShiftResponse,
  StaffLeaveResponse,
  BulkShiftResult,
} from '../services/staff-scheduling.service';
import { StaffService, StaffResponse } from '../services/staff.service';
import { ToastService } from '../core/toast.service';
import { PermissionService } from '../core/permission.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function mockShift(overrides: Partial<StaffShiftResponse> = {}): StaffShiftResponse {
  return {
    id: 's1',
    staffId: 'st1',
    staffName: 'Ama Owusu',
    hospitalId: 'h1',
    shiftDate: '2026-08-17',
    startTime: '08:00',
    endTime: '16:00',
    shiftType: 'MORNING',
    status: 'SCHEDULED',
    crossMidnight: false,
    ...overrides,
  } as StaffShiftResponse;
}

function mockLeave(overrides: Partial<StaffLeaveResponse> = {}): StaffLeaveResponse {
  return {
    id: 'l1',
    staffId: 'st1',
    staffName: 'Ama Owusu',
    leaveType: 'VACATION',
    status: 'PENDING',
    startDate: '2026-09-01',
    endDate: '2026-09-05',
    ...overrides,
  } as StaffLeaveResponse;
}

describe('SchedulingComponent', () => {
  let component: SchedulingComponent;
  let fixture: ComponentFixture<SchedulingComponent>;
  let schedulingSpy: jasmine.SpyObj<StaffSchedulingService>;
  let staffSpy: jasmine.SpyObj<StaffService>;
  let toastSpy: jasmine.SpyObj<ToastService>;

  beforeEach(async () => {
    schedulingSpy = jasmine.createSpyObj('StaffSchedulingService', [
      'createShift',
      'listShifts',
      'listLeaves',
      'bulkScheduleShifts',
      'capabilities',
    ]);
    schedulingSpy.capabilities.and.returnValue(of({ canManageSchedules: true }));
    schedulingSpy.listShifts.and.returnValue(of([mockShift()]));
    schedulingSpy.listLeaves.and.returnValue(
      of([mockLeave(), mockLeave({ id: 'l2', status: 'APPROVED' })]),
    );
    staffSpy = jasmine.createSpyObj('StaffService', ['assignable']);
    staffSpy.assignable.and.returnValue(
      of([
        {
          id: 'st1',
          name: 'Ama Owusu',
          jobTitle: 'Nurse',
          hospitalId: 'h1',
          hospitalName: 'City Hospital',
        } as StaffResponse,
      ]),
    );
    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error']);
    const permissionSpy = jasmine.createSpyObj('PermissionService', ['hasAnyPermission']);
    permissionSpy.hasAnyPermission.and.returnValue(true);

    await TestBed.configureTestingModule({
      imports: [SchedulingComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: StaffSchedulingService, useValue: schedulingSpy },
        { provide: StaffService, useValue: staffSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: PermissionService, useValue: permissionSpy },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(SchedulingComponent);
    component = fixture.componentInstance;
  });

  it('associates the next-day hint with the end time', () => {
    fixture.detectChanges();
    component.openBulkModal();
    fixture.detectChanges();
    const input = fixture.nativeElement.querySelector('#bulk-endTime') as HTMLInputElement;
    const hint = fixture.nativeElement.querySelector('#bulk-endTime-hint') as HTMLElement;
    expect(input.getAttribute('aria-describedby')).toBe(hint.id);
    expect(hint.textContent?.trim()).toBeTruthy();
  });

  it('marks missing fields when the single shift form is submitted empty', () => {
    fixture.detectChanges();
    component.openShiftModal('2026-11-16');
    fixture.detectChanges();
    expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="single-shift-submit"]',
      alsoMarked: ['bulk-staffSearch'],
      sent: schedulingSpy.createShift,
    });
  });

  it('marks the server reason beside a refused shift field', () => {
    fixture.detectChanges();
    component.openShiftModal('2026-11-16');
    component.bulk.staffId = 'st1';
    component.bulk.hospitalId = 'h1';
    schedulingSpy.createShift.and.returnValue(
      throwError(() => fieldErrorsResponse({ shiftDate: 'Choose another date' })),
    );
    fixture.detectChanges();
    component.submitShift();
    fixture.detectChanges();
    expectFieldsMarked(fixture, { 'bulk-startDate': 'Choose another date' });
  });

  it('creates a single shift without calling bulk scheduling and resets the next bulk mode', () => {
    fixture.detectChanges();
    schedulingSpy.createShift.and.returnValue(of(mockShift()));
    component.openShiftModal('2026-11-16');
    component.bulk.staffId = 'st1';
    component.bulk.hospitalId = 'h1';
    component.submitShift();
    expect(schedulingSpy.createShift).toHaveBeenCalledWith(
      jasmine.objectContaining({ shiftDate: '2026-11-16', hospitalId: 'h1' }),
    );
    expect(schedulingSpy.bulkScheduleShifts).not.toHaveBeenCalled();
    expect(component.bulkModalOpen()).toBeFalse();
    component.openBulkModal();
    expect(component.singleShiftMode()).toBeFalse();
  });

  it('r96: without the appointment capability the schedule is read; no shift is added or planned in bulk', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    // The server said this account manages schedules; the hospital says it holds no role there.
    expect(component.canManageSchedules()).toBeTrue();
    expect(component.canPlan()).toBeFalse();
    expect(el.querySelector('.page-actions')).toBeNull();
    const labels = Array.from(el.querySelectorAll('button')).map((b) => b.textContent ?? '');
    expect(labels.some((t) => t.includes('SCHEDULING.ADD_SHIFT'))).toBeFalse();
    expect(labels.some((t) => t.includes('SCHEDULING.BULK_SCHEDULE'))).toBeFalse();

    component.openShiftModal('2026-11-16');
    component.openBulkModal();
    expect(component.bulkModalOpen()).toBeFalse();
    component.submitShift();
    component.submitBulk();
    expect(schedulingSpy.createShift).not.toHaveBeenCalled();
    expect(schedulingSpy.bulkScheduleShifts).not.toHaveBeenCalled();
  });

  it('r96: with the appointment capability the shift actions are offered', () => {
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(component.canPlan()).toBeTrue();
    expect(el.querySelectorAll('.page-actions button').length).toBe(2);
  });

  it('refuses single-shift opening and submission when scheduling capability is absent', () => {
    component.canManageSchedules.set(false);
    component.openShiftModal();
    component.submitShift();
    expect(component.bulkModalOpen()).toBeFalse();
    expect(schedulingSpy.createShift).not.toHaveBeenCalled();
  });

  it('keeps leave reading available when scheduling writes are refused', () => {
    schedulingSpy.capabilities.and.returnValue(of({ canManageSchedules: false }));
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const tabs = el.querySelectorAll<HTMLButtonElement>('.tabs button');
    expect(tabs.length).toBe(2);
    expect(el.querySelector('.page-actions')).toBeNull();
    tabs[1].click();
    fixture.detectChanges();
    expect(component.activeView()).toBe('leaves');
    expect(el.textContent).toContain('Ama Owusu');
  });

  it('marks missing bulk identity, date and weekday fields rather than refusing with a toast alone', () => {
    fixture.detectChanges();
    component.openBulkModal();
    fixture.detectChanges();
    component.submitBulk();
    expectFieldsMarked(fixture, {
      'bulk-staffSearch': 'SCHEDULING.TOAST.IDS_REQUIRED',
    });
    component.bulk.staffId = 'st1';
    component.bulk.hospitalId = 'h1';
    component.submitBulk();
    expectFieldsMarked(fixture, {
      'bulk-startDate': 'SCHEDULING.TOAST.DATE_RANGE_REQUIRED',
      'bulk-endDate': 'SCHEDULING.TOAST.DATE_RANGE_REQUIRED',
    });
    component.bulk.startDate = '2026-11-16';
    component.bulk.endDate = '2026-11-17';
    component.bulk.daysOfWeek = [];
    component.submitBulk();
    expectFieldsMarked(fixture, { 'bulk-daysOfWeek': 'SCHEDULING.TOAST.DOW_REQUIRED' });
    expect(schedulingSpy.bulkScheduleShifts).not.toHaveBeenCalled();
  });

  it('never asks for a pasted hospital UUID: the hospital follows the staff pick (QA D2128)', () => {
    fixture.detectChanges();
    component.openBulkModal();
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const hospital = el.querySelector('#bulk-hospitalId') as HTMLElement;
    expect(hospital.tagName).toBe('DIV');
    expect(hospital.textContent).toContain('SCHEDULING.HOSPITAL_FROM_STAFF');
    expect(el.querySelector('input[placeholder*="UUID"]')).toBeNull();
    expect(el.textContent).not.toContain('PASTE_HOSPITAL_UUID');
  });

  it('marks server field errors in the bulk form as well as the single shift form', () => {
    fixture.detectChanges();
    component.openBulkModal();
    component.bulk.staffId = 'st1';
    component.bulk.hospitalId = 'h1';
    component.bulk.startDate = '2026-11-16';
    component.bulk.endDate = '2026-11-17';
    schedulingSpy.bulkScheduleShifts.and.returnValue(
      throwError(() =>
        fieldErrorsResponse({ endDate: 'Choose a later end date', daysOfWeek: 'Choose weekdays' }),
      ),
    );
    fixture.detectChanges();
    component.submitBulk();
    fixture.detectChanges();
    expectFieldsMarked(fixture, {
      'bulk-endDate': 'Choose a later end date',
      'bulk-daysOfWeek': 'Choose weekdays',
    });
  });

  for (const field of ['staffId', 'hospitalId', 'startDate', 'startTime', 'endTime'] as const) {
    it(`a single shift missing only ${field} is refused without sending a request`, () => {
      fixture.detectChanges();
      component.openShiftModal('2026-11-16');
      Object.assign(component.bulk, {
        staffId: 'st1',
        hospitalId: 'h1',
        startDate: '2026-11-16',
        startTime: '08:00',
        endTime: '16:00',
      });
      component.bulk[field] = '';
      fixture.detectChanges();
      component.submitShift();
      expect(schedulingSpy.createShift).not.toHaveBeenCalled();
      expect(toastSpy.error).toHaveBeenCalled();
      expect(component.bulkModalOpen()).toBeTrue();
    });
  }

  it('equal single-shift times require correction while an overnight shift can be saved', () => {
    fixture.detectChanges();
    component.openShiftModal('2026-11-16');
    Object.assign(component.bulk, {
      staffId: 'st1',
      hospitalId: 'h1',
      startTime: '08:00',
      endTime: '08:00',
    });
    fixture.detectChanges();
    component.submitShift();
    expect(schedulingSpy.createShift).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('SCHEDULING.TOAST.SHIFT_TIME_RANGE');
    component.bulk.endTime = '01:00';
    schedulingSpy.createShift.and.returnValue(of(mockShift({ crossMidnight: true })));
    component.submitShift();
    expect(schedulingSpy.createShift).toHaveBeenCalledWith(
      jasmine.objectContaining({ startTime: '08:00', endTime: '01:00' }),
    );
  });

  it('an in-flight request prevents another submission and closing the form', () => {
    fixture.detectChanges();
    component.openShiftModal('2026-11-16');
    component.bulkSubmitting.set(true);
    component.closeBulkModal();
    component.submitShift();
    component.submitBulk();
    expect(component.bulkModalOpen()).toBeTrue();
    expect(schedulingSpy.createShift).not.toHaveBeenCalled();
    expect(schedulingSpy.bulkScheduleShifts).not.toHaveBeenCalled();
  });

  it('single-shift transport failure preserves the form and uses the local failure message', () => {
    fixture.detectChanges();
    component.openShiftModal('2026-11-16');
    component.bulk.staffId = 'st1';
    component.bulk.hospitalId = 'h1';
    schedulingSpy.createShift.and.returnValue(throwError(() => new Error('offline')));
    component.submitShift();
    expect(toastSpy.error).toHaveBeenCalledWith('SCHEDULING.TOAST.SHIFT_FAILED');
    expect(component.bulkSubmitting()).toBeFalse();
    expect(component.bulkModalOpen()).toBeTrue();
  });

  it('bulk submission refuses each absent identity and range endpoint independently', () => {
    fixture.detectChanges();
    component.openBulkModal();
    fixture.detectChanges();
    const valid = {
      staffId: 'st1',
      hospitalId: 'h1',
      startDate: '2026-11-16',
      endDate: '2026-11-17',
    };
    for (const field of ['staffId', 'hospitalId', 'startDate', 'endDate'] as const) {
      Object.assign(component.bulk, valid);
      component.bulk[field] = '';
      component.submitBulk();
    }
    expect(schedulingSpy.bulkScheduleShifts).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledTimes(4);
  });

  it('staff search handles hospital and department matches when optional job fields are absent', fakeAsync(() => {
    staffSpy.assignable.and.returnValue(
      of([
        { id: 's1', name: 'Awa', hospitalId: 'h1', hospitalName: 'City Hospital' },
        { id: 's2', name: 'Ben', hospitalId: 'h1', departmentName: 'Maternity' },
        { id: 's3', name: 'Other', hospitalId: 'h1' },
      ] as StaffResponse[]),
    );
    fixture.detectChanges();
    component.openBulkModal();
    component.onStaffQueryChange('city');
    tick(230);
    expect(component.staffSuggestions().map((row) => row.id)).toEqual(['s1']);
    component.onStaffQueryChange('maternity');
    tick(230);
    expect(component.staffSuggestions().map((row) => row.id)).toEqual(['s2']);
    component.onStaffQueryChange('  ');
    expect(component.staffSuggestionsOpen()).toBeFalse();
    component.closeSuggestions();
    tick(160);
  }));

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('the week, which scrolls sideways below 900 px, is a named region a keyboard can reach', () => {
    fixture.detectChanges();
    const grid = fixture.nativeElement.querySelector('.week-grid') as HTMLElement;
    expect(grid.getAttribute('tabindex')).toBe('0');
    expect(grid.getAttribute('role')).toBe('region');
    expect(grid.getAttribute('aria-label')).toBe(
      component.isSchedulingAdmin
        ? 'SCHEDULING.WEEKLY_SCHEDULE'
        : 'SCHEDULING.WEEKLY_STAFF_AVAILABILITY',
    );
  });

  it('loads shifts and leaves on init for scheduling admins', () => {
    fixture.detectChanges();
    expect(schedulingSpy.listShifts).toHaveBeenCalled();
    expect(schedulingSpy.listLeaves).toHaveBeenCalled();
    expect(component.shifts().length).toBe(1);
    expect(component.leaves().length).toBe(2);
  });

  it('QA D878: hides bulk planning from a doctor whose planning writes the server refuses', () => {
    schedulingSpy.capabilities.and.returnValue(of({ canManageSchedules: false }));
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(component.canManageSchedules()).toBeFalse();
    expect(el.querySelector('.page-actions .btn-primary')).toBeNull();
    component.openBulkModal();
    expect(component.bulkModalOpen()).toBeFalse();
  });

  it('QA D878: a capability failure hides bulk planning rather than offering a refused write', () => {
    schedulingSpy.capabilities.and.returnValue(throwError(() => new Error('down')));
    fixture.detectChanges();
    expect(component.canManageSchedules()).toBeFalse();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('.page-actions .btn-primary'),
    ).toBeNull();
  });

  it('QA D878: offers bulk planning to an administrator or a department head', () => {
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(schedulingSpy.capabilities).toHaveBeenCalled();
    expect(el.querySelector('.page-actions .btn-primary')).not.toBeNull();
  });

  it('requests a Monday-to-Sunday week range', () => {
    fixture.detectChanges();
    const { start, end } = component.getWeekRange();
    expect(new Date(start + 'T00:00:00').getDay()).toBe(1); // Monday
    expect(new Date(end + 'T00:00:00').getDay()).toBe(0); // Sunday
  });

  it('changeWeek shifts the range and reloads', () => {
    fixture.detectChanges();
    const before = component.getWeekRange().start;
    schedulingSpy.listShifts.calls.reset();
    component.changeWeek(1);
    expect(component.weekOffset()).toBe(1);
    expect(schedulingSpy.listShifts).toHaveBeenCalled();
    const after = component.getWeekRange().start;
    expect(after > before).toBeTrue();
    component.goToCurrentWeek();
    expect(component.weekOffset()).toBe(0);
  });

  it('getShiftsForDay includes cross-midnight shifts on their end date', () => {
    component.shifts.set([
      mockShift({ shiftDate: '2026-08-17' }),
      mockShift({
        id: 's2',
        shiftDate: '2026-08-17',
        shiftEndDate: '2026-08-18',
        crossMidnight: true,
      }),
    ]);
    expect(component.getShiftsForDay('2026-08-17').length).toBe(2);
    expect(component.getShiftsForDay('2026-08-18').length).toBe(1);
    expect(component.getShiftsForDay('2026-08-19').length).toBe(0);
  });

  it('filters leaves by status and exposes pending/approved counts', () => {
    fixture.detectChanges();
    expect(component.filteredLeaves().length).toBe(2);
    component.setLeaveFilter('PENDING');
    expect(component.filteredLeaves().length).toBe(1);
    expect(component.pendingCount).toBe(1);
    expect(component.approvedCount).toBe(1);
  });

  it('day-of-week toggles and presets update the bulk form', () => {
    component.toggleDay('MONDAY');
    expect(component.isDaySelected('MONDAY')).toBeFalse();
    component.toggleDay('MONDAY');
    expect(component.isDaySelected('MONDAY')).toBeTrue();
    component.selectWeekend();
    expect(component.bulk.daysOfWeek).toEqual(['SATURDAY', 'SUNDAY']);
    component.selectAllDays();
    expect(component.bulk.daysOfWeek.length).toBe(7);
    component.selectWeekdays();
    expect(component.bulk.daysOfWeek.length).toBe(5);
  });

  it('submitBulk validates staff, date range, and days of week', () => {
    fixture.detectChanges();
    component.bulk.staffId = '';
    component.submitBulk();
    expect(toastSpy.error).toHaveBeenCalledTimes(1);

    component.bulk.staffId = 'st1';
    component.bulk.hospitalId = 'h1';
    component.bulk.startDate = '';
    component.submitBulk();
    expect(toastSpy.error).toHaveBeenCalledTimes(2);

    component.bulk.startDate = '2026-08-17';
    component.bulk.endDate = '2026-08-21';
    component.bulk.daysOfWeek = [];
    component.submitBulk();
    expect(toastSpy.error).toHaveBeenCalledTimes(3);
    expect(schedulingSpy.bulkScheduleShifts).not.toHaveBeenCalled();
  });

  it('submitBulk reports success and reloads shifts', () => {
    fixture.detectChanges();
    component.bulk.staffId = 'st1';
    component.bulk.hospitalId = 'h1';
    component.bulk.startDate = '2026-08-17';
    component.bulk.endDate = '2026-08-21';
    schedulingSpy.bulkScheduleShifts.and.returnValue(
      of({ totalScheduled: 5, totalSkipped: 1, scheduled: [], skipped: [] } as BulkShiftResult),
    );
    schedulingSpy.listShifts.calls.reset();
    component.submitBulk();
    expect(toastSpy.success).toHaveBeenCalled();
    expect(schedulingSpy.listShifts).toHaveBeenCalled();
    expect(component.bulkSubmitting()).toBeFalse();
  });

  it('submitBulk flags an all-skipped result as an error', () => {
    fixture.detectChanges();
    component.bulk.staffId = 'st1';
    component.bulk.hospitalId = 'h1';
    component.bulk.startDate = '2026-08-17';
    component.bulk.endDate = '2026-08-21';
    schedulingSpy.bulkScheduleShifts.and.returnValue(
      of({ totalScheduled: 0, totalSkipped: 3, scheduled: [], skipped: [] } as BulkShiftResult),
    );
    component.submitBulk();
    expect(toastSpy.error).toHaveBeenCalled();
  });

  it('openBulkModal loads the staff list once', () => {
    component.canManageSchedules.set(true);
    component.openBulkModal();
    expect(staffSpy.assignable).toHaveBeenCalledTimes(1);
    component.closeBulkModal();
    component.openBulkModal();
    expect(staffSpy.assignable).toHaveBeenCalledTimes(1); // cached
  });

  it('staff search debounces and filters the loaded staff', (done) => {
    fixture.detectChanges();
    component.openBulkModal();
    component.onStaffQueryChange('ama');
    setTimeout(() => {
      expect(component.staffSuggestions().length).toBe(1);
      expect(component.staffSuggestionsOpen()).toBeTrue();

      component.onStaffQueryChange('zzz');
      setTimeout(() => {
        expect(component.staffSuggestions().length).toBe(0);
        done();
      }, 300);
    }, 300);
  });

  it('selectStaff fills the bulk form; clearStaff resets it', () => {
    const staff = {
      id: 'st1',
      name: 'Ama Owusu',
      hospitalId: 'h1',
    } as StaffResponse;
    component.selectStaff(staff);
    expect(component.bulk.staffId).toBe('st1');
    expect(component.bulk.hospitalId).toBe('h1');
    component.clearStaff();
    expect(component.bulk.staffId).toBe('');
    expect(component.selectedStaff()).toBeNull();
  });

  it('shows the picked staff member by translated job title, else by role', () => {
    // The chip rendered `jobTitle ?? roleName ?? fallback` raw — MIDWIFE, or
    // ROLE_DOCTOR for a member with no title — while the fallback beside
    // them was translated, and the raw-enum gate excused the whole binding
    // because a `translate` pipe appeared in it.
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      PORTAL: { ENUM: { JOB_TITLE: { MIDWIFE: 'Sage-femme' }, ROLE: { DOCTOR: 'Médecin' } } },
    });
    translate.use('fr');
    fixture.detectChanges();
    component.openBulkModal();
    const chip = () =>
      (fixture.nativeElement.querySelector('.selected-chip .chip-sub')?.textContent ?? '').trim();

    component.selectStaff({
      id: 'st1',
      name: 'Ama Owusu',
      hospitalId: 'h1',
      jobTitle: 'MIDWIFE',
    } as StaffResponse);
    fixture.detectChanges();
    expect(chip()).toBe('Sage-femme');

    component.selectStaff({
      id: 'st2',
      name: 'Kofi Mensah',
      hospitalId: 'h1',
      roleName: 'ROLE_DOCTOR',
    } as StaffResponse);
    fixture.detectChanges();
    expect(chip()).toBe('Médecin');
  });

  it('labels leave requests by translated leave type', () => {
    // formatLeaveType() capitalised the token — "Vacation" on a French screen.
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      PORTAL: { ENUM: { LEAVE_TYPE: { VACATION: 'Congés payés' } } },
    });
    translate.use('fr');
    fixture.detectChanges();
    component.activeView.set('leaves');
    fixture.detectChanges();

    const labels = Array.from(
      fixture.nativeElement.querySelectorAll('.leave-type-label') as NodeListOf<HTMLElement>,
    ).map((el) => (el.textContent ?? '').trim());
    expect(labels).toEqual(['Congés payés', 'Congés payés']);
  });

  it('formats times, ranges, and enum labels', () => {
    expect(formatClockTime('08:30', 'en-US')).toBe('8:30 AM');
    expect(formatClockTime('16:05', 'en-US')).toBe('4:05 PM');
    expect(formatClockTime('00:00', 'en-US')).toBe('12:00 AM');
    expect(component.formatTime(undefined)).toBe('—');
    expect(
      component.formatShiftRange(
        mockShift({ startTime: '18:00', endTime: '01:00', crossMidnight: true }),
      ),
    ).toContain('(+1)');
    expect(component.getInitials('Ama Owusu')).toBe('AO');
    expect(component.getInitials('Cher')).toBe('CH');
    expect(component.getInitials('')).toBe('??');
  });

  it('shows an error toast when shift loading fails', () => {
    schedulingSpy.listShifts.and.returnValue(throwError(() => new Error('boom')));
    fixture.detectChanges();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(component.shifts().length).toBe(0);
    expect(component.shiftsLoading()).toBeFalse();
  });

  describe('QA D348: French and Spanish clock and weekdays', () => {
    afterEach(() => {
      localStorage.removeItem('lang');
      resetStoredLangForTests();
    });

    for (const [lang, monday, eight] of [
      ['fr', 'lun.', '08:00'],
      ['es', 'lun', '08:00'],
    ] as const) {
      it(`shows 24-hour times and ${lang} weekday names`, () => {
        localStorage.setItem('lang', lang);
        resetStoredLangForTests();
        expect(component.formatTime('08:00')).toBe(eight);
        expect(component.formatTime('16:00')).toBe('16:00');
        expect(component.formatTime('18:00')).not.toMatch(/AM|PM/);
        const labels = component.getWeekDays().map((d) => d.label);
        expect(labels[0]).toBe(monday);
        expect(labels.join(' ')).not.toMatch(/Mon|Tue|Wed|Thu|Fri|Sat|Sun/);
      });

      it(`names the bulk-planning weekday chips in ${lang} (QA D2124)`, () => {
        localStorage.setItem('lang', lang);
        resetStoredLangForTests();
        const chips = component.allDays.map((d) => component.dayChipLabel(d));
        expect(chips[0]).toBe(monday);
        expect(chips.join(' ')).not.toMatch(/MON|TUE|WED|THU|FRI|SAT|SUN|Mon|Sun/);
        expect(component.dayChipLabel('SUNDAY', 'long')).toBe(
          lang === 'fr' ? 'dimanche' : 'domingo',
        );
      });
    }

    it('the template names the chips through the locale, never the enum text (QA D2124)', () => {
      localStorage.setItem('lang', 'fr');
      resetStoredLangForTests();
      fixture.detectChanges();
      component.openBulkModal();
      fixture.detectChanges();
      const chips = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLElement>('.dow-chip'),
      );
      expect(chips.length).toBe(7);
      expect(chips.map((c) => c.textContent?.trim()).join(' ')).not.toMatch(/MON|TUE|SUN/);
      expect(chips[0].textContent?.trim()).toBe('lun.');
      expect(chips[0].getAttribute('aria-label')).toBe('lundi');
    });
  });
});
