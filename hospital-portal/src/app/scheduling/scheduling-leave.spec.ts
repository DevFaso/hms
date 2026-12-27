import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';

import { SchedulingComponent } from './scheduling';
import {
  SchedulingCapabilities,
  StaffLeaveResponse,
  StaffSchedulingService,
} from '../services/staff-scheduling.service';
import { StaffService, StaffResponse } from '../services/staff.service';
import { ToastService } from '../core/toast.service';
import { PermissionService } from '../core/permission.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { RoleContextService } from '../core/role-context.service';
import { AuthService } from '../auth/auth.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';
import {
  expectEmptySubmitRefusal,
  expectFieldsMarked,
  fieldErrorsResponse,
} from '../testing/form-refusal-behaviour';

/**
 * The planning listed leave requests with a status badge and no action: nobody could ask for, approve,
 * refuse or cancel a leave from the portal. These specs hold each action to its control, to the answer
 * of the server that offers it (`canDecide`, `canCancel`, `canRequestLeave`), and to a confirmation.
 */
describe('SchedulingComponent: leave requests', () => {
  let fixture: ComponentFixture<SchedulingComponent>;
  let component: SchedulingComponent;
  let scheduling: jasmine.SpyObj<StaffSchedulingService>;
  let staff: jasmine.SpyObj<StaffService>;
  let toast: jasmine.SpyObj<ToastService>;

  const HOSPITAL = 'h1';
  const OWN_STAFF = 'st-me';

  function leave(overrides: Partial<StaffLeaveResponse> = {}): StaffLeaveResponse {
    return {
      id: 'l1',
      staffId: 'st1',
      staffName: 'Ama Owusu',
      hospitalId: HOSPITAL,
      leaveType: 'VACATION',
      status: 'PENDING',
      startDate: '2099-09-01',
      endDate: '2099-09-05',
      requiresCoverage: false,
      ...overrides,
    } as StaffLeaveResponse;
  }

  /**
   * @param planningRole whether the role reads the hospital's planning of leaves (doctor, nurse, administrator)
   * @param capabilities the server's answer for this caller
   * @param ownStaffId the caller's staff record at the hospital, or null for someone who is not staff there
   */
  async function open(
    leaves: StaffLeaveResponse[],
    capabilities: SchedulingCapabilities | 'fails' = {
      canManageSchedules: true,
      canRequestLeave: true,
    },
    planningRole = true,
    ownStaffId: string | null = OWN_STAFF,
  ): Promise<void> {
    scheduling = jasmine.createSpyObj('StaffSchedulingService', [
      'listShifts',
      'listLeaves',
      'capabilities',
      'requestLeave',
      'decideLeave',
      'cancelLeave',
    ]);
    scheduling.capabilities.and.returnValue(
      capabilities === 'fails' ? throwError(() => new Error('down')) : of(capabilities),
    );
    scheduling.listShifts.and.returnValue(of([]));
    scheduling.listLeaves.and.returnValue(of(leaves));
    staff = jasmine.createSpyObj('StaffService', ['assignable']);
    staff.assignable.and.returnValue(
      of([
        { id: 'st2', name: 'Zara Diallo', hospitalId: HOSPITAL, departmentName: 'Maternity' },
        { id: 'st1', name: 'Ama Owusu', hospitalId: HOSPITAL },
        { id: 'st9', name: 'Elsewhere Person', hospitalId: 'h2' },
      ] as StaffResponse[]),
    );
    toast = jasmine.createSpyObj('ToastService', ['success', 'error']);
    const permissions = jasmine.createSpyObj('PermissionService', ['hasAnyPermission']);
    permissions.hasAnyPermission.and.returnValue(planningRole);

    await TestBed.configureTestingModule({
      imports: [SchedulingComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: StaffSchedulingService, useValue: scheduling },
        { provide: StaffService, useValue: staff },
        { provide: ToastService, useValue: toast },
        { provide: PermissionService, useValue: permissions },
        {
          provide: RoleContextService,
          useValue: { effectiveHospitalIdForRequest: () => HOSPITAL },
        },
        {
          provide: AuthService,
          useValue: {
            getUserProfile: () =>
              ownStaffId
                ? {
                    staffId: ownStaffId,
                    staffRecords: [{ hospitalId: HOSPITAL, staffId: ownStaffId }],
                  }
                : { staffRecords: [] },
          },
        },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(SchedulingComponent);
    component = fixture.componentInstance;
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    if (component.showsLeaves()) {
      component.setView('leaves');
      fixture.detectChanges();
    }
  }

  afterEach(() => fixture?.nativeElement.remove());

  const el = (): HTMLElement => fixture.nativeElement as HTMLElement;
  const button = (testId: string): HTMLButtonElement | null =>
    el().querySelector<HTMLButtonElement>(`[data-testid="${testId}"]`);
  const all = (testId: string): HTMLButtonElement[] =>
    Array.from(el().querySelectorAll<HTMLButtonElement>(`[data-testid="${testId}"]`));

  function press(testId: string): void {
    const found = button(testId);
    expect(found).withContext(`${testId} is rendered`).not.toBeNull();
    found?.click();
    fixture.detectChanges();
  }

  describe('deciding', () => {
    it('offers Approve and Refuse only on a request the server lets this reader decide', async () => {
      await open([
        leave({
          id: 'mine-to-decide',
          canDecide: true,
          canCancel: true,
          cancellationKind: 'CANCEL_REQUEST',
        }),
        leave({ id: 'not-mine', staffName: 'Kofi Mensah' }),
        leave({
          id: 'cancel-only',
          staffName: 'Efua Boateng',
          canCancel: true,
          cancellationKind: 'CANCEL_REQUEST',
        }),
      ]);

      expect(all('leave-approve').length).toBe(1);
      expect(all('leave-refuse').length).toBe(1);
      expect(all('leave-cancel').length).toBe(2);
      const cards = el().querySelectorAll('.leave-card');
      expect(cards[1].querySelector('.leave-actions')).toBeNull();
      // The status badge stays on every row.
      expect(el().querySelectorAll('.leave-status-badge').length).toBe(3);
    });

    it('approves after a confirmation, with the note, and shows the row as the server answers it', async () => {
      await open([leave({ canDecide: true, canCancel: true, cancellationKind: 'CANCEL_REQUEST' })]);
      scheduling.decideLeave.and.returnValue(
        of(
          leave({
            status: 'APPROVED',
            canDecide: false,
            canCancel: true,
            cancellationKind: 'CANCEL_APPROVED',
            managerNote: 'Enjoy',
          }),
        ),
      );

      press('leave-approve');
      expect(scheduling.decideLeave).not.toHaveBeenCalled();
      const dialog = el().querySelector('dialog.modal-panel--confirm') as HTMLElement;
      expect(dialog.textContent).toContain('SCHEDULING.LEAVE.CONFIRM.APPROVE_TITLE');
      expect(dialog.textContent).toContain('SCHEDULING.LEAVE.CONFIRM.APPROVE_TEXT');
      expect(dialog.textContent).toContain('Ama Owusu');

      component.leaveActionNote = '  Enjoy  ';
      const shiftReads = scheduling.listShifts.calls.count();
      press('leave-action-confirm');
      // The approval cancelled the shifts the leave holds: the planning is read again.
      expect(scheduling.listShifts.calls.count()).toBe(shiftReads + 1);

      expect(scheduling.decideLeave).toHaveBeenCalledOnceWith('l1', {
        status: 'APPROVED',
        managerNote: 'Enjoy',
      });
      expect(toast.success).toHaveBeenCalledWith('SCHEDULING.LEAVE.TOAST.APPROVED');
      expect(component.leaves()[0].status).toBe('APPROVED');
      expect(el().querySelector('dialog.modal-panel--confirm')).toBeNull();
      expect(button('leave-approve')).toBeNull();
      expect(button('leave-cancel')).not.toBeNull();
    });

    it('refuses after a confirmation; no note sends none', async () => {
      await open([leave({ canDecide: true })]);
      scheduling.decideLeave.and.returnValue(of(leave({ status: 'REJECTED' })));

      press('leave-refuse');
      expect(el().textContent).toContain('SCHEDULING.LEAVE.CONFIRM.REFUSE_TITLE');
      press('leave-action-confirm');

      expect(scheduling.decideLeave).toHaveBeenCalledOnceWith('l1', { status: 'REJECTED' });
      expect(toast.success).toHaveBeenCalledWith('SCHEDULING.LEAVE.TOAST.REFUSED');
      expect(el().querySelector('.leave-actions')).toBeNull();
    });

    it('backing out of the confirmation changes nothing', async () => {
      await open([leave({ canDecide: true, canCancel: true, cancellationKind: 'CANCEL_REQUEST' })]);

      press('leave-refuse');
      component.closeLeaveAction();
      fixture.detectChanges();

      expect(el().querySelector('dialog.modal-panel--confirm')).toBeNull();
      expect(scheduling.decideLeave).not.toHaveBeenCalled();
      expect(scheduling.cancelLeave).not.toHaveBeenCalled();
    });

    it('an action the server did not offer is not asked, whatever calls it', async () => {
      await open([leave()]);

      component.askLeaveAction('APPROVE', component.leaves()[0]);
      component.askLeaveAction('CANCEL_REQUEST', component.leaves()[0]);

      expect(component.leaveAction()).toBeNull();
    });

    it('a refusal of the server is said in its own words, and the list is read again', async () => {
      await open([leave({ canDecide: true })]);
      scheduling.decideLeave.and.returnValue(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 400,
              error: { message: 'Leave request is no longer pending.' },
            }),
        ),
      );
      scheduling.listLeaves.calls.reset();

      press('leave-approve');
      press('leave-action-confirm');

      expect(toast.error).toHaveBeenCalledWith('Leave request is no longer pending.');
      expect(scheduling.listLeaves).toHaveBeenCalledTimes(1);
      expect(component.leaveAction()).toBeNull();
    });

    it('a failure with no reason falls back to the page message', async () => {
      await open([leave({ canCancel: true, cancellationKind: 'CANCEL_REQUEST' })]);
      scheduling.cancelLeave.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 500 })),
      );

      press('leave-cancel');
      press('leave-action-confirm');

      expect(toast.error).toHaveBeenCalledWith('SCHEDULING.LEAVE.TOAST.ACTION_FAILED');
    });
  });

  describe('cancelling', () => {
    it('cancels a pending request after a confirmation, with no word about slots', async () => {
      await open([leave({ canCancel: true, cancellationKind: 'CANCEL_REQUEST' })]);
      scheduling.cancelLeave.and.returnValue(of(leave({ status: 'CANCELLED' })));

      press('leave-cancel');
      const dialog = el().querySelector('dialog.modal-panel--confirm') as HTMLElement;
      expect(dialog.textContent).toContain('SCHEDULING.LEAVE.CONFIRM.CANCEL_REQUEST_TITLE');
      expect(dialog.textContent).not.toContain('SCHEDULING.LEAVE.SLOTS_REOPEN');
      expect(dialog.querySelector('#leave-action-note')).toBeNull();
      press('leave-action-confirm');

      // The state it was shown in goes with it: the server refuses one decided meanwhile.
      expect(scheduling.cancelLeave).toHaveBeenCalledOnceWith('l1', 'PENDING', 'CANCEL_REQUEST');
      expect(toast.success).toHaveBeenCalledWith('SCHEDULING.LEAVE.TOAST.REQUEST_CANCELLED');
      expect(component.leaves()[0].status).toBe('CANCELLED');
    });

    it('cancelling an approved leave says when its slots reopen, before and after', async () => {
      await open([
        leave({ status: 'APPROVED', canCancel: true, cancellationKind: 'CANCEL_APPROVED' }),
      ]);
      scheduling.cancelLeave.and.returnValue(of(leave({ status: 'CANCELLED' })));

      press('leave-cancel');
      const dialog = el().querySelector('dialog.modal-panel--confirm') as HTMLElement;
      expect(dialog.textContent).toContain('SCHEDULING.LEAVE.CONFIRM.CANCEL_APPROVED_TITLE');
      expect(dialog.textContent).toContain('SCHEDULING.LEAVE.SLOTS_REOPEN');
      press('leave-action-confirm');

      expect(toast.success).toHaveBeenCalledWith(
        'SCHEDULING.LEAVE.TOAST.LEAVE_CANCELLED SCHEDULING.LEAVE.SLOTS_REOPEN',
      );
    });

    it('an approved leave under way is ended, as the server says it: not as the PC date would', async () => {
      // Review of #1870: by this PC's date the leave has not started (2099), so the page used to offer
      // « cancel the leave ». The server, on its own date, says it is under way.
      await open([
        leave({
          status: 'APPROVED',
          startDate: '2099-09-01',
          endDate: '2099-09-05',
          canCancel: true,
          cancellationKind: 'END_EARLY',
        }),
      ]);
      // The server keeps it approved and shortens it.
      scheduling.cancelLeave.and.returnValue(
        of(leave({ status: 'APPROVED', startDate: '2099-09-01', endDate: '2099-09-02' })),
      );

      expect(button('leave-cancel')?.textContent).toContain('SCHEDULING.LEAVE.ACTION.END_EARLY');
      press('leave-cancel');
      expect(el().textContent).toContain('SCHEDULING.LEAVE.CONFIRM.END_EARLY_TITLE');
      press('leave-action-confirm');

      // The act confirmed goes with it: the server refuses when it would do another.
      expect(scheduling.cancelLeave).toHaveBeenCalledOnceWith('l1', 'APPROVED', 'END_EARLY');
      expect(toast.success).toHaveBeenCalledWith(
        'SCHEDULING.LEAVE.TOAST.LEAVE_ENDED SCHEDULING.LEAVE.SLOTS_REOPEN',
      );
    });

    it('an approved leave the server says has not started is cancelled, whatever the PC date', async () => {
      // By this PC's date the leave started long ago (2000): the page used to offer « end early ».
      await open([
        leave({
          status: 'APPROVED',
          startDate: '2000-01-01',
          endDate: '2099-01-01',
          canCancel: true,
          cancellationKind: 'CANCEL_APPROVED',
        }),
      ]);
      scheduling.cancelLeave.and.returnValue(of(leave({ status: 'CANCELLED' })));

      expect(button('leave-cancel')?.textContent).toContain(
        'SCHEDULING.LEAVE.ACTION.CANCEL_APPROVED',
      );
      press('leave-cancel');
      expect(el().textContent).toContain('SCHEDULING.LEAVE.CONFIRM.CANCEL_APPROVED_TITLE');
      press('leave-action-confirm');

      expect(scheduling.cancelLeave).toHaveBeenCalledOnceWith('l1', 'APPROVED', 'CANCEL_APPROVED');
    });

    it('a cancellation whose kind the server did not name is not offered, nor asked', async () => {
      // An older server, or a leave it will not cancel: the page does not work the kind out itself.
      await open([leave({ status: 'APPROVED', startDate: '2000-01-01', canCancel: true })]);

      expect(button('leave-cancel')).toBeNull();
      expect(el().querySelector('.leave-actions')).toBeNull();
      component.askLeaveAction('END_EARLY', component.leaves()[0]);
      component.askLeaveAction('CANCEL_APPROVED', component.leaves()[0]);
      expect(component.leaveAction()).toBeNull();
    });

    it('another kind than the one the server named is not asked', async () => {
      await open([
        leave({ status: 'APPROVED', canCancel: true, cancellationKind: 'CANCEL_APPROVED' }),
      ]);

      component.askLeaveAction('END_EARLY', component.leaves()[0]);

      expect(component.leaveAction()).toBeNull();
    });

    it('a kind the server no longer accepts is said in its words, and the list is read again', async () => {
      await open([leave({ status: 'APPROVED', canCancel: true, cancellationKind: 'END_EARLY' })]);
      scheduling.cancelLeave.and.returnValue(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 400,
              error: { message: 'This leave is no longer in the state shown when you confirmed.' },
            }),
        ),
      );
      scheduling.listLeaves.calls.reset();
      // What the server answers now: the leave has not started on its date.
      scheduling.listLeaves.and.returnValue(
        of([leave({ status: 'APPROVED', canCancel: true, cancellationKind: 'CANCEL_APPROVED' })]),
      );

      press('leave-cancel');
      press('leave-action-confirm');
      fixture.detectChanges();

      expect(toast.error).toHaveBeenCalledWith(
        'This leave is no longer in the state shown when you confirmed.',
      );
      expect(scheduling.listLeaves).toHaveBeenCalledTimes(1);
      expect(component.leaveAction()).toBeNull();
      expect(button('leave-cancel')?.textContent).toContain(
        'SCHEDULING.LEAVE.ACTION.CANCEL_APPROVED',
      );
    });

    it('the reopening notice names the slot screen and its command as that screen names them', async () => {
      await open([]);
      const instant = spyOn(component['translate'], 'instant').and.callThrough();

      component.slotsReopenNotice();

      expect(instant).toHaveBeenCalledWith('SCHEDULING.LEAVE.SLOTS_REOPEN', {
        generate: 'SLOT_ADMIN.GENERATE',
        screen: 'SLOT_ADMIN.TITLE',
      });
    });
  });

  describe('requesting', () => {
    it('asks for one’s own leave: whole days, the hospital acted at, no hours', async () => {
      await open([], { canManageSchedules: false, canRequestLeave: true });
      scheduling.requestLeave.and.returnValue(of(leave()));

      press('leave-request-open');
      // Not a planner: the leave is the caller's own, and nobody is picked.
      expect(el().querySelector('#leave-staffId')).toBeNull();
      expect(el().querySelector('.leave-for')).toBeNull();
      expect(staff.assignable).not.toHaveBeenCalled();
      component.leaveForm.startDate = '2099-09-01';
      component.leaveForm.endDate = '2099-09-03';
      component.leaveForm.leaveType = 'TRAINING';
      component.leaveForm.reason = ' Course ';
      scheduling.listLeaves.calls.reset();
      component.submitLeave();
      fixture.detectChanges();

      expect(scheduling.requestLeave).toHaveBeenCalledOnceWith({
        staffId: OWN_STAFF,
        hospitalId: HOSPITAL,
        startDate: '2099-09-01',
        endDate: '2099-09-03',
        leaveType: 'TRAINING',
        requiresCoverage: false,
        reason: 'Course',
      });
      expect(toast.success).toHaveBeenCalledWith('SCHEDULING.LEAVE.TOAST.REQUESTED');
      expect(component.leaveModalOpen()).toBeFalse();
      expect(scheduling.listLeaves).toHaveBeenCalledTimes(1);
    });

    it('a part-day leave sends its hours, and needs both, the end after the start', async () => {
      await open([], { canManageSchedules: false, canRequestLeave: true });
      scheduling.requestLeave.and.returnValue(of(leave()));
      press('leave-request-open');
      component.leaveForm.startDate = '2099-09-01';
      component.leaveForm.endDate = '2099-09-01';
      component.leaveForm.partDay = true;
      fixture.detectChanges();
      expect(el().querySelector('#leave-startTime')).not.toBeNull();

      component.leaveForm.startTime = '14:00';
      component.leaveForm.endTime = '09:00';
      component.submitLeave();
      expect(scheduling.requestLeave).not.toHaveBeenCalled();
      expect(toast.error).toHaveBeenCalledWith('SCHEDULING.LEAVE.TOAST.TIMES_REQUIRED');

      component.leaveForm.endTime = '17:30';
      component.leaveForm.requiresCoverage = true;
      component.submitLeave();
      expect(scheduling.requestLeave).toHaveBeenCalledOnceWith({
        staffId: OWN_STAFF,
        hospitalId: HOSPITAL,
        startDate: '2099-09-01',
        endDate: '2099-09-01',
        leaveType: 'VACATION',
        requiresCoverage: true,
        startTime: '14:00',
        endTime: '17:30',
      });
    });

    it('hours typed and then switched off are not sent', async () => {
      await open([], { canManageSchedules: false, canRequestLeave: true });
      scheduling.requestLeave.and.returnValue(of(leave()));
      press('leave-request-open');
      Object.assign(component.leaveForm, {
        startDate: '2099-09-01',
        endDate: '2099-09-02',
        partDay: false,
        startTime: '08:00',
        endTime: '12:00',
      });

      component.submitLeave();

      const sent = scheduling.requestLeave.calls.mostRecent().args[0];
      expect(sent.startTime).toBeUndefined();
      expect(sent.endTime).toBeUndefined();
    });

    it('marks the missing days rather than refusing with a toast alone', async () => {
      await open([], { canManageSchedules: false, canRequestLeave: true });
      press('leave-request-open');

      expectEmptySubmitRefusal(fixture, {
        button: '[data-testid="leave-request-submit"]',
        sent: scheduling.requestLeave,
      });
    });

    it('a last day before the first is refused on the last day', async () => {
      await open([], { canManageSchedules: false, canRequestLeave: true });
      press('leave-request-open');
      component.leaveForm.startDate = '2099-09-05';
      component.leaveForm.endDate = '2099-09-01';

      component.submitLeave();
      fixture.detectChanges();

      expect(scheduling.requestLeave).not.toHaveBeenCalled();
      expect(toast.error).toHaveBeenCalledWith('SCHEDULING.LEAVE.TOAST.DATES_ORDER');
      expect(el().querySelector('#leave-endDate')?.getAttribute('aria-invalid')).toBe('true');
    });

    it('a planner asks for a member of staff of the hospital acted at', async () => {
      await open([]);
      scheduling.requestLeave.and.returnValue(of(leave()));
      press('leave-request-open');

      // A planner who is staff too chooses; it starts on themselves.
      expect(component.leaveFor()).toBe('self');
      const radios = el().querySelectorAll<HTMLInputElement>('.leave-for input[type="radio"]');
      expect(radios.length).toBe(2);
      radios[1].click();
      fixture.detectChanges();

      const options = Array.from(
        el().querySelectorAll<HTMLOptionElement>('#leave-staffId option'),
      ).map((o) => o.value);
      // Sorted by name; the other hospital's staff are not offered.
      expect(options).toEqual(['', 'st1', 'st2']);

      component.leaveForm.startDate = '2099-09-01';
      component.leaveForm.endDate = '2099-09-02';
      component.submitLeave();
      expect(scheduling.requestLeave).not.toHaveBeenCalled();
      expect(toast.error).toHaveBeenCalledWith('SCHEDULING.LEAVE.TOAST.STAFF_REQUIRED');

      component.leaveForm.staffId = 'st2';
      component.submitLeave();
      expect(scheduling.requestLeave.calls.mostRecent().args[0]).toEqual(
        jasmine.objectContaining({ staffId: 'st2', hospitalId: HOSPITAL }),
      );
    });

    it('an administrator who is not staff asks for others only', async () => {
      await open([], { canManageSchedules: true, canRequestLeave: true }, true, null);
      press('leave-request-open');

      expect(component.leaveFor()).toBe('other');
      expect(el().querySelector('.leave-for')).toBeNull();
      expect(el().querySelector('#leave-staffId')).not.toBeNull();
    });

    it('the server’s reason is shown beside the field it names, and the form stays open', async () => {
      await open([], { canManageSchedules: false, canRequestLeave: true });
      scheduling.requestLeave.and.returnValue(
        throwError(() => fieldErrorsResponse({ startDate: 'Must be today or later' })),
      );
      press('leave-request-open');
      component.leaveForm.startDate = '2099-09-01';
      component.leaveForm.endDate = '2099-09-02';

      component.submitLeave();
      fixture.detectChanges();

      expectFieldsMarked(fixture, { 'leave-startDate': 'Must be today or later' });
      expect(component.leaveModalOpen()).toBeTrue();
      expect(component.leaveSubmitting()).toBeFalse();
    });

    it('a transport failure keeps the form and says the request was not sent', async () => {
      await open([], { canManageSchedules: false, canRequestLeave: true });
      scheduling.requestLeave.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 0 })),
      );
      press('leave-request-open');
      component.leaveForm.startDate = '2099-09-01';
      component.leaveForm.endDate = '2099-09-02';

      component.submitLeave();

      expect(toast.error).toHaveBeenCalledWith('SCHEDULING.LEAVE.TOAST.REQUEST_FAILED');
      expect(component.leaveModalOpen()).toBeTrue();
    });
  });

  describe('who is offered what', () => {
    it('a reader the server lets ask for nothing (a platform administrator) sees no « Request leave »', async () => {
      await open([leave()], { canManageSchedules: false, canRequestLeave: false });

      expect(button('leave-request-open')).toBeNull();
      component.openLeaveModal();
      expect(component.leaveModalOpen()).toBeFalse();
      // The requests are still read.
      expect(el().textContent).toContain('Ama Owusu');
    });

    it('an answer of an older server (no canRequestLeave) offers nothing', async () => {
      await open([leave()], { canManageSchedules: true });

      expect(button('leave-request-open')).toBeNull();
    });

    it('the desk and the laboratory see their own requests, and ask for their own leave', async () => {
      await open(
        [leave({ staffId: OWN_STAFF, canCancel: true, cancellationKind: 'CANCEL_REQUEST' })],
        {
          canManageSchedules: false,
          canRequestLeave: true,
        },
        false,
      );

      expect(scheduling.listLeaves).toHaveBeenCalledOnceWith({ staffId: OWN_STAFF });
      const tabs = el().querySelectorAll('.tabs button');
      expect(tabs.length).toBe(2);
      expect(tabs[1].textContent).toContain('SCHEDULING.LEAVE.MY_REQUESTS');
      expect(button('leave-request-open')).not.toBeNull();
      expect(button('leave-cancel')).not.toBeNull();
      // The hospital's summary of leaves stays the planners'.
      expect(el().querySelector('.pending-card')).toBeNull();
    });

    it('a role the server lets ask for nothing keeps the page it had: the week, no leave tab', async () => {
      await open([], { canManageSchedules: false, canRequestLeave: false }, false);

      expect(el().querySelector('.tabs')).toBeNull();
      expect(scheduling.listLeaves).not.toHaveBeenCalled();
      expect(el().querySelector('.schedule-section')).not.toBeNull();
    });

    it('a capability failure offers no leave action and no leave tab to the desk', async () => {
      await open([], 'fails', false);

      expect(component.canRequestLeave()).toBeFalse();
      expect(el().querySelector('.tabs')).toBeNull();
      expect(scheduling.listLeaves).not.toHaveBeenCalled();
    });
  });
});
