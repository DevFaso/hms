import { PatientRegimenPipe } from '../shared/pipes/patient-regimen.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { personInitials } from '../shared/person-initials';
import { CollectionValuesComponent } from './collection-values/collection-values.component';
import { foldSearchText } from '../shared/person-search';
import { PortalWriteDirective } from '../patient-portal/portal-write.directive';
import { ElapsedPipe } from '../shared/pipes/elapsed.pipe';
import { LabValuePipe, LabRangePipe } from '../shared/pipes/lab-value.pipe';
import { DayMonthPipe } from '../shared/pipes/day-month.pipe';
import { PersonNamePipe, personName } from '../shared/pipes/person-name.pipe';
import { currentMedications } from '../patient-portal/current-medications';
import { isUpcomingAppointment } from '../patient-portal/upcoming-appointment';
import {
  ChangeDetectionStrategy,
  Component,
  OnDestroy,
  OnInit,
  computed,
  effect,
  viewChildren,
  inject,
  signal,
  untracked,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { CfaPipe } from '../shared/pipes/cfa.pipe';
import { Router, RouterLink, Routes } from '@angular/router';
import { AuthService } from '../auth/auth.service';
import { HospitalService } from '../services/hospital.service';
import { PermissionService } from '../core/permission.service';
import { PLATFORM_REGISTRY_UI } from '../core/platform-registry-ui';
import { AppointmentService, AppointmentResponse } from '../services/appointment.service';
import { BillingService, BillingInvoiceResponse } from '../services/billing.service';
import { CashSessionService } from '../services/cash-session.service';
import { actionRoles } from '../core/action-permissions';
import { PatientService, PatientResponse } from '../services/patient.service';
import {
  DashboardService,
  DashboardKPI,
  ClinicalAlert,
  InboxCounts,
  OnCallStatus,
  RoomedPatient,
  CriticalStrip,
  DoctorWorklistItem,
  PatientFlowItem,
  ClinicalInboxItem,
  DoctorResultQueueItem,
  PatientSnapshot,
  HospitalAdminSummary,
  HospitalAdminAuditSnippet,
  DepartmentStaffingRow,
  ConsultBacklogItem,
  AuditDayCount,
  InvoiceAgingBuckets,
  InvoiceAgingBucket,
  IntegrationStatusRow,
  LicenseExpiryAlert,
  LeaveMetrics,
  PaymentTrendPoint,
  PaymentMethodBreakdown,
  WriteOffSummary,
  BedOccupancy,
  WardOccupancyRow,
  LabDirectorDashboard,
  QualityManagerDashboard,
  LabOpsSummary,
} from '../services/dashboard.service';
import {
  PatientPortalService,
  HealthSummaryDTO,
  PortalAppointment,
  MedicationSummary,
  LabResultSummary,
  VitalSignSummary,
  PortalInvoice,
  CareTeamDTO,
} from '../services/patient-portal.service';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { LabCorrectionBadgeComponent } from '../lab/shared/lab-correction-badge.component';
import { forkJoin, Subscription } from 'rxjs';
import { debounceTime } from 'rxjs/operators';
import { PatientTrackerWsService } from '../services/patient-tracker-ws.service';
import { DoctorWorklistComponent } from './doctor-worklist/doctor-worklist';
import { DoctorPatientFlowComponent } from './doctor-patient-flow/doctor-patient-flow';
import { DoctorResultsPanelComponent } from './doctor-results-panel/doctor-results-panel';
import { PatientSnapshotDrawerComponent } from './patient-snapshot-drawer/patient-snapshot-drawer';
import { InBasketPanelComponent } from './in-basket-panel/in-basket-panel';
import { UrgentAlertsBannerComponent } from '../shared/urgent-alerts/urgent-alerts-banner.component';
import { UrgentAlertsService } from '../services/urgent-alerts.service';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';
import { ConnectivityService } from '../core/connectivity.service';
import { RecoveryReread } from '../core/recovery-reread';
import { UnreadZeroDirective } from '../shared/unread/unread-zero.directive';
import {
  EncounterService,
  EncounterResponse,
  isInpatientStay,
} from '../services/encounter.service';
import { InventoryItemResponse, PharmacyService } from '../services/pharmacy.service';
import { countUnit } from '../shared/pipes/count-unit.pipe';
import { PluralKeyPipe } from '../shared/i18n/plural-key';
import { RefillApprovalService } from '../services/refill-approval.service';
import { ImagingService, type ImagingOrderResponse } from '../services/imaging.service';
import { LabService } from '../services/lab.service';
import { HttpErrorResponse } from '@angular/common/http';
import { ToastService } from '../core/toast.service';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { localDateString } from '../shared/date-utils';
import { EnumLabelService } from '../core/enum-label.service';
import { RoleContextService } from '../core/role-context.service';
import { NavAccessService } from '../core/nav-access.service';
import { OnboardingChecklistComponent } from '../shared/onboarding-checklist/onboarding-checklist.component';
import { OrganisationTotalsComponent } from '../shared/organisation-totals/organisation-totals.component';
import {
  CredentialRenewalComponent,
  CredentialRenewalTarget,
} from './credential-renewal/credential-renewal.component';

import { clockTimeOptions, currentLocale, formatCfa } from '../shared/i18n/app-locale';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { ClockTimePipe } from '../shared/pipes/clock-time.pipe';
import { MeasurePipe } from '../shared/pipes/measure.pipe';
import { patientSearchState } from '../shared/patient-search-handoff';
import { countLabOrdersIn, isOpenLabOrderState } from '../lab/shared/lab-order-state';
import { displayTimeZone, hospitalClock, inHospitalZone } from '../shared/hospital-clock';
import { HospitalDayService } from '../shared/hospital-day.service';
// ── Local interfaces ────────────────────────────────────────────────────────

interface QuickAction {
  icon: string;
  label: string;
  route: string;
  queryParams?: Record<string, string>;
  color: string;
  bgColor: string;
  description: string;
}

interface ScheduleSlot {
  time: string;
  patientName: string;
  reason: string;
  status: AppointmentResponse['status'];
  id: string;
  isNow: boolean;
}

export interface StatCard {
  key: string;
  label: string;
  value: number | string;
  icon: string;
  color: string;
  bgColor: string;
  route?: string;
  trend?: 'up' | 'down' | 'stable';
  delta?: number;
  suffix?: string;
}

interface NavTile {
  icon: string;
  label: string;
  route: string;
  color: string;
  bg: string;
  count?: number;
}

// ────────────────────────────────────────────────────────────────────────────

export { currentMedications };

/** QA D6105 (r94): the lab-ops summary's per-status counts, keyed by the order status they count. */
export function labOpsStatusCounts(s: LabOpsSummary): Record<string, number> {
  return {
    ORDERED: s.statusOrdered ?? 0,
    PENDING: s.statusPending ?? 0,
    COLLECTED: s.statusCollected ?? 0,
    RECEIVED: s.statusReceived ?? 0,
    IN_PROGRESS: s.statusInProgress ?? 0,
    RESULTED: s.statusResulted ?? 0,
    VERIFIED: s.statusVerified ?? 0,
  };
}

/** QA OFF-04: the reads of the dashboard a figure can be counted from. */
export type DashboardSource =
  | 'hospitalAdmin'
  | 'labDirector'
  | 'labOps'
  | 'dispense'
  | 'stock'
  | 'refill'
  | 'claims'
  | 'imaging'
  | 'quality'
  | 'clinical'
  | 'criticalStrip'
  | 'worklist'
  | 'patientFlow'
  | 'inbox'
  | 'appointments'
  | 'recentPatients'
  | 'billing'
  | 'billingOverdue'
  | 'tills'
  | 'portal'
  | 'portalAppointments'
  | 'portalMedications'
  | 'portalLabResults'
  | 'portalInvoices';

/**
 * QA D4906 (r82): the « Alertes de sécurité » tile counts the critical laboratory results AND the urgent alerts of
 * the escalation ladder that wait on the reader. It read 1 (and 0 for the médecin-chef) beside a banner of 17 (and 7)
 * urgent alerts. It opens the in-basket, where both are acknowledged.
 */
export function safetyAlertsCard(
  label: string,
  criticalResults: number,
  urgentAlerts: number,
): StatCard {
  const value = (criticalResults ?? 0) + (urgentAlerts ?? 0);
  return {
    key: 'safety_alerts',
    label,
    value,
    icon: 'emergency',
    color: value > 0 ? '#dc2626' : '#64748b',
    bgColor: value > 0 ? '#fee2e2' : '#f1f5f9',
    route: '/in-basket',
  };
}

@Component({
  selector: 'app-dashboard',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    PatientRegimenPipe,
    UnreadZeroDirective,
    DateTimePipe,
    CollectionValuesComponent,
    PortalWriteDirective,
    ElapsedPipe,
    MeasurePipe,
    LabValuePipe,
    LabRangePipe,
    DayMonthPipe,
    PersonNamePipe,
    LabCorrectionBadgeComponent,
    ClockTimePipe,
    ServerTimePipe,
    CommonModule,
    RouterLink,
    TranslatePipe,
    PluralKeyPipe,
    DoctorWorklistComponent,
    DoctorPatientFlowComponent,
    DoctorResultsPanelComponent,
    PatientSnapshotDrawerComponent,
    InBasketPanelComponent,
    UrgentAlertsBannerComponent,
    EnumLabelPipe,
    CredentialRenewalComponent,
    CfaPipe,
    OnboardingChecklistComponent,
    OrganisationTotalsComponent,
  ],
  templateUrl: './dashboard.html',
  styleUrl: './dashboard.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DashboardComponent implements OnInit, OnDestroy {
  private readonly wardLabels = inject(EnumLabelService);
  showWardSubtype(name: string, type: string): boolean {
    return (
      !!type && foldSearchText(name) !== foldSearchText(this.wardLabels.transform(type, 'wardType'))
    );
  }

  // ── DI ───────────────────────────────────────────────────────
  private readonly auth = inject(AuthService);
  private readonly platformRegistryUi = inject(PLATFORM_REGISTRY_UI);
  private readonly hospitalDay = inject(HospitalDayService);
  private readonly enumLabels = inject(EnumLabelService);
  private readonly hospitalService = inject(HospitalService);
  readonly permissions = inject(PermissionService);
  private readonly appointmentService = inject(AppointmentService);
  private readonly billingService = inject(BillingService);
  private readonly cashSessions = inject(CashSessionService);
  private readonly patientService = inject(PatientService);
  private readonly router = inject(Router);
  private readonly dashboardService = inject(DashboardService);
  private readonly portalService = inject(PatientPortalService);
  private readonly encounterService = inject(EncounterService);
  private readonly toast = inject(ToastService);
  private readonly labService = inject(LabService);
  private readonly translate = inject(TranslateService);
  private readonly trackerWs = inject(PatientTrackerWsService);
  private readonly pharmacyService = inject(PharmacyService);
  private readonly refillApproval = inject(RefillApprovalService);
  private readonly imagingService = inject(ImagingService);
  private readonly roleContext = inject(RoleContextService);
  /** QA r65 D2761: what the acting role can open, as the sidebar decides it. */
  private readonly navAccess = inject(NavAccessService);

  /**
   * False for a super-admin in global view, and for any account whose
   * hospital has not resolved. The review queue and the snapshot drawer are
   * both refused by the backend in that state, so both say so.
   */
  readonly hasHospitalScope = this.roleContext.hasHospitalScope;

  /**
   * Bumps every time the active language changes. Reading this signal inside a
   * `computed()` makes the array re-evaluate so localized labels follow the
   * language switch without forcing a component re-mount.
   */
  private readonly langTick = signal(0);
  private langSub?: Subscription;
  private wsEventsSub?: Subscription;
  /** The hospital this component holds a tracker-socket claim for, if any. */
  private wsConnectedHospitalId: string | null = null;
  /** Collapse bursts of tracker events into a single panel refetch. */
  private static readonly WS_REFRESH_DEBOUNCE_MS = 2_500;

  // ── Time & Identity ──────────────────────────────────────────
  greeting = signal('');
  userName = signal('');
  userTitle = signal('');
  currentTime = signal(this.formatTime(new Date()));
  todayLabel = signal(this.formatTodayLabel(this.translate.getCurrentLang()));
  private clockInterval?: ReturnType<typeof setInterval>;

  // ── Loading States ───────────────────────────────────────────
  loading = signal(true);
  scheduleLoading = signal(true);

  // ── Role flags (signals) ─────────────────────────────────────
  isSuperAdmin = signal(false);
  isHospitalAdmin = signal(false);
  isDoctor = signal(false);
  isNurse = signal(false);
  isMidwife = signal(false);
  isReceptionist = signal(false);
  isLabScientist = signal(false);
  isLabManager = signal(false);
  isLabDirector = signal(false);
  isQualityManager = signal(false);
  isPharmacist = signal(false);
  isRadiologist = signal(false);
  isBillingSpecialist = signal(false);
  isAccountant = signal(false);
  isPatient = signal(false);

  /** True for DOCTOR / NURSE / MIDWIFE — gets clinical workspace layout */
  isClinician = computed(() => this.isDoctor() || this.isNurse() || this.isMidwife());

  /** True for anyone who has View Appointments permission but is not a clinician */
  isSchedulingRole = computed(
    () => !this.isClinician() && this.permissions.hasPermission('View Appointments'),
  );

  // ── Hospital-Admin data ────────────────────────────────────
  hospitalAdminSummary = signal<HospitalAdminSummary | null>(null);

  // ── Lab Director data ─────────────────────────────────────
  labDirectorDashboard = signal<LabDirectorDashboard | null>(null);

  // ── Quality Manager data ──────────────────────────────────
  qualityManagerDashboard = signal<QualityManagerDashboard | null>(null);

  // ── Lab bench stat strip (role audit D2) ──────────────────
  // The lab view's three stat cards were hardcoded em-dashes; these come from
  // /dashboard/lab-ops/summary, which D2 also opened to the bench roles that
  // actually see this view.
  labOpsSummary = signal<LabOpsSummary | null>(null);
  /**
   * D107: orders still waiting on the bench - placed, pending, collected or
   * received - the same set as the lab page's pending tab, less IN_PROGRESS,
   * which has its own card. It read statusPending alone, and a new order is
   * ORDERED, so the card said 0 with a queue full of work.
   */
  readonly labPendingCount = computed(() => {
    const s = this.labOpsSummary();
    if (!s) return null;
    // QA D6105 (r94): the lab page's « En cours »: every state the laboratory still owes, validation included,
    // read through the lab page's own state vocabulary (it read 21 here and 24 there).
    return countLabOrdersIn(labOpsStatusCounts(s), isOpenLabOrderState);
  });
  /** QA D6105 (r94): the lab page's « En attente de validation » card, by the same rule. */
  readonly labAwaitingValidationCount = computed(() => {
    const s = this.labOpsSummary();
    if (!s) return null;
    return countLabOrdersIn(labOpsStatusCounts(s), (state) => state === 'AWAITING_VALIDATION');
  });

  // ── Work-queue counts (role audit D1 + D2) ────────────────
  // Exact totals, read from the paginated endpoints with size=1 so the count
  // costs one row rather than a page of rows nothing renders.
  dispenseQueueCount = signal<number | null>(null);
  /**
   * QA D4200 (r81): the items at or under their reorder threshold, for the store manager and the
   * inventory clerk. They receive the low-stock alerts and their dashboard was the generic « Votre
   * tableau de bord se remplira… » with no stock on it. Null: not read (another role, or the read failed).
   */
  stockAlerts = signal<InventoryItemResponse[] | null>(null);
  stockOutCount = computed(
    () => (this.stockAlerts() ?? []).filter((item) => Number(item.quantityOnHand) <= 0).length,
  );
  /** The first low items, the emptiest first; the inventory page lists them all. */
  stockAlertsShown = computed(() =>
    [...(this.stockAlerts() ?? [])]
      .sort((a, b) => Number(a.quantityOnHand) - Number(b.quantityOnHand))
      .slice(0, 6),
  );

  /** « 5 flacons »: what an item holds, its unit in the plural when counted so. */
  stockHeld(item: InventoryItemResponse): string {
    return countUnit(item.quantityOnHand, item.unit);
  }

  // ── Stock keeper workflow tiles (QA D4200) ───────────────────
  stockWorkflowTiles = computed<NavTile[]>(() => {
    this.langTick();
    return [
      {
        icon: 'inventory_2',
        label: this.t('NAV.PHARMACY_INVENTORY'),
        route: '/pharmacy/inventory',
        color: '#0e7c6b',
        bg: '#ccebe4',
      },
      {
        icon: 'add_box',
        label: this.t('NAV.GOODS_RECEIPT'),
        route: '/pharmacy/goods-receipt',
        color: '#9333ea',
        bg: '#f3e8ff',
      },
      {
        icon: 'swap_vert',
        label: this.t('NAV.STOCK_ADJUSTMENT'),
        route: '/pharmacy/stock-adjustment',
        color: '#dc2626',
        bg: '#fee2e2',
      },
      {
        icon: 'fact_check',
        label: this.t('NAV.STOCK_COUNT'),
        route: '/pharmacy/stock-count',
        color: '#059669',
        bg: '#d1fae5',
      },
      {
        icon: 'query_stats',
        label: this.t('NAV.STOCK_CONSUMPTION'),
        route: '/pharmacy/consumption',
        color: '#dc2626',
        bg: '#fee2e2',
      },
      {
        icon: 'local_police',
        label: this.t('NAV.CONTROLLED_REGISTER'),
        route: '/pharmacy/controlled-register',
        color: '#d97706',
        bg: '#fef3c7',
      },
    ].filter((t) => this.canAccessRoute(t.route));
  });
  refillPendingCount = signal<number | null>(null);
  pharmacyClaimsCount = signal<number | null>(null);
  isImagingTechnician = computed(() => this.auth.hasAnyRole(['ROLE_IMAGING_TECHNICIAN']));
  imagingTechnicianOrders = signal<ImagingOrderResponse[]>([]);
  imagingTechnicianLoading = signal(false);
  imagingTechnicianError = signal(false);
  private imagingTechnicianRequest = 0;
  imagingPendingCount = signal<number | null>(null);
  imagingAwaitingReportCount = signal<number | null>(null);

  // ── Clinical Dashboard data ───────────────────────────────────
  kpis = signal<DashboardKPI[]>([]);
  alerts = signal<ClinicalAlert[]>([]);
  inboxCounts = signal<InboxCounts | null>(null);
  onCallStatus = signal<OnCallStatus | null>(null);
  roomedPatients = signal<RoomedPatient[]>([]);

  // ── Physician Cockpit data ───────────────────────────────────
  criticalStrip = signal<CriticalStrip | null>(null);
  worklistItems = signal<DoctorWorklistItem[]>([]);
  patientFlowData = signal<Record<string, PatientFlowItem[]>>({});
  inboxItems = signal<ClinicalInboxItem[]>([]);
  resultQueue = signal<DoctorResultQueueItem[]>([]);
  /** The review-queue read failed; the panel says so instead of "all reviewed". */
  resultQueueError = signal(false);
  /** A read is in flight; the panel shows a spinner, not an empty state. */
  resultQueueLoading = signal(false);
  /**
   * Result ids with an acknowledge in flight. The row is only removed once
   * the server has taken it, so without this a physician on a slow link
   * clicks ✓ repeatedly and sends the same POST several times.
   */
  acknowledgingResults = signal<string[]>([]);
  /**
   * Which review-queue read is the current one.
   *
   * Two independent triggers can overlap — the panel's Retry and the
   * dashboard's own Refresh — and a slow FAILING read landing after a fast
   * successful one would replace freshly fetched rows with an error card that
   * nothing re-reads. Only the latest request may write.
   */
  private resultQueueRequest = 0;
  patientSnapshot = signal<PatientSnapshot | null>(null);
  snapshotDrawerOpen = signal(false);
  /** A snapshot read is in flight; the drawer says so rather than opening blank. */
  snapshotLoading = signal(false);
  /**
   * Why the drawer has no snapshot, when it has none.
   *
   * `GET /me/patients/{id}/snapshot` is scoped now, and refuses with a 404
   * when no hospital resolves. The drawer used to close itself on any
   * failure, which is the same anti-pattern as an empty list: a refusal
   * rendered as nothing at all, indistinguishable from a mis-click.
   *
   * Three states, because they have three remedies and only one of them is
   * "try again":
   *
   * - NO_SCOPE is decided on the client BEFORE the request. The backend's 404
   *   for an unresolved scope is deliberately the same answer it gives for a
   *   patient that does not exist, so the status code cannot tell them apart
   *   and only the client knows it never had a scope to send. Remedy: pick a
   *   hospital.
   * - NOT_HERE is a 404 from a read that DID carry a scope: the patient is not
   *   reachable in this hospital, because #742 refuses rather than reading
   *   patient-wide. Retrying can only reproduce it, so no Retry is offered.
   * - FAILED is everything else — an outage, a 5xx, a dropped connection —
   *   and is the only one worth retrying.
   */
  snapshotError = signal<'NO_SCOPE' | 'NOT_HERE' | 'FAILED' | null>(null);
  /** The patient the drawer is showing (or failed to show), so Retry can ask again. */
  private snapshotPatientId: string | null = null;
  /** Which snapshot read is the current one; a stale answer must not open a drawer. */
  private snapshotRequest = 0;
  specialization = signal<string | null>(null);
  departmentName = signal<string | null>(null);
  /** Name of the caller's active hospital, shown as a chip in the clinician hero. */
  hospitalName = signal<string | null>(null);
  tasksToComplete = computed(() => this.inboxCounts()?.tasksToComplete ?? 0);

  // ── Inbox accordion collapse state ──────────────────────────
  inboxCollapsedSections = signal<Set<string>>(new Set());

  readonly _inboxCategoryOrder = [
    'MESSAGE',
    'CRITICAL_RESULT',
    'CONSULT_REQUEST',
    'DOCUMENT_TO_SIGN',
    'REFILL_REQUEST',
    'PHARMACY_CLARIFICATION',
    'TASK',
  ];
  /** Translation keys keyed by inbox category code. */
  readonly _inboxLabelKeys: Record<string, string> = {
    MESSAGE: 'DASHBOARD.MESSAGES',
    CRITICAL_RESULT: 'DASHBOARD.CRITICAL_RESULTS',
    CONSULT_REQUEST: 'DASHBOARD.CONSULT_REQUESTS',
    DOCUMENT_TO_SIGN: 'DASHBOARD.DOCUMENTS_TO_SIGN',
    REFILL_REQUEST: 'DASHBOARD.REFILL_REQUESTS',
    PHARMACY_CLARIFICATION: 'DASHBOARD.PHARMACY_CLARIFICATIONS',
    TASK: 'DASHBOARD.TASKS',
  };
  readonly _inboxIcons: Record<string, string> = {
    MESSAGE: 'chat',
    CRITICAL_RESULT: 'science',
    CONSULT_REQUEST: 'forum',
    DOCUMENT_TO_SIGN: 'draw',
    REFILL_REQUEST: 'medication',
    PHARMACY_CLARIFICATION: 'local_pharmacy',
    TASK: 'task_alt',
  };

  inboxGrouped = computed(() => {
    this.langTick();
    const groups = new Map<string, ClinicalInboxItem[]>();
    for (const item of this.inboxItems()) {
      const cat = item.category;
      if (!groups.has(cat)) groups.set(cat, []);
      groups.get(cat)!.push(item);
    }
    return this._inboxCategoryOrder
      .filter((cat) => groups.has(cat))
      .map((cat) => ({
        category: cat,
        label: this.t(this._inboxLabelKeys[cat] ?? cat),
        icon: this._inboxIcons[cat] ?? 'assignment',
        items: groups.get(cat)!,
      }));
  });

  // ── Schedule & Patients ───────────────────────────────────────
  todayAppointments = signal<AppointmentResponse[]>([]);
  recentPatients = signal<PatientResponse[]>([]);

  // ── Billing snapshot (fallback view: accountant / billing specialist) ──
  billingRecentInvoices = signal<BillingInvoiceResponse[]>([]);
  /** QA D6202 (r94): the overdue invoices themselves, listed under the « Factures en retard » count. */
  billingOverdueInvoices = signal<BillingInvoiceResponse[]>([]);
  billingOverdueCount = signal(0);
  billingOverdueTotal = signal(0);
  billingSnapshotLoaded = signal(false);
  /**
   * QA D6207 (r94): tills still open from a business day already over, for the roles that supervise
   * the tills (« Caisses du jour »); null until read, or when the role does not supervise them.
   */
  tillsLeftOpen = signal<number | null>(null);
  /** QA D6200 (r94): the overdue worklist is read only by the roles its endpoint admits. */
  readonly canReadOverdue = (): boolean =>
    this.roleContext.hasAnyActiveRole(actionRoles('billingOverdueList'));
  private readonly canSuperviseTills = (): boolean =>
    this.roleContext.hasAnyActiveRole(actionRoles('cashSessionsSupervise'));

  // ── Patient Portal data ──────────────────────────────────────
  healthSummary = signal<HealthSummaryDTO | null>(null);
  myAppointments = signal<PortalAppointment[]>([]);
  myMedications = signal<MedicationSummary[]>([]);
  myLabResults = signal<LabResultSummary[]>([]);
  myVitals = signal<VitalSignSummary[]>([]);
  myInvoices = signal<PortalInvoice[]>([]);
  myCareTeam = signal<CareTeamDTO | null>(null);

  // ────────────────────────────────────────────────────────────
  // COMPUTED — DERIVED STATE
  // ────────────────────────────────────────────────────────────

  readonly walkIns = signal<EncounterResponse[]>([]);
  readonly walkInsError = signal(false);
  readonly walkInsLoading = signal(false);
  private walkInsRequest = 0;
  private appointmentRequest = 0;
  readonly appointmentsError = signal(false);
  readonly appointmentsLoading = signal(false);
  readonly nurseQueueUnavailable = computed(
    () =>
      this.walkInsLoading() ||
      this.walkInsError() ||
      this.appointmentsLoading() ||
      this.appointmentsError(),
  );
  readonly patientsTodayCount = computed(
    () => this.todayAppointments().length + this.walkIns().length,
  );

  scheduleSlots = computed<ScheduleSlot[]>(() => {
    // r100: the slots are the hospital's wall times, so "now" is the hospital's clock too.
    const now = hospitalClock();
    const nowMins = now.hour * 60 + now.minute;
    return this.todayAppointments().map((appt) => {
      const [h, m] = appt.startTime.split(':').map(Number);
      const slotMins = h * 60 + (m || 0);
      return {
        id: appt.id,
        time: appt.startTime,
        patientName: appt.patientName,
        reason: appt.reason ?? '',
        status: appt.status,
        isNow: appt.status === 'IN_PROGRESS' || Math.abs(slotMins - nowMins) < 30,
      };
    });
  });

  unacknowledgedAlerts = computed(() => this.alerts().filter((a) => !a.acknowledged));
  /**
   * QA D4101 (r81): the « alertes » tile counts the urgent alerts of the escalation ladder that wait on the
   * reader too. It said « 0 alertes » beside twenty-one unread urgent items in her in-basket.
   */
  readonly urgentAlertsWaiting = inject(UrgentAlertsService).waiting;
  /** QA OFF-04: one of this dashboard's reads got no answer: its figures are unknown, not zero. */
  private readonly unreadSources = signal<ReadonlySet<DashboardSource>>(new Set());
  private readonly urgentAlerts = inject(UrgentAlertsService);
  private readonly urgentAlertsUnread = this.urgentAlerts.mineUnread;
  readonly dataUnread = computed(() => this.unreadSources().size > 0 || this.urgentAlertsUnread());

  /**
   * Whether one of the reads a figure is counted from got no answer. Each figure names its own
   * reads: a zero that was read stays a zero when another read of the dashboard failed.
   */
  unreadOf(...sources: (DashboardSource | 'urgentAlerts')[]): boolean {
    const unread = this.unreadSources();
    return sources.some((source) =>
      source === 'urgentAlerts' ? this.urgentAlertsUnread() : unread.has(source),
    );
  }

  /** The reads behind a card of the physician's strip: the safety tile also counts the urgent alerts. */
  statUnread(key: string): boolean {
    return key === 'safety_alerts'
      ? this.unreadOf('criticalStrip', 'urgentAlerts')
      : this.unreadOf('criticalStrip');
  }

  /** A read got no answer (no connection, a server error): its figures are unknown. A refusal (4xx) is an answer. */
  private noteUnread(err: unknown, source: DashboardSource): void {
    const status = err instanceof HttpErrorResponse ? err.status : 0;
    if (status >= 400 && status < 500) return;
    this.loadFailures?.add(source);
    this.unreadSources.update((unread) => new Set(unread).add(source));
  }

  /** A read outside the page load answered: its figures and rows are current again. */
  private noteRead(source: DashboardSource): void {
    if (!this.unreadSources().has(source)) return;
    this.unreadSources.update((unread) => {
      const left = new Set(unread);
      left.delete(source);
      return left;
    });
  }

  /**
   * QA OFF-12: the connection is back while a notice says a read failed: the dashboard is read
   * again (the urgent alerts with it), without waiting for the reader to press « retry ».
   */
  private readonly connectivity = inject(ConnectivityService);
  private readonly rereadWhenBackOnline = (() => {
    const connectivity = this.connectivity;
    let before = connectivity.state();
    return effect(() => {
      const state = connectivity.state();
      const was = before;
      before = state;
      if (state !== 'online' || was === 'online') return;
      untracked(() => this.recoveryReread.recovered());
    });
  })();

  /**
   * Review of #1941: bounded (one re-read at a recovery, then a growing delay), and a background
   * read: on a partial connection each answer of the re-read said « back online » and started
   * the next one, over a loading state, without end.
   */
  private readonly recoveryReread = new RecoveryReread({
    read: () => this.reloadDashboard(true),
    wanted: () => this.dataUnread(),
    online: () => this.connectivity.state() === 'online',
    firstMs: 30_000,
    maxMs: 300_000,
    later: true,
  });
  private readonly inBaskets = viewChildren(InBasketPanelComponent);
  /** The current load reads over what is on screen: no loading state, no list emptied first. */
  private quietLoad = false;
  private loadSeq = 0;
  /** The sources that failed since the current load began. */
  private loadFailures: Set<DashboardSource> | null = null;

  /** Reads the dashboard again (the « could not be read » notice's retry). */
  reloadDashboard(background = false): void {
    // The urgent alerts are read by their own service: a retry reads them again too, or the
    // notice would stay (and the alerts unread) after everything else was read.
    if (this.urgentAlertsUnread()) this.urgentAlerts.refreshMine();
    if (background) {
      // The in-basket reads itself; in the background only a panel that says it failed asks again.
      for (const panel of this.inBaskets()) {
        if (panel.loadError() || panel.summaryError()) panel.refresh();
      }
    }
    this.loadDashboardData(background);
  }

  readonly alertsWaiting = computed(
    () => this.unacknowledgedAlerts().length + this.urgentAlertsWaiting(),
  );
  criticalAlerts = computed(() =>
    this.unacknowledgedAlerts().filter((a) => a.severity === 'CRITICAL'),
  );

  completedToday = computed(
    () => this.todayAppointments().filter((a) => a.status === 'COMPLETED').length,
  );
  /** QA D945: today's appointments whose patient is checked in and waiting. */
  checkedInToday = computed(
    () => this.todayAppointments().filter((a) => a.status === 'CHECKED_IN').length,
  );
  pendingToday = computed(
    () =>
      this.todayAppointments().filter((a) => a.status === 'SCHEDULED' || a.status === 'CONFIRMED')
        .length,
  );
  inProgressNow = computed(
    () => this.todayAppointments().filter((a) => a.status === 'IN_PROGRESS').length,
  );

  totalInboxCount = computed(() => {
    const ic = this.inboxCounts();
    if (!ic) return 0;
    return (
      (ic.unreadMessages ?? 0) +
      (ic.pendingRefills ?? 0) +
      (ic.pendingResults ?? 0) +
      (ic.tasksToComplete ?? 0) +
      (ic.documentsToSign ?? 0)
    );
  });

  scheduleProgress = computed(() => {
    const total = this.todayAppointments().length;
    if (total === 0) return 0;
    return Math.round((this.completedToday() / total) * 100);
  });

  progressOffset = computed(() => {
    const radius = 34;
    const circ = 2 * Math.PI * radius;
    return circ - (this.scheduleProgress() / 100) * circ;
  });

  // ── Hero gradient class (role-specific) ─────────────────────
  heroGradientClass = computed(() => {
    if (this.isPatient()) return 'hero-gradient-patient';
    if (this.isHospitalAdmin()) return 'hero-gradient-hospital-admin';
    if (this.isDoctor()) return 'hero-gradient-doctor';
    if (this.isNurse() || this.isMidwife()) return 'hero-gradient-nurse';
    if (this.isReceptionist()) return 'hero-gradient-receptionist';
    if (this.isLabDirector()) return 'hero-gradient-lab-director';
    if (this.isQualityManager()) return 'hero-gradient-quality-manager';
    if (this.isLabScientist()) return 'hero-gradient-lab';
    if (this.isPharmacist()) return 'hero-gradient-pharmacist';
    if (this.isRadiologist()) return 'hero-gradient-radiologist';
    return 'hero-gradient-default';
  });

  /**
   * Single authoritative view selector — prevents multiple dashboard sections
   * rendering simultaneously when a user has more than one role.
   * Priority matches heroGradientClass / roleLabel ordering.
   */
  activeView = computed<
    | 'orgadmin'
    | 'hospitaladmin'
    | 'doctor'
    | 'nurse'
    | 'receptionist'
    | 'lab-director'
    | 'quality-manager'
    | 'lab'
    | 'pharmacist'
    | 'radiologist'
    | 'patient'
    | 'fallback'
  >(() => {
    if (this.isPatient()) return 'patient';
    // Platform admin rules 2026-11-20, rule 1b: the organisation's administrator
    // has its own view (staff, assignments, totals). The hospital admin's view is
    // built on counters and lists of patients' activity, which it does not read.
    if (this.actsAsPlainAdmin()) return 'orgadmin';
    if (this.isHospitalAdmin()) return 'hospitaladmin';
    if (this.isDoctor()) return 'doctor';
    if (this.isNurse() || this.isMidwife()) return 'nurse';
    if (this.isReceptionist()) return 'receptionist';
    if (this.isLabDirector()) return 'lab-director';
    if (this.isQualityManager()) return 'quality-manager';
    // Lab managers get the lab view rather than the generic fallback — the
    // role previously had no flag at all (2026-08-23 role audit).
    if (this.isLabScientist() || this.isLabManager()) return 'lab';
    if (this.isPharmacist()) return 'pharmacist';
    if (this.isRadiologist()) return 'radiologist';
    return 'fallback';
  });

  /**
   * Views that render the Quick Actions strip, which already carries New
   * Appointment / Start Encounter / Register Patient. The hero shows those
   * shortcuts only where no strip does, so nothing is on the page twice.
   */
  hasQuickActionsStrip = computed(
    () =>
      (['hospitaladmin', 'doctor', 'nurse', 'receptionist'] as string[]).includes(
        this.activeView(),
      ) && this.quickActions().length > 0,
  );

  /** The acting role is ROLE_ADMIN (the token carries it and not the hospital admin's). */
  private actsAsPlainAdmin(): boolean {
    const active = this.roleContext.activeRole;
    if (active) return active === 'ROLE_ADMIN';
    return this.auth.hasAnyRole(['ROLE_ADMIN']) && !this.auth.hasAnyRole(['ROLE_HOSPITAL_ADMIN']);
  }

  /**
   * QA r65 D2731: the hospital whose onboarding checklist this dashboard
   * shows: the hospital admin's own (the server admits that role and the
   * super-admin only, and the super-admin lands on the Control Tower).
   */
  readonly checklistHospitalId = computed<string | null>(() => {
    const active = this.roleContext.activeRole;
    const hospitalAdmin = active
      ? active === 'ROLE_HOSPITAL_ADMIN'
      : this.auth.hasAnyRole(['ROLE_HOSPITAL_ADMIN']);
    return hospitalAdmin ? this.roleContext.effectiveHospitalIdForRequest() : null;
  });

  /**
   * Platform admin rules 2026-11-20, rules 1a and 1b: what the organisation
   * admin does from its dashboard. Each is offered only where the sidebar
   * offers the page (QA r65 D2761).
   */
  readonly organisationAdminActions = computed<QuickAction[]>(() => {
    this.langTick();
    const actions: QuickAction[] = [
      {
        icon: 'person_add',
        label: this.t('NAV.USERS'),
        description: this.t('PLATFORM_SETUP.ORG_ADMIN.ACTION_USERS'),
        route: '/users',
        color: '#0e7c6b',
        bgColor: '#d1fae5',
      },
      {
        icon: 'assignment_ind',
        label: this.t('NAV.ASSIGNMENTS'),
        description: this.t('PLATFORM_SETUP.ORG_ADMIN.ACTION_ASSIGNMENTS'),
        route: '/admin-assignments',
        color: '#1d4ed8',
        bgColor: '#dbeafe',
      },
    ];
    return actions.filter((action) => this.canOpen(action.route));
  });

  // ── Role display label ────────────────────────────────────────
  roleLabel = computed(() => {
    this.langTick();
    if (this.isPatient()) return this.t('DASHBOARD.ROLE.PATIENT');
    if (this.isSuperAdmin()) return this.t('DASHBOARD.ROLE.SUPER_ADMIN');
    // QA r65 D2763: ROLE_ADMIN is an administrator, not « ADMINISTRATEUR HÔPITAL ».
    if (this.actsAsPlainAdmin()) return this.t('PLATFORM_SETUP.ROLE_ADMIN');
    if (this.isHospitalAdmin()) return this.t('DASHBOARD.ROLE.HOSPITAL_ADMIN');
    if (this.isDoctor()) return this.t('DASHBOARD.ROLE.DOCTOR');
    if (this.isMidwife()) return this.t('DASHBOARD.ROLE.MIDWIFE');
    if (this.isNurse()) return this.t('DASHBOARD.ROLE.NURSE');
    if (this.isReceptionist()) return this.t('DASHBOARD.ROLE.RECEPTIONIST');
    if (this.isLabDirector()) return this.t('DASHBOARD.ROLE.LAB_DIRECTOR');
    if (this.isQualityManager()) return this.t('DASHBOARD.ROLE.QUALITY_MANAGER');
    if (this.isLabManager()) return this.t('DASHBOARD.ROLE.LAB_MANAGER');
    // Technician before the shared lab flag so they get their own label.
    if (this.auth.hasAnyRole(['ROLE_LAB_TECHNICIAN'])) {
      return this.t('DASHBOARD.ROLE.LAB_TECHNICIAN');
    }
    if (this.isLabScientist()) return this.t('DASHBOARD.ROLE.LAB_SCIENTIST');
    if (this.isPharmacist()) return this.t('DASHBOARD.ROLE.PHARMACIST');
    if (this.isRadiologist()) return this.t('DASHBOARD.ROLE.RADIOLOGIST');
    if (this.isBillingSpecialist()) return this.t('DASHBOARD.ROLE.BILLING_SPECIALIST');
    if (this.isAccountant()) return this.t('DASHBOARD.ROLE.ACCOUNTANT');
    // Named specialties that land on the fallback view still deserve their
    // own badge instead of the generic "Staff" (2026-08-23 role audit).
    if (this.auth.hasAnyRole(['ROLE_PHARMACY_VERIFIER'])) {
      return this.t('DASHBOARD.ROLE.PHARMACY_VERIFIER');
    }
    if (this.auth.hasAnyRole(['ROLE_CLAIMS_REVIEWER'])) {
      return this.t('DASHBOARD.ROLE.CLAIMS_REVIEWER');
    }
    if (this.auth.hasAnyRole(['ROLE_ANESTHESIOLOGIST'])) {
      return this.t('DASHBOARD.ROLE.ANESTHESIOLOGIST');
    }
    if (this.auth.hasAnyRole(['ROLE_PHYSIOTHERAPIST'])) {
      return this.t('DASHBOARD.ROLE.PHYSIOTHERAPIST');
    }
    // QA D4200 (r81): the stock roles read « Personnel » on their dashboard.
    if (this.auth.hasAnyRole(['ROLE_STORE_MANAGER'])) {
      return this.t('DASHBOARD.ROLE.STORE_MANAGER');
    }
    if (this.auth.hasAnyRole(['ROLE_INVENTORY_CLERK'])) {
      return this.t('DASHBOARD.ROLE.INVENTORY_CLERK');
    }
    // Policy rule 3 (2026-11-20, provisional): the imaging technician's own badge.
    if (this.auth.hasAnyRole(['ROLE_IMAGING_TECHNICIAN'])) {
      return this.t('DASHBOARD.ROLE.IMAGING_TECHNICIAN');
    }
    return this.t('DASHBOARD.ROLE.STAFF');
  });

  // ── Critical Strip (doctor — actionable cards) ───────────────
  criticalStripCards = computed<StatCard[]>(() => {
    this.langTick();
    const cs = this.criticalStrip();
    if (!cs) return [];
    return [
      {
        key: 'critical_labs',
        label: this.t('DASHBOARD.CRITICAL_LABS'),
        value: cs.criticalLabsCount,
        icon: 'science',
        color: '#dc2626',
        bgColor: '#fee2e2',
        route: '/lab',
      },
      {
        key: 'waiting_long',
        label: this.t('DASHBOARD.WAITING_LONG'),
        value: cs.waitingLongCount,
        icon: 'hourglass_top',
        color: cs.waitingLongCount > 0 ? '#d97706' : '#64748b',
        bgColor: cs.waitingLongCount > 0 ? '#fef3c7' : '#f1f5f9',
      },
      {
        key: 'pending_consults',
        label: this.t('DASHBOARD.PENDING_CONSULTS'),
        value: cs.pendingConsultsCount,
        icon: 'forum',
        color: cs.pendingConsultsCount > 0 ? '#7c3aed' : '#64748b',
        bgColor: cs.pendingConsultsCount > 0 ? '#ede9fe' : '#f1f5f9',
        route: '/consultations',
      },
      {
        key: 'unsigned_notes',
        label: this.t('DASHBOARD.UNSIGNED_NOTES'),
        value: cs.unsignedNotesCount,
        icon: 'draw',
        color: cs.unsignedNotesCount > 0 ? '#d97706' : '#64748b',
        bgColor: cs.unsignedNotesCount > 0 ? '#fef3c7' : '#f1f5f9',
      },
      {
        key: 'pending_orders',
        label: this.t('DASHBOARD.ORDERS_TO_REVIEW'),
        value: cs.pendingOrderReviewCount,
        icon: 'assignment',
        color: cs.pendingOrderReviewCount > 0 ? '#0e7c6b' : '#64748b',
        bgColor: cs.pendingOrderReviewCount > 0 ? '#ccebe4' : '#f1f5f9',
        route: '/lab',
      },
      safetyAlertsCard(
        this.t('DASHBOARD.SAFETY_ALERTS'),
        cs.activeSafetyAlertsCount,
        this.urgentAlertsWaiting(),
      ),
    ];
  });

  // ── Stat strip (generic fallback for non-doctor clinical) ───
  statCards = computed<StatCard[]>(() => {
    this.langTick();
    const base: StatCard[] = [
      {
        key: 'total_today',
        label: this.t('DASHBOARD.PATIENTS_TODAY'),
        value: this.todayAppointments().length,
        icon: 'group',
        color: '#0e7c6b',
        bgColor: '#e6f4f1',
        route: '/appointments',
      },
      {
        key: 'completed',
        label: this.t('COMMON.COMPLETED'),
        value: this.completedToday(),
        icon: 'task_alt',
        color: '#0e7c6b',
        bgColor: '#e6f4f1',
        route: '/appointments',
      },
      {
        key: 'in_progress',
        label: this.t('DASHBOARD.IN_PROGRESS'),
        value: this.inProgressNow(),
        icon: 'person_play',
        color: '#0e7c6b',
        bgColor: '#e6f4f1',
        route: '/appointments',
      },
      {
        key: 'pending',
        label: this.t('DASHBOARD.PENDING'),
        value: this.pendingToday(),
        icon: 'pending',
        color: '#0e7c6b',
        bgColor: '#e6f4f1',
        route: '/appointments',
      },
      {
        key: 'alerts',
        label: this.t('DASHBOARD.ACTIVE_ALERTS'),
        value: this.unacknowledgedAlerts().length,
        icon: 'notification_important',
        color: this.criticalAlerts().length > 0 ? '#dc2626' : '#0e7c6b',
        bgColor: this.criticalAlerts().length > 0 ? '#fee2e2' : '#e6f4f1',
      },
      {
        key: 'inbox',
        label: this.t('DASHBOARD.INBOX_ITEMS'),
        value: this.totalInboxCount(),
        icon: 'mark_email_unread',
        color: '#0e7c6b',
        bgColor: '#e6f4f1',
        route: '/chat',
      },
    ];

    const kpiMap = new Map(this.kpis().map((k) => [k.key, k]));
    return base.map((c) => {
      const kpi = kpiMap.get(c.key);
      return kpi ? { ...c, value: kpi.value, trend: kpi.trend, delta: kpi.deltaNum } : c;
    });
  });

  // ── Quick Actions (permission-gated) ─────────────────────────
  quickActions = computed<QuickAction[]>(() => {
    this.langTick();
    const all: [string, QuickAction][] = [
      // Doctor-priority shortcuts (appear first, dedup 'Start Encounter' on /encounters route)
      ...(this.isDoctor()
        ? ([
            [
              'Create Encounters',
              {
                icon: 'navigate_next',
                label: this.t('DASHBOARD.QA.OPEN_NEXT_PATIENT'),
                description: this.t('DASHBOARD.QA.OPEN_NEXT_PATIENT_DESC'),
                route: '/encounters',
                color: '#059669',
                bgColor: '#d1fae5',
              },
            ],
            [
              'Create Encounters',
              {
                icon: 'meeting_room',
                label: this.t('DASHBOARD.QA.DISCHARGE_PATIENT'),
                description: this.t('DASHBOARD.QA.DISCHARGE_PATIENT_DESC'),
                route: '/admissions',
                queryParams: { tab: 'admitted' },
                color: '#d97706',
                bgColor: '#fef3c7',
              },
            ],
          ] as [string, QuickAction][])
        : []),
      [
        'Register Patients',
        {
          icon: 'person_add',
          label: this.t('DASHBOARD.REGISTER_PATIENT'),
          description: this.t('DASHBOARD.QA.REGISTER_PATIENT_DESC'),
          route: '/patients/new',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'Create Appointments',
        {
          icon: 'calendar_add_on',
          label: this.t('DASHBOARD.NEW_APPOINTMENT'),
          description: this.t('DASHBOARD.QA.NEW_APPOINTMENT_DESC'),
          route: '/appointments/new',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'Create Encounters',
        {
          icon: 'stethoscope',
          label: this.t('DASHBOARD.START_ENCOUNTER'),
          description: this.t('DASHBOARD.QA.START_ENCOUNTER_DESC'),
          route: '/encounters',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'Create Prescriptions',
        {
          icon: 'medication',
          label: this.t('DASHBOARD.WRITE_RX'),
          description: this.t('DASHBOARD.QA.WRITE_RX_DESC'),
          route: '/prescriptions',
          queryParams: { new: '1' },
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'View Lab',
        {
          icon: 'science',
          label: this.t('DASHBOARD.LAB_ORDERS'),
          description: this.t('DASHBOARD.QA.LAB_ORDERS_DESC'),
          route: '/lab',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'Request Imaging Studies',
        {
          icon: 'radiology',
          label: this.t('DASHBOARD.IMAGING'),
          description: this.t('DASHBOARD.QA.IMAGING_DESC'),
          route: '/imaging',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'View Billing',
        {
          icon: 'receipt_long',
          label: this.t('DASHBOARD.BILLING'),
          description: this.t('DASHBOARD.QA.BILLING_DESC'),
          route: '/billing',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'Create Referrals',
        {
          icon: 'send',
          label: this.t('DASHBOARD.QA.CREATE_REFERRAL'),
          description: this.t('DASHBOARD.QA.CREATE_REFERRAL_DESC'),
          route: '/referrals',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'View Prescriptions',
        {
          icon: 'local_pharmacy',
          label: this.t('COMMON.LABEL.PRESCRIPTIONS'),
          description: this.t('DASHBOARD.QA.PRESCRIPTIONS_DESC'),
          route: '/prescriptions',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'Dispense Medications',
        {
          icon: 'medication_liquid',
          label: this.t('DASHBOARD.QA.DISPENSE_RX'),
          description: this.t('DASHBOARD.QA.DISPENSE_RX_DESC'),
          route: '/prescriptions',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'Process Lab Tests',
        {
          icon: 'biotech',
          label: this.t('DASHBOARD.QA.PROCESS_LAB'),
          description: this.t('DASHBOARD.QA.PROCESS_LAB_DESC'),
          route: '/lab',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'Document Nursing Notes',
        {
          icon: 'edit_note',
          label: this.t('DASHBOARD.QA.NURSING_NOTES'),
          description: this.t('DASHBOARD.QA.NURSING_NOTES_DESC'),
          // QA D2583 (r65): care notes are written and read back on the nurse station, not the visits list.
          route: '/nurse-station',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
      [
        'Check-in Patients',
        {
          icon: 'how_to_reg',
          label: this.t('DASHBOARD.QA.CHECK_IN'),
          description: this.t('DASHBOARD.QA.CHECK_IN_DESC'),
          route: '/reception',
          color: '#0e7c6b',
          bgColor: '#e6f4f1',
        },
      ],
    ];

    const seen = new Set<string>();
    const actions: QuickAction[] = [];
    for (const [perm, action] of all) {
      if (
        !seen.has(action.route) &&
        // QA D997: the acting role's actions only.
        this.permissions.hasActivePermission(perm) &&
        // QA r65 D2761: only where the sidebar offers the module.
        this.canOpen(action.route) &&
        // QA r65 D2778: « Demander des examens d'imagerie » is not an
        // administrator's action; they read Imagerie from the sidebar.
        !(perm === 'Request Imaging Studies' && this.isHospitalAdmin())
      ) {
        seen.add(action.route);
        actions.push(action);
        if (actions.length >= 6) break;
      }
    }
    return actions;
  });

  /**
   * Check whether the current user can navigate to a role-guarded route.
   *
   * Angular activates a child only after every ancestor guard has passed, so a
   * nested link is reachable only when the caller satisfies each `data.roles`
   * list on the matched chain — `/patients/new` inherits the gate declared on
   * `/patients`. A route the config cannot match at all is a dead link, not an
   * open one, so it is reported inaccessible rather than shown and 404'd.
   */
  private canAccessRoute(route: string): boolean {
    const chain = this.collectRouteRoles(this.router.config, this.splitPath(route));
    if (!chain) return false;
    return chain.every((roles) => this.auth.hasAnyRole(roles));
  }

  /** {@link canOpen} answers, for the sidebar they were computed against. */
  private readonly openMemo = new Map<string, boolean>();
  private openMemoFor: ReadonlySet<string> | null | undefined;

  /**
   * QA r65 D2761 (class): whether a link to `route` leads somewhere the
   * acting role can use. The route's own roles are not enough: `/appointments`,
   * `/billing`, `/staff` and `/departments` admit `ROLE_ADMIN` while every
   * request behind them is refused, so an administrator's tiles ended on a
   * 403 page or on an empty page inviting them to create a first department.
   * The sidebar already knows better (roles AND the backend's permissions),
   * so a link is offered only where the sidebar offers the module
   * ({@link NavAccessService}). Every tile, quick action and "view all" link
   * of this page goes through here; `dashboard-links.guard.spec.ts` renders
   * the page for each role and fails on a link that does not.
   */
  canOpen(route: string): boolean {
    const sidebar = this.navAccess.snapshot();
    if (sidebar !== this.openMemoFor) {
      this.openMemo.clear();
      this.openMemoFor = sidebar;
    }
    let open = this.openMemo.get(route);
    if (open === undefined) {
      open = this.canAccessRoute(route) && this.navAccess.canOpen(route);
      this.openMemo.set(route, open);
    }
    return open;
  }

  /**
   * The link target when the role can open it, else null: `[routerLink]`
   * then renders no href, and a counter stays on screen as information
   * without pretending to lead somewhere.
   */
  linkFor(route: string): string | null {
    return this.canOpen(route) ? route : null;
  }

  private splitPath(route: string): string[] {
    return route.split('?')[0].split('/').filter(Boolean);
  }

  /**
   * Resolve `segments` against the route tree, returning the `data.roles` list
   * of every guarded route on the matched chain (empty array = matched, no
   * guards) or `undefined` when nothing matches. Handles the three shapes the
   * route table uses: multi-segment paths declared in one entry
   * ('pharmacy/dispensing'), empty-path wrappers that consume no segment, and
   * ':param' segments that match any value.
   */
  private collectRouteRoles(routes: Routes, segments: string[]): string[][] | undefined {
    for (const r of routes) {
      const declared = this.splitPath(r.path ?? '');
      if (declared.length > segments.length) continue;
      if (!declared.every((s, i) => s.startsWith(':') || s === segments[i])) continue;

      const roles = r.data?.['roles'];
      const own: string[][] = Array.isArray(roles) && roles.length > 0 ? [roles as string[]] : [];
      const rest = segments.slice(declared.length);

      if (rest.length === 0 && declared.length > 0) return own;
      if (r.children) {
        const child = this.collectRouteRoles(r.children, rest);
        if (child) return [...own, ...child];
      }
    }
    return undefined;
  }

  // ── Hospital Admin navigation tiles ──────────────────────────
  hospitalAdminNavTiles = computed<NavTile[]>(() => {
    this.langTick();
    // QA r65 D2761: only the modules the acting role can open (canOpen).
    const tiles: NavTile[] = [
      {
        icon: 'group',
        label: this.t('DASHBOARD.TILE.STAFF'),
        route: '/staff',
        color: '#0e7c6b',
        bg: '#e6f4f1',
        count: undefined,
      },
      {
        icon: 'people',
        label: this.t('PATIENTS.TITLE'),
        route: '/patients',
        color: '#0e7c6b',
        bg: '#e6f4f1',
      },
      {
        icon: 'calendar_month',
        label: this.t('DASHBOARD.TILE.APPOINTMENTS'),
        route: '/appointments',
        color: '#0e7c6b',
        bg: '#e6f4f1',
        count: this.todayAppointments().length,
      },
      {
        icon: 'domain',
        label: this.t('DASHBOARD.DEPARTMENTS'),
        route: '/departments',
        color: '#0e7c6b',
        bg: '#e6f4f1',
      },
      {
        icon: 'receipt_long',
        label: this.t('DASHBOARD.BILLING'),
        route: '/billing',
        color: '#0e7c6b',
        bg: '#e6f4f1',
      },
      {
        icon: 'policy',
        label: this.t('DASHBOARD.TILE.AUDIT_LOGS'),
        route: '/audit-logs',
        color: '#0e7c6b',
        bg: '#e6f4f1',
      },
    ];
    return tiles.filter((tile) => this.canOpen(tile.route));
  });

  /** QA D6207 (r94): the count of tills left open past their day, once read; none before. */
  private tillsLeftOpenCards(): StatCard[] {
    const count = this.tillsLeftOpen();
    if (count === null) return [];
    return [
      {
        key: 'tills_left_open',
        label: this.t('DASHBOARD.TILLS_LEFT_OPEN'),
        value: count,
        icon: 'point_of_sale',
        color: count > 0 ? '#dc2626' : '#64748b',
        bgColor: count > 0 ? '#fee2e2' : '#f1f5f9',
        route: '/billing/caisses',
      },
    ];
  }

  // ── Hospital Admin stat cards (from summary API) ────────────
  hospitalAdminStatCards = computed<StatCard[]>(() => {
    this.langTick();
    const s = this.hospitalAdminSummary();
    if (!s || !s.appointments) return [];
    // QA r65 D2761: a counter links to its module only when the role can open it.
    const cards: StatCard[] = [
      {
        key: 'appts_today',
        label: this.t('DASHBOARD.TODAYS_APPOINTMENTS'),
        value: s.appointments.today,
        icon: 'calendar_today',
        color: '#0e7c6b',
        bgColor: '#e6f4f1',
        route: '/appointments',
      },
      {
        key: 'appts_completed',
        label: this.t('COMMON.COMPLETED'),
        value: s.appointments.completed,
        icon: 'task_alt',
        color: '#059669',
        bgColor: '#d1fae5',
        route: '/appointments',
      },
      {
        key: 'appts_noshow',
        label: this.t('DASHBOARD.NO_SHOWS'),
        value: s.appointments.noShows,
        icon: 'person_off',
        color: s.appointments.noShows > 0 ? '#dc2626' : '#64748b',
        bgColor: s.appointments.noShows > 0 ? '#fee2e2' : '#f1f5f9',
        route: '/appointments',
      },
      {
        key: 'admissions_active',
        label: this.t('DASHBOARD.ACTIVE_ADMISSIONS'),
        value: s.admissions.active,
        icon: 'hotel',
        color: '#7c3aed',
        bgColor: '#ede9fe',
        route: '/admissions',
      },
      // QA D6304 (r94): of the active stays, those with no bed: why « 20 admissions actives » sits beside the
      // bed board's « 10 patients hospitalisés ».
      {
        key: 'admissions_without_bed',
        label: this.t('DASHBOARD.ADMISSIONS_WITHOUT_BED'),
        value: s.admissions.withoutBed ?? 0,
        icon: 'airline_seat_flat',
        color: (s.admissions.withoutBed ?? 0) > 0 ? '#d97706' : '#64748b',
        bgColor: (s.admissions.withoutBed ?? 0) > 0 ? '#fef3c7' : '#f1f5f9',
        route: '/admissions',
      },
      {
        key: 'admissions_today',
        label: this.t('DASHBOARD.ADMITTED_TODAY'),
        value: s.admissions.admittedToday,
        icon: 'login',
        color: '#0e7c6b',
        bgColor: '#ccebe4',
        route: '/admissions',
      },
      {
        key: 'discharged_today',
        label: this.t('DASHBOARD.DISCHARGED_TODAY'),
        value: s.admissions.dischargedToday,
        icon: 'logout',
        color: '#059669',
        bgColor: '#d1fae5',
        route: '/admissions',
      },
      {
        key: 'consults_pending',
        label: this.t('DASHBOARD.CONSULTS_PENDING'),
        value: s.consultations.requested + s.consultations.acknowledged,
        icon: 'forum',
        color: '#d97706',
        bgColor: '#fef3c7',
        route: '/consultations',
      },
      {
        key: 'consults_overdue',
        label: this.t('DASHBOARD.CONSULTS_OVERDUE'),
        value: s.consultations.overdue,
        icon: 'warning',
        color: s.consultations.overdue > 0 ? '#dc2626' : '#64748b',
        bgColor: s.consultations.overdue > 0 ? '#fee2e2' : '#f1f5f9',
        route: '/consultations',
      },
      {
        key: 'staff_active',
        label: this.t('DASHBOARD.ACTIVE_STAFF'),
        value: s.staffing.activeStaff,
        icon: 'badge',
        color: '#0891b2',
        bgColor: '#cffafe',
        route: '/staff',
      },
      {
        key: 'staff_on_shift',
        label: this.t('DASHBOARD.ON_SHIFT_TODAY'),
        value: s.staffing.onShiftToday,
        icon: 'work',
        color: '#059669',
        bgColor: '#d1fae5',
        route: '/staff',
      },
      {
        key: 'staff_on_leave',
        label: this.t('DASHBOARD.ON_LEAVE_TODAY'),
        value: s.staffing.staffOnLeaveToday ?? 0,
        icon: 'event_busy',
        color: (s.staffing.staffOnLeaveToday ?? 0) > 0 ? '#d97706' : '#64748b',
        bgColor: (s.staffing.staffOnLeaveToday ?? 0) > 0 ? '#fef3c7' : '#f1f5f9',
        route: '/staff',
      },
      {
        key: 'license_alerts',
        label: this.t('DASHBOARD.LICENSE_ALERTS'),
        value: (s.licenseAlerts ?? []).length,
        icon: 'gpp_maybe',
        color: (s.licenseAlerts ?? []).some((a) => a.severity === 'EXPIRED')
          ? '#dc2626'
          : (s.licenseAlerts ?? []).length > 0
            ? '#d97706'
            : '#64748b',
        bgColor: (s.licenseAlerts ?? []).some((a) => a.severity === 'EXPIRED')
          ? '#fee2e2'
          : (s.licenseAlerts ?? []).length > 0
            ? '#fef3c7'
            : '#f1f5f9',
        route: '/staff',
      },
      {
        key: 'invoices_overdue',
        label: this.t('DASHBOARD.OVERDUE_INVOICES'),
        value: s.billing.overdueInvoices,
        icon: 'receipt_long',
        color: s.billing.overdueInvoices > 0 ? '#dc2626' : '#64748b',
        bgColor: s.billing.overdueInvoices > 0 ? '#fee2e2' : '#f1f5f9',
        route: '/billing',
      },
      ...this.tillsLeftOpenCards(),
      {
        key: 'open_balance',
        // QA D6312 (r94): the billing screen's « En suspens », by its own query and under its own word.
        label: this.t('BILLING.OUTSTANDING'),
        // XOF through the same formatter as every other amount on this page — the
        // tile used to hard-code a dollar sign on a CFA franc balance.
        value: this.formatInvoiceAmount(s.billing.openBalanceTotal ?? 0),
        icon: 'account_balance',
        color: '#d97706',
        bgColor: '#fef3c7',
        route: '/billing',
      },
    ];
    return cards.map((card) =>
      card.route && !this.canOpen(card.route) ? { ...card, route: undefined } : card,
    );
  });

  hospitalAdminAuditEvents = computed<HospitalAdminAuditSnippet[]>(() => {
    return this.hospitalAdminSummary()?.recentAuditEvents ?? [];
  });

  /**
   * The resource half of a recent-activity line. The raw entity type (USER,
   * PATIENT…) repeated what the translated event type already says, and the
   * audit writer's "Unknown Resource" placeholder is not a name (D260).
   */
  auditResourceLabel(
    resourceName: string | null | undefined,
    entityType?: string | null,
  ): string | null {
    // QA D619: a write audit's resourceName is the entity token (TRANSFER,
    // BILLING_INVOICE); echoing it put English wire tokens on the FR/ES card.
    // QA D672: a resourceName that is only a record id falls back to the
    // row's entity type, so the line reads like its neighbours.
    return (
      this.enumLabels.auditEntityLabel(resourceName) ?? this.enumLabels.auditEntityLabel(entityType)
    );
  }

  // ── MVP 17: Staffing by department ──────────────────────────
  staffingByDepartment = computed<DepartmentStaffingRow[]>(() => {
    return this.hospitalAdminSummary()?.staffingByDepartment ?? [];
  });

  // ── MVP 17: Consult backlog ─────────────────────────────────
  consultBacklog = computed<ConsultBacklogItem[]>(() => {
    return this.hospitalAdminSummary()?.consultBacklog ?? [];
  });

  overdueConsults = computed<number>(() => {
    return this.consultBacklog().filter((c) => c.overdue).length;
  });

  // ── MVP 17: Audit trend (last 7 days) ──────────────────────
  auditTrend = computed<AuditDayCount[]>(() => {
    return this.hospitalAdminSummary()?.auditTrend ?? [];
  });

  auditTrendMax = computed<number>(() => {
    const trend = this.auditTrend();
    return trend.length > 0 ? Math.max(...trend.map((t) => t.count)) : 1;
  });

  // ── MVP 18: Invoice aging buckets ──────────────────────────
  invoiceAging = computed<InvoiceAgingBuckets | null>(() => {
    return this.hospitalAdminSummary()?.invoiceAging ?? null;
  });

  /** QA D283: the server's bucket labels are English; the order is fixed (current … 90+). */
  readonly agingBucketLabelKeys: readonly string[] = [
    'DASHBOARD.AGING_CURRENT',
    'DASHBOARD.AGING_1_30',
    'DASHBOARD.AGING_31_60',
    'DASHBOARD.AGING_61_90',
    'DASHBOARD.AGING_90_PLUS',
  ];

  invoiceAgingBuckets = computed<InvoiceAgingBucket[]>(() => {
    const aging = this.invoiceAging();
    if (!aging) return [];
    return [aging.current, aging.days1to30, aging.days31to60, aging.days61to90, aging.over90];
  });

  paymentCollectionRate = computed<number>(() => {
    return this.hospitalAdminSummary()?.paymentCollectionRate ?? 0;
  });

  // ── MVP 18: Integration status ──────────────────────────────
  // Hidden for now (core/platform-registry-ui.ts): the rows come from the services register,
  // through which nothing connects yet, so the card is not shown.
  integrations = computed<IntegrationStatusRow[]>(() => {
    if (!this.platformRegistryUi) return [];
    return this.hospitalAdminSummary()?.integrations ?? [];
  });

  // ── MVP 19: License expiry alerts ──────────────────────────
  licenseAlerts = computed<LicenseExpiryAlert[]>(() => {
    return this.hospitalAdminSummary()?.licenseAlerts ?? [];
  });

  expiredLicenseCount = computed<number>(() => {
    return this.licenseAlerts().filter((a) => a.severity === 'EXPIRED').length;
  });

  /* ── Credential renewal (Tier 2 item 40) ─────────────────────── */

  /** Null keeps the renewal dialog closed. */
  credentialRenewalTarget = signal<CredentialRenewalTarget | null>(null);

  openCredentialRenewal(alert: LicenseExpiryAlert): void {
    this.credentialRenewalTarget.set({
      staffId: alert.staffId,
      staffName: alert.staffName,
      licenseNumber: alert.licenseNumber ?? null,
      licenseExpiryDate: alert.licenseExpiryDate ?? null,
    });
  }

  closeCredentialRenewal(): void {
    this.credentialRenewalTarget.set(null);
  }

  onCredentialRenewed(): void {
    // Reload rather than patch the row: the renewal also clears the alert
    // stage server-side, and a locally-patched card would keep showing a
    // severity the backend no longer agrees with.
    this.closeCredentialRenewal();
    this.loadDashboardData();
  }

  criticalLicenseCount = computed<number>(() => {
    return this.licenseAlerts().filter((a) => a.severity === 'CRITICAL').length;
  });

  // ── MVP 19: Leave metrics ──────────────────────────────────
  leaveMetrics = computed<LeaveMetrics | null>(() => {
    return this.hospitalAdminSummary()?.leave ?? null;
  });

  // ── MVP 20: Payment trend ─────────────────────────────────
  paymentTrend = computed<PaymentTrendPoint[]>(() => {
    return this.hospitalAdminSummary()?.paymentTrend ?? [];
  });

  paymentTrendMax = computed<number>(() => {
    const trend = this.paymentTrend();
    return trend.length > 0 ? Math.max(...trend.map((t) => t.amount)) : 1;
  });

  paymentMethodBreakdown = computed<PaymentMethodBreakdown[]>(() => {
    return this.hospitalAdminSummary()?.paymentMethodBreakdown ?? [];
  });

  paymentMethodTotal = computed<number>(() => {
    return this.paymentMethodBreakdown().reduce((sum, m) => sum + m.total, 0);
  });

  writeOffs = computed<WriteOffSummary | null>(() => {
    return this.hospitalAdminSummary()?.writeOffs ?? null;
  });

  // ── MVP 21: Bed occupancy ─────────────────────────────────
  bedOccupancy = computed<BedOccupancy | null>(() => {
    return this.hospitalAdminSummary()?.bedOccupancy ?? null;
  });

  wardOccupancy = computed<WardOccupancyRow[]>(() => {
    return this.hospitalAdminSummary()?.wardOccupancy ?? [];
  });

  // ── Nurse workflow tiles (Epic-style My Activities) ──────────
  nurseWorkflowTiles = computed<NavTile[]>(() => {
    this.langTick();
    return [
      {
        icon: 'monitor_heart',
        label: this.t('DASHBOARD.TILE.VITALS'),
        route: '/nurse-station',
        color: '#dc2626',
        bg: '#fee2e2',
      },
      {
        icon: 'medication',
        label: this.t('DASHBOARD.TILE.MAR'),
        route: '/nurse-station',
        color: '#7c3aed',
        bg: '#ede9fe',
      },
      {
        icon: 'how_to_reg',
        label: this.t('DASHBOARD.TILE.CHECK_IN'),
        route: '/nurse-station',
        color: '#059669',
        bg: '#d1fae5',
      },
      {
        icon: 'hotel',
        label: this.t('DASHBOARD.TILE.ADMISSIONS'),
        route: '/admissions',
        color: '#0e7c6b',
        bg: '#ccebe4',
      },
      {
        icon: 'people',
        label: this.t('PATIENTS.TITLE'),
        route: '/patients',
        color: '#0891b2',
        bg: '#cffafe',
      },
      {
        icon: 'clinical_notes',
        label: this.t('DASHBOARD.TILE.ENCOUNTERS'),
        route: '/encounters',
        color: '#d97706',
        bg: '#fef3c7',
      },
      {
        icon: 'local_pharmacy',
        label: this.t('COMMON.LABEL.PRESCRIPTIONS'),
        route: '/prescriptions',
        color: '#9333ea',
        bg: '#f3e8ff',
      },
      {
        icon: 'science',
        label: this.t('DASHBOARD.LAB_ORDERS'),
        route: '/lab',
        color: '#0d9488',
        bg: '#ccfbf1',
      },
      {
        icon: 'assignment',
        label: this.t('DASHBOARD.TASKS'),
        route: '/nurse-station',
        color: '#ea580c',
        bg: '#fff7ed',
      },
      {
        icon: 'swap_horiz',
        label: this.t('DASHBOARD.TILE.HANDOFFS'),
        route: '/nurse-station',
        color: '#4f46e5',
        bg: '#eef2ff',
      },
    ];
  });

  // ── Doctor workflow tiles (Epic-style Provider Activities) ───
  doctorWorkflowTiles = computed<NavTile[]>(() => {
    this.langTick();
    return [
      {
        icon: 'calendar_month',
        label: this.t('DASHBOARD.SCHEDULE'),
        route: '/appointments',
        color: '#0e7c6b',
        bg: '#ccebe4',
      },
      {
        icon: 'people',
        label: this.t('PATIENTS.TITLE'),
        route: '/patients',
        color: '#0891b2',
        bg: '#cffafe',
      },
      {
        icon: 'stethoscope',
        label: this.t('DASHBOARD.TILE.ENCOUNTERS'),
        route: '/encounters',
        color: '#059669',
        bg: '#d1fae5',
      },
      {
        icon: 'medication',
        label: this.t('COMMON.LABEL.PRESCRIPTIONS'),
        route: '/prescriptions',
        color: '#7c3aed',
        bg: '#ede9fe',
      },
      {
        // The prescriber is the only person who can decide a refill, so the
        // queue needs a way in from the provider dashboard, not just the sidebar.
        icon: 'loop',
        label: this.t('DASHBOARD.TILE.REFILLS'),
        route: '/refills',
        color: '#0e7c6b',
        bg: '#ccebe4',
        count: this.inboxCounts()?.pendingRefills,
      },
      {
        icon: 'science',
        label: this.t('DASHBOARD.LAB_ORDERS'),
        route: '/lab',
        color: '#0d9488',
        bg: '#ccfbf1',
      },
      {
        icon: 'radiology',
        label: this.t('DASHBOARD.IMAGING'),
        route: '/imaging',
        color: '#d97706',
        bg: '#fef3c7',
      },
      {
        icon: 'hotel',
        label: this.t('DASHBOARD.TILE.ADMISSIONS'),
        route: '/admissions',
        color: '#dc2626',
        bg: '#fee2e2',
      },
      {
        icon: 'forum',
        label: this.t('DASHBOARD.TILE.CONSULTS'),
        route: '/consultations',
        color: '#4f46e5',
        bg: '#eef2ff',
      },
      {
        icon: 'assignment',
        label: this.t('DASHBOARD.TILE.TREATMENT_PLANS'),
        route: '/treatment-plans',
        color: '#ea580c',
        bg: '#fff7ed',
      },
      {
        icon: 'send',
        label: this.t('DASHBOARD.TILE.REFERRALS'),
        route: '/referrals',
        color: '#9333ea',
        bg: '#f3e8ff',
      },
    ];
  });

  // ── Receptionist workflow tiles (Epic-style Front Desk) ──────
  // Tiles ordered by daily front-desk workflow:
  //   patient lifecycle → schedule → billing → comms.
  // Two routes were previously duplicated (REGISTER + Patients both went to
  // /patients); REGISTER now points at /patients/new so each tile leads
  // somewhere distinct. Color palette is constrained to the same blue/teal
  // family as the hero banner so the dashboard reads as one product
  // surface rather than a rainbow of unrelated apps.
  receptionistWorkflowTiles = computed<NavTile[]>(() => {
    this.langTick();
    return [
      {
        icon: 'how_to_reg',
        label: this.t('DASHBOARD.TILE.CHECK_IN'),
        route: '/reception',
        color: '#0a5f52',
        bg: '#ccebe4',
      },
      {
        icon: 'person_add',
        label: this.t('DASHBOARD.TILE.REGISTER'),
        route: '/patients/new',
        color: '#0e7490',
        bg: '#cffafe',
      },
      {
        icon: 'people',
        label: this.t('PATIENTS.TITLE'),
        route: '/patients',
        color: '#0369a1',
        bg: '#e0f2fe',
      },
      {
        icon: 'calendar_add_on',
        label: this.t('DASHBOARD.SCHEDULE'),
        route: '/appointments',
        color: '#0e7c6b',
        bg: '#ccebe4',
      },
      {
        icon: 'event_note',
        label: this.t('DASHBOARD.TILE.SCHEDULING'),
        route: '/scheduling',
        color: '#0a5f52',
        bg: '#ccebe4',
      },
      {
        icon: 'receipt_long',
        label: this.t('DASHBOARD.BILLING'),
        route: '/billing',
        color: '#0891b2',
        bg: '#cffafe',
      },
      {
        icon: 'chat',
        label: this.t('DASHBOARD.MESSAGES'),
        route: '/chat',
        color: '#0a5f52',
        bg: '#ccebe4',
      },
      {
        icon: 'notifications',
        label: this.t('DASHBOARD.TILE.NOTIFICATIONS'),
        route: '/notifications',
        color: '#0369a1',
        bg: '#e0f2fe',
      },
    ];
  });

  // ── Lab Scientist workflow tiles ─────────────────────────────
  labWorkflowTiles = computed<NavTile[]>(() => {
    this.langTick();
    return [
      {
        icon: 'science',
        label: this.t('DASHBOARD.LAB_ORDERS'),
        route: '/lab',
        color: '#0d9488',
        bg: '#ccfbf1',
      },
      {
        icon: 'biotech',
        label: this.t('DASHBOARD.TILE.PROCESS_TESTS'),
        route: '/lab',
        color: '#7c3aed',
        bg: '#ede9fe',
      },
      {
        icon: 'task_alt',
        label: this.t('DASHBOARD.TILE.RESULTS'),
        route: '/lab',
        color: '#059669',
        bg: '#d1fae5',
      },
      {
        icon: 'people',
        label: this.t('PATIENTS.TITLE'),
        route: '/patients',
        color: '#0891b2',
        bg: '#cffafe',
      },
      {
        icon: 'clinical_notes',
        label: this.t('DASHBOARD.TILE.ENCOUNTERS'),
        route: '/encounters',
        color: '#d97706',
        bg: '#fef3c7',
      },
      {
        icon: 'priority_high',
        label: this.t('DASHBOARD.URGENT'),
        route: '/lab',
        color: '#dc2626',
        bg: '#fee2e2',
      },
      {
        icon: 'inventory_2',
        label: this.t('DASHBOARD.TILE.INVENTORY'),
        route: '/lab',
        color: '#4f46e5',
        bg: '#eef2ff',
      },
      {
        icon: 'analytics',
        label: this.t('DASHBOARD.TILE.REPORTS'),
        route: '/lab',
        color: '#ea580c',
        bg: '#fff7ed',
      },
      // Tiles whose route guard rejects the viewer are dropped — the lab
      // view's Encounters tile was a dead click for lab roles (2026-08-23
      // role audit).
    ].filter((t) => this.canAccessRoute(t.route));
  });

  // ── Lab Director stat cards ───────────────────────────────────
  labDirectorStatCards = computed<StatCard[]>(() => {
    this.langTick();
    const d = this.labDirectorDashboard();
    if (!d) return [];
    const tatValue: number | string =
      // QA D1597 class: no value reads as a dash in every language, never English "N/A".
      d.avgTurnaroundMinutesToday != null ? Math.round(d.avgTurnaroundMinutesToday) : '—';
    return [
      {
        key: 'pending_director',
        label: this.t('DASHBOARD.PENDING_YOUR_APPROVAL'),
        value: d.pendingDirectorApproval,
        icon: 'approval',
        color: d.pendingDirectorApproval > 0 ? '#dc2626' : '#64748b',
        bgColor: d.pendingDirectorApproval > 0 ? '#fee2e2' : '#f1f5f9',
        route: '/lab',
      },
      {
        key: 'pending_qa',
        label: this.t('DASHBOARD.PENDING_QA_REVIEW'),
        value: d.pendingQaReview,
        icon: 'fact_check',
        color: d.pendingQaReview > 0 ? '#d97706' : '#64748b',
        bgColor: d.pendingQaReview > 0 ? '#fef3c7' : '#f1f5f9',
        route: '/lab',
      },
      {
        key: 'active_definitions',
        label: this.t('DASHBOARD.ACTIVE_TEST_DEFINITIONS'),
        value: d.activeDefinitions,
        icon: 'science',
        color: '#059669',
        bgColor: '#d1fae5',
        route: '/lab',
      },
      {
        key: 'orders_today',
        label: this.t('DASHBOARD.ORDERS_TODAY'),
        value: d.ordersToday,
        icon: 'assignment',
        color: '#0e7c6b',
        bgColor: '#ccebe4',
        route: '/lab',
      },
      {
        key: 'avg_tat',
        label: this.t('DASHBOARD.AVG_TURNAROUND'),
        value: tatValue,
        icon: 'timer',
        color: '#7c3aed',
        bgColor: '#ede9fe',
      },
    ];
  });

  // ── Lab Director workflow tiles ───────────────────────────────
  labDirectorNavTiles = computed<NavTile[]>(() => {
    this.langTick();
    const d = this.labDirectorDashboard();
    return [
      {
        icon: 'approval',
        label: this.t('DASHBOARD.TILE.APPROVAL_QUEUE'),
        route: '/lab',
        color: '#dc2626',
        bg: '#fee2e2',
        count: d?.pendingDirectorApproval,
      },
      {
        icon: 'fact_check',
        label: this.t('DASHBOARD.TILE.QA_REVIEWS'),
        route: '/lab',
        color: '#d97706',
        bg: '#fef3c7',
        count: d?.pendingQaReview,
      },
      {
        icon: 'science',
        label: this.t('DASHBOARD.LAB_ORDERS'),
        route: '/lab',
        color: '#0d9488',
        bg: '#ccfbf1',
      },
      {
        icon: 'biotech',
        label: this.t('DASHBOARD.TILE.TEST_DEFINITIONS'),
        route: '/lab',
        color: '#7c3aed',
        bg: '#ede9fe',
      },
      {
        icon: 'analytics',
        label: this.t('DASHBOARD.VALIDATION_STUDIES'),
        route: '/lab-qc-dashboard',
        color: '#0e7c6b',
        bg: '#ccebe4',
      },
      {
        icon: 'people',
        label: this.t('PATIENTS.TITLE'),
        route: '/patients',
        color: '#0891b2',
        bg: '#cffafe',
      },
      {
        icon: 'history',
        label: this.t('DASHBOARD.TILE.AUDIT_TRAIL'),
        route: '/audit-logs',
        color: '#4f46e5',
        bg: '#eef2ff',
      },
      {
        icon: 'bar_chart',
        label: this.t('DASHBOARD.TILE.QC_DASHBOARD'),
        route: '/lab-qc-dashboard',
        color: '#ea580c',
        bg: '#fff7ed',
      },
      {
        icon: 'monitoring',
        label: this.t('DASHBOARD.TILE.LAB_OPS_DASHBOARD'),
        route: '/lab-ops-dashboard',
        color: '#0284c7',
        bg: '#e0f2fe',
      },
      {
        icon: 'badge',
        label: this.t('DASHBOARD.TILE.LAB_STAFF'),
        route: '/lab-staff',
        color: '#7c3aed',
        bg: '#ede9fe',
      },
      {
        icon: 'tune',
        label: this.t('DASHBOARD.TILE.TEST_CONFIG'),
        route: '/lab-test-config',
        color: '#0369a1',
        bg: '#e0f2fe',
      },
      {
        icon: 'precision_manufacturing',
        label: this.t('DASHBOARD.TILE.INSTRUMENTS'),
        route: '/lab-instruments',
        color: '#0284c7',
        bg: '#e0f2fe',
      },
      {
        icon: 'inventory_2',
        label: this.t('DASHBOARD.TILE.INVENTORY'),
        route: '/lab-inventory',
        color: '#0891b2',
        bg: '#cffafe',
      },
    ];
  });

  // ── Quality Manager stat cards ────────────────────────────────
  qualityManagerStatCards = computed<StatCard[]>(() => {
    this.langTick();
    const d = this.qualityManagerDashboard();
    if (!d) return [];
    const passRateDisplay: string =
      d.qualityPassRate != null
        ? new Intl.NumberFormat(currentLocale(), {
            minimumFractionDigits: 1,
            maximumFractionDigits: 1,
          }).format(d.qualityPassRate) + '\u00a0%'
        : '—';
    return [
      {
        key: 'pending_qa',
        label: this.t('DASHBOARD.PENDING_QA_REVIEW'),
        value: d.pendingQaReview,
        icon: 'fact_check',
        color: d.pendingQaReview > 0 ? '#dc2626' : '#64748b',
        bgColor: d.pendingQaReview > 0 ? '#fee2e2' : '#f1f5f9',
        route: '/lab',
      },
      {
        key: 'total_studies',
        label: this.t('DASHBOARD.VALIDATION_STUDIES'),
        value: d.totalValidationStudies,
        icon: 'biotech',
        color: '#7c3aed',
        bgColor: '#ede9fe',
        route: '/lab',
      },
      {
        key: 'pass_rate',
        label: this.t('DASHBOARD.QUALITY_PASS_RATE'),
        value: passRateDisplay,
        icon: 'verified',
        color: '#059669',
        bgColor: '#d1fae5',
      },
      {
        key: 'active_definitions',
        label: this.t('DASHBOARD.ACTIVE_TEST_DEFINITIONS'),
        value: d.activeDefinitions,
        icon: 'science',
        color: '#0e7c6b',
        bgColor: '#ccebe4',
        route: '/lab',
      },
      {
        key: 'studies_30d',
        label: this.t('DASHBOARD.VALIDATION_STUDIES_30D'),
        value: d.validationStudiesLast30Days,
        icon: 'calendar_month',
        color: '#0891b2',
        bgColor: '#cffafe',
        route: '/lab',
      },
    ];
  });

  // ── Quality Manager workflow tiles ────────────────────────────
  qualityManagerNavTiles = computed<NavTile[]>(() => {
    this.langTick();
    const d = this.qualityManagerDashboard();
    return [
      {
        icon: 'fact_check',
        label: this.t('DASHBOARD.TILE.QA_REVIEWS'),
        route: '/lab',
        color: '#dc2626',
        bg: '#fee2e2',
        count: d?.pendingQaReview,
      },
      {
        icon: 'biotech',
        label: this.t('DASHBOARD.VALIDATION_STUDIES'),
        route: '/lab-qc-dashboard',
        color: '#7c3aed',
        bg: '#ede9fe',
      },
      {
        icon: 'science',
        label: this.t('DASHBOARD.TILE.TEST_DEFINITIONS'),
        route: '/lab',
        color: '#0d9488',
        bg: '#ccfbf1',
      },
      {
        icon: 'verified',
        label: this.t('DASHBOARD.TILE.APPROVED_TESTS'),
        route: '/lab',
        color: '#059669',
        bg: '#d1fae5',
      },
      {
        icon: 'analytics',
        label: this.t('DASHBOARD.TILE.QUALITY_REPORTS'),
        route: '/lab-qc-dashboard',
        color: '#0e7c6b',
        bg: '#ccebe4',
      },
      {
        icon: 'warning',
        label: this.t('DASHBOARD.TILE.FAILED_STUDIES'),
        route: '/lab',
        color: '#d97706',
        bg: '#fef3c7',
        count: d?.failedValidationStudies,
      },
      {
        icon: 'history',
        label: this.t('DASHBOARD.TILE.AUDIT_TRAIL'),
        route: '/audit-logs',
        color: '#4f46e5',
        bg: '#eef2ff',
      },
      {
        icon: 'pending_actions',
        label: this.t('DASHBOARD.TILE.DIRECTOR_PENDING'),
        route: '/lab',
        color: '#ea580c',
        bg: '#fff7ed',
        count: d?.pendingDirectorApproval,
      },
      {
        icon: 'monitoring',
        label: this.t('DASHBOARD.TILE.LAB_OPS_DASHBOARD'),
        route: '/lab-ops-dashboard',
        color: '#0284c7',
        bg: '#e0f2fe',
      },
    ];
  });

  // ── Pharmacist workflow tiles ────────────────────────────────
  pharmacistWorkflowTiles = computed<NavTile[]>(() => {
    this.langTick();
    return [
      {
        icon: 'local_pharmacy',
        label: this.t('COMMON.LABEL.PRESCRIPTIONS'),
        route: '/prescriptions',
        color: '#9333ea',
        bg: '#f3e8ff',
      },
      {
        icon: 'medication_liquid',
        label: this.t('DASHBOARD.TILE.DISPENSE'),
        // Real pharmacy-module page, not the prescriptions list (the tiles
        // predated the pharmacy module and were never re-pointed).
        route: '/pharmacy/dispensing',
        color: '#059669',
        bg: '#d1fae5',
      },
      {
        icon: 'loop',
        label: this.t('DASHBOARD.TILE.REFILLS'),
        route: '/refills',
        color: '#0e7c6b',
        bg: '#ccebe4',
      },
      {
        icon: 'people',
        label: this.t('PATIENTS.TITLE'),
        route: '/patients',
        color: '#0891b2',
        bg: '#cffafe',
      },
      {
        icon: 'clinical_notes',
        label: this.t('DASHBOARD.TILE.ENCOUNTERS'),
        route: '/encounters',
        color: '#d97706',
        bg: '#fef3c7',
      },
      {
        icon: 'warning',
        label: this.t('DASHBOARD.TILE.INTERACTIONS'),
        route: '/pharmacy/drug-interactions',
        color: '#dc2626',
        bg: '#fee2e2',
      },
      {
        icon: 'inventory_2',
        label: this.t('DASHBOARD.TILE.INVENTORY'),
        route: '/pharmacy/inventory',
        color: '#4f46e5',
        bg: '#eef2ff',
      },
      // The Reports tile is gone: it routed to /prescriptions and no
      // pharmacy-reports page exists. Guard-rejected tiles (Patients,
      // Encounters for pharmacists) are dropped by the filter.
    ].filter((t) => this.canAccessRoute(t.route));
  });

  // ── Radiologist workflow tiles ───────────────────────────────
  radiologistWorkflowTiles = computed<NavTile[]>(() => {
    this.langTick();
    return [
      {
        icon: 'radiology',
        label: this.t('DASHBOARD.TILE.IMAGING_STUDIES'),
        route: '/imaging',
        color: '#0e7c6b',
        bg: '#ccebe4',
      },
      {
        icon: 'pending_actions',
        label: this.t('DASHBOARD.TILE.PENDING_REPORTS'),
        route: '/imaging',
        color: '#d97706',
        bg: '#fef3c7',
      },
      {
        icon: 'task_alt',
        label: this.t('COMMON.COMPLETED'),
        route: '/imaging',
        color: '#059669',
        bg: '#d1fae5',
      },
      {
        icon: 'people',
        label: this.t('PATIENTS.TITLE'),
        route: '/patients',
        color: '#0891b2',
        bg: '#cffafe',
      },
      {
        icon: 'clinical_notes',
        label: this.t('DASHBOARD.TILE.ENCOUNTERS'),
        route: '/encounters',
        color: '#7c3aed',
        bg: '#ede9fe',
      },
      {
        icon: 'priority_high',
        label: this.t('DASHBOARD.TILE.STAT_ORDERS'),
        route: '/imaging',
        color: '#dc2626',
        bg: '#fee2e2',
      },
      {
        icon: 'description',
        label: this.t('DASHBOARD.TILE.TEMPLATES'),
        route: '/imaging',
        color: '#4f46e5',
        bg: '#eef2ff',
      },
      {
        icon: 'analytics',
        label: this.t('DASHBOARD.TILE.REPORTS'),
        route: '/imaging',
        color: '#ea580c',
        bg: '#fff7ed',
      },
      // Guard-rejected tiles (Patients, Encounters for radiologists) are
      // dropped instead of navigating to the 403 page.
    ].filter((t) => this.canAccessRoute(t.route));
  });

  // ── Patient quick-access tiles (Epic MyChart style) ──────────
  patientQuickLinks = computed<NavTile[]>(() => {
    this.langTick();
    return [
      {
        icon: 'calendar_month',
        label: this.t('DASHBOARD.TILE.APPOINTMENTS'),
        route: '/my-appointments',
        color: '#059669',
        bg: '#d1fae5',
      },
      {
        icon: 'chat',
        label: this.t('DASHBOARD.MESSAGES'),
        route: '/chat',
        color: '#0e7c6b',
        bg: '#ccebe4',
      },
      {
        icon: 'history',
        label: this.t('DASHBOARD.TILE.VISITS'),
        route: '/my-visits',
        color: '#4f46e5',
        bg: '#eef2ff',
      },
      {
        icon: 'science',
        label: this.t('DASHBOARD.RECENT_TEST_RESULTS'),
        route: '/my-lab-results',
        color: '#7c3aed',
        bg: '#ede9fe',
      },
      {
        icon: 'medication',
        label: this.t('DASHBOARD.TILE.MEDICATIONS'),
        route: '/my-medications',
        color: '#0d9488',
        bg: '#ccfbf1',
      },
      {
        icon: 'receipt_long',
        label: this.t('DASHBOARD.BILLING'),
        route: '/my-billing',
        color: '#d97706',
        bg: '#fef3c7',
      },
      {
        icon: 'groups',
        label: this.t('DASHBOARD.MY_CARE_TEAM'),
        route: '/my-care-team',
        color: '#ec4899',
        bg: '#fce7f3',
      },
      {
        icon: 'monitor_heart',
        label: this.t('DASHBOARD.TILE.VITALS'),
        route: '/my-vitals',
        color: '#dc2626',
        bg: '#fee2e2',
      },
    ];
  });

  /**
   * On the hospital's new day the server's « upcoming » flags are a day old: a patient's bookings are
   * fetched again, quietly. The server judges each booking on its own hospital's clock, which the
   * portal cannot (Rex on #1686). The first run is the dashboard's own load.
   */
  /**
   * Numbers each read of a patient's bookings (the dashboard's load, the new-day refresh). A read's
   * answer is shown when it is newer than the last one shown: a load begun before midnight that lands
   * after the refresh does not put yesterday's classifications back, and a failed refresh changes
   * nothing, so a load still pending when it fails still lands (Rex on #1686).
   */
  private appointmentReadSeq = 0;
  private appointmentShownSeq = 0;

  /** Shows a read's bookings unless a newer read's are already shown. */
  private showAppointmentRead(seq: number, appts: PortalAppointment[]): void {
    if (seq < this.appointmentShownSeq) return;
    this.appointmentShownSeq = seq;
    this.myAppointments.set(appts);
  }

  private readonly refetchPatientAppointmentsOnNewDay = (() => {
    let seen: string | null = null;
    return effect(() => {
      const day = this.hospitalDay.today();
      if (seen !== null && seen !== day)
        untracked(() => {
          if (!this.isPatient()) return;
          // A failed read keeps the bookings on screen (an outage must not show none, Rex on #1686).
          const seq = ++this.appointmentReadSeq;
          this.portalService.readMyAppointments().subscribe({
            next: (appts) => this.showAppointmentRead(seq, appts),
            error: () => undefined,
          });
        });
      seen = day;
    });
  })();

  // ── Upcoming appointments for patient (computed from portal data) ────
  upcomingAppointments = computed(() => {
    // The API classifies each booking against its hospital's clock (fetched again on the hospital's
    // new day, above); the next three remain sorted by date.
    this.hospitalDay.today();
    const now = new Date();
    return this.myAppointments()
      .filter((a) => isUpcomingAppointment(a, now))
      .sort((a, b) =>
        `${a.date}T${a.rawStartTime ?? ''}`.localeCompare(`${b.date}T${b.rawStartTime ?? ''}`),
      )
      .slice(0, 3);
  });

  // ────────────────────────────────────────────────────────────
  // LIFECYCLE
  // ────────────────────────────────────────────────────────────

  /**
   * The effective hospital as the last scope reaction saw it.
   *
   * `undefined` means "no reaction has run yet", which a nullable hospital id
   * cannot express — `null` is a real value here (a super-admin in global
   * view). Same sentinel, for the same reason, as `HospitalScopeGateService`.
   */
  private lastScopeHospitalId: string | null | undefined;

  constructor() {
    // The review queue and the snapshot drawer are hospital-scoped reads on a
    // page that is NOT behind the route-level scope gate — the dashboard
    // renders for a super-admin in global view and for every role, so it
    // cannot be gated, and the outlet is never rebuilt under it. The reaction
    // therefore belongs to the component.
    //
    // First run is skipped: `ngOnInit`'s `loadDashboardData` already issues
    // the read, and reacting here too would fire two on every page load.
    effect(() => {
      const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
      const previous = this.lastScopeHospitalId;
      this.lastScopeHospitalId = hospitalId;
      if (previous === undefined || previous === hospitalId) return;
      untracked(() => this.onHospitalScopeChanged());
    });
    // QA Low 2026-12-16: the clock, the date and the greeting are read on the hospital's clock;
    // its zone can arrive after the page was built, and they follow it then, not a minute later.
    effect(() => {
      displayTimeZone();
      untracked(() => {
        this.currentTime.set(this.formatTime(new Date()));
        this.todayLabel.set(this.formatTodayLabel(this.translate.getCurrentLang()));
        this.initGreeting();
      });
    });
  }

  /**
   * The scope picker moved: everything on this page that was read for ONE
   * hospital now belongs to the hospital that was just left.
   *
   * The rows are dropped before the new read is issued rather than when it
   * lands. Elsewhere on this page a failed refresh deliberately keeps the rows
   * it already has; here that rule inverts, because these rows are another
   * tenant's and a slow — or failing — read would leave them on screen under
   * the new hospital's heading, which is precisely the stale worklist this
   * exists to prevent.
   */
  private onHospitalScopeChanged(): void {
    // Invalidate any read in flight: a response issued under the old scope
    // must not write its rows in after the switch.
    this.walkInsRequest++;
    this.appointmentRequest++;
    this.appointmentsError.set(false);
    this.appointmentsLoading.set(false);
    this.walkIns.set([]);
    this.walkInsError.set(false);
    this.walkInsLoading.set(false);
    this.imagingTechnicianRequest++;
    this.imagingTechnicianOrders.set([]);
    this.imagingTechnicianError.set(false);
    this.imagingTechnicianLoading.set(false);
    this.resultQueueRequest++;
    this.resultQueue.set([]);
    this.resultQueueError.set(false);
    this.resultQueueLoading.set(false);
    // Every other panel the backend resolves from the acting hospital. The
    // review queue is the one this change is about, but leaving the rest
    // behind would put hospital B's queue beside hospital A's critical strip
    // under one heading — the same lie in a different card.
    this.kpis.set([]);
    this.alerts.set([]);
    this.inboxCounts.set(null);
    this.onCallStatus.set(null);
    this.roomedPatients.set([]);
    // The hero's own labels. `hospitalName` most of all: `loadDashboardData`
    // only re-reads it when a hospital resolves, so on a switch to global view
    // the hero would go on naming the hospital just left, directly above the
    // hint asking the reader to pick one. `departmentName` is the clinician's
    // department AT that hospital and travels with it.
    this.hospitalName.set(null);
    this.departmentName.set(null);
    this.criticalStrip.set(null);
    this.worklistItems.set([]);
    this.patientFlowData.set({});
    this.inboxItems.set([]);
    this.recentPatients.set([]);
    this.todayAppointments.set([]);
    // The role-specific summary cards are hospital-scoped too. `hospitalAdminSummary`
    // matters most: `loadDashboardData` gates its read on
    // `isHospitalAdmin() && !isSuperAdmin()`, so for a super-admin holding that
    // role it is never re-read — left alone it would sit on the previous
    // hospital's numbers indefinitely, which is worse than empty.
    this.hospitalAdminSummary.set(null);
    this.labDirectorDashboard.set(null);
    this.qualityManagerDashboard.set(null);
    this.labOpsSummary.set(null);
    this.dispenseQueueCount.set(null);
    this.stockAlerts.set(null);
    this.refillPendingCount.set(null);
    this.pharmacyClaimsCount.set(null);
    this.imagingPendingCount.set(null);
    this.imagingAwaitingReportCount.set(null);
    this.billingRecentInvoices.set([]);
    this.billingOverdueInvoices.set([]);
    this.billingOverdueCount.set(0);
    this.billingOverdueTotal.set(0);
    this.billingSnapshotLoaded.set(false);
    this.tillsLeftOpen.set(null);
    // The open snapshot is one patient's record at the hospital just left.
    this.closePatientSnapshot();
    // The tracker socket is subscribed per hospital
    // (/topic/patient-tracker/{hospitalId}) and was connected once, in
    // ngOnInit. Left alone it would go on delivering the previous hospital's
    // encounter transitions — and deliver none of the new one's.
    this.connectTracker();
    // The same read the page's own Refresh button issues, which re-reads the
    // review queue among the rest — so it is NOT also requested separately.
    this.loadDashboardData();
  }

  /**
   * Point the tracker socket at the hospital now in scope (clinicians only).
   *
   * Called from `ngOnInit` AND from a scope change, and it must create the
   * subscription lazily rather than assume one: a super-admin holding a
   * clinical role lands in global view with no hospital, so the first call
   * connects nothing — and a version that bailed when the subscription was
   * absent would leave that account, the very one this PR gives a picker to,
   * without the live worklist refresh for the rest of the session.
   */
  private connectTracker(): void {
    if (!this.isClinician()) return;
    const hospitalId = this.auth.getHospitalId();
    if (this.wsConnectedHospitalId === hospitalId) return;
    if (this.wsConnectedHospitalId) {
      this.trackerWs.disconnect();
      this.wsConnectedHospitalId = null;
    }
    if (!hospitalId) return;
    // Task 24: /topic/patient-tracker/{hospitalId} carries exactly the
    // encounter transitions that invalidate the worklist, patient-flow and
    // roomed-patients panels (debounced — a discharge emits several at once).
    this.wsEventsSub ??= this.trackerWs
      .getEvents()
      .pipe(debounceTime(DashboardComponent.WS_REFRESH_DEBOUNCE_MS))
      .subscribe(() => this.refreshFlowPanels());
    this.trackerWs.connect(hospitalId);
    this.wsConnectedHospitalId = hospitalId;
  }

  ngOnInit(): void {
    this.initGreeting();
    this.initProfile();
    this.loadDashboardData();

    // Re-localize labels and time-of-day strings whenever the user changes language.
    this.langSub = this.translate.onLangChange.subscribe(() => {
      this.langTick.update((v) => v + 1);
      this.initGreeting();
      this.initProfile();
      this.todayLabel.set(this.formatTodayLabel(this.translate.getCurrentLang()));
      this.currentTime.set(this.formatTime(new Date()));
    });

    this.clockInterval = setInterval(() => {
      this.currentTime.set(this.formatTime(new Date()));
      this.initGreeting();
    }, 60_000);

    // Task 24: the clinician dashboard previously only refreshed via the
    // manual button. /topic/patient-tracker/{hospitalId} carries exactly
    // the encounter transitions that invalidate the worklist, patient-flow,
    // and roomed-patients panels, so refresh those on the live stream
    // (debounced — a discharge can emit several transitions at once).
    this.connectTracker();
  }

  ngOnDestroy(): void {
    this.recoveryReread.stop();
    if (this.clockInterval) clearInterval(this.clockInterval);
    this.langSub?.unsubscribe();
    this.wsEventsSub?.unsubscribe();
    // Only release a claim this component actually took: `disconnect()` is
    // ref-counted on a shared socket, so an unmatched call takes someone
    // else's claim away.
    if (this.wsConnectedHospitalId) {
      this.trackerWs.disconnect();
      this.wsConnectedHospitalId = null;
    }
  }

  /**
   * Background refetch of the encounter-driven panels, triggered by tracker
   * STOMP events (task 24). No toast on an error (this augments, and never
   * replaces, the initial load and the manual refresh button), but the panel
   * it could not read says so (Rex F5 on #1940), and one it read is current again.
   */
  private refreshFlowPanels(): void {
    if (!this.isClinician()) return;
    if (this.isNurse()) this.loadWalkIns();
    this.dashboardService.getClinicalDashboard().subscribe({
      next: (d) => {
        this.kpis.set(d.kpis ?? []);
        this.alerts.set(d.alerts ?? []);
        this.inboxCounts.set(d.inboxCounts ?? null);
        this.onCallStatus.set(d.onCallStatus ?? null);
        this.roomedPatients.set(d.roomedPatients ?? []);
        this.noteRead('clinical');
      },
      error: (err: unknown) => this.noteUnread(err, 'clinical'),
    });
    if (this.isDoctor()) {
      this.readWorklist(this.worklistDay);
      const flowRead = ++this.patientFlowRead;
      this.dashboardService.getPatientFlow().subscribe({
        next: (data) => {
          if (flowRead !== this.patientFlowRead) return;
          this.patientFlowData.set(data);
          this.noteRead('patientFlow');
        },
        error: (err: unknown) => {
          if (flowRead === this.patientFlowRead) this.noteUnread(err, 'patientFlow');
        },
      });
    }
  }

  searchPatients(event: Event): void {
    const input = event.target as HTMLInputElement;
    const q = input.value.trim();
    input.value = '';
    if (q) {
      // QA D3750: the typed term travels in the navigation state, never in the URL.
      this.router.navigate(['/patients'], patientSearchState(q));
    } else {
      this.router.navigate(['/patients']);
    }
  }

  // ────────────────────────────────────────────────────────────
  // PRIVATE INITIALIZERS
  // ────────────────────────────────────────────────────────────

  private initGreeting(): void {
    const h = hospitalClock().hour;
    if (h < 12) this.greeting.set(this.t('DASHBOARD.GREETING_MORNING'));
    else if (h < 17) this.greeting.set(this.t('DASHBOARD.GREETING_AFTERNOON'));
    else this.greeting.set(this.t('DASHBOARD.GREETING_EVENING'));
  }

  /** Translate helper that falls back to the key when no translation is registered. */
  private t(key: string): string {
    const value = this.translate.instant(key);
    return value === key ? key : value;
  }

  /** Locale-aware version of the long-form date shown beneath the hero greeting. */
  private formatTodayLabel(lang: string | null | undefined): string {
    const localeTag = this.toBrowserLocaleTag(lang);
    return new Date().toLocaleDateString(
      localeTag,
      inHospitalZone({
        weekday: 'long',
        year: 'numeric',
        month: 'long',
        day: 'numeric',
      }),
    );
  }

  /** Maps the i18n key (`fr`, `en`, `es`) to a BCP-47 locale tag for the browser APIs. */
  private toBrowserLocaleTag(lang: string | null | undefined): string {
    switch ((lang ?? '').toLowerCase()) {
      case 'fr':
        return 'fr-FR';
      case 'es':
        return 'es-ES';
      default:
        return 'en-US';
    }
  }

  /** Mirrors the billing page's XOF formatting so amounts read identically. */
  formatInvoiceAmount(amount: number): string {
    // QA D621: "4 000 F CFA" in every language, not XOF / F CFA4,000.
    return formatCfa(amount);
  }

  private initProfile(): void {
    const profile = this.auth.getUserProfile();
    this.userName.set(personName(profile) || profile?.username?.trim() || 'User');

    // Set role flags
    this.isSuperAdmin.set(this.auth.hasAnyRole(['ROLE_SUPER_ADMIN']));
    this.isHospitalAdmin.set(this.auth.hasAnyRole(['ROLE_HOSPITAL_ADMIN', 'ROLE_ADMIN']));
    this.isDoctor.set(this.auth.hasAnyRole(['ROLE_DOCTOR', 'ROLE_PHYSICIAN', 'ROLE_SURGEON']));
    this.isNurse.set(this.auth.hasAnyRole(['ROLE_NURSE']));
    this.isMidwife.set(this.auth.hasAnyRole(['ROLE_MIDWIFE']));
    this.isReceptionist.set(this.auth.hasAnyRole(['ROLE_RECEPTIONIST']));
    // Technicians share the bench view — only mapping LAB_SCIENTIST dropped
    // them onto the generic fallback view (2026-08-23 role audit; the spec
    // hand-set this flag for technicians and masked the drift).
    this.isLabScientist.set(this.auth.hasAnyRole(['ROLE_LAB_SCIENTIST', 'ROLE_LAB_TECHNICIAN']));
    this.isLabManager.set(this.auth.hasAnyRole(['ROLE_LAB_MANAGER']));
    this.isLabDirector.set(this.auth.hasAnyRole(['ROLE_LAB_DIRECTOR']));
    this.isQualityManager.set(this.auth.hasAnyRole(['ROLE_QUALITY_MANAGER']));
    this.isPharmacist.set(this.auth.hasAnyRole(['ROLE_PHARMACIST']));
    this.isRadiologist.set(this.auth.hasAnyRole(['ROLE_RADIOLOGIST']));
    this.isBillingSpecialist.set(this.auth.hasAnyRole(['ROLE_BILLING_SPECIALIST']));
    this.isAccountant.set(this.auth.hasAnyRole(['ROLE_ACCOUNTANT']));
    this.isPatient.set(this.auth.hasAnyRole(['ROLE_PATIENT']));

    // Title prefix
    if (this.auth.hasAnyRole(['ROLE_DOCTOR', 'ROLE_PHYSICIAN', 'ROLE_SURGEON'])) {
      this.userTitle.set(this.t('DASHBOARD.TITLE_DOCTOR'));
    } else {
      this.userTitle.set('');
    }
  }

  private loadDashboardData(background = false): void {
    // For the reads started below, in this call: a background load empties no list first.
    this.quietLoad = background;
    const load = ++this.loadSeq;
    const failures = new Set<DashboardSource>();
    this.loadFailures = failures;
    if (!background) {
      this.loading.set(true);
      this.unreadSources.set(new Set());
      this.scheduleLoading.set(true);
    }
    if (this.isNurse()) this.loadWalkIns();

    let pending = 0;
    // Every read of this load has answered or failed.
    const settle = () => {
      this.loading.set(false);
      if (load !== this.loadSeq) return;
      this.loadFailures = null;
      // A background load kept the marks while it was out: what it read is current again.
      if (background) this.unreadSources.set(failures);
      if (!this.dataUnread()) this.recoveryReread.settled();
    };
    const done = () => {
      if (--pending <= 0) settle();
    };
    // QA OFF-04: a read that got no answer (no connection, a server error) leaves its figures
    // unknown: said on the dashboard, and never shown as zero. A refusal (4xx) is an answer.
    const unread = (err: unknown, source: DashboardSource) => {
      this.noteUnread(err, source);
      done();
    };

    // Hospital-admin summary. Not for the organisation's administrator: the
    // server refuses it (the summary holds audit rows and a consult backlog).
    if (this.isHospitalAdmin() && !this.isSuperAdmin() && !this.actsAsPlainAdmin()) {
      pending++;
      const today = localDateString();
      this.dashboardService.getHospitalAdminSummary(today).subscribe({
        next: (s) => {
          this.hospitalAdminSummary.set(s);
          done();
        },
        error: (err: unknown) => unread(err, 'hospitalAdmin'),
      });
    }

    // Lab Director summary
    if (this.isLabDirector()) {
      pending++;
      this.dashboardService.getLabDirectorSummary().subscribe({
        next: (d) => {
          this.labDirectorDashboard.set(d);
          done();
        },
        error: (err: unknown) => unread(err, 'labDirector'),
      });
    }

    // Lab bench stat strip (role audit D2). The lab view is shown to lab
    // scientists, technicians and managers; /dashboard/lab-ops/summary now
    // admits all three, so its three cards can stop being em-dashes.
    if (this.isLabScientist() || this.isLabManager()) {
      pending++;
      this.dashboardService.getLabOpsSummary().subscribe({
        next: (d) => {
          this.labOpsSummary.set(d);
          done();
        },
        error: (err: unknown) => unread(err, 'labOps'),
      });
    }

    // Dispense queue — the pharmacist stat strip AND the fallback work card
    // a PHARMACY_VERIFIER lands on (role audit D1/D2). size=1 because only
    // totalElements is rendered.
    if (this.auth.hasAnyRole(['ROLE_PHARMACIST', 'ROLE_PHARMACY_VERIFIER'])) {
      pending++;
      this.pharmacyService.getDispenseWorkQueue(0, 1).subscribe({
        next: (r) => {
          this.dispenseQueueCount.set(r?.data?.totalElements ?? 0);
          done();
        },
        error: (err: unknown) => unread(err, 'dispense'),
      });
    }

    // QA D4200 (r81): the stock card of the store manager and the inventory clerk. The endpoint
    // admits both; a failed read leaves the card out rather than showing « 0 article ».
    if (this.auth.hasAnyRole(['ROLE_STORE_MANAGER', 'ROLE_INVENTORY_CLERK'])) {
      pending++;
      this.pharmacyService.getReorderAlerts().subscribe({
        next: (r) => {
          this.stockAlerts.set(r?.data ?? []);
          done();
        },
        error: (err: unknown) => unread(err, 'stock'),
      });
    }

    if (this.isPharmacist()) {
      pending++;
      this.refillApproval.pendingCount().subscribe({
        next: (n) => {
          this.refillPendingCount.set(n);
          done();
        },
        error: (err: unknown) => unread(err, 'refill'),
      });
    }

    // Claims list — the CLAIMS_REVIEWER fallback work card (role audit D1).
    if (this.auth.hasAnyRole(['ROLE_CLAIMS_REVIEWER'])) {
      pending++;
      this.pharmacyService.listClaimsByHospital(0, 1).subscribe({
        next: (r) => {
          this.pharmacyClaimsCount.set(r?.data?.totalElements ?? 0);
          done();
        },
        error: (err: unknown) => unread(err, 'claims'),
      });
    }

    if (this.activeView() === 'fallback' && this.isImagingTechnician()) {
      this.loadImagingTechnicianOrders();
    }

    // Radiologist stat strip (role audit D2). Derived from the hospital-wide
    // imaging order list — there is no imaging dashboard summary endpoint, and
    // two counts is what this data honestly supports.
    if (this.isRadiologist()) {
      pending++;
      this.imagingService.getAllOrders().subscribe({
        next: (orders) => {
          const notYetPerformed = new Set(['ORDERED', 'SCHEDULED']);
          this.imagingPendingCount.set(orders.filter((o) => notYetPerformed.has(o.status)).length);
          // COMPLETED means the study was performed; RESULTS_AVAILABLE means a
          // report exists. The gap between them is the reporting backlog.
          this.imagingAwaitingReportCount.set(
            orders.filter((o) => o.status === 'COMPLETED').length,
          );
          done();
        },
        error: (err: unknown) => unread(err, 'imaging'),
      });
    }

    // Quality Manager summary
    if (this.isQualityManager()) {
      pending++;
      this.dashboardService.getQualityManagerSummary().subscribe({
        next: (d) => {
          this.qualityManagerDashboard.set(d);
          done();
        },
        error: (err: unknown) => unread(err, 'quality'),
      });
    }

    // Hero hospital chip (clinicians). Not counted in `pending`: the hero
    // renders without it and fills in when the name arrives.
    const heroHospitalId = this.isClinician() ? this.auth.getHospitalId() : null;
    if (heroHospitalId) {
      this.hospitalService.getById(heroHospitalId).subscribe({
        next: (h) => this.hospitalName.set(h.name ?? null),
        error: () => this.hospitalName.set(null),
      });
    } else {
      // No scope to name. Leaving the previous value standing put "Hôpital A"
      // in the hero beside "select a hospital to continue" — the header
      // contradicting the page under it. The unnamed hero is the honest one.
      this.hospitalName.set(null);
    }

    // Clinical dashboard (doctor / nurse / midwife)
    if (this.isClinician()) {
      pending++;
      this.dashboardService.getClinicalDashboard().subscribe({
        next: (d) => {
          this.kpis.set(d.kpis ?? []);
          this.alerts.set(d.alerts ?? []);
          this.inboxCounts.set(d.inboxCounts ?? null);
          this.onCallStatus.set(d.onCallStatus ?? null);
          this.roomedPatients.set(d.roomedPatients ?? []);
          this.specialization.set(d.specialization ?? null);
          this.departmentName.set(d.departmentName ?? null);
          done();
        },
        error: (err: unknown) => unread(err, 'clinical'),
      });
    }

    // Physician Cockpit (doctor-only)
    if (this.isDoctor()) {
      pending++;
      this.dashboardService.getCriticalStrip().subscribe({
        next: (cs) => {
          this.criticalStrip.set(cs);
          done();
        },
        error: (err: unknown) => unread(err, 'criticalStrip'),
      });

      pending++;
      const read = ++this.worklistRead;
      this.dashboardService.getWorklist(undefined, undefined, this.worklistDay).subscribe({
        next: (items) => {
          if (read === this.worklistRead) this.worklistItems.set(items);
          done();
        },
        // A newer read (another day picked, a live event) speaks for the list, not this one.
        error: (err: unknown) => (read === this.worklistRead ? unread(err, 'worklist') : done()),
      });

      pending++;
      const flowRead = ++this.patientFlowRead;
      this.dashboardService.getPatientFlow().subscribe({
        next: (data) => {
          if (flowRead === this.patientFlowRead) this.patientFlowData.set(data);
          done();
        },
        // A newer read (a live event) speaks for the board, not this one.
        error: (err: unknown) =>
          flowRead === this.patientFlowRead ? unread(err, 'patientFlow') : done(),
      });

      pending++;
      this.dashboardService.getInbox().subscribe({
        next: (items) => {
          this.inboxItems.set(items);
          done();
        },
        error: (err: unknown) => unread(err, 'inbox'),
      });

      pending++;
      this.loadResultReviewQueue(done);
    }

    // Today's appointments (for roles that can see them). Route access is
    // required too: radiologists/anesthesiologists/physiotherapists hold the
    // permission in the static map but the backend rejects them — the call
    // was a guaranteed 403 on every load (2026-08-23 role audit).
    if (
      this.permissions.hasPermission('View Appointments') &&
      this.canAccessRoute('/appointments')
    ) {
      pending++;
      const today = localDateString();
      const request = ++this.appointmentRequest;
      const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
      this.appointmentsError.set(false);
      if (!this.quietLoad) this.appointmentsLoading.set(true);
      this.appointmentService.list({ fromDate: today, toDate: today }).subscribe({
        next: (appts) => {
          if (
            request !== this.appointmentRequest ||
            hospitalId !== this.roleContext.effectiveHospitalIdForRequest()
          ) {
            done();
            return;
          }
          this.appointmentsLoading.set(false);
          const sorted = [...appts].sort((a, b) => a.startTime.localeCompare(b.startTime));
          this.todayAppointments.set(sorted);
          this.scheduleLoading.set(false);
          done();
        },
        error: (err: unknown) => {
          if (
            request !== this.appointmentRequest ||
            hospitalId !== this.roleContext.effectiveHospitalIdForRequest()
          ) {
            done();
            return;
          }
          this.noteUnread(err, 'appointments');
          this.todayAppointments.set([]);
          this.appointmentsError.set(true);
          this.appointmentsLoading.set(false);
          this.scheduleLoading.set(false);
          done();
        },
      });
    } else {
      this.appointmentRequest++;
      this.appointmentsLoading.set(false);
      this.appointmentsError.set(this.isNurse());
      this.scheduleLoading.set(false);
    }

    // Recent patients (doctors see their own recently encountered patients).
    // Also requires /patients route access: the permission alone is held by
    // roles (pharmacist, finance) whose GET /patients the backend rejects —
    // firing the call for them was a guaranteed 403, and the card's row
    // links navigate into the role-guarded /patients pages anyway.
    if (
      this.permissions.hasPermission('View Patient Records') &&
      this.canAccessRoute('/patients')
    ) {
      pending++;
      const recentObs = this.isDoctor()
        ? this.dashboardService.getRecentPatients()
        : this.patientService.list();
      recentObs.subscribe({
        next: (patients) => {
          this.recentPatients.set(patients.slice(0, 6));
          done();
        },
        error: (err: unknown) => unread(err, 'recentPatients'),
      });
    }

    // Billing snapshot — only for roles that land on the fallback view with
    // billing access (accountant / billing specialist); role views with their
    // own billing widgets (hospital admin) never render this card.
    if (
      this.activeView() === 'fallback' &&
      this.permissions.hasPermission('View Billing Summary') &&
      this.canAccessRoute('/billing')
    ) {
      pending++;
      this.billingService.searchInvoices({}, 0, 5).subscribe({
        next: (page) => {
          this.billingRecentInvoices.set(page.content);
          this.billingSnapshotLoaded.set(true);
          done();
        },
        error: (err: unknown) => unread(err, 'billing'),
      });
      if (this.canReadOverdue()) {
        pending++;
        this.billingService.getOverdue().subscribe({
          next: (overdue) => {
            // QA D6202 (r94): the count and the rows under it are the same list.
            this.billingOverdueInvoices.set(overdue);
            this.billingOverdueCount.set(overdue.length);
            this.billingOverdueTotal.set(
              overdue.reduce((sum, inv) => sum + (inv.balanceDue ?? 0), 0),
            );
            this.billingSnapshotLoaded.set(true);
            done();
          },
          // Rex F6 on #1940: its own read: the latest invoices that loaded do not vouch for « 0 overdue ».
          error: (err: unknown) => unread(err, 'billingOverdue'),
        });
      }
    }

    // QA D6207 (r94): the tills left open past their day, counted for whoever supervises the tills.
    if (this.canSuperviseTills()) {
      pending++;
      this.cashSessions.leftOpen().subscribe({
        next: (rows) => {
          this.tillsLeftOpen.set(Array.isArray(rows) ? rows.length : null);
          done();
        },
        error: (err: unknown) => unread(err, 'tills'),
      });
    }

    // Patient portal data (MyChart-style)
    if (this.isPatient()) {
      pending++;
      this.portalService.getHealthSummary().subscribe({
        next: (summary) => {
          this.healthSummary.set(summary);
          done();
        },
        error: (err: unknown) => unread(err, 'portal'),
      });

      pending++;
      const appointmentSeq = ++this.appointmentReadSeq;
      this.portalService.readMyAppointments().subscribe({
        next: (appts) => {
          // A newer read (the new-day refresh) already shown: its classifications stand.
          this.showAppointmentRead(appointmentSeq, appts);
          this.scheduleLoading.set(false);
          done();
        },
        error: (err: unknown) => {
          this.scheduleLoading.set(false);
          unread(err, 'portalAppointments');
        },
      });

      pending++;
      this.portalService.readMyMedications().subscribe({
        next: (meds) => {
          // QA D316: the card is "current" medications; a completed or
          // discontinued course stays on the medications page, not here.
          this.myMedications.set(currentMedications(meds));
          done();
        },
        error: (err: unknown) => unread(err, 'portalMedications'),
      });

      pending++;
      this.portalService.readMyLabResults(5).subscribe({
        next: (results) => {
          this.myLabResults.set(results);
          done();
        },
        error: (err: unknown) => unread(err, 'portalLabResults'),
      });

      pending++;
      this.portalService.readMyInvoices().subscribe({
        next: (invoices) => {
          this.myInvoices.set(invoices);
          done();
        },
        error: (err: unknown) => unread(err, 'portalInvoices'),
      });

      pending++;
      this.portalService.getMyCareTeam().subscribe({
        next: (team) => {
          this.myCareTeam.set(team);
          done();
        },
        error: (err: unknown) => unread(err, 'portal'),
      });
    }

    if (pending === 0) {
      settle();
      this.scheduleLoading.set(false);
    }
    this.quietLoad = false;
  }

  // ────────────────────────────────────────────────────────────
  // ACTIONS
  // ────────────────────────────────────────────────────────────

  acknowledgeAlert(alertId: string): void {
    this.dashboardService.acknowledgeAlert(alertId).subscribe({
      next: () =>
        this.alerts.update((list) =>
          list.map((a) => (a.id === alertId ? { ...a, acknowledged: true } : a)),
        ),
      // A failed acknowledge used to vanish silently — for nurses/midwives
      // the backend 403'd every click until the endpoint admitted them
      // (2026-08-23 role audit, B4). Surface any failure instead.
      error: () => this.toast.error(this.t('DASHBOARD.ALERT_ACK_FAILED')),
    });
  }

  /** Nurse station queue: outpatient walk-ins awaiting triage, including overnight arrivals. */
  loadWalkIns(): void {
    const request = ++this.walkInsRequest;
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    if (!this.quietLoad) this.walkIns.set([]);
    this.walkInsError.set(false);
    if (!this.roleContext.hasAnyActiveRole(['ROLE_NURSE'])) {
      this.walkInsLoading.set(false);
      return;
    }
    if (!hospitalId) {
      this.walkInsLoading.set(false);
      this.walkInsError.set(true);
      return;
    }
    if (!this.quietLoad) this.walkInsLoading.set(true);
    forkJoin([
      this.encounterService.list({ hospitalId, status: 'ARRIVED' }),
      this.encounterService.list({ hospitalId, status: 'TRIAGE' }),
    ]).subscribe({
      next: ([arrived, triage]) => {
        if (request !== this.walkInsRequest) return;
        const seen = new Set<string>();
        this.walkIns.set(
          [...arrived, ...triage].filter((e) => {
            if (
              e.hospitalId !== hospitalId ||
              isInpatientStay(e) ||
              e.appointmentId ||
              seen.has(e.id)
            )
              return false;
            seen.add(e.id);
            return true;
          }),
        );
        this.walkInsLoading.set(false);
      },
      error: () => {
        if (request !== this.walkInsRequest) return;
        this.walkInsLoading.set(false);
        this.walkInsError.set(true);
      },
    });
  }

  private loadImagingTechnicianOrders(): void {
    const request = ++this.imagingTechnicianRequest;
    if (!this.quietLoad) {
      this.imagingTechnicianLoading.set(true);
      this.imagingTechnicianOrders.set([]);
    }
    this.imagingTechnicianError.set(false);
    this.imagingService.getAllOrders().subscribe({
      next: (orders) => {
        if (request !== this.imagingTechnicianRequest) return;
        const actionable = new Set(['ORDERED', 'SCHEDULED', 'IN_PROGRESS']);
        this.imagingTechnicianOrders.set(
          orders.filter((order) => {
            const canCheckIn =
              !order.checkedInAt &&
              (actionable.has(order.status) || order.status === 'PENDING_AUTHORIZATION');
            const awaitsAuthorization =
              (order.status === 'ORDERED' || order.status === 'SCHEDULED') &&
              !!order.requiresAuthorization &&
              !(order.authorizationNumber ?? '').trim() &&
              order.priority !== 'URGENT' &&
              order.priority !== 'STAT';
            return (
              canCheckIn ||
              (actionable.has(order.status) &&
                order.technicianMayPerform !== false &&
                !awaitsAuthorization)
            );
          }),
        );
        this.imagingTechnicianLoading.set(false);
      },
      error: () => {
        if (request !== this.imagingTechnicianRequest) return;
        this.imagingTechnicianLoading.set(false);
        this.imagingTechnicianError.set(true);
      },
    });
  }

  refreshDashboard(): void {
    this.loadDashboardData();
  }

  toggleInboxSection(category: string): void {
    this.inboxCollapsedSections.update((s) => {
      const next = new Set(s);
      if (next.has(category)) {
        next.delete(category);
      } else {
        next.add(category);
      }
      return next;
    });
  }

  handleInboxAction(item: ClinicalInboxItem): void {
    if (item.category === 'REFILL_REQUEST') {
      this.router.navigate(['/refills']);
      return;
    }
    switch (item.actionType) {
      case 'SIGN':
        this.router.navigate(['/encounters']);
        break;
      case 'REPLY':
        this.router.navigate(['/chat']);
        break;
      case 'REVIEW':
        if (item.category === 'PHARMACY_CLARIFICATION') {
          this.router.navigate(['/prescriptions']);
        } else if (item.patientId) {
          this.openPatientSnapshot(item.patientId);
        }
        break;
      default:
        if (item.patientId) this.openPatientSnapshot(item.patientId);
    }
  }

  /**
   * Review of #1687: the day the worklist shows (unset: the server's today) and the number of the
   * latest read. The worklist moves to the new day by itself at midnight while the doctor picks
   * another; whichever read answers last, only the latest one asked is shown, and a refresh reads
   * the day on screen, never today in its place.
   */
  worklistDay: string | undefined;
  private worklistRead = 0;
  /**
   * Rex F8 on #1940: the page load and the live refresh read the flow board through one sequence,
   * like the worklist: only the latest read asked shows its rows or says it failed. A newer
   * failure followed by an older answer no longer clears the notice over stale locations.
   */
  private patientFlowRead = 0;

  reloadWorklistForDate(date: string): void {
    // Review of #1687: another day's rows (and their actions) are never shown under this day while
    // its read is in flight: the list empties at once.
    if (date !== this.worklistDay) this.worklistItems.set([]);
    this.worklistDay = date;
    this.readWorklist(date);
  }

  /**
   * Reads the worklist of `day` outside the page load (a live event, another day picked). Rex F5
   * on #1940: the latest read decides whether the list is current, and a failed one is said on the
   * list (the rows of the last answer stay under the notice, never an empty « no patients »).
   */
  private readWorklist(day: string | undefined): void {
    const read = ++this.worklistRead;
    this.dashboardService.getWorklist(undefined, undefined, day).subscribe({
      next: (items) => {
        if (read !== this.worklistRead) return;
        this.worklistItems.set(items);
        this.noteRead('worklist');
      },
      error: (err: unknown) => {
        if (read === this.worklistRead) this.noteUnread(err, 'worklist');
      },
    });
  }

  onStartEncounter(encounterId: string): void {
    this.encounterService.startEncounter(encounterId).subscribe({
      next: () => {
        this.router.navigate(['/encounters', encounterId]);
      },
      error: (err) => {
        const msg = err?.error?.message || 'Failed to start encounter';
        this.toast.error(msg);
      },
    });
  }

  /**
   * Open the snapshot drawer on a patient, with an explicit state for every
   * way it can fail to fill.
   *
   * `getPatientSnapshot` carries no `catchError` (deliberately — see the
   * service), and the endpoint answers 404 with no hospital scope, so the old
   * `error: () => close the drawer` turned an authorization refusal into a
   * drawer that flickered and vanished. A clinician clicking a patient and
   * seeing nothing happen has no way to tell a refusal from a dead button.
   */
  openPatientSnapshot(patientId: string): void {
    const request = ++this.snapshotRequest;
    const isCurrent = (): boolean => request === this.snapshotRequest;
    this.snapshotPatientId = patientId;
    this.snapshotDrawerOpen.set(true);
    this.patientSnapshot.set(null);
    this.snapshotError.set(null);
    if (!this.roleContext.hasHospitalScope()) {
      // Decline to read, as the chart's labs section does: the request would
      // be refused, and "not found" is not what happened.
      this.snapshotLoading.set(false);
      this.snapshotError.set('NO_SCOPE');
      return;
    }
    this.snapshotLoading.set(true);
    this.dashboardService.getPatientSnapshot(patientId).subscribe({
      next: (s) => {
        if (!isCurrent()) return;
        this.snapshotLoading.set(false);
        if (!s) {
          // `getPatientSnapshot` is `map((res) => res.data)` with no null
          // guard, so a 200 carrying no payload lands here. Rendered as
          // "open, not loading, no error" the drawer would draw nothing at
          // all — the dead button this whole state machine exists to stop.
          this.snapshotError.set('FAILED');
          return;
        }
        this.patientSnapshot.set(s);
      },
      error: (err: HttpErrorResponse) => {
        if (!isCurrent()) return;
        this.snapshotLoading.set(false);
        // 404 is #742's refusal, 403 is a restricted chart
        // (`PatientChartAccess.require`, E8 #54) and 401 is a dead session:
        // all three return the same answer however often they are asked, so
        // none of them gets a Retry. Only FAILED does.
        const refused = err?.status === 404 || err?.status === 403 || err?.status === 401;
        this.snapshotError.set(refused ? 'NOT_HERE' : 'FAILED');
      },
    });
  }

  /**
   * The drawer's Retry: the same read, on the patient it is already open on.
   * Reachable only from FAILED — neither refusal offers one, because asking
   * again returns the same answer.
   */
  retryPatientSnapshot(): void {
    const patientId = this.snapshotPatientId;
    if (!patientId) return;
    this.openPatientSnapshot(patientId);
  }

  /**
   * Acknowledge a result from the review panel.
   *
   * This used to filter the row out of the local array and nothing else,
   * although `POST /lab-results/{id}/acknowledge` exists, `LabService`
   * already wraps it, and the queue item's id IS the `LabResult` id
   * (`ResultReviewServiceImpl.toQueueItem` builds it from
   * `result.getId()`). So a physician acknowledging a CRITICAL row watched it
   * disappear while `LabResult.acknowledged` stayed false and the critical
   * escalation sweep went on paging for it.
   *
   * The row is removed only once the server has taken it; a failure leaves it
   * on screen and says so, because a control that silently does nothing is
   * worse than one that reports a problem.
   *
   * `resultQueueError` is deliberately NOT cleared here. Clearing it once the
   * last row was dismissed let a physician turn a 502 into the green "all
   * results reviewed" card by clicking through stale rows — the exact
   * all-clear removing `catchError` was meant to make impossible. Only a read
   * that actually succeeds clears it.
   */
  acknowledgeResult(resultId: string): void {
    if (this.acknowledgingResults().includes(resultId)) return;
    this.acknowledgingResults.update((ids) => [...ids, resultId]);
    const settle = (): void =>
      this.acknowledgingResults.update((ids) => ids.filter((id) => id !== resultId));
    this.labService.acknowledgeResult(resultId).subscribe({
      next: () => {
        this.resultQueue.update((q) => q.filter((r) => r.id !== resultId));
        settle();
      },
      error: (err: HttpErrorResponse) => {
        // 400 is the read-back refusal, and it reaches far more rows than the
        // Critical section: `CriticalValueNotificationService.isCritical`
        // stamps `criticalNotifiedAt` for a reference-range severity of HIGH
        // too, while the queue grades that row merely ABNORMAL. So the row
        // that needs a read-back cannot be identified from `abnormalFlag`;
        // the server's answer is what identifies it, and the message says
        // where the ceremony lives.
        // 404 has two causes and the message names both: the result is gone
        // (`findById(...).orElseThrow`, which runs FIRST) or it belongs to
        // another hospital (`requireResultInActiveHospital`). The second is
        // the common one here — the acknowledge is checked against the ACTIVE
        // hospital, while a panel left over from before a scope change can
        // still offer rows released at another one — but insisting on it
        // would send someone whose row was deleted to switch hospitals and
        // try again, from every hospital.
        //
        // NOT, as this comment said until #745: "the queue is built from ONE
        // Staff record (the earliest)". That premise is wrong twice over —
        // #742 verified `uq_staff_user_id` gives a user exactly one Staff row
        // platform-wide, and the queue is now read through
        // `findByOrderingStaff_IdAndHospital_Id`. The conclusion survives the
        // premise; the premise does not survive being checked.
        this.toast.error(
          this.t(
            err?.status === 400
              ? 'DASHBOARD.READ_BACK_REQUIRED'
              : err?.status === 404
                ? 'DASHBOARD.ACKNOWLEDGE_NOT_AVAILABLE'
                : 'DASHBOARD.ACKNOWLEDGE_FAILED',
          ),
        );
        settle();
      },
    });
  }

  /**
   * The review queue, with an explicit failure state.
   *
   * The service no longer turns a failure into an empty array: a 403 or an
   * outage drawn as "all results reviewed" is how a released result reaches
   * nobody. So the panel is told, and — when it has rows — keeps drawing
   * them under that notice rather than losing them to a transient failure.
   */
  loadResultReviewQueue(done?: () => void): void {
    // No scope, no read: the endpoint answers 404, and a 404 drawn as
    // "the results could not be loaded" sends a physician looking for an
    // outage. The panel renders the scope hint instead. `done()` still runs —
    // it is the dashboard's pending-load counter, not this read's result.
    if (!this.roleContext.hasHospitalScope()) {
      this.resultQueueRequest++;
      this.resultQueue.set([]);
      this.resultQueueError.set(false);
      this.resultQueueLoading.set(false);
      // Deferred, not called inline: every other contributor to the pending
      // counter settles asynchronously, and a synchronous `done()` here would
      // let `loading` flip false before the reads issued after this one are
      // even counted.
      queueMicrotask(() => done?.());
      return;
    }
    const request = ++this.resultQueueRequest;
    const isCurrent = (): boolean => request === this.resultQueueRequest;
    // NOT cleared here. Clearing on start hid the stale banner for the whole
    // request window, so a Retry that failed thirty seconds later showed the
    // rows as current for thirty seconds. Only a response clears it.
    // Set BEFORE the request: clearing the error while `resultQueue` is still
    // empty otherwise drew "all results reviewed" for the whole request
    // window, on the first load and again on every Retry.
    if (!this.quietLoad) this.resultQueueLoading.set(true);
    this.dashboardService.getResultReviewQueue().subscribe({
      next: (items) => {
        if (isCurrent()) {
          this.resultQueue.set(items);
          this.resultQueueError.set(false);
          this.resultQueueLoading.set(false);
        }
        done?.();
      },
      error: () => {
        if (isCurrent()) {
          // The rows are NOT cleared. A transient 502 on a refresh used to
          // take three critical results off the screen and leave an error
          // card where they had been; the panel draws them with the failure
          // stated above, exactly as the in-basket category does.
          this.resultQueueError.set(true);
          this.resultQueueLoading.set(false);
        }
        done?.();
      },
    });
  }

  closePatientSnapshot(): void {
    // Invalidate the read in flight too: without it, a snapshot arriving after
    // the drawer was closed re-populated it for the next patient opened.
    this.snapshotRequest++;
    this.snapshotDrawerOpen.set(false);
    this.patientSnapshot.set(null);
    this.snapshotLoading.set(false);
    this.snapshotError.set(null);
    this.snapshotPatientId = null;
  }

  // ────────────────────────────────────────────────────────────
  // TEMPLATE HELPERS
  // ────────────────────────────────────────────────────────────

  getAlertSeverityClass(severity: string): string {
    const map: Record<string, string> = {
      CRITICAL: 'severity-critical',
      URGENT: 'severity-urgent',
      WARNING: 'severity-warning',
      INFO: 'severity-info',
    };
    return `alert-item ${map[severity] ?? ''}`;
  }

  getAlertIcon(severity: string): string {
    const map: Record<string, string> = {
      CRITICAL: 'emergency',
      URGENT: 'warning',
      WARNING: 'info',
      INFO: 'info_i',
    };
    return map[severity] ?? 'notification_important';
  }

  getTriageClass(status: string): string {
    const map: Record<string, string> = {
      TRIAGED: 'triage-triaged',
      READY_FOR_PROVIDER: 'triage-ready',
      TRIAGE_IN_PROGRESS: 'triage-progress',
    };
    return `triage-badge ${map[status] ?? 'triage-default'}`;
  }

  getApptStatusClass(status: string): string {
    const map: Record<string, string> = {
      SCHEDULED: 'status-scheduled',
      CONFIRMED: 'status-confirmed',
      COMPLETED: 'status-completed',
      CANCELLED: 'status-cancelled',
      NO_SHOW: 'status-noshow',
      IN_PROGRESS: 'status-inprogress',
      REQUESTED: 'status-requested',
    };
    return `appt-status ${map[status] ?? ''}`;
  }

  getApptStatusLabel(status: string): string {
    // Read langTick so the template re-evaluates when the user switches language;
    // status values come from the API so they are not signals themselves.
    this.langTick();
    const map: Record<string, string> = {
      SCHEDULED: 'APPOINTMENTS.SCHEDULED',
      CONFIRMED: 'APPOINTMENTS.CONFIRMED',
      COMPLETED: 'DASHBOARD.DONE',
      CANCELLED: 'APPOINTMENTS.CANCELLED',
      NO_SHOW: 'APPOINTMENTS.NO_SHOW',
      IN_PROGRESS: 'DASHBOARD.IN_PROGRESS',
      REQUESTED: 'APPOINTMENTS.REQUESTED',
    };
    const key = map[status];
    // Any other status (CHECKED_IN, PENDING, RESCHEDULED…) used to be shown
    // as the raw wire token (D175): the shared vocabulary covers the rest.
    return key ? this.t(key) : this.enumLabels.transform(status, 'appointmentStatus');
  }

  getTrendIcon(trend: string): string {
    if (trend === 'up') return 'trending_up';
    if (trend === 'down') return 'trending_down';
    return 'trending_flat';
  }

  getTrendClass(trend: string): string {
    if (trend === 'up') return 'trend-pill trend-up';
    if (trend === 'down') return 'trend-pill trend-down';
    return 'trend-pill trend-stable';
  }

  getPatientInitials(name: string): string {
    return personInitials(name);
  }

  getAvatarColor(name: string): string {
    const colors = [
      '#0e7c6b',
      '#059669',
      '#7c3aed',
      '#d97706',
      '#dc2626',
      '#0891b2',
      '#db2777',
      '#65a30d',
    ];
    let hash = 0;
    for (let i = 0; i < (name?.length ?? 0); i++) {
      hash = name.charCodeAt(i) + ((hash << 5) - hash);
    }
    return colors[Math.abs(hash) % colors.length];
  }

  /** Format an ISO/HH:mm time string for display in the active locale. */
  formatApptTime(time: string): string {
    if (!time) return '';
    const [h, m] = time.split(':').map(Number);
    const sample = new Date();
    sample.setHours(h ?? 0, m ?? 0, 0, 0);
    const locale = this.toBrowserLocaleTag(this.translate.getCurrentLang());
    return sample.toLocaleTimeString(locale, clockTimeOptions(locale));
  }

  private formatTime(d: Date): string {
    const locale = this.toBrowserLocaleTag(this.translate.getCurrentLang());
    return d.toLocaleTimeString(locale, inHospitalZone(clockTimeOptions(locale)));
  }

  getIntegrationStatusClass(status: string): string {
    const map: Record<string, string> = {
      ACTIVE: 'integration-active',
      PILOT: 'integration-pilot',
      INACTIVE: 'integration-inactive',
      PENDING: 'integration-pending',
      DECOMMISSIONED: 'integration-decommissioned',
    };
    return `integration-badge ${map[status] ?? ''}`;
  }

  getAgingBucketColor(index: number): string {
    const colors = ['#059669', '#0e7c6b', '#d97706', '#ea580c', '#dc2626'];
    return colors[index] ?? '#64748b';
  }

  getPaymentMethodColor(method: string): string {
    const map: Record<string, string> = {
      CASH: '#059669',
      CREDIT_CARD: '#0e7c6b',
      DEBIT_CARD: '#7c3aed',
      INSURANCE: '#0891b2',
      BANK_TRANSFER: '#d97706',
      CHECK: '#ea580c',
      OTHER: '#64748b',
    };
    return map[method] ?? '#64748b';
  }

  formatMethodLabel(method: string): string {
    return this.enumLabels.transform(method, 'paymentMethod');
  }
}
