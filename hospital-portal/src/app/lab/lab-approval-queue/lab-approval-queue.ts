import { RoleContextService } from '../../core/role-context.service';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { HospitalOfPipe } from '../../shared/hospital-names/hospital-of.pipe';
import { allRows } from '../../shared/all-pages';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import {
  Component,
  computed,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import {
  LabQcEvent,
  LabService,
  LabTestDefinition,
  LabTestDefinitionApprovalRequest,
  LabTestValidationStudy,
  LabTestValidationStudyRequest,
  ValidationStudyType,
} from '../../services/lab.service';
import { AuthService } from '../../auth/auth.service';
import { ToastService } from '../../core/toast.service';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { localDateString } from '../../shared/date-utils';

import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';
import { refusalReason } from '../../shared/refusal-reason';
import { buildLeveyJenningsGroups } from '../shared/levey-jennings';
import { LeveyJenningsChartComponent } from '../shared/levey-jennings-chart.component';

import { DateFieldDirective } from '../../shared/forms/date-field.directive';
import { textMatches } from '../../shared/person-search';
@Component({
  selector: 'app-lab-approval-queue',
  standalone: true,
  imports: [
    DateFieldDirective,
    DateTimePipe,
    HospitalOfPipe,
    SubmitGuardDirective,
    ModalDialogDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
    LeveyJenningsChartComponent,
  ],
  templateUrl: './lab-approval-queue.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './lab-approval-queue.scss',
})
export class LabApprovalQueueComponent implements OnInit {
  private readonly roleContext = inject(RoleContextService);
  protected scopeName(): string | null {
    const id = this.roleContext.effectiveHospitalIdForRequest?.();
    if (!id) return null;
    return (
      this.roleContext.workHospitals?.find((h) => h.id === id)?.name ??
      (this.roleContext.activeHospitalId === id ? this.roleContext.activeHospitalName?.() : null)
    );
  }
  private readonly labService = inject(LabService);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  loading = signal(true);
  definitions = signal<LabTestDefinition[]>([]);
  filtered = signal<LabTestDefinition[]>([]);
  searchTerm = '';

  activeStatusFilter = signal<LabTestDefinition['approvalStatus'] | 'ALL'>('ALL');

  readonly isLabDirector = this.auth.hasAnyRole(['ROLE_LAB_DIRECTOR']);
  readonly isQualityManager = this.auth.hasAnyRole(['ROLE_QUALITY_MANAGER']);
  readonly isSuperAdmin = this.auth.hasAnyRole(['ROLE_SUPER_ADMIN']);
  /** D124: who may move an APPROVED definition to ACTIVE (mirrors the server). */
  readonly canActivate = this.auth.hasAnyRole([
    'ROLE_LAB_DIRECTOR',
    'ROLE_LAB_MANAGER',
    'ROLE_SUPER_ADMIN',
  ]);

  /** QA D534: the signed-in user's id, to keep the four-eyes steps off their own submission. */
  private readonly currentUserId = this.auth.getUserId();

  /** QA D534: the submitter is never offered the QA pass or the approval (the server refuses it). */
  isOwnSubmission(def: LabTestDefinition): boolean {
    return !!this.currentUserId && !!def.submittedById && def.submittedById === this.currentUserId;
  }

  /** QA D722: the signed-in user did this definition's QA review. */
  isOwnReview(def: LabTestDefinition): boolean {
    return !!this.currentUserId && !!def.reviewedById && def.reviewedById === this.currentUserId;
  }

  /**
   * QA D707 / D722, mirroring the server: the QA reviewer approves only when the server
   * says so (the sole-director exception); otherwise any director who did not review may
   * approve, the submitter included, because an independent reviewer stands between them.
   * With no recorded reviewer, the submitter may not approve.
   */
  canApprove(def: LabTestDefinition): boolean {
    if (this.isOwnReview(def)) {
      return def.reviewerMayApprove === true;
    }
    return !!def.reviewedById || !this.isOwnSubmission(def);
  }

  // Approval modal
  showApprovalModal = signal(false);
  approvalTarget = signal<LabTestDefinition | null>(null);
  approvalAction = signal<LabTestDefinitionApprovalRequest['action'] | ''>('');
  approvalRejectionReason = signal('');
  processingApproval = signal(false);

  // ── Validation study detail panel ──────────────────────────────────
  selectedDefinition = signal<LabTestDefinition | null>(null);
  validationStudies = signal<LabTestValidationStudy[]>([]);
  loadingStudies = signal(false);

  // ── QC control chart ───────────────────────────────────────────────
  qcEvents = signal<LabQcEvent[]>([]);
  loadingQc = signal(false);
  readonly qcChartGroups = computed(() => buildLeveyJenningsGroups(this.qcEvents()));

  // Add-study form
  showStudyModal = signal(false);
  savingStudy = signal(false);
  studyForm: LabTestValidationStudyRequest = this.emptyStudyForm();

  readonly studyTypes: ValidationStudyType[] = [
    'PRECISION',
    'ACCURACY',
    'REFERENCE_RANGE',
    'METHOD_COMPARISON',
    'INTERFERENCE',
    'CARRYOVER',
    'LINEARITY',
  ];

  ngOnInit(): void {
    this.loadQueue();
  }

  loadQueue(): void {
    this.loading.set(true);
    // Fetch all pending definitions (both PENDING_QA_REVIEW and PENDING_DIRECTOR_APPROVAL).
    // QA D1347: every definition (all pages), not the first 200.
    allRows((page, size) => this.labService.searchTestDefinitions({ page, size })).subscribe({
      next: (content) => {
        const pending = content.filter(
          (d) =>
            d.approvalStatus === 'PENDING_QA_REVIEW' ||
            d.approvalStatus === 'PENDING_DIRECTOR_APPROVAL' ||
            d.approvalStatus === 'APPROVED' ||
            d.approvalStatus === 'DRAFT' ||
            // QA D417: a rejected definition is corrected and resubmitted from here.
            d.approvalStatus === 'REJECTED',
        );
        this.definitions.set(pending);
        this.applyFilter();
        this.loading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('LAB_APPROVAL.TOAST.LOAD_QUEUE_FAILED'));
        this.loading.set(false);
      },
    });
  }

  setStatusFilter(status: LabTestDefinition['approvalStatus'] | 'ALL'): void {
    this.activeStatusFilter.set(status);
    this.applyFilter();
  }

  applyFilter(): void {
    let list = this.definitions();
    const status = this.activeStatusFilter();
    if (status !== 'ALL') {
      list = list.filter((d) => d.approvalStatus === status);
    }
    const term = this.searchTerm.toLowerCase().trim();
    if (term) {
      list = list.filter(
        (d) =>
          textMatches(d.testName, term) ||
          textMatches(d.testCode, term) ||
          textMatches(d.category, term),
      );
    }
    this.filtered.set(list);
  }

  countByStatus(status: LabTestDefinition['approvalStatus']): number {
    return this.definitions().filter((d) => d.approvalStatus === status).length;
  }

  // ── Approval modal ──────────────────────────────────────────────────

  openApprovalModal(
    def: LabTestDefinition,
    action: LabTestDefinitionApprovalRequest['action'],
  ): void {
    this.approvalTarget.set(def);
    this.approvalAction.set(action);
    this.approvalRejectionReason.set('');
    this.showApprovalModal.set(true);
  }

  closeApprovalModal(): void {
    this.showApprovalModal.set(false);
    this.approvalTarget.set(null);
    this.approvalAction.set('');
    this.approvalRejectionReason.set('');
  }

  submitApprovalAction(): void {
    const def = this.approvalTarget();
    const action = this.approvalAction() as LabTestDefinitionApprovalRequest['action'];
    if (!def || !action) return;

    const req: LabTestDefinitionApprovalRequest = { action };
    if (action === 'REJECT') {
      req.rejectionReason = this.approvalRejectionReason();
    }

    this.processingApproval.set(true);
    this.labService.submitApprovalAction(def.id, req).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('LAB_APPROVAL.TOAST.ACTION_RECORDED'));
        this.closeApprovalModal();
        this.processingApproval.set(false);
        this.loadQueue();
      },
      error: (err: { error?: { message?: string } }) => {
        // QA D534: the server's reason (four-eyes, missing range…) is shown, not a generic failure.
        this.toast.error(
          err?.error?.message || this.translate.instant('LAB_APPROVAL.TOAST.ACTION_FAILED'),
        );
        this.processingApproval.set(false);
      },
    });
  }

  // ── Definition detail panel ────────────────────────────────────────

  viewDefinition(def: LabTestDefinition): void {
    this.selectedDefinition.set(def);
    this.validationStudies.set([]);
    this.qcEvents.set([]);

    this.loadingStudies.set(true);
    this.labService.getValidationStudies(def.id).subscribe({
      next: (studies) => {
        this.validationStudies.set(studies);
        this.loadingStudies.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('LAB_APPROVAL.TOAST.STUDIES_LOAD_FAILED'));
        this.loadingStudies.set(false);
      },
    });

    this.loadingQc.set(true);
    this.labService.getQcEventsByDefinition(def.id).subscribe({
      next: (events) => {
        this.qcEvents.set(events);
        this.loadingQc.set(false);
      },
      error: () => {
        this.loadingQc.set(false);
      },
    });
  }

  closeDetail(): void {
    this.selectedDefinition.set(null);
    this.validationStudies.set([]);
    this.qcEvents.set([]);
  }

  // ── Add-study modal ────────────────────────────────────────────────

  emptyStudyForm(): LabTestValidationStudyRequest {
    return {
      studyType: 'PRECISION',
      studyDate: localDateString(),
      passed: false,
    };
  }

  openStudyModal(): void {
    this.studyForm = this.emptyStudyForm();
    this.showStudyModal.set(true);
  }

  closeStudyModal(): void {
    this.showStudyModal.set(false);
  }

  saveStudy(): void {
    const def = this.selectedDefinition();
    if (!def) return;
    this.savingStudy.set(true);
    this.labService.createValidationStudy(def.id, this.studyForm).subscribe({
      next: (study) => {
        this.validationStudies.update((list) => [study, ...list]);
        this.toast.success(this.translate.instant('LAB_APPROVAL.TOAST.STUDY_RECORDED'));
        this.closeStudyModal();
        this.savingStudy.set(false);
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('LAB_APPROVAL.TOAST.STUDY_SAVE_FAILED'),
        );
        this.savingStudy.set(false);
      },
    });
  }

  deleteStudy(study: LabTestValidationStudy): void {
    this.labService.deleteValidationStudy(study.id).subscribe({
      next: () => {
        this.validationStudies.update((list) => list.filter((s) => s.id !== study.id));
        this.toast.success(this.translate.instant('LAB_APPROVAL.TOAST.STUDY_REMOVED'));
      },
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('LAB_APPROVAL.TOAST.STUDY_REMOVE_FAILED'),
        ),
    });
  }

  studyPassedClass(passed: boolean): string {
    return passed ? 'status-badge status-completed' : 'status-badge status-cancelled';
  }

  getApprovalStatusClass(status: string): string {
    const base = 'status-badge status-' + (status || '').toLowerCase();
    return base;
  }
}
