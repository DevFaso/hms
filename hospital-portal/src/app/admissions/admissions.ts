import { hospitalDateTimeInput, hospitalDateTimeToServer } from '../shared/hospital-wall-time';
import { RevealOnArrivalDirective } from '../shared/a11y/reveal-on-arrival.directive';
import { usableHospitalTimeZone } from '../shared/hospital-time-zone.service';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { PersonNamePipe } from '../shared/pipes/person-name.pipe';
import { PluralKeyPipe } from '../shared/pipes/plural-key.pipe';
import { textMatches, rankPeopleByName } from '../shared/person-search';
import { HttpErrorResponse } from '@angular/common/http';
import {
  Component,
  computed,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';
import { CommonModule, DOCUMENT } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { Subject, of } from 'rxjs';
import { catchError, debounceTime, distinctUntilChanged, switchMap } from 'rxjs/operators';
import {
  AdmissionService,
  AdmissionResponse,
  AdmissionRequest,
  AdmissionUpdateRequest,
  AdmissionType,
  AdmissionStatus,
  AcuityLevel,
  StayLeftInLabour,
} from '../services/admission.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { StaffService, StaffResponse, isPhysician } from '../services/staff.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import { DepartmentLookupService, DepartmentOption } from '../services/department-lookup.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { HospitalScopeUrlService } from '../core/hospital-scope-url.service';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { OrderSetPickerComponent } from './order-set-picker/order-set-picker.component';
import { AuthService } from '../auth/auth.service';
import { ActionKey, actionRoles } from '../core/action-permissions';
import {
  appliedOrderCount,
  appliedResultKey,
  AppliedOrderSetSummary,
} from '../services/order-set.service';
import { HospitalScopeChipComponent } from '../shared/hospital-scope-chip/hospital-scope-chip.component';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { fromServerDateTime, serverInstant } from '../shared/date-utils';
import { BedService, BedResponse } from '../services/bed.service';
import { DischargeService, DischargeSummary } from '../services/discharge.service';
import { DischargeOpenAlertsComponent } from '../shared/discharge-open-alerts/discharge-open-alerts.component';
import { PrescriptionService, PrescriptionResponse } from '../services/prescription.service';
import { PatientSublinePipe } from '../shared/patient-picker/patient-subline';
import { BackdropCloseDirective } from '../shared/a11y/backdrop-close.directive';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { labelledRefusalReason, refusalReason } from '../shared/refusal-reason';
import { refuseFields } from '../shared/forms/invalid-fields';
import { ListEscapeDirective } from '../shared/a11y/list-escape.directive';
import {
  MIDWIFE_ONLY_ROLES,
  WARD_WIDE_BED_ROLES,
  bedsAMidwifeAssigns,
} from '../shared/midwife-beds';
import { RuleStatusComponent } from '../shared/rule-status/rule-status.component';

import { DateFieldDirective } from '../shared/forms/date-field.directive';
import { refuseInvalidDates } from '../shared/forms/date-submit-guard';
import { LocalDayService } from '../shared/local-day.service';
import { DateTimeFieldComponent } from '../shared/forms/date-time-field.component';
/** The bed-release reason's field (QA D1100), marked when it is refused. */
const UNASSIGN_REASON_ID = 'admission-unassign-bed-reason';
/** QA D1381: the stay's cancellation reason (server key `reason`). */
const CANCEL_REASON_ID = 'admission-cancel-reason';

interface OrderSetPickerCtx {
  hospitalId: string;
  admissionId: string;
  encounterId: string;
  orderingStaffId: string;
}

/** QA D603: the stay statuses that may still be cancelled (mirrors AdmissionServiceImpl). */
const CANCELLABLE_STATUSES = new Set<string>(['PENDING', 'ACTIVE', 'ON_LEAVE']);

/** QA R117 RT-F-02: the admission form's fields a validation refusal names, each with its label. */
const ADMISSION_FIELD_LABELS: Readonly<Record<string, string>> = {
  admissionDateTime: 'ADMISSIONS.ADMIT_DATE',
  chiefComplaint: 'ADMISSIONS.CHIEF_COMPLAINT',
  roomBed: 'ADMISSIONS.ROOM_BED',
};

/**
 * QA R117 RT-F-02: how far ahead of the server's clock an admission time may be, as the server allows
 * (NotInClinicalFutureValidator.CLOCK_SKEW, 10 minutes).
 */
const ADMISSION_CLOCK_TOLERANCE_MS = 10 * 60_000;

/** QA D1428: a stay still open (AdmissionStatus.OPEN on the server). */
const OPEN_STATUSES: ReadonlySet<string> = new Set([
  'PENDING',
  'ACTIVE',
  'ON_LEAVE',
  'AWAITING_DISCHARGE',
]);

@Component({
  selector: 'app-admissions',
  standalone: true,
  imports: [
    RevealOnArrivalDirective,
    DateTimeFieldComponent,
    DateFieldDirective,
    DateTimePipe,
    RuleStatusComponent,
    ListEscapeDirective,
    SubmitGuardDirective,
    ModalDialogDirective,
    BackdropCloseDirective,
    PersonNamePipe,
    PluralKeyPipe,
    PatientSublinePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    OrderSetPickerComponent,
    DischargeOpenAlertsComponent,
    HospitalScopeChipComponent,
    EnumLabelPipe,
  ],
  templateUrl: './admissions.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './admissions.scss',
})
export class AdmissionsComponent implements OnInit {
  /** D622: admission times are UTC wall clock; show them in the user's zone. */
  protected readonly fromServerDateTime = fromServerDateTime;
  /** The page's element (absent when the class is built outside a template, as some specs do). */
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef, { optional: true });
  private readonly admissionService = inject(AdmissionService);
  private readonly hospitalService = inject(HospitalService);
  private readonly staffService = inject(StaffService);
  private readonly departmentLookup = inject(DepartmentLookupService);
  private readonly patientService = inject(PatientService);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  private readonly capabilities = inject(ActingCapabilitiesService);
  private readonly route = inject(ActivatedRoute);
  private readonly translate = inject(TranslateService);
  /** The page's document: the bed-release dialog's field is marked in it (QA D1100). */
  private readonly doc = inject(DOCUMENT);
  private readonly auth = inject(AuthService);
  private readonly scopeUrl = inject(HospitalScopeUrlService);
  private readonly bedService = inject(BedService);
  private readonly dischargeService = inject(DischargeService);
  private readonly prescriptionService = inject(PrescriptionService);

  /** Cross-tenant signals — drive the chip + Hospital column toggle. */
  protected readonly isSuperAdmin = this.roleContext.isSuperAdmin;
  protected readonly globalView = this.roleContext.globalView;
  /**
   * QA D427/D527: each admission action mirrors its endpoint (core/action-permissions):
   * a nurse may update, apply order sets and move beds, but only a doctor admits,
   * discharges or cancels; she was offered Delete and got a 403.
   */
  protected readonly canAdmit = computed(() => this.can('admissionCreate'));
  /**
   * Policy 2 (2026-11-09, provisional): a midwife who is not also a doctor may admit a
   * woman in labour, nothing else. The server enforces it (AdmissionServiceImpl); the
   * form is narrowed to match: labour and delivery only, and she is the admitting provider.
   */
  protected readonly midwifeAdmitsLabourOnly = computed(
    // rbac-inline-ok: narrows the form's choices; the admit permission itself is admissionCreate
    () => this.canAdmit() && !this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR']),
  );
  /**
   * QA D1634: the admitting-provider field's words. A midwife admitting is not
   * a "Médecin / Médico"; the label and the empty option are neutral then.
   */
  protected readonly admittingProviderKeys = computed(() =>
    this.midwifeAdmitsLabourOnly()
      ? { label: 'ADMISSIONS.ADMITTING_CLINICIAN', select: 'ADMISSIONS.SELECT_CLINICIAN' }
      : { label: 'ADMISSIONS.ADMITTING_PROVIDER', select: 'ADMISSIONS.SELECT_PROVIDER' },
  );
  protected readonly canEditAdmission = computed(() => this.can('admissionUpdate'));
  protected readonly canApplyOrderSets = computed(() => this.can('admissionApplyOrderSets'));
  protected readonly canAssignBed = computed(() => this.can('admissionAssignBed'));
  protected readonly canUnassignBed = computed(() => this.can('admissionUnassignBed'));
  protected readonly canDischarge = computed(() => this.can('admissionDischarge'));
  protected readonly canCancelAdmission = computed(() => this.can('admissionCancel'));

  /**
   * Policy rule 2 (review of #1243): a midwife moves or frees a stay's bed only where the bed it
   * holds is hers to free (a maternity ward's, or a neonatal cot of a newborn stay); the server
   * refuses the rest (`MidwifeNewbornCare`). A stay with no bed yet takes one from her picker.
   */
  protected canAssignBedFor(a: AdmissionResponse): boolean {
    return this.canAssignBed() && this.bedIsHersToFree(a);
  }

  protected canUnassignBedFor(a: AdmissionResponse): boolean {
    return !!a.bedId && this.canUnassignBed() && this.bedIsHersToFree(a);
  }

  /**
   * r96: whether the row offers this user at least one action (the same tests as its buttons).
   * A reader with none (a platform super-admin, a role that only consults the register) had an
   * empty « Actions » column, and an empty « Actions » line on every card at phone width.
   */
  protected hasRowActions(a: AdmissionResponse): boolean {
    const onActiveStay =
      a.status === 'ACTIVE' &&
      (this.canDischarge() ||
        this.canApplyOrderSets() ||
        this.canAssignBedFor(a) ||
        this.canUnassignBedFor(a));
    return (
      onActiveStay ||
      (this.canEditAdmission() && this.isEditable(a)) ||
      (this.canCancelAdmission() && this.isCancellable(a))
    );
  }

  /** r96: the « Actions » column is shown only when a row of the page has an action. */
  protected readonly showActionsColumn = computed(() =>
    this.pagedAdmissions().some((a) => this.hasRowActions(a)),
  );

  /** The seven columns every list has, the hospital column of the global view and the actions column. */
  private static readonly FIXED_LIST_COLUMNS = 7;

  /**
   * QA R117 RT-F-01: how many columns the list shows, so a note about a stay spans all of them
   * (admissions-inpatient.spec.ts holds it equal to the header's cells).
   */
  protected listColumnCount(): number {
    return (
      AdmissionsComponent.FIXED_LIST_COLUMNS +
      (this.isSuperAdmin() && this.globalView() ? 1 : 0) +
      (this.showActionsColumn() ? 1 : 0)
    );
  }

  private bedIsHersToFree(a: AdmissionResponse): boolean {
    if (!this.midwifeBedsOnly() || !a.bedId) return true;
    return (
      a.bedWardType === 'MATERNITY' || (a.bedWardType === 'NICU' && a.admissionType === 'NEWBORN')
    );
  }

  private can(action: ActionKey): boolean {
    return (
      this.capabilities.canWrite('clinicalWrite') &&
      this.roleContext.hasAnyActiveRole(actionRoles(action))
    );
  }

  admissions = signal<AdmissionResponse[]>([]);
  filtered = signal<AdmissionResponse[]>([]);
  loading = signal(true);
  searchTerm = '';
  activeTab = signal<'all' | 'admitted' | 'discharged'>('all');
  /** QA R109-05: the tab a link named (`?tab=`), until it is scrolled into view and focused. */
  readonly arrivalTab = signal<'admitted' | 'discharged' | null>(null);
  readonly statusFilter = signal<AdmissionStatus | ''>('');
  readonly typeFilter = signal<AdmissionType | ''>('');
  readonly acuityFilter = signal<AcuityLevel | ''>('');
  readonly bedFilter = signal<'' | 'missing' | 'recorded'>('');
  readonly sortOrder = signal<'newest' | 'oldest' | 'patient'>('newest');
  readonly pageIndex = signal(0);
  readonly pageSize = signal(10);
  readonly loadError = signal(false);
  private listRequest = 0;
  readonly statusOptions: AdmissionStatus[] = [
    'PENDING',
    'ACTIVE',
    'ON_LEAVE',
    'AWAITING_DISCHARGE',
    'DISCHARGED',
    'CANCELLED',
    'TRANSFERRED',
    'DECEASED',
    'CLOSED_IN_ERROR',
  ];
  readonly summaryMetrics = computed(() => [
    {
      id: 'active',
      label: 'ADMISSIONS.ADMITTED',
      icon: 'hotel',
      tone: 'open',
      count: this.countByStatus('ACTIVE'),
    },
    {
      id: 'pending',
      label: 'ADMISSIONS.PENDING',
      icon: 'schedule',
      tone: 'progress',
      count: this.countByStatus('PENDING'),
    },
    {
      id: 'missing-bed',
      label: 'ADMISSIONS.ACTIVE_WITHOUT_BED',
      icon: 'bed',
      tone: 'warning',
      count: this.admissions().filter((a) => a.status === 'ACTIVE' && !this.hasRecordedBed(a))
        .length,
    },
    {
      id: 'awaiting-discharge',
      label: 'ADMISSIONS.DISCHARGE_PREPARATION',
      icon: 'assignment_turned_in',
      tone: 'progress',
      count: this.countByStatus('AWAITING_DISCHARGE'),
    },
    {
      id: 'discharged',
      label: 'ADMISSIONS.DISCHARGED',
      icon: 'logout',
      tone: 'completed',
      count: this.countByStatus('DISCHARGED'),
    },
  ]);
  readonly selectedMetric = computed(() => {
    if (this.statusFilter() === 'ACTIVE' && this.bedFilter() === 'missing') return 'missing-bed';
    if (this.bedFilter()) return '';
    return (
      (
        {
          ACTIVE: 'active',
          PENDING: 'pending',
          AWAITING_DISCHARGE: 'awaiting-discharge',
          DISCHARGED: 'discharged',
        } as Partial<Record<AdmissionStatus, string>>
      )[this.statusFilter() as AdmissionStatus] ?? ''
    );
  });
  readonly totalPages = computed(() =>
    Math.max(1, Math.ceil(this.filtered().length / this.pageSize())),
  );
  readonly currentPage = computed(() => Math.min(this.pageIndex(), this.totalPages() - 1));
  readonly pagedAdmissions = computed(() =>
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

  hasRecordedBed(a: AdmissionResponse): boolean {
    return !!(a.bedId || a.roomBed?.trim());
  }

  setStatusFilter(status: AdmissionStatus | ''): void {
    this.activeTab.set('all');
    this.statusFilter.set(status);
    this.applyFilter();
  }

  selectMetric(id: string): void {
    if (this.selectedMetric() === id) {
      this.resetFilters();
      return;
    }
    this.resetFilters();
    const statuses: Record<string, AdmissionStatus> = {
      active: 'ACTIVE',
      pending: 'PENDING',
      'missing-bed': 'ACTIVE',
      'awaiting-discharge': 'AWAITING_DISCHARGE',
      discharged: 'DISCHARGED',
    };
    this.statusFilter.set(statuses[id] ?? '');
    if (id === 'missing-bed') this.bedFilter.set('missing');
    this.applyFilter();
  }

  resetFilters(): void {
    this.searchTerm = '';
    this.activeTab.set('all');
    this.statusFilter.set('');
    this.typeFilter.set('');
    this.acuityFilter.set('');
    this.bedFilter.set('');
    this.sortOrder.set('newest');
    this.applyFilter();
  }

  setPage(index: number): void {
    this.pageIndex.set(Math.max(0, Math.min(index, this.totalPages() - 1)));
  }

  /**
   * When non-null, the order-set picker is rendered as a modal-style
   * overlay. Set by {@link openOrderSetPicker}; cleared by
   * {@link closeOrderSetPicker} or after a successful apply.
   *
   * <p>encounterId is left blank in v0 because AdmissionResponse does
   * not carry the active encounter — fan-out to MEDICATION + LAB tolerates
   * a null encounter; IMAGING items in the set will surface a clear
   * server error. Follow-up work will add `currentEncounterId` to
   * AdmissionResponse so imaging-rich sets work end-to-end here too.
   */
  orderSetPicker = signal<OrderSetPickerCtx | null>(null);

  hospitals = signal<HospitalResponse[]>([]);
  staffMembers = signal<StaffResponse[]>([]);
  /**
   * QA D618 (D176/D527): the server records the caller as the discharging
   * provider (only a super-admin in global view may name another), so the
   * discharge form offers the caller alone. It listed every physician and a
   * pick other than oneself was refused with a 403.
   */
  readonly dischargeProviders = computed<Pick<StaffResponse, 'id' | 'name' | 'username'>[]>(() => {
    if (this.isSuperAdmin() && this.globalView()) {
      return this.staffMembers();
    }
    const profile = this.auth.getUserProfile();
    const myStaffId = profile?.staffId;
    if (!myStaffId) {
      return [];
    }
    const mine = this.staffMembers().find((s) => s.id === myStaffId);
    if (mine) {
      return [mine];
    }
    const name = `${profile?.firstName ?? ''} ${profile?.lastName ?? ''}`.trim();
    // QA r111 P3-05: a picker names people, never by their e-mail address.
    return [{ id: myStaffId, name, username: profile?.username ?? '' }];
  });
  private allStaff: StaffResponse[] = [];
  /**
   * QA D918: the physicians offered are those of the stay's hospital. The
   * list was loaded once for the home hospital, so a super-admin working on
   * hospital B was offered A's physicians, which the server refuses. A newer
   * hospital cancels the load of an older one.
   */
  private readonly staffHospital$ = new Subject<string>();
  /** The hospital the staff list was last requested for. */
  private staffHospitalId: string | null = null;
  departments = signal<DepartmentOption[]>([]);
  departmentsLoading = signal(false);
  departmentsFailed = signal(false);

  // Patient picker
  patientQuery = signal('');
  patientSuggestions = signal<PatientResponse[]>([]);
  patientDropdownOpen = signal(false);
  patientSearchLoading = signal(false);
  selectedPatient = signal<PatientResponse | null>(null);
  private readonly patientSearch$ = new Subject<string>();

  /* ── CRUD signals ── */
  showModal = signal(false);
  editing = signal(false);
  saving = signal(false);
  editingId = signal<string | null>(null);
  form: AdmissionRequest = this.emptyForm();

  showDeleteConfirm = signal(false);
  deletingAdm = signal<AdmissionResponse | null>(null);
  deleting = signal(false);

  /* ── Bed assignment (P0 #4) ── */
  bedAssignFor = signal<AdmissionResponse | null>(null);
  availableBeds = signal<BedResponse[]>([]);
  bedsLoading = signal(false);
  selectedBedId = signal<string>('');
  bedAssigning = signal(false);
  readonly newAdmissionBeds = signal<BedResponse[]>([]);
  readonly newAdmissionBedId = signal('');
  readonly newAdmissionBedsLoading = signal(false);
  readonly newAdmissionBedsFailed = signal(false);
  private newAdmissionBedsRequest = 0;

  loadNewAdmissionBeds(): void {
    const request = ++this.newAdmissionBedsRequest;
    this.newAdmissionBedId.set('');
    this.newAdmissionBeds.set([]);
    this.newAdmissionBedsFailed.set(false);
    if (!this.form.hospitalId || !this.form.patientId || !this.canAssignBed()) {
      this.newAdmissionBedsLoading.set(false);
      return;
    }
    this.newAdmissionBedsLoading.set(true);
    this.bedService
      .getAvailableBeds(this.form.patientId || undefined, this.form.hospitalId)
      .subscribe({
        next: (beds) => {
          if (request !== this.newAdmissionBedsRequest) return;
          this.newAdmissionBeds.set(beds);
          this.newAdmissionBedsLoading.set(false);
        },
        error: () => {
          if (request !== this.newAdmissionBedsRequest) return;
          this.newAdmissionBedsFailed.set(true);
          this.newAdmissionBedsLoading.set(false);
        },
      });
  }

  onAdmissionTypeChange(type: AdmissionType): void {
    this.form.admissionType = type;
    if (!this.availableNewAdmissionBeds().some((bed) => bed.id === this.newAdmissionBedId())) {
      this.newAdmissionBedId.set('');
    }
  }

  availableNewAdmissionBeds(): BedResponse[] {
    return this.bedsForStay(this.newAdmissionBeds(), this.form.admissionType === 'NEWBORN');
  }

  private bedsForStay(beds: BedResponse[], newborn: boolean): BedResponse[] {
    const allowed = this.midwifeBedsOnly() ? bedsAMidwifeAssigns(beds, newborn) : beds;
    return newborn
      ? allowed
      : allowed.filter(
          (bed) =>
            bed.wardType !== 'NICU' &&
            !/cot|crib|bassinet|berceau|cuna|nursery|neonat|infant|nourrisson/i.test(
              bed.bedType ?? '',
            ),
        );
  }

  /* ── Discharge signals ── */
  showDischargeModal = signal(false);
  dischargingAdm = signal<AdmissionResponse | null>(null);
  discharging = signal(false);
  /**
   * QA D1596: the discharge summary already written for the stay. It is the
   * one source of the diagnosis (shown, not typed again), and a finalized one
   * takes no further instructions; a draft gets the dialog's added to it.
   */
  staySummary = signal<DischargeSummary | null>(null);
  /** QA D2553: the stay's signed take-home orders: what the summary will list as going home. */
  takeHomeOrders = signal<PrescriptionResponse[]>([]);
  /**
   * QA D3303 (r70): the take-home orders written but not signed yet. The dialog said « Aucun traitement de
   * sortie » while a draft sat on the stay; it is listed, with the word that it goes home only once signed.
   */
  takeHomeUnsigned = signal<PrescriptionResponse[]>([]);
  takeHomeLoading = signal(false);
  /** QA R117-I-04: the doctor confirmed the discharge with urgent alerts still open. */
  readonly confirmedOpenAlerts = signal<readonly string[]>([]);
  /** Moves with each refused discharge: the open alerts are read again. */
  readonly dischargeRefusals = signal(0);
  /** The earliest follow-up date the dialog offers. */
  private readonly clock = inject(LocalDayService);
  get today(): string {
    return this.clock.today();
  }
  dischargeForm = {
    dischargeDisposition: 'HOME' as string,
    dischargeSummary: '',
    dischargeDiagnosis: '',
    dischargeInstructions: '',
    dischargingProviderId: '',
    followUpDate: '',
    followUpPurpose: '',
  };
  readonly dispositionOptions = [
    { value: 'HOME', labelKey: 'ADMISSIONS.DISPOSITION_HOME' },
    { value: 'HOME_WITH_HOME_HEALTH', labelKey: 'ADMISSIONS.DISPOSITION_HOME_WITH_HOME_HEALTH' },
    {
      value: 'SKILLED_NURSING_FACILITY',
      labelKey: 'ADMISSIONS.DISPOSITION_SKILLED_NURSING_FACILITY',
    },
    {
      value: 'LONG_TERM_CARE_FACILITY',
      labelKey: 'ADMISSIONS.DISPOSITION_LONG_TERM_CARE_FACILITY',
    },
    {
      value: 'REHABILITATION_FACILITY',
      labelKey: 'ADMISSIONS.DISPOSITION_REHABILITATION_FACILITY',
    },
    { value: 'HOSPICE_HOME', labelKey: 'ADMISSIONS.DISPOSITION_HOSPICE_HOME' },
    { value: 'HOSPICE_FACILITY', labelKey: 'ADMISSIONS.DISPOSITION_HOSPICE_FACILITY' },
    { value: 'PSYCHIATRIC_FACILITY', labelKey: 'ADMISSIONS.DISPOSITION_PSYCHIATRIC_FACILITY' },
    { value: 'AGAINST_MEDICAL_ADVICE', labelKey: 'ADMISSIONS.DISPOSITION_AGAINST_MEDICAL_ADVICE' },
    {
      value: 'TRANSFERRED_TO_ANOTHER_HOSPITAL',
      labelKey: 'ADMISSIONS.DISPOSITION_TRANSFERRED_TO_ANOTHER_HOSPITAL',
    },
    { value: 'OTHER', labelKey: 'ADMISSIONS.DISPOSITION_OTHER' },
  ];

  /**
   * The types the New admission form offers: a midwife's are labour and delivery, and (policy
   * rule 2, 2026-11-20, provisional) the newborn of a delivery she attended.
   */
  protected readonly formAdmissionTypes = computed<AdmissionType[]>(() =>
    this.midwifeAdmitsLabourOnly() ? ['LABOR_DELIVERY', 'NEWBORN'] : this.admissionTypes,
  );
  /** Policy rule 2: a midwife who is neither a nurse nor a physician is offered the maternity wards' beds. */
  protected readonly midwifeBedsOnly = computed(
    () =>
      this.roleContext.hasAnyActiveRole([...MIDWIFE_ONLY_ROLES]) &&
      !this.roleContext.hasAnyActiveRole([...WARD_WIDE_BED_ROLES]),
  );

  admissionTypes: AdmissionType[] = [
    'EMERGENCY',
    'ELECTIVE',
    'URGENT',
    'NEWBORN',
    'TRANSFER',
    'OBSERVATION',
    'DAY_CASE',
    'LABOR_DELIVERY',
    'PSYCHIATRIC',
  ];
  acuityLevels: AcuityLevel[] = [
    'LEVEL_5_CRITICAL',
    'LEVEL_4_SEVERE',
    'LEVEL_3_MAJOR',
    'LEVEL_2_MODERATE',
    'LEVEL_1_MINIMAL',
  ];

  /**
   * Localized acuity labels, indexed directly by the template
   * (`acuityLabel[a.acuityLevel]`). A getter rather than a field so the
   * labels follow a language switch instead of freezing at construction.
   */
  get acuityLabel(): Record<string, string> {
    return {
      LEVEL_5_CRITICAL: this.translate.instant('ADMISSIONS.ACUITY_CRITICAL'),
      LEVEL_4_SEVERE: this.translate.instant('ADMISSIONS.ACUITY_SEVERE'),
      LEVEL_3_MAJOR: this.translate.instant('ADMISSIONS.ACUITY_MAJOR'),
      LEVEL_2_MODERATE: this.translate.instant('ADMISSIONS.ACUITY_MODERATE'),
      LEVEL_1_MINIMAL: this.translate.instant('ADMISSIONS.ACUITY_MINIMAL'),
    };
  }

  ngOnInit(): void {
    // Cross-tenant: hydrate URL scope before the first list fetch so
    // the auth interceptor sends the right X-Hospital-Id (or omits it
    // for global view). See docs/super-admin-cross-tenant-design.md.
    this.scopeUrl.applyUrlScopeSync(this.route);

    const tab = this.route.snapshot.queryParamMap.get('tab');
    if (tab === 'admitted' || tab === 'discharged') {
      this.activeTab.set(tab);
      this.arrivalTab.set(tab);
    }
    this.load();
    this.loadAssignedHospitals();
    // ── TENANT ISOLATION: scope staff list to the stay's hospital ──
    this.staffHospital$
      .pipe(
        distinctUntilChanged(),
        switchMap((hid) =>
          this.staffService.list(hid).pipe(catchError(() => of([] as StaffResponse[]))),
        ),
      )
      .subscribe((s) => {
        this.allStaff = s ?? [];
        // Physicians only: the server refuses a nurse or a midwife as admitting,
        // attending or discharging provider (QA D84, D176).
        // A midwife admitting a woman in labour is her own admitting provider.
        const myStaffId = this.auth.getUserProfile()?.staffId;
        this.staffMembers.set(
          this.midwifeAdmitsLabourOnly()
            ? (s ?? []).filter((m) => !!myStaffId && m.id === myStaffId)
            : (s ?? []).filter(isPhysician),
        );
      });
    this.loadStaffFor(
      this.roleContext.effectiveHospitalIdForRequest() ?? this.roleContext.activeHospitalId,
    );
    this.initPatientSearch();
  }

  private admissionTimeEdited = false;
  private editingAdmissionInstant: string | null = null;

  private refreshAdmissionTimeAfterHospitalLoad(): void {
    if (!this.showModal()) return;
    if (this.editing() && this.editingAdmissionInstant) {
      this.form.admissionDateTime = hospitalDateTimeInput(
        serverInstant(this.editingAdmissionInstant),
        this.selectedHospitalTimeZone(),
      );
    } else if (!this.editing()) {
      this.defaultAdmissionTime();
    }
  }

  private selectedHospitalTimeZone(hospitalId = this.form.hospitalId): string {
    return usableHospitalTimeZone(
      this.hospitals().find((h) => h.id === hospitalId)?.effectiveTimeZone,
    );
  }

  /**
   * QA R117 RT-F-02: a stay opens when the patient is admitted, never ahead of time (the server refuses
   * a future admission time). The latest time the field takes is the latest the server takes: now plus
   * its clock tolerance ({@link ADMISSION_CLOCK_TOLERANCE_MS}), at the hospital. A bound of « now » on
   * this device refused times the server accepts (a ward clock a few minutes ahead of this device's).
   * Read again each time the field is entered, so a dialog left
   * open does not refuse the present.
   */
  protected readonly admissionTimeMax = signal<string | null>(null);

  protected refreshAdmissionTimeMax(): void {
    this.admissionTimeMax.set(
      this.form.hospitalId
        ? hospitalDateTimeInput(
            new Date(Date.now() + ADMISSION_CLOCK_TOLERANCE_MS),
            this.selectedHospitalTimeZone(),
          )
        : null,
    );
  }

  private defaultAdmissionTime(): void {
    this.refreshAdmissionTimeMax();
    if (this.form.hospitalId && !this.admissionTimeEdited) {
      this.form.admissionDateTime = hospitalDateTimeInput(
        new Date(),
        this.selectedHospitalTimeZone(),
      );
    }
  }

  markAdmissionTimeEdited(): void {
    this.admissionTimeEdited = true;
  }

  emptyForm(): AdmissionRequest {
    return {
      patientId: '',
      hospitalId: '',
      admittingProviderId: '',
      admissionType: 'ELECTIVE',
      acuityLevel: 'LEVEL_2_MODERATE',
      admissionDateTime: '',
      chiefComplaint: '',
    };
  }

  /** ── TENANT ISOLATION: only SUPER_ADMIN may choose from all hospitals ── */
  private loadAssignedHospitals(): void {
    if (this.roleContext.isSuperAdmin()) {
      this.hospitalService.list().subscribe((h) => {
        this.hospitals.set(h ?? []);
        this.refreshAdmissionTimeAfterHospitalLoad();
      });
    } else {
      this.hospitalService.getMyHospitalAsResponse().subscribe({
        next: (h) => {
          this.hospitals.set([h]);
          if (!this.editing()) this.form.hospitalId = h.id;
          this.refreshAdmissionTimeAfterHospitalLoad();
          if (this.showModal() && !this.editing()) {
            this.loadNewAdmissionBeds();
          }
          // The modal may already be open when the hospital arrives (D153).
          if (this.showModal() && !this.editing()) this.loadDepartmentsFor(h.id);
        },
      });
    }
  }

  get lockedHospitalName(): string {
    const h = this.hospitals();
    return h.length === 1 ? h[0].name : this.translate.instant('COMMON.NO_HOSPITAL_ASSIGNED');
  }

  get hospitalLocked(): boolean {
    return !this.roleContext.isSuperAdmin();
  }

  // ── Patient picker ──
  initPatientSearch(): void {
    this.patientSearch$
      .pipe(
        debounceTime(220),
        switchMap((q) => {
          this.patientSearchLoading.set(true);
          // ── TENANT ISOLATION: scope patient search to the form's hospital ──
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
    if (!this.editing()) this.loadNewAdmissionBeds();
    this.patientDropdownOpen.set(false);
    this.patientQuery.set('');
  }

  clearPatient(): void {
    this.selectedPatient.set(null);
    this.form.patientId = '';
    if (!this.editing()) this.loadNewAdmissionBeds();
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
    this.defaultAdmissionTime();
    if (!this.editing()) this.loadNewAdmissionBeds();
    this.form.departmentId = undefined;
    // QA D918: a physician of the previous hospital is refused at this one.
    this.form.admittingProviderId = '';
    this.loadDepartmentsFor(hospitalId);
    this.loadStaffFor(hospitalId);
  }

  /** QA D918: (re)load the physicians of `hospitalId`; a no-op when unchanged. */
  loadStaffFor(hospitalId: string | null | undefined): void {
    if (!hospitalId || hospitalId === this.staffHospitalId) return;
    this.staffHospitalId = hospitalId;
    // The previous hospital's physicians must not be pickable while this loads.
    this.staffMembers.set([]);
    this.staffHospital$.next(hospitalId);
  }

  /**
   * Same fix as the encounters modal: the list used to be derived from
   * `allStaff`, so a department with nobody assigned to it never appeared.
   *
   * <p>Unlike encounters, department stays OPTIONAL here —
   * AdmissionRequestDTO.departmentId carries no @NotNull, so "any department"
   * is a legitimate answer on this form and the empty option keeps its
   * meaning.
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

  openCreate(): void {
    if (this.saving()) return;
    this.admissionTimeEdited = false;
    this.editingAdmissionInstant = null;
    this.form = this.emptyForm();
    if (this.midwifeAdmitsLabourOnly()) {
      this.form.admissionType = 'LABOR_DELIVERY';
      this.form.admittingProviderId = this.auth.getUserProfile()?.staffId ?? '';
    }
    this.editing.set(false);
    this.editingId.set(null);
    this.selectedPatient.set(null);
    this.patientQuery.set('');
    this.departments.set([]);
    // Re-apply locked hospital after emptyForm() reset
    if (this.hospitalLocked) {
      const h = this.hospitals();
      if (h.length === 1) this.form.hospitalId = h[0].id;
    }
    // QA D153: a single-hospital user never picks a hospital, so the
    // (change) that loads the departments never fired and the list stayed
    // empty. Load them for whatever hospital the form already carries.
    this.defaultAdmissionTime();
    this.loadNewAdmissionBeds();
    this.loadDepartmentsFor(this.form.hospitalId);
    this.loadStaffFor(this.form.hospitalId);
    this.showModal.set(true);
  }

  openOrderSetPicker(a: AdmissionResponse): void {
    if (!a.id || !a.hospitalId) return;
    // The orderer is the signed-in clinician (the person clicking Apply),
    // not the admission's admittingProvider. Resolved via AuthService so
    // the apply request anchors prescriptions / labs / imaging on the
    // correct staff identity for audit + CDS attribution.
    const orderingStaffId = this.auth.getUserProfile()?.staffId ?? '';
    if (!orderingStaffId) {
      this.toast.error(this.translate.instant('ORDER_SETS.MISSING_ORDERING_STAFF'));
      return;
    }
    this.orderSetPicker.set({
      hospitalId: a.hospitalId,
      admissionId: a.id,
      encounterId: a.currentEncounterId ?? '',
      orderingStaffId,
    });
  }

  closeOrderSetPicker(): void {
    this.orderSetPicker.set(null);
  }

  protected careInstructions(admission: AdmissionResponse) {
    if (!this.canApplyOrderSets()) return [];
    return (admission.customOrders ?? []).filter(
      (order) =>
        order?.sourceOrderSetId &&
        ['DIET', 'ACTIVITY', 'MONITORING'].includes(order.orderType ?? ''),
    );
  }

  onOrderSetApplied(summary: AppliedOrderSetSummary): void {
    // Compute the real created/skipped counts from the backend summary
    // so the toast shows accurate numbers instead of empty placeholders.
    const count = appliedOrderCount(summary);
    if (summary.instructionCount) this.load();
    // QA D1439: the panel's own sentence, singular for one.
    this.toast.success(
      this.translate.instant(appliedResultKey(count), {
        count,
        skipped: summary.skippedItemCount,
      }),
    );
  }

  openEdit(a: AdmissionResponse): void {
    if (this.saving()) return;
    this.editingAdmissionInstant = a.admissionDateTime ?? null;
    // QA D1428: the room of a stay that holds a bed is that bed; it moves by assignment or transfer.
    this.editingHoldsBed.set(!!a.bedId);
    this.editingHadDepartment.set(!!a.departmentId);
    this.form = {
      patientId: a.patientId ?? '',
      hospitalId: a.hospitalId ?? '',
      admittingProviderId: a.admittingProviderId ?? '',
      departmentId: a.departmentId,
      roomBed: a.roomBed,
      admissionType: a.admissionType ?? 'ELECTIVE',
      acuityLevel: a.acuityLevel ?? 'MODERATE',
      // The stored UTC instant is displayed in the admission hospital's zone.
      admissionDateTime:
        a.admissionDateTime && this.hospitals().some((h) => h.id === a.hospitalId)
          ? hospitalDateTimeInput(
              serverInstant(a.admissionDateTime),
              this.selectedHospitalTimeZone(a.hospitalId),
            )
          : '',
      chiefComplaint: a.chiefComplaint ?? '',
      admissionNotes: a.admissionNotes,
    };
    this.selectedPatient.set({
      id: a.patientId ?? '',
      firstName: a.patientName?.split(' ')[0] ?? '',
      lastName: a.patientName?.split(' ').slice(1).join(' ') ?? '',
      email: '',
      // QA D912: reopening an admission keeps this hospital's MRN on the chip.
      mrn: a.patientMrn ?? undefined,
    } as PatientResponse);
    this.loadDepartmentsFor(a.hospitalId ?? '');
    this.loadStaffFor(a.hospitalId);
    this.editing.set(true);
    this.editingId.set(a.id);
    this.showModal.set(true);
  }

  closeModal(): void {
    if (this.saving()) return;
    this.newAdmissionBedsRequest++;
    this.showModal.set(false);
  }

  submitForm(): void {
    if (this.saving()) return;
    const editing = this.editing();
    const bedId = editing ? '' : this.newAdmissionBedId();
    let admissionDateTime = this.form.admissionDateTime;
    try {
      if (!editing && admissionDateTime) {
        admissionDateTime = hospitalDateTimeToServer(
          admissionDateTime,
          this.selectedHospitalTimeZone(),
        );
      }
    } catch {
      this.toast.error(this.translate.instant('ADMISSIONS.INVALID_HOSPITAL_TIME'));
      return;
    }
    this.saving.set(true);
    const payload: AdmissionRequest = { ...this.form, admissionDateTime };
    const op = editing
      ? this.admissionService.update(this.editingId()!, this.updatePayload())
      : this.admissionService.create(payload);
    op.subscribe({
      next: (saved) => {
        if (!editing && bedId) {
          this.admissionService.assignBed(saved.id, bedId, payload.hospitalId).subscribe({
            next: () => this.finishAdmissionSave('ADMISSIONS.CREATED'),
            error: (err: HttpErrorResponse) =>
              this.finishAdmissionSave(
                err.status >= 400 && err.status < 500 && err.status !== 408
                  ? 'ADMISSIONS.CREATED_WITHOUT_BED'
                  : 'ADMISSIONS.CREATED_BED_UNCONFIRMED',
                true,
              ),
          });
        } else {
          this.finishAdmissionSave(editing ? 'ADMISSIONS.UPDATED' : 'ADMISSIONS.CREATED');
        }
      },
      // The server says why (a nurse as admitting provider, QA D176) in the
      // caller's language; the generic text is the fallback only.
      // QA R117 RT-F-02: a field refusal (an admission time in the future) is said with the field's name.
      error: (err: HttpErrorResponse) => {
        this.toast.error(
          labelledRefusalReason(err, this.translate, ADMISSION_FIELD_LABELS) ??
            err?.error?.message ??
            this.translate.instant('ADMISSIONS.SAVE_FAILED'),
        );
        this.saving.set(false);
      },
    });
  }

  private finishAdmissionSave(message: string, failed = false): void {
    if (failed) this.toast.error(this.translate.instant(message));
    else this.toast.success(this.translate.instant(message));
    this.saving.set(false);
    this.closeModal();
    this.reloadAfterChange();
  }

  /** QA D1428: a closed stay's record is protected: the row offers no edit, as the server refuses it. */
  isEditable(a: AdmissionResponse): boolean {
    return OPEN_STATUSES.has(a.status);
  }

  /** QA D1428: the stay being edited holds a structured bed. */
  readonly editingHoldsBed = signal(false);

  /**
   * QA D1672: the update keeps the stay's department when none is sent, so a
   * stay that has one is moved to another, never back to "any department".
   */
  readonly editingHadDepartment = signal(false);

  /**
   * QA D1672: the edit sent the whole admission form; the update took none of
   * the complaint, type, time or clinician, answered 200 and kept the old
   * values behind "Admission updated". It now sends only what the update
   * takes (the server refuses anything else by name); the patient, hospital,
   * type, time and admitting clinician are read-only in the dialog.
   */
  private updatePayload(): AdmissionUpdateRequest {
    return {
      departmentId: this.form.departmentId || undefined,
      roomBed: this.form.roomBed,
      acuityLevel: this.form.acuityLevel,
      admissionNotes: this.form.admissionNotes,
      chiefComplaint: this.form.chiefComplaint,
    };
  }

  /**
   * QA D603: only a stay still in progress can be cancelled. A discharged,
   * transferred or deceased stay carries a finalized summary and an invoice;
   * the server refuses the delete, so the row offers none.
   */
  isCancellable(a: AdmissionResponse): boolean {
    return CANCELLABLE_STATUSES.has(a.status);
  }

  /** QA D1381 (round 32): why the stay is cancelled (required; kept on the admission). */
  readonly deleteReason = signal('');

  confirmDelete(a: AdmissionResponse): void {
    this.deleteReason.set('');
    this.deletingAdm.set(a);
    this.showDeleteConfirm.set(true);
  }
  cancelDelete(): void {
    this.showDeleteConfirm.set(false);
    this.deletingAdm.set(null);
  }
  executeDelete(): void {
    const reason = this.deleteReason().trim();
    if (!reason) {
      // QA D1381: the blank reason is marked where it is, as the server refuses it.
      const message = this.translate.instant('ORDER_LIFECYCLE.CANCEL_REASON_REQUIRED');
      refuseFields(this.doc, [CANCEL_REASON_ID], [CANCEL_REASON_ID], message);
      return;
    }
    refuseFields(this.doc, [], [CANCEL_REASON_ID], '');
    this.deleting.set(true);
    this.admissionService.delete(this.deletingAdm()!.id, reason).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('ADMISSIONS.DELETED'));
        this.cancelDelete();
        this.deleting.set(false);
        this.reloadAfterChange();
      },
      error: (err: unknown) => {
        this.toast.error(refusalReason(err) ?? this.translate.instant('ADMISSIONS.DELETE_FAILED'));
        this.deleting.set(false);
      },
    });
  }

  /* ── Discharge ── */
  confirmDischarge(a: AdmissionResponse): void {
    this.confirmedOpenAlerts.set([]);
    this.dischargeRefusals.set(0);
    this.dischargingAdm.set(a);
    this.loadStaffFor(a.hospitalId);
    this.dischargeForm = {
      dischargeDisposition: 'HOME',
      dischargeSummary: '',
      dischargeDiagnosis: '',
      dischargeInstructions: '',
      // QA D503 class: the server records the caller as the discharging provider.
      dischargingProviderId: this.auth.getUserProfile()?.staffId ?? '',
      followUpDate: '',
      followUpPurpose: '',
    };
    this.staySummary.set(null);
    this.takeHomeOrders.set([]);
    const stayEncounterId = a.encounterId;
    if (stayEncounterId) {
      this.loadTakeHome(a.id, stayEncounterId);
      this.dischargeService.summaryForEncounter(stayEncounterId).subscribe((summary) => {
        if (!summary || this.dischargingAdm()?.id !== a.id) return;
        this.staySummary.set(summary);
        this.dischargeForm.dischargeDiagnosis = summary.dischargeDiagnosis ?? '';
        if (summary.isFinalized) this.dischargeForm.dischargeInstructions = '';
      });
    }
    this.showDischargeModal.set(true);
  }

  cancelDischarge(): void {
    this.showDischargeModal.set(false);
    this.dischargingAdm.set(null);
    this.staySummary.set(null);
    this.takeHomeOrders.set([]);
    this.takeHomeUnsigned.set([]);
  }

  /** QA D2553: the stay's take-home orders that are signed and not withdrawn, as the summary lists them. */
  private loadTakeHome(admissionId: string, stayEncounterId: string): void {
    this.takeHomeLoading.set(true);
    this.prescriptionService.list({ encounterId: stayEncounterId }).subscribe({
      next: (rows) => {
        if (this.dischargingAdm()?.id !== admissionId) return;
        this.takeHomeOrders.set(rows.filter(goesHome));
        this.takeHomeUnsigned.set(rows.filter(awaitsSignatureForHome));
        this.takeHomeLoading.set(false);
      },
      error: () => {
        this.takeHomeOrders.set([]);
        this.takeHomeUnsigned.set([]);
        this.takeHomeLoading.set(false);
      },
    });
  }

  /** QA D2553: the follow-up the dialog took; the server files it as the stay's follow-up appointment. */
  private dischargeFollowUp(): { followUpDate?: string; followUpPurpose?: string } {
    if (this.staySummary()?.isFinalized) return {};
    const date = this.dischargeForm.followUpDate.trim();
    const purpose = this.dischargeForm.followUpPurpose.trim();
    return {
      ...(date ? { followUpDate: date } : {}),
      ...(purpose ? { followUpPurpose: purpose } : {}),
    };
  }

  executeDischarge(): void {
    this.discharging.set(true);
    const adm = this.dischargingAdm()!;
    this.admissionService
      .discharge(adm.id, {
        dischargeDisposition: this.dischargeForm.dischargeDisposition,
        dischargeSummary: this.dischargeForm.dischargeSummary,
        // QA D1596: with a written summary, its diagnosis is the one the server keeps.
        dischargeDiagnosis: this.staySummary()
          ? undefined
          : this.dischargeForm.dischargeDiagnosis.trim(),
        dischargeInstructions:
          this.staySummary()?.isFinalized || !this.dischargeForm.dischargeInstructions.trim()
            ? undefined
            : this.dischargeForm.dischargeInstructions,
        dischargingProviderId: this.dischargeForm.dischargingProviderId,
        ...this.dischargeFollowUp(),
        ...(this.confirmedOpenAlerts().length
          ? { confirmedOpenAlerts: this.confirmedOpenAlerts() }
          : {}),
      })
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('ADMISSIONS.DISCHARGE_SUCCESS'));
          this.cancelDischarge();
          this.discharging.set(false);
          this.reloadAfterChange();
        },
        error: (err: HttpErrorResponse) => {
          this.toast.error(
            err?.error?.message ?? this.translate.instant('ADMISSIONS.DISCHARGE_ERROR'),
          );
          this.dischargeRefusals.update((n) => n + 1);
          this.discharging.set(false);
        },
      });
  }

  /* ── Bed assignment (P0 #4) ─────────────────────────────── */

  openBedAssign(adm: AdmissionResponse): void {
    this.bedAssignFor.set(adm);
    this.selectedBedId.set('');
    this.availableBeds.set([]);
    this.bedsLoading.set(true);
    this.bedService.getAvailableBeds(adm.patientId).subscribe({
      next: (beds) => {
        this.availableBeds.set(this.bedsForStay(beds, adm.admissionType === 'NEWBORN'));
        this.bedsLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('ADMISSIONS.BEDS_LOAD_FAILED'));
        this.bedsLoading.set(false);
      },
    });
  }

  closeBedAssign(): void {
    this.bedAssignFor.set(null);
    this.selectedBedId.set('');
  }

  submitBedAssign(): void {
    const adm = this.bedAssignFor();
    const bedId = this.selectedBedId();
    if (!adm || !bedId) return;
    this.bedAssigning.set(true);
    this.admissionService.assignBed(adm.id, bedId).subscribe({
      next: (updated) => {
        this.toast.success(
          this.translate.instant('ADMISSIONS.BED_ASSIGNED', { bed: updated.roomBed }),
        );
        this.bedAssigning.set(false);
        this.closeBedAssign();
        this.reloadAfterChange();
      },
      error: (err: unknown) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ADMISSIONS.BED_ASSIGN_FAILED'),
        );
        this.bedAssigning.set(false);
      },
    });
  }

  /* ── Free the bed (QA D1100: confirmed, with a reason; the server audits it) ── */
  readonly unassigningAdm = signal<AdmissionResponse | null>(null);
  readonly unassignReason = signal('');
  readonly unassigning = signal(false);

  openUnassignBed(adm: AdmissionResponse): void {
    this.unassignReason.set('');
    this.unassigningAdm.set(adm);
  }

  closeUnassignBed(): void {
    this.unassigningAdm.set(null);
  }

  confirmUnassignBed(): void {
    const adm = this.unassigningAdm();
    if (!adm) return;
    const reason = this.unassignReason().trim();
    if (!reason) {
      const message = this.translate.instant('ADMISSION_BED.RELEASE_REASON_REQUIRED');
      refuseFields(this.doc, [UNASSIGN_REASON_ID], [UNASSIGN_REASON_ID], message);
      return;
    }
    this.unassigning.set(true);
    this.admissionService.unassignBed(adm.id, reason).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('ADMISSIONS.BED_UNASSIGNED'));
        this.unassigning.set(false);
        this.closeUnassignBed();
        this.reloadAfterChange();
      },
      error: (err: unknown) => {
        this.unassigning.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('ADMISSIONS.BED_ASSIGN_FAILED'),
        );
      },
    });
  }

  /** Re-fetch under the new cross-tenant scope when the chip emits. */
  onScopeChange(_hospitalId: string | null): void {
    this.closeOrderSetPicker();
    this.closeBedAssign();
    this.load();
  }

  /**
   * r101 follow-up (date-guarded loaders): a read the reader asks for (Refresh, Retry, a filter, a
   * tab, a page) never happens while a date field on screen shows a day the field refuses: it
   * would read with the last accepted one. A re-read after a change (a save, a delete) stays
   * unchecked and re-reads what was already loaded.
   */
  load(): void {
    if (refuseInvalidDates(this.host?.nativeElement)) return;
    this.reloadAfterChange();
  }

  reloadAfterChange(): void {
    // Opening the page, Refresh and Retry also re-ask for the write capabilities after a failed load.
    this.capabilities.refresh();
    const request = ++this.listRequest;
    this.loading.set(true);
    this.loadError.set(false);
    // Re-fetch under the current cross-tenant scope (header alone
    // drives the backend; super-admin global view sends no header,
    // backend falls through to unscoped findAll).
    this.admissionService.getAll().subscribe({
      next: (list) => {
        if (request !== this.listRequest) return;
        this.admissions.set(list ?? []);
        this.applyFilter();
        this.loading.set(false);
        this.loadLeftInLabour(request);
      },
      error: () => {
        if (request !== this.listRequest) return;
        this.admissions.set([]);
        this.filtered.set([]);
        this.loadError.set(true);
        this.toast.error(this.translate.instant('ADMISSIONS.LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  /**
   * Re-test of QA R117-I-01: the open stays whose patient has left in labour for another hospital. Nothing told
   * the ward that such a stay, and its bed, stay open until a physician here discharges her. Read after the list;
   * a failure leaves the list as it is, without the flag.
   */
  readonly leftInLabour = signal<ReadonlyMap<string, StayLeftInLabour>>(new Map());

  private loadLeftInLabour(request: number): void {
    this.admissionService.leftInLabour().subscribe({
      next: (rows) => {
        if (request !== this.listRequest) return;
        this.leftInLabour.set(new Map((rows ?? []).map((row) => [row.admissionId, row])));
      },
      error: () => {
        if (request === this.listRequest) this.leftInLabour.set(new Map());
      },
    });
  }

  /** The departure of an OPEN stay's patient in labour, if any (a closed stay has nothing left to close). */
  leftInLabourOf(a: AdmissionResponse): StayLeftInLabour | null {
    return OPEN_STATUSES.has(a.status) ? (this.leftInLabour().get(a.id) ?? null) : null;
  }

  setTab(tab: 'all' | 'admitted' | 'discharged'): void {
    this.activeTab.set(tab);
    this.statusFilter.set('');
    this.bedFilter.set('');
    this.applyFilter();
  }

  applyFilter(): void {
    let list = this.admissions();
    const tab = this.activeTab();
    if (tab === 'admitted') list = list.filter((a) => a.status === 'ACTIVE');
    else if (tab === 'discharged') list = list.filter((a) => a.status === 'DISCHARGED');
    if (this.statusFilter()) list = list.filter((a) => a.status === this.statusFilter());
    if (this.typeFilter()) list = list.filter((a) => a.admissionType === this.typeFilter());
    if (this.acuityFilter()) list = list.filter((a) => a.acuityLevel === this.acuityFilter());
    if (this.bedFilter())
      list = list.filter((a) => this.hasRecordedBed(a) === (this.bedFilter() === 'recorded'));
    const term = this.searchTerm.toLowerCase().trim();
    if (term) {
      list = list.filter(
        (a) =>
          textMatches(a.patientName, term) ||
          (a.chiefComplaint ?? '').toLowerCase().includes(term) ||
          (a.roomBed ?? '').toLowerCase().includes(term) ||
          (a.encounterCode ?? '').toLowerCase().includes(term) ||
          (a.patientMrn ?? '').toLowerCase().includes(term) ||
          // QA R104-01: a hospital name typed with or without its accents.
          textMatches(a.hospitalName, term) ||
          textMatches(a.departmentName, term),
      );
    }
    const timestamp = (a: AdmissionResponse): number => {
      const value = a.admissionDateTime ? serverInstant(a.admissionDateTime).getTime() : 0;
      return Number.isFinite(value) ? value : 0;
    };
    list = [...list].sort((a, b) =>
      this.sortOrder() === 'patient'
        ? (a.patientName ?? '').localeCompare(b.patientName ?? '')
        : (timestamp(a) - timestamp(b)) * (this.sortOrder() === 'oldest' ? 1 : -1),
    );
    this.filtered.set(list);
    this.pageIndex.set(0);
  }

  getStatusClass(status: string): string {
    switch (status) {
      case 'ACTIVE':
        return 'status-admitted';
      case 'DISCHARGED':
        return 'status-discharged';
      case 'PENDING':
        return 'status-pending';
      case 'TRANSFERRED':
        return 'status-transferred';
      case 'DECEASED':
        return 'status-deceased';
      case 'CLOSED_IN_ERROR':
        return 'status-cancelled';
      case 'CANCELLED':
        return 'status-cancelled';
      case 'ON_LEAVE':
        return 'status-leave';
      case 'AWAITING_DISCHARGE':
        return 'status-pending';
      default:
        return '';
    }
  }

  getAcuityClass(level: string): string {
    switch (level) {
      case 'LEVEL_5_CRITICAL':
        return 'acuity-critical';
      case 'LEVEL_4_SEVERE':
        return 'acuity-high';
      case 'LEVEL_3_MAJOR':
        return 'acuity-moderate';
      default:
        return 'acuity-low';
    }
  }

  countByStatus(status: string): number {
    return this.admissions().filter((a) => a.status === status).length;
  }
}

/** QA D2553: as the server (DischargeTakeHomeMedicines.goesHome): marked for home, signed, not withdrawn. */
const NOT_GOING_HOME = new Set(['DRAFT', 'PENDING_SIGNATURE', 'CANCELLED', 'DISCONTINUED']);

export function goesHome(rx: Pick<PrescriptionResponse, 'takeHome' | 'status'>): boolean {
  return !!rx.takeHome && !NOT_GOING_HOME.has(String(rx.status ?? '').toUpperCase());
}

/** QA D3303: marked for home, written, not signed yet: listed apart, it reaches the summary once signed. */
const AWAITING_SIGNATURE = new Set(['DRAFT', 'PENDING_SIGNATURE']);

export function awaitsSignatureForHome(
  rx: Pick<PrescriptionResponse, 'takeHome' | 'status'>,
): boolean {
  return !!rx.takeHome && AWAITING_SIGNATURE.has(String(rx.status ?? '').toUpperCase());
}
