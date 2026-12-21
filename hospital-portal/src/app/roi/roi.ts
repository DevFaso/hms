import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import {
  Component,
  ElementRef,
  OnDestroy,
  OnInit,
  computed,
  inject,
  signal,
  viewChild,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterModule } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { HttpErrorResponse } from '@angular/common/http';
import { finalize, forkJoin, of, Subject, Subscription, switchMap } from 'rxjs';
import { catchError, map } from 'rxjs/operators';

import {
  RoiCreateRequest,
  RoiRequest,
  RoiRequestStatus,
  RoiRequesterType,
  RoiRequestKind,
  RoiService,
} from '../services/roi.service';
import { PatientResponse } from '../services/patient.service';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { AuthService } from '../auth/auth.service';
import { ToastService } from '../core/toast.service';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { actionRoles } from '../core/action-permissions';
import { saveBlob } from '../shared/download-file';
import { blobRefusalReason } from '../shared/blob-refusal';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { textMatches } from '../shared/person-search';
type WorklistStatus = RoiRequestStatus | 'ALL';
type DecisionKind = 'fulfil' | 'deny' | 'cancel';

/**
 * Release of information (Tier 2 item 39b) — the records-desk triage
 * surface. One status at a time, oldest first (the queue order); intake on
 * the shared patient picker; decisions gated to the roles that answer for
 * a release, mirroring RoiWorklistController exactly. Every request here
 * is hospital-pinned server-side, so a super-admin in global view defers
 * until the scope chip pins one (the #549 lesson).
 *
 * <p>Every load runs through one switchMap (the registries pattern): only
 * the LATEST status/scope selection may update the table, and unpinning
 * the scope cancels any in-flight response — a late page from the
 * previous hospital must never repopulate a view that was just cleared.
 */
@Component({
  selector: 'app-roi',
  standalone: true,
  imports: [
    DateFieldDirective,
    DateTimePipe,
    SubmitGuardDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    RouterModule,
    TranslateModule,
    PatientPickerComponent,
    ModalDialogDirective,
  ],
  templateUrl: './roi.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './roi.scss',
})
export class RoiComponent implements OnInit, OnDestroy {
  private readonly roiService = inject(RoiService);
  private readonly roleCtx = inject(RoleContextService);
  readonly capabilities = inject(ActingCapabilitiesService);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  readonly statuses: WorklistStatus[] = ['ALL', 'PENDING', 'FULFILLED', 'DENIED', 'CANCELLED'];
  readonly requesterTypes: RoiRequesterType[] = ['THIRD_PARTY', 'PATIENT'];

  /** One server page; the server caps at 200 anyway. */
  private static readonly PAGE_SIZE = 200;

  activeStatus = signal<WorklistStatus>('PENDING');
  rows = signal<RoiRequest[]>([]);
  total = signal(0);
  loading = signal(false);
  loadFailed = signal(false);
  readonly searchTerm = signal('');
  readonly requesterFilter = signal<RoiRequesterType | ''>('');
  readonly dueFilter = signal<'' | 'OVERDUE' | 'DUE_SOON'>('');
  /** Late and due-soon requests first, then by target date; off keeps the server's oldest-first order. */
  readonly dueFirst = signal(false);
  readonly visibleRows = computed(() => {
    const term = this.searchTerm().trim().toLocaleLowerCase();
    const filtered = this.rows().filter(
      (row) =>
        (!this.requesterFilter() || row.requesterType === this.requesterFilter()) &&
        (!this.dueFilter() || row.dueStatus === this.dueFilter()) &&
        (!term ||
          [
            row.patientName,
            row.patientId,
            row.requesterName,
            row.purpose,
            row.scopeDescription,
          ].some((value) => textMatches(value, term))),
    );
    if (!this.dueFirst()) {
      return filtered;
    }
    const rank = (row: RoiRequest): number =>
      row.dueStatus === 'OVERDUE' ? 0 : row.dueStatus === 'DUE_SOON' ? 1 : 2;
    return [...filtered].sort(
      (a, b) =>
        rank(a) - rank(b) || (a.dueOn ?? '9999-12-31').localeCompare(b.dueOn ?? '9999-12-31'),
    );
  });
  readonly patientRequestsLoaded = computed(
    () => this.rows().filter((r) => r.requesterType === 'PATIENT').length,
  );
  readonly thirdPartyRequestsLoaded = computed(
    () => this.rows().filter((r) => r.requesterType === 'THIRD_PARTY').length,
  );

