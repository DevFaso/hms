import { textMatches } from '../shared/person-search';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import {
  Component,
  ElementRef,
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

import {
  PanelAssignment,
  PanelOverviewRow,
  PanelRole,
  PanelService,
} from '../services/panel.service';
import { StaffResponse, StaffService } from '../services/staff.service';
import { PatientResponse } from '../services/patient.service';
import { PatientPickerComponent } from '../shared/patient-picker/patient-picker.component';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { ToastService } from '../core/toast.service';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { bareRole } from '../core/role-token';

import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
/**
 * QA D1612 (round 44): the roles `PatientPanelController` lets write an
 * empanelment (assign and end). The hospital admin opens `/panels` for the
 * overview, but the server keeps that role off per-patient panels (E9 #67,
 * decision D5), so the write buttons are shown to these roles only.
 */
export const PANEL_WRITE_ROLES: readonly string[] = [
  'ROLE_NURSE',
  'ROLE_MIDWIFE',
  'ROLE_DOCTOR',
  'ROLE_SUPER_ADMIN',
];

/**
 * QA D1614 (round 44): who may own a panel, mirroring `PanelService.PANEL_OWNER_ROLES`
 * (doctors, physicians and surgeons, nurses, midwives). Bare codes, as `bareRole` reads them.
 */
export const PANEL_OWNER_ROLES: readonly string[] = [
  'DOCTOR',
  'PHYSICIAN',
  'SURGEON',
  'NURSE',
  'MIDWIFE',
];

/** Whether a staff member may own a panel (the owner select offers only these). */
export function canOwnPanel(staff: StaffResponse): boolean {
  const code = bareRole(staff.roleCode)?.toUpperCase();
  return !!code && PANEL_OWNER_ROLES.includes(code);
}
/**
 * Panel management (Tier 2 item 37).
 *
 * <p>Three surfaces on one page: the caller's own live panel (or a hint
 * when they have no staff profile at the active hospital), the empanelment
 * form (shared patient picker + a staff select, mirroring the backend's
 * supersede-on-reassign rule), and — admins only — the per-(provider, role)
 * overview whose rows drill into that provider's panel for that role.
 *
 * <p>Every request here is hospital-pinned server-side, so a super-admin in
 * GLOBAL view has nothing to ask yet: loads are deferred until the scope
 * chip pins a hospital, and everything reloads (and the drilldown clears)
 * on scopeChange.
 */
@Component({
  selector: 'app-panel',
  standalone: true,
  imports: [
    DateFieldDirective,
    DateTimePipe,
    SubmitGuardDirective,
    ModalDialogDirective,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    RouterModule,
    TranslateModule,
    PatientPickerComponent,
  ],
  templateUrl: './panel.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './panel.scss',
})
export class PanelComponent implements OnInit {
  /** The page's element (absent when the class is built outside a template, as some specs do). */
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef, { optional: true });
  private readonly panelService = inject(PanelService);
  private readonly staffService = inject(StaffService);
  private readonly roleCtx = inject(RoleContextService);
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  readonly roles: PanelRole[] = ['PRIMARY_PROVIDER', 'CHW'];

  /** Both worklists ask for one server page; the server caps at 200 anyway. */
  private static readonly PAGE_SIZE = 200;

  /* ── my panel ── */
  myPanelRows = signal<PanelAssignment[]>([]);
  myPanelTotal = signal(0);
  myPanelLoading = signal(false);
  /** True when the caller has no staff profile here — a hint, not an error. */
  noStaffProfile = signal(false);

  /* ── empanelment form ── */
  showAssign = signal(false);
  saving = signal(false);
  selectedPatient = signal<PatientResponse | null>(null);
  staffOptions = signal<StaffResponse[]>([]);
  staffFilter = signal('');
  formStaffId = signal<string>('');
  formRole = signal<PanelRole>('PRIMARY_PROVIDER');
  formAssignedOn = signal<string>('');

  /* ── admin overview ── */
  overviewRows = signal<PanelOverviewRow[]>([]);
  readonly providerSearch = signal('');
  readonly providerRoleFilter = signal<PanelRole | ''>('');
  readonly activeAssignments = computed(() =>
    this.overviewRows().reduce((sum, row) => sum + row.activeCount, 0),
  );
  /**
   * r101 follow-up (date-guarded loaders): a read the reader asks for (Refresh, Retry, a filter, a
   * tab, a page) never happens while a date field on screen shows a day the field refuses: it
   * would read with the last accepted one. A re-read after a change (a save, a delete) stays
   * unchecked and re-reads what was already loaded.
   */
  refresh(): void {
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    // Refresh also re-asks for the write capabilities after a failed load.
    this.capabilities.refresh();
    this.reloadMyPanelAfterChange();
    if (this.isAdmin()) this.loadOverview();
    const selected = this.drilldownProvider();
    if (selected) this.openDrilldown(selected);
  }
  readonly visibleOverviewRows = computed(() => {
    const term = this.providerSearch().trim().toLocaleLowerCase();
    return this.overviewRows().filter(
      (row) =>
        (!this.providerRoleFilter() || row.panelRole === this.providerRoleFilter()) &&
        (!term || row.providerName?.toLocaleLowerCase().includes(term)),
    );
  });
  readonly loadedProviders = computed(
    () => new Set(this.overviewRows().map((row) => row.providerStaffId)).size,
  );
  overviewLoading = signal(false);
  myPanelFailed = signal(false);
  overviewFailed = signal(false);
  drilldownProvider = signal<PanelOverviewRow | null>(null);
  drilldownRows = signal<PanelAssignment[]>([]);
  drilldownTotal = signal(0);

  /* ── end-assignment modal ── */
  ending = signal<PanelAssignment | null>(null);
  endReason = signal('');

  /* ── dialog focus management (registries pattern) ── */
  private readonly assignDialog = viewChild<ElementRef<HTMLElement>>('assignDialog');
  private readonly endDialog = viewChild<ElementRef<HTMLElement>>('endDialog');
  private dialogOpener: HTMLElement | null = null;

  readonly pickerHospitalId = computed(() => this.roleCtx.effectiveHospitalIdForRequest());
  readonly isAdmin = computed(() =>
    this.roleCtx.hasAnyActiveRole(['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN']),
  );
  /** QA D1612: assign and end are offered only to the roles the server lets write them. */
  readonly canEmpanel = computed(
    () =>
      // r96: a platform administrator holding no role at the hospital reads the panels.
      this.capabilities.canWrite('patientRecordWrite') &&
      this.roleCtx.hasAnyActiveRole([...PANEL_WRITE_ROLES]),
  );

  /** The staff select filtered client-side; see the ceiling note in openAssign. */
  readonly filteredStaff = computed(() => {
    const term = this.staffFilter().trim();
    // QA D1614: only clinical staff can own a panel; the server refuses the others.
    const options = this.staffOptions().filter(canOwnPanel);
    if (!term) return options;
    return options.filter((s) => textMatches(s.name, term));
  });

  readonly myPanelTruncated = computed(() => this.myPanelTotal() > this.myPanelRows().length);
  readonly drilldownTruncated = computed(() => this.drilldownTotal() > this.drilldownRows().length);

  ngOnInit(): void {
    this.capabilities.refresh();
    // The route gate builds this page only with a hospital pinned, and
    // rebuilds it on a scope change, so every load starts from empty state.
    // QA D2127: a super-admin acting as such has no staff row at the scoped
    // hospital, so « my panel » is not asked for: it could only be refused.
    if (this.roleCtx.hasAnyActiveRoleExactly(['ROLE_SUPER_ADMIN'])) {
      this.noStaffProfile.set(true);
    } else {
      this.loadMyPanel();
    }
    if (this.isAdmin()) {
      this.loadOverview();
    }
  }

  loadMyPanel(): void {
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    this.reloadMyPanelAfterChange();
  }

  reloadMyPanelAfterChange(): void {
    this.myPanelLoading.set(true);
    this.myPanelFailed.set(false);
    this.panelService.myPanel(0, PanelComponent.PAGE_SIZE).subscribe({
      next: (page) => {
        this.myPanelLoading.set(false);
        this.myPanelRows.set(page.content ?? []);
        this.myPanelTotal.set(page.totalElements ?? 0);
        this.noStaffProfile.set(false);
      },
      error: (err: HttpErrorResponse) => {
        this.myPanelLoading.set(false);
        // 400 "no staff profile" is an expected state for pure-admin
        // accounts, not an outage — render the hint, keep the page usable.
        if (err.status === 400) {
          this.noStaffProfile.set(true);
        } else {
          this.myPanelFailed.set(true);
        }
      },
    });
  }

  loadOverview(): void {
    this.overviewLoading.set(true);
    this.overviewFailed.set(false);
    this.panelService.overview().subscribe({
      next: (rows) => {
        this.overviewLoading.set(false);
        this.overviewRows.set(rows);
        this.overviewFailed.set(false);
      },
      // Unavailable, never "no panels": an outage must not read as an
      // empty hospital (same stance as the registries counts).
      error: () => {
        this.overviewLoading.set(false);
        this.overviewFailed.set(true);
      },
    });
  }

  openAssign(event?: Event): void {
    if (!this.canEmpanel()) return;
    this.dialogOpener = (event?.currentTarget as HTMLElement) ?? null;
    this.showAssign.set(true);
    this.selectedPatient.set(null);
    this.staffFilter.set('');
    this.formStaffId.set('');
    this.formRole.set('PRIMARY_PROVIDER');
    this.formAssignedOn.set('');
    if (this.staffOptions().length === 0) {
      // KNOWN CEILING: StaffService.list returns the first 200 active staff.
      // The client-side filter makes those findable; a facility beyond 200
      // clinical staff needs a paged/searchable owner endpoint (deferred —
      // this deployment's hospitals are far below that today).
      this.staffService.list(this.pickerHospitalId() ?? undefined).subscribe({
        next: (staff) => this.staffOptions.set(staff),
        error: () => this.toast.error(this.translate.instant('PANEL.STAFF_LOAD_FAILED')),
      });
    }
    this.focusDialogSoon(() => this.assignDialog()?.nativeElement);
  }

  closeAssign(): void {
    this.showAssign.set(false);
    this.restoreOpenerFocus();
  }

  onPatientSelected(patient: PatientResponse | null): void {
    this.selectedPatient.set(patient);
  }

  submitAssign(): void {
    if (!this.canEmpanel()) return;
    const patient = this.selectedPatient();
    const staffId = this.formStaffId();
    if (!patient || !staffId || this.saving()) return;
    this.saving.set(true);
    this.panelService
      .assign(patient.id, {
        providerStaffId: staffId,
        panelRole: this.formRole(),
        assignedOn: this.formAssignedOn() || undefined,
      })
      .subscribe({
        next: () => {
          this.saving.set(false);
          this.closeAssign();
          this.toast.success(this.translate.instant('PANEL.ASSIGNED'));
          this.reloadMyPanelAfterChange();
          if (this.isAdmin()) this.loadOverview();
        },
        error: (err: HttpErrorResponse) => {
          this.saving.set(false);
          this.toast.error(err.error?.message ?? this.translate.instant('PANEL.ACTION_FAILED'));
        },
      });
  }

  openDrilldown(row: PanelOverviewRow): void {
    this.drilldownProvider.set(row);
    this.drilldownRows.set([]);
    this.drilldownTotal.set(0);
    // Role passed through: the overview counts one (provider, role) pair,
    // so the drilldown must show exactly that cohort.
    this.panelService
      .providerPanel(row.providerStaffId, row.panelRole, 0, PanelComponent.PAGE_SIZE)
      .subscribe({
        next: (page) => {
          this.drilldownRows.set(page.content ?? []);
          this.drilldownTotal.set(page.totalElements ?? 0);
        },
        error: () => this.toast.error(this.translate.instant('PANEL.LOAD_FAILED')),
      });
  }

  openEnd(assignment: PanelAssignment, event?: Event): void {
    if (!this.canEmpanel()) return;
    this.dialogOpener = (event?.currentTarget as HTMLElement) ?? null;
    this.ending.set(assignment);
    this.endReason.set('');
    this.focusDialogSoon(() => this.endDialog()?.nativeElement);
  }

  closeEnd(): void {
    this.ending.set(null);
    this.restoreOpenerFocus();
  }

  submitEnd(): void {
    if (!this.canEmpanel()) return;
    const assignment = this.ending();
    const reason = this.endReason().trim();
    if (!assignment || !reason || this.saving()) return;
    this.saving.set(true);
    this.panelService.end(assignment.patientId, assignment.id, reason).subscribe({
      next: () => {
        this.saving.set(false);
        this.closeEnd();
        this.toast.success(this.translate.instant('PANEL.ENDED'));
        this.reloadMyPanelAfterChange();
        const drill = this.drilldownProvider();
        if (drill) this.openDrilldown(drill);
        if (this.isAdmin()) this.loadOverview();
      },
      error: (err: HttpErrorResponse) => {
        this.saving.set(false);
        this.toast.error(err.error?.message ?? this.translate.instant('PANEL.ACTION_FAILED'));
      },
    });
  }

  roleKey(role: PanelRole): string {
    return role === 'CHW' ? 'PANEL.ROLE_CHW' : 'PANEL.ROLE_PRIMARY';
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
    // The dialog renders on the next change-detection pass.
    setTimeout(() => resolve()?.focus(), 0);
  }

  private restoreOpenerFocus(): void {
    this.dialogOpener?.focus();
    this.dialogOpener = null;
  }
}
