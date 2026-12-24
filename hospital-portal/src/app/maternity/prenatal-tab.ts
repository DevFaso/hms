import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { refuseFields } from '../shared/forms/invalid-fields';
import { refusesForOverbookReason } from '../appointments/published-slot';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import {
  ElementRef,
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  OnInit,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';

import {
  PrenatalService,
  PrenatalAppointmentSummary,
  PrenatalScheduleRequest,
  PrenatalScheduleResponse,
  PrenatalVisitRecommendation,
} from '../services/prenatal.service';
import { PatientResponse } from '../services/patient.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { isFrontDeskOnly } from '../patients/patient-chart/chart-access';
import { ToastService } from '../core/toast.service';
import { injectLateAnswers } from './late-answers';
import { refusalReason } from '../shared/refusal-reason';
import { localDateString, serverLocalDate } from '../shared/date-utils';
import { earliestPlausibleLmp, isDelivered } from './pregnancy-dates';
import { MaternityService } from '../services/maternity.service';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { ClockTimePipe } from '../shared/pipes/clock-time.pipe';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { missingRequiredMessage } from '../shared/required-fields';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { LocalDayService } from '../shared/local-day.service';
import { TimeFieldDirective } from '../shared/forms/time-field.directive';
import { injectUnreadableNumberCheck } from '../shared/forms/number-entry';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';
/**
 * QA D1273 (round 26): the statuses a prenatal visit can be moved from — the
 * ones the server's state machine lets a reschedule leave
 * (AppointmentServiceImpl.VALID_TRANSITIONS, through
 * PrenatalSchedulingServiceImpl.rescheduledStatus: a missed visit leaves
 * through RESCHEDULED). A completed, cancelled, checked-in or running visit
 * cannot be moved.
 */
const RESCHEDULABLE = new Set([
  'PENDING',
  'SCHEDULED',
  'CONFIRMED',
  'RESCHEDULED',
  'NO_SHOW',
  'FAILED',
]);
/** A reminder is for a visit still to come (the server refuses a past date). */
const REMINDABLE = new Set(['PENDING', 'SCHEDULED', 'CONFIRMED', 'RESCHEDULED']);

@Component({
  selector: 'app-prenatal-tab',
  standalone: true,
  imports: [
    NumberEntryDirective,
    TimeFieldDirective,
    DateFieldDirective,
    DateTimePipe,
    SubmitGuardDirective,
    ModalDialogDirective,
    ClockTimePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    PatientPickerComponent,
    EnumLabelPipe,
    RouterLink,
  ],
  templateUrl: './prenatal-tab.html',
  styleUrl: './maternity.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PrenatalTabComponent implements OnInit {
  /** Refuses a number field holding text the browser cannot read (shared/forms/number-entry.ts). */
  private readonly refuseUnreadableNumbers = injectUnreadableNumberCheck();
  private readonly prenatalService = inject(PrenatalService);
  private readonly maternalHistory = inject(MaternityService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  /**
   * r96: a platform administrator holding no role at the hospital reads the visit plan (the
   * calculation creates nothing); moving a visit and sending a reminder need a role held there.
   */
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  protected hospitalId: string | null = null;

  /** RCPT-CLIN: the desk books by the gestational week; the high-risk flag is not its to read or tick. */
  frontDeskOnly(): boolean {
    return isFrontDeskOnly((roles) => this.roleContext.hasAnyActiveRole(roles));
  }

  patient = signal<PatientResponse | null>(null);
  lmpDate = '';
  /** QA D746: the date picker refuses an LMP after today (the server does too). */
  private readonly clock = inject(LocalDayService);
  get today(): string {
    return this.clock.today();
  }
  /** QA R101-14: nor one over 44 weeks old, which the server refuses as implausible (QA D164). */
  get lmpEarliest(): string {
    return earliestPlausibleLmp(this.clock.todayDate());
  }
  highRisk = false;
  supplementalWeeks = '';
  notes = '';
  generating = signal(false);
  schedule = signal<PrenatalScheduleResponse | null>(null);

  /**
   * QA D810: a recommended visit read "Non planifiée" with no way to act on
   * it. Each unplanned row links to the appointment form with the patient, the
   * recommended day (today when that day has passed) and an antenatal reason
   * filled in; the scheduler counts an appointment whose reason names
   * antenatal care as that visit, so the row reads "Planifiée" once booked.
   * Null for a row that is already planned.
   */
  readonly bookLinks = computed<(Record<string, string> | null)[]>(() => {
    const s = this.schedule();
    const patient = this.patient();
    // r96: booking the visit needs a role held at the hospital.
    if (!s || !patient || !this.capabilities.canWrite('appointmentWrite')) return [];
    return s.recommendations.map((r) => (r.scheduled ? null : this.bookParams(patient.id, r)));
  });

  /* ── Reschedule modal ── */
  showRescheduleModal = signal(false);
  rescheduleTarget = signal<PrenatalAppointmentSummary | null>(null);
  rescheduleDate = '';
  rescheduleTime = '';
  rescheduleNotes = '';
  /** QA D1429: the new time is off the published slots: the server asked why. */
  rescheduleOverbook = signal(false);
  rescheduleOverbookReason = '';
  /** Review of #1752: the date and time the server asked the reason for; a reason is of that choice only. */
  private rescheduleOverbookFor: string | null = null;
  rescheduleBusy = signal(false);

  /* ── Reminder modal ── */
  showReminderModal = signal(false);
  reminderTarget = signal<PrenatalAppointmentSummary | null>(null);
  reminderDaysBefore = 1;
  reminderMessage = '';
  reminderBusy = signal(false);

  /**
   * Review of #1802: an answer that comes after another patient was picked, or after the tab was left,
   * writes and names nothing here (see {@link LateAnswers}).
   */
  private readonly late = injectLateAnswers({
    // Fourth review of #1809: a visit moved from this tab before it was left and opened again (its
    // save still on its way) is shown moved here: the schedule on screen is read again.
    key: () => (this.patient() ? `prenatal:${this.patient()!.id}` : null),
    reread: () => this.refreshSchedule(this.patient()?.id),
  });
  /** One per form: what it is open on, and what its fields hold (fourth review of #1809). */
  readonly rescheduleScope = this.late.form(
    () => (this.showRescheduleModal() ? (this.rescheduleTarget()?.appointmentId ?? null) : null),
    () => [
      this.rescheduleDate,
      this.rescheduleTime,
      this.rescheduleNotes,
      this.rescheduleOverbookReason,
    ],
  );
  readonly reminderScope = this.late.form(
    () => (this.showReminderModal() ? (this.reminderTarget()?.appointmentId ?? null) : null),
    () => [this.reminderDaysBefore, this.reminderMessage],
  );

  ngOnInit(): void {
    // Opening the tab also re-asks for the write capabilities after a failed load.
    this.capabilities.refresh();
    this.hospitalId = this.roleContext.effectiveHospitalIdForRequest();
  }

  onPatientPicked(p: PatientResponse | null): void {
    this.patient.set(p);
    this.schedule.set(null);
    this.scheduleAsked = null;
    // Review of #1802: a dialog opened on one patient's visit is not left open, or sent, under the
    // next; a save or a read still on its way is no longer for this screen.
    this.late.recordChanged();
    this.generating.set(false);
    this.showRescheduleModal.set(false);
    this.rescheduleTarget.set(null);
    this.showReminderModal.set(false);
    this.reminderTarget.set(null);
    this.takeLmpFromHistory(p);
  }

  /** QA R117: the date below came from the patient's maternal history, not from the keyboard. */
  readonly lmpFromHistory = signal(false);

  /** Typed over: the date is the midwife's now, and another patient's history no longer replaces it. */
  onLmpTyped(value: string): void {
    this.lmpDate = value;
    this.lmpFromHistory.set(false);
  }

  /**
   * QA R117: the last menstrual period already in the ongoing pregnancy's history is proposed, to check and change,
   * instead of being typed a second time. One typed first is kept; one taken from a patient goes with that patient.
   * The front desk does not read the history, so nothing is asked for it.
   */
  private takeLmpFromHistory(patient: PatientResponse | null): void {
    if (this.lmpFromHistory()) this.onLmpTyped('');
    if (!patient || this.lmpDate || this.frontDeskOnly()) return;
    const current = this.late.beginRead('lmp');
    this.maternalHistory.currentForPatient(patient.id).subscribe({
      next: (history) => {
        if (!current()) return;
        const lmp = history?.menstrualHistory?.lastMenstrualPeriod;
        if (!lmp || isDelivered(history) || this.lmpDate) return;
        if (lmp < this.lmpEarliest || lmp > this.today) return;
        this.lmpDate = lmp;
        this.lmpFromHistory.set(true);
      },
      // The history is a help, never a condition: without it the date is typed, as before.
      error: () => undefined,
    });
  }

  generate(): void {
    const patient = this.patient();
    if (!patient || !this.lmpDate || !this.hospitalId) {
      // QA D1358: name the blank fields, not a fixed list. With both filled,
      // the refusal can only be the missing hospital context.
      this.toast.error(
        missingRequiredMessage(this.translate, [
          { labelKey: 'MATERNITY.PATIENT', value: patient },
          { labelKey: 'MATERNITY.LMP', value: this.lmpDate },
        ]) ?? this.translate.instant('COMMON.NO_HOSPITAL_ASSIGNED'),
      );
      return;
    }
    const weeks = this.supplementalWeeks
      .split(',')
      .map((w) => Number.parseInt(w.trim(), 10))
      .filter((w) => Number.isFinite(w) && w > 0)
      .slice(0, 8);
    const req: PrenatalScheduleRequest = {
      patientId: patient.id,
      hospitalId: this.hospitalId,
      staffId: this.auth.getUserProfile()?.staffId ?? undefined,
      lastMenstrualPeriodDate: this.lmpDate,
      highRisk: this.highRisk,
      supplementalVisitWeeks: weeks.length ? weeks : undefined,
      notes: this.notes.trim() || undefined,
    };
    this.scheduleAsked = req;
    this.generating.set(true);
    this.readSchedule(req, true);
  }

  /** What the schedule on screen (or on its way) was asked with; none once another patient is picked. */
  private scheduleAsked: PrenatalScheduleRequest | null = null;

  private readSchedule(req: PrenatalScheduleRequest, asked: boolean): void {
    // The schedule of the patient it was asked for: never shown under the one picked since.
    const current = this.late.beginRead('schedule');
    this.prenatalService.schedule(req).subscribe({
      next: (schedule) => {
        if (!current()) return;
        this.schedule.set(schedule);
        this.generating.set(false);
      },
      error: (err: unknown) => {
        if (!current()) return;
        // QA D732: the server's localised reason (e.g. an LMP in the future)
        // is what the midwife needs; the generic text is only the fallback.
        // A schedule read again on its own says nothing: what is shown stays.
        if (asked) this.toast.error(this.reasonOr(err, 'PRENATAL.GENERATE_ERROR'));
        this.generating.set(false);
      },
    });
  }

  /**
   * Fourth review of #1809: a visit of `patientId` was moved and what is on screen may predate it (a
   * schedule asked before the save and answered after it, by this tab or by the one opened since).
   * The schedule is read again as it was asked, never from the form above it: that form is live
   * state, edited or cleared since, and would toast a missing field or repaint another LMP's cadence.
   */
  private refreshSchedule(patientId: string | undefined): void {
    const req = this.scheduleAsked;
    if (!req || !patientId || req.patientId !== patientId || this.patient()?.id !== patientId)
      return;
    this.readSchedule(req, this.generating());
  }

  private bookParams(patientId: string, r: PrenatalVisitRecommendation): Record<string, string> {
    const target = r.targetDate ? serverLocalDate(r.targetDate) : '';
    const today = localDateString();
    const params: Record<string, string> = {
      patientId,
      date: target && target >= today ? target : today,
      reason: this.translate.instant('PRENATAL.BOOK_REASON', { week: r.gestationalWeek }),
    };
    const time = r.suggestedStartTime?.substring(0, 5);
    if (time && /^\d{2}:\d{2}$/.test(time)) params['time'] = time;
    // QA D1055: the recommended length and the provider the calendar was planned with.
    if (r.durationMinutes > 0) params['duration'] = String(r.durationMinutes);
    const staffId = this.schedule()?.staffId;
    if (staffId) params['staffId'] = staffId;
    return params;
  }

  /* ── Reschedule ── */

  /**
   * QA D1273: "Reprogrammer" and "Envoyer un rappel" were offered on a
   * completed visit of last week; both dialogs opened and failed only after
   * they were filled. An action is offered only where the server accepts it.
   */
  canReschedule(a: PrenatalAppointmentSummary): boolean {
    return this.capabilities.canWrite('appointmentWrite') && RESCHEDULABLE.has(a.status ?? '');
  }

  canRemind(a: PrenatalAppointmentSummary): boolean {
    return (
      this.capabilities.canWrite('appointmentWrite') &&
      REMINDABLE.has(a.status ?? '') &&
      (a.appointmentDate ?? '') >= localDateString()
    );
  }

  openReschedule(appointment: PrenatalAppointmentSummary): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.rescheduleTarget.set(appointment);
    this.rescheduleDate = '';
    this.rescheduleTime = appointment.startTime?.substring(0, 5) ?? '';
    this.rescheduleNotes = '';
    this.rescheduleOverbook.set(false);
    this.rescheduleOverbookReason = '';
    this.rescheduleOverbookFor = null;
    this.showRescheduleModal.set(true);
    this.rescheduleScope.opened();
  }

  private rescheduleChoice(): string {
    return `${this.rescheduleDate}|${this.rescheduleTime}`;
  }

  /**
   * Review of #1752: the date or the time changed. The reason written for the earlier choice goes and its
   * field closes: the server is asked about the new time without one, and says why it needs one (a slot
   * closed by hand is said so) before the desk overbooks it.
   */
  rescheduleChoiceChanged(): void {
    this.rescheduleOverbook.set(false);
    this.rescheduleOverbookReason = '';
    this.rescheduleOverbookFor = null;
  }

  closeReschedule(): void {
    this.showRescheduleModal.set(false);
    this.rescheduleTarget.set(null);
  }

  submitReschedule(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    const target = this.rescheduleTarget();
    if (this.late.refuses(this.rescheduleScope)) return;
    if (!target || !this.rescheduleDate || !this.rescheduleTime) {
      const message = this.translate.instant('PRENATAL.RESCHEDULE_REQUIRED');
      refuseFields(
        this.host.nativeElement,
        [!this.rescheduleDate && 'pn-new-date', !this.rescheduleTime && 'pn-new-time'].filter(
          (id): id is string => !!id,
        ),
        ['pn-new-date', 'pn-new-time'],
        message,
      );
      this.toast.error(message);
      return;
    }
    // Review of #1752: what was sent; a refusal that comes back after the dialog moved on is not this one's.
    const sentChoice = this.rescheduleChoice();
    const sentDate = this.rescheduleDate;
    const sentTime = this.rescheduleTime;
    const patientId = this.patient()?.id;
    // Another patient picked and this one come back to before the answer: her schedule is read again.
    const settle = this.late.beginSave(this.rescheduleBusy, this.rescheduleScope, (outcome) => {
      if (outcome !== 'failed') this.refreshSchedule(patientId);
    });
    this.prenatalService
      .reschedule({
        appointmentId: target.appointmentId,
        newAppointmentDate: this.rescheduleDate,
        newStartTime: this.rescheduleTime,
        notes: this.rescheduleNotes.trim() || undefined,
        // Review of #1752: sent only while its field is shown, for the choice the server asked it for.
        overbookReason:
          this.rescheduleOverbook() && this.rescheduleOverbookFor === this.rescheduleChoice()
            ? this.rescheduleOverbookReason.trim() || undefined
            : undefined,
      })
      .subscribe({
        next: () =>
          settle(
            'saved',
            () => {
              this.toast.success(this.translate.instant('PRENATAL.RESCHEDULED'));
              this.closeReschedule();
            },
            // The visit's new day is the patient's, not the dialog's: its row shows it whatever dialog
            // is open now. The row is patched in place rather than generated again (see refreshSchedule).
            () => {
              this.schedule.update((s) =>
                s
                  ? {
                      ...s,
                      existingAppointments: (s.existingAppointments ?? []).map((a) =>
                        a.appointmentId === target.appointmentId
                          ? { ...a, appointmentDate: sentDate, startTime: sentTime }
                          : a,
                      ),
                    }
                  : s,
              );
              // A schedule still on its way was asked before the visit moved: it is asked again.
              if (this.generating()) this.refreshSchedule(patientId);
            },
          ),
        error: (err: unknown) =>
          settle('failed', () => {
            const stillShown =
              this.rescheduleTarget()?.appointmentId === target.appointmentId &&
              this.rescheduleChoice() === sentChoice;
            // Only for the visit, day and time that were sent: a late refusal is said (the toast below) and opens
            // no reason field for another choice.
            if (refusesForOverbookReason(err) && stillShown) {
              // A reason left from another choice is not this one's.
              if (this.rescheduleOverbookFor !== sentChoice) {
                this.rescheduleOverbookReason = '';
              }
              this.rescheduleOverbookFor = sentChoice;
              this.rescheduleOverbook.set(true);
              // QA R115-P3-06: the server's own words under the field: a slot closed by hand is said so, with why.
              const message =
                refusalReason(err) ?? this.translate.instant('APPOINTMENTS.OVERBOOK_HINT');
              setTimeout(() =>
                refuseFields(this.host.nativeElement, ['pn-overbook'], ['pn-overbook'], message),
              );
            }
            this.toast.error(this.reasonOr(err, 'PRENATAL.RESCHEDULE_ERROR'));
          }),
      });
  }

  /* ── Reminder ── */

  openReminder(appointment: PrenatalAppointmentSummary): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    this.reminderTarget.set(appointment);
    this.reminderDaysBefore = 1;
    this.reminderMessage = '';
    this.showReminderModal.set(true);
    this.reminderScope.opened();
  }

  closeReminder(): void {
    this.showReminderModal.set(false);
    this.reminderTarget.set(null);
  }

  submitReminder(): void {
    if (!this.capabilities.canWrite('appointmentWrite')) return;
    const target = this.reminderTarget();
    if (!target) return;
    if (this.late.refuses(this.reminderScope)) return;
    // A number the browser cannot read ("12,5" in a Firefox or Safari field)
    // reads as empty: it is refused on its field, and nothing is sent.
    if (this.refuseUnreadableNumbers()) return;
    // A reminder changes nothing this tab shows.
    const settle = this.late.beginSave(this.reminderBusy, this.reminderScope, null);
    this.prenatalService
      .sendReminder(
        target.appointmentId,
        Math.max(0, this.reminderDaysBefore),
        this.reminderMessage.trim() || undefined,
      )
      .subscribe({
        next: () =>
          settle('saved', () => {
            this.toast.success(this.translate.instant('PRENATAL.REMINDER_QUEUED'));
            this.closeReminder();
          }),
        error: (err: unknown) =>
          settle('failed', () => {
            this.toast.error(this.reasonOr(err, 'PRENATAL.REMINDER_ERROR'));
          }),
      });
  }

  /** QA D732: a 4xx carries the backend's reason in the caller's language. */
  private reasonOr(err: unknown, fallbackKey: string): string {
    return refusalReason(err) ?? this.translate.instant(fallbackKey);
  }
}
