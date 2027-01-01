import {
  ChangeDetectionStrategy,
  Component,
  OnInit,
  computed,
  inject,
  signal,
  ElementRef,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute } from '@angular/router';
import { Observable } from 'rxjs';
import {
  AssignmentAdminService,
  ActivationDeliveryState,
  AssignmentActivationCode,
  AssignmentBatchResponse,
  AssignmentBulkImportResponse,
  AssignmentResponse,
} from '../services/assignment-admin.service';
import {
  HospitalService,
  HospitalResponse,
  isOpenForAssignment,
} from '../services/hospital.service';
import { RoleService, RoleResponse } from '../services/role.service';
import { grantableRoles } from '../core/grantable-roles';
import { RoleContextService } from '../core/role-context.service';
import { AuthService } from '../auth/auth.service';
import { ToastService } from '../core/toast.service';

/**
 * The roles that get every action of this page. An organisation admin
 * (ROLE_ADMIN; platform admin rules 2026-11-20, rule 1a) gets the reduced set
 * the server admits it on: one assignment at a time at a hospital of its own
 * organisation, its details and activation code, a new code, a re-send, and
 * the switch-off. No edit, no delete, no multi-hospital grant, no import.
 */
export const ASSIGNMENT_FULL_ADMIN_ROLES: readonly string[] = [
  'ROLE_SUPER_ADMIN',
  'ROLE_HOSPITAL_ADMIN',
];

/** What a hospital picker of this page needs. */
type HospitalOption = Pick<HospitalResponse, 'id' | 'name'> & { lifecycleState?: string | null };
import { deliveryWarningKeys, hasActivationSent } from '../shared/delivery-warnings';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import { PluralKeyPipe } from '../shared/pipes/plural-key.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { refusalReason } from '../shared/refusal-reason';
import { serverAllows } from '../shared/server-actions';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { StaffInvitePanelComponent } from '../staff-invitations/staff-invite-panel';
/** R112-K3-02: the fixed reason codes the server keeps (ActivationDeliveryLedger.REASON_*). */
const DELIVERY_REASONS: ReadonlySet<string> = new Set([
  'RECIPIENT_NOT_ALLOWED',
  'NO_CONTACT',
  'MOCK_CHANNEL',
  'TRANSPORT_NOT_CONFIGURED',
  'PROVIDER_UNREACHABLE',
  'PROVIDER_REJECTED',
  'PROVIDER_AUTH_FAILED',
  'NUMBER_NOT_SUPPORTED',
  'PROVIDER_NO_ANSWER',
  'CODE_MISSING',
  'SEND_FAILED',
]);

type ModalKind = 'create' | 'multi' | 'edit' | 'detail' | 'regen' | 'import' | 'reactivate' | null;

/**
 * Assignment administration (HOSPITAL_ADMIN / SUPER_ADMIN — enforced by a
 * SecurityConfig URL matcher on /assignments/**).
 * ⚠ The backend applies no tenant scoping: the hospital filter is cosmetic.
 * For HOSPITAL_ADMIN users the filter defaults to their active hospital, but
 * the server would honour any hospitalId.
 */
