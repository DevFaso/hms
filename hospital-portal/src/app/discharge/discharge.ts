import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { refuseFields } from '../shared/forms/invalid-fields';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  Component,
  ElementRef,
  computed,
  DestroyRef,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';

import {
  DischargeService,
  DischargeApproval,
  DischargeStatus,
  DischargeSummary,
  DischargeSummaryRequest,
  DischargeDisposition,
  MedicationReconciliationAction,
} from '../services/discharge.service';
import { EncounterService, EncounterResponse } from '../services/encounter.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import { ActingAssignmentService } from '../shared/acting-assignment/acting-assignment.service';
import { AdmissionService } from '../services/admission.service';
import { AuthService, isOwnStaffRecord } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { encounterOptionLabel } from '../shared/encounter-option-label';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { DischargeOpenAlertsComponent } from '../shared/discharge-open-alerts/discharge-open-alerts.component';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { AuthorshipService } from '../shared/authorship.service';
import { refusalReason, refusedFieldReasons } from '../shared/refusal-reason';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { missingRequiredMessage } from '../shared/required-fields';
import { systemFollowUpTypeKey } from './follow-up-type';
import { PatientSafetyHeaderComponent } from '../shared/patient-safety-header/patient-safety-header.component';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { endsBeforeStart } from '../shared/forms/date-rules';
import { LocalDayService, followingPeriod } from '../shared/local-day.service';
import { textMatches } from '../shared/person-search';
type ApprovalFilter = DischargeStatus | 'ALL';
type SummaryFilter = 'unfinalized' | 'pending-results' | 'range';

