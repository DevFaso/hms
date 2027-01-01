import { refuseFields } from '../../shared/forms/invalid-fields';
import { LabValuePipe, LabRangePipe } from '../../shared/pipes/lab-value.pipe';
import { MaternityService } from '../../services/maternity.service';
import { ongoingPregnancy } from '../../maternity/pregnancy-dates';
import {
  Component,
  ElementRef,
  Input,
  OnChanges,
  OnInit,
  SimpleChanges,
  computed,
  effect,
  inject,
  untracked,
  output,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import {
  PatientService,
  PatientAllergy,
  PatientAllergyRequest,
  AllergySeverity,
  AllergyVerificationStatus,
  PatientProblem,
  PatientDiagnosisRequest,
  ProblemStatus,
  ProblemSeverity,
  ChartUpdate,
  ChartUpdateRequest,
  ChartSectionType,
  PatientTimeline,
  PatientLabResult,
  TimelineEntry,
  WithheldResult,
} from '../../services/patient.service';
import { Observable, defer, map } from 'rxjs';
import { allRows, PageSlice } from '../../shared/all-pages';
import { AuthService } from '../../auth/auth.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { CHART_ROLES } from './chart-access';
import { actionRoles } from '../../core/action-permissions';
import { RegistrationService } from '../../services/registration.service';
import { LabService, LabOrderResponse } from '../../services/lab.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { RangePagerComponent } from '../../shared/range-pager/range-pager.component';
import { RestrictedRowsComponent } from '../restricted-rows/restricted-rows.component';
import { shortOrderCode } from '../../shared/lab/order-code';
import { reflexOrigin } from '../../lab/shared/reflex-origin';
import { DialogFocusDirective } from '../../shared/a11y/dialog-focus.directive';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { LabCorrectionBadgeComponent } from '../../lab/shared/lab-correction-badge.component';
import { refusalReason } from '../../shared/refusal-reason';

import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { serverDateOrInstant } from '../../shared/date-utils';
import { SensitivitySelectComponent } from '../../shared/sensitivity/sensitivity-select';
import { FamilyReleaseComponent } from '../family-release/family-release.component';
import {
  SensitivityCategory,
  sensitivityLabelKey,
} from '../../shared/sensitivity/sensitivity-category';
import { DateFieldDirective } from '../../shared/forms/date-field.directive';
type ChartSection = 'allergies' | 'problems' | 'updates' | 'timeline' | 'labs';

/** How many lab rows the section asks for; the backend caps `limit` at 100. */
const LAB_PAGE_SIZE = 25;

/**
 * Cache key for "no hospital scope at all"; never a real hospital id. Nothing
 * is read under it — `labsScoped()` refuses — but it keeps the key total, so
 * gaining a scope always reads as a change.
 */
const UNSCOPED_KEY = 'UNSCOPED';

@Component({
  selector: 'app-patient-chart',
  standalone: true,
  imports: [
    DateFieldDirective,
    FamilyReleaseComponent,
    SensitivitySelectComponent,
    DateTimePipe,
    SubmitGuardDirective,
    LabValuePipe,
    LabRangePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
    RestrictedRowsComponent,
    DialogFocusDirective,
    LabCorrectionBadgeComponent,
    RangePagerComponent,
  ],
  templateUrl: './patient-chart.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './patient-chart.component.scss',
})
export class PatientChartComponent implements OnInit, OnChanges {
  /** QA D227: a readable order code, not the raw id. */
  readonly shortOrderCode = shortOrderCode;
  /** QA R116 RT2-L1: which order a reflex order follows, « validé » only when it followed a validated result. */
  readonly reflexOrigin = reflexOrigin;
  @Input({ required: true }) patientId = '';
  /**
   * E9 #64 — bumped by the host when a break-the-glass session is declared
   * or ends. A loaded timeline re-reads with its stated reason; the other
   * sections re-read on their next visit.
   */
  @Input() refreshToken = 0;
  /** QA D1005 review: the pregnancy line is asked for only when the patient may be pregnant. */
  @Input() patientGender: string | null | undefined = undefined;
  /**
   * Policy 2026-11-20: the release of a sensitive result to a parent is asked
   * for only when the patient is under 18.
   */
  @Input() patientDateOfBirth: string | null | undefined = undefined;

  /** E9 #64 — "Ouvrir avec motif" on a restricted line; the host opens the declaration. */
  readonly openRestricted = output<void>();

  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly patientService = inject(PatientService);
  private readonly labService = inject(LabService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly registrations = inject(RegistrationService);
  private readonly maternity = inject(MaternityService);

  /**
   * QA D1005: the ongoing pregnancy (gestational age today and due date) on
   * the chart, read from the patient's current maternal history the way the
   * maternity list reads it; null when there is none or it is over.
   */
  readonly pregnancy = signal<{ weeks: number; days: number; dueDate: string } | null>(null);

  private loadPregnancy(): void {
    this.pregnancy.set(null);
    const gender = (this.patientGender ?? '').toUpperCase();
    if (
      !this.patientId ||
      (gender !== 'FEMALE' && gender !== 'F') ||
      // rbac-inline-ok: a read, not a write button: only the roles GET /maternal-history/patient/{id}/current admits ask for it (no 403 for everyone else).
      !this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE'])
    ) {
      return;
    }
    const asked = this.patientId;
    this.maternity.currentForPatient(asked).subscribe({
      next: (history) => {
        if (asked !== this.patientId) return;
        // QA D1067: a delivered woman has no pregnancy in progress; QA D1082:
        // no history at all answers 204 (null), not a 404.
        this.pregnancy.set(ongoingPregnancy(history));
      },
      error: () => this.pregnancy.set(null),
    });
  }

  section = signal<ChartSection>('allergies');

  /* ── Role gates (single source: chart-access.ts, mirrors backend @PreAuthorize) ──
   *
   * `computed`, not a field assignment: `hasAnyActiveRole` reads the service's
   * role signals, so a gate evaluated once in the constructor freezes whatever
   * role was active when the chart was first built and never notices a role or
   * hospital-scope change. Several controls on this repo were wrong for
   * exactly that reason.
   */
  readonly canViewAllergies = computed(() =>
    this.roleContext.hasAnyActiveRole([...CHART_ROLES.viewAllergies]),
  );
  readonly canEditAllergies = computed(
    () => !!this.hospitalId() && this.roleContext.hasAnyActiveRole(actionRoles('allergyCreate')),
  );
  /**
   * QA D527: an allergy is written in the acting hospital, and the API refuses
   * it when the patient is not registered there (a doctor of hospital B reading
   * a hospital-A patient was offered "Add" and got a refusal). Null while
   * unknown, or for a role that cannot read registrations (the pharmacist):
   * the role gate alone then decides, as before.
   */
  readonly registeredHere = signal<boolean | null>(null);
  readonly canAddAllergy = computed(
    () => this.canEditAllergies() && this.registeredHere() !== false,
  );
  readonly canViewProblems = computed(() =>
    this.roleContext.hasAnyActiveRole([...CHART_ROLES.viewProblems]),
  );
  readonly canEditProblems = computed(
    () => !!this.hospitalId() && this.roleContext.hasAnyActiveRole([...CHART_ROLES.editProblems]),
  );
  /** QA D1224: removing a diagnosis (with a reason) is wider than recording one. */
  readonly canRemoveProblems = computed(
    () => !!this.hospitalId() && this.roleContext.hasAnyActiveRole(actionRoles('diagnosisRemove')),
  );
  /**
   * QA D2730: a problem-list entry's sensitive category. A tagged diagnosis is
   * withheld from a family proxy; the clinicians who read the list set it.
   */
  readonly canTagProblems = computed(
    () =>
      !!this.hospitalId() &&
      this.roleContext.hasAnyActiveRole(actionRoles('problemSensitivityTag')),
  );
  /**
   * Policy 2026-11-20 (provisional): a doctor or a midwife releases a minor's
   * sensitive result to a verified parent or guardian (the server also checks
   * that they have care of the patient).
   */
  canReleaseToFamily(): boolean {
    return (
      this.isUnder18() &&
      !!this.hospitalId() &&
      this.roleContext.hasAnyActiveRole(actionRoles('minorResultRelease'))
    );
  }

  /** Whole years since the date of birth; an unknown date reads as an adult, as on the server. */
  private isUnder18(): boolean {
    const born = this.patientDateOfBirth ? serverDateOrInstant(this.patientDateOfBirth) : null;
    if (!born || Number.isNaN(born.getTime())) return false;
    const today = new Date();
    let age = today.getFullYear() - born.getFullYear();
    const beforeBirthday =
      today.getMonth() < born.getMonth() ||
      (today.getMonth() === born.getMonth() && today.getDate() < born.getDate());
    if (beforeBirthday) age -= 1;
    return age >= 0 && age < 18;
  }
  readonly showProblemActions = computed(
    () => this.canEditProblems() || this.canRemoveProblems() || this.canTagProblems(),
  );
  readonly canViewUpdates = computed(() =>
    this.roleContext.hasAnyActiveRole([...CHART_ROLES.viewUpdates]),
  );
  readonly canCreateUpdates = computed(
    () => !!this.hospitalId() && this.roleContext.hasAnyActiveRole([...CHART_ROLES.createUpdates]),
  );
  readonly canViewTimeline = computed(() =>
    this.roleContext.hasAnyActiveRole([...CHART_ROLES.viewTimeline]),
  );
  /** B6 — `GET /patients/{id}/lab-results`. */
  readonly canViewLabResults = computed(() =>
    this.roleContext.hasAnyActiveRole([...CHART_ROLES.viewLabResults]),
  );
  /** B6 — `GET /lab-orders?patientId=`; a narrower list, see chart-access.ts. */
  readonly canViewLabOrders = computed(() =>
    this.roleContext.hasAnyActiveRole([...CHART_ROLES.viewLabOrders]),
  );
  /** The Labs tab shows whichever of the two reads this role is allowed. */
  readonly canViewLabs = computed(() => this.canViewLabResults() || this.canViewLabOrders());

  /* ── Allergies ── */
  allergies = signal<PatientAllergy[]>([]);
  allergiesLoading = signal(false);
  /** QA D504 — other hospitals' allergies are held back by the patient's opt-out. */
  allergiesWithheld = signal(false);
  showAllergyModal = signal(false);
  editingAllergyId = signal<string | null>(null);
  allergySaving = signal(false);
  allergyForm: PatientAllergyRequest = this.emptyAllergyForm();
  /** QA r117 (RT-N): whether the allergy being edited counts today (active, not refuted, not in error). */
  private editedAllergyCounts = false;
  /** Why a current allergy is marked refuted or entered in error; the server requires it. */
  allergyStatusReason = '';
  /** Review of #1833: the allergy being edited is inactive; it alerts again only when reactivated on purpose. */
  editedAllergyInactive = false;
  /** The « Reactivate » box of the dialog, offered for an inactive allergy only. */
  allergyReactivate = false;
  showAllergyDeactivate = signal(false);
  deactivatingAllergy = signal<PatientAllergy | null>(null);
  deactivateReason = '';

  readonly severities: AllergySeverity[] = [
    'MILD',
    'MODERATE',
    'SEVERE',
    'LIFE_THREATENING',
    'UNKNOWN',
  ];
  readonly verificationStatuses: AllergyVerificationStatus[] = [
    'UNCONFIRMED',
    'PROVISIONAL',
    'CONFIRMED',
    'REFUTED',
    'ENTERED_IN_ERROR',
  ];

  /* ── Problems ── */
  problems = signal<PatientProblem[]>([]);
  problemsLoading = signal(false);
  /** QA D504 — other hospitals' problems are held back by the patient's opt-out. */
  problemsWithheld = signal(false);
  includeHistorical = signal(false);
  showProblemModal = signal(false);
  editingProblemId = signal<string | null>(null);
  problemSaving = signal(false);
  problemForm: PatientDiagnosisRequest = this.emptyProblemForm();
  showProblemDelete = signal(false);
  deletingProblem = signal<PatientProblem | null>(null);
  problemDeleteReason = '';

  /** QA D2730: the entry whose sensitive category is being set, and the choice. */
  taggingProblem = signal<PatientProblem | null>(null);
  problemTagChoice = signal<SensitivityCategory | null>(null);
  problemTagSaving = signal(false);
  readonly sensitivityLabelKey = sensitivityLabelKey;

  readonly problemStatuses: ProblemStatus[] = ['ACTIVE', 'RESOLVED', 'INACTIVE', 'RECURRENCE'];
  readonly problemSeverities: ProblemSeverity[] = [
    'UNKNOWN',
    'MILD',
    'MODERATE',
    'SEVERE',
    'LIFE_THREATENING',
  ];

  /* ── Chart updates ── */

  updates = signal<ChartUpdate[]>([]);
  updatesLoading = signal(false);
  /** QA D504 — other hospitals' chart updates are held back by the patient's opt-out. */
  updatesWithheld = signal(false);
  expandedUpdateId = signal<string | null>(null);
  showUpdateModal = signal(false);
  updateSaving = signal(false);
  updateForm: ChartUpdateRequest = this.emptyUpdateForm();

  readonly sectionTypes: ChartSectionType[] = [
    'DIAGNOSIS',
    'PROBLEM',
    'ALLERGY',
    'MEDICAL_HISTORY',
    'SURGICAL_HISTORY',
    'SOCIAL_HISTORY',
    'FAMILY_HISTORY',
    'HOSPITALIZATION',
    'IMMUNIZATION',
    'CARE_PLAN',
    'MEDICATION',
    'NOTE',
    'OTHER',
  ];

  /* ── Labs (B6) ──
   *
   * Two reads, each with its own role gate, its own loading flag and its own
   * error flag: a 403 or an outage on one of them must show as an error on
   * that block, never as an empty other block.
   */
  labResults = signal<PatientLabResult[]>([]);
  labResultsLoading = signal(false);
  labResultsError = signal(false);
  /** QA D504 — other hospitals' lab results are held back by the patient's opt-out. */
  labResultsWithheld = signal(false);
  labOrders = signal<LabOrderResponse[]>([]);
  labOrdersLoading = signal(false);
  labOrdersError = signal(false);
  /**
   * The hospital scope the labs section was last read for, or null if never.
   *
   * Not a plain "have we loaded" flag: both lab reads are scoped, so a boolean
   * left one hospital's rows on screen after the scope moved. The key is
   * `labsScopeKey()` — the very scope both reads work in — so the section
   * re-reads whenever what it asked for changes, and still refuses to
   * re-fetch a patient who simply has no labs.
   *
   * The allergies, problems and updates reads still use `hospitalId()` (the
   * primary assignment) and are not keyed on it at all; aligning them is a
   * separate change, not one to make from the labs section.
   */
  labsLoadedFor = signal<string | null>(null);
  /**
   * Which read of each block is the current one.
   *
   * A break-glass declaration clears the cache and re-issues both reads while
   * the first pair may still be in flight; without this, a slow 403 landing
   * after the authorised response replaced freshly visible rows with an error
   * card. Only the latest read of a block may write to it.
   */
  private labResultsRequest = 0;
  private labOrdersRequest = 0;

  /**
   * Nothing on screen and nothing wrong — so a revisit should look again.
   * The other three sections re-read whenever their list is empty; without
   * this the Labs tab was the one section where "no results" stuck for the
   * life of the page, which is the failure it exists to close.
   *
   * PER BLOCK, never section-wide: one flag ANDing both blocks meant a failed
   * ORDERS read froze the results block's re-read, so a result released after
   * that failure never appeared however often the clinician came back — even
   * though the results read had never failed.
   *
   * A read in flight is not an empty block either. Without that, toggling
   * away and back during the first read re-fired the endpoint every time —
   * wasted traffic, and a cross-hospital reach row per results call.
   */
  readonly labResultsStale = computed(
    () => this.labResults().length === 0 && !this.labResultsError() && !this.labResultsLoading(),
  );
  readonly labOrdersStale = computed(
    () => this.labOrders().length === 0 && !this.labOrdersError() && !this.labOrdersLoading(),
  );
  /** Exposed for the "showing the latest N" hint below each lab table. */
  readonly labPageSize = LAB_PAGE_SIZE;
  /**
   * A full page is the only signal either endpoint gives that it cut the list:
   * `/patients/{id}/lab-results` returns a bare array and `LabService
   * .listOrders` drops the page's `totalElements`. Rendering the hint on a
   * list that happens to hold exactly N rows overstates it slightly; saying
   * nothing on a list that WAS cut reads as a complete history, which is the
   * failure that matters on a chart.
   */
  readonly labResultsTruncated = computed(() => this.labResults().length >= LAB_PAGE_SIZE);
  readonly labOrdersTruncated = computed(() => this.labOrders().length >= LAB_PAGE_SIZE);

  /* ── Timeline ── */
  timeline = signal<PatientTimeline | null>(null);
  timelineLoading = signal(false);
  showTimelineReason = signal(false);
  timelineReason = '';

  /**
   * The scope chip moves with no navigation and nothing else observes it, so
   * a clinician reading the Labs tab kept the previous hospital's rows under
   * a hint that calls them "this hospital's". The cache is dropped on every
   * change, and the section re-reads at once when it is the one on screen.
   */
  private readonly labScopeWatcher = effect(() => {
    // The SAME key the section caches under. Deriving a second one diverged
    // the moment `activeHospitalId` was populated: the watcher saw a change
    // (null → h-1) that `labsScopeKey()` never made, threw away rows that had
    // just loaded and re-issued both reads — a second cross-hospital reach
    // row per results call, which is what the stale guards exist to avoid.
    const key = this.labsScopeKey();
    const previous = this.watchedLabScope;
    this.watchedLabScope = key;
    if (previous === undefined || previous === key) return;
    // Only the labs section: it is the one keyed on this scope. The other
    // three read `hospitalId()`, the primary assignment, which no chip moves.
    //
    // `untracked` because the work below reads signals it also writes
    // (`labResults`, `labOrders`, and `section()` inside `loadLabs`). Without
    // it those reads become dependencies of this effect and it re-runs on its
    // own writes — held off only by the early return above, which is a
    // coincidence rather than a guarantee.
    untracked(() => {
      this.labResults.set([]);
      this.labOrders.set([]);
      this.labResultsError.set(false);
      this.labOrdersError.set(false);
      this.labsLoadedFor.set(null);
      if (this.section() === 'labs' && this.canViewLabs()) this.loadLabs();
    });
  });

  /** undefined until the watcher has run once; then the last scope seen. */
  private watchedLabScope: string | undefined = undefined;

  ngOnInit(): void {
    this.section.set(this.firstVisibleSection());
    this.loadCurrentSection();
    this.loadRegistrationHere();
    this.loadPregnancy();
  }

  /**
   * Whether the patient is registered in the hospital the allergy write acts
   * in (`hospitalId()`). Asked for that ONE hospital, not read off the first
   * page of every registration, and re-asked on every access refresh: a stale
   * answer offered Add the API refuses, or hid it from someone now entitled.
   * A reply that lands after a newer question is dropped.
   */
  private loadRegistrationHere(): void {
    const seq = ++this.registrationSeq;
    this.registeredHere.set(null);
    const scope = this.hospitalId();
    if (!scope || !this.roleContext.hasAnyActiveRole([...CHART_ROLES.checkRegistrationHere])) {
      return;
    }
    this.registrations
      .list({ patientId: this.patientId, hospitalId: scope, active: true })
      .subscribe({
        next: (rows) => {
          if (seq !== this.registrationSeq) return;
          this.registeredHere.set((rows ?? []).some((r) => r.hospitalId === scope && r.active));
        },
        error: () => {
          if (seq === this.registrationSeq) this.registeredHere.set(null);
        },
      });
  }

  private registrationSeq = 0;

  /**
   * The acting hospital (and the role reading it) can move with no navigation
   * — a scope or role switch — and nothing else re-asks the question then.
   * Skips its first run: ngOnInit has just asked.
   */
  private readonly registrationScopeWatcher = effect(() => {
    const key =
      this.hospitalId() +
      '|' +
      this.roleContext.hasAnyActiveRole([...CHART_ROLES.checkRegistrationHere]);
    const previous = this.watchedRegistrationKey;
    this.watchedRegistrationKey = key;
    if (previous === undefined || previous === key) return;
    untracked(() => this.loadRegistrationHere());
  });

  private watchedRegistrationKey: string | undefined = undefined;

  /** QA D527: an allergy recorded at another hospital is edited there, not here. */
  canChangeAllergy(row: { hospitalId?: string }): boolean {
    return this.canEditAllergies() && !this.isForeignRow(row);
  }

  /**
   * The first tab this role actually renders. The old two-step fallback
   * (allergies → problems → updates) could land a role on a tab it cannot
   * see, which draws an empty chart with every tab hidden; the list below is
   * the tab order in the template, so the default is always the leftmost tab
   * on screen.
   */
  private firstVisibleSection(): ChartSection {
    if (this.canViewAllergies()) return 'allergies';
    if (this.canViewProblems()) return 'problems';
    if (this.canViewUpdates()) return 'updates';
    if (this.canViewLabs()) return 'labs';
    return 'timeline';
  }

  ngOnChanges(changes: SimpleChanges): void {
    const token = changes['refreshToken'];
    if (!token || token.firstChange) return;
    this.refreshAfterAccessChange();
  }

  /**
   * The scope EVERY read and write on this chart works in.
   *
   * The PRIMARY assignment, and deliberately NOT `labHospitalId()`.
   *
   * Pointing it at the effective scope was tried in #731 and backed out: an
   * account in global view then sent no hospital at all on allergies,
   * problems and updates, and all three of those backends refuse a null scope
   * outright (`BusinessException("Hospital context is required")`), so three
   * sections that used to work started answering 400. Aligning them means
   * giving those sections their own unscoped empty states, which is a change
   * to them, not a one-line substitution made from the labs section.
   *
   * It can still return `''`, for a session that holds no hospital anywhere.
   * What each caller does with that follows its DTO, not a blanket rule:
   *
   *  - the READS pass `|| undefined`, so the param is simply omitted;
   *  - the ALLERGY write does too, because `PatientAllergyRequestDTO` marks
   *    the field nullable and defaults to the authenticated hospital;
   *  - the DIAGNOSIS and CHART-UPDATE writes send it as-is, and must:
   *    both DTOs mark `hospitalId` `@NotNull` behind a `@Valid` body, so
   *    omitting it is rejected by bean validation before
   *    `resolveHospitalScope` is ever reached. Those two forms fail for a
   *    truly unscoped account either way, and the fix is a scope, not a
   *    serialization trick.
   *
   * Unscoped chart reads remain available; writes and local-row actions require a selected hospital.
   */
  private hospitalId(): string {
    return this.roleContext.effectiveHospitalIdForRequest() ?? '';
  }

  /**
   * The scope the LAB reads work in — exactly what the auth interceptor will
   * send as `X-Hospital-Id`, or null when it will send none.
   *
   * The two blocks resolve their hospital differently: the results read sends
   * an explicit `hospitalId` query param, the orders read carries only the
   * header. They must therefore agree on one value or they will draw two
   * hospitals' rows under one heading. `activeHospitalId` is not that value —
   * `effectiveHospitalIdForRequest` branches on the HELD roles while
   * `hasAnyActiveRole` compares the ACTIVE one, so an account holding
   * ROLE_SUPER_ADMIN alongside a clinical role, acting as the clinical role
   * with the chip pinned elsewhere, passes the chart gate and gets the two
   * reads on two different hospitals.
   *
   * NULL IS RETURNED AS NULL. Substituting a fallback in global
   * view pinned the results read to one hospital's readable set
   * (`ControllerAuthUtils.resolveHospitalScope` honours a requested id for a
   * super-admin holder) while the orders read, carrying no header, stayed
   * cross-tenant — the exact divergence this exists to stop. Unscoped, both
   * reads are unscoped together and the backend resolves.
   */
  private labHospitalId(): string | null {
    // No fallback. `AuthService.getHospitalId()` now returns
    // `effectiveHospitalIdForRequest()` verbatim and `activeHospitalId` is
    // what that computed returns on the non-super-admin branch, so every
    // fallback resolves to the same null — a super-admin in global view and
    // an account with no active assignment alike. Writing one anyway made
    // this method look as if it could disagree with the header.
    return this.roleContext.effectiveHospitalIdForRequest();
  }

  /**
   * The labs section needs a hospital scope, and REFUSES to read without one.
   *
   * With no scope the client sends neither `hospitalId` nor `X-Hospital-Id`;
   * `ControllerAuthUtils.resolveHospitalScope` then hands
   * `PatientLabResultServiceImpl.getLabResults` a null. That used to fall
   * through to a patient-only query — every tenant's rows, bypassing
   * `RecordAccessPolicy.readableHospitalIds` — and to skip
   * `reachRecorder.recordReach` entirely, because that is guarded on a
   * non-null hospital. The service now refuses a staff read with no scope
   * (404 `patient.notFound`), and the patient-only finder no longer exists.
   * `/lab-orders` read with no predicate at all as well. So
   * an account HOLDING ROLE_SUPER_ADMIN and acting as its inherited clinical
   * role (the chart gate asks `hasAnyActiveRole`, which passes) could read a
   * patient's labs across every hospital with no cross-hospital reach row,
   * while every other read on the same chart is accounted.
   *
   * Rather than account for it from the client, the section declines to read
   * and says so. It names no control: there is no hospital selector on this
   * route — see the template comment on that branch.
   */
  readonly labsScoped = this.roleContext.hasHospitalScope;

  /**
   * The cache key for the labs section. A UUID can never be the sentinel, so
   * global view and "pinned to my own hospital" are distinguishable — they
   * are the same string under `activeHospitalId`, which is how a chip toggle
   * between them left cross-tenant orders on screen and re-read nothing.
   */
  private labsScopeKey(): string {
    return this.labHospitalId() ?? UNSCOPED_KEY;
  }

  /**
   * E9 #61 provenance for a LAB row: compared against the scope the rows were
   * FETCHED under, not `hospitalId()`. Using the primary assignment flagged
   * every row of a chip-pinned hospital as foreign and rendered a genuinely
   * foreign one as local — the marker inverted. With no scope at all (global
   * view) nothing is foreign, because there is no acting hospital for a row
   * to be foreign to.
   */
  isForeignLabRow(row: { hospitalId?: string }): boolean {
    // `labsLoadedFor`, not a live re-derivation: the rows on screen were
    // fetched under THAT scope, and comparing them to whatever the chip says
    // now is only correct because the watcher happens to clear them in the
    // same pass. Reading the stored key makes the invariant structural — a
    // row can never be compared against a scope it was not fetched under,
    // which is what inverted the marker before. The key is either null or a
    // real hospital id: `loadLabs()` returns before writing it when unscoped,
    // so the sentinel never reaches this comparison.
    const scope = this.labsLoadedFor();
    return !!row.hospitalId && !!scope && row.hospitalId !== scope;
  }

  setSection(section: ChartSection): void {
    this.section.set(section);
    this.loadCurrentSection();
  }

  private loadCurrentSection(): void {
    switch (this.section()) {
      case 'allergies':
        if (this.canViewAllergies() && this.allergies().length === 0) this.loadAllergies();
        break;
      case 'problems':
        if (this.canViewProblems() && this.problems().length === 0) this.loadProblems();
        break;
      case 'updates':
        if (this.canViewUpdates() && this.updates().length === 0) this.loadUpdates();
        break;
      case 'labs':
        if (this.canViewLabs()) this.loadStaleLabs();
        break;
      case 'timeline':
        // Timeline requires an access reason first — prompt instead of loading.
        if (this.canViewTimeline() && !this.timeline()) this.openTimelineReason();
        break;
    }
  }

  /* ── Allergies ── */

  loadAllergies(): void {
    this.allergiesLoading.set(true);
    this.patientService.listAllergies(this.patientId, this.hospitalId() || undefined).subscribe({
      next: (result) => {
        this.allergies.set(result?.items ?? []);
        this.allergiesWithheld.set(result?.withheld ?? false);
        this.allergiesLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('CHART.ALLERGIES_LOAD_ERROR'));
        this.allergiesLoading.set(false);
      },
    });
  }

  emptyAllergyForm(): PatientAllergyRequest {
    return {
      allergenDisplay: '',
      category: '',
      severity: 'UNKNOWN',
      verificationStatus: 'UNCONFIRMED',
      reaction: '',
      reactionNotes: '',
      onsetDate: undefined,
      active: true,
    };
  }

  openAddAllergy(): void {
    this.allergyForm = this.emptyAllergyForm();
    this.editedAllergyCounts = false;
    this.allergyStatusReason = '';
    this.editedAllergyInactive = false;
    this.allergyReactivate = false;
    this.editingAllergyId.set(null);
    this.showAllergyModal.set(true);
  }

  openEditAllergy(a: PatientAllergy): void {
    this.allergyForm = {
      allergenDisplay: a.allergenDisplay,
      allergenCode: a.allergenCode,
      category: a.category ?? '',
      severity: (a.severity as AllergySeverity) ?? 'UNKNOWN',
      verificationStatus: (a.verificationStatus as AllergyVerificationStatus) ?? 'UNCONFIRMED',
      reaction: a.reaction ?? '',
      reactionNotes: a.reactionNotes ?? '',
      onsetDate: a.onsetDate ?? undefined,
      active: a.active ?? true,
    };
    this.editedAllergyCounts = a.active !== false && a.countsAsCurrent !== false;
    this.allergyStatusReason = '';
    this.editedAllergyInactive = a.active === false;
    this.allergyReactivate = false;
    this.editingAllergyId.set(a.id);
    this.showAllergyModal.set(true);
  }

  closeAllergyModal(): void {
    this.showAllergyModal.set(false);
  }

  /**
   * QA r117 (RT-N): marking a current allergy refuted or entered in error ends its alerts, so it
   * is a deactivation: the dialog asks for the reason the server requires.
   */
  allergyNeedsStatusReason(): boolean {
    const status = this.allergyForm.verificationStatus;
    return (
      !!this.editingAllergyId() &&
      this.editedAllergyCounts &&
      (status === 'REFUTED' || status === 'ENTERED_IN_ERROR')
    );
  }

  submitAllergy(): void {
    refuseFields(
      this.host.nativeElement,
      [],
      ['allergy-name', 'allergy-status-reason', 'allergy-verification'],
    );
    if (!this.hospitalId()) return;
    const stopsCounting = this.allergyNeedsStatusReason();
    // Review of #1833: an inactive allergy is reactivated only by the box, and only under a
    // status that counts; otherwise it would be active and still raise no alert.
    const reactivates = this.editedAllergyInactive && this.allergyReactivate;
    const status = this.allergyForm.verificationStatus;
    if (reactivates && (status === 'REFUTED' || status === 'ENTERED_IN_ERROR')) {
      const message = this.translate.instant('CHART.ALLERGY_REACTIVATE_NEEDS_STATUS');
      refuseFields(
        this.host.nativeElement,
        ['allergy-verification'],
        ['allergy-verification'],
        message,
      );
      this.toast.error(message);
      return;
    }
    if (stopsCounting && !this.allergyStatusReason.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['allergy-status-reason'],
        ['allergy-status-reason'],
        this.translate.instant('CHART.REASON_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CHART.REASON_REQUIRED'));
      return;
    }
    if (!this.allergyForm.allergenDisplay.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['allergy-name'],
        ['allergy-name'],
        this.translate.instant('CHART.ALLERGEN_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CHART.ALLERGEN_REQUIRED'));
      return;
    }
    this.allergySaving.set(true);
    const req: PatientAllergyRequest = {
      ...this.allergyForm,
      hospitalId: this.hospitalId() || undefined,
      onsetDate: this.allergyForm.onsetDate || undefined,
      reason: stopsCounting ? this.allergyStatusReason.trim() : undefined,
      active: this.editedAllergyInactive ? reactivates : this.allergyForm.active,
      reactivate: reactivates ? true : undefined,
    };
    const id = this.editingAllergyId();
    const op = id
      ? this.patientService.updateAllergy(this.patientId, id, req)
      : this.patientService.addAllergy(this.patientId, req);
    op.subscribe({
      next: () => {
        let done = id ? 'CHART.ALLERGY_UPDATED' : 'CHART.ALLERGY_ADDED';
        if (stopsCounting) done = 'CHART.ALLERGY_DEACTIVATED';
        if (reactivates) done = 'CHART.ALLERGY_REACTIVATED';
        this.toast.success(this.translate.instant(done));
        this.allergySaving.set(false);
        this.closeAllergyModal();
        this.loadAllergies();
      },
      error: (err: unknown) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('CHART.ALLERGY_SAVE_ERROR'));
        this.allergySaving.set(false);
        // Review of #1833: the server refused the edit over the row's active state: someone
        // deactivated or reactivated it while this dialog was open. The dialog shows a state
        // that is no longer true, so it closes and the list is read again.
        const refused = (err as { error?: { field?: unknown } } | null)?.error?.field;
        if (id && refused === 'active') {
          this.closeAllergyModal();
          this.loadAllergies();
        }
      },
    });
  }

  openDeactivateAllergy(a: PatientAllergy): void {
    this.deactivatingAllergy.set(a);
    this.deactivateReason = '';
    this.showAllergyDeactivate.set(true);
  }

  closeDeactivateAllergy(): void {
    this.showAllergyDeactivate.set(false);
    this.deactivatingAllergy.set(null);
  }

  submitDeactivateAllergy(): void {
    refuseFields(this.host.nativeElement, [], ['deactivate-reason']);
    if (!this.hospitalId()) return;
    const target = this.deactivatingAllergy();
    if (!target || !this.deactivateReason.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['deactivate-reason'],
        ['deactivate-reason'],
        this.translate.instant('CHART.REASON_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CHART.REASON_REQUIRED'));
      return;
    }
    this.patientService
      .deactivateAllergy(this.patientId, target.id, this.deactivateReason.trim())
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('CHART.ALLERGY_DEACTIVATED'));
          this.closeDeactivateAllergy();
          this.loadAllergies();
        },
        error: (err: unknown) =>
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('CHART.ALLERGY_SAVE_ERROR'),
          ),
      });
  }

  /* ── Problems ── */

  loadProblems(): void {
    this.problemsLoading.set(true);
    this.patientService
      .listDiagnoses(this.patientId, {
        hospitalId: this.hospitalId() || undefined,
        includeHistorical: this.includeHistorical(),
      })
      .subscribe({
        next: (result) => {
          this.problems.set(result?.items ?? []);
          this.problemsWithheld.set(result?.withheld ?? false);
          this.problemsLoading.set(false);
        },
        error: () => {
          this.toast.error(this.translate.instant('CHART.PROBLEMS_LOAD_ERROR'));
          this.problemsLoading.set(false);
        },
      });
  }

  toggleHistorical(): void {
    this.includeHistorical.update((v) => !v);
    this.loadProblems();
  }

  emptyProblemForm(): PatientDiagnosisRequest {
    return {
      hospitalId: '',
      problemDisplay: '',
      problemCode: '',
      icdVersion: 'ICD-10',
      status: 'ACTIVE',
      severity: 'UNKNOWN',
      onsetDate: undefined,
      notes: '',
      chronic: false,
      sensitivityCategory: null,
    };
  }

  openAddProblem(): void {
    this.problemForm = this.emptyProblemForm();
    this.editingProblemId.set(null);
    this.showProblemModal.set(true);
  }

  openEditProblem(p: PatientProblem): void {
    this.problemForm = {
      hospitalId: p.hospitalId ?? '',
      problemDisplay: p.problemDisplay,
      problemCode: p.problemCode ?? '',
      icdVersion: p.icdVersion ?? 'ICD-10',
      status: (p.status as ProblemStatus) ?? 'ACTIVE',
      severity: (p.severity as ProblemSeverity) ?? 'UNKNOWN',
      onsetDate: p.onsetDate ?? undefined,
      notes: p.notes ?? '',
      chronic: p.chronic ?? false,
    };
    this.editingProblemId.set(p.id);
    this.showProblemModal.set(true);
  }

  closeProblemModal(): void {
    this.showProblemModal.set(false);
  }

  submitProblem(): void {
    refuseFields(this.host.nativeElement, [], ['problem-name']);
    if (!this.hospitalId()) return;
    if (!this.problemForm.problemDisplay.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['problem-name'],
        ['problem-name'],
        this.translate.instant('CHART.PROBLEM_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CHART.PROBLEM_REQUIRED'));
      return;
    }
    this.problemSaving.set(true);
    const req: PatientDiagnosisRequest = {
      ...this.problemForm,
      hospitalId: this.hospitalId(),
      onsetDate: this.problemForm.onsetDate || undefined,
    };
    const id = this.editingProblemId();
    const op = id
      ? this.patientService.updateDiagnosis(this.patientId, id, req)
      : this.patientService.addDiagnosis(this.patientId, req);
    op.subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant(id ? 'CHART.PROBLEM_UPDATED' : 'CHART.PROBLEM_ADDED'),
        );
        this.problemSaving.set(false);
        this.closeProblemModal();
        this.loadProblems();
      },
      error: (err: unknown) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('CHART.PROBLEM_SAVE_ERROR'));
        this.problemSaving.set(false);
      },
    });
  }

  openDeleteProblem(p: PatientProblem): void {
    this.deletingProblem.set(p);
    this.problemDeleteReason = '';
    this.showProblemDelete.set(true);
  }

  closeDeleteProblem(): void {
    this.showProblemDelete.set(false);
    this.deletingProblem.set(null);
  }

  submitDeleteProblem(): void {
    refuseFields(this.host.nativeElement, [], ['problem-delete-reason']);
    if (!this.hospitalId()) return;
    const target = this.deletingProblem();
    if (!target || !this.problemDeleteReason.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['problem-delete-reason'],
        ['problem-delete-reason'],
        this.translate.instant('CHART.REASON_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CHART.REASON_REQUIRED'));
      return;
    }
    this.patientService
      .deleteDiagnosis(this.patientId, target.id, this.problemDeleteReason.trim())
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('CHART.PROBLEM_DELETED'));
          this.closeDeleteProblem();
          this.loadProblems();
        },
        error: (err: unknown) =>
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('CHART.PROBLEM_SAVE_ERROR'),
          ),
      });
  }

  /* ── Problem sensitivity (QA D2730) ── */

  openProblemSensitivity(p: PatientProblem): void {
    this.problemTagChoice.set(p.sensitivityCategory ?? null);
    this.taggingProblem.set(p);
  }

  closeProblemSensitivity(): void {
    this.taggingProblem.set(null);
  }

  submitProblemSensitivity(): void {
    const target = this.taggingProblem();
    if (!target || !this.canTagProblems()) return;
    this.problemTagSaving.set(true);
    this.patientService
      .setDiagnosisSensitivity(this.patientId, target.id, this.problemTagChoice())
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('SENSITIVITY_TAG.SAVED'));
          this.problemTagSaving.set(false);
          this.closeProblemSensitivity();
          this.loadProblems();
        },
        error: (err: unknown) => {
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('SENSITIVITY_TAG.SAVE_FAILED'),
          );
          this.problemTagSaving.set(false);
        },
      });
  }

  /* ── Chart updates ── */

  loadUpdates(): void {
    this.updatesLoading.set(true);
    // QA D1347: every version (all pages), not the 20 newest.
    this.allChartUpdates(this.hospitalId() || undefined).subscribe({
      next: (result) => {
        this.updates.set(result?.items ?? []);
        this.updatesWithheld.set(result?.withheld ?? false);
        this.updatesLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('CHART.UPDATES_LOAD_ERROR'));
        this.updatesLoading.set(false);
      },
    });
  }

  /** Every chart update (all pages), withheld when any page says so (QA D1347). */
  private allChartUpdates(hospitalId?: string): Observable<WithheldResult<ChartUpdate[]>> {
    return defer(() => {
      let withheld = false;
      return allRows((page, size) =>
        this.patientService.listChartUpdates(this.patientId, { hospitalId, page, size }).pipe(
          map((res) => {
            withheld = withheld || res.withheld;
            return res.items as PageSlice<ChartUpdate>;
          }),
        ),
      ).pipe(map((items) => ({ items, withheld })));
    });
  }

  toggleUpdate(update: ChartUpdate): void {
    this.expandedUpdateId.update((current) => (current === update.id ? null : update.id));
  }

  emptyUpdateForm(): ChartUpdateRequest {
    return { hospitalId: '', updateReason: '', summary: '', notifyCareTeam: false, sections: [] };
  }

  openCreateUpdate(): void {
    this.updateForm = this.emptyUpdateForm();
    this.showUpdateModal.set(true);
  }

  closeUpdateModal(): void {
    this.showUpdateModal.set(false);
  }

  addUpdateSection(): void {
    this.updateForm.sections!.push({ sectionType: 'NOTE', display: '', narrative: '' });
  }

  removeUpdateSection(index: number): void {
    this.updateForm.sections!.splice(index, 1);
  }

  submitUpdate(): void {
    refuseFields(this.host.nativeElement, [], ['update-reason']);
    if (!this.hospitalId()) return;
    if (!this.updateForm.updateReason.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['update-reason'],
        ['update-reason'],
        this.translate.instant('CHART.UPDATE_REASON_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CHART.UPDATE_REASON_REQUIRED'));
      return;
    }
    const requestedNotice = this.updateForm.notifyCareTeam;
    this.updateSaving.set(true);
    this.patientService
      .createChartUpdate(this.patientId, { ...this.updateForm, hospitalId: this.hospitalId() })
      .subscribe({
        next: (created) => {
          if (requestedNotice && !created?.notifyCareTeam)
            this.toast.warning(this.translate.instant('CHART.UPDATE_NO_RECIPIENT'));
          else this.toast.success(this.translate.instant('CHART.UPDATE_CREATED'));
          this.updateSaving.set(false);
          this.closeUpdateModal();
          this.loadUpdates();
        },
        error: (err: unknown) => {
          this.toast.error(refusalReason(err) ?? this.translate.instant('CHART.UPDATE_SAVE_ERROR'));
          this.updateSaving.set(false);
        },
      });
  }

  /* ── Labs (B6) ── */

  /**
   * Both lab reads, each guarded by its own role gate so a role that may read
   * one and not the other never fires a request it is certain to be refused.
   */
  /**
   * What a visit to the Labs tab reads.
   *
   * Two reasons to read: the scope moved — in which case everything is stale
   * together — or a block has nothing on screen and nothing wrong. The second
   * is what the other three sections have always done: a result released
   * while the chart is open must not sit behind a cached "no results". It
   * costs a re-read per visit only for a block that is genuinely empty, and a
   * FAILED block is not re-read at all — it keeps its error card and its
   * Retry rather than being retried silently on every visit.
   */
  private loadStaleLabs(): void {
    if (!this.labsScoped()) return;
    if (this.labsLoadedFor() !== this.labsScopeKey()) {
      this.loadLabs();
      return;
    }
    if (this.canViewLabResults() && this.labResultsStale()) this.fetchLabResults();
    if (this.canViewLabOrders() && this.labOrdersStale()) this.fetchLabOrders();
  }

  loadLabs(): void {
    if (!this.labsScoped()) return;
    this.labsLoadedFor.set(this.labsScopeKey());
    if (this.canViewLabResults()) this.fetchLabResults();
    if (this.canViewLabOrders()) this.fetchLabOrders();
  }

  /**
   * Each block's Retry re-reads ONLY that block — one shared retry re-fired
   * both, so retrying a failed results read replaced the orders table the
   * clinician was reading with a spinner and re-fetched it for nothing.
   *
   * Unless the scope moved while the block was in its error state. Then the
   * two blocks would end up holding two different hospitals' rows under one
   * heading, so the whole section re-reads instead.
   */
  loadLabResults(): void {
    if (this.labsLoadedFor() !== this.labsScopeKey()) {
      this.loadLabs();
      return;
    }
    this.fetchLabResults();
  }

  /** As loadLabResults, for the orders block. */
  loadLabOrders(): void {
    if (this.labsLoadedFor() !== this.labsScopeKey()) {
      this.loadLabs();
      return;
    }
    this.fetchLabOrders();
  }

  private fetchLabResults(): void {
    const request = ++this.labResultsRequest;
    const isCurrent = (): boolean => request === this.labResultsRequest;
    this.labResultsLoading.set(true);
    this.labResultsError.set(false);
    this.patientService
      .listLabResults(this.patientId, {
        hospitalId: this.labHospitalId() ?? undefined,
        limit: LAB_PAGE_SIZE,
      })
      .subscribe({
        next: (result) => {
          if (!isCurrent()) return;
          this.labResults.set(result?.items ?? []);
          this.labResultsWithheld.set(result?.withheld ?? false);
          this.labResultsLoading.set(false);
        },
        error: () => {
          // An explicit error state, not an empty list: a 403 or an outage
          // rendered as "no labs" is how a released result reaches nobody.
          if (!isCurrent()) return;
          this.labResultsError.set(true);
          this.labResultsLoading.set(false);
        },
      });
  }

  private fetchLabOrders(): void {
    const request = ++this.labOrdersRequest;
    const isCurrent = (): boolean => request === this.labOrdersRequest;
    this.labOrdersLoading.set(true);
    this.labOrdersError.set(false);
    this.labService.listOrders({ patientId: this.patientId, size: LAB_PAGE_SIZE }).subscribe({
      next: (list) => {
        if (!isCurrent()) return;
        this.labOrders.set(list ?? []);
        this.labOrdersLoading.set(false);
      },
      error: () => {
        if (!isCurrent()) return;
        this.labOrdersError.set(true);
        this.labOrdersLoading.set(false);
      },
    });
  }

  /**
   * A row the laboratory has not released. It is rendered as pending with no
   * value and no normal/abnormal colouring: the staff path DOES return the
   * preliminary value an analyzer posted, and showing it next to released
   * rows — or worse, showing a released-looking row with a blank value — is
   * the defect that shipped once on the patient portal.
   */
  isPendingResult(result: PatientLabResult): boolean {
    return !result.released;
  }

  /**
   * A released row no configured range could grade (every range is in another
   * unit) and that carries no abnormal flag of its own. Its NORMAL status means
   * only "nothing flagged", so it reads "not graded: units differ", never
   * "Normal". A row the analyser flagged keeps that flag.
   */
  isUngradedResult(result: PatientLabResult): boolean {
    const status = result.status ?? 'NORMAL';
    return (
      (result.unitMismatch === true || result.gradeUnknown === true) &&
      (status === 'NORMAL' || status === 'UNKNOWN')
    );
  }

  /** Colour class for a RELEASED row only; a pending row gets none. */
  labStatusClass(result: PatientLabResult): string {
    if (this.isPendingResult(result)) return 'lab-badge lab-pending';
    if (this.isUngradedResult(result)) return 'lab-badge lab-ungraded';
    switch (result.status) {
      case 'CRITICAL':
        return 'lab-badge lab-critical';
      case 'ABNORMAL':
      case 'ABNORMAL_HIGH':
      case 'ABNORMAL_LOW':
        return 'lab-badge lab-abnormal';
      case 'NORMAL':
        return 'lab-badge lab-normal';
      case 'UNKNOWN':
        // D31: released, but no range applied and no flag was recorded.
        return 'lab-badge lab-ungraded';
      default:
        return 'lab-badge';
    }
  }

  /**
   * i18n key for a result status. A pending row always reads PENDING whatever
   * grading the payload carried, so a preliminary NORMAL can never be read as
   * a released normal result.
   */
  labStatusKey(result: PatientLabResult): string {
    if (this.isPendingResult(result)) return 'CHART.LAB_STATUS_PENDING';
    if (this.isUngradedResult(result)) {
      // QA D1394: a comparator that settles no grade is not a question of units.
      return result.gradeUnknown === true && result.unitMismatch !== true
        ? 'CHART.LAB_STATUS_GRADE_UNKNOWN'
        : 'CHART.LAB_STATUS_NOT_GRADED_UNITS';
    }
    switch (result.status) {
      case 'NORMAL':
      case 'ABNORMAL':
      case 'ABNORMAL_HIGH':
      case 'ABNORMAL_LOW':
      case 'CRITICAL':
      case 'PENDING':
        return 'CHART.LAB_STATUS_' + result.status;
      case 'UNKNOWN':
        return 'CHART.LAB_STATUS_NOT_INTERPRETED';
      // QA D240: a released non-numeric answer ("Positif").
      case 'QUALITATIVE':
        return 'CHART.LAB_STATUS_QUALITATIVE';
      default:
        return 'CHART.LAB_STATUS_UNKNOWN';
    }
  }

  /* ── Timeline ── */

  openTimelineReason(): void {
    this.timelineReason = '';
    this.showTimelineReason.set(true);
  }

  closeTimelineReason(): void {
    this.showTimelineReason.set(false);
  }

  submitTimelineReason(): void {
    refuseFields(this.host.nativeElement, [], ['timeline-reason']);
    if (!this.timelineReason.trim()) {
      refuseFields(
        this.host.nativeElement,
        ['timeline-reason'],
        ['timeline-reason'],
        this.translate.instant('CHART.REASON_REQUIRED'),
      );
      this.toast.error(this.translate.instant('CHART.REASON_REQUIRED'));
      return;
    }
    this.showTimelineReason.set(false);
    this.loadTimeline(this.timelineReason.trim());
  }

  /** QA D1380: another page of the timeline, read with the reason already stated. */
  loadTimelinePage(page: number): void {
    const reason = this.timeline()?.accessReason?.trim();
    if (reason) this.loadTimeline(reason, page);
  }

  private loadTimeline(reason: string, page = 0): void {
    this.timelineLoading.set(true);
    this.patientService.getDoctorTimeline(this.patientId, reason, page).subscribe({
      next: (timeline) => {
        this.timeline.set(timeline);
        this.timelineLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('CHART.TIMELINE_LOAD_ERROR'));
        this.timelineLoading.set(false);
      },
    });
  }

  /**
   * E9 #64 — a break-the-glass session was declared or ended, so what this
   * chart may show has changed. The timeline already holds a stated reason
   * and re-reads with it; the cached sections are dropped so each re-reads
   * when next shown, and the one on screen re-reads now.
   */
  private refreshAfterAccessChange(): void {
    const reason = this.timelineReason.trim();
    if (this.timeline() && reason) this.loadTimeline(reason);
    this.allergies.set([]);
    this.problems.set([]);
    this.updates.set([]);
    this.labResults.set([]);
    this.labOrders.set([]);
    this.labsLoadedFor.set(null);
    this.labResultsError.set(false);
    this.labOrdersError.set(false);
    this.loadRegistrationHere();
    if (this.section() !== 'timeline') this.loadCurrentSection();
  }

  timelineIcon(category: string): string {
    switch (category) {
      case 'ENCOUNTER':
        return 'stethoscope';
      case 'PRESCRIPTION':
        return 'medication';
      case 'LAB_RESULT':
        return 'science';
      case 'LAB_ORDER':
        return 'biotech';
      case 'ALLERGY':
        return 'warning';
      case 'DIAGNOSIS':
        return 'diagnosis';
      case 'IMAGING':
        return 'radiology';
      case 'NOTE':
        return 'description';
      case 'REFERRAL':
        return 'forward_to_inbox';
      // QA D959 (round 18): surgical history had no icon of its own.
      case 'PROCEDURE':
        return 'medical_services';
      // QA D959 (round 17): the visit's other documents.
      case 'TREATMENT_PLAN':
        return 'assignment';
      case 'CONSULTATION':
        return 'group';
      case 'DISCHARGE_SUMMARY':
        return 'logout';
      case 'DOCUMENT':
        return 'verified';
      // QA D959 (round 18): transfusions, procedure orders, OB/GYN referrals,
      // nursing notes, vaccinations and deliveries.
      case 'TRANSFUSION':
        return 'bloodtype';
      case 'PROCEDURE_ORDER':
        return 'healing';
      case 'OBGYN_REFERRAL':
        return 'pregnant_woman';
      case 'NURSING_NOTE':
        return 'clinical_notes';
      case 'IMMUNIZATION':
        return 'vaccines';
      case 'DELIVERY':
        return 'child_care';
      case 'DEATH':
        return 'deceased';
      case 'MICRO_CULTURE':
        return 'microbiology';
      default:
        return 'event_note';
    }
  }

  /**
   * QA D996: what kind of row it is. A visit reads its own type
   * ("Hospitalisation", "Urgence") instead of "Consultation" for every one.
   */
  timelineKind(e: TimelineEntry): { domain: string; value: string } {
    const type = e.category === 'ENCOUNTER' ? e.metadata?.['encounterType'] : null;
    return typeof type === 'string' && type
      ? { domain: 'encounterType', value: type }
      : { domain: 'timelineCategory', value: e.category };
  }

  /**
   * E8 #50 — provenance a clinician reads without clicking.
   *
   * The hospital name is rendered for every row, local ones included: a badge
   * that appears only on foreign rows makes "no badge" ambiguous between "my
   * hospital" and "provenance missing", which is exactly the doubt this is
   * meant to remove.
   */
  entryHospital(entry: TimelineEntry): string | null {
    return entry.metadata?.sourceHospitalName ?? null;
  }

  /**
   * QA D1113: a dose transcribed from a vaccination card or another
   * facility's record names the hospital that RECORDED it; the server sends
   * no source hospital for it, because it was not given there.
   */
  entryRecordedAt(entry: TimelineEntry): string | null {
    const recordedAt = entry.metadata?.['recordedAtHospitalName'];
    return entry.metadata?.['transcribed'] === true && typeof recordedAt === 'string' && recordedAt
      ? recordedAt
      : null;
  }

  /** Attending, prescriber, or the clinician who ORDERED the result. */
  entryClinician(entry: TimelineEntry): string | null {
    return entry.metadata?.clinician ?? null;
  }

  isForeignEntry(entry: TimelineEntry): boolean {
    return entry.metadata?.foreign === true;
  }

  /**
   * E9 #61 — provenance on the allergies, problems and updates rows, the way
   * the timeline already shows it: the hospital name on every row, and a row
   * from another hospital marked structurally. The comparison is on the id,
   * never the name; a row with no hospital id is local, not foreign.
   */
  isForeignRow(row: { hospitalId?: string }): boolean {
    const mine = this.hospitalId();
    return !!row.hospitalId && !!mine && row.hospitalId !== mine;
  }

  severityClass(severity?: string): string {
    switch (severity) {
      case 'LIFE_THREATENING':
      case 'SEVERE':
        return 'sev-badge sev-high';
      case 'MODERATE':
        return 'sev-badge sev-mid';
      case 'MILD':
        return 'sev-badge sev-low';
      default:
        return 'sev-badge';
    }
  }

  problemStatusClass(status?: string): string {
    switch (status) {
      case 'ACTIVE':
      case 'RECURRENCE':
        return 'status-badge status-active-problem';
      case 'RESOLVED':
        return 'status-badge status-resolved';
      default:
        return 'status-badge';
    }
  }
}
