import { refusalReason } from '../shared/refusal-reason';
import { Subscription } from 'rxjs';
import { SlotInventoryService } from '../services/slot-inventory.service';
import { OVERBOOK_REASON_FIELD, isOffSlot, refusesForOverbookReason } from './published-slot';
import { focusFirstInvalid, refuseFields } from '../shared/forms/invalid-fields';
import { StaffService, StaffResponse, isClinicalProvider } from '../services/staff.service';
import { DialogFocusDirective } from '../shared/a11y/dialog-focus.directive';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import {
  Component,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import {
  AppointmentService,
  AppointmentResponse,
  AppointmentUpsertRequest,
  AppointmentStatus,
} from '../services/appointment.service';
import { ToastService } from '../core/toast.service';
import { PermissionService } from '../core/permission.service';
import { AuthService } from '../auth/auth.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { serverDateOrInstant } from '../shared/date-utils';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';

/** Roles permitted to update appointment status (confirm / complete / no-show). */
const STATUS_UPDATE_ROLES: readonly string[] = [
  'ROLE_DOCTOR',
  'ROLE_NURSE',
  'ROLE_MIDWIFE',
  'ROLE_RECEPTIONIST',
  'ROLE_STAFF',
  'ROLE_HOSPITAL_ADMIN',
  'ROLE_ADMIN',
  'ROLE_SUPER_ADMIN',
];

/**
 * Roles that can check a patient in from this page.
 *
 * <p>Must stay a subset of what the backend's {@code POST /reception/check-in}
 * accepts — this list only decides whether the button is drawn.
 */
const CHECK_IN_ROLES: readonly string[] = [
  'ROLE_RECEPTIONIST',
  'ROLE_HOSPITAL_ADMIN',
  'ROLE_SUPER_ADMIN',
];

/**
 * Statuses a patient can be checked in from. Mirrors the guard in
 * {@code ReceptionServiceImpl.checkInPatient}, which rejects anything else
 * with an IllegalStateException — drawing the button for a status the API
 * refuses would just move the failure one click later.
 */
const CHECK_IN_ELIGIBLE: readonly AppointmentStatus[] = ['SCHEDULED', 'CONFIRMED'];

/** Every field the reschedule form may refuse. */
const RESCHEDULE_FIELDS = ['reschedDate', 'reschedStart'];

import { CheckinDialogComponent } from '../reception/checkin-dialog/checkin-dialog.component';
import type { ReceptionQueueItem } from '../reception/reception.service';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { LocalDayService } from '../shared/local-day.service';
import { TimeFieldDirective } from '../shared/forms/time-field.directive';
import { isRecordAbsent } from '../shared/load-failure';
@Component({
  selector: 'app-appointment-detail',
  standalone: true,
  imports: [
    TimeFieldDirective,
    DateFieldDirective,
    CheckinDialogComponent,
    DateTimePipe,
    SubmitGuardDirective,
    DialogFocusDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    RouterLink,
    TranslateModule,
    EnumLabelPipe,
  ],
  templateUrl: './appointment-detail.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './appointment-detail.scss',
})
export class AppointmentDetailComponent implements OnInit {
  /** QA R101-14: a newly typed day is today or later, said at the field (not only on confirming). */
  private readonly clock = inject(LocalDayService);
  get today(): string {
    return this.clock.today();
  }
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly appointmentService = inject(AppointmentService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  protected readonly permissions = inject(PermissionService);
  private readonly auth = inject(AuthService);
  readonly capabilities = inject(ActingCapabilitiesService);
  canOpenPatient(): boolean {
    return this.permissions.hasPermission('View Patient Records');
  }
  private readonly staffService = inject(StaffService);
  private readonly slots = inject(SlotInventoryService);

  /**
   * QA D1018 / D923: the reschedule can move the visit to another clinician,
   * department or reason, not only another time. The hospital's clinicians,
   * read when the dialog opens.
   */
  readonly rescheduleStaffOptions = signal<StaffResponse[]>([]);
  rescheduleStaffId = '';
  rescheduleDepartmentId = '';
  rescheduleReason = '';

  /** The departments of the hospital's clinicians (the booking form's list). */
  rescheduleDepartments(): { id: string; name: string }[] {
    const seen = new Map<string, string>();
    for (const s of this.rescheduleStaffOptions()) {
      if (s.departmentId && !seen.has(s.departmentId)) {
        seen.set(s.departmentId, s.departmentName || s.departmentId);
      }
    }
    const appt = this.appointment();
    if (appt?.departmentId && !seen.has(appt.departmentId)) {
      seen.set(appt.departmentId, appt.departmentName || appt.departmentId);
    }
    return Array.from(seen.entries()).map(([id, name]) => ({ id, name }));
  }

  /** Whether the booked clinician is in the loaded list (else it is offered on its own). */
  hasRescheduleStaff(staffId: string): boolean {
    return this.rescheduleStaffOptions().some((s) => s.id === staffId);
  }

  /** A clinician picked: the visit follows them to their department. */
  onRescheduleStaffChange(staffId: string): void {
    this.rescheduleStaffId = staffId;
    this.checkRescheduleSlot();
    const picked = this.rescheduleStaffOptions().find((s) => s.id === staffId);
    if (picked?.departmentId) this.rescheduleDepartmentId = picked.departmentId;
  }

  appointment = signal<AppointmentResponse | null>(null);
  loading = signal(true);
  saving = signal(false);
  /** QA D1415: the appointment being checked in through the dialog. */
  checkinItem = signal<ReceptionQueueItem | null>(null);
  cancelling = signal(false);

  // Reschedule modal
  showReschedule = signal(false);
  /** QA D1429: the new time is not a published free slot, so the dialog asks why. */
  rescheduleOffSlot = signal(false);
  /** QA D1474: why the time typed cannot be booked at all, told at once, before any reason is asked. */
  rescheduleTimeRefusal = signal<string | null>(null);
  /** QA R115-P3-06: the slot at the chosen time was closed, and why, in the server's words. */
  rescheduleClosedSlotNotice = signal<string | null>(null);
  /**
   * QA R115-P3-06: the time check answered for the choice on screen, so the dialog can say whether its slot was
   * closed. Until it has (on its way, or failed) the reason is neither asked nor sent, and the server's refusal
   * says why it is needed.
   */
  private readonly rescheduleTimeCheckRead = signal(false);
  private readonly rescheduleReasonAskedByServer = signal(false);

  /** QA D1429 / R115-P3-06: the overbooking reason is asked once the desk can be told what it overbooks. */
  rescheduleNeedsOverbookReason(): boolean {
    if (!this.rescheduleOffSlot() || this.rescheduleTimeRefusal()) return false;
    return this.rescheduleTimeCheckRead() || this.rescheduleReasonAskedByServer();
  }
  private rescheduleTimeRead?: Subscription;
  rescheduleOverbookReason = '';
  /** The latest read only: an older answer never decides for a time since changed. */
  private rescheduleSlotRead?: Subscription;
  rescheduleDate = '';
  rescheduleStart = '';
  rescheduleNotes = '';

  // Cancel confirm modal
  showCancelConfirm = signal(false);

  private appointmentId = '';

  get currentUserRoles(): string[] {
    return this.auth.getUserProfile()?.roles ?? [];
  }

  get canCancel(): boolean {
    if (!this.capabilities.canWrite('appointmentWrite')) return false;
    const appt = this.appointment();
    if (!appt) return false;
    const cancellableStatuses: AppointmentStatus[] = ['SCHEDULED', 'CONFIRMED', 'PENDING'];
    return cancellableStatuses.includes(appt.status);
  }

  get canReschedule(): boolean {
    if (!this.capabilities.canWrite('appointmentWrite')) return false;
    const appt = this.appointment();
    if (!appt) return false;
    const reschedulableStatuses: AppointmentStatus[] = ['SCHEDULED', 'CONFIRMED', 'PENDING'];
    return reschedulableStatuses.includes(appt.status);
  }

  get canUpdateStatus(): boolean {
    return (
      this.capabilities.canWrite('appointmentWrite') &&
      STATUS_UPDATE_ROLES.some((r) => this.currentUserRoles.includes(r))
    );
  }

  get canCheckIn(): boolean {
    if (!this.capabilities.canWrite('appointmentWrite')) return false;
    const appt = this.appointment();
    if (!appt) return false;
    return (
      CHECK_IN_ELIGIBLE.includes(appt.status) &&
      CHECK_IN_ROLES.some((r) => this.currentUserRoles.includes(r))
    );
  }

  /**
   * QA D788: a CHECKED_IN appointment has an open visit (check-in opens it),
   * and that visit's check-out completes the appointment. Completing it by
   * hand is offered only where no visit was opened at check-in; the API
   * refuses it too while a linked visit is not checked out.
   */
  get canComplete(): boolean {
    if (!this.capabilities.canWrite('appointmentWrite')) return false;
    const status = this.appointment()?.status;
    return status === 'CONFIRMED' || status === 'IN_PROGRESS';
  }

  /** True once the current date/time is at or past the appointment's start time. */
  get hasAppointmentStarted(): boolean {
    const appt = this.appointment();
    if (!appt) return false;
    const start = new Date(`${appt.appointmentDate}T${appt.startTime}`);
    return new Date() >= start;
  }

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id');
    if (!id) {
      void this.router.navigate(['/appointments']);
      return;
    }
    this.appointmentId = id;
    this.loadAppointment(id);
  }

  /** QA r121 S-1: the appointment could not be read; it is not said to be missing. */
  readonly loadFailed = signal(false);

  retryLoad(): void {
    this.loadAppointment(this.appointmentId);
  }

  loadAppointment(id: string): void {
    this.loading.set(true);
    this.loadFailed.set(false);
    this.appointmentService.getById(id).subscribe({
      next: (appt) => {
        this.appointment.set(appt);
        this.loading.set(false);
      },
      error: (err: unknown) => {
        this.loading.set(false);
        if (!isRecordAbsent(err)) {
          // QA r121 S-1: a dropped connection or a server error is not "not found": stay and offer to retry.
          // The copy read earlier goes: after a check-in whose refresh failed, its status and its
          // actions are no longer the appointment's.
          this.appointment.set(null);
          this.loadFailed.set(true);
          return;
        }
        this.toast.error(this.translate.instant('APPOINTMENTS.NOT_FOUND'));
        void this.router.navigate(['/appointments']);
      },
    });
  }

  getStatusClass(status: AppointmentStatus): string {
    const map: Record<AppointmentStatus, string> = {
      SCHEDULED: 'status-scheduled',
      CONFIRMED: 'status-confirmed',
      CHECKED_IN: 'status-checked-in',
      IN_PROGRESS: 'status-in-progress',
      COMPLETED: 'status-completed',
      CANCELLED: 'status-cancelled',
      RESCHEDULED: 'status-rescheduled',
      NO_SHOW: 'status-no-show',
      FAILED: 'status-failed',
      PENDING: 'status-requested',
      UNKNOWN: '',
    };
    return map[status] ?? '';
  }

  // ─── Reschedule ─────────────────────────────────────────────────────────────

  openReschedule(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    const appt = this.appointment();
    if (!appt) return;
    this.rescheduleDate = appt.appointmentDate;
    this.rescheduleStart = appt.startTime;
    this.rescheduleNotes = appt.notes ?? '';
    this.rescheduleStaffId = appt.staffId;
    this.rescheduleDepartmentId = appt.departmentId ?? '';
    this.rescheduleReason = appt.reason ?? '';
    this.rescheduleOverbookReason = '';
    this.stopRescheduleReads();
    this.rescheduleOffSlot.set(false);
    this.rescheduleTimeRefusal.set(null);
    this.rescheduleClosedSlotNotice.set(null);
    this.rescheduleTimeCheckRead.set(false);
    this.rescheduleReasonAskedByServer.set(false);
    this.showReschedule.set(true);
    if (appt.hospitalId) {
      this.staffService.list(appt.hospitalId).subscribe({
        next: (list) => this.rescheduleStaffOptions.set(list.filter(isClinicalProvider)),
        // The dialog still moves the time with the booked clinician.
        error: () => this.rescheduleStaffOptions.set([]),
      });
    }
  }

  /** The checks still on their way are of a choice, or of a moment, already left behind. */
  private stopRescheduleReads(): void {
    this.rescheduleTimeRead?.unsubscribe();
    this.rescheduleSlotRead?.unsubscribe();
  }

  closeReschedule(): void {
    this.stopRescheduleReads();
    this.showReschedule.set(false);
  }

  /** The clinician, day and time on screen in the dialog. */
  private rescheduleChoice(): string {
    return `${this.rescheduleStaffId ?? ''}|${this.rescheduleDate ?? ''}|${this.rescheduleStart?.slice(0, 5) ?? ''}`;
  }

  /** The dialog's clinician, date or time changed: is it a published free slot? Unmoved asks nothing. */
  checkRescheduleSlot(): void {
    const appt = this.appointment();
    const unmoved =
      !appt ||
      (this.rescheduleDate === appt.appointmentDate &&
        this.rescheduleStart?.slice(0, 5) === appt.startTime?.slice(0, 5) &&
        this.rescheduleStaffId === appt.staffId);
    this.rescheduleTimeRead?.unsubscribe();
    this.rescheduleTimeRefusal.set(null);
    this.rescheduleClosedSlotNotice.set(null);
    this.rescheduleTimeCheckRead.set(false);
    this.rescheduleReasonAskedByServer.set(false);
    // Review of #1752: a reason belongs to the choice it was asked about; a new clinician, day or time starts
    // without one, so it never overbooks a slot whose closure was not shown.
    this.rescheduleOverbookReason = '';
    if (unmoved) {
      this.rescheduleSlotRead?.unsubscribe();
      this.rescheduleOffSlot.set(false);
      return;
    }
    if (this.rescheduleStaffId && this.rescheduleDate && this.rescheduleStart) {
      // Only the desk's warning: the server decides at the move, so a failed read says nothing.
      this.rescheduleTimeRead = this.appointmentService
        .bookingTimeCheck(
          this.rescheduleStaffId,
          this.rescheduleDate,
          this.rescheduleStart,
          appt.id,
        )
        .subscribe({
          next: (answer) => {
            this.rescheduleTimeRefusal.set(answer?.refusal ?? null);
            this.rescheduleClosedSlotNotice.set(answer?.closedSlotNotice ?? null);
            this.rescheduleTimeCheckRead.set(true);
          },
          error: () => {
            this.rescheduleTimeRefusal.set(null);
            this.rescheduleTimeCheckRead.set(false);
          },
        });
    }
    this.rescheduleSlotRead?.unsubscribe();
    this.rescheduleSlotRead = isOffSlot(
      this.slots,
      this.rescheduleStaffId,
      this.rescheduleDate,
      this.rescheduleStart,
    ).subscribe((off) => this.rescheduleOffSlot.set(off));
  }

  submitReschedule(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    const appt = this.appointment();
    if (!appt || !this.rescheduleDate || !this.rescheduleStart) {
      // QA D1072: the missing field is marked and focused.
      refuseFields(
        this.host.nativeElement,
        [
          !this.rescheduleDate ? 'reschedDate' : null,
          !this.rescheduleStart ? 'reschedStart' : null,
        ].filter((id): id is string => id !== null),
        RESCHEDULE_FIELDS,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.error(this.translate.instant('APPOINTMENTS.REQUIRED_FIELDS'));
      return;
    }

    // #948 review: the date input's value is that local day, compared with local midnight.
    const selectedDate = serverDateOrInstant(this.rescheduleDate);
    const today = new Date();
    today.setHours(0, 0, 0, 0);
    if (selectedDate < today) {
      // QA D1306 (round 28): the date is marked, not only a toast.
      const message = this.translate.instant('APPOINTMENTS.DATE_IN_PAST');
      refuseFields(this.host.nativeElement, ['reschedDate'], RESCHEDULE_FIELDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], RESCHEDULE_FIELDS, '');

    this.saving.set(true);
    const sentChoice = this.rescheduleChoice();
    const req: AppointmentUpsertRequest = {
      appointmentDate: this.rescheduleDate,
      startTime: this.rescheduleStart,
      // QA D1060: no end time; the server sets it from the slot rules.
      // SCHEDULED, not RESCHEDULED. A moved appointment is a LIVE appointment
      // at a new time — the patient is expected to turn up and be checked in.
      // Writing RESCHEDULED here stranded it: every consumer treats that
      // status as terminal, so the detail page drew no action buttons, the
      // reception queue drew no check-in icon, and the backend's
      // checkInPatient rejected it outright. The appointment kept its date
      // and lost every way to act on it. The backend's own transition map
      // already says RESCHEDULED -> {SCHEDULED, CONFIRMED, CANCELLED}, i.e.
      // it was always meant to be passed through, and nothing passed it.
      //
      // Landing on SCHEDULED rather than keeping CONFIRMED is deliberate: the
      // patient confirmed a DIFFERENT time, so that confirmation no longer
      // means anything and should be asked for again.
      status: 'SCHEDULED',
      patientId: appt.patientId,
      // QA D1018: what the desk chose in the dialog, the booked values otherwise.
      staffId: this.rescheduleStaffId || appt.staffId,
      hospitalId: appt.hospitalId,
      departmentId: this.rescheduleDepartmentId || appt.departmentId || undefined,
      reason: this.rescheduleReason.trim() || appt.reason,
      notes: this.rescheduleNotes || appt.notes || undefined,
      // Review of #1752: sent only while its field is on screen; never one left behind a hidden field.
      overbookReason: this.rescheduleNeedsOverbookReason()
        ? this.rescheduleOverbookReason.trim() || undefined
        : undefined,
    };
    this.appointmentService.update(this.appointmentId, req).subscribe({
      next: (updated) => {
        this.appointment.set(updated);
        this.toast.success(this.translate.instant('APPOINTMENTS.RESCHEDULED'));
        this.showReschedule.set(false);
        this.saving.set(false);
      },
      error: (err) => {
        // QA D1429: the field opens on the refusal, marked and focused.
        // Review of #1752: only for the clinician, day and time that were sent; a refusal that comes back after
        // the choice changed is said (the toast below) and opens nothing for the new one.
        if (refusesForOverbookReason(err) && this.rescheduleChoice() === sentChoice) {
          // Follow-up to #1752: the server judged this very choice, and only its reason is missing: a refusal read
          // earlier (an overlap since cleared) no longer hides the field, and no earlier check brings it back.
          this.stopRescheduleReads();
          this.rescheduleTimeRefusal.set(null);
          this.rescheduleOffSlot.set(true);
          this.rescheduleReasonAskedByServer.set(true);
          // QA R115-P3-06: the server's own words under the field: a slot closed by hand is said so, with why.
          const message =
            refusalReason(err) ?? this.translate.instant('APPOINTMENTS.OVERBOOK_HINT');
          setTimeout(() =>
            refuseFields(
              this.host.nativeElement,
              [OVERBOOK_REASON_FIELD],
              [OVERBOOK_REASON_FIELD],
              message,
            ),
          );
        }
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('APPOINTMENTS.RESCHEDULE_FAILED'),
        );
        this.saving.set(false);
      },
    });
  }

  // ─── Cancel ─────────────────────────────────────────────────────────────────

  /**
   * QA D1126 / D1132 (round 20): the visit is dropped (cancelled, or marked a
   * no-show) only with a reason, which the server requires and keeps. One
   * dialog serves both; the confirm button is never silently disabled for a
   * blank reason, it says why on click (the D1089 rule).
   */
  readonly dropAction = signal<'CANCEL' | 'NO_SHOW'>('CANCEL');
  dropReason = '';
  readonly dropReasonError = signal(false);
  readonly dropReasonMax = 500;

  openCancelConfirm(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.openDropDialog('CANCEL');
  }

  private openDropDialog(action: 'CANCEL' | 'NO_SHOW'): void {
    this.dropAction.set(action);
    this.dropReason = '';
    this.dropReasonError.set(false);
    this.showCancelConfirm.set(true);
  }

  closeCancelConfirm(): void {
    this.showCancelConfirm.set(false);
  }

  executeCancel(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    const reason = this.dropReason.trim();
    if (!reason) {
      this.dropReasonError.set(true);
      // QA D1326: the template marks it (aria-invalid + message); focus goes there.
      focusFirstInvalid(this.host.nativeElement, ['dropReason']);
      return;
    }
    this.dropReasonError.set(false);
    const action = this.dropAction();
    this.cancelling.set(true);
    this.appointmentService.updateStatus(this.appointmentId, action, reason).subscribe({
      next: (updated) => {
        this.appointment.set(updated);
        this.toast.success(
          this.translate.instant(
            action === 'CANCEL' ? 'APPOINTMENTS.CANCEL_SUCCESS' : 'APPOINTMENTS.STATUS_UPDATED',
          ),
        );
        this.showCancelConfirm.set(false);
        this.cancelling.set(false);
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('APPOINTMENTS.CANCEL_FAILED'),
        );
        this.cancelling.set(false);
      },
    });
  }

  // ─── Quick status actions ────────────────────────────────────────────────────

  markAsConfirmed(): void {
    this.updateStatus('CONFIRM');
  }

  markAsCompleted(): void {
    this.updateStatus('COMPLETE');
  }

  markAsNoShow(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    // QA D1132: a no-show drops the visit too, so it asks for the reason.
    this.openDropDialog('NO_SHOW');
  }

  /**
   * Put a legacy RESCHEDULED appointment back into play.
   *
   * <p>Reschedule now lands on SCHEDULED directly, so this only exists for
   * rows written before that fix. Without it those appointments have a date,
   * a time, an expected patient, and no action anywhere that can move them
   * on.
   */
  markAsScheduled(): void {
    this.updateStatus('SCHEDULE');
  }

  private updateStatus(action: string): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.saving.set(true);
    this.appointmentService.updateStatus(this.appointmentId, action).subscribe({
      next: (updated) => {
        this.appointment.set(updated);
        this.toast.success(this.translate.instant('APPOINTMENTS.STATUS_UPDATED'));
        this.saving.set(false);
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('APPOINTMENTS.STATUS_UPDATE_FAILED'),
        );
        this.saving.set(false);
      },
    });
  }

  goBack(): void {
    void this.router.navigate(['/appointments']);
  }

  /**
   * Check the patient in.
   *
   * <p>This used to be {@code router.navigate(['/reception'])} and nothing
   * else — a button sitting in the same action bar as Confirm, Complete and
   * No Show, all of which call the API, that silently changed nothing. It did
   * not even pass the appointment id, so reception could not pre-select the
   * patient either.
   *
   * <p>What it has to do is real work, because check-in is what creates the
   * {@code Encounter(ARRIVED)} that the Patient Tracker board is built from.
   * No check-in, no encounter, and the board stays empty however many times
   * somebody presses the button.
   */
  checkIn(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    const appt = this.appointment();
    if (!appt || this.saving()) return;
    // QA D1415: the desk confirms the identity itself, in the same dialog as the
    // queue: the server requires that attestation, and nothing here may assume it.
    this.checkinItem.set({
      appointmentId: this.appointmentId,
      patientId: appt.patientId,
      patientName: appt.patientName,
      mrn: null,
      dateOfBirth: null,
      appointmentTime: appt.startTime ?? null,
      providerName: appt.staffName ?? null,
      departmentName: appt.departmentName ?? null,
      appointmentReason: appt.reason ?? null,
      status: appt.status,
      waitMinutes: 0,
      encounterId: null,
      hasInsuranceIssue: false,
      hasOutstandingBalance: false,
    } as ReceptionQueueItem);
  }

  /** Re-read rather than patch: check-in also stamps checkedInAt and creates the encounter. */
  onCheckedIn(): void {
    this.checkinItem.set(null);
    this.loadAppointment(this.appointmentId);
  }

  /** Open the Reception cockpit — for the co-pay, insurance and consent steps. */
  goToReception(): void {
    void this.router.navigate(['/reception']);
  }
}