@Component({
  selector: 'app-admin-assignments',
  standalone: true,
  imports: [
    DateFieldDirective,
    DateTimePipe,
    SubmitGuardDirective,
    ModalDialogDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    RoleLabelPipe,
    PluralKeyPipe,
    StaffInvitePanelComponent,
  ],
  templateUrl: './admin-assignments.html',
  styleUrl: './admin-assignments.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AdminAssignmentsComponent implements OnInit {
  /** The page's element (absent when the class is built outside a template, as some specs do). */
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef, { optional: true });
  private readonly service = inject(AssignmentAdminService);
  private readonly hospitalService = inject(HospitalService);
  private readonly roleService = inject(RoleService);
  private readonly roleContext = inject(RoleContextService);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  /** QA D1229: the in-app confirmation, never the browser's. */
  private readonly confirmService = inject(ConfirmService);
  private readonly route = inject(ActivatedRoute);

  /* List state */
  rows = signal<AssignmentResponse[]>([]);
  loading = signal(false);
  loadError = signal(false);
  page = signal(0);
  totalPages = signal(0);
  totalElements = signal(0);
  readonly pageSize = 20;

  /* Filters */
  filterSearch = signal('');
  filterHospitalId = signal('');
  readonly filterHospitalName = computed(
    () => this.hospitals().find((h) => h.id === this.filterHospitalId())?.name,
  );
  filterActive = signal('');
  filterCode = signal('');
  /** R112-K3-02 « Messages d'activation »: only invitations whose activation message did not go out. */
  filterDeliveryProblem = signal(false);

  /* Reference data */
  hospitals = signal<HospitalOption[]>([]);
  /** False for an organisation admin: see {@link ASSIGNMENT_FULL_ADMIN_ROLES}. */
  readonly fullAdmin = this.roleContext.hasAnyActiveRole([...ASSIGNMENT_FULL_ADMIN_ROLES]);
  /**
   * QA D818: the hospitals a NEW role may be granted at. The list filter keeps
   * every hospital (old assignments at an archived one are still searchable);
   * the create, multi-assign and import pickers offer only open ones, as the
   * server refuses the rest with 409.
   */
  readonly assignableHospitals = computed(() => this.hospitals().filter(isOpenForAssignment));
  /**
   * The single-assignment form's options: the open hospitals, plus, when
   * editing, the row's own hospital even if it has closed since, so the form
   * shows where the assignment is rather than a blank.
   */
  readonly formHospitalOptions = computed(() => {
    const open = this.assignableHospitals();
    const currentId = this.modal() === 'edit' ? this.selected()?.hospitalId : null;
    if (!currentId || open.some((h) => h.id === currentId)) return open;
    const current = this.hospitals().find((h) => h.id === currentId);
    return current ? [...open, current] : open;
  });
  roles = signal<RoleResponse[]>([]);
  /**
   * QA D664: the create, multi-scope and import dropdowns offer only what the
   * caller may grant; the patient role and (below super-admin) admin roles
   * were listed and then refused by the server.
   */
  readonly grantableRoles = computed(() =>
    grantableRoles(this.roles(), this.roleContext.isSuperAdmin()),
  );
  /** The create/edit dropdown: the grantable roles, plus the edited row's own role so it can be kept. */
  readonly formRoleOptions = computed(() => {
    const options = this.grantableRoles();
    const currentId = this.modal() === 'edit' ? this.selected()?.roleId : undefined;
    if (!currentId || options.some((r) => r.id === currentId)) return options;
    const current = this.roles().find((r) => r.id === currentId);
    return current ? [current, ...options] : options;
  });

  /* Modals */
  modal = signal<ModalKind>(null);
  selected = signal<AssignmentResponse | null>(null);
  saving = signal(false);

  /* Create / edit form */
  formUserIdentifier = signal('');
  formRoleId = signal('');
  formHospitalId = signal('');
  formStartDate = signal('');
  formActive = signal(true);

  /**
   * A PATIENT assignment is switched on by the patient's own verification,
   * never by an administrator, so the server refuses active=true (QA D194).
   * The checkbox reads unchecked and locked for it instead of being sent.
   */
  readonly patientRoleSelected = computed(() => {
    const role = this.roles().find((r) => r.id === this.formRoleId());
    return (role?.code ?? '').toUpperCase().replace(/^ROLE_/, '') === 'PATIENT';
  });

  /**
   * QA D915: only a super-admin switches a row on directly; a hospital admin
   * sends a new code instead. The edit form does not offer "Active" to them on
   * a row that is off (the server refuses it): it reads unchecked and locked.
   */
  activationLocked(): boolean {
    return this.modal() === 'edit' && !this.roleContext.isSuperAdmin() && !this.selected()?.active;
  }

  /* Multi-scope form */
  multiHospitalIds = signal<Set<string>>(new Set());
  multiSendNotifications = signal(true);
  multiSkipConflicts = signal(true);
  multiResult = signal<AssignmentBatchResponse | null>(null);

  /* Regenerate form */
  regenResend = signal(true);

  /* Bulk import form */
  importCsv = signal('');
  importFileName = signal('');
  importDelimiter = signal(',');
  importDefaultRoleId = signal('');
  importDefaultHospitalId = signal('');
  importDefaultActive = signal(true);
  importSendNotifications = signal(false);
  importSkipConflicts = signal(true);
  importResult = signal<AssignmentBulkImportResponse | null>(null);

  ngOnInit(): void {
    // A hospital admin most often wants their own hospital's assignments;
    // pre-filter to the active scope (still just a filter server-side).
    // An organisation admin lists its whole organisation: the server scopes
    // the listing to it, and a hospital it holds no role at is not a filter
    // it may send (the search box finds a hospital by name).
    if (this.fullAdmin && !this.roleContext.hasAnyActiveRole(['ROLE_SUPER_ADMIN'])) {
      this.filterHospitalId.set(this.roleContext.activeHospitalId ?? '');
    }

    // `?confirm=<assignmentCode>` is the assigner-confirmation link from
    // AssignmentLinkService. It used to point at /super/assignments, a route
    // that does not exist in this app, so the link went nowhere. Landing on
    // the code-filtered list puts the assigner on the one row they were
    // emailed about; the confirmation code itself is theirs to enter, and
    // the hospital pre-filter is cleared so a code from another scope is
    // still found.
    const confirmCode = this.route.snapshot.queryParamMap.get('confirm')?.trim();
    if (confirmCode) {
      this.filterCode.set(confirmCode);
      this.filterHospitalId.set('');
    }

    // R113-K3-02: a link to « Messages d'activation non remis » opens the list already filtered.
    if (this.route.snapshot.queryParamMap.get('deliveryProblem') === 'true') {
      this.filterDeliveryProblem.set(true);
    }

    this.load();
    const reactivate = this.route.snapshot.queryParamMap.get('reactivate');
    if (reactivate && /^[0-9a-f-]{36}$/i.test(reactivate)) {
      this.service.getById(reactivate).subscribe({
        next: (row) => {
          if (this.canReactivate(row)) {
            // QA D4319 (r82): « Réactiver » asks to reactivate THIS assignment, not to edit it.
            this.openReactivate(row);
          } else if (this.reactivatesWithCode(row)) {
            // R112-06: anyone the server does not let switch it on brings the person back with a new code; the
            // link opens that confirmation, never the details panel (R113 N3).
            this.openRegen(row);
          } else {
            this.openDetail(row);
          }
        },
        error: (err) =>
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('ASSIGN_ADMIN.ACTION_ERROR'),
          ),
      });
    }
    const hospitals$: Observable<HospitalOption[]> = this.fullAdmin
      ? this.hospitalService.list()
      : this.hospitalService.organisationHospitals();
    // A hospital admin of several hospitals acts at the one selected: the pickers offer that one
    // (the server answers for no other). A super-admin and an organisation admin keep their lists.
    const actingOnly =
      this.fullAdmin && !this.roleContext.hasAnyActiveRole(['ROLE_SUPER_ADMIN'])
        ? this.roleContext.activeHospitalId
        : null;
    hospitals$.subscribe({
      next: (h) => this.hospitals.set(actingOnly ? h.filter((x) => x.id === actingOnly) : h),
      error: () => this.toast.error(this.translate.instant('ASSIGN_ADMIN.HOSPITALS_LOAD_ERROR')),
    });
    this.roleService.list().subscribe({
      next: (r) => this.roles.set(r),
      error: () => this.toast.error(this.translate.instant('ASSIGN_ADMIN.ROLES_LOAD_ERROR')),
    });
  }

  /**
   * r101 follow-up (date-guarded loaders): a read the reader asks for (Refresh, Retry, a filter, a
   * tab, a page) never happens while a date field on screen shows a day the field refuses: it
   * would read with the last accepted one. A re-read after a change (a save, a delete) stays
   * unchecked and re-reads what was already loaded.
   */
  load(page = 0): void {
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    this.applied = this.currentFilters();
    this.reloadAfterChange(page);
  }

  /** Review of #1674: the filters the list was read with; a re-read after a change reuses them. */
  private applied: ReturnType<AdminAssignmentsComponent['currentFilters']> | null = null;

  private currentFilters(): {
    hospitalId?: string;
    active?: boolean;
    search?: string;
    assignmentCode?: string;
    deliveryProblem?: boolean;
  } {
    const active = this.filterActive();
    return {
      hospitalId: this.filterHospitalId() || undefined,
      active: active === '' ? undefined : active === 'true',
      search: this.filterSearch().trim() || undefined,
      assignmentCode: this.filterCode().trim() || undefined,
      deliveryProblem: this.filterDeliveryProblem() || undefined,
    };
  }

  reloadAfterChange(page = 0): void {
    this.loading.set(true);
    this.loadError.set(false);
    this.service.list(page, this.pageSize, this.applied ?? this.currentFilters()).subscribe({
      next: (res) => {
        this.rows.set(res.content ?? []);
        this.page.set(res.number ?? page);
        this.totalPages.set(res.totalPages ?? 0);
        this.totalElements.set(res.totalElements ?? 0);
        this.loading.set(false);
      },
      error: () => {
        this.loading.set(false);
        this.loadError.set(true);
      },
    });
  }

  applyFilters(): void {
    this.load(0);
  }

  clearFilters(): void {
    this.filterSearch.set('');
    this.filterHospitalId.set('');
    this.filterActive.set('');
    this.filterCode.set('');
    this.filterDeliveryProblem.set(false);
    this.load(0);
  }

  /**
   * R112-K3-02: the channels worth a line in the status cell. A channel the account has no contact
   * for (an e-mail-less patient) is not news; everything else is said, the problems first.
   */
  deliveryLines(row: AssignmentResponse): ActivationDeliveryState[] {
    if (row.active || row.confirmationVerified) return [];
    return (row.lastActivationDelivery ?? [])
      .filter((d) => d.reasonCode !== 'NO_CONTACT')
      .sort((a, b) => Number(b.needsAttention) - Number(a.needsAttention));
  }

  /** The translation key of one channel's outcome, e.g. ASSIGN_ADMIN.DELIVERY.OUTCOME.FAILED. */
  deliveryOutcomeKey(d: ActivationDeliveryState): string {
    return `ASSIGN_ADMIN.DELIVERY.OUTCOME.${d.outcome}`;
  }

  /** The translation key of a fixed reason code; an unknown code reads as a failed send. */
  deliveryReasonKey(d: ActivationDeliveryState): string | null {
    if (!d.reasonCode) return null;
    return DELIVERY_REASONS.has(d.reasonCode)
      ? `ASSIGN_ADMIN.DELIVERY.REASON.${d.reasonCode}`
      : 'ASSIGN_ADMIN.DELIVERY.REASON.SEND_FAILED';
  }

  /* ── Modals ── */

  openCreate(): void {
    this.formUserIdentifier.set('');
    this.formRoleId.set('');
    this.formHospitalId.set(this.filteredHospitalIfOpen());
    // Rule 1a: an organisation admin always names the hospital; with one, it is that one.
    const open = this.assignableHospitals();
    if (!this.fullAdmin && open.length === 1) this.formHospitalId.set(open[0].id);
    this.formStartDate.set('');
    this.formActive.set(true);
    this.modal.set('create');
  }

  /** QA D818: the list filter may name an archived hospital; it is no default for a grant. */
  private filteredHospitalIfOpen(): string {
    const filtered = this.filterHospitalId();
    return this.assignableHospitals().some((h) => h.id === filtered) ? filtered : '';
  }

  openMulti(): void {
    this.formUserIdentifier.set('');
    this.formRoleId.set('');
    this.formStartDate.set('');
    this.multiHospitalIds.set(new Set());
    this.multiSendNotifications.set(true);
    this.multiSkipConflicts.set(true);
    this.multiResult.set(null);
    this.modal.set('multi');
  }

  openEdit(row: AssignmentResponse): void {
    this.selected.set(row);
    this.formUserIdentifier.set('');
    this.formRoleId.set(row.roleId ?? '');
    this.formHospitalId.set(row.hospitalId ?? '');
    this.formStartDate.set(row.startDate ?? '');
    this.formActive.set(row.active);
    this.modal.set('edit');
  }

  /**
   * QA D4319 (r82): « Réactiver » on a deactivated staff member opened the generic
   * « Modifier l'affectation » with every role on offer and no word of explanation. It now
   * asks one question — reactivate this person at this hospital with this role? — and
   * switches the existing assignment back on, unchanged. Changing the role is « Modifier ».
   * Only a super-administrator switches an assignment back on from here (a hospital
   * administrator goes through the confirmation code, QA D915).
   */
  openReactivate(row: AssignmentResponse): void {
    if (!this.canReactivate(row)) return;
    this.selected.set(row);
    this.modal.set('reactivate');
  }

  /**
   * QA R107-07: whether the server takes this row action from the caller
   * (`availableActions`, computed by the endpoints' own rules). Every row
   * button asks this; none is shown from the row's own flags.
   */
  readonly can = serverAllows;

  /** Only a super-administrator switches a row back on by hand: the server says when (REACTIVATE). */
  readonly canReactivate = (row: AssignmentResponse): boolean => serverAllows(row, 'REACTIVATE');

  submitReactivate(): void {
    const row = this.selected();
    if (!row?.roleId) return;
    this.saving.set(true);
    this.service
      .update(row.id, {
        userId: row.userId,
        roleId: row.roleId,
        hospitalId: row.hospitalId || undefined,
        startDate: row.startDate || undefined,
        active: true,
      })
      .subscribe({
        next: (updated) => {
          this.saving.set(false);
          this.toast.success(this.translate.instant('ASSIGN_ADMIN.REACTIVATED'));
          this.patchRow(updated);
          this.closeModal();
        },
        error: (err: HttpErrorResponse) => {
          this.saving.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('ASSIGN_ADMIN.ACTION_ERROR'),
          );
        },
      });
  }

  openDetail(row: AssignmentResponse): void {
    this.selected.set(row);
    this.resetActivationCode();
    this.modal.set('detail');
  }

  // ── QA r65 D2764: the activation code, handed over in person ──────────

  /** The code the server showed for the open detail; never kept once the dialog closes. */
  readonly activationCode = signal<AssignmentActivationCode | null>(null);
  readonly activationBusy = signal(false);
  readonly activationError = signal<string | null>(null);

  /**
   * The signed-in account created this assignment: the server shows the code
   * to that person only (the one it already asks the code from to confirm).
   */
  isRegistrar(row: AssignmentResponse): boolean {
    const me = this.auth.getUserProfile()?.id ?? this.auth.getUserId();
    return !!me && !!row.registeredByUserId && row.registeredByUserId === me;
  }

  showActivationCode(row: AssignmentResponse): void {
    if (this.activationBusy() || !serverAllows(row, 'REVEAL_CODE')) return;
    this.activationBusy.set(true);
    this.activationError.set(null);
    this.service.revealActivationCode(row.id).subscribe({
      next: (shown) => {
        this.activationBusy.set(false);
        // The dialog may have moved to another row meanwhile: that row never shows this code.
        if (this.selected()?.id === row.id) this.activationCode.set(shown);
        // R112-K3-02: the code handed over in person settles the delivery problem (the server
        // recorded it with the reveal); the row says so without another read.
        this.markCodeShown(row.id);
      },
      error: (err: HttpErrorResponse) => {
        this.activationBusy.set(false);
        this.activationError.set(
          refusalReason(err) ?? this.translate.instant('PLATFORM_SETUP.ACTIVATION.SHOW_FAILED'),
        );
      },
    });
  }

  private markCodeShown(id: string): void {
    const settle = (r: AssignmentResponse): AssignmentResponse =>
      r.id !== id || !r.lastActivationDelivery
        ? r
        : {
            ...r,
            lastActivationDelivery: r.lastActivationDelivery.map((d) =>
              d.needsAttention ? { ...d, needsAttention: false, resolution: 'CODE_SHOWN' } : d,
            ),
          };
    this.rows.update((list) => list.map(settle));
    const open = this.selected();
    if (open?.id === id) this.selected.set(settle(open));
  }

  private resetActivationCode(): void {
    this.activationCode.set(null);
    this.activationBusy.set(false);
    this.activationError.set(null);
  }

  openRegen(row: AssignmentResponse): void {
    // End the detail view and discard any revealed code before opening confirmation.
    this.closeModal();
    this.selected.set(row);
    this.regenResend.set(true);
    this.modal.set('regen');
  }

  /**
   * R112-06: a member who was active once and was deactivated (verified before, inactive now) is brought back by a
   * new activation code when the server does not let the caller switch the row on directly (REACTIVATE is the
   * super-administrator's). The confirmation then says what reactivating this way means.
   */
  readonly reactivatesWithCode = (row: AssignmentResponse): boolean =>
    !row.active &&
    row.confirmationVerified &&
    !this.canReactivate(row) &&
    serverAllows(row, 'REGENERATE_CODE');

  openImport(): void {
    this.importCsv.set('');
    this.importFileName.set('');
    this.importDelimiter.set(',');
    this.importDefaultRoleId.set('');
    this.importDefaultHospitalId.set(this.filteredHospitalIfOpen());
    this.importDefaultActive.set(true);
    this.importSendNotifications.set(false);
    this.importSkipConflicts.set(true);
    this.importResult.set(null);
    this.modal.set('import');
  }

  closeModal(): void {
    this.modal.set(null);
    this.selected.set(null);
    this.resetActivationCode();
  }

  /* ── Actions ── */

  submitCreate(): void {
    const hospitalMissing = !this.fullAdmin && !this.formHospitalId();
    if (!this.formUserIdentifier().trim() || !this.formRoleId() || hospitalMissing) {
      this.toast.error(this.translate.instant('ASSIGN_ADMIN.FORM_REQUIRED'));
      return;
    }
    this.saving.set(true);
    this.service
      .create({
        userIdentifier: this.formUserIdentifier().trim(),
        roleId: this.formRoleId(),
        hospitalId: this.formHospitalId() || undefined,
        startDate: this.formStartDate() || undefined,
        active: this.patientRoleSelected() ? false : this.formActive(),
      })
      .subscribe({
        next: (created) => {
          this.saving.set(false);
          this.toast.success(this.translate.instant('ASSIGN_ADMIN.CREATED'));
          this.reportInvitation(created);
          this.rows.update((list) => [created, ...list]);
          // The invitation went out after the answer was written: re-read the row so its last
          // delivery outcome is the one of this send.
          if (created.activationDelivery?.length) this.refreshRow(created.id);
          this.closeModal();
        },
        error: (err: HttpErrorResponse) => {
          this.saving.set(false);
          this.toast.error(err.error?.message ?? this.translate.instant('ASSIGN_ADMIN.SAVE_ERROR'));
        },
      });
  }

  submitMulti(): void {
    const hospitalIds = [...this.multiHospitalIds()];
    if (!this.formUserIdentifier().trim() || !this.formRoleId() || hospitalIds.length === 0) {
      this.toast.error(this.translate.instant('ASSIGN_ADMIN.MULTI_REQUIRED'));
      return;
    }
    this.saving.set(true);
    this.service
      .createMultiScope({
        userIdentifier: this.formUserIdentifier().trim(),
        roleId: this.formRoleId(),
        hospitalIds,
        startDate: this.formStartDate() || undefined,
        sendNotifications: this.multiSendNotifications(),
        skipConflicts: this.multiSkipConflicts(),
      })
      .subscribe({
        next: (res) => {
          this.saving.set(false);
          this.multiResult.set(res);
          this.reloadAfterChange(this.page());
        },
        error: (err: HttpErrorResponse) => {
          this.saving.set(false);
          this.toast.error(err.error?.message ?? this.translate.instant('ASSIGN_ADMIN.SAVE_ERROR'));
        },
      });
  }

  submitEdit(): void {
    const row = this.selected();
    if (!row || !this.formRoleId()) return;
    this.saving.set(true);
    this.service
      .update(row.id, {
        userId: row.userId,
        roleId: this.formRoleId(),
        hospitalId: this.formHospitalId() || undefined,
        startDate: this.formStartDate() || undefined,
        // A patient row keeps the state its verification gave it, and so
        // does a row a hospital admin may not switch on (QA D915).
        active:
          this.patientRoleSelected() || this.activationLocked() ? undefined : this.formActive(),
      })
      .subscribe({
        next: (updated) => {
          this.saving.set(false);
          this.toast.success(this.translate.instant('ASSIGN_ADMIN.UPDATED'));
          this.patchRow(updated);
          this.closeModal();
        },
        error: (err: HttpErrorResponse) => {
          this.saving.set(false);
          this.toast.error(err.error?.message ?? this.translate.instant('ASSIGN_ADMIN.SAVE_ERROR'));
        },
      });
  }

  /**
   * QA r117 (RT-J): what REALLY became of the invitation the server just attempted, read from its
   * per-channel report: « sent » only on a proven send, a warning for each channel that failed, and
   * when nothing went out at all, where to read the code to hand it over in person. An empty report
   * (nothing was attempted) says nothing.
   */
  private reportInvitation(row: AssignmentResponse): void {
    const report = row.activationDelivery;
    if (!report?.length) return;
    const sent = hasActivationSent(report);
    if (sent) this.toast.success(this.translate.instant('ASSIGN_ADMIN.NOTIFICATION_SENT'));
    for (const key of deliveryWarningKeys(report)) {
      this.toast.warning(this.translate.instant(key));
    }
    // An SMS the provider never answered about may have left: « nothing went out » would be false,
    // and its own warning already says what to do.
    const unconfirmed = report.some(
      (r) => (r.purpose ?? 'ACTIVATION') === 'ACTIVATION' && r.outcome === 'UNKNOWN',
    );
    if (sent || unconfirmed) return;
    this.sayWhereTheCodeIs(row);
  }

  private sayWhereTheCodeIs(row: AssignmentResponse): void {
    // Only the person who created the assignment can show its code: anyone else is told who.
    this.toast.info(
      this.isRegistrar(row)
        ? this.translate.instant('ASSIGN_ADMIN.CODE_IN_PERSON')
        : this.translate.instant('ASSIGN_ADMIN.CODE_IN_PERSON_REGISTRAR', {
            name: row.registeredByUserName || '—',
          }),
    );
  }

  submitRegen(): void {
    const row = this.selected();
    if (!row) return;
    this.saving.set(true);
    const send = this.regenResend();
    this.service.regenerateCode(row.id, send).subscribe({
      next: (updated) => {
        this.saving.set(false);
        this.toast.success(this.translate.instant('ASSIGN_ADMIN.REGENERATED'));
        this.reportInvitation(updated);
        // Not sent on request: say where to read the code, when the server shows it to this caller.
        if (!send && serverAllows(updated, 'REVEAL_CODE')) this.sayWhereTheCodeIs(updated);
        this.patchRow(updated);
        // R112-K3-02: the new code went out after the answer was written; re-read the row so its
        // last delivery outcome is the one of this send.
        if (updated.activationDelivery?.length) this.refreshRow(updated.id);
        this.closeModal();
      },
      error: (err: HttpErrorResponse) => {
        this.saving.set(false);
        this.toast.error(err.error?.message ?? this.translate.instant('ASSIGN_ADMIN.ACTION_ERROR'));
        // R113-K3-01: as for a resend, a refused send of the new code was recorded on the row.
        if (attemptMayHaveBeenRecorded(err)) this.refreshRow(row.id);
      },
    });
  }

  resendNotification(row: AssignmentResponse): void {
    this.service.resendNotification(row.id).subscribe({
      next: (report) => {
        // "Sent" only on a proven SENT outcome: an empty report (nothing
        // attempted) or a NO_CONTACT-only report must not recreate the old
        // false-positive success toast.
        if (hasActivationSent(report)) {
          this.toast.success(this.translate.instant('ASSIGN_ADMIN.NOTIFICATION_SENT'));
        }
        const warnings = deliveryWarningKeys(report);
        for (const key of warnings) {
          this.toast.warning(this.translate.instant(key));
        }
        if (!hasActivationSent(report) && warnings.length === 0) {
          this.toast.info(this.translate.instant('DELIVERY.NOTHING_TO_SEND'));
        }
        // A resend may issue a fresh code (an expired one is renewed): re-read the row so its
        // server-listed actions (« Afficher le code ») follow, here and in an open detail.
        this.refreshRow(row.id);
      },
      // QA r22: the server refuses (409) to re-send the activation of an
      // account already activated; its localized reason is shown.
      error: (err: HttpErrorResponse) => {
        this.toastRefusal(err, 'ASSIGN_ADMIN.ACTION_ERROR');
        // R113-K3-01: a send the provider refused was still recorded (one more attempt, the
        // reason): re-read the row so the list shows it without a reload.
        if (attemptMayHaveBeenRecorded(err)) this.refreshRow(row.id);
      },
    });
  }

  /**
   * QA D902: the signed-in account's own row. A super-admin deleted their own
   * global assignment from here and lost the role; the server refuses it now,
   * and the row offers no delete or deactivate to begin with.
   */
  isOwnRow(row: AssignmentResponse): boolean {
    const me = this.auth.getUserProfile()?.id ?? this.auth.getUserId();
    return !!me && row.userId === me;
  }

  async deactivate(row: AssignmentResponse): Promise<void> {
    // QA CX-010: one click took the role away.
    const confirmed = await this.confirmService.ask({
      titleKey: 'ASSIGN_ADMIN.DEACTIVATE_CONFIRM',
      confirmKey: 'ASSIGN_ADMIN.DEACTIVATE',
    });
    if (!confirmed) return;
    this.service.deactivate(row.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('ASSIGN_ADMIN.DEACTIVATED'));
        // The row as the server now sees it, its actions included (QA R107-07):
        // a switched-off row offers no « Désactiver » and may offer « Réactiver ».
        this.patchRow({ ...row, active: false, availableActions: [] });
        this.refreshRow(row.id);
      },
      // QA D902: a 409 says why in the reader's language (the platform's
      // last super-admin, your own assignment).
      error: (err: HttpErrorResponse) => this.toastRefusal(err, 'ASSIGN_ADMIN.ACTION_ERROR'),
    });
  }

  /** The server's own refusal (e.g. the 409 on an activated account) when it has one, else the fallback. */
  private toastRefusal(err: HttpErrorResponse, fallbackKey: string): void {
    this.toast.error(refusalReason(err) ?? this.translate.instant(fallbackKey));
  }

  async delete(row: AssignmentResponse): Promise<void> {
    if (
      !(await this.confirmService.ask({
        titleKey: 'ASSIGN_ADMIN.DELETE_CONFIRM',
        confirmKey: 'COMMON.DELETE',
      }))
    )
      return;
    this.service.delete(row.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('ASSIGN_ADMIN.DELETED'));
        this.rows.update((list) => list.filter((r) => r.id !== row.id));
      },
      // QA round 14: the server names what still uses the assignment
      // (staff, encounters, departments...), in the reader's language.
      error: (err: HttpErrorResponse) =>
        this.toastRefusal(
          err,
          err.status === 409 ? 'ASSIGN_ADMIN.DELETE_CONFLICT' : 'ASSIGN_ADMIN.ACTION_ERROR',
        ),
    });
  }

  /* ── Bulk import ── */

  onImportFile(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file) return;
    this.importFileName.set(file.name);
    const reader = new FileReader();
    reader.onload = () => this.importCsv.set(String(reader.result ?? ''));
    reader.readAsText(file);
  }

  submitImport(): void {
    if (!this.importCsv().trim()) {
      this.toast.error(this.translate.instant('ASSIGN_ADMIN.IMPORT_FILE_REQUIRED'));
      return;
    }
    this.saving.set(true);
    this.service
      .bulkImport({
        csvContent: this.importCsv(),
        delimiter: this.importDelimiter() || undefined,
        defaultRoleId: this.importDefaultRoleId() || undefined,
        defaultHospitalId: this.importDefaultHospitalId() || undefined,
        defaultActive: this.importDefaultActive(),
        sendNotifications: this.importSendNotifications(),
        skipConflicts: this.importSkipConflicts(),
      })
      .subscribe({
        next: (res) => {
          this.saving.set(false);
          this.importResult.set(res);
          this.reloadAfterChange(this.page());
        },
        error: (err: HttpErrorResponse) => {
          this.saving.set(false);
          this.toast.error(
            err.error?.message ?? this.translate.instant('ASSIGN_ADMIN.IMPORT_ERROR'),
          );
        },
      });
  }

  toggleMultiHospital(id: string): void {
    this.multiHospitalIds.update((set) => {
      const next = new Set(set);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  /** Re-reads one row (its state and its server-listed actions) after a change that returns nothing. */
  private refreshRow(id: string): void {
    this.service.getById(id).subscribe({
      next: (fresh) => this.patchRow(fresh),
      // The row stays as patched (no action offered) until the next load.
      error: () => undefined,
    });
  }

  private patchRow(updated: AssignmentResponse): void {
    this.rows.update((list) => list.map((r) => (r.id === updated.id ? updated : r)));
    if (this.selected()?.id === updated.id) this.selected.set(updated);
  }
}

/**
 * A refusal that happened before anything was sent (no right, no such row, already activated)
 * changed nothing; any other error may follow a send the server attempted and recorded.
 */
function attemptMayHaveBeenRecorded(err: HttpErrorResponse): boolean {
  return ![0, 401, 403, 404, 409].includes(err.status);
}
