import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { catchError, map, of, switchMap } from 'rxjs';
import { worklistCounts } from './worklist-counts';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { personName } from '../shared/pipes/person-name.pipe';
import {
  ChangeDetectionStrategy,
  Component,
  inject,
  OnInit,
  signal,
  ElementRef,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import {
  BirthPlanService,
  BirthPlanRequest,
  BirthPlanResponse,
} from '../services/birth-plan.service';
import { PatientResponse } from '../services/patient.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { NEW_TARGET, injectLateAnswers } from './late-answers';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { refusalReason } from '../shared/refusal-reason';
import { ReasonDialogComponent } from '../shared/reason-dialog/reason-dialog.component';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { missingRequiredMessage } from '../shared/required-fields';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
type BirthPlanFilter = 'all' | 'pending-review' | 'reviewed';

@Component({
  selector: 'app-birth-plan-tab',
  standalone: true,
  imports: [
    DateFieldDirective,
    DateTimePipe,
    ReasonDialogComponent,
    SubmitGuardDirective,
    ModalDialogDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    PatientPickerComponent,
  ],
  templateUrl: './birth-plan-tab.html',
  styleUrl: './maternity.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class BirthPlanTabComponent implements OnInit {
  /** The page's element (absent when the class is built outside a template, as some specs do). */
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef, { optional: true });
  private readonly birthPlanService = inject(BirthPlanService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  protected hospitalId: string | null = null;

  /** Create/update includes NURSE on the backend. */
  readonly canEdit = this.roleContext.hasAnyActiveRole([
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
  ]);
  /** Review = DOCTOR/MIDWIFE (QA D2120: a super-admin never records clinical data). */
  readonly canReview = this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR', 'ROLE_MIDWIFE']);
  /** Delete + pending-review worklist exclude NURSE. */
  readonly canDelete = this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR', 'ROLE_MIDWIFE']);
  readonly canSeePendingReview = this.roleContext.hasAnyActiveRole([
    'ROLE_DOCTOR',
    'ROLE_MIDWIFE',
    'ROLE_SUPER_ADMIN',
  ]);

  readonly counts = worklistCounts<BirthPlanFilter>();
  filter = signal<BirthPlanFilter>('all');
  plans = signal<BirthPlanResponse[]>([]);
  loading = signal(false);
  page = signal(0);
  totalPages = signal(0);
  filterPatient = signal<PatientResponse | null>(null);

  showPlanModal = signal(false);
  editingPlanId = signal<string | null>(null);
  planSaving = signal(false);
  planForm: BirthPlanRequest = this.emptyPlanForm();
  planPatient = signal<PatientResponse | null>(null);
  /** Comma-separated inputs backing the List<String> fields. */
  listInputs = this.emptyListInputs();

  viewedPlan = signal<BirthPlanResponse | null>(null);

  showReviewModal = signal(false);
  reviewTarget = signal<BirthPlanResponse | null>(null);
  reviewSignature = '';
  reviewComments = '';
  reviewBusy = signal(false);

  showDeleteConfirm = signal(false);
  deleteTarget = signal<BirthPlanResponse | null>(null);
  deleteBusy = signal(false);

  /**
   * Review of #1802: an answer that comes after another plan was opened, after another filter or page
   * was chosen, or after the tab was left, writes and names nothing here (see {@link LateAnswers}).
   */
  private readonly late = injectLateAnswers({
    // Review of #1809: a plan saved from this tab before it was left and opened again is read here.
    key: () => (this.hospitalId ? `birth-plans:${this.hospitalId}` : null),
    reread: () => this.reloadAfterChange(),
  });
  /** One per form: what it is open on, and what its fields hold (fourth review of #1809). */
  readonly planScope = this.late.form(
    () =>
      this.showPlanModal()
        ? (this.editingPlanId() ?? `${NEW_TARGET}:${this.planForm.patientId ?? ''}`)
        : null,
    () => [this.planForm, this.listInputs],
  );
  readonly reviewScope = this.late.form(
    () => (this.showReviewModal() ? (this.reviewTarget()?.id ?? null) : null),
    () => [this.reviewSignature, this.reviewComments],
  );
  private readonly deleteScope = this.late.form(() =>
    this.showDeleteConfirm() ? (this.deleteTarget()?.id ?? null) : null,
  );

  ngOnInit(): void {
    this.hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    this.load();
  }

  setFilter(filter: BirthPlanFilter): void {
    // Review of #1674: refused before the selection moves, so it keeps naming the rows shown.
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    this.filter.set(filter);
    this.page.set(0);
    this.forgetRows();
    this.load(false);
  }

  /**
   * Second review of #1809: the rows shown are those of what is chosen NOW. They are emptied the moment
   * the choice changes (a patient, a filter, a worklist), before the request: a read that then fails
   * leaves an empty table, never the earlier choice's rows and pages under the new one.
   */
  private forgetRows(): void {
    // The read still on its way was for the earlier choice.
    this.late.dropRead('list');
    this.loading.set(false);
    this.plans.set([]);
    this.totalPages.set(0);
  }

  onFilterPatientPicked(p: PatientResponse | null): void {
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    this.filterPatient.set(p);
    this.page.set(0);
    this.forgetRows();
    this.load();
  }

  prev(): void {
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    if (this.page() > 0) {
      this.page.update((p) => p - 1);
      this.load(false);
    }
  }

  next(): void {
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    if (this.page() + 1 < this.totalPages()) {
      this.page.update((p) => p + 1);
      this.load(false);
    }
  }

  private loadCounts(hospitalId: string): void {
    const patientId = this.filterPatient()?.id;
    const filters: BirthPlanFilter[] = this.canSeePendingReview
      ? ['all', 'pending-review', 'reviewed']
      : ['all', 'reviewed'];
    this.counts.load(
      Object.fromEntries(
        filters.map((filter) => [
          filter,
          () => {
            const source =
              filter === 'pending-review' && !patientId
                ? this.birthPlanService.pendingReview(hospitalId, 0, 1)
                : this.birthPlanService.search({
                    hospitalId,
                    patientId,
                    providerReviewed:
                      filter === 'reviewed'
                        ? true
                        : filter === 'pending-review'
                          ? false
                          : undefined,
                    page: 0,
                    size: 1,
                  });
            return source.pipe(map((page) => page.totalElements));
          },
        ]),
      ),
    );
  }

  /**
   * r101 follow-up (date-guarded loaders): a read the reader asks for (Refresh, Retry, a filter, a
   * tab, a page) never happens while a date field on screen shows a day the field refuses: it
   * would read with the last accepted one. A re-read after a change (a save, a delete) stays
   * unchecked and re-reads what was already loaded.
   */
  load(refreshCounts = true): void {
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    this.reloadAfterChange(refreshCounts);
  }

  reloadAfterChange(refreshCounts = true): void {
    if (!this.hospitalId) return;
    if (refreshCounts) this.loadCounts(this.hospitalId);
    const filter = this.filter();
    if (filter === 'pending-review' && !this.canSeePendingReview) return;
    this.loading.set(true);
    // The dedicated pending-review endpoint takes no patientId, so with a
    // patient selected it would silently list every patient's pending plans
    // under a patient-filtered UI. Use the search endpoint (which supports
    // both filters) whenever a patient is picked.
    const patientId = this.filterPatient()?.id;
    const source =
      filter === 'pending-review' && !patientId
        ? this.birthPlanService.pendingReview(this.hospitalId ?? undefined, this.page())
        : this.birthPlanService.search({
            hospitalId: this.hospitalId ?? undefined,
            patientId,
            providerReviewed:
              filter === 'reviewed' ? true : filter === 'pending-review' ? false : undefined,
            page: this.page(),
            size: 20,
          });
    // The list of the filter and page chosen last: an answer for an earlier choice is dropped.
    const current = this.late.beginSharedRead('list');
    source.subscribe({
      next: (result) => {
        if (!current()) return;
        this.plans.set(result?.content ?? []);
        // Review of #1809: the detail left open is the same record: a list read again brings it up to date.
        this.viewedPlan.update(
          (shown) => (result?.content ?? []).find((plan) => plan.id === shown?.id) ?? shown,
        );
        this.totalPages.set(result?.totalPages ?? 0);
        this.loading.set(false);
      },
      error: () => {
        if (!current()) return;
        this.toast.error(this.translate.instant('BIRTH_PLAN.LOAD_ERROR'));
        this.loading.set(false);
      },
    });
  }

  /* ── Create / edit ── */

  emptyPlanForm(): BirthPlanRequest {
    return {
      patientId: '',
      hospitalId: '',
      introduction: {},
      deliveryPreferences: {},
      painManagement: {},
      deliveryRoomEnvironment: {},
      postpartumPreferences: {},
      additionalWishes: '',
      flexibilityAcknowledgment: false,
      discussedWithProvider: false,
    };
  }

  emptyListInputs(): {
    unmedicated: string;
    medicated: string;
    supportPersons: string;
    comfortItems: string;
  } {
    return { unmedicated: '', medicated: '', supportPersons: '', comfortItems: '' };
  }

  openCreatePlan(): void {
    this.planForm = this.emptyPlanForm();
    this.listInputs = this.emptyListInputs();
    this.editingPlanId.set(null);
    this.planPatient.set(null);
    this.planSnapshot = JSON.stringify([this.planForm, this.listInputs]);
    this.showPlanModal.set(true);
    this.planScope.opened();
  }

  openEditPlan(plan: BirthPlanResponse): void {
    this.planForm = {
      patientId: plan.patientId,
      hospitalId: plan.hospitalId,
      introduction: { ...(plan.introduction ?? {}) },
      deliveryPreferences: { ...(plan.deliveryPreferences ?? {}) },
      painManagement: { ...(plan.painManagement ?? {}) },
      deliveryRoomEnvironment: { ...(plan.deliveryRoomEnvironment ?? {}) },
      postpartumPreferences: { ...(plan.postpartumPreferences ?? {}) },
      additionalWishes: plan.additionalWishes ?? '',
      flexibilityAcknowledgment: plan.flexibilityAcknowledgment ?? false,
      discussedWithProvider: plan.discussedWithProvider ?? false,
    };
    this.listInputs = {
      unmedicated: (plan.painManagement?.unmedicatedTechniques ?? []).join(', '),
      medicated: (plan.painManagement?.medicatedOptions ?? []).join(', '),
      supportPersons: (plan.deliveryRoomEnvironment?.supportPersons ?? []).join(', '),
      comfortItems: (plan.deliveryRoomEnvironment?.comfortItems ?? []).join(', '),
    };
    this.editingPlanId.set(plan.id);
    this.planPatient.set(
      plan.patientId
        ? ({
            id: plan.patientId,
            firstName: plan.introduction?.patientName ?? '',
            lastName: '',
            email: '',
          } as PatientResponse)
        : null,
    );
    this.planSnapshot = JSON.stringify([this.planForm, this.listInputs]);
    this.showPlanModal.set(true);
    this.planScope.opened();
  }

  private planSnapshot = '';

  private readonly discardPlan = inject(ConfirmService);

  async requestPlanClose(): Promise<void> {
    const form = this.planForm;
    const state = JSON.stringify([form, this.listInputs]);
    if (
      state !== this.planSnapshot &&
      !(await this.discardPlan.ask({ titleKey: 'BIRTH_PLAN.DISCARD_EDIT' }))
    )
      return;
    if (this.planForm === form && JSON.stringify([form, this.listInputs]) === state)
      this.closePlanModal();
  }

  closePlanModal(): void {
    this.showPlanModal.set(false);
  }

  onPlanPatientPicked(p: PatientResponse | null): void {
    // Review of #1809: another patient in the dialog is another plan being written (the patient is
    // part of what the form is open on): a save sent for the first one leaves this dialog alone.
    this.planPatient.set(p);
    this.planForm.patientId = p?.id ?? '';
    if (p && !this.planForm.introduction.patientName) {
      this.planForm.introduction.patientName = personName(p);
    }
  }

  private splitList(value: string): string[] | undefined {
    const items = value
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean);
    return items.length ? items : undefined;
  }

  submitPlan(): void {
    if (this.late.refuses(this.planScope)) return;
    const form = this.planForm;
    if (
      !form.patientId ||
      !form.introduction.patientName?.trim() ||
      !form.introduction.expectedDueDate ||
      !form.flexibilityAcknowledgment
    ) {
      // QA D1358: name the blank fields, not a fixed list.
      this.toast.error(
        missingRequiredMessage(this.translate, [
          { labelKey: 'MATERNITY.PATIENT', value: form.patientId },
          { labelKey: 'BIRTH_PLAN.PATIENT_NAME', value: form.introduction.patientName?.trim() },
          { labelKey: 'MATERNITY.EDD', value: form.introduction.expectedDueDate },
          // An unticked box is a blank field.
          { labelKey: 'BIRTH_PLAN.FLEXIBILITY', value: form.flexibilityAcknowledgment || null },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED'),
      );
      return;
    }
    form.hospitalId = this.hospitalId ?? undefined;
    form.painManagement!.unmedicatedTechniques = this.splitList(this.listInputs.unmedicated);
    form.painManagement!.medicatedOptions = this.splitList(this.listInputs.medicated);
    form.deliveryRoomEnvironment!.supportPersons = this.splitList(this.listInputs.supportPersons);
    form.deliveryRoomEnvironment!.comfortItems = this.splitList(this.listInputs.comfortItems);
    const settle = this.late.beginSave(this.planSaving, this.planScope, () =>
      this.reloadAfterChange(),
    );
    const editingId = this.editingPlanId();
    const op = editingId
      ? this.birthPlanService.update(editingId, form)
      : this.birthPlanService.create(form);
    op.subscribe({
      next: () =>
        settle('saved', () => {
          this.toast.success(
            this.translate.instant(editingId ? 'BIRTH_PLAN.UPDATED' : 'BIRTH_PLAN.CREATED'),
          );
          this.closePlanModal();
          this.reloadAfterChange();
        }),
      error: (err: unknown) =>
        settle('failed', () => {
          this.toast.error(refusalReason(err) ?? this.translate.instant('BIRTH_PLAN.SAVE_ERROR'));
        }),
    });
  }

  /* ── Detail / review / delete ── */

  openPlan(plan: BirthPlanResponse): void {
    this.viewedPlan.set(plan);
  }

  closePlan(): void {
    this.viewedPlan.set(null);
  }

  openReview(plan: BirthPlanResponse): void {
    this.reviewTarget.set(plan);
    this.reviewSignature = '';
    this.reviewComments = '';
    this.showReviewModal.set(true);
    this.reviewScope.opened();
  }

  closeReview(): void {
    this.showReviewModal.set(false);
    this.reviewTarget.set(null);
  }

  submitReview(): void {
    const plan = this.reviewTarget();
    if (this.late.refuses(this.reviewScope)) return;
    if (!plan || !this.reviewSignature.trim()) {
      this.toast.error(this.translate.instant('BIRTH_PLAN.SIGNATURE_REQUIRED'));
      return;
    }
    const settle = this.late.beginSave(this.reviewBusy, this.reviewScope, () =>
      this.reloadAfterChange(),
    );
    this.birthPlanService
      .review(plan.id, true, this.reviewSignature.trim(), this.reviewComments.trim() || undefined)
      .subscribe({
        next: () =>
          settle('saved', () => {
            this.toast.success(this.translate.instant('BIRTH_PLAN.REVIEWED_SUCCESS'));
            this.closeReview();
            this.reloadAfterChange();
          }),
        error: (err: unknown) =>
          settle('failed', () => {
            this.toast.error(
              refusalReason(err) ?? this.translate.instant('BIRTH_PLAN.REVIEW_ERROR'),
            );
          }),
      });
  }

  confirmDelete(plan: BirthPlanResponse): void {
    this.deleteTarget.set(plan);
    this.showDeleteConfirm.set(true);
  }

  closeDelete(): void {
    this.showDeleteConfirm.set(false);
    this.deleteTarget.set(null);
  }

  /** QA D1241: a provider reviewed or signed the plan: it is withdrawn, never deleted. */
  isReviewed(plan: BirthPlanResponse): boolean {
    return !!plan.providerReviewed || !!plan.providerSignatureDate;
  }

  /**
   * QA D1241: the plan is removed with the reason given. The answer (204)
   * does not say whether it was deleted or withdrawn, so the plan is read
   * back: a withdrawn plan is still there with its withdrawal date, a deleted
   * one is gone (404). The toast says which.
   */
  submitDelete(reason: string): void {
    const plan = this.deleteTarget();
    if (!plan) return;
    const settle = this.late.beginSave(this.deleteBusy, this.deleteScope, () =>
      this.reloadAfterChange(),
    );
    this.birthPlanService
      .delete(plan.id, reason)
      .pipe(
        // Removed: read back to say which way (one answer, so one place where a late one is dropped).
        switchMap(() =>
          this.birthPlanService.getById(plan.id).pipe(
            map((kept) => (kept?.withdrawnAt ? 'BIRTH_PLAN.WITHDRAWN' : 'BIRTH_PLAN.REMOVED')),
            catchError((err: unknown) =>
              of(
                (err as { status?: number } | null)?.status === 404
                  ? 'BIRTH_PLAN.DELETED'
                  : 'BIRTH_PLAN.REMOVED',
              ),
            ),
          ),
        ),
      )
      .subscribe({
        next: (key) =>
          settle('saved', () => {
            this.toast.success(this.translate.instant(key));
            this.closeDelete();
            this.reloadAfterChange();
          }),
        error: (err: unknown) =>
          settle('failed', () => {
            this.toast.error(
              refusalReason(err) ?? this.translate.instant('BIRTH_PLAN.DELETE_ERROR'),
            );
          }),
      });
  }
}