@Component({
  selector: 'app-discharge',
  standalone: true,
  imports: [
    DateFieldDirective,
    DateTimePipe,
    PatientSafetyHeaderComponent,
    EnumLabelPipe,
    SubmitGuardDirective,
    ModalDialogDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslateModule,
    PatientPickerComponent,
    DischargeOpenAlertsComponent,
  ],
  templateUrl: './discharge.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './discharge.scss',
})
export class DischargeComponent implements OnInit {
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly dischargeService = inject(DischargeService);
  private readonly authorship = inject(AuthorshipService);
  private readonly encounterService = inject(EncounterService);
  private readonly patientService = inject(PatientService);
  /** R118 M-1: the assignment a discharge step is sent with, read again after a failure. */
  private readonly assignment = inject(ActingAssignmentService).reader(
    () => this.hospitalId,
    (id) => (this.assignmentId = id),
  );
  private readonly admissionService = inject(AdmissionService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly destroyRef = inject(DestroyRef);
  private approvalRequest = 0;
  private summaryRequest = 0;
  readonly approvalsFailed = signal(false);
  readonly summariesFailed = signal(false);
  readonly searchTerm = signal('');
  readonly visibleApprovals = computed(() => {
    const term = this.searchTerm().trim().toLocaleLowerCase();
    return this.approvals().filter(
      (a) =>
        !term || [a.patientName, a.nurseName, a.nurseSummary].some((s) => textMatches(s, term)),
    );
  });
  readonly visibleSummaries = computed(() => {
    const term = this.searchTerm().trim().toLocaleLowerCase();
    return this.summaries().filter(
      (s) =>
        !term ||
        [s.patientName, s.patientMrn, s.dischargingProviderName, s.dischargeDiagnosis].some((v) =>
          textMatches(v, term),
        ),
    );
  });
  readonly pendingLoaded = computed(
    () => this.approvals().filter((a) => a.status === 'PENDING').length,
  );

  /* ── Context ── */
  private hospitalId: string | null = null;
  private staffId: string | null = null;
  private assignmentId: string | null = null;

  readonly canDecide = this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR']);
  readonly canRequest = this.roleContext.hasAnyActiveRole(['ROLE_NURSE', 'ROLE_MIDWIFE']);
  readonly canEditSummaries = this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR']);
  private readonly isSuperAdmin = this.roleContext.hasAnyActiveRole(['ROLE_SUPER_ADMIN']);

  /**
   * QA D930: a draft summary is edited, finalized or deleted by its
   * discharging provider only (the server refuses everyone else), so the
   * buttons are not offered on another doctor's row.
   */
  canWriteSummary(summary: DischargeSummary): boolean {
    if (!this.canEditSummaries) return false;
    // The server says who may (the same rule its update and delete apply).
    if (summary.editableByCaller !== undefined && summary.editableByCaller !== null) {
      return summary.editableByCaller;
    }
    // An older server: the discharging provider, or a super-admin in global view.
    if (this.isSuperAdmin && this.roleContext.globalView()) return true;
    return !!this.staffId && this.isMine(summary.dischargingProviderId);
  }
  /**
   * Review of #971 (D930): finalize is the discharging provider's only (the
   * server's rule). A treating doctor who edits a nurse-held draft becomes its
   * provider, and then sees Finalize.
   */
  canFinalizeSummary(summary: DischargeSummary): boolean {
    return (
      this.canWriteSummary(summary) &&
      (summary.writtenByCaller ?? (!!this.staffId && this.isMine(summary.dischargingProviderId)))
    );
  }

  /** Written under any of the caller's staff records: theirs may have moved to another hospital since. */
  private isMine(staffId: string | null | undefined): boolean {
    return (
      (!!staffId && staffId === this.staffId) ||
      isOwnStaffRecord(this.auth.getUserProfile(), staffId)
    );
  }

  /** Backend allows NURSE/MIDWIFE on by-hospital + pending-results (NOT unfinalized). */
  readonly canViewSummaries = this.roleContext.hasAnyActiveRole([
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_SUPER_ADMIN',
  ]);

  activeTab = signal<'approvals' | 'summaries'>('approvals');

  /* ── Approvals state ── */
  approvals = signal<DischargeApproval[]>([]);
  approvalsLoading = signal(false);
  approvalFilter = signal<ApprovalFilter>('PENDING');
  readonly approvalFilters: ApprovalFilter[] = [
    'PENDING',
    'APPROVED',
    'REJECTED',
    'CANCELLED',
    'ALL',
  ];

  showDecisionModal = signal(false);
  decisionMode = signal<'approve' | 'reject'>('approve');
  decisionTarget = signal<DischargeApproval | null>(null);
  decisionNote = '';
  decisionDiagnosis = '';
  decisionSubmitting = signal(false);

  showCancelModal = signal(false);
  cancelTarget = signal<DischargeApproval | null>(null);
  cancelReason = '';
  cancelSubmitting = signal(false);

  showRequestModal = signal(false);
  requestSummaryText = '';
  requestSubmitting = signal(false);

  /* ── Summaries state ── */
  summaries = signal<DischargeSummary[]>([]);
  summariesLoading = signal(false);
  /** The refresh of the open tab is in flight (the only thing that disables its button, QA D1124). */
  readonly refreshInFlight = computed(() =>
    this.activeTab() === 'approvals' ? this.approvalsLoading() : this.summariesLoading(),
  );
  summaryFilter = signal<SummaryFilter>('unfinalized');
  /** QA R101-12: the period a range field goes back to when it is left empty (never `startDate=`). */
  private readonly clock = inject(LocalDayService);
  get defaultRangeStart(): string {
    return this.clock.daysAgo(30);
  }
  get defaultRangeEnd(): string {
    return this.clock.today();
  }
  /**
   * The period the page opens on: the last 30 days, following the calendar past midnight while the
   * reader has changed neither end (follow-up to #1674, day change), then the reader's, both ends
   * kept together (review of #1687: an end moved alone is a period the reader chose).
   */
  private readonly period = followingPeriod(30, () => {
    if (this.summaryFilter() === 'range') this.loadSummaries();
  });
  get rangeStart(): string {
    return this.period().start;
  }
  set rangeStart(day: string) {
    this.period.update((p) => ({ ...p, start: day }));
  }
  get rangeEnd(): string {
    return this.period().end;
  }
  set rangeEnd(day: string) {
    this.period.update((p) => ({ ...p, end: day }));
  }
  /** r101 review: the range the shown list was read for; what a re-read after a change uses. */
  private loadedRange: { start: string; end: string } | null = null;

  showSummaryModal = signal(false);
  editingSummaryId = signal<string | null>(null);
  summarySaving = signal(false);
  summaryForm: DischargeSummaryRequest = this.emptySummaryForm();
  patientEncounters = signal<EncounterResponse[]>([]);

  showViewModal = signal(false);
  viewedSummary = signal<DischargeSummary | null>(null);

  showFinalizeModal = signal(false);
  finalizeTarget = signal<DischargeSummary | null>(null);
  finalizeSignature = '';
  finalizeSubmitting = signal(false);

  showDeleteModal = signal(false);
  deleteTarget = signal<DischargeSummary | null>(null);
  deleteSubmitting = signal(false);

  /* ── Patient picker (shared by request + summary modals) ── */
  selectedPatient = signal<PatientResponse | null>(null);

  readonly dispositions: DischargeDisposition[] = [
    'HOME',
    'HOME_WITH_HOME_HEALTH',
    'SKILLED_NURSING_FACILITY',
    'LONG_TERM_CARE_FACILITY',
    'REHABILITATION_FACILITY',
    'HOSPICE_HOME',
    'HOSPICE_FACILITY',
    'PSYCHIATRIC_FACILITY',
    'AGAINST_MEDICAL_ADVICE',
    'LEFT_WITHOUT_BEING_SEEN',
    'TRANSFERRED_TO_ANOTHER_HOSPITAL',
    'EXPIRED',
    'OTHER',
  ];

  readonly medActions: MedicationReconciliationAction[] = [
    'CONTINUED',
    'DISCONTINUED',
    'NEW_STARTED',
    'MODIFIED',
    'RESUMED',
    'REPLACED',
    'TEMPORARY_ONLY',
  ];

  ngOnInit(): void {
    this.hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    this.staffId = this.auth.getUserProfile()?.staffId ?? null;
    this.resolveAssignment();
    this.loadApprovals();
    if (!this.canDecide && !this.canRequest) {
      this.activeTab.set('summaries');
    }
    // The unfinalized-summaries endpoint is doctor/admin-only; calling it as
    // NURSE/MIDWIFE would hard-redirect the whole page to /error/403, so
    // non-editors start on the nurse-visible pending-results filter.
    if (!this.canEditSummaries) {
      this.summaryFilter.set('pending-results');
    }
    if (this.canViewSummaries) {
      this.loadSummaries();
    }
  }

  private resolveAssignment(): void {
    this.assignment.read();
  }

  /** Local-timezone yyyy-MM-dd (toISOString would shift the date around midnight). */
  private isoDaysAgo(days: number): string {
    const d = new Date();
    d.setDate(d.getDate() - days);
    const month = String(d.getMonth() + 1).padStart(2, '0');
    const day = String(d.getDate()).padStart(2, '0');
    return `${d.getFullYear()}-${month}-${day}`;
  }

  setTab(tab: 'approvals' | 'summaries'): void {
    this.activeTab.set(tab);
    this.searchTerm.set('');
  }

  /* ── Approvals ── */

  setApprovalFilter(filter: ApprovalFilter): void {
    this.approvalFilter.set(filter);
    this.searchTerm.set('');
    this.loadApprovals();
  }

  loadApprovals(): void {
    if (!this.hospitalId) return;
    const request = ++this.approvalRequest;
    this.approvalsFailed.set(false);
    this.approvalsLoading.set(true);
    const filter = this.approvalFilter();
    this.dischargeService
      .approvalsByHospital(this.hospitalId, filter === 'ALL' ? undefined : filter)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (list) => {
          if (request !== this.approvalRequest) return;
          this.approvals.set(list ?? []);
          this.approvalsLoading.set(false);
        },
        error: () => {
          if (request !== this.approvalRequest) return;
          this.approvals.set([]);
          this.approvalsFailed.set(true);
          this.toast.error(this.translate.instant('DISCHARGE.LOAD_APPROVALS_ERROR'));
          this.approvalsLoading.set(false);
        },
      });
  }

  /** QA R117-I-04: the doctor confirmed the discharge with urgent alerts still open. */
  readonly confirmedOpenAlerts = signal<readonly string[]>([]);
  /** Moves with each refused approval: the open alerts are read again. */
  readonly decisionRefusals = signal(0);

  openDecision(approval: DischargeApproval, mode: 'approve' | 'reject'): void {
    if (!this.requireStaffContext(true)) return;
    this.confirmedOpenAlerts.set([]);
    this.decisionRefusals.set(0);
    this.decisionTarget.set(approval);
    this.decisionMode.set(mode);
    this.decisionNote = '';
    this.decisionDiagnosis = '';
    this.showDecisionModal.set(true);
  }

  closeDecision(): void {
    this.showDecisionModal.set(false);
    this.decisionTarget.set(null);
  }

  submitDecision(): void {
    refuseFields(this.host.nativeElement, [], ['decision-note', 'decision-diagnosis']);
    const target = this.decisionTarget();
    if (!target || !this.requireStaffContext(true)) return;
    const mode = this.decisionMode();
    if (mode === 'reject' && !this.decisionNote.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['decision-note'],
        ['decision-note'],
        this.translate.instant('DISCHARGE.REJECTION_REASON_REQUIRED'),
      );
      this.toast.error(this.translate.instant('DISCHARGE.REJECTION_REASON_REQUIRED'));
      return;
    }
    // QA D766: an approval discharges the stay, so it needs a diagnosis.
    if (mode === 'approve' && !this.decisionDiagnosis.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['decision-diagnosis'],
        ['decision-diagnosis'],
        this.translate.instant('DISCHARGE.DIAGNOSIS_REQUIRED'),
      );
      this.toast.error(this.translate.instant('DISCHARGE.DIAGNOSIS_REQUIRED'));
      return;
    }
    this.decisionSubmitting.set(true);
    const decision = {
      doctorStaffId: this.staffId!,
      doctorAssignmentId: this.assignmentId!,
      doctorNote: mode === 'approve' ? this.decisionNote.trim() || undefined : undefined,
      rejectionReason: mode === 'reject' ? this.decisionNote.trim() : undefined,
      dischargeDiagnosis: mode === 'approve' ? this.decisionDiagnosis.trim() : undefined,
      confirmedOpenAlerts:
        mode === 'approve' && this.confirmedOpenAlerts().length
          ? this.confirmedOpenAlerts()
          : undefined,
    };
    const op =
      mode === 'approve'
        ? this.dischargeService.approve(target.id, decision)
        : this.dischargeService.reject(target.id, decision);
    op.subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant(
            mode === 'approve' ? 'DISCHARGE.APPROVED_SUCCESS' : 'DISCHARGE.REJECTED_SUCCESS',
          ),
        );
        this.decisionSubmitting.set(false);
        this.closeDecision();
        this.loadApprovals();
      },
      error: (err: unknown) => {
        // QA D1111: the server's localized reason (a second request, a colleague's
        // record…), the generic text only when it gives none.
        this.toast.error(refusalReason(err) ?? this.translate.instant('DISCHARGE.DECISION_ERROR'));
        this.decisionSubmitting.set(false);
        this.decisionRefusals.update((n) => n + 1);
      },
    });
  }

  /**
   * QA D1081: only the nurse who requested a discharge withdraws it
   * (DischargeApprovalServiceImpl.cancel: requireCallerUnlessSuperAdmin).
   */
  canCancelApproval(a: DischargeApproval): boolean {
    return (
      a.status === 'PENDING' &&
      this.canRequest &&
      this.authorship.isAuthor(a, !a.nurseStaffId || this.isMine(a.nurseStaffId))
    );
  }

  openCancel(approval: DischargeApproval): void {
    if (!this.requireStaffContext()) return;
    this.cancelTarget.set(approval);
    this.cancelReason = '';
    this.showCancelModal.set(true);
  }

  closeCancel(): void {
    this.showCancelModal.set(false);
    this.cancelTarget.set(null);
  }

  submitCancel(): void {
    const target = this.cancelTarget();
    // QA D1160: never sent without the reason (the button's guard says so first).
    const reason = this.cancelReason.trim();
    if (!target || !this.staffId || !reason) return;
    this.cancelSubmitting.set(true);
    this.dischargeService.cancel(target.id, this.staffId, reason).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('DISCHARGE.CANCELLED_SUCCESS'));
        this.cancelSubmitting.set(false);
        this.closeCancel();
        this.loadApprovals();
      },
      error: (err: unknown) => {
        // QA D1111: the server's localized reason (a second request, a colleague's
        // record…), the generic text only when it gives none.
        this.toast.error(refusalReason(err) ?? this.translate.instant('DISCHARGE.CANCEL_ERROR'));
        this.cancelSubmitting.set(false);
      },
    });
  }

  openRequest(): void {
    if (!this.requireStaffContext(true)) return;
    this.resetPatientPicker();
    this.requestSummaryText = '';
    this.requestStay.set('idle');
    this.showRequestModal.set(true);
  }

  closeRequest(): void {
    this.showRequestModal.set(false);
  }

  /**
   * QA D1065: a discharge is requested for a stay. The picker searches every
   * patient (it is the shared one), so the pick is checked against the open
   * admission here (GET /admissions/patient/{id}/current, 204 when none) and
   * a patient never admitted cannot be sent; the server refuses one too
   * (discharge.request.notAdmitted). A failed check leaves the decision to it.
   */
  readonly requestStay = signal<'idle' | 'checking' | 'admitted' | 'not-admitted' | 'unknown'>(
    'idle',
  );

  onRequestPatientPicked(p: PatientResponse | null): void {
    this.selectedPatient.set(p);
    if (!p) {
      this.requestStay.set('idle');
      return;
    }
    this.requestStay.set('checking');
    const asked = p.id;
    this.admissionService.getCurrentByPatient(asked).subscribe({
      next: (admission) => {
        if (this.selectedPatient()?.id !== asked) return;
        this.requestStay.set(admission ? 'admitted' : 'not-admitted');
      },
      error: () => {
        if (this.selectedPatient()?.id !== asked) return;
        this.requestStay.set('unknown');
      },
    });
  }

  /** Whether the request can be sent for the picked patient. */
  /**
   * QA D1124: why "Request discharge" refuses, shown next to it; null when it
   * may be sent. The button is never silently disabled.
   */
  requestBlockReason(): string | null {
    if (!this.selectedPatient()) return this.translate.instant('SUBMIT_GUARD.PATIENT');
    const stay = this.requestStay();
    if (stay === 'not-admitted') return this.translate.instant('DISCHARGE.NOT_ADMITTED');
    if (stay !== 'admitted' && stay !== 'unknown') {
      return this.translate.instant('SUBMIT_GUARD.LOADING');
    }
    return null;
  }

  canSubmitRequest(): boolean {
    const stay = this.requestStay();
    return (
      !!this.selectedPatient() &&
      !this.requestSubmitting() &&
      (stay === 'admitted' || stay === 'unknown')
    );
  }

  submitRequest(): void {
    const patient = this.selectedPatient();
    if (!patient || !this.requireStaffContext(true) || !this.canSubmitRequest()) return;
    this.requestSubmitting.set(true);
    this.dischargeService.findActiveRegistration(patient.id, this.hospitalId!).subscribe({
      next: (registrations) => {
        // Bare array from the backend; the hospitalId param is ignored when
        // patientId is set, so double-check the hospital client-side.
        const registration =
          (registrations ?? []).find((r) => !r.hospitalId || r.hospitalId === this.hospitalId) ??
          registrations?.[0];
        if (!registration) {
          this.toast.error(this.translate.instant('DISCHARGE.NO_REGISTRATION'));
          this.requestSubmitting.set(false);
          return;
        }
        this.dischargeService
          .requestApproval({
            registrationId: registration.id,
            nurseStaffId: this.staffId!,
            nurseAssignmentId: this.assignmentId!,
            nurseSummary: this.requestSummaryText.trim() || undefined,
          })
          .subscribe({
            next: () => {
              this.toast.success(this.translate.instant('DISCHARGE.REQUEST_SUCCESS'));
              this.requestSubmitting.set(false);
              this.closeRequest();
              this.loadApprovals();
            },
            error: (err: unknown) => {
              // QA D1111: the server's localized reason (a second request, a colleague's
              // record…), the generic text only when it gives none.
              this.toast.error(
                refusalReason(err) ?? this.translate.instant('DISCHARGE.REQUEST_ERROR'),
              );
              this.requestSubmitting.set(false);
            },
          });
      },
      error: () => {
        this.toast.error(this.translate.instant('DISCHARGE.NO_REGISTRATION'));
        this.requestSubmitting.set(false);
      },
    });
  }

  /* ── Summaries ── */

  setSummaryFilter(filter: SummaryFilter): void {
    this.summaryFilter.set(filter);
    this.searchTerm.set('');
    this.loadSummaries();
  }

  /**
   * r101 follow-up: the header « Actualiser » and the banner's « Réessayer » stand outside the
   * range's guard region, so they reached the loader with a start the field refuses on screen and
   * loaded the previous one. Every read the reader asks for (Apply, Refresh, Retry, a filter)
   * checks the visible range first.
   */
  loadSummaries(): void {
    if (this.summaryFilter() === 'range') {
      if (refuseInvalidDates(this.host.nativeElement)) return;
      // A start typed past the end reached the model but never the list, and the picker that
      // refused it is gone (a filter switch): the period comes back to the one the list was read
      // for, never a reversed range sent to the server.
      if (endsBeforeStart(this.rangeStart, this.rangeEnd)) {
        if (!this.loadedRange) return;
        this.rangeStart = this.loadedRange.start;
        this.rangeEnd = this.loadedRange.end;
      }
    }
    this.readSummaries({ start: this.rangeStart, end: this.rangeEnd });
  }

  /**
   * The list re-read after a summary was saved, finalized or deleted: the period the shown list
   * was read for, so the change shows even while a range field holds a draft the field refuses
   * (a start typed past the end reaches the model but never the list).
   */
  reloadSummariesAfterChange(): void {
    this.readSummaries(this.loadedRange ?? { start: this.rangeStart, end: this.rangeEnd });
  }

  private readSummaries(range: { start: string; end: string }): void {
    if (!this.hospitalId || !this.canViewSummaries) return;
    const filter = this.summaryFilter();
    if (filter === 'unfinalized' && !this.canEditSummaries) return;
    const request = ++this.summaryRequest;
    this.summariesFailed.set(false);
    this.summariesLoading.set(true);
    const source =
      filter === 'unfinalized'
        ? this.dischargeService.unfinalizedSummaries(this.hospitalId)
        : filter === 'pending-results'
          ? this.dischargeService.summariesWithPendingResults(this.hospitalId)
          : this.dischargeService.summariesByHospital(this.hospitalId, range.start, range.end);
    if (filter === 'range') this.loadedRange = range;
    source.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (list) => {
        if (request !== this.summaryRequest) return;
        this.summaries.set(list ?? []);
        this.summariesLoading.set(false);
      },
      error: () => {
        if (request !== this.summaryRequest) return;
        this.summaries.set([]);
        this.summariesFailed.set(true);
        this.toast.error(this.translate.instant('DISCHARGE.LOAD_SUMMARIES_ERROR'));
        this.summariesLoading.set(false);
      },
    });
  }

  emptySummaryForm(): DischargeSummaryRequest {
    return {
      patientId: '',
      encounterId: '',
      hospitalId: '',
      dischargingProviderId: '',
      assignmentId: '',
      dischargeDate: this.isoDaysAgo(0),
      disposition: 'HOME',
      dischargeDiagnosis: '',
      medicationReconciliation: [],
      pendingTestResults: [],
      followUpAppointments: [],
    };
  }

  openCreateSummary(): void {
    if (!this.requireStaffContext(true)) return;
    this.summaryForm = this.emptySummaryForm();
    this.editingSummaryId.set(null);
    this.resetPatientPicker();
    this.patientEncounters.set([]);
    this.showSummaryModal.set(true);
  }

  /** An own draft may be edited with no staff record here now: it keeps the record and role it was written under. */
  openEditSummary(summary: DischargeSummary): void {
    const keepsItsOwn = !!this.hospitalId && !!summary.assignmentId && !!summary.writtenByCaller;
    if (!keepsItsOwn && !this.requireStaffContext(true)) return;
    this.summaryForm = {
      patientId: summary.patientId,
      encounterId: summary.encounterId,
      hospitalId: summary.hospitalId,
      dischargingProviderId: summary.dischargingProviderId,
      assignmentId: summary.assignmentId ?? this.assignmentId ?? '',
      approvalRecordId: summary.approvalRecordId,
      dischargeDate: summary.dischargeDate,
      dischargeTime: summary.dischargeTime,
      disposition: summary.disposition,
      dischargeDiagnosis: summary.dischargeDiagnosis,
      hospitalCourse: summary.hospitalCourse,
      dischargeCondition: summary.dischargeCondition,
      activityRestrictions: summary.activityRestrictions,
      dietInstructions: summary.dietInstructions,
      woundCareInstructions: summary.woundCareInstructions,
      followUpInstructions: summary.followUpInstructions,
      warningSigns: summary.warningSigns,
      patientEducationProvided: summary.patientEducationProvided,
      medicationReconciliation: (summary.medicationReconciliation ?? []).map((m) => ({ ...m })),
      pendingTestResults: (summary.pendingTestResults ?? []).map((t) => ({ ...t })),
      followUpAppointments: (summary.followUpAppointments ?? []).map((f) => ({ ...f })),
      additionalNotes: summary.additionalNotes,
    };
    this.editingSummaryId.set(summary.id);
    this.selectedPatient.set({
      id: summary.patientId,
      firstName: summary.patientName?.split(' ')[0] ?? '',
      lastName: summary.patientName?.split(' ').slice(1).join(' ') ?? '',
      email: '',
      // QA D903: the picker chip identifies the patient by this hospital's MRN.
      mrn: summary.patientMrn,
    } as PatientResponse);
    this.loadEncountersFor(summary.patientId);
    this.showSummaryModal.set(true);
  }

  closeSummaryModal(): void {
    this.showSummaryModal.set(false);
  }

  /**
   * QA R117 RT-K: the day the summarised stay (or visit) began, as `yyyy-MM-dd`: the earliest discharge
   * day the server takes, bound on the date field as its `min`. A summary edited to a day before the
   * admission was saved with « Résumé mis à jour ». The day is the server's own (the first ten characters
   * of its wall-clock time), because that is the day the server compares the discharge day with. Null
   * until the visit is chosen and its list has loaded; the server refuses on the field all the same.
   */
  summaryStayStart(): string | null {
    const id = this.summaryForm.encounterId;
    const started = id ? this.patientEncounters().find((e) => e.id === id)?.encounterDate : null;
    return started && /^\d{4}-\d{2}-\d{2}/.test(started) ? started.slice(0, 10) : null;
  }

  /** `yyyy-MM-dd` shown as `dd/MM/yyyy`, as the date field writes a day. */
  private static shownDay(day: string): string {
    const [year, month, date] = day.split('-');
    return `${date}/${month}/${year}`;
  }

  submitSummary(): void {
    const fieldIds = ['summary-patient', 'summary-encounter', 'summary-date', 'summary-diagnosis'];
    refuseFields(this.host.nativeElement, [], fieldIds);
    if (!this.editingSummaryId() && !this.requireStaffContext(true)) return;
    const form = this.summaryForm;
    if (
      !form.patientId ||
      !form.encounterId ||
      !form.dischargeDate ||
      !form.dischargeDiagnosis.trim()
    ) {
      refuseFields(
        this.host.nativeElement,
        [
          ...(!form.patientId ? ['summary-patient'] : []),
          ...(!form.encounterId ? ['summary-encounter'] : []),
          ...(!form.dischargeDate ? ['summary-date'] : []),
          ...(!form.dischargeDiagnosis.trim() ? ['summary-diagnosis'] : []),
        ],
        fieldIds,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      // QA D1358: name the blank fields, not a fixed list.
      this.toast.error(
        missingRequiredMessage(this.translate, [
          { labelKey: 'DISCHARGE.PATIENT', value: form.patientId },
          { labelKey: 'DISCHARGE.ENCOUNTER', value: form.encounterId },
          { labelKey: 'DISCHARGE.DISCHARGE_DATE', value: form.dischargeDate },
          { labelKey: 'DISCHARGE.DIAGNOSIS', value: form.dischargeDiagnosis.trim() },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED'),
      );
      return;
    }
    // QA R117 RT-K: a stored day under the field's `min` is not refused by the field itself (only a day
    // typed now is), so the save checks it too and says so on the field.
    const stayStart = this.summaryStayStart();
    if (endsBeforeStart(stayStart, form.dischargeDate)) {
      const message = this.translate.instant('DISCHARGE.DATE_BEFORE_STAY', {
        date: DischargeComponent.shownDay(stayStart!),
      });
      refuseFields(this.host.nativeElement, ['summary-date'], fieldIds, message);
      this.toast.error(message);
      return;
    }
    form.hospitalId = this.hospitalId!;
    if (!this.editingSummaryId()) {
      form.dischargingProviderId = this.staffId!;
      form.assignmentId = this.assignmentId!;
    }
    this.summarySaving.set(true);
    const op = this.editingSummaryId()
      ? this.dischargeService.updateSummary(this.editingSummaryId()!, form)
      : this.dischargeService.createSummary(form);
    op.subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant(
            this.editingSummaryId() ? 'DISCHARGE.SUMMARY_UPDATED' : 'DISCHARGE.SUMMARY_CREATED',
          ),
        );
        this.summarySaving.set(false);
        this.closeSummaryModal();
        this.reloadSummariesAfterChange();
      },
      error: (err: unknown) => {
        // QA R117 RT-K: a day the server refuses (before the admission) is marked on the date field.
        const refused = refusedFieldReasons(err, {
          dischargeDate: 'summary-date',
          dischargeTime: 'summary-date',
        });
        if (refused.length > 0) {
          refuseFields(this.host.nativeElement, ['summary-date'], fieldIds, refused[0][1]);
        }
        // QA D1111: the server's localized reason (a second request, a colleague's
        // record…), the generic text only when it gives none.
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('DISCHARGE.SUMMARY_SAVE_ERROR'),
        );
        this.summarySaving.set(false);
      },
    });
  }

  openView(summary: DischargeSummary): void {
    this.viewedSummary.set(summary);
    this.showViewModal.set(true);
  }

  closeView(): void {
    this.showViewModal.set(false);
    this.viewedSummary.set(null);
  }

  openFinalize(summary: DischargeSummary): void {
    this.finalizeTarget.set(summary);
    this.finalizeSignature = '';
    this.showFinalizeModal.set(true);
  }

  closeFinalize(): void {
    this.showFinalizeModal.set(false);
    this.finalizeTarget.set(null);
  }

  submitFinalize(): void {
    refuseFields(this.host.nativeElement, [], ['finalize-signature']);
    const target = this.finalizeTarget();
    if (!target) return;
    if (!this.finalizeSignature.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['finalize-signature'],
        ['finalize-signature'],
        this.translate.instant('DISCHARGE.SIGNATURE_REQUIRED'),
      );
      this.toast.error(this.translate.instant('DISCHARGE.SIGNATURE_REQUIRED'));
      return;
    }
    this.finalizeSubmitting.set(true);
    this.dischargeService.finalizeSummary(target.id, this.finalizeSignature.trim()).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('DISCHARGE.FINALIZED_SUCCESS'));
        this.finalizeSubmitting.set(false);
        this.closeFinalize();
        this.reloadSummariesAfterChange();
      },
      error: (err: unknown) => {
        // QA D1111: the server's localized reason (a second request, a colleague's
        // record…), the generic text only when it gives none.
        this.toast.error(refusalReason(err) ?? this.translate.instant('DISCHARGE.FINALIZE_ERROR'));
        this.finalizeSubmitting.set(false);
      },
    });
  }

  openDelete(summary: DischargeSummary): void {
    this.deleteTarget.set(summary);
    this.showDeleteModal.set(true);
  }

  closeDelete(): void {
    this.showDeleteModal.set(false);
    this.deleteTarget.set(null);
  }

  submitDelete(): void {
    const target = this.deleteTarget();
    // The server judges the signed-in user; the id is only asked for by the endpoint.
    const actorId = this.staffId ?? target?.dischargingProviderId;
    if (!target || !actorId) return;
    this.deleteSubmitting.set(true);
    this.dischargeService.deleteSummary(target.id, actorId).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('DISCHARGE.SUMMARY_DELETED'));
        this.deleteSubmitting.set(false);
        this.closeDelete();
        this.reloadSummariesAfterChange();
      },
      error: (err: unknown) => {
        // QA D1111: the server's localized reason (a second request, a colleague's
        // record…), the generic text only when it gives none.
        this.toast.error(refusalReason(err) ?? this.translate.instant('DISCHARGE.DELETE_ERROR'));
        this.deleteSubmitting.set(false);
      },
    });
  }

  /* ── Dynamic rows ── */

  addMedication(): void {
    this.summaryForm.medicationReconciliation!.push({
      medicationName: '',
      dosage: '',
      frequency: '',
      reconciliationAction: 'CONTINUED',
      continueAtDischarge: true,
    });
  }

  removeMedication(index: number): void {
    this.summaryForm.medicationReconciliation!.splice(index, 1);
  }

  addPendingTest(): void {
    this.summaryForm.pendingTestResults!.push({ testType: 'LAB', testName: '', isCritical: false });
  }

  removePendingTest(index: number): void {
    this.summaryForm.pendingTestResults!.splice(index, 1);
  }

  addFollowUp(): void {
    this.summaryForm.followUpAppointments!.push({ appointmentType: '', providerName: '' });
  }

  removeFollowUp(index: number): void {
    this.summaryForm.followUpAppointments!.splice(index, 1);
  }

  /** QA D3152: a follow-up's type in the reader's words: « Suivi » for one the server wrote, else as typed. */
  followUpTypeLabel(type: string | null | undefined): string {
    const key = systemFollowUpTypeKey(type);
    return key ? this.translate.instant(key) : (type ?? '').trim();
  }

  /** QA D3152: a type the server wrote is not edited as text (its code would be shown and could be broken). */
  isSystemFollowUpType(type: string | null | undefined): boolean {
    return systemFollowUpTypeKey(type) !== null;
  }

  /* ── Patient picker ── */

  /** Hospital scope handed to the shared picker (template binding). */
  get pickerHospitalId(): string | null {
    return this.hospitalId;
  }

  onPatientPicked(p: PatientResponse | null): void {
    this.selectedPatient.set(p);
    this.summaryForm.patientId = p?.id ?? '';
    this.summaryForm.encounterId = '';
    if (p) {
      this.loadEncountersFor(p.id);
    } else {
      this.patientEncounters.set([]);
    }
  }

  private resetPatientPicker(): void {
    this.selectedPatient.set(null);
  }

  private loadEncountersFor(patientId: string): void {
    this.encounterService.list({ patientId }).subscribe({
      next: (list) => this.patientEncounters.set(list ?? []),
      error: () => this.patientEncounters.set([]),
    });
  }

  /**
   * #948 review: the reader's day (slicing the UTC string listed a 21:00 New
   * York visit under the next day). QA D1309: and the time and department,
   * so same-day visits differ; the type and status are enum labels in the
   * template (they were raw codes here).
   */
  encounterLabel(e: EncounterResponse): string {
    return encounterOptionLabel(e);
  }

  /* ── Helpers ── */

  private requireStaffContext(needsAssignment = false): boolean {
    if (
      this.staffId &&
      this.hospitalId &&
      needsAssignment &&
      !this.assignmentId &&
      !this.assignment.require()
    ) {
      // R118 M-1: only the assignment is missing (a failed read): it is read again now, and
      // the user is told to try again instead of being refused until a reload.
      this.toast.error(this.translate.instant('R118.ASSIGNMENT_NOT_LOADED'));
      return false;
    }
    if (!this.staffId || !this.hospitalId || (needsAssignment && !this.assignmentId)) {
      this.toast.error(this.translate.instant('DISCHARGE.NO_STAFF_CONTEXT'));
      return false;
    }
    return true;
  }

  statusClass(status: DischargeStatus): string {
    switch (status) {
      case 'PENDING':
        return 'status-pending';
      case 'APPROVED':
        return 'status-approved';
      case 'REJECTED':
        return 'status-rejected';
      default:
        return 'status-cancelled';
    }
  }
}