  clearFilters(): void {
    this.searchTerm.set('');
    this.requesterFilter.set('');
    this.dueFilter.set('');
    this.dueFirst.set(false);
  }

  /* ── intake modal ── */
  showIntake = signal(false);
  saving = signal(false);
  selectedPatient = signal<PatientResponse | null>(null);
  formRequesterType = signal<RoiRequesterType>('THIRD_PARTY');
  formRequesterName = signal('');
  formRequesterContact = signal('');
  formPurpose = signal('');
  formScope = signal('');
  formRequestedOn = signal('');
  formRequestKind = signal<RoiRequestKind>('COPY');
  formFullRecord = signal(false);
  exportingId = signal<string | null>(null);
  readonly canExport = computed(
    () =>
      !!this.roleCtx.effectiveHospitalIdForRequest() &&
      (this.capabilities.canWrite('recordReleaseDecide') ||
        this.capabilities.canWrite('clinicalWrite')) &&
      this.roleCtx.hasAnyActiveRole(actionRoles('roiRecordPdfExport')),
  );

  /* ── decision modal ── */
  deciding = signal<{ row: RoiRequest; kind: DecisionKind } | null>(null);
  decisionNote = signal('');

  /* ── dialog focus management (registries pattern) ── */
  private readonly intakeDialog = viewChild<ElementRef<HTMLElement>>('intakeDialog');
  private readonly decisionDialog = viewChild<ElementRef<HTMLElement>>('decisionDialog');
  private dialogOpener: HTMLElement | null = null;

  readonly pickerHospitalId = computed(() => this.roleCtx.effectiveHospitalIdForRequest());
  /** Mirrors RoiWorklistController.DECISION_ROLES exactly. */
  readonly canDecide = computed(
    () =>
      this.capabilities.canWrite('recordReleaseDecide') &&
      this.roleCtx.hasAnyActiveRole(['ROLE_DOCTOR', 'ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN']),
  );

  readonly truncated = computed(() => this.total() > this.rows().length);

  private readonly load$ = new Subject<WorklistStatus>();
  private loadSub?: Subscription;

  ngOnInit(): void {
    this.loadSub = this.load$
      .pipe(
        // switchMap: only the LATEST status selection may update the view -
        // a slow response for the previous status must be dropped, not
        // rendered. A scope change rebuilds the page (the route gate).
        switchMap((status) => {
          this.loading.set(true);
          this.loadFailed.set(false);
          const source =
            status === 'ALL'
              ? forkJoin(
                  (['PENDING', 'FULFILLED', 'DENIED', 'CANCELLED'] as RoiRequestStatus[]).map(
                    (value) => this.roiService.worklist(value, 0, RoiComponent.PAGE_SIZE),
                  ),
                ).pipe(
                  map((pages) => ({
                    content: pages
                      .flatMap((page) => page.content ?? [])
                      // Review #1196/#1198 L2: PENDING first, then newest first, BEFORE
                      // the cut — oldest-first let old decided requests push
                      // pending ones past row 200, out of sight.
                      .sort(
                        (a, b) =>
                          Number(b.status === 'PENDING') - Number(a.status === 'PENDING') ||
                          (b.requestedOn ?? '').localeCompare(a.requestedOn ?? '') ||
                          a.id.localeCompare(b.id),
                      )
                      .slice(0, RoiComponent.PAGE_SIZE),
                    totalElements: pages.reduce((sum, page) => sum + (page.totalElements ?? 0), 0),
                  })),
                )
              : this.roiService.worklist(status, 0, RoiComponent.PAGE_SIZE);
          return source.pipe(
            map((page) => ({
              rows: page.content ?? [],
              total: page.totalElements ?? 0,
              failed: false,
            })),
            // Unavailable, never "no requests": an outage must not read
            // as an empty queue (house stance).
            catchError(() => of({ rows: [] as RoiRequest[], total: 0, failed: true })),
          );
        }),
      )
      .subscribe((state) => {
        this.loading.set(false);
        this.rows.set(state.rows);
        this.total.set(state.total);
        this.loadFailed.set(state.failed);
      });
    this.load$.next(this.activeStatus());
  }

  ngOnDestroy(): void {
    this.loadSub?.unsubscribe();
  }

