import { NoteAddendaComponent } from '../shared/note-addenda/note-addenda.component';
import { PersonNamePipe } from '../shared/pipes/person-name.pipe';
import { textMatches, rankPeopleByName } from '../shared/person-search';
import { VisitSummaryDialogComponent } from './visit-summary-dialog/visit-summary-dialog.component';
import {
  Component,
  ElementRef,
  Injector,
  afterNextRender,
  viewChild,
  computed,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { Subject, of } from 'rxjs';
import { catchError, debounceTime, distinctUntilChanged, switchMap } from 'rxjs/operators';
import { refusalReason } from '../shared/refusal-reason';
import {
  EncounterService,
  EncounterRequest,
  EncounterResponse,
  isClosedEncounterStatus,
  isInpatientStay,
  EncounterType,
  EncounterStatus,
  EncounterNoteResponse,
  EncounterNoteAddendumResponse,
  AfterVisitSummary,
  EncounterNoteRequest,
} from '../services/encounter.service';
import { NoteHistoryView, noteEntrySections, toNoteHistoryView } from './note-history-view';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { StaffService, StaffResponse, isClinicalProvider } from '../services/staff.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import { DepartmentLookupService, DepartmentOption } from '../services/department-lookup.service';
import { ToastService } from '../core/toast.service';
import { DocumentContextService } from '../core/document-context.service';
import { AuthService } from '../auth/auth.service';
import { VitalSignService } from '../services/vital-sign.service';
import { NursingNotesPanelComponent } from './nursing-notes-panel/nursing-notes-panel.component';
import { EncounterTriageSummaryComponent } from './encounter-triage-summary/encounter-triage-summary.component';
import { NursingNoteService } from '../services/nursing-note.service';
import { MedicalCertificateDialogComponent } from './medical-certificate-dialog/medical-certificate-dialog.component';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { EncounterNoteFormComponent } from './encounter-note-form/encounter-note-form.component';
import { EligibilityCheckDialogComponent } from './eligibility-check-dialog/eligibility-check-dialog.component';
import {
  ELIGIBILITY_UNAVAILABLE,
  EligibilityAvailability,
  EligibilityService,
} from '../services/eligibility.service';
import { HospitalScopeChipComponent } from '../shared/hospital-scope-chip/hospital-scope-chip.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { CheckoutDialogComponent } from '../checkout/checkout-dialog/checkout-dialog.component';
import { actionRoles, SERVICE_RULE_ROLES } from '../core/action-permissions';
import { CloseUnseenDialogComponent } from '../reception/close-unseen-dialog/close-unseen-dialog.component';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import {
  localDateString,
  nowLocalDatetime,
  serverInstant,
  serverLocalDate,
  toServerDateTime,
} from '../shared/date-utils';
import { PatientSublinePipe } from '../shared/patient-picker/patient-subline';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import {
  isNeverSeenVisit,
  isStartableVisit,
  mayEndExamination,
  mayStartVisit,
  StartActor,
} from '../core/encounter-start';
import { UntriagedStartService } from '../core/untriaged-start.service';

import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { focusWhenRendered } from '../shared/a11y/focus-when-rendered';
import { ListEscapeDirective } from '../shared/a11y/list-escape.directive';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { SensitivitySelectComponent } from '../shared/sensitivity/sensitivity-select';
import { SensitivityCategory, SensitivityTag } from '../shared/sensitivity/sensitivity-category';
import { PatientSafetyHeaderComponent } from '../shared/patient-safety-header/patient-safety-header.component';
import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { isRecordAbsent } from '../shared/load-failure';
@Component({
  selector: 'app-encounters',
  standalone: true,
  imports: [
    DateFieldDirective,
    PatientSafetyHeaderComponent,
    SensitivitySelectComponent,
    NoteAddendaComponent,
    DateTimePipe,
    ListEscapeDirective,
    SubmitGuardDirective,
    PersonNamePipe,
    ModalDialogDirective,
    PatientSublinePipe,
    ServerTimePipe,
    VisitSummaryDialogComponent,
    CommonModule,
    FormsModule,
    TranslatePipe,
    EncounterNoteFormComponent,
    EligibilityCheckDialogComponent,
    CloseUnseenDialogComponent,
    HospitalScopeChipComponent,
    EnumLabelPipe,
    CheckoutDialogComponent,
    NursingNotesPanelComponent,
    EncounterTriageSummaryComponent,
    MedicalCertificateDialogComponent,
  ],
  templateUrl: './encounters.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './encounters.scss',
})
export class EncountersComponent implements OnInit {
  private readonly encounterService = inject(EncounterService);
  private readonly eligibilityService = inject(EligibilityService);
  /** Review of #1729: another visit lets the previous visit's certificate download go. */
  private readonly documentContext = inject(DocumentContextService);
  /** The visit whose documents this page last asked for: a close and reopen of it is no change. */
  private documentSubjectId: string | null = null;
  private readonly hospitalService = inject(HospitalService);
  private readonly staffService = inject(StaffService);
  private readonly departmentLookup = inject(DepartmentLookupService);
  private readonly patientService = inject(PatientService);
  private readonly toast = inject(ToastService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly untriagedStart = inject(UntriagedStartService);
  private readonly route = inject(ActivatedRoute);
  private readonly scopeUrl = inject(HospitalScopeUrlService);
  private readonly translate = inject(TranslateService);

  /**
   * Signal exposure for the cross-tenant chip + Hospital column toggle
   * (docs/super-admin-cross-tenant-design.md). Pre-existing template
   * `isSuperAdmin` callers (none in encounters today) would keep working
   * via the property-call syntax `isSuperAdmin()`.
   */
  protected readonly isSuperAdmin = this.roleContext.isSuperAdmin;
  protected readonly globalView = this.roleContext.globalView;

  /**
   * QA D427: the actions the API admits, so a reader (a pharmacist or another
   * consulting clinician) is not offered a button that ends in a 403. POST
   * /encounters admits the clinical roles and reception; PUT the clinical
   * roles; DELETE is the super-admin's.
   */
  protected readonly canCreateEncounter = computed(() =>
    this.roleContext.hasAnyActiveRole(actionRoles('encounterCreate')),
  );
  protected readonly canEditEncounter = computed(
    () =>
      // r96: correcting a visit is a clinician's act, by a role held at the hospital.
      this.capabilities.canWrite('clinicalWrite') &&
      this.roleContext.hasAnyActiveRole(actionRoles('encounterUpdate')),
  );
  protected readonly canDeleteEncounter = computed(() =>
    this.roleContext.hasAnyActiveRole(actionRoles('encounterDelete')),
  );
  /**
   * QA D954: a visit nobody has seen (EncounterClosureRules.NEVER_SEEN) is
   * closed as "left without being seen" from its detail too, by the roles the
   * endpoint admits (the reception's close-unseen dialog, reused).
   */
  protected readonly canCloseUnseen = computed(() =>
    this.roleContext.hasAnyActiveRole(actionRoles('encounterCloseUnseen')),
  );
  readonly closeUnseenEncounter = signal<EncounterResponse | null>(null);

  isNeverSeen(status: string | null | undefined): boolean {
    // QA D1108: the one never-seen rule (core/encounter-start), the server's own.
    return isNeverSeenVisit(status);
  }

  /**
   * QA D1024: the LWBS dialog opened from the visit's detail rendered under the
   * drawer (whose focus trap also kept the keyboard out of it), so it could
   * not be submitted. The drawer is closed first; the dialog is then the only
   * modal on the page.
   */
  openCloseUnseenFromDetail(enc: EncounterResponse): void {
    this.closeDetail();
    this.closeUnseenEncounter.set(enc);
  }

  onUnseenVisitClosed(): void {
    this.closeUnseenEncounter.set(null);
    this.closeDetail();
    this.reloadEncountersAfterChange();
  }
  /** Non-null when the user is locked to a single hospital (all non-admin staff) */
  lockedHospitalId: string | null = null;
  /** Human-readable name of the locked hospital */
  lockedHospitalName = '';

  encounters = signal<EncounterResponse[]>([]);
  filtered = signal<EncounterResponse[]>([]);
  loading = signal(true);
  searchTerm = '';
  activeTab = signal<'all' | 'open' | 'completed'>('all');
  readonly selectedStatus = signal<EncounterStatus | ''>('');
  readonly typeFilter = signal<EncounterType | ''>('');
  readonly departmentFilter = signal('');
  readonly sortOrder = signal<'newest' | 'oldest' | 'patient'>('newest');
  readonly pageIndex = signal(0);
  readonly pageSize = signal(10);
  readonly loadError = signal(false);
  private listRequest = 0;
  readonly statusOptions: EncounterStatus[] = [
    'SCHEDULED',
    'ARRIVED',
    'TRIAGE',
    'WAITING_FOR_PHYSICIAN',
    'IN_PROGRESS',
    'AWAITING_RESULTS',
    'READY_FOR_DISCHARGE',
    'COMPLETED',
    'CANCELLED',
    'LEFT_WITHOUT_BEING_SEEN',
  ];
  readonly overviewMetrics: {
    status: EncounterStatus;
    label: string;
    icon: string;
    tone: string;
  }[] = [
    { status: 'SCHEDULED', label: 'ENCOUNTERS.SCHEDULED', icon: 'calendar_today', tone: 'open' },
    { status: 'ARRIVED', label: 'ENCOUNTERS.ARRIVED', icon: 'how_to_reg', tone: 'progress' },
    { status: 'TRIAGE', label: 'ENCOUNTERS.TRIAGE', icon: 'monitor_heart', tone: 'progress' },
    {
      status: 'WAITING_FOR_PHYSICIAN',
      label: 'ENCOUNTERS.WAITING_FOR_MD',
      icon: 'person_search',
      tone: 'warning',
    },
    { status: 'IN_PROGRESS', label: 'ENCOUNTERS.IN_PROGRESS', icon: 'stethoscope', tone: 'open' },
    { status: 'COMPLETED', label: 'ENCOUNTERS.COMPLETED', icon: 'task_alt', tone: 'completed' },
    {
      status: 'AWAITING_RESULTS',
      label: 'ENCOUNTERS.AWAITING_RESULTS',
      icon: 'science',
      tone: 'warning',
    },
    {
      status: 'READY_FOR_DISCHARGE',
      label: 'ENCOUNTERS.READY_FOR_DISCHARGE',
      icon: 'exit_to_app',
      tone: 'progress',
    },
    { status: 'CANCELLED', label: 'ENCOUNTERS.CANCELLED', icon: 'cancel', tone: 'cancelled' },
    {
      status: 'LEFT_WITHOUT_BEING_SEEN',
      label: 'ENCOUNTERS.LEFT_WITHOUT_BEING_SEEN',
      icon: 'logout',
      tone: 'cancelled',
    },
  ];
  readonly departmentOptions = computed(() =>
    [
      ...new Set(
        this.encounters()
          .map((e) => e.departmentName)
          .filter((name): name is string => !!name),
      ),
    ].sort(),
  );
  readonly summaryMetrics = computed(() =>
    this.overviewMetrics.map((metric) => ({ ...metric, count: this.countByStatus(metric.status) })),
  );
  readonly totalPages = computed(() =>
    Math.max(1, Math.ceil(this.filtered().length / this.pageSize())),
  );
  readonly currentPage = computed(() => Math.min(this.pageIndex(), this.totalPages() - 1));
  readonly pagedEncounters = computed(() =>
    this.filtered().slice(
      this.currentPage() * this.pageSize(),
      (this.currentPage() + 1) * this.pageSize(),
    ),
  );
  readonly resultStart = computed(() =>
    this.filtered().length ? this.currentPage() * this.pageSize() + 1 : 0,
  );
  readonly resultEnd = computed(() =>
    Math.min((this.currentPage() + 1) * this.pageSize(), this.filtered().length),
  );

  setStatusFilter(status: EncounterStatus | ''): void {
    this.activeTab.set('all');
    this.selectedStatus.set(status);
    this.applyFilter();
  }

  toggleMetric(status: EncounterStatus): void {
    this.setStatusFilter(this.selectedStatus() === status ? '' : status);
  }

  resetFilters(): void {
    this.searchTerm = '';
    this.activeTab.set('all');
    this.selectedStatus.set('');
    this.typeFilter.set('');
    this.departmentFilter.set('');
    this.sortOrder.set('newest');
    this.applyFilter();
  }

  setPage(index: number): void {
    this.pageIndex.set(Math.max(0, Math.min(index, this.totalPages() - 1)));
  }

  selectedEncounter = signal<EncounterResponse | null>(null);

  /**
   * QA D2730: the open visit's sensitive category. A tagged visit's results,
   * medicines and diagnoses are withheld from a family proxy and stay behind
   * break-the-glass between hospitals. Null until the read answers.
   */
  readonly canTagSensitivity = computed(
    () =>
      (this.capabilities.canWrite('clinicalWrite') ||
        this.capabilities.canWrite('patientRecordWrite')) &&
      this.roleContext.hasAnyActiveRole(actionRoles('encounterSensitivityTag')),
  );
  encounterSensitivity = signal<SensitivityTag | null>(null);
  sensitivitySaving = signal(false);
  showNoteForm = signal(false);
  savingNote = signal(false);
  showEligibilityDialog = signal(false);
  /** Whether the server can answer an eligibility check; the action is hidden until it says so. */
  readonly eligibilityAvailability = signal<EligibilityAvailability>(ELIGIBILITY_UNAVAILABLE);

  /* Note history + addendums */
  noteHistory = signal<NoteHistoryView[]>([]);
  noteHistoryLoading = signal(false);

  /* Note sign/co-sign ceremony (P3 #20). State comes from the encounter's
     note payload and is replaced by each ceremony response. */
  noteState = signal<EncounterNoteResponse | null>(null);
  /**
   * QA D831: an inpatient stay keeps one note entry per progress note and
   * author. A second doctor's entry no longer replaces the first doctor's
   * unsigned draft; the earlier entries are listed here, each signable by
   * its own author.
   */
  noteEntries = signal<EncounterNoteResponse[]>([]);
  readonly earlierNoteEntries = computed(() => {
    const currentId = this.noteState()?.id;
    return this.noteEntries().filter((entry) => entry.id !== currentId);
  });
  /**
   * #965 review: each entry's text is shown above its sign/co-sign button, so
   * a clinician never signs or attests an entry they were not shown.
   */
  readonly earlierNoteEntryViews = computed(() =>
    this.earlierNoteEntries().map((entry) => ({ entry, sections: noteEntrySections(entry) })),
  );
  readonly currentNoteSections = computed(() => noteEntrySections(this.noteState()));
  signingEntryId = signal<string | null>(null);
  cosigningEntryId = signal<string | null>(null);
  signingNote = signal(false);
  cosigningNote = signal(false);
  addendumContent = '';
  showAddendumForm = signal(false);
  addendumSaving = signal(false);
  /**
   * QA D2551 (r65): the author's accuracy attestation, unticked by default. An attested addendum is
   * signed and reaches the patient's copy; an unticked one stays internal ("non attesté").
   */
  readonly addendumAttest = signal(false);
  /** QA D1131: Escape was pressed over typed addendum text; the form asks before discarding it. */
  readonly addendumDiscardAsk = signal(false);
  private readonly hostEl = inject(ElementRef);
  /**
   * QA D831 (#965 review): the entry the open addendum form corrects. On a
   * stay an earlier entry is signed and locked, so an addendum is its only
   * correction route; it must be filed under that entry, never the latest.
   */
  addendumTargetId = signal<string | null>(null);
  /** The addendum form is open under one of the stay's earlier entries, not the current one. */
  readonly addendumOnEarlierEntry = computed(() => {
    const target = this.addendumTargetId();
    return (
      this.showAddendumForm() &&
      target !== null &&
      this.earlierNoteEntries().some((entry) => entry.id === target)
    );
  });

  /* Status transitions + AVS */
  transitioning = signal(false);
  avs = signal<AfterVisitSummary | null>(null);
  avsLoading = signal(false);
  private readonly avsTrigger = viewChild<ElementRef<HTMLButtonElement>>('avsTrigger');
  private readonly viewInjector = inject(Injector);

  // Dropdowns
  hospitals = signal<HospitalResponse[]>([]);
  staffMembers = signal<{ id: string; name: string }[]>([]);
  private allStaff: StaffResponse[] = [];
  /**
   * QA D918: the clinicians offered are those of the form's hospital. The list
   * was loaded once for the home hospital, so a super-admin scoped to B was
   * offered A's clinicians and the server refused the visit. A newer hospital
   * cancels the load of an older one.
   */
  private readonly staffHospital$ = new Subject<string>();
  /** The hospital the staff list was last requested for. */
  private staffHospitalId: string | null = null;

  departments = signal<DepartmentOption[]>([]);
  departmentsLoading = signal(false);
  /**
   * Distinguished from an empty list on purpose: "this hospital has no
   * departments" and "we could not ask" look identical in a bare dropdown and
   * mean opposite things.
   */
  departmentsFailed = signal(false);

  // Patient picker
  patientQuery = signal('');
  patientSuggestions = signal<PatientResponse[]>([]);
  patientDropdownOpen = signal(false);
  patientSearchLoading = signal(false);
  selectedPatient = signal<PatientResponse | null>(null);
  private readonly patientSearch$ = new Subject<string>();

  // CRUD
  showModal = signal(false);
  editing = signal(false);
  saving = signal(false);
  editingId = '';
  /**
   * The edited encounter's stored date and time, sent back unchanged when the
   * day is not changed, so saving a note edit does not move the visit to
   * midnight.
   */
  private editingOriginalDate = '';
  form: EncounterRequest = this.emptyForm();
  encounterTypes: EncounterType[] = [
    'OUTPATIENT',
    'INPATIENT',
    'EMERGENCY',
    'CONSULTATION',
    'FOLLOW_UP',
    'SURGERY',
    'LAB',
    'TELEHEALTH',
  ];
  /** QA Low 2026-12-16: the list holds no inpatient stay, so its type filter offers none. */
  readonly listEncounterTypes: EncounterType[] = this.encounterTypes.filter(
    (t) => t !== 'INPATIENT',
  );

  /**
   * The types the form offers: a stay is opened by an admission, not here; an INPATIENT encounter
   * reached by its link keeps its own type when edited.
   */
  formEncounterTypes(): EncounterType[] {
    return this.editing() && this.form.encounterType === 'INPATIENT'
      ? this.encounterTypes
      : this.listEncounterTypes;
  }

  // Delete
  showDeleteConfirm = signal(false);
  deletingEnc = signal<EncounterResponse | null>(null);
  deleting = signal(false);

  emptyForm(): EncounterRequest {
    return {
      patientId: '',
      staffId: '',
      hospitalId: '',
      encounterType: 'OUTPATIENT',
      encounterDate: '',
    };
  }

  ngOnInit(): void {
    // Cross-tenant: hydrate the super-admin scope from `?hospitalId=`
    // BEFORE the first list fetch so the auth interceptor sends the
    // right (or no) X-Hospital-Id header on the initial request.
    // See docs/super-admin-cross-tenant-design.md "URL state".
    this.scopeUrl.applyUrlScopeSync(this.route);

    this.loadEncounters();
    this.eligibilityService
      .availability()
      .subscribe((availability) => this.eligibilityAvailability.set(availability));

    // D96: /encounters/:id (the worklist "start" and deep links) opens that
    // encounter's detail instead of falling through to the wildcard route.
    const deepLinkId = this.route.snapshot?.paramMap?.get('id');
    if (deepLinkId) {
      this.encounterService.getById(deepLinkId).subscribe({
        next: (enc) => this.selectEncounter(enc),
        // QA r121 S-1: "not found" only on the server's 404; any other failure is a failed read.
        error: (err: unknown) =>
          this.toast.error(
            this.translate.instant(
              isRecordAbsent(err) ? 'ENCOUNTERS.NOT_FOUND' : 'COMMON.RECORD_LOAD_FAILED',
            ),
          ),
      });
    }

    // Determine role-based hospital access. We intentionally consult
    // `auth.hasAnyRole` here (and not the `roleContext.isSuperAdmin()`
    // signal) because this branch existed before the cross-tenant
    // refactor and changing its source would alter the dropdown logic
    // below — kept as-is to avoid scope creep.
    // rbac-inline-ok: a scope question (which hospitals to list), not a write button.
    const isSuperAdminUser = this.auth.hasAnyRole(['ROLE_SUPER_ADMIN']);
    const permitted = this.roleContext.permittedHospitalIds;

    if (isSuperAdminUser) {
      // Super admin: load ALL hospitals for dropdown selection
      this.hospitalService.list().subscribe({ next: (h) => this.hospitals.set(h) });
    } else {
      // All other staff: locked to their current (active) hospital
      const activeId = this.roleContext.activeHospitalId;
      const lockId = activeId || (permitted.length > 0 ? permitted[0] : null);

      if (lockId) {
        this.lockedHospitalId = lockId;
        // Use tenant-safe /me/hospital instead of /hospitals/{id} (SUPER_ADMIN-only)
        this.hospitalService.getMyHospitalAsResponse().subscribe({
          next: (h) => {
            this.hospitals.set([h]);
            this.lockedHospitalName = h.name;
            this.roleContext.activeHospitalId = lockId;
          },
        });
      } else {
        this.toast.error(this.translate.instant('ENCOUNTERS.NO_HOSPITAL'));
      }
    }

    // ── TENANT ISOLATION: scope staff list to the form's hospital ──
    this.staffHospital$
      .pipe(
        distinctUntilChanged(),
        switchMap((hid) =>
          this.staffService.list(hid).pipe(catchError(() => of([] as StaffResponse[]))),
        ),
      )
      .subscribe((list) => {
        this.allStaff = list ?? [];
        this.staffMembers.set(
          this.allStaff
            .filter(isClinicalProvider)
            .map((s) => ({ id: s.id, name: s.name || s.email })),
        );
      });
    this.loadStaffFor(
      this.lockedHospitalId ??
        this.roleContext.effectiveHospitalIdForRequest() ??
        this.roleContext.activeHospitalId,
    );
    this.initPatientSearch();
  }

  // ── Patient picker ──
  initPatientSearch(): void {
    this.patientSearch$
      .pipe(
        debounceTime(220),
        switchMap((q) => {
          this.patientSearchLoading.set(true);
          // ── TENANT ISOLATION: always scope patient search to the form's hospital ──
          return this.patientService.list(this.patientSearchHospitalId(), q);
        }),
      )
      .subscribe({
        next: (list) => {
          // QA D1239: ranked by how the name answers the query, then cut.
          this.patientSuggestions.set(rankPeopleByName(list, this.patientQuery()).slice(0, 8));
          this.patientDropdownOpen.set(list.length > 0);
          this.patientSearchLoading.set(false);
        },
        error: () => this.patientSearchLoading.set(false),
      });
  }

  onPatientQueryChange(q: string): void {
    this.patientQuery.set(q);
    if (q.length >= 2) this.patientSearch$.next(q);
    else {
      this.patientSuggestions.set([]);
      this.patientDropdownOpen.set(false);
    }
  }

  selectPatient(p: PatientResponse): void {
    this.selectedPatient.set(p);
    this.form.patientId = p.id;
    this.patientDropdownOpen.set(false);
    this.patientQuery.set('');
  }

  clearPatient(): void {
    this.selectedPatient.set(null);
    this.form.patientId = '';
    this.patientQuery.set('');
  }

  /**
   * QA D912 (#967 review): the hospital whose patients, and whose MRN, the
   * typeahead offers: the form's hospital, else the request scope, which for
   * a super-admin is the hospital the scope chip picked, not their home one.
   */
  private patientSearchHospitalId(): string | undefined {
    return this.form.hospitalId || this.roleContext.effectiveHospitalIdForRequest() || undefined;
  }

  patientInitials(p: PatientResponse): string {
    return ((p.firstName?.[0] ?? '') + (p.lastName?.[0] ?? '')).toUpperCase() || '?';
  }

  // ── Department derivation ──
  onHospitalChange(hospitalId: string): void {
    this.form.hospitalId = hospitalId;
    this.form.departmentId = undefined;
    // QA D918: a clinician of the previous hospital is refused at this one.
    this.form.staffId = '';
    this.loadDepartmentsFor(hospitalId);
    this.loadStaffFor(hospitalId);
  }

  /** QA D918: (re)load the clinicians of `hospitalId`; a no-op when unchanged. */
  loadStaffFor(hospitalId: string | null | undefined): void {
    if (!hospitalId || hospitalId === this.staffHospitalId) return;
    this.staffHospitalId = hospitalId;
    // The previous hospital's clinicians must not be pickable while this loads.
    this.staffMembers.set([]);
    this.staffHospital$.next(hospitalId);
  }

  /**
   * Load the departments a user may pick from.
   *
   * <p>This used to build the list from `allStaff` — collecting the distinct
   * `departmentId` values off staff members — so a department appeared only
   * if somebody was assigned to it. A real, active department with no staff
   * yet was invisible, which is why "General Practices" could be edited in
   * the admin screens and still be unselectable here. The nurse then had no
   * option to choose, left the field on its empty value, and got a 400 from
   * `departmentId: must not be null`.
   *
   * <p>`/departments/active-minimal` is purpose-built for this and already
   * permits NURSE, so nothing forced the workaround.
   */
  loadDepartmentsFor(hospitalId: string): void {
    if (!hospitalId) {
      this.departments.set([]);
      this.departmentsFailed.set(false);
      return;
    }
    this.departmentsLoading.set(true);
    this.departmentsFailed.set(false);
    this.departmentLookup.getActiveDepartments(hospitalId).subscribe({
      next: (depts) => {
        this.departments.set(depts);
        this.departmentsLoading.set(false);
      },
      error: () => {
        this.departments.set([]);
        this.departmentsFailed.set(true);
        this.departmentsLoading.set(false);
      },
    });
  }

  // ── CRUD ──
  openCreate(): void {
    this.form = this.emptyForm();
    // ── TENANT ISOLATION: pre-fill hospitalId from the request scope ──
    // QA D912 (#967 review): for a super-admin that is the scope chip's
    // hospital, not their home one, so the visit and the patient search (and
    // the MRN on the chip) start at the hospital they are working in.
    this.form.hospitalId = this.roleContext.effectiveHospitalIdForRequest() ?? '';
    this.editing.set(false);
    this.editingId = '';
    this.editingOriginalDate = '';
    this.selectedPatient.set(null);
    this.patientQuery.set('');
    this.departments.set([]);

    // Auto-lock hospital for non-super-admin staff
    if (this.lockedHospitalId) {
      this.form.hospitalId = this.lockedHospitalId;
      this.loadDepartmentsFor(this.lockedHospitalId);
    } else if (this.form.hospitalId) {
      // A prefilled hospital never fires the select's (change): load its
      // departments here, or the required list is empty (#967 review, round 2),
      // and its clinicians (QA D918).
      this.loadDepartmentsFor(this.form.hospitalId);
      this.loadStaffFor(this.form.hospitalId);
    }

    this.showModal.set(true);
  }

  /** QA D1428 class: a closed visit's record is protected: no edit or delete, as the server refuses both. */
  isClosedVisit(enc: EncounterResponse): boolean {
    return isClosedEncounterStatus(enc.status);
  }

  openEdit(enc: EncounterResponse): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.editing.set(true);
    this.editingId = enc.id;
    this.editingOriginalDate = enc.encounterDate ?? '';
    this.form = {
      patientId: enc.patientId,
      staffId: enc.staffId,
      hospitalId: enc.hospitalId,
      departmentId: enc.departmentId || undefined,
      encounterType: enc.encounterType,
      // #948 review: the reader's day, not the UTC day of the stored time.
      encounterDate: serverLocalDate(enc.encounterDate),
      notes: enc.notes || undefined,
    };
    // Pre-fill patient picker display with existing data
    this.selectedPatient.set({
      id: enc.patientId,
      firstName: enc.patientName?.split(' ')[0] ?? '',
      lastName: enc.patientName?.split(' ').slice(1).join(' ') ?? '',
      // QA D912: the row has no MRN; its contact details keep the chip's fallback.
      email: enc.patientEmail,
      phoneNumberPrimary: enc.patientPhoneNumber,
    } as PatientResponse);
    this.loadDepartmentsFor(enc.hospitalId ?? '');
    this.loadStaffFor(enc.hospitalId);
    this.showModal.set(true);
  }

  closeModal(): void {
    this.showModal.set(false);
  }

  /**
   * #948 review: the date picker gives the reader's calendar day, and the API
   * stores encounter times on its UTC clock (the list reads them back through
   * `serverTime`). Sent as `<day>T00:00:00`, a 24 October visit created in
   * New York was stored as UTC midnight and listed as 23 October, 8:00 PM.
   * Local midnight of the day is converted to UTC; an edit that keeps the day
   * sends the stored time back as it was.
   */
  private encounterDatePayload(): string {
    const day = this.form.encounterDate;
    if (!day) {
      return '';
    }
    if (
      this.editing() &&
      this.editingOriginalDate &&
      serverLocalDate(this.editingOriginalDate) === day
    ) {
      return this.editingOriginalDate;
    }
    // QA D2265 (r63): a visit created today is dated now. Sent as midnight, it
    // showed a fake « 00:00 » in its detail, the AVS and every visit picker.
    if (day === localDateString()) {
      return toServerDateTime(nowLocalDatetime());
    }
    return toServerDateTime(`${day}T00:00`);
  }

  submitForm(): void {
    this.saving.set(true);
    const payload = {
      ...this.form,
      encounterDate: this.encounterDatePayload(),
    };
    const op = this.editing()
      ? this.encounterService.update(this.editingId, payload)
      : this.encounterService.create(payload);
    op.subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant(
            this.editing() ? 'ENCOUNTERS.UPDATE_SUCCESS' : 'ENCOUNTERS.CREATE_SUCCESS',
          ),
        );
        this.closeModal();
        this.reloadEncountersAfterChange();
        this.saving.set(false);
      },
      error: (err) => {
        // QA D918: the server says why (e.g. a clinician of another hospital),
        // in the reader's language; the generic text is for anything else.
        this.toast.error(refusalReason(err) ?? this.translate.instant('ENCOUNTERS.SAVE_FAILED'));
        this.saving.set(false);
      },
    });
  }

  confirmDelete(enc: EncounterResponse): void {
    this.deletingEnc.set(enc);
    this.showDeleteConfirm.set(true);
  }
  cancelDelete(): void {
    this.showDeleteConfirm.set(false);
    this.deletingEnc.set(null);
  }
  executeDelete(): void {
    const enc = this.deletingEnc();
    if (!enc) return;
    this.deleting.set(true);
    this.encounterService.delete(enc.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('ENCOUNTERS.DELETED'));
        this.cancelDelete();
        this.reloadEncountersAfterChange();
        this.deleting.set(false);
      },
      error: (err: unknown) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('ENCOUNTERS.DELETE_FAILED'));
        this.deleting.set(false);
      },
    });
  }

  /**
   * Fired by the cross-tenant scope chip after the super-admin picks a
   * hospital (or "All hospitals"). The chip handles the URL round-trip
   * itself; we just re-fetch under the new scope.
   */
  onScopeChange(_hospitalId: string | null): void {
    this.closeDetail();
    this.departmentFilter.set('');
    this.loadEncounters();
  }

  /**
   * r101 follow-up (date-guarded loaders): a read the reader asks for (Refresh, Retry, a filter, a
   * tab, a page) never happens while a date field on screen shows a day the field refuses: it
   * would read with the last accepted one. A re-read after a change (a save, a delete) stays
   * unchecked and re-reads what was already loaded.
   */
  loadEncounters(): void {
    if (refuseInvalidDates(this.hostEl.nativeElement)) return;
    this.reloadEncountersAfterChange();
  }

  reloadEncountersAfterChange(): void {
    // Opening the page, Refresh and Retry also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    const request = ++this.listRequest;
    this.loading.set(true);
    this.loadError.set(false);
    // ── Tenant isolation ──────────────────────────────────────────
    // Use the cross-tenant aware hospital id: null for super-admin in
    // global view, the selected hospital for scoped super-admin, the
    // user's active hospital for everyone else. The matching backend
    // branch in EncounterServiceImpl falls through to an unscoped
    // findAll when null. See docs/super-admin-cross-tenant-design.md.
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest() ?? undefined;
    this.encounterService.list(hospitalId ? { hospitalId } : undefined).subscribe({
      next: (data) => {
        if (request !== this.listRequest) return;
        // QA Low 2026-12-16: « Consultations » lists visits; an inpatient stay belongs to the
        // admissions screens. GET /encounters has no type filter, and every page is read here
        // (allRows), so leaving stays out before the counts and the paging keeps both right.
        const list = (Array.isArray(data) ? data : []).filter((e) => !isInpatientStay(e));
        this.encounters.set(list);
        this.applyFilter();
        this.loading.set(false);
      },
      error: () => {
        if (request !== this.listRequest) return;
        this.encounters.set([]);
        this.filtered.set([]);
        this.loadError.set(true);
        this.toast.error(this.translate.instant('ENCOUNTERS.LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  setTab(tab: 'all' | 'open' | 'completed'): void {
    this.activeTab.set(tab);
    this.selectedStatus.set('');
    this.applyFilter();
  }

  applyFilter(): void {
    let list = this.encounters();
    const tab = this.activeTab();
    if (tab === 'open') {
      list = list.filter(
        (e) =>
          e.status === 'SCHEDULED' ||
          e.status === 'ARRIVED' ||
          e.status === 'TRIAGE' ||
          e.status === 'WAITING_FOR_PHYSICIAN' ||
          e.status === 'IN_PROGRESS' ||
          e.status === 'AWAITING_RESULTS' ||
          e.status === 'READY_FOR_DISCHARGE',
      );
    } else if (tab === 'completed') {
      list = list.filter((e) => e.status === 'COMPLETED');
    }
    if (this.selectedStatus()) list = list.filter((e) => e.status === this.selectedStatus());
    if (this.typeFilter()) list = list.filter((e) => e.encounterType === this.typeFilter());
    if (this.departmentFilter())
      list = list.filter((e) => e.departmentName === this.departmentFilter());
    const term = this.searchTerm.toLowerCase().trim();
    if (term) {
      list = list.filter(
        (e) =>
          textMatches(e.patientName, term) ||
          textMatches(e.staffName, term) ||
          textMatches(e.departmentName, term) ||
          (e.notes ?? '').toLowerCase().includes(term) ||
          // QA R104-01: a hospital name typed with or without its accents.
          textMatches(e.hospitalName, term) ||
          (e.code ?? '').toLowerCase().includes(term),
      );
    }
    const timestamp = (enc: EncounterResponse): number => {
      const time = enc.encounterDate ? serverInstant(enc.encounterDate).getTime() : 0;
      return Number.isFinite(time) ? time : 0;
    };
    list = [...list].sort((a, b) =>
      this.sortOrder() === 'patient'
        ? (a.patientName ?? '').localeCompare(b.patientName ?? '')
        : (timestamp(a) - timestamp(b)) * (this.sortOrder() === 'oldest' ? 1 : -1),
    );
    this.filtered.set(list);
    this.pageIndex.set(0);
  }

  selectEncounter(enc: EncounterResponse): void {
    // Review of #1729: another visit (another patient's, often) on the same page: the previous
    // visit's medical certificate still on its way is cancelled.
    if (this.documentSubjectId !== enc.id) this.documentContext.subjectChanged();
    this.documentSubjectId = enc.id;
    this.selectedEncounter.set(enc);
    this.showNoteForm.set(false);
    this.showAddendumForm.set(false);
    this.addendumTargetId.set(null);
    this.addendumContent = '';
    this.noteState.set(enc.note ?? null);
    this.noteEntries.set(enc.noteEntries ?? []);
    this.loadNoteHistory(enc.id);
    this.loadSensitivity(enc.id);
  }

  /** QA D2730: the visit's own tag and the category that governs it. */
  private loadSensitivity(encounterId: string): void {
    this.encounterSensitivity.set(null);
    if (!this.canTagSensitivity()) return;
    this.encounterService.getSensitivity(encounterId).subscribe({
      next: (tag) => {
        if (this.selectedEncounter()?.id === encounterId) this.encounterSensitivity.set(tag);
      },
      // A visit this caller may not classify (403/404) simply shows no control.
      error: (err: { status?: number }) => {
        if (err?.status !== 403 && err?.status !== 404) {
          this.toast.error(this.translate.instant('SENSITIVITY_TAG.LOAD_FAILED'));
        }
      },
    });
  }

  /** QA D2730: tag the open visit; "none" clears its own tag. */
  setEncounterSensitivity(category: SensitivityCategory | null): void {
    const enc = this.selectedEncounter();
    if (!enc || !this.canTagSensitivity()) return;
    const previous = this.encounterSensitivity();
    this.sensitivitySaving.set(true);
    this.encounterService.setSensitivity(enc.id, category).subscribe({
      next: (tag) => {
        if (this.selectedEncounter()?.id === enc.id) this.encounterSensitivity.set(tag);
        this.sensitivitySaving.set(false);
        this.toast.success(this.translate.instant('SENSITIVITY_TAG.SAVED'));
      },
      error: (err: unknown) => {
        // The select shows what is stored: put the refused choice back.
        this.encounterSensitivity.set(previous ? { ...previous } : null);
        this.sensitivitySaving.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('SENSITIVITY_TAG.SAVE_FAILED'),
        );
      },
    });
  }

  closeDetail(): void {
    this.selectedEncounter.set(null);
    this.encounterSensitivity.set(null);
    this.noteHistory.set([]);
    this.showEligibilityDialog.set(false);
  }

  /** Per-section EncounterNote save (item 5). */
  saveStructuredNote(payload: EncounterNoteRequest): void {
    const enc = this.selectedEncounter();
    if (!enc || !this.capabilities.canWrite('clinicalWrite')) return;
    this.savingNote.set(true);
    this.encounterService.addNote(enc.id, payload).subscribe({
      next: (note) => {
        this.toast.success(this.translate.instant('ENCOUNTERS.NOTE_SAVED'));
        this.savingNote.set(false);
        this.showNoteForm.set(false);
        this.keepEarlierEntry(this.noteState(), note ?? null);
        this.noteState.set(note ?? null);
        this.loadNoteHistory(enc.id);
      },
      error: (err) => {
        // Surface the backend refusal verbatim (house rule) — a signed-note
        // lock or client-asserted-signature refusal must reach the clinician.
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ENCOUNTERS.NOTE_SAVE_FAILED'),
        );
        this.savingNote.set(false);
      },
    });
  }

  /* ── Note sign/co-sign ceremony (P3 #20) ── */

  /** QA D961: the certificate dialog. */
  readonly showCertificateDialog = signal(false);

  /**
   * QA D961: a doctor issues a certificate from a visit the patient was seen
   * in (the server refuses a visit closed unseen, cancelled or not started).
   */
  canIssueCertificate(enc: EncounterResponse): boolean {
    const unseen = [
      'SCHEDULED',
      'ARRIVED',
      'TRIAGE',
      'WAITING_FOR_PHYSICIAN',
      'CANCELLED',
      'LEFT_WITHOUT_BEING_SEEN',
    ];
    return (
      this.capabilities.canWrite('clinicalWrite') &&
      this.auth.hasAnyRole(actionRoles('encounterMedicalCertificate')) &&
      !!enc.status &&
      !unseen.includes(enc.status)
    );
  }

  /**
   * QA r97 (R97-05): the triage and the vital signs are clinical content; the desk reads none of it (owner rule
   * 2026-11-06), so the panel is offered to the roles that read vital signs.
   */
  get canSeeTriage(): boolean {
    return this.roleContext.hasAnyActiveRole([...VitalSignService.READER_ROLES]);
  }

  /** QA D927: only the roles `GET /nurse/notes` admits load the panel (a refused read would leave the page). */
  get canReadNursingNotes(): boolean {
    return this.auth.hasAnyRole(NursingNoteService.READER_ROLES);
  }

  /**
   * QA D995: only the note's author signs it and only another clinician
   * co-signs it (the server refuses the rest), so the buttons are offered
   * accordingly instead of leading to a refusal. A note with no recorded
   * author keeps both, and the server decides.
   */
  isNoteAuthor(note: EncounterNoteResponse | null): boolean {
    const me = this.auth.getUserId();
    return !note?.authorUserId || (!!me && note.authorUserId === me);
  }

  isOtherClinicianNote(note: EncounterNoteResponse | null): boolean {
    const me = this.auth.getUserId();
    return !note?.authorUserId || !me || note.authorUserId !== me;
  }

  /** Matching the prescriptions pattern, the backend arbitrates; whoever
   *  is offered the button (see isNoteAuthor) has it checked again there
   *  (author-only for sign, non-author DOCTOR at the hospital for co-sign)
   *  and its refusal is surfaced verbatim. */
  signNote(): void {
    const enc = this.selectedEncounter();
    const current = this.noteState();
    if (!enc || !current?.id || this.signingNote() || !this.capabilities.canWrite('clinicalWrite'))
      return;
    this.signingNote.set(true);
    // #965 review: the entry on screen, by id — without it the server picked
    // the caller's own unsigned entry, a text that was not displayed.
    this.encounterService.signNote(enc.id, current.id).subscribe({
      next: (note) => {
        this.signingNote.set(false);
        this.toast.success(this.translate.instant('ENCOUNTERS.NOTE_SIGN_SUCCESS'));
        this.replaceEntry(note ?? null);
        this.noteState.set(note ?? null);
      },
      error: (err) => {
        this.signingNote.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ENCOUNTERS.NOTE_SIGN_FAILED'),
        );
      },
    });
  }

  /** QA D831: signs one earlier entry of the stay, by its id (the server checks the author). */
  signNoteEntry(entry: EncounterNoteResponse): void {
    const enc = this.selectedEncounter();
    if (!enc || this.signingEntryId() || !this.capabilities.canWrite('clinicalWrite')) return;
    this.signingEntryId.set(entry.id);
    this.encounterService.signNote(enc.id, entry.id).subscribe({
      next: (signed) => {
        this.signingEntryId.set(null);
        this.toast.success(this.translate.instant('ENCOUNTERS.NOTE_SIGN_SUCCESS'));
        this.replaceEntry(signed ?? null);
        this.loadNoteHistory(enc.id);
      },
      error: (err) => {
        this.signingEntryId.set(null);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ENCOUNTERS.NOTE_SIGN_FAILED'),
        );
      },
    });
  }

  /** #965 review: co-signs one earlier entry of the stay, by its id (the server checks who may). */
  cosignNoteEntry(entry: EncounterNoteResponse): void {
    const enc = this.selectedEncounter();
    if (!enc || this.cosigningEntryId() || !this.capabilities.canWrite('clinicalWrite')) return;
    this.cosigningEntryId.set(entry.id);
    this.encounterService.cosignNote(enc.id, entry.id).subscribe({
      next: (cosigned) => {
        this.cosigningEntryId.set(null);
        this.toast.success(this.translate.instant('ENCOUNTERS.NOTE_COSIGN_SUCCESS'));
        this.replaceEntry(cosigned ?? null);
        this.loadNoteHistory(enc.id);
      },
      error: (err) => {
        this.cosigningEntryId.set(null);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ENCOUNTERS.NOTE_COSIGN_FAILED'),
        );
      },
    });
  }

  /** Puts a ceremony response in place of the entry it answers, in the list of the stay's entries. */
  private replaceEntry(updated: EncounterNoteResponse | null): void {
    if (!updated?.id) return;
    this.noteEntries.update((list) => list.map((e) => (e.id === updated.id ? updated : e)));
  }

  /**
   * QA D831: when a save on a stay starts a new entry, the entry shown until
   * now stays in the list of the stay's entries instead of disappearing.
   */
  private keepEarlierEntry(
    previous: EncounterNoteResponse | null,
    saved: EncounterNoteResponse | null,
  ): void {
    if (!previous?.id || !saved?.id || previous.id === saved.id) return;
    this.noteEntries.update((list) => {
      const others = list.filter((e) => e.id !== previous.id && e.id !== saved.id);
      return [...others, previous, saved];
    });
  }

  cosignNote(): void {
    const enc = this.selectedEncounter();
    const current = this.noteState();
    if (
      !enc ||
      !current?.id ||
      this.cosigningNote() ||
      !this.capabilities.canWrite('clinicalWrite')
    )
      return;
    this.cosigningNote.set(true);
    this.encounterService.cosignNote(enc.id, current.id).subscribe({
      next: (note) => {
        this.cosigningNote.set(false);
        this.toast.success(this.translate.instant('ENCOUNTERS.NOTE_COSIGN_SUCCESS'));
        this.replaceEntry(note ?? null);
        this.noteState.set(note ?? null);
      },
      error: (err) => {
        this.cosigningNote.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ENCOUNTERS.NOTE_COSIGN_FAILED'),
        );
      },
    });
  }

  cancelNote(): void {
    this.showNoteForm.set(false);
  }

  /**
   * r96: a coverage check and a pre-authorisation request are sent to the payer and recorded on the
   * patient's file; a platform administrator holding no role at the hospital is not offered them.
   */
  openEligibilityDialog(): void {
    if (!this.capabilities.canWrite('patientRecordWrite')) return;
    if (!this.eligibilityAvailability().available) return;
    this.showEligibilityDialog.set(true);
  }

  closeEligibilityDialog(): void {
    this.showEligibilityDialog.set(false);
  }

  private loadNoteHistory(encounterId: string): void {
    this.noteHistoryLoading.set(true);
    this.encounterService.getNoteHistory(encounterId).subscribe({
      next: (history) => {
        this.noteHistory.set((history ?? []).map(toNoteHistoryView));
        this.noteHistoryLoading.set(false);
      },
      error: () => {
        this.noteHistory.set([]);
        this.noteHistoryLoading.set(false);
      },
    });
  }

  /** Opens the addendum form for one entry: an earlier entry of the stay, or the current one. */
  openAddendumForm(entryId: string | null | undefined): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.addendumTargetId.set(entryId ?? null);
    this.addendumContent = '';
    this.addendumAttest.set(false);
    this.addendumDiscardAsk.set(false);
    this.showAddendumForm.set(true);
    // QA D1131: the keyboard lands in the box, not on the page body.
    this.focusSoon('[data-testid="addendum-content"]');
  }

  /**
   * Closes the addendum form. `returnFocus` (Cancel, Escape, discard) gives
   * the keyboard back to the "Add an addendum" button it was opened from.
   */
  closeAddendumForm(returnFocus = false): void {
    const opener = this.addendumOnEarlierEntry() ? this.addendumTargetId() : 'current';
    this.showAddendumForm.set(false);
    this.addendumTargetId.set(null);
    this.addendumContent = '';
    this.addendumAttest.set(false);
    this.addendumDiscardAsk.set(false);
    if (returnFocus && opener) {
      this.focusSoon(`[data-addendum-for="${CSS.escape(opener)}"]`);
    }
  }

  /**
   * QA D1131: Escape inside the addendum is the addendum's own — it never
   * reaches the visit panel (which closed and lost the text). An empty
   * addendum closes; typed text asks first; Escape on that question goes back
   * to the text.
   */
  onAddendumEscape(event: Event): void {
    event.preventDefault();
    event.stopPropagation();
    if (this.addendumDiscardAsk()) {
      this.keepAddendum();
    } else if (this.addendumContent.trim()) {
      this.addendumDiscardAsk.set(true);
      this.focusSoon('[data-testid="addendum-keep"]');
    } else {
      this.closeAddendumForm(true);
    }
  }

  /** Back to the typed addendum, text intact. */
  keepAddendum(): void {
    this.addendumDiscardAsk.set(false);
    this.focusSoon('[data-testid="addendum-content"]');
  }

  /** Focuses `selector` inside this page once the view has rendered it. */
  private focusSoon(selector: string): void {
    focusWhenRendered(this.hostEl.nativeElement as HTMLElement, selector);
  }

  addAddendum(): void {
    const enc = this.selectedEncounter();
    if (!enc || !this.addendumContent.trim() || !this.capabilities.canWrite('clinicalWrite'))
      return;
    // QA D831: the entry the form was opened for; the current entry when none was named.
    const noteId = this.addendumTargetId() ?? this.noteState()?.id ?? undefined;
    this.addendumSaving.set(true);
    this.encounterService
      // QA D2551: the box's actual value, never a hard-coded attestation.
      .addAddendum(
        enc.id,
        { content: this.addendumContent.trim(), attestAccuracy: this.addendumAttest() },
        noteId,
      )
      .subscribe({
        next: (addendum) => {
          this.toast.success(this.translate.instant('ENCOUNTERS.ADDENDUM_RECORDED'));
          // QA D2260: the addendum shows under the entry it corrects at once.
          this.showAddendumUnder(noteId, addendum);
          this.closeAddendumForm();
          this.addendumSaving.set(false);
          this.loadNoteHistory(enc.id);
        },
        error: (err: unknown) => {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('ENCOUNTERS.ADDENDUM_FAILED'),
          );
          this.addendumSaving.set(false);
        },
      });
  }

  /** QA D2260: files a saved addendum under its entry, as the next read of the visit will. */
  private showAddendumUnder(
    noteId: string | undefined,
    addendum: EncounterNoteAddendumResponse | null | undefined,
  ): void {
    if (!noteId || !addendum?.content) return;
    const add = (note: EncounterNoteResponse): EncounterNoteResponse =>
      note.id === noteId ? { ...note, addenda: [...(note.addenda ?? []), addendum] } : note;
    const current = this.noteState();
    if (current) this.noteState.set(add(current));
    this.noteEntries.update((entries) => entries.map(add));
  }

  /* ── Status transitions ── */

  /**
   * D96: a doctor picks up a patient who is waiting for one. QA r118 (M-4):
   * triaged or not, the server's rule (core/encounter-start isStartableVisit).
   */
  canStartEncounter(enc: EncounterResponse): boolean {
    if (
      !isStartableVisit(enc.status) ||
      !this.capabilities.canWrite('clinicalWrite') ||
      !this.auth.hasAnyRole(actionRoles('encounterStart'))
    ) {
      return false;
    }
    // QA D1085: per visit, the server's rule (core/encounter-start).
    return mayStartVisit(this.visitActor(), this.assignedUserOf(enc));
  }

  /**
   * The assigned clinician, named by user when the server sends it, else by
   * the staff record the session carries (QA D1085).
   */
  private assignedUserOf(enc: EncounterResponse): string | null {
    const myStaffId = this.auth.getUserProfile()?.staffId ?? null;
    if (enc.staffUserId !== undefined) return enc.staffUserId;
    if (!enc.staffId) return null;
    return enc.staffId === myStaffId ? this.auth.getUserId() : `staff:${enc.staffId}`;
  }

  private visitActor(): StartActor {
    return {
      superAdmin: this.roleContext.isSuperAdmin(),
      // rbac-inline-ok: mirrors EncounterController#startEncounter's midwifeOnly test (ROLE_DOCTOR held or not).
      doctor: this.auth.hasAnyRole(['ROLE_DOCTOR']),
      // rbac-inline-ok: mirrors EncounterController#startEncounter (a midwife leads her own visits).
      midwife: this.auth.hasAnyRole(['ROLE_MIDWIFE']),
      userId: this.auth.getUserId(),
    };
  }

  /** D96: a visit ready for discharge can be checked out from here too. */
  canCheckOut(enc: EncounterResponse): boolean {
    // r96: a platform administrator holding no role at the hospital reads the visit; its steps are a clinician's.
    return this.capabilities.canWrite('clinicalWrite') && enc.status === 'READY_FOR_DISCHARGE';
  }

  readonly checkoutEncounter = signal<EncounterResponse | null>(null);

  startEncounter(enc: EncounterResponse): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    // QA r118 (M-4): a visit started before its triage records none; the clinician confirms it.
    this.untriagedStart.start(enc.status, () => this.sendStart(enc));
  }

  private sendStart(enc: EncounterResponse): void {
    this.transitioning.set(true);
    this.encounterService.startEncounter(enc.id).subscribe({
      next: (updated) => {
        this.toast.success(this.translate.instant('ENCOUNTERS.STARTED'));
        this.transitioning.set(false);
        this.selectedEncounter.set(updated);
        this.reloadEncountersAfterChange();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ENCOUNTERS.STATUS_UPDATE_FAILED'),
        );
        this.transitioning.set(false);
      },
    });
  }

  openCheckout(enc: EncounterResponse): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.checkoutEncounter.set(enc);
  }

  onCheckoutDismissed(): void {
    this.checkoutEncounter.set(null);
  }

  onCheckoutCompleted(): void {
    const enc = this.checkoutEncounter();
    this.checkoutEncounter.set(null);
    this.reloadEncountersAfterChange();
    if (enc) {
      this.encounterService.getById(enc.id).subscribe({
        next: (updated) => this.selectedEncounter.set(updated),
      });
    }
  }

  canCompleteExamination(enc: EncounterResponse): boolean {
    // QA D1099: the examining clinician ends the examination (the server refuses anyone else).
    return (
      this.capabilities.canWrite('clinicalWrite') &&
      enc.status === 'IN_PROGRESS' &&
      mayEndExamination(this.visitActor(), this.assignedUserOf(enc))
    );
  }

  /**
   * QA D788: from IN_PROGRESS this ends the consultation, so the API admits it
   * for the doctor, nurse or midwife only; the desk keeps AWAITING_RESULTS.
   */
  canMarkReadyForDischarge(enc: EncounterResponse): boolean {
    // r96: offered to a role held at the hospital (the desk keeps its step after results).
    if (!this.mayMoveVisitOn()) return false;
    if (enc.status === 'AWAITING_RESULTS') {
      return true;
    }
    return (
      enc.status === 'IN_PROGRESS' &&
      this.auth.hasAnyRole([...SERVICE_RULE_ROLES.readyForDischargeFromInProgress]) &&
      // QA D1099: from IN_PROGRESS it ends the examination, the examining clinician's step.
      mayEndExamination(this.visitActor(), this.assignedUserOf(enc))
    );
  }

  /** r96: the visit moves on by a role held at the hospital: a clinician's, or the desk's for its own step. */
  private mayMoveVisitOn(): boolean {
    return (
      this.capabilities.canWrite('clinicalWrite') || this.capabilities.canWrite('appointmentWrite')
    );
  }

  completeExamination(enc: EncounterResponse): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.transitioning.set(true);
    this.encounterService.completeExamination(enc.id).subscribe({
      next: (updated) => {
        this.toast.success(this.translate.instant('ENCOUNTERS.EXAM_COMPLETED'));
        this.transitioning.set(false);
        this.selectedEncounter.set(updated);
        this.reloadEncountersAfterChange();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ENCOUNTERS.EXAM_COMPLETE_FAILED'),
        );
        this.transitioning.set(false);
      },
    });
  }

  markReadyForDischarge(enc: EncounterResponse): void {
    if (!this.mayMoveVisitOn()) return;
    this.transitioning.set(true);
    this.encounterService.markReadyForDischarge(enc.id).subscribe({
      next: (updated) => {
        this.toast.success(this.translate.instant('ENCOUNTERS.MARKED_READY_FOR_DISCHARGE'));
        this.transitioning.set(false);
        this.selectedEncounter.set(updated);
        this.reloadEncountersAfterChange();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ENCOUNTERS.STATUS_UPDATE_FAILED'),
        );
        this.transitioning.set(false);
      },
    });
  }

  /* ── After-visit summary ── */

  viewAvs(enc: EncounterResponse): void {
    this.avsLoading.set(true);
    this.encounterService.getAvs(enc.id).subscribe({
      next: (summary) => {
        this.avs.set(summary);
        this.avsLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('ENCOUNTERS.AVS_NONE'));
        this.avsLoading.set(false);
      },
    });
  }

  closeAvs(): void {
    this.avs.set(null);
    // Loading disables the opener before CDK can capture it; restore after the dialog is removed.
    afterNextRender(() => this.avsTrigger()?.nativeElement.focus(), {
      injector: this.viewInjector,
    });
  }

  getStatusClass(status: string): string {
    switch (status) {
      case 'SCHEDULED':
        return 'status-open';
      case 'ARRIVED':
      case 'TRIAGE':
        return 'status-progress';
      case 'WAITING_FOR_PHYSICIAN':
        return 'status-warning';
      case 'IN_PROGRESS':
        return 'status-progress';
      case 'AWAITING_RESULTS':
        return 'status-warning';
      case 'READY_FOR_DISCHARGE':
        return 'status-ready';
      case 'COMPLETED':
        return 'status-completed';
      case 'CANCELLED':
      case 'LEFT_WITHOUT_BEING_SEEN':
        return 'status-cancelled';
      default:
        return '';
    }
  }

  getTypeIcon(type: string): string {
    switch (type) {
      case 'OUTPATIENT':
        return 'directions_walk';
      case 'INPATIENT':
        return 'hotel';
      case 'EMERGENCY':
        return 'emergency';
      case 'CONSULTATION':
        return 'forum';
      case 'FOLLOW_UP':
        return 'event_repeat';
      case 'SURGERY':
        return 'medical_services';
      case 'LAB':
        return 'science';
      default:
        return 'medical_services';
    }
  }

  countByStatus(status: string): number {
    return this.encounters().filter((e) => e.status === status).length;
  }
}
