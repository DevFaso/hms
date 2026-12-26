import { textMatches } from '../shared/person-search';
import { EmailAddressComponent } from '../shared/email-address.component';
import { assignmentReactivationHref } from '../shared/assignment-reactivation';
import { refuseFields } from '../shared/forms/invalid-fields';
import {
  Component,
  computed,
  ElementRef,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';

import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { NavAccessService } from '../core/nav-access.service';
import { ClockTimePipe } from '../shared/pipes/clock-time.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import {
  StaffDeactivationImpact,
  StaffEligibleUser,
  StaffService,
  StaffResponse,
  StaffUpsertRequest,
} from '../services/staff.service';
import {
  HospitalService,
  HospitalResponse,
  isOpenForAssignment,
} from '../services/hospital.service';
import { ToastService } from '../core/toast.service';
import { DepartmentLookupService } from '../services/department-lookup.service';
import { RoleContextService } from '../core/role-context.service';
import { PermissionService } from '../core/permission.service';
import { AuthService } from '../auth/auth.service';
import { PluralPipe } from '../shared/i18n/plural';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import { localDateString } from '../shared/date-utils';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { serverAllows } from '../shared/server-actions';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { CardSortChange, CardSortComponent } from '../shared/card-sort/card-sort.component';

import { DateFieldDirective } from '../shared/forms/date-field.directive';
/**
 * QA r41 (L2): the field reasons of one refusal as one sentence each. Some reasons end in a
 * period and some do not, so joining them with ". " printed ".." between two of them.
 */
export function joinReasons(reasons: unknown[]): string {
  const parts = reasons
    .map((r) =>
      String(r ?? '')
        .trim()
        .replace(/[.!?]+$/, ''),
    )
    .filter((r) => r.length > 0);
  return parts.length ? `${parts.join('. ')}.` : '';
}

/** QA r117: the id of the « I confirm the move » box, the field a move refused for lack of it marks. */
const MOVE_CONFIRM_ID = 'sMoveConfirm';
const USER_FIELD_ID = 'sUser';
const HOSPITAL_FIELD_ID = 'sHospital';
/** Every field « save » may refuse, so a fixed one loses its mark. */
const SUBMIT_FIELD_IDS = [USER_FIELD_ID, HOSPITAL_FIELD_ID, MOVE_CONFIRM_ID];

/** QA D541 — the legacy HOSPITAL_ADMINISTRATOR rows still match the one "hospital admin" filter. */
function canonicalJobTitle(title: string | null | undefined): string {
  return title === 'HOSPITAL_ADMINISTRATOR' ? 'HOSPITAL_ADMIN' : (title ?? '');
}

