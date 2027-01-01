import { assignmentReactivationHref } from '../shared/assignment-reactivation';
import { DialogFocusDirective } from '../shared/a11y/dialog-focus.directive';
import { HttpErrorResponse } from '@angular/common/http';
import {
  Component,
  ElementRef,
  computed,
  inject,
  OnDestroy,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { focusFirstInvalid, refuseFields } from '../shared/forms/invalid-fields';

import { CdkMenu, CdkMenuItem, CdkMenuTrigger } from '@angular/cdk/menu';
import { FormsModule } from '@angular/forms';
import { Subject, takeUntil } from 'rxjs';
import { debounceTime, distinctUntilChanged } from 'rxjs/operators';
import {
  UserService,
  UserSummary,
  AdminRegisterRequest,
  DirectoryStatus,
} from '../services/user.service';
import { grantableRoles } from '../core/grantable-roles';
import { roleDescriptionKey } from '../roles/role-description';
import { RoleService, RoleResponse } from '../services/role.service';
import {
  HospitalService,
  HospitalResponse,
  isOpenForAssignment,
} from '../services/hospital.service';
import { ToastService } from '../core/toast.service';
import { deliveryWarningKeys, hasActivationSent } from '../shared/delivery-warnings';
import { RoleContextService } from '../core/role-context.service';
import { AuthService } from '../auth/auth.service';
import {
  ImpersonationIdentityChangedError,
  ImpersonationService,
} from '../services/impersonation.service';
import { ActivatedRoute, Router } from '@angular/router';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { isStepUpRefusal, stepUpRefusalKey } from '../services/step-up';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { refusalReason } from '../shared/refusal-reason';
import { DepartmentLookupService, DepartmentOption } from '../services/department-lookup.service';
import { EnumLabelService } from '../core/enum-label.service';
import { bareRole } from '../core/role-token';

const PATIENT_ROLE_CODES = new Set(['ROLE_PATIENT', 'PATIENT']);

/** Local (70202020) or international (+226 70 20 20 20 / 00226...) - the server normalises to E.164. */
const PHONE_PATTERN = /^\+?[\d\s.()-]{8,20}$/;

/** QA D1306 (round 28): the fields the create/edit form may refuse, so a fixed one loses its mark. */
const USER_FORM_IDS = [
  'firstName',
  'lastName',
  'username',
  'email',
  'phoneNumber',
  'user-roles',
  'hospitalId',
];
/** QA r64 (lost phone): the reset's reason field, and its minimum length (MfaResetService). */
const MFA_RESET_REASON_IDS = ['mfa-reset-reason'];
const MFA_RESET_REASON_MIN = 5;

const MEDICAL_ROLE_CODES = new Set([
  'ROLE_DOCTOR',
  'ROLE_NURSE',
  'ROLE_LAB_SCIENTIST',
  'ROLE_PHARMACIST',
]);

/** Roles whose holders have a medical specialty (QA D195): not nurses, pharmacists or lab staff. */
const SPECIALTY_ROLE_CODES = new Set([
  'ROLE_DOCTOR',
  'ROLE_PHYSICIAN',
  'ROLE_SURGEON',
  'ROLE_RADIOLOGIST',
]);

const JOB_TITLES = [
  'DOCTOR',
  'PHYSICIAN',
  'NURSE_PRACTITIONER',
  'NURSE',
  'MIDWIFE',
  'HOSPITAL_ADMIN',
  'ADMINISTRATIVE_STAFF',
  'TECHNICIAN',
  'PHARMACIST',
  'LAB_TECHNICIAN',
  'LAB_DIRECTOR',
  'QUALITY_MANAGER',
  'RECEPTIONIST',
  'SURGEON',
  // QA D541: HOSPITAL_ADMINISTRATOR (legacy) is offered once, as HOSPITAL_ADMIN.
  'LABORATORY_SCIENTIST',
  'RADIOLOGIST',
  'ANESTHESIOLOGIST',
  'PHYSIOTHERAPIST',
  'PSYCHOLOGIST',
  'SOCIAL_WORKER',
  'BILLING_SPECIALIST',
  'IT_SUPPORT',
];

const EMPLOYMENT_TYPES = ['FULL_TIME', 'PART_TIME', 'CONTRACT', 'LOCUM', 'INTERN'];

const SPECIALIZATIONS = [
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
  'GENERAL_NURSE',
  'ICU_NURSE',
  'PEDIATRIC_NURSE',
  'SURGICAL_NURSE',
  'CLINICAL_PHARMACY',
  'HOSPITAL_PHARMACY',
  'LAB_TECHNICIAN',
  'PATHOLOGY',
  'MICROBIOLOGY',
  'OTHER',
];

/**
 * QA r65 D2762: the roles this page lets register a user. `user-list.spec.ts` holds it
 * against the route (every role the route admits and this list leaves out is offered no
 * register form).
 */
export const USER_REGISTRAR_ROLES: readonly string[] = [
  'ROLE_SUPER_ADMIN',
  'ROLE_HOSPITAL_ADMIN',
  // Platform admin rules 2026-11-20, rule 1a: the organisation admin registers
  // staff at any hospital of its own organisation.
  'ROLE_ADMIN',
];

/**
 * The roles that administer an ACCOUNT here (edit, delete, two-step reset).
 * An organisation admin registers staff and works their assignments; it edits
 * and deletes no account (the server's `UserAccountAccess.canAdminister`).
 */
export const USER_ACCOUNT_ADMIN_ROLES: readonly string[] = [
  'ROLE_SUPER_ADMIN',
  'ROLE_HOSPITAL_ADMIN',
];

/** QA D6302 (r94): the server's status for the directory's status chip, or null for « tous » / « supprimé ». */
export function directoryStatusOf(statusFilter: string): DirectoryStatus | null {
  if (statusFilter === 'active') return 'ACTIVE';
  if (statusFilter === 'inactive') return 'INACTIVE';
  return null;
}

@Component({
  selector: 'app-user-list',
  standalone: true,
  imports: [
    SubmitGuardDirective,
    DialogFocusDirective,
    CdkMenu,
    CdkMenuItem,
    CdkMenuTrigger,
    FormsModule,
    TranslatePipe,
    RoleLabelPipe,
    EnumLabelPipe,
  ],
  templateUrl: './user-list.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './user-list.scss',
})
export class UserListComponent implements OnInit, OnDestroy {
  private readonly userService = inject(UserService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly roleService = inject(RoleService);
  private readonly hospitalService = inject(HospitalService);
  private readonly departmentLookup = inject(DepartmentLookupService);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  private readonly auth = inject(AuthService);
  private readonly impersonation = inject(ImpersonationService);
  private readonly router = inject(Router);
  private readonly activatedRoute = inject(ActivatedRoute);

  /**
   * QA D3058 (r68): the onboarding checklist opens /users?hospitalId=: the
   * list is that hospital's accounts and « Inscrire » starts there. A search or
   * a role filter (which the server reads across the caller's directory) or the
   * chip's button lifts it.
   */
  readonly hospitalScope = signal<string | null>(null);
  readonly hospitalScopeName = computed(() => {
    const id = this.hospitalScope();
    return id ? (this.availableHospitals().find((h) => h.id === id)?.name ?? null) : null;
  });

  clearHospitalScope(): void {
    this.hospitalScope.set(null);
    void this.router.navigate([], {
      relativeTo: this.activatedRoute,
      queryParams: { hospitalId: null },
      queryParamsHandling: 'merge',
      replaceUrl: true,
    });
    this.currentPage.set(0);
    this.loadUsers(0);
  }
  private readonly translate = inject(TranslateService);
  private readonly roleLabels = inject(EnumLabelService);

  private readonly searchSubject = new Subject<string>();
  private readonly destroy$ = new Subject<void>();

  users = signal<UserSummary[]>([]);
  filtered = signal<UserSummary[]>([]);
  loading = signal(true);
  searchTerm = '';

  /* Filter state */
  roleFilter = '';
  statusFilter = '';

  /**
   * QA D919: the deleted view and the restore are the super-admin's (the
   * server answers anyone else an empty worklist, and 404 on a deleted
   * account), so nobody else is offered the "Deleted" filter or told an
   * account can be restored from it.
   */
  canSeeDeleted(): boolean {
    return this.roleContext.isSuperAdmin();
  }

  /**
   * QA r65 D2762: who may register a user here: the roles `POST
   * /users/admin-register` admits on this page (`SecurityConstants
   * .ADMIN_REGISTER_AUTHORITIES`: the super-admin, the hospital admin and,
   * since the platform admin rules of 2026-11-20, the organisation admin; the
   * others on that list register patients from the patient form). Before that
   * decision an administrator (`ROLE_ADMIN`) was offered « Inscrire », a form
   * whose submit always answered 403.
   */
  readonly canRegister = this.roleContext.hasAnyActiveRole([...USER_REGISTRAR_ROLES]);
  /** Who may edit or delete an account, or reset its two-step verification. */
  readonly canAdministerAccounts = this.roleContext.hasAnyActiveRole([...USER_ACCOUNT_ADMIN_ROLES]);
  /**
   * Rule 1a: an organisation admin. It picks the hospital among those of its
   * own organisation (the server's list, never a typed id) and is offered
   * staff roles only.
   */
  readonly organisationRegistrar = this.canRegister && !this.canAdministerAccounts;
  showFilters = signal(false);

  currentPage = signal(0);
  totalPages = signal(0);
  totalElements = signal(0);

  showCreate = signal(false);
  saving = signal(false);
  editing = signal<UserSummary | null>(null);

  // Delete
  showDeleteConfirm = signal(false);
  /** QA r64 (lost phone): the account whose two-step verification is being reset. */
  readonly mfaResetTarget = signal<UserSummary | null>(null);
  readonly mfaResetReason = signal('');
  readonly mfaResetCode = signal('');
  readonly mfaResetError = signal('');
  readonly mfaResetting = signal(false);
  deletingUser = signal<UserSummary | null>(null);
  deleting = signal(false);

  // Restore
  restoring = signal(false);

  // MVP-4: support impersonation modal state
  impersonateTarget = signal<UserSummary | null>(null);
  impersonateReason = '';
  impersonateMfaCode = '';
  /**
   * The target's roles a support session may act through (as at their
   * sign-in); `null` while they load. The session acts through ONE of them.
   */
  impersonateRoles = signal<string[] | null>(null);
  impersonateRole = '';
  impersonating = signal(false);
  impersonateError = signal<string | null>(null);

  /** Per-field validation error messages (from 400/409 backend responses). */
  fieldErrors = signal<Record<string, string>>({});

  // Lookup data for dropdowns
  availableRoles = signal<RoleResponse[]>([]);
  readonly filterRoles = computed(() => {
    const roles = this.availableRoles();
    if (this.roleContext.isSuperAdmin()) return roles;
    return roles.filter(
      (role) =>
        ![role.code, role.name, role.authority].some((value) => {
          const token = bareRole(value?.toUpperCase());
          return token === 'SUPER_ADMIN' || token === 'PATIENT';
        }),
    );
  });

  /**
   * The roles the create modal offers (QA D189). Only a super-admin grants an
   * admin role (the server refuses anyone else with a 403), and a patient is
   * registered from the patient form, not here, so a hospital admin is
   * offered staff roles only.
   */
  // QA D189/D626: the shared grant rule (no patient role, no admin role below super-admin).
  /**
   * The explanation printed under a role whose name alone does not say what it grants (« Personnel »): the
   * seeded description in the reader's language, or null for the self-explaining clinical roles.
   */
  protected roleHintKey(role: {
    code?: string | null;
    description?: string | null;
  }): string | null {
    return role.code === 'ROLE_STAFF' ? roleDescriptionKey(role) : null;
  }

  // QA r70 D3200: in the order a person reads them (by label), and never « Super administrateur » for a
  // hospital: a hospital registration grants a hospital role (the super-admin is registered without one).
  readonly grantableRoles = computed(() => {
    const atHospital = !!this.createHospitalId();
    return grantableRoles(this.availableRoles(), this.roleContext.isSuperAdmin())
      .filter((r) => !(atHospital && bareRole(r.code ?? r.name) === 'SUPER_ADMIN'))
      .map((r) => ({
        role: r,
        label: this.roleLabels.transform(bareRole(r.name || r.code), 'role'),
      }))
      .sort((a, b) => a.label.localeCompare(b.label, undefined, { sensitivity: 'base' }))
      .map((entry) => entry.role);
  });
  /** QA r70 D3200: the form's hospital, as a signal the role list follows. */
  private readonly createHospitalId = signal<string | null>(null);
  availableHospitals = signal<{ id: string; name: string }[]>([]);

  // Form fields
  createForm: AdminRegisterRequest = this.freshForm();
  selectedRoles: string[] = [];

  // Enum options for dropdowns
  readonly jobTitles = JOB_TITLES;
  readonly employmentTypes = EMPLOYMENT_TYPES;
  readonly specializations = SPECIALIZATIONS;

  /** One-time credentials the server generated and could not deliver; shown once. */
  issuedCredentials = signal<{ username: string; password: string } | null>(null);

  /**
   * True when a selected role is a regulated profession: the licence field is
   * shown. It is ALWAYS optional - clinicians are credentialed on diplomas.
   */
  get licenseApplicable(): boolean {
    return this.selectedRoles.some((r) => MEDICAL_ROLE_CODES.has(r));
  }

  /** True when a selected role is a physician's: only then is a medical specialization asked. */
  get specializationApplicable(): boolean {
    return this.selectedRoles.some((r) => SPECIALTY_ROLE_CODES.has(r));
  }

  /** E-mail is optional only for a patient-only registration (phone-first). */
  get emailRequired(): boolean {
    return (
      this.selectedRoles.length === 0 || this.selectedRoles.some((r) => !PATIENT_ROLE_CODES.has(r))
    );
  }

  ngOnInit(): void {
    const scoped = this.activatedRoute.snapshot.queryParamMap.get('hospitalId');
    if (scoped && /^[0-9a-f-]{36}$/i.test(scoped)) this.hospitalScope.set(scoped);
    this.searchSubject
      .pipe(debounceTime(300), distinctUntilChanged(), takeUntil(this.destroy$))
      .subscribe(() => {
        this.currentPage.set(0);
        this.loadUsers(0);
      });
    this.loadUsers();
    // QA r65 D2762: the role and hospital pickers belong to the register and
    // edit forms; a role that has neither does not ask for them.
    if (this.canRegister) {
      this.loadRoles();
      this.loadHospitals();
    }
  }

  isDirectoryActive(user: UserSummary): boolean {
    return user.active && user.accessActive !== false;
  }

  readonly canRecoverAssignments = this.roleContext.hasAnyActiveRole([
    'ROLE_SUPER_ADMIN',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_ADMIN',
  ]);

  reactivationOptions(user: UserSummary) {
    return this.canRecoverAssignments &&
      !this.isSelf(user) &&
      !user.deleted &&
      user.active &&
      user.accessActive === false
      ? (user.reactivationOptions ?? [])
      : [];
  }

  assignmentHref(id: string): string | null {
    return assignmentReactivationHref(id);
  }

  reactivationHref(user: UserSummary): string | null {
    if (!this.canRecoverAssignments || this.isSelf(user) || user.deleted) return null;
    return user.active && user.accessActive === false
      ? assignmentReactivationHref(user.reactivationAssignmentId)
      : null;
  }

  loadUsers(page = 0): void {
    this.loading.set(true);

    // Use server-side search when a role filter or search term is active;
    // fall back to the plain list endpoint when no filters are applied.
    const term = this.searchTerm.trim();
    const hasServerFilter = !!this.roleFilter || !!term;
    if (hasServerFilter && this.hospitalScope()) this.hospitalScope.set(null);

    // Deleted rows are requested on this screen because it is the admin
    // surface the Restore button lives on - without them the Deleted filter
    // was a dead control while a ghost account could hold a unique email.
    // The Deleted view itself pages SERVER-side (onlyDeleted): filtering a
    // mixed 20-row page client-side could show "no matches" while the ghost
    // sat on a later page - the invisible-ghost bug wearing a new hat.
    const deletedView = this.statusFilter === 'deleted' && this.canSeeDeleted();
    const status = directoryStatusOf(this.statusFilter);
    const request$ = hasServerFilter
      ? this.userService.search(page, 20, {
          ...(this.roleFilter ? { role: this.roleFilter } : {}),
          ...(term ? { name: term } : {}),
          includeDeleted: this.canSeeDeleted(),
          ...(deletedView ? { onlyDeleted: true } : {}),
          ...(status ? { status } : {}),
        })
      : this.userService.list(
          page,
          20,
          this.canSeeDeleted(),
          deletedView,
          deletedView ? null : this.hospitalScope(),
          status,
        );

    request$.subscribe({
      next: (res) => {
        this.users.set(res.content);
        this.currentPage.set(res.number);
        this.totalPages.set(res.totalPages);
        this.totalElements.set(res.totalElements);
        // QA D6302 (r94): every status is the server's now (status=, onlyDeleted=).
        this.applyFilter();
        this.loading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('USERS.TOAST.LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  loadRoles(): void {
    this.roleService.list().subscribe({
      next: (roles) => this.availableRoles.set(roles),
      error: () => {
        /* silent — roles dropdown just stays empty */
      },
    });
  }

  loadHospitals(): void {
    // Rule 1a: an organisation admin picks among the hospitals of its own organisation.
    if (this.organisationRegistrar) {
      this.hospitalService.organisationHospitals().subscribe({
        next: (hospitals) => {
          const open = hospitals
            .filter(isOpenForAssignment)
            .map((h) => ({ id: h.id, name: h.name }));
          this.availableHospitals.set(open);
          if (open.length === 1) this.createForm.hospitalId = open[0].id;
        },
        // Said, not swallowed: with no hospital to choose the form cannot be saved.
        error: () => this.toast.error(this.translate.instant('ASSIGN_ADMIN.HOSPITALS_LOAD_ERROR')),
      });
      return;
    }
    // ── TENANT ISOLATION: only SUPER_ADMIN loads full hospital list ──
    if (this.roleContext.isSuperAdmin()) {
      this.hospitalService.list().subscribe({
        // QA D818: a new user's role is never granted at an archived hospital.
        next: (hospitals: HospitalResponse[]) =>
          this.availableHospitals.set(
            hospitals.filter(isOpenForAssignment).map((h) => ({ id: h.id, name: h.name })),
          ),
        error: () => {
          /* silent */
        },
      });
    } else {
      this.hospitalService.getMyHospitalAsResponse().subscribe({
        next: (h) => {
          this.availableHospitals.set([{ id: h.id, name: h.name }]);
          this.createForm.hospitalId = h.id;
        },
      });
    }
  }

  /** True when the hospital field should be a non-editable locked indicator. */
  get hospitalLocked(): boolean {
    return !this.roleContext.isSuperAdmin() && !this.organisationRegistrar;
  }

  /** Display name of the single locked hospital. */
  get lockedHospitalName(): string {
    const list = this.availableHospitals();
    return list.length > 0 ? list[0].name : '—';
  }

  applyFilter(): void {
    // QA D6302 (r94): role, term AND status are filtered by the server (status=ACTIVE|INACTIVE, onlyDeleted),
    // so the page, « N au total » and the pager describe the same set. The Actif / Inactif chips used to
    // filter the 20 loaded rows here: « 1 utilisateur · 210 au total », « Page 1 sur 11 ».
    this.filtered.set(this.users());
  }

  /** Called when the role filter dropdown changes — reloads from backend page 0. */
  onRoleFilterChange(): void {
    this.currentPage.set(0);
    this.loadUsers(0);
  }

  /** Called when the status filter changes: a server-side query, restarted at page 0 (QA D6302). */
  onStatusFilterChange(): void {
    this.currentPage.set(0);
    this.loadUsers(0);
  }

  /** Called when the search input changes — debounced 300 ms before reloading from backend. */
  onSearchChange(): void {
    this.searchSubject.next(this.searchTerm);
  }

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
  }

  clearFilters(): void {
    this.searchTerm = '';
    this.roleFilter = '';
    this.statusFilter = '';
    this.currentPage.set(0);
    this.loadUsers(0);
  }

  get activeFilterCount(): number {
    return [this.roleFilter, this.statusFilter].filter(Boolean).length;
  }

  getInitials(u: UserSummary): string {
    return `${u.firstName?.charAt(0) ?? ''}${u.lastName?.charAt(0) ?? ''}`.toUpperCase() || '?';
  }

  openCreate(): void {
    this.createForm = this.freshForm();
    // A hospital admin onboards into their own hospital: freshForm() has no
    // hospitalId, so re-apply the locked hospital or the request goes out
    // without one (D201).
    if (!this.roleContext.isSuperAdmin()) {
      const own = this.availableHospitals();
      if (own.length === 1) this.createForm.hospitalId = own[0].id;
    }
    // QA D3058: opened from a hospital's checklist, the form starts at that hospital.
    const scope = this.hospitalScope();
    if (scope && this.availableHospitals().some((h) => h.id === scope)) {
      this.createForm.hospitalId = scope;
    }
    this.loadRegistrationDepartments(this.createForm.hospitalId);
    this.selectedRoles = [];
    this.editing.set(null);
    this.fieldErrors.set({});
    this.showCreate.set(true);
  }

  /** Every role of the account being edited, shown read-only (QA D765). */
  readonly editRoles = signal<string[]>([]);

  openEdit(user: UserSummary): void {
    // A deleted account is restored first; the server refuses the edit (D126).
    if (user.deleted) return;
    this.editing.set(user);
    // Pre-populate with summary data; phoneNumber comes from full detail fetch.
    this.createForm = {
      username: user.username ?? undefined,
      email: user.email ?? undefined,
      password: '',
      firstName: user.firstName,
      lastName: user.lastName,
      phoneNumber: '',
      roleNames: user.roleName ? [user.roleName] : [],
    };
    this.selectedRoles = user.roleName ? [user.roleName] : [];
    // QA D765: the summary carries the primary role only. Show every role the
    // account holds, read-only: roles are granted per hospital from the role
    // assignments page, and PUT /users/{id} never changes them.
    this.editRoles.set(user.roleName ? [user.roleName] : []);
    this.editStaffHospitalName.set(null);
    this.fieldErrors.set({});
    this.showCreate.set(true);

    // Fetch full user detail to populate phoneNumber and other fields
    // not available in the summary projection.
    this.userService.getById(user.id).subscribe({
      next: (detail) => {
        if (detail.phoneNumber) {
          this.createForm.phoneNumber = detail.phoneNumber;
        }
        const codes = roleCodesOf(detail.roles);
        if (codes.length > 0) {
          this.editRoles.set(codes);
          this.selectedRoles = codes;
        }
        // QA D838: the staff profile's hospital, job title and employment
        // type (and specialization, licence) are shown as registered, so an
        // admin editing only the phone does not read them as lost. They are
        // read-only here: PUT /users does not change them.
        this.createForm.hospitalId = detail.staffHospitalId ?? '';
        this.createForm.jobTitle = detail.jobTitle ?? '';
        this.createForm.employmentType = detail.employmentType ?? '';
        this.createForm.specialization = detail.specialization ?? undefined;
        this.createForm.licenseNumber = detail.licenseNumber ?? undefined;
        this.editStaffHospitalName.set(detail.staffHospitalName ?? null);
      },
    });
  }

  /** QA D838: the edited account's staff hospital, shown read-only. */
  readonly editStaffHospitalName = signal<string | null>(null);

  dismissCredentials(): void {
    this.issuedCredentials.set(null);
  }

  closeCreate(): void {
    this.showCreate.set(false);
    this.editing.set(null);
    this.fieldErrors.set({});
  }

  // ── QA r70 D3202: the department, chosen at registration from the hospital's own list ──
  readonly registrationDepartments = signal<DepartmentOption[]>([]);
  readonly registrationDepartmentsFailed = signal(false);

  loadRegistrationDepartments(hospitalId: string | null | undefined): void {
    this.createHospitalId.set(hospitalId || null);
    this.registrationDepartments.set([]);
    this.registrationDepartmentsFailed.set(false);
    // Another hospital's department is never sent (the server refuses it on the field too).
    this.createForm.departmentId = undefined;
    if (!hospitalId) return;
    this.departmentLookup.getActiveDepartments(hospitalId).subscribe({
      next: (list) => {
        if (this.createForm.hospitalId !== hospitalId) return;
        this.registrationDepartments.set(
          [...list].sort((a, b) =>
            a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }),
          ),
        );
      },
      error: () => this.registrationDepartmentsFailed.set(true),
    });
  }

  onRoleToggle(roleCode: string, checked: boolean): void {
    if (checked) {
      if (!this.selectedRoles.includes(roleCode)) {
        this.selectedRoles.push(roleCode);
      }
    } else {
      this.selectedRoles = this.selectedRoles.filter((r) => r !== roleCode);
    }
    // Clear licenseNumber when no medical role selected
    if (!this.licenseApplicable) {
      this.createForm.licenseNumber = undefined;
    }
    if (!this.specializationApplicable) {
      this.createForm.specialization = undefined;
    }
  }

  /**
   * The first rule the create/edit form breaks: its message key and the
   * blank fields to mark. Username and password are never asked on create:
   * the server generates one-time credentials. Edits keep the username field.
   */
  private createRefusal(isEdit: boolean): { key: string; ids: string[] } | null {
    const f = this.createForm;
    const blank = [
      f.firstName ? null : 'firstName',
      f.lastName ? null : 'lastName',
      isEdit && !f.username ? 'username' : null,
      this.emailRequired && !f.email?.trim() ? 'email' : null,
      !isEdit && !f.phoneNumber?.trim() ? 'phoneNumber' : null,
    ].filter((id): id is string => id !== null);
    if (blank.length > 0) return { key: 'USERS.TOAST.REQUIRED_FIELDS', ids: blank };
    // Rule 1a: every grant names one hospital; an organisation admin grants nothing "everywhere".
    if (!isEdit && this.organisationRegistrar && !f.hospitalId) {
      return { key: 'PLATFORM_SETUP.ORG_ADMIN.HOSPITAL_REQUIRED', ids: ['hospitalId'] };
    }
    if (!isEdit && this.selectedRoles.length === 0) {
      return { key: 'USERS.TOAST.ROLE_REQUIRED', ids: ['user-roles'] };
    }
    return null;
  }

  submitCreate(): void {
    const isEdit = !!this.editing();
    const root = this.host.nativeElement;
    const refusal = this.createRefusal(isEdit);
    if (refusal) {
      // QA D1306 (round 28): the blank fields are marked, not only a toast.
      const message = this.translate.instant(refusal.key);
      refuseFields(root, refusal.ids, USER_FORM_IDS, message);
      this.toast.error(message);
      return;
    }
    refuseFields(root, [], USER_FORM_IDS, '');
    const phone = this.createForm.phoneNumber?.trim();
    if (phone && !PHONE_PATTERN.test(phone)) {
      this.fieldErrors.update((prev) => ({
        ...prev,
        phoneNumber: this.translate.instant('USERS.PHONE_INVALID'),
      }));
      // QA D1306 (round 28): focus the phone field the template marks, not only a toast.
      focusFirstInvalid(root, ['phoneNumber']);
      this.toast.error(this.translate.instant('USERS.PHONE_INVALID'));
      return;
    }

    this.createForm.roleNames = [...this.selectedRoles];
    this.fieldErrors.set({});
    this.saving.set(true);
    const existing = this.editing();

    // Strip empty strings for optional UUID / enum fields so Jackson on the backend
    // doesn't attempt to deserialize "" as a UUID or enum value (→ 400 parse error).
    // For edits, also strip blank password and phoneNumber so the backend preserves
    // existing values (merge-preserve semantics).
    const payload: Partial<AdminRegisterRequest> = { ...this.createForm };
    if (!payload.hospitalId) delete payload.hospitalId;
    if (!payload.jobTitle) delete payload.jobTitle;
    if (!payload.employmentType) delete payload.employmentType;
    if (!payload.specialization) delete payload.specialization;
    if (!payload.licenseNumber?.trim()) delete payload.licenseNumber;
    if (!payload.departmentId) delete payload.departmentId;
    if (!payload.password?.trim()) delete payload.password;
    if (!payload.phoneNumber?.trim()) delete payload.phoneNumber;
    if (!payload.email?.trim()) delete payload.email;
    // QA D765: an edit never sends roles; the server refuses a role change here.
    if (existing) delete payload.roleNames;
    // QA D838: nor the staff profile fields it shows read-only.
    if (existing) {
      delete payload.hospitalId;
      delete payload.jobTitle;
      delete payload.employmentType;
      delete payload.specialization;
      delete payload.licenseNumber;
      delete payload.departmentId;
    }
    if (!existing) {
      delete payload.username;
      delete payload.password;
    }

    const op = existing
      ? this.userService.update(existing.id, payload)
      : this.userService.adminRegister(payload as AdminRegisterRequest);

    op.subscribe({
      next: (saved) => {
        this.toast.success(
          this.translate.instant(existing ? 'USERS.TOAST.UPDATED' : 'USERS.TOAST.CREATED'),
        );
        // The account exists either way — but a dead mail/SMS transport used
        // to hide behind this very success toast. Warn the registrar so they
        // know to use "Resend code" once the transport is fixed.
        if (!existing) {
          const undelivered = deliveryWarningKeys(saved.activationDelivery);
          for (const key of undelivered) {
            this.toast.warning(this.translate.instant(key));
          }
          // QA r65 D2764: « Remettez le code en main propre » — say where the code is.
          if (undelivered.length > 0) {
            this.toast.info(this.translate.instant('PLATFORM_SETUP.ACTIVATION.WHERE_IS_CODE'));
          }
          // QA D522: say so when the activation went out by e-mail, so a failed
          // SMS next to it does not read as "activation by SMS only".
          if (hasActivationSent(saved.activationDelivery, 'EMAIL')) {
            this.toast.info(this.translate.instant('DELIVERY.ACTIVATION_EMAIL_QUEUED'));
          }
          // QA r70 D3207: the generated username was shown nowhere; the registrar can now pass it on.
          if (saved.username && !saved.temporaryUsername) {
            this.toast.info(
              this.translate.instant('USERS.TOAST.USERNAME_ISSUED', { username: saved.username }),
            );
          }
          if (saved.temporaryUsername && saved.temporaryPassword) {
            this.issuedCredentials.set({
              username: saved.temporaryUsername,
              password: saved.temporaryPassword,
            });
          }
        }
        this.showCreate.set(false);
        this.saving.set(false);
        this.editing.set(null);
        this.fieldErrors.set({});
        this.loadUsers();
      },
      error: (err) => {
        this.saving.set(false);
        const body = err?.error;
        const status = err?.status;

        // 409 Conflict — duplicate field detected by the backend
        if (status === 409 && body?.field) {
          this.fieldErrors.update((prev) => ({
            ...prev,
            [body.field]: body.message ?? 'Already in use',
          }));
          focusFirstInvalid(root, [body.field]);
          this.toast.error(body.message ?? this.translate.instant('USERS.TOAST.CONFLICT'));
          return;
        }

        // 400 with fieldErrors map (from @Valid / Bean Validation)
        if (status === 400 && body?.fieldErrors) {
          this.fieldErrors.set(body.fieldErrors as Record<string, string>);
          // QA D1306 (round 28): focus the first field the server refused (the template marks it).
          focusFirstInvalid(root, Object.keys(body.fieldErrors));
          this.toast.error(this.translate.instant('USERS.TOAST.VALIDATION_ERRORS'));
          return;
        }

        // Generic fallback
        this.toast.error(body?.message ?? this.translate.instant('USERS.TOAST.OPERATION_FAILED'));
      },
    });
  }

  /** Call from (ngModelChange) on each input to clear its per-field error immediately. */
  clearFieldError(field: string): void {
    const current = this.fieldErrors();
    if (current[field]) {
      const updated = { ...current };
      delete updated[field];
      this.fieldErrors.set(updated);
    }
  }

  confirmDelete(user: UserSummary): void {
    this.deletingUser.set(user);
    this.showDeleteConfirm.set(true);
  }

  cancelDelete(): void {
    this.showDeleteConfirm.set(false);
    this.deletingUser.set(null);
  }

  executeDelete(): void {
    const user = this.deletingUser();
    if (!user) return;
    this.deleting.set(true);
    this.userService.delete(user.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('USERS.TOAST.DELETED'));
        this.showDeleteConfirm.set(false);
        this.deleting.set(false);
        this.deletingUser.set(null);
        this.loadUsers();
      },
      error: (err) => {
        this.toast.error(
          err?.error?.message ?? this.translate.instant('USERS.TOAST.DELETE_FAILED'),
        );
        this.deleting.set(false);
      },
    });
  }

  /** QA r64 (lost phone): ask why, then reset the colleague's two-step verification. */
  openMfaReset(user: UserSummary): void {
    this.mfaResetReason.set('');
    this.mfaResetCode.set('');
    this.mfaResetError.set('');
    this.mfaResetTarget.set(user);
  }

  closeMfaReset(): void {
    this.mfaResetTarget.set(null);
  }

  executeMfaReset(): void {
    const user = this.mfaResetTarget();
    if (!user || this.mfaResetting()) return;
    const reason = this.mfaResetReason().trim();
    if (reason.length < MFA_RESET_REASON_MIN) {
      const message = this.translate.instant('USERS.MFA_RESET.REASON_REQUIRED');
      refuseFields(this.host.nativeElement, MFA_RESET_REASON_IDS, MFA_RESET_REASON_IDS, message);
      this.mfaResetError.set(message);
      return;
    }
    refuseFields(this.host.nativeElement, [], MFA_RESET_REASON_IDS, '');
    this.mfaResetting.set(true);
    this.mfaResetError.set('');
    this.userService.resetMfa(user.id, reason, this.mfaResetCode().trim() || null).subscribe({
      next: (res) => {
        this.mfaResetting.set(false);
        this.mfaResetTarget.set(null);
        this.toast.success(res?.message ?? this.translate.instant('USERS.MFA_RESET.DONE'));
      },
      error: (err: HttpErrorResponse) => {
        this.mfaResetting.set(false);
        this.mfaResetError.set(
          refusalReason(err) ??
            this.translate.instant(
              isStepUpRefusal(err) ? stepUpRefusalKey(err) : 'USERS.MFA_RESET.FAILED',
            ),
        );
      },
    });
  }

  restoreUser(user: UserSummary): void {
    this.restoring.set(true);
    this.userService.restore(user.id).subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant('USERS.TOAST.RESTORED', {
            name: `${user.firstName} ${user.lastName}`,
          }),
        );
        this.restoring.set(false);
        this.loadUsers(this.currentPage());
      },
      error: (err) => {
        this.toast.error(
          err?.error?.message ?? this.translate.instant('USERS.TOAST.RESTORE_FAILED'),
        );
        this.restoring.set(false);
      },
    });
  }

  // ── MVP-4: support impersonation ────────────────────────────────────
  /** True when the current user is a super admin and the row is impersonable. */
  /** QA D902: the signed-in account is never offered its own delete (the server refuses it). */
  isSelf(user: UserSummary): boolean {
    const me = this.auth.getUserProfile()?.id ?? this.auth.getUserId();
    return !!me && user.id === me;
  }

  /**
   * QA D914: an account a hospital admin may not administer (it is also
   * managed at another hospital, or holds an admin role) offers no edit or
   * delete; saving it answered "user not found".
   */
  isManageable(user: UserSummary): boolean {
    // QA r65 D2762: and never for a role with no account write here at all
    // (an organisation admin registers staff; it edits and deletes no account).
    return this.canAdministerAccounts && user.manageable !== false;
  }

  canImpersonate(user: UserSummary): boolean {
    if (!this.roleContext.isSuperAdmin()) return false;
    if (user.deleted || !this.isDirectoryActive(user)) return false;
    if (user.impersonationEligible !== true) return false;
    if (this.impersonation.active()?.impersonating) return false;
    return true;
  }

  openImpersonate(user: UserSummary): void {
    this.impersonateTarget.set(user);
    this.impersonateReason = '';
    this.impersonateMfaCode = '';
    this.impersonateError.set(null);
    this.impersonateRoles.set(null);
    this.impersonateRole = '';
    // As at sign-in: a target with several roles is acted as through ONE of
    // them, which the super admin chooses; a single role needs no choice.
    this.impersonation.selectableRoles(user.id).subscribe({
      next: (roles) => {
        if (this.impersonateTarget()?.id !== user.id) return;
        this.impersonateRoles.set(roles);
        this.impersonateRole = roles.length === 1 ? roles[0] : '';
      },
      error: () => {
        if (this.impersonateTarget()?.id !== user.id) return;
        this.impersonateRoles.set([]);
        this.impersonateError.set(this.translate.instant('IMPERSONATION.ROLES_FAILED'));
      },
    });
  }

  closeImpersonate(): void {
    this.impersonateTarget.set(null);
    this.impersonateReason = '';
    this.impersonateMfaCode = '';
    this.impersonateError.set(null);
    this.impersonateRoles.set(null);
    this.impersonateRole = '';
  }

  submitImpersonate(): void {
    const target = this.impersonateTarget();
    const reason = this.impersonateReason.trim();
    if (!target || reason.length < 5) {
      // QA D1281 class: the short reason is marked where it is typed.
      const message = this.translate.instant('USERS.TOAST.IMPERSONATE_REASON_TOO_SHORT');
      refuseFields(
        this.host.nativeElement,
        ['impersonate-reason'],
        ['impersonate-reason'],
        message,
      );
      return;
    }
    const roles = this.impersonateRoles();
    if (roles === null) {
      // The target's roles are not known yet: the session cannot be told which one to act as.
      this.impersonateError.set(this.translate.instant('IMPERSONATION.ROLES_LOADING'));
      return;
    }
    if (roles.length > 1 && !roles.includes(this.impersonateRole)) {
      refuseFields(
        this.host.nativeElement,
        ['impersonate-role'],
        ['impersonate-role'],
        this.translate.instant('IMPERSONATION.ROLE_REQUIRED'),
      );
      return;
    }
    this.impersonating.set(true);
    this.impersonateError.set(null);
    this.impersonation
      .start(
        { targetUserId: target.id, reason, role: this.impersonateRole || undefined },
        this.impersonateMfaCode.trim() || undefined,
      )
      .subscribe({
        next: () => {
          this.impersonating.set(false);
          this.closeImpersonate();
          this.toast.success(
            this.translate.instant('USERS.TOAST.IMPERSONATE_STARTED', { name: target.username }),
          );
          this.router.navigateByUrl('/dashboard');
        },
        error: (err) => {
          this.impersonating.set(false);
          this.impersonateError.set(
            err instanceof ImpersonationIdentityChangedError
              ? this.translate.instant('IMPERSONATION.IDENTITY_CHANGED')
              : err instanceof HttpErrorResponse && isStepUpRefusal(err)
                ? this.translate.instant(stepUpRefusalKey(err))
                : (err?.error?.message ?? this.translate.instant('USERS.TOAST.IMPERSONATE_FAILED')),
          );
        },
        // Review of #1742: a sign-out ends the start quietly; the dialog stops waiting, with no error shown.
        complete: () => this.impersonating.set(false),
      });
  }

  goToPage(page: number): void {
    if (page >= 0 && page < this.totalPages()) {
      this.loadUsers(page);
    }
  }

  private freshForm(): AdminRegisterRequest {
    return {
      username: '',
      email: '',
      password: '',
      firstName: '',
      lastName: '',
      phoneNumber: '',
      roleNames: [],
    };
  }
}

/**
 * The role codes of a user detail. The API sends role summaries
 * ({ code, name }); older callers typed them as plain strings.
 */
export function roleCodesOf(roles: unknown): string[] {
  if (!Array.isArray(roles)) return [];
  const codes: string[] = [];
  for (const r of roles) {
    const code =
      typeof r === 'string'
        ? r
        : ((r as { code?: string; name?: string })?.code ?? (r as { name?: string })?.name);
    if (code && !codes.includes(code)) codes.push(code);
  }
  return codes;
}
