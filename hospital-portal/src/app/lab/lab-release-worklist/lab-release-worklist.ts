import {
  Component,
  ElementRef,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { LabCorrectionBadgeComponent } from '../shared/lab-correction-badge.component';
import { Subject, of } from 'rxjs';
import { catchError, map, switchMap } from 'rxjs/operators';

import {
  LabQcHold,
  LabResultPage,
  LabResultResponse,
  LabService,
} from '../../services/lab.service';
import { RoleContextService } from '../../core/role-context.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { AuthService } from '../../auth/auth.service';
import { ToastService } from '../../core/toast.service';
import { shortOrderCode } from '../../shared/lab/order-code';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { statResultNeedsReview } from '../../shared/work-ageing';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { labSeverityFlag, labReleaseNeedsReview } from '../shared/lab-severity';
import { LabValuePipe } from '../shared/lab-value.pipe';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { LabPanelValuesComponent } from '../shared/lab-panel-values.component';
import { nowLocalDatetime, toServerDateTime } from '../../shared/date-utils';
import { refusalReason, refusedFieldReasons } from '../../shared/refusal-reason';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { DateTimeFieldComponent } from '../../shared/forms/date-time-field.component';
import { FormsModule } from '@angular/forms';

/**
 * Release worklist (B14).
 *
 * <p>Wave 1 made release a human act: with
 * `hms.lab.auto-verification.enabled=false` — the default — a result, whether
 * an analyzer sent it or somebody typed it, stays unreleased until a member of
 * the laboratory says it may be acted on. `GET /lab-results/pending-release`
 * was built for exactly that queue and no web surface called it, so on the
 * portal a result waiting for release was invisible: nothing listed it,
 * nothing counted it, and it waited for ever.
 *
 * <p><b>Why a screen and not a tab on the approval queue.</b>
 * `lab-approval-queue` reads like a neighbour but is not one: it is the
 * catalogue workflow — `LabTestDefinition` rows moving through QA review and
 * director approval, with validation studies and Levey-Jennings charts. It
 * shares no row type, no endpoint and no audience rule with a queue of
 * patients' results. A tab there would have been two screens in one file.
 *
 * <p>Who sees what: the endpoint admits the five laboratory roles (and a
 * super-admin, through `RoleExpansion.SUPER_ADMIN_INHERITS`), while release
 * admits four (`LabResultAuthority.RELEASE_EXPRESSION`). A technician and a
 * quality manager therefore read this queue and get no release control — that
 * is deliberate, not an oversight, and a spec pins it.
 */
@Component({
  selector: 'app-lab-release-worklist',
  standalone: true,
  imports: [
    FormsModule,
    DateTimeFieldComponent,
    SubmitGuardDirective,
    LabPanelValuesComponent,
    LabCorrectionBadgeComponent,
    ModalDialogDirective,
    ServerTimePipe,
    DateTimePipe,
    EnumLabelPipe,
    LabValuePipe,
    CommonModule,
    TranslateModule,
  ],
  templateUrl: './lab-release-worklist.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrl: './lab-release-worklist.scss',
})
export class LabReleaseWorklistComponent implements OnInit {
  readonly capabilities = inject(ActingCapabilitiesService);
  readonly statResultNeedsReview = statResultNeedsReview;
  /** QA D227: a readable order code, not the raw id. */
  readonly shortOrderCode = shortOrderCode;
  private readonly labService = inject(LabService);
  private readonly roleContext = inject(RoleContextService);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /** r63 D2305: the release fields a refusal can name, by their control. */
  private static readonly RELEASE_FIELD_IDS: Readonly<Record<string, string>> = {
    criticalCommunicatedTo: 'release-critical-to',
    criticalCommunicatedAt: 'release-critical-at',
    criticalReadBack: 'release-critical-read-back',
  };

  /**
   * POST /lab-results/{id}/release — LabResultAuthority.RELEASE_EXPRESSION.
   *
   * <p>Read live on every call, never captured into a field at construction:
   * a role snapshot taken in the constructor survives a hospital-scope change
   * and then answers for the hospital the user has left (the defect fixed on
   * this same button in #723).
   */
  private static readonly RELEASE_ROLES = [
    'ROLE_LAB_SCIENTIST',
    'ROLE_LAB_MANAGER',
    'ROLE_LAB_DIRECTOR',
    'ROLE_SUPER_ADMIN',
  ];

  readonly pageSize = 25;

  loading = signal(true);
  error = signal<string | null>(null);
  page = signal<LabResultPage | null>(null);
  pageIndex = signal(0);

  /** The row whose release is being confirmed; null when no dialog is open. */
  releaseTarget = signal<LabResultResponse | null>(null);
  /** Id of the row being released, so the control cannot double-fire. */
  releasingId = signal<string | null>(null);
  /** Why the last release attempt failed — shown in the dialog, which stays open. */
  releaseError = signal<string | null>(null);
  /** What the last successful release was, so the screen says what happened. */
  justReleased = signal<{ patient: string; test: string } | null>(null);

  /** r63 D2305: who was told about a critical result, when, and what they read back. */
  criticalTo = signal('');
  /** Wall clock, bound to its datetime-local input; converted when sent. */
  criticalAt: string = nowLocalDatetime();
  criticalReadBack = signal('');
  /**
   * r63 D2304: the API refused the release because the test's latest QC run
   * was rejected; holds the server's explanation, and the dialog then asks
   * for the override reason.
   */
  qcOverrideNotice = signal<string | null>(null);
  qcOverrideReason = signal('');

  /**
   * r63 D2305: critical rows first (QA said the queue read oldest-first with
   * a critical K buried in it), then the server's order, within the page.
   */
  rows = computed(() => {
    const content = this.page()?.content ?? [];
    return [...content].sort((a, b) => Number(this.isCritical(b)) - Number(this.isCritical(a)));
  });
  totalAwaiting = computed(() => this.page()?.totalElements ?? 0);
  totalPages = computed(() => {
    const p = this.page();
    if (!p) {
      return 1;
    }
    return Math.max(1, p.totalPages || Math.ceil(p.totalElements / this.pageSize));
  });

  /**
   * Reads are serialised through one stream and a `switchMap`, so only the
   * newest ever lands.
   *
   * <p>Independent subscriptions raced: a manual refresh started while the
   * confirmation dialog was open is still in flight when the release
   * succeeds and triggers its own read, and if the older read resolves last
   * its snapshot — taken before the release — wins, putting the released row
   * back on the queue with a live Release button. The older request is now
   * cancelled rather than believed.
   */
  private readonly reload = new Subject<void>();

  constructor() {
    this.reload
      .pipe(
        switchMap(() =>
          this.labService.listPendingRelease(this.pageIndex(), this.pageSize).pipe(
            map((page) => ({ page, error: null as unknown })),
            // Caught inside the inner observable: an error escaping to the
            // outer stream would complete it and kill every later read.
            catchError((error: unknown) => of({ page: null, error })),
          ),
        ),
        takeUntilDestroyed(),
      )
      .subscribe(({ page, error }) => {
        if (error || !page) {
          // Never render a refusal or an outage as an empty queue: "nothing
          // to release" and "we could not ask" are opposite facts for a
          // laboratory.
          console.error('Failed to load the lab release worklist', error);
          this.page.set(null);
          this.error.set(this.translate.instant('LAB_RELEASE.LOAD_ERROR'));
          this.loading.set(false);
          return;
        }
        this.page.set(page);
        this.loading.set(false);
        // Releasing the last row of the last page leaves the reader on a page
        // that no longer exists — an empty queue that is not empty. Step back
        // once and re-read; pageIndex only ever decreases here, so this ends.
        if (page.content.length === 0 && this.pageIndex() > 0 && page.totalElements > 0) {
          this.pageIndex.set(this.pageIndex() - 1);
          this.load();
        }
      });
  }

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    // Opening the page, Refresh and Retry also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    this.loading.set(true);
    this.error.set(null);
    this.reload.next();
  }

  /**
   * Whether to offer the release control for this row.
   *
   * <p>Two gates, both the backend's: the role list on the endpoint, read live
   * from the active role context; and B1's rule that releasing is the running
   * laboratory's attestation of its own work. The queue is already the
   * performing hospital's (`findPendingReleaseHandledBy` coalesces the
   * performing hospital with the ordering one), so the second check should
   * never fire here — it is kept because a control that answers 400 to the
   * person it was shown to teaches them to distrust the screen, and the queue
   * predicate is not this component's to guarantee.
   */
  returnTarget = signal<LabResultResponse | null>(null);
  returnReason = '';

  askReturn(row: LabResultResponse): void {
    if (!this.canReleaseResult(row) || !row.enteredByUserId || this.releasingId()) return;
    this.returnReason = '';
    this.releaseError.set(null);
    this.returnTarget.set(row);
  }

  cancelReturn(): void {
    if (!this.releasingId()) this.returnTarget.set(null);
  }

  confirmReturn(): void {
    const target = this.returnTarget();
    const reason = this.returnReason.trim();
    if (
      !target ||
      !this.canReleaseResult(target) ||
      !reason ||
      reason.length > 500 ||
      this.releasingId()
    )
      return;
    if (target.workflowVersion == null) {
      this.releaseError.set(this.translate.instant('LAB_RELEASE.LOAD_ERROR'));
      this.load();
      return;
    }
    this.releasingId.set(target.id);
    this.labService.returnForCorrection(target.id, reason, target.workflowVersion).subscribe({
      next: () => {
        this.releasingId.set(null);
        this.returnTarget.set(null);
        this.toast.success(this.translate.instant('LAB_RELEASE.RETURNED'));
        this.load();
      },
      error: (error: unknown) => {
        this.releasingId.set(null);
        this.releaseError.set(
          refusalReason(error) ?? this.translate.instant('LAB_RELEASE.RETURN_ERROR'),
        );
      },
    });
  }

  canReleaseResult(r: LabResultResponse): boolean {
    if (r.released || r.returnReason || this.isSelfRelease(r)) {
      return false;
    }
    return this.hasReleaseAuthority() && !this.releaseBelongsElsewhere(r);
  }

  /**
   * The reader holds a role the release endpoint admits — read live, never a
   * field captured while the component was built.
   */
  hasReleaseAuthority(): boolean {
    return (
      this.capabilities.canWrite('clinicalWrite') &&
      this.roleContext.hasAnyActiveRole(LabReleaseWorklistComponent.RELEASE_ROLES)
    );
  }

  /**
   * The row is another laboratory's to release (B1).
   *
   * <p>Separate from {@link canReleaseResult} so the screen can say WHICH
   * reason applies, and the template asks for it only once the reader has the
   * authority: telling a technician — who may not release anything, anywhere
   * — that this one belongs to another laboratory would send them chasing a
   * hospital that is not the obstacle.
   */
  releaseBelongsElsewhere(r: LabResultResponse): boolean {
    const performing = r.performingHospitalId;
    if (!performing || this.roleContext.isSuperAdmin()) {
      return false;
    }
    return performing !== this.roleContext.effectiveHospitalIdForRequest();
  }

  /** Releasing is a clinical attestation: it is confirmed, never one click. */
  askRelease(r: LabResultResponse): void {
    if (!this.canReleaseResult(r) || this.releasingId()) {
      return;
    }
    this.releaseError.set(null);
    // The previous release's banner goes with the previous release. Left up,
    // a green "X released" would sit beside the red refusal of the next one.
    this.justReleased.set(null);
    this.criticalTo.set('');
    this.criticalAt = nowLocalDatetime();
    this.criticalReadBack.set('');
    this.qcOverrideNotice.set(null);
    this.qcOverrideReason.set('');
    this.releaseTarget.set(r);
  }

  /** r63 D2305: releasing this critical result needs who, when and the read-back. */
  criticalCommunicationMissing(r: LabResultResponse): boolean {
    return (
      this.isCritical(r) &&
      (!this.criticalTo().trim() || !this.criticalAt || !this.criticalReadBack().trim())
    );
  }

  /**
   * r63 D2304 / r65 D2613: this release needs a documented QC override: the
   * worklist row already says a rejected run holds it, or the API refused it.
   */
  qcOverrideRequired(r: LabResultResponse | null = this.releaseTarget()): boolean {
    return this.qcOverrideNotice() !== null || !!r?.qcHold;
  }

  /** r63 D2304: the QC override is needed and no reason has been given yet. */
  qcOverrideMissing(): boolean {
    return this.qcOverrideRequired() && !this.qcOverrideReason().trim();
  }

  /**
   * r65 D2614: the age at today in whole years (months under two), for the
   * identity line of a critical call; null when the birth date is unknown.
   */
  patientAge(r: LabResultResponse): { key: string; n: number } | null {
    // A calendar date (LocalDate "YYYY-MM-DD"), not a server time: read as a local date.
    const parts = /^(\d{4})-(\d{2})-(\d{2})$/.exec(r.patientDateOfBirth ?? '');
    const dob = parts ? new Date(Number(parts[1]), Number(parts[2]) - 1, Number(parts[3])) : null;
    if (!dob || Number.isNaN(dob.getTime())) {
      return null;
    }
    const now = new Date();
    let months = (now.getFullYear() - dob.getFullYear()) * 12 + (now.getMonth() - dob.getMonth());
    if (now.getDate() < dob.getDate()) {
      months -= 1;
    }
    if (months < 0) {
      return null;
    }
    return months < 24
      ? { key: 'LAB_RELEASE.AGE_MONTHS', n: months }
      : { key: 'LAB_RELEASE.AGE_YEARS', n: Math.floor(months / 12) };
  }

  /** r65 D2613: the label key of the rejected run's control level. */
  qcLevelKey(hold: LabQcHold): string {
    return hold.qcLevel === 'LOW_CONTROL'
      ? 'LAB_RELEASE.QC_LEVEL_LOW'
      : 'LAB_RELEASE.QC_LEVEL_HIGH';
  }

  /** r65 D2614: the row has something to identify the patient by beyond the name. */
  hasPatientIdentity(r: LabResultResponse): boolean {
    return !!(r.patientMrn || r.patientDateOfBirth || r.patientGender);
  }

  inputValue(event: Event): string {
    return (event.target as HTMLInputElement | HTMLTextAreaElement | null)?.value ?? '';
  }

  cancelRelease(): void {
    if (this.releasingId()) {
      return;
    }
    this.releaseTarget.set(null);
    this.releaseError.set(null);
    this.qcOverrideNotice.set(null);
  }

  isSelfRelease(r: LabResultResponse): boolean {
    const me = this.auth.getUserId();
    return !!me && !!r.enteredByUserId && r.enteredByUserId === me;
  }

  confirmRelease(): void {
    const target = this.releaseTarget();
    if (
      !target ||
      !this.canReleaseResult(target) ||
      this.releasingId() ||
      this.criticalCommunicationMissing(target) ||
      this.qcOverrideMissing()
    ) {
      return;
    }
    if (target.workflowVersion == null) {
      this.releaseError.set(this.translate.instant('LAB_RELEASE.LOAD_ERROR'));
      this.load();
      return;
    }
    // The in-flight guard is set BEFORE the call is dispatched; a guard read
    // after the dispatch guards nothing (the #443 lesson).
    this.releasingId.set(target.id);
    this.releaseError.set(null);

    // QA D1092: the dialog shows the "not graded" warning for such a result,
    // so confirming it is the reviewed release the API asks for.
    const release = {
      workflowVersion: target.workflowVersion,
      ...(this.isCritical(target)
        ? {
            criticalCommunicatedTo: this.criticalTo().trim(),
            criticalCommunicatedAt: toServerDateTime(this.criticalAt),
            criticalReadBack: this.criticalReadBack().trim(),
          }
        : {}),
      ...(this.qcOverrideRequired(target)
        ? { qcOverrideReason: this.qcOverrideReason().trim() }
        : {}),
    };
    this.labService
      .releaseResult(target.id, false, labReleaseNeedsReview(target), release)
      .subscribe({
        next: () => {
          this.releasingId.set(null);
          this.releaseTarget.set(null);
          this.qcOverrideNotice.set(null);
          this.justReleased.set({ patient: target.patientFullName, test: target.labTestName });
          this.toast.success(this.translate.instant('LAB_RELEASE.RELEASED'));
          // Re-read rather than splice the row out locally: the row leaves the
          // list because the server says it did, and the waiting count and the
          // paging stay the server's answer too.
          this.load();
        },
        error: (err: unknown) => {
          // The row stays. A queue that drops a row whose release failed tells
          // the laboratory a result is signed off when it is not.
          this.releasingId.set(null);
          // The localized message, not the backend's. This endpoint's refusals
          // are hard-coded English sentences, and one of them is a raw message
          // key ("labresult.notfound") — echoing either into a French modal is
          // how a fully-translated screen stops being one. The detail is
          // logged, where a developer can read it and a biologist need not.
          console.error('Release refused for lab result', err);
          // r63 D2304: the test's latest QC run is rejected. Keep the dialog open,
          // say why (the server's sentence names the test), and ask for the reason.
          const body = (err as { status?: number; error?: { field?: string } } | null) ?? null;
          if (body?.status === 400 && body.error?.field === 'qcOverrideReason') {
            this.qcOverrideNotice.set(
              refusalReason(err) ?? this.translate.instant('LAB_RELEASE.QC_BLOCKED'),
            );
            return;
          }
          // r63 D2305: a refusal naming the critical call's fields marks each one.
          const refused = refusedFieldReasons(err, LabReleaseWorklistComponent.RELEASE_FIELD_IDS);
          if (refused.length > 0) {
            refuseFields(
              this.host.nativeElement,
              refused.map(([id, message]) => ({ id, message })),
              Object.values(LabReleaseWorklistComponent.RELEASE_FIELD_IDS),
            );
            this.releaseError.set(
              refusalReason(err) ?? this.translate.instant('LAB_RELEASE.RELEASE_ERROR'),
            );
            return;
          }
          const message = this.translate.instant('LAB_RELEASE.RELEASE_ERROR');
          this.releaseError.set(message);
          this.toast.error(message);
        },
      });
  }

  dismissJustReleased(): void {
    this.justReleased.set(null);
  }

  /**
   * The Refresh and Retry controls.
   *
   * <p>Separate from {@link load} because the read that follows a release
   * must keep the banner that read exists to explain, while a re-read the
   * user asked for is a new look at the queue: a green "X released" still
   * sitting there ten minutes and two pages later claims something just
   * happened.
   */
  refresh(): void {
    this.justReleased.set(null);
    this.load();
  }

  previousPage(): void {
    if (this.pageIndex() > 0) {
      this.pageIndex.set(this.pageIndex() - 1);
      this.refresh();
    }
  }

  nextPage(): void {
    if (this.pageIndex() + 1 < this.totalPages()) {
      this.pageIndex.set(this.pageIndex() + 1);
      this.refresh();
    }
  }

  /**
   * The grade as LabResultMapper emits it (QA D212: CRITICAL used to fall
   * through to "not flagged"; QA D969: so did ABNORMAL, a positive
   * qualitative answer), or UNIT_MISMATCH when no configured range is in the
   * result's unit. The one reading /lab-results uses too (lab-severity.ts).
   */
  severityKey(r: LabResultResponse): string {
    return labSeverityFlag(r);
  }

  /** QA D963: a STAT or URGENT order is flagged on the queue, which lists them first. */
  isUrgentPriority(r: LabResultResponse): boolean {
    return r.orderPriority === 'STAT' || r.orderPriority === 'URGENT';
  }

  severityClass(r: LabResultResponse): string {
    const key = this.severityKey(r);
    return `flag-badge flag-${key.toLowerCase()}`;
  }

  /**
   * Where the number came from. Every row on this queue is unreleased, so
   * `released` cannot tell a reader anything here; the HL7 message id can:
   * an analyzer's result carries one, a typed result never does.
   */
  isInstrumentResult(r: LabResultResponse): boolean {
    return !!r.sourceMessageControlId;
  }

  /**
   * OBX-11 as a label key, or null when there is nothing to say (a typed row,
   * or an analyzer that did not send one). F / P / C are named; any other
   * table-0085 code is shown as the code itself rather than guessed at.
   */
  resultStatusKey(r: LabResultResponse): string | null {
    const code = (r.observationResultStatus ?? '').trim().toUpperCase();
    switch (code) {
      case '':
        return null;
      case 'F':
        return 'LAB_RELEASE.STATUS_FINAL';
      case 'P':
        return 'LAB_RELEASE.STATUS_PRELIMINARY';
      case 'C':
        return 'LAB_RELEASE.STATUS_CORRECTED';
      default:
        return 'LAB_RELEASE.STATUS_OTHER';
    }
  }

  /**
   * A critical result on this queue is the one a reader must release first.
   * r63 D2305: graded CRITICAL by the server. The page goes out on release
   * (QA D709), so an unreleased row never had criticalNotifiedAt and the
   * queue marked nothing critical; the stamp still counts for an older row.
   */
  isCritical(r: LabResultResponse): boolean {
    return labSeverityFlag(r) === 'CRITICAL' || !!r.criticalNotifiedAt;
  }
}