@Component({
  selector: 'app-staff-list',
  standalone: true,
  imports: [
    DateFieldDirective,
    EmailAddressComponent,
    RouterLink,
    SubmitGuardDirective,
    FormsModule,
    TranslateModule,
    PluralPipe,
    EnumLabelPipe,
    RoleLabelPipe,
    ModalDialogDirective,
    CardSortComponent,
    ClockTimePipe,
    DateTimePipe,
    ServerTimePipe,
  ],
  templateUrl: './staff-list.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './staff-list.scss',
})
export class StaffListComponent implements OnInit {
  /** Optional: specs that build the class in an injection context have no host element. */
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef, { optional: true });
  private readonly staffService = inject(StaffService);
  private readonly departmentLookup = inject(DepartmentLookupService);
  private readonly hospitalService = inject(HospitalService);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  private readonly permissions = inject(PermissionService);
  private readonly translate = inject(TranslateService);
  private readonly auth = inject(AuthService);
  private readonly navAccess = inject(NavAccessService);

  /** QA D6301 (r94): a member's department opens its record where the role may open /departments. */
  canOpenDepartments(): boolean {
    return this.navAccess.canOpen('/departments');
  }

  /** True when the user can create/edit/delete staff (admin roles only). */
  readonly canManageStaff = this.permissions.hasPermission('Manage Staff');

  staff = signal<StaffResponse[]>([]);
  filtered = signal<StaffResponse[]>([]);
  searchTerm = '';
  loading = signal(true);

  /* Filter state */
  deptFilter = '';
  employmentTypeFilter = '';
  jobTitleFilter = '';
  roleFilter = '';
  readonly sortField = signal<'name' | 'role' | 'department' | 'hospital'>('name');
  readonly sortDirection = signal<'asc' | 'desc'>('asc');
  readonly sortColumns = [
    { field: 'name', label: 'STAFF.FULL_NAME' },
    { field: 'role', label: 'STAFF.ROLE' },
    { field: 'department', label: 'STAFF.DEPARTMENT' },
    { field: 'hospital', label: 'ENCOUNTERS.HOSPITAL' },
  ];
  onCardSort(change: CardSortChange): void {
    const field = this.sortColumns.find((column) => column.field === change.field)?.field;
    if (field === 'name' || field === 'role' || field === 'department' || field === 'hospital') {
      this.sortField.set(field);
      this.sortDirection.set(change.direction);
    }
  }
  readonly sortedStaff = computed(() => {
    const field = this.sortField();
    const value = (s: StaffResponse) =>
      field === 'role'
        ? s.roleName || s.roleCode || ''
        : field === 'department'
          ? s.departmentName || ''
          : field === 'hospital'
            ? s.hospitalName || ''
            : s.name || '';
    const direction = this.sortDirection() === 'asc' ? 1 : -1;
    return [...this.filtered()].sort(
      (a, b) => direction * value(a).localeCompare(value(b), undefined, { sensitivity: 'base' }),
    );
  });
  readonly uniqueRoles = computed(() =>
    [
      ...new Set(
        this.staff()
          .map((s) => s.roleCode || s.roleName)
          .filter((v): v is string => !!v),
      ),
    ].sort(),
  );

  sortBy(field: 'name' | 'role' | 'department' | 'hospital'): void {
    if (this.sortField() === field)
      this.sortDirection.update((value) => (value === 'asc' ? 'desc' : 'asc'));
    else {
      this.sortField.set(field);
      this.sortDirection.set('asc');
    }
  }

  /** Whether a job title is worth its own line under the role: not blank and not the same words. */
  addsToRole(role: string, title: string): boolean {
    const words = (text: string) => text.trim().toLocaleLowerCase();
    return words(title) !== '' && words(title) !== words(role);
  }

  sortAria(
    field: 'name' | 'role' | 'department' | 'hospital',
  ): 'ascending' | 'descending' | 'none' {
    return this.sortField() !== field
      ? 'none'
      : this.sortDirection() === 'asc'
        ? 'ascending'
        : 'descending';
  }
  /** QA D4319: a list that spans hospitals is narrowed to one, and to active or deactivated staff. */
  hospitalFilter = '';
  statusFilter: '' | 'ACTIVE' | 'INACTIVE' = '';
  uniqueHospitals = computed(() =>
    Array.from(
      new Set(
        this.staff()
          .map((s) => s.hospitalName)
          .filter((name): name is string => !!name),
      ),
    ).sort((a, b) => a.localeCompare(b)),
  );
  showFilters = signal(false);

  hospitals = signal<HospitalResponse[]>([]);
  users = signal<StaffEligibleUser[]>([]);

  // Create / Edit
  showModal = signal(false);
  editing = signal<StaffResponse | null>(null);
  saving = signal(false);
  form: StaffUpsertRequest = this.emptyForm();

  // Delete
  showDeleteConfirm = signal(false);
  deletingStaff = signal<StaffResponse | null>(null);
  deleting = signal(false);

  /** EmploymentType's constants. VOLUNTEER was listed here and is not one — picking it failed the save. */
  readonly employmentTypes = ['FULL_TIME', 'PART_TIME', 'CONTRACT', 'LOCUM', 'INTERN'];

  /**
   * Exact values from the backend JobTitle enum.
   * PATIENT / VISITOR / SUPER_ADMIN are omitted — not valid staff job titles.
   */
  readonly jobTitles = [
    'DOCTOR',
    'PHYSICIAN',
    'NURSE_PRACTITIONER',
    'NURSE',
    'MIDWIFE',
    'SURGEON',
    'ANESTHESIOLOGIST',
    'RADIOLOGIST',
    'PHYSIOTHERAPIST',
    'PSYCHOLOGIST',
    'PHARMACIST',
    'LAB_TECHNICIAN',
    'LAB_DIRECTOR',
    'LABORATORY_SCIENTIST',
    'QUALITY_MANAGER',
    'TECHNICIAN',
    // QA D541: HOSPITAL_ADMINISTRATOR is the legacy spelling of HOSPITAL_ADMIN;
    // both read "Administrateur hôpital", so offering both listed it twice.
    'HOSPITAL_ADMIN',
    'ADMINISTRATIVE_STAFF',
    'ADMINISTRATIVE_ASSISTANT',
    'RECEPTIONIST',
    'BILLING_SPECIALIST',
    'SOCIAL_WORKER',
    'HUMAN_RESOURCES',
    'IT_SUPPORT',
    'CLEANING_STAFF',
    'SECURITY_PERSONNEL',
  ];

  /**
   * Exact values from the backend Specialization enum.
   * Grouped by clinical category — no free-text allowed.
   */
  readonly specializations = [
    // Doctors (licence optional)
    'GENERAL_PRACTICE',
    'CARDIOLOGY',
    'NEUROLOGY',
    'PEDIATRICS',
    'ORTHOPEDICS',
    'DERMATOLOGY',
    'GYNECOLOGY',
    'ONCOLOGY',
    'RADIOLOGY',
    'PSYCHIATRY',
    // Nurses (licence optional)
    'GENERAL_NURSE',
    'ICU_NURSE',
    'PEDIATRIC_NURSE',
    'SURGICAL_NURSE',
    // Pharmacists (licence optional)
    'CLINICAL_PHARMACY',
    'HOSPITAL_PHARMACY',
    // Lab staff (LAB_TECHNICIAN + PATHOLOGY require licence; MICROBIOLOGY role-dependent)
    'LAB_TECHNICIAN',
    'PATHOLOGY',
    'MICROBIOLOGY',
    // Default / non-clinical
    'OTHER',
  ];

  /**
   * Job titles that take a medical licence number. The number is OPTIONAL for all of them
   * (clinicians are credentialed on their diploma; decision 2026-11-09): the field is shown for
   * these titles, never required, and an empty one is simply not sent.
   *
   * Rules (aligned with international medical standards + backend validation):
   *   ✅ ALL doctors/clinicians     — DOCTOR, PHYSICIAN, SURGEON, ANESTHESIOLOGIST,
   *                                   RADIOLOGIST, PHYSIOTHERAPIST, PSYCHOLOGIST
   *   ✅ ALL nurses                  — NURSE, NURSE_PRACTITIONER, MIDWIFE
   *   ✅ ALL pharmacists             — PHARMACIST
   *   ✅ Lab / diagnostic staff      — LAB_TECHNICIAN, LABORATORY_SCIENTIST
   *   ❌ Administrative / support    — RECEPTIONIST, ADMIN_STAFF, HR, IT, etc. → no licence
   */
  private readonly licencedTitles = new Set([
    // Doctors & clinicians
    'DOCTOR',
    'PHYSICIAN',
    'SURGEON',
    'ANESTHESIOLOGIST',
    'RADIOLOGIST',
    'PHYSIOTHERAPIST',
    'PSYCHOLOGIST',
    // Nurses
    'NURSE',
    'NURSE_PRACTITIONER',
    'MIDWIFE',
    // Pharmacists
    'PHARMACIST',
    // Lab & diagnostic
    'LAB_TECHNICIAN',
    'LABORATORY_SCIENTIST',
  ]);

  /**
   * Physician titles: the specialization list is medical specialties
   * (cardiology, paediatrics...), which a pharmacist, nurse or lab scientist
   * does not have (QA D195). The server requires one for doctors and
   * radiologists only.
   */
  private readonly specialtyTitles = new Set([
    'DOCTOR',
    'PHYSICIAN',
    'SURGEON',
    'ANESTHESIOLOGIST',
    'RADIOLOGIST',
  ]);

  /** Whether the currently-selected job title takes a medical specialization */
  get needsSpecialization(): boolean {
    return this.specialtyTitles.has(this.form.jobTitle ?? '');
  }

  get needsLicence(): boolean {
    return this.licencedTitles.has(this.form.jobTitle ?? '');
  }

  ngOnInit(): void {
    this.loadStaff();
    this.loadAssignedHospitals();
    // QA r111 P3-05: the account picker is filled per hospital, when the form opens
    // (loadDepartmentsFor), from GET /staff/eligible-users: never the user directory.
  }

  /** ── TENANT ISOLATION: only SUPER_ADMIN may choose from all hospitals ── */
  private loadAssignedHospitals(): void {
    if (this.roleContext.isSuperAdmin()) {
      this.hospitalService.list().subscribe({
        next: (data) => this.hospitals.set(data),
      });
    } else {
      this.hospitalService.getMyHospitalAsResponse().subscribe({
        next: (h) => {
          this.hospitals.set([h]);
          this.form.hospitalName = h.name;
        },
      });
    }
  }

  /**
   * QA D818: the super-admin's hospital options. A new staff member is never
   * placed at an archived hospital; an edited one keeps showing their own,
   * even if it has closed since.
   */
  hospitalOptions(): HospitalResponse[] {
    const current = this.editing()?.hospitalName;
    return this.hospitals().filter((h) => isOpenForAssignment(h) || h.name === current);
  }

  get lockedHospitalName(): string {
    const h = this.hospitals();
    return h.length === 1 ? h[0].name : this.translate.instant('COMMON.NO_HOSPITAL_ASSIGNED');
  }

  get hospitalLocked(): boolean {
    return !this.roleContext.isSuperAdmin();
  }

  loadStaff(): void {
    this.loading.set(true);
    this.staffService.list().subscribe({
      next: (data) => {
        this.staff.set(data);
        this.applyFilter();
        this.loading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('STAFF.LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  applyFilter(): void {
    const term = this.searchTerm.toLowerCase().trim();
    let result = this.staff();

    if (this.hospitalFilter) {
      result = result.filter((s) => s.hospitalName === this.hospitalFilter);
    }
    if (this.statusFilter) {
      const wantActive = this.statusFilter === 'ACTIVE';
      result = result.filter((s) => s.active === wantActive);
    }
    if (this.deptFilter) {
      result = result.filter((s) => s.departmentName === this.deptFilter);
    }
    if (this.employmentTypeFilter) {
      result = result.filter((s) => s.employmentType === this.employmentTypeFilter);
    }
    if (this.jobTitleFilter) {
      const wanted = canonicalJobTitle(this.jobTitleFilter);
      result = result.filter((s) => canonicalJobTitle(s.jobTitle) === wanted);
    }
    if (this.roleFilter)
      result = result.filter((s) => (s.roleCode || s.roleName) === this.roleFilter);
    if (term) {
      result = result.filter(
        (s) =>
          textMatches(s.name, term) ||
          textMatches(s.email, term) ||
          textMatches(s.departmentName, term) ||
          textMatches(s.jobTitle, term) ||
          textMatches(s.roleName, term),
      );
    }
    this.filtered.set(result);
  }

  clearFilters(): void {
    this.searchTerm = '';
    this.deptFilter = '';
    this.employmentTypeFilter = '';
    this.jobTitleFilter = '';
    this.roleFilter = '';
    this.hospitalFilter = '';
    this.statusFilter = '';
    this.applyFilter();
  }

  get activeFilterCount(): number {
    return [
      this.deptFilter,
      this.employmentTypeFilter,
      this.jobTitleFilter,
      this.roleFilter,
      this.hospitalFilter,
      this.statusFilter,
    ].filter(Boolean).length;
  }

  uniqueDepartments = computed(() =>
    [
      ...new Set(
        this.staff()
          .map((s) => s.departmentName)
          .filter(Boolean) as string[],
      ),
    ].sort((a, b) => a.localeCompare(b)),
  );

  // ---------- Departments (QA r70 D3202) ----------
  /** The chosen hospital's active departments, by name (the staff write resolves a department by its name). */
  private readonly departmentNames = signal<string[]>([]);
  readonly departmentsFailed = signal(false);
  /** The member's current department stays offered, even if it is no longer active. */
  readonly departmentOptions = computed(() => {
    const names = this.departmentNames();
    const current = this.editing()?.departmentName;
    return current && !names.includes(current) ? [current, ...names] : names;
  });

  /**
   * Review of #1732, round 13: the admin picked another hospital. The account and department chosen
   * for the previous one no longer apply: the account goes back to the record's own (or none) and the
   * department is cleared, then both lists load for the new hospital.
   */
  onHospitalChange(hospitalName: string | null | undefined): void {
    // QA r117: a confirmation given for one destination never carries over to another.
    this.moveConfirmed.set(false);
    this.form.userId = this.currentUserOption()[0]?.id ?? '';
    this.form.departmentName = '';
    this.loadDepartmentsFor(hospitalName);
  }

  /** In-flight list requests: a new hospital cancels the previous one's, so its answer never lands late. */
  private departmentsRequest: { unsubscribe(): void } | null = null;
  private eligibleUsersRequest: { unsubscribe(): void } | null = null;

  loadDepartmentsFor(hospitalName: string | null | undefined): void {
    this.departmentsRequest?.unsubscribe();
    this.departmentsRequest = null;
    this.departmentNames.set([]);
    this.departmentsFailed.set(false);
    const hospital = this.hospitals().find((h) => h.name === hospitalName);
    this.loadEligibleUsers(hospital?.id);
    if (!hospital) return;
    this.departmentsRequest = this.departmentLookup.getActiveDepartments(hospital.id).subscribe({
      next: (list) =>
        this.departmentNames.set(
          list
            .map((d) => d.name)
            .sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' })),
        ),
      error: () => this.departmentsFailed.set(true),
    });
  }

  /**
   * QA r111 P3-05 (privacy): the accounts the form may link at this hospital, as the server
   * decides them: name and username, no patient account, no e-mail address. The account of the
   * record being edited stays listed even when it no longer qualifies (it is the current value).
   */
  private loadEligibleUsers(hospitalId: string | undefined): void {
    this.eligibleUsersRequest?.unsubscribe();
    this.eligibleUsersRequest = null;
    this.users.set(this.currentUserOption());
    if (!hospitalId || !this.canManageStaff) return;
    this.eligibleUsersRequest = this.staffService.eligibleUsers(hospitalId).subscribe({
      next: (list) => {
        const current = this.currentUserOption();
        const merged = [...current, ...list.filter((u) => !current.some((c) => c.id === u.id))];
        this.users.set(merged);
      },
      error: () => this.users.set(this.currentUserOption()),
    });
  }

  private currentUserOption(): StaffEligibleUser[] {
    const member = this.editing();
    if (!member?.userId) return [];
    // Review of #1732 (privacy): a login that is an e-mail address is never shown.
    const username = member.username && !member.username.includes('@') ? member.username : null;
    return [{ id: member.userId, name: member.name || username || '—', username }];
  }

  /**
   * QA r117 (RT-J): the edit names another hospital than the record's. Saving MOVES the person: they
   * stop working at the hospital they leave. The dialog says so and asks for an explicit confirmation
   * (the server refuses the move without it); a second hospital is a role assignment, not a move.
   */
  readonly moveConfirmed = signal(false);

  /** The hospital the edited record would leave, when the form names another one; null otherwise. */
  get hospitalLeft(): string | null {
    const current = this.editing()?.hospitalName;
    const chosen = this.form.hospitalName;
    return current && chosen && chosen !== current ? current : null;
  }

  onMoveConfirm(event: Event): void {
    this.moveConfirmed.set((event.target as HTMLInputElement).checked);
    if (this.moveConfirmed()) refuseFields(this.host?.nativeElement, [], [MOVE_CONFIRM_ID]);
  }

  // ---------- Create ----------
  openCreate(): void {
    this.form = this.emptyForm();
    this.editing.set(null);
    this.moveConfirmed.set(false);
    // Re-apply locked hospital after emptyForm() reset
    if (this.hospitalLocked) {
      const h = this.hospitals();
      if (h.length === 1) this.form.hospitalName = h[0].name;
    }
    this.loadDepartmentsFor(this.form.hospitalName);
    this.showModal.set(true);
  }

  // ---------- Edit ----------
  openEdit(member: StaffResponse): void {
    this.editing.set(member);
    this.moveConfirmed.set(false);
    // Sanitize specialization: clear any old free-text value that isn't a valid enum member
    const rawSpec = member.specialization ?? '';
    const validSpec = this.specializations.includes(rawSpec) ? rawSpec : '';
    this.form = {
      // Review of #1732 (privacy): the account is named by its id; no login or address travels.
      userId: member.userId ?? '',
      hospitalName: member.hospitalName ?? '',
      departmentName: member.departmentName ?? '',
      specialization: validSpec,
      licenseNumber: member.licenseNumber ?? '',
      jobTitle: member.jobTitle ?? '',
      employmentType: member.employmentType ?? '',
      startDate: member.startDate ?? '',
      roleName: member.roleCode ?? '',
    };
    this.loadDepartmentsFor(this.form.hospitalName);
    this.showModal.set(true);
  }

  closeModal(): void {
    this.showModal.set(false);
    this.editing.set(null);
    this.moveConfirmed.set(false);
  }

  submitForm(): void {
    const root = this.host?.nativeElement;
    if (!this.form.userId || !this.form.hospitalName) {
      const required = this.translate.instant('STAFF.USER_AND_HOSPITAL_REQUIRED');
      const blank = [
        ...(this.form.userId ? [] : [USER_FIELD_ID]),
        ...(this.form.hospitalName ? [] : [HOSPITAL_FIELD_ID]),
      ];
      refuseFields(root, blank, SUBMIT_FIELD_IDS, required);
      this.toast.error(required);
      return;
    }
    const moving = this.hospitalLeft !== null;
    if (moving && !this.moveConfirmed()) {
      const message = this.translate.instant('STAFF.MOVE_CONFIRM_REQUIRED');
      refuseFields(root, [MOVE_CONFIRM_ID], SUBMIT_FIELD_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(root, [], SUBMIT_FIELD_IDS);
    this.saving.set(true);
    const payload: StaffUpsertRequest = { ...this.form };
    // Only a real move carries the confirmation: an edit that keeps the hospital never does.
    if (moving) payload.confirmHospitalMove = true;
    delete payload.userEmail;
    if (!payload.departmentName) delete payload.departmentName;
    if (!payload.specialization) delete payload.specialization;
    if (!payload.licenseNumber) delete payload.licenseNumber;
    if (!payload.jobTitle) delete payload.jobTitle;
    if (!payload.employmentType) delete payload.employmentType;
    if (!payload.startDate) delete payload.startDate;
    if (!payload.roleName) delete payload.roleName;
    // Never send a specialization for a non-physician, nor a licence for a non-clinical role
    if (!this.needsSpecialization) {
      delete payload.specialization;
    }
    if (!this.needsLicence) {
      delete payload.licenseNumber;
    }

    const existing = this.editing();
    const request$ = existing
      ? this.staffService.update(existing.id, payload)
      : this.staffService.create(payload);

    request$.subscribe({
      next: () => {
        this.toast.success(this.translate.instant(existing ? 'STAFF.UPDATED' : 'STAFF.CREATED'));
        this.closeModal();
        this.saving.set(false);
        this.loadStaff();
      },
      error: (err) => {
        const body = err?.error;
        let msg: string = this.translate.instant(
          existing ? 'STAFF.UPDATE_FAILED' : 'STAFF.CREATE_FAILED',
        );
        if (body?.fieldErrors) {
          msg = joinReasons(Object.values(body.fieldErrors));
        } else if (body?.message) {
          msg = body.message;
        }
        this.toast.error(msg);
        this.saving.set(false);
      },
    });
  }

  // ---------- Delete ----------
  /**
   * QA D916: the signed-in admin's own card offers no "Deactivate", as on
   * /users and /admin-assignments (D902); the server refuses it anyway.
   */
  isOwnCard(member: StaffResponse): boolean {
    const me = this.auth.getUserProfile()?.id ?? this.auth.getUserId();
    return !!me && member.userId === me;
  }

  /** QA R107-07: whether the server takes this row action from the caller (`availableActions`). */
  readonly can = serverAllows;

  /** QA r111 P3-04: Actif, Inactif, or En attente d'activation (the server's status, when it sends one). */
  statusKey(member: StaffResponse): string {
    if (member.status === 'PENDING_ACTIVATION') return 'STAFF.STATUS_PENDING_ACTIVATION';
    return member.active ? 'COMMON.ACTIVE' : 'COMMON.INACTIVE';
  }

  /** R112-06: inactive, and not an account still waiting for its first activation. */
  wasDeactivated(member: StaffResponse): boolean {
    return !member.active && member.status !== 'PENDING_ACTIVATION';
  }

  reactivationHref(member: StaffResponse): string | null {
    return assignmentReactivationHref(member.assignmentId);
  }

  /** QA r111 P3-04: the assignment's activation-code tools; shown only behind REGENERATE_CODE. */
  activationCodeHref(member: StaffResponse): string | null {
    return assignmentReactivationHref(member.assignmentId);
  }

  /** QA r111 P3-01: what the deactivation does to the member's future work, shown before confirming. */
  readonly deactivationImpact = signal<StaffDeactivationImpact | null>(null);
  readonly impactLoading = signal(false);
  readonly impactFailed = signal(false);
  /** The preview request in flight: dropped when the dialog closes or another member's opens. */
  private impactRequest: { unsubscribe(): void } | null = null;

  confirmDelete(member: StaffResponse): void {
    this.impactRequest?.unsubscribe();
    this.deletingStaff.set(member);
    this.showDeleteConfirm.set(true);
    this.deactivationImpact.set(null);
    this.impactFailed.set(false);
    this.impactLoading.set(true);
    // Review of #1732: a late answer about someone else never fills this member's preview.
    const isCurrent = () => this.deletingStaff()?.id === member.id;
    this.impactRequest = this.staffService.deactivationImpact(member.id).subscribe({
      next: (impact) => {
        if (!isCurrent()) return;
        this.deactivationImpact.set(impact);
        this.impactLoading.set(false);
      },
      error: () => {
        if (!isCurrent()) return;
        this.impactFailed.set(true);
        this.impactLoading.set(false);
      },
    });
  }

  cancelDelete(): void {
    this.impactRequest?.unsubscribe();
    this.impactRequest = null;
    this.showDeleteConfirm.set(false);
    this.deletingStaff.set(null);
    this.deactivationImpact.set(null);
    this.impactLoading.set(false);
    this.impactFailed.set(false);
  }

  /** « Lundi », « Monday »: the day of a weekly template (1 = Monday, as the server sends it). */
  weekdayLabel(day: number): string {
    return this.translate.instant('SLOT_ADMIN.DAY_' + day);
  }

  executeDelete(): void {
    const member = this.deletingStaff();
    // Review of #1732: never confirm on a preview that has not arrived; the admin decides on what they saw.
    if (!member || this.impactLoading() || this.deleting()) return;
    this.deleting.set(true);
    this.staffService.deactivate(member.id).subscribe({
      next: () => {
        // Review of #1732: the preview's counts may be stale by now (a booking in between), so the toast
        // states only what is certain; reception's « à réaffecter » list holds the visits.
        this.toast.success(this.translate.instant('STAFF.DEACTIVATED'));
        this.cancelDelete();
        this.deleting.set(false);
        this.loadStaff();
      },
      error: (err) => {
        this.toast.error(err?.error?.message ?? this.translate.instant('STAFF.DEACTIVATE_FAILED'));
        this.deleting.set(false);
      },
    });
  }

  // ---------- Helpers ----------
  getInitials(name: string): string {
    if (!name) return '??';
    const parts = name.trim().split(/\s+/);
    if (parts.length >= 2) return (parts[0][0] + parts[1][0]).toUpperCase();
    return name.substring(0, 2).toUpperCase();
  }

  private emptyForm(): StaffUpsertRequest {
    return {
      userId: '',
      hospitalName: '',
      departmentName: '',
      specialization: '',
      licenseNumber: '',
      jobTitle: '',
      employmentType: '',
      startDate: localDateString(), // today as default start date
      roleName: '',
    };
  }
}