  setStatus(status: WorklistStatus): void {
    this.activeStatus.set(status);
    this.clearFilters();
    this.load$.next(status);
  }

  load(): void {
    this.load$.next(this.activeStatus());
  }

  /* ── intake ── */

  openIntake(event?: Event): void {
    if (!this.capabilities.canWrite('patientRecordWrite')) return;
    this.dialogOpener = (event?.currentTarget as HTMLElement) ?? null;
    this.showIntake.set(true);
    this.selectedPatient.set(null);
    this.formRequesterType.set('THIRD_PARTY');
    this.formRequesterName.set('');
    this.formRequesterContact.set('');
    this.formPurpose.set('');
    this.formScope.set('');
    this.formRequestedOn.set('');
    this.formRequestKind.set('COPY');
    this.formFullRecord.set(false);
    this.focusDialogSoon(() => this.intakeDialog()?.nativeElement);
  }

  closeIntake(): void {
    this.showIntake.set(false);
    this.restoreOpenerFocus();
  }

  onPatientSelected(patient: PatientResponse | null): void {
    this.selectedPatient.set(patient);
  }

  intakeValid(): boolean {
    return (
      !!this.selectedPatient() &&
      !!this.formPurpose().trim() &&
      ((this.formRequestKind() === 'COPY' && this.formFullRecord()) || !!this.formScope().trim())
    );
  }

  submitIntake(): void {
    if (!this.capabilities.canWrite('patientRecordWrite')) return;
    const patient = this.selectedPatient();
    if (!patient || !this.intakeValid() || this.saving()) return;
    this.saving.set(true);
    const req: RoiCreateRequest = {
      requestKind: this.formRequestKind(),
      requesterType: this.formRequesterType(),
      requesterName: this.formRequesterName().trim() || undefined,
      requesterContact: this.formRequesterContact().trim() || undefined,
      purpose: this.formPurpose().trim(),
      scopeDescription:
        this.formRequestKind() === 'COPY' && this.formFullRecord()
          ? 'FULL_RECORD'
          : this.formScope().trim(),
      requestedOn: this.formRequestedOn() || undefined,
    };
    this.roiService.create(patient.id, req).subscribe({
      next: () => {
        this.saving.set(false);
        this.closeIntake();
        this.toast.success(this.translate.instant('ROI.LOGGED'));
        this.setStatus('PENDING');
      },
      error: (err: HttpErrorResponse) => {
        this.saving.set(false);
        this.toast.error(err.error?.message ?? this.translate.instant('ROI.ACTION_FAILED'));
      },
    });
  }

  /* ── decisions ── */

  openDecision(row: RoiRequest, kind: DecisionKind, event?: Event): void {
    if (kind === 'cancel' ? !this.capabilities.canWrite('patientRecordWrite') : !this.canDecide())
      return;
    this.dialogOpener = (event?.currentTarget as HTMLElement) ?? null;
    this.deciding.set({ row, kind });
    this.decisionNote.set('');
    this.focusDialogSoon(() => this.decisionDialog()?.nativeElement);
  }

  closeDecision(): void {
    this.deciding.set(null);
    this.restoreOpenerFocus();
  }

  decisionValid(): boolean {
    const d = this.deciding();
    if (!d) return false;
    // The deny reason is the outcome the requester is told.
    return !!this.decisionNote().trim();
  }

  submitDecision(): void {
    const d = this.deciding();
    if (
      !d ||
      (d.kind === 'cancel'
        ? !this.capabilities.canWrite('patientRecordWrite')
        : !this.canDecide()) ||
      !this.decisionValid() ||
      this.saving()
    )
      return;
    this.saving.set(true);
    const note = this.decisionNote().trim() || undefined;
    const call =
      d.kind === 'fulfil'
        ? this.roiService.fulfil(d.row.id, note)
        : d.kind === 'deny'
          ? this.roiService.deny(d.row.id, note as string)
          : this.roiService.cancel(d.row.id, note);
    call.subscribe({
      next: () => {
        this.saving.set(false);
        this.closeDecision();
        this.toast.success(this.translate.instant(RoiComponent.DECIDED_KEYS[d.kind]));
        this.load();
      },
      error: (err: HttpErrorResponse) => {
        this.saving.set(false);
        this.toast.error(err.error?.message ?? this.translate.instant('ROI.ACTION_FAILED'));
      },
    });
  }

  requesterKey(type: RoiRequesterType): string {
    return type === 'PATIENT' ? 'ROI.REQUESTER_PATIENT' : 'ROI.REQUESTER_THIRD_PARTY';
  }

  requestKindKey(row: RoiRequest): string {
    return row.requestKind === 'CORRECTION' ? 'RECORD_RIGHTS.CORRECTION' : 'RECORD_RIGHTS.COPY';
  }

  /**
   * QA D4270: the approved copy of this row can be produced by this user. The clinicians for any approved full
   * copy of the hospital; a hospital administrator only for a request they approved (RoiRequestService.copyForExport
   * decides the same). Not reception: the copy is the whole chart. Not once the collection period is over.
   */
  canExportRow(row: RoiRequest): boolean {
    if (!this.canExport() || !this.isApprovedFullCopy(row) || row.copyDownloadable === false)
      return false;
    if (this.roleCtx.hasAnyActiveRole(RoiComponent.ANY_COPY_ROLES)) return true;
    const me = this.auth.getUserId();
    return !!me && row.decisionActorUserId === me;
  }

  /** The approved copy's collection period is over: said on the row instead of a button. */
  copyExpired(row: RoiRequest): boolean {
    return this.isApprovedFullCopy(row) && row.copyDownloadable === false;
  }

  private isApprovedFullCopy(row: RoiRequest): boolean {
    return (
      row.status === 'FULFILLED' &&
      row.requestKind !== 'CORRECTION' &&
      row.scopeDescription === 'FULL_RECORD'
    );
  }

  private static readonly ANY_COPY_ROLES = [
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_SUPER_ADMIN',
  ];

  exportCopy(row: RoiRequest): void {
    if (this.exportingId() || !this.canExportRow(row)) return;
    this.exportingId.set(row.id);
    this.roiService
      .downloadCopy(row.id)
      // Review of #1729: a read cancelled by a change of subject completes without a value.
      .pipe(finalize(() => this.exportingId.set(null)))
      .subscribe({
        next: (blob) => {
          this.exportingId.set(null);
          saveBlob(blob, `record-copy-${row.requestedOn}.pdf`);
        },
        error: (err) => {
          this.exportingId.set(null);
          void blobRefusalReason(err).then((message) =>
            this.toast.error(message ?? this.translate.instant('ROI.ACTION_FAILED')),
          );
        },
      });
  }

  /** Static key maps, not concatenation — the i18n parity gate scans string literals. */
  private static readonly DECIDED_KEYS: Record<DecisionKind, string> = {
    fulfil: 'ROI.DECIDED_FULFIL',
    deny: 'ROI.DECIDED_DENY',
    cancel: 'ROI.DECIDED_CANCEL',
  };

  private static readonly ACTION_KEYS: Record<DecisionKind, string> = {
    fulfil: 'ROI.FULFIL',
    deny: 'ROI.DENY',
    cancel: 'ROI.CANCEL',
  };

  decisionActionKey(kind: DecisionKind, row?: RoiRequest): string {
    if (kind === 'fulfil' && row?.requestKind === 'CORRECTION')
      return 'RECORD_RIGHTS.COMPLETE_CORRECTION';
    return RoiComponent.ACTION_KEYS[kind];
  }

  statusKey(status: WorklistStatus): string {
    switch (status) {
      case 'ALL':
        return 'ROI.STATUS_ALL';
      case 'PENDING':
        return 'ROI.STATUS_PENDING';
      case 'FULFILLED':
        return 'ROI.STATUS_FULFILLED';
      case 'DENIED':
        return 'ROI.STATUS_DENIED';
      default:
        return 'ROI.STATUS_CANCELLED';
    }
  }

  /* ── Dialog focus: move in on open, cycle on Tab, restore on close ── */

  trapTab(event: KeyboardEvent, dialog: HTMLElement): void {
    const focusables = Array.from(
      dialog.querySelectorAll<HTMLElement>(
        'button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])',
      ),
    ).filter((el) => !el.hasAttribute('disabled'));
    if (focusables.length === 0) return;
    const first = focusables[0];
    const last = focusables[focusables.length - 1];
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus();
    }
  }

  private focusDialogSoon(resolve: () => HTMLElement | undefined): void {
    setTimeout(() => resolve()?.focus(), 0);
  }

  private restoreOpenerFocus(): void {
    this.dialogOpener?.focus();
    this.dialogOpener = null;
  }
}
