import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Observable, map, catchError, of } from 'rxjs';

/* ── DTO interfaces matching backend exactly ── */

export interface SuperAdminSummary {
  totalUsers: number;
  activeUsers: number;
  inactiveUsers: number;
  totalHospitals: number;
  activeHospitals: number;
  inactiveHospitals: number;
  totalOrganizations: number;
  activeOrganizations: number;
  totalDepartments: number;
  totalPatients: number;
  totalRoles: number;
  totalAssignments: number;
  activeAssignments: number;
  inactiveAssignments: number;
  globalAssignments: number;
  activeGlobalAssignments: number;
  todayAppointmentsCount: number;
  totalEncounters: number;
  totalConsultations: number;
  totalLabOrders: number;
  totalLabResults: number;
  totalLabTestDefinitions: number;
  totalAdmissions: number;
  totalPrescriptions: number;
  totalTreatmentPlans: number;
  totalReferrals: number;
  generatedAt: string;
  recentAuditEvents: RecentAuditEvent[];
}

export interface SuperAdminRecentItem {
  id?: string;
  createdAt?: string;
  [key: string]: unknown;
}

/**
 * Aggregate response for `GET /api/super-admin/recent-activity?limit=N`,
 * the F5 follow-up from `docs/super-admin-cross-tenant-design.md`.
 *
 * Mirrors the backend `RecentActivityDTO` exactly. Each list carries the
 * same DTO shape the per-feed endpoint returns, so consumers (the
 * super-admin dashboard's `loadAll()`) can drop the eight individual
 * subscriptions and unpack one object instead.
 */
export interface SuperAdminRecentActivityBundle {
  encounters: SuperAdminRecentItem[];
  consultations: SuperAdminRecentItem[];
  labOrders: SuperAdminRecentItem[];
  labResults: SuperAdminRecentItem[];
  labTestDefinitions: SuperAdminRecentItem[];
  admissions: SuperAdminRecentItem[];
  prescriptions: SuperAdminRecentItem[];
  treatmentPlans: SuperAdminRecentItem[];
  referrals: SuperAdminRecentItem[];
}

export function emptyRecentActivityBundle(): SuperAdminRecentActivityBundle {
  return {
    encounters: [],
    consultations: [],
    labOrders: [],
    labResults: [],
    labTestDefinitions: [],
    admissions: [],
    prescriptions: [],
    treatmentPlans: [],
    referrals: [],
  };
}

export interface RecentAuditEvent {
  id: string;
  eventType: string;
  status: string;
  entityType: string | null;
  resourceId: string;
  resourceName: string | null;
  userName: string | null;
  roleName: string;
  hospitalName: string;
  eventTimestamp: string;
  eventDescription: string;
}

export interface ClinicalDashboard {
  kpis: DashboardKPI[];
  alerts: ClinicalAlert[];
  inboxCounts: InboxCounts;
  onCallStatus: OnCallStatus;
  roomedPatients: RoomedPatient[];
  specialization?: string;
  departmentName?: string;
}

export interface DashboardKPI {
  key: string;
  label: string;
  value: number;
  unit: string;
  deltaNum: number;
  trend: 'up' | 'down' | 'stable';
}

export interface ClinicalAlert {
  id: string;
  severity: 'CRITICAL' | 'URGENT' | 'WARNING' | 'INFO';
  type: string;
  title: string;
  message: string;
  patientId: string;
  patientName: string;
  timestamp: string;
  actionRequired: boolean;
  acknowledged: boolean;
  icon: string;
}

export interface InboxCounts {
  unreadMessages: number;
  pendingRefills: number;
  pendingResults: number;
  tasksToComplete: number;
  documentsToSign: number;
}

export interface OnCallStatus {
  isOnCall: boolean;
  shiftStart: string;
  shiftEnd: string;
  coveringFor: string[];
  backupProvider: string;
}

export interface RoomedPatient {
  id: string;
  encounterId: string;
  patientName: string;
  age: number;
  sex: string;
  mrn: string;
  room: string;
  triageStatus: string;
  chiefComplaint: string;
  waitTimeMinutes: number;
  arrivalTime: string;
  vitals: Record<string, unknown>;
  flags: string[];
  prepStatus: { labsDrawn: boolean; imagingOrdered: boolean; consentSigned: boolean };
}

/* ── Physician Cockpit DTOs ── */

export interface CriticalStrip {
  criticalLabsCount: number;
  waitingLongCount: number;
  pendingConsultsCount: number;
  unsignedNotesCount: number;
  pendingOrderReviewCount: number;
  activeSafetyAlertsCount: number;
}

export interface DoctorWorklistItem {
  patientId: string;
  encounterId: string;
  patientName: string;
  mrn: string;
  age: number;
  sex: string;
  room?: string;
  bed?: string;
  location?: string;
  chiefComplaint?: string;
  urgency: string;
  encounterStatus: string;
  waitMinutes?: number;
  latestVitalsSummary?: string;
  alerts?: string[];
  updatedAt: string;
}

export interface PatientFlowItem {
  patientId: string;
  encounterId?: string;
  admissionId?: string;
  patientName: string;
  room?: string;
  elapsedMinutes: number;
  nurseAssigned?: string;
  blockerTag?: string;
  urgency: string;
  state: string;
  flowSource: 'ENCOUNTER' | 'ADMISSION';
  /** QA D994: the visit's type, absent on an admission card and on an older server. */
  encounterType?: string | null;
  /** Recorded start, not reconstructed from elapsed minutes. */
  startedAt?: string | null;
}

export interface ClinicalInboxItem {
  id: string;
  category: string;
  source: string;
  patientName?: string;
  patientId?: string;
  subject: string;
  urgency: string;
  timestamp: string;
  actionType: string;
}

export interface DoctorResultQueueItem {
  id: string;
  patientName: string;
  patientId: string;
  testName: string;
  resultValue: string;
  /** QA D1095: the value's unit (the test definition's when none was typed). */
  resultUnit?: string | null;
  /** NORMAL | ABNORMAL | CRITICAL — the three-value family, nothing else. */
  abnormalFlag: string;
  /**
   * Which side of the reference range an abnormal value crossed, when the
   * backend knows (DoctorResultQueueItemDTO.abnormalDirection, the
   * AbnormalDirection enum). Absent on a normal result and on an abnormal one
   * whose side was never recorded — it was missing from this interface, so the
   * field the API has been sending all along was dropped on the floor.
   */
  abnormalDirection?: 'LOW' | 'HIGH';
  resultedAt: string;
  orderingContext?: string;
  /** QA D1016: the result corrects a released value the clinician may already have acted on. */
  corrected?: boolean;
  /** QA D2263: the order the result answers, for a follow-up order from the row. */
  labOrderId?: string | null;
  /** QA D2263: the physician has acknowledged the result. */
  acknowledged?: boolean;
  /** QA D2263: a critical value still waits for its read-back (acknowledge is refused until then). */
  readBackRequired?: boolean;
  /** QA D2263: when the critical value was read back, if it was. */
  readBackAt?: string | null;
}

export interface PatientSnapshot {
  patientId: string;
  name: string;
  age: number;
  sex: string;
  mrn: string;
  allergies: string[];
  /** QA D504 — the patient's sharing opt-out held back other hospitals' allergies. */
  allergiesWithheld?: boolean;
  /** QA D504 — the opt-out held back other hospitals' rows from every clinical list on this read. */
  recordsWithheld?: boolean;
  codeStatus?: string;
  activeDiagnoses: string[];
  activeMedications: { name: string; dose: string; frequency: string }[];
  recentVitals: { type: string; value: string; timestamp: string }[];
  // `test` is null when the result's lab order has no test definition.
  /** QA D1016: `corrected` when the result corrects a released value. */
  latestLabs: {
    test: string | null;
    value: string;
    flag: string;
    date: string;
    corrected?: boolean;
  }[];
  // `description` is null when the lab order has no test definition.
  pendingOrders: { type: string; description: string | null; orderedAt: string }[];
  // `type` is null when the encounter has no type, and `author` when the
  // staff record is gone — PatientSnapshotServiceImpl sends null rather
  // than an English word for either.
  recentNotes: { author: string | null; type: string | null; date: string; snippet: string }[];
  // `role` is null when the encounter staff has no job title on file.
  careTeam: { role: string | null; name: string }[];
}

interface ApiWrapper<T> {
  data: T;
  success: boolean;
}

/* ── Hospital Admin Summary DTOs ── */

export interface HospitalAdminSummary {
  hospitalId: string;
  asOfDate: string;
  appointments: HospitalAdminAppointmentMetrics;
  admissions: HospitalAdminAdmissionMetrics;
  consultations: HospitalAdminConsultationMetrics;
  staffing: HospitalAdminStaffingMetrics;
  billing: HospitalAdminBillingMetrics;
  recentAuditEvents: HospitalAdminAuditSnippet[];
  staffingByDepartment?: DepartmentStaffingRow[];
  consultBacklog?: ConsultBacklogItem[];
  auditTrend?: AuditDayCount[];
  invoiceAging?: InvoiceAgingBuckets;
  integrations?: IntegrationStatusRow[];
  paymentCollectionRate?: number;
  licenseAlerts?: LicenseExpiryAlert[];
  leave?: LeaveMetrics;
  paymentTrend?: PaymentTrendPoint[];
  paymentMethodBreakdown?: PaymentMethodBreakdown[];
  writeOffs?: WriteOffSummary;
  bedOccupancy?: BedOccupancy;
  wardOccupancy?: WardOccupancyRow[];
}

export interface HospitalAdminAppointmentMetrics {
  today: number;
  completed: number;
  noShows: number;
  cancelled: number;
  pending: number;
  inProgress: number;
}

export interface HospitalAdminAdmissionMetrics {
  active: number;
  admittedToday: number;
  dischargedToday: number;
  awaitingDischarge: number;
  /** QA D6304 (r94): of the active stays, those with no bed assigned. */
  withoutBed?: number;
}

export interface HospitalAdminConsultationMetrics {
  requested: number;
  acknowledged: number;
  inProgress: number;
  overdue: number;
}

export interface HospitalAdminStaffingMetrics {
  activeStaff: number;
  onShiftToday: number;
  staffOnLeaveToday: number;
  upcomingLeave: number;
}

export interface HospitalAdminBillingMetrics {
  overdueInvoices: number;
  openBalanceTotal: number;
}

export interface HospitalAdminAuditSnippet {
  id: string;
  eventType: string;
  status: string;
  entityType: string | null;
  resourceName: string | null;
  userName: string | null;
  eventTimestamp: string;
}

export interface DepartmentStaffingRow {
  departmentId: string;
  departmentName: string;
  scheduledShifts: number;
  cancelledShifts: number;
  activeStaff: number;
}

export interface ConsultBacklogItem {
  consultationId: string;
  patientName: string;
  specialtyRequested: string;
  urgency: string;
  status: string;
  requestedAt: string;
  slaDueBy: string;
  overdue: boolean;
}

export interface AuditDayCount {
  date: string;
  count: number;
}

export interface InvoiceAgingBucket {
  label: string;
  count: number;
  total: number;
}

export interface InvoiceAgingBuckets {
  current: InvoiceAgingBucket;
  days1to30: InvoiceAgingBucket;
  days31to60: InvoiceAgingBucket;
  days61to90: InvoiceAgingBucket;
  over90: InvoiceAgingBucket;
  grandTotal: number;
}

export interface IntegrationStatusRow {
  serviceType: string;
  provider: string | null;
  status: string;
  enabled: boolean;
  baseUrl: string;
}

export interface LicenseExpiryAlert {
  staffId: string;
  staffName: string;
  jobTitle: string;
  departmentName: string;
  licenseNumber: string;
  licenseExpiryDate: string;
  severity: 'EXPIRED' | 'CRITICAL' | 'WARNING';
  daysUntilExpiry: number;
}

export interface LeaveMetrics {
  onLeaveToday: number;
  upcomingLeaveNext7Days: number;
}

export interface PaymentTrendPoint {
  date: string;
  amount: number;
}

export interface PaymentMethodBreakdown {
  method: string;
  count: number;
  total: number;
}

export interface WriteOffSummary {
  cancelledCount: number;
  cancelledTotal: number;
}

export interface BedOccupancy {
  totalBeds: number;
  occupiedBeds: number;
  availableBeds: number;
  reservedBeds: number;
  maintenanceBeds: number;
  occupancyRate: number;
}

export interface WardOccupancyRow {
  wardId: string;
  wardName: string;
  wardType: string;
  totalBeds: number;
  occupiedBeds: number;
  availableBeds: number;
  occupancyRate: number;
}

/* ── Lab Director Dashboard DTOs ── */

export interface ApprovalAuditSnippet {
  definitionId: string;
  testName: string;
  action: string;
  performedBy: string;
  performedAt: string;
}

export interface LabDirectorDashboard {
  hospitalId: string;
  asOfDate: string;
  pendingDirectorApproval: number;
  pendingQaReview: number;
  draftDefinitions: number;
  activeDefinitions: number;
  validationStudiesPendingApproval: number;
  validationStudiesLast30Days: number;
  ordersToday: number;
  ordersCompletedToday: number;
  ordersInProgress: number;
  ordersCancelledThisWeek: number;
  avgTurnaroundMinutesToday: number | null;
  recentApprovalAudit: ApprovalAuditSnippet[];
}

/* ── Lab Operations Dashboard DTOs ── */

export interface LabOpsSummary {
  hospitalId: string;
  asOfDate: string;
  ordersToday: number;
  completedToday: number;
  cancelledToday: number;
  ordersThisWeek: number;
  completedThisWeek: number;
  ordersThisMonth: number;
  statusOrdered: number;
  statusPending: number;
  statusCollected: number;
  statusReceived: number;
  statusInProgress: number;
  statusResulted: number;
  statusVerified: number;
  priorityRoutine: number;
  priorityUrgent: number;
  priorityStat: number;
  avgTurnaroundMinutesToday: number | null;
  avgTurnaroundMinutesThisWeek: number | null;
  ordersOlderThan24h: number;
}

/* ── Quality Manager Dashboard DTOs ── */

export interface QualityManagerDashboard {
  hospitalId: string;
  asOfDate: string;
  pendingQaReview: number;
  draftDefinitions: number;
  pendingDirectorApproval: number;
  activeDefinitions: number;
  totalValidationStudies: number;
  passedValidationStudies: number;
  failedValidationStudies: number;
  qualityPassRate: number | null;
  validationStudiesLast30Days: number;
  ordersCancelledThisWeek: number;
  ordersToday: number;
}

/* ── KPI Dashboard DTOs (roadmap row 32) ── */

export interface KpiDashboard {
  hospitalId?: string;
  from: string;
  to: string;
  doorToDoctor: KpiDoorToDoctor;
  dispenseLeadTime: KpiDispenseLeadTime;
  noShowRate: KpiNoShowRate;
  /**
   * Per-day timeseries for sparkline rendering. Only present when the
   * caller passes `withTrends=true` to `getKpiDashboard`. Days that
   * lacked samples for a given KPI carry `undefined`/`null` for that
   * field; the sparkline draws a gap rather than a misleading zero.
   */
  trend?: KpiTrendPoint[];
}

export interface KpiDoorToDoctor {
  sampleSize: number;
  averageMinutes?: number;
  medianMinutesEstimate?: number;
}

export interface KpiDispenseLeadTime {
  sampleSize: number;
  averageMinutes?: number;
}

export interface KpiNoShowRate {
  totalAppointments: number;
  noShowCount: number;
  rate?: number;
}

export interface KpiTrendPoint {
  date: string;
  doorToDoctorAverageMinutes?: number;
  dispenseLeadTimeAverageMinutes?: number;
  noShowRate?: number;
}

/* ── Platform Analytics DTOs ── */

export interface PlatformAnalytics {
  /**
   * The hospital every figure is counted for (the one the super-admin selected), or null for the
   * whole network. `activeHospitals` alone is the network's in both cases: the page labels it.
   */
  hospitalId?: string | null;
  totalPatients: number;
  totalEncounters: number;
  totalAppointments: number;
  totalInvoices: number;
  totalLabOrders: number;
  totalPrescriptions: number;
  totalUsers: number;
  activeHospitals: number;
  appointmentTrend: TrendPoint[];
  encounterTrend: TrendPoint[];
  patientRegistrationTrend: TrendPoint[];
  appointmentsByStatus: Record<string, number>;
  encountersByStatus: Record<string, number>;
  invoicesByStatus: Record<string, number>;
  departmentUtilization: DepartmentUtilization[];
  hospitalMetrics: HospitalMetric[];
}

export interface TrendPoint {
  date: string;
  count: number;
}

export interface DepartmentUtilization {
  departmentId: string;
  hospitalName: string;
  departmentName: string;
  appointmentCount: number;
  encounterCount: number;
}

export interface HospitalMetric {
  hospitalId: string;
  hospitalName: string;
  patientCount: number;
  appointmentCount: number;
  staffCount: number;
}

@Injectable({ providedIn: 'root' })
export class DashboardService {
  private readonly http = inject(HttpClient);

  /* ── Super Admin endpoints ── */

  getSummary(auditLimit = 10): Observable<SuperAdminSummary> {
    const params = new HttpParams().set('auditLimit', auditLimit);
    return this.http.get<SuperAdminSummary>('/super-admin/summary', { params });
  }

  private getSuperAdminRecent(slug: string, limit = 10): Observable<SuperAdminRecentItem[]> {
    const params = new HttpParams().set('limit', limit);
    return this.http.get<SuperAdminRecentItem[]>(`/api/super-admin/${slug}`, { params }).pipe(
      catchError((err) => {
        // Surface the failure in dev tools so 403/500/network errors don't
        // silently degrade to "no recent items" on the super-admin dashboard.
        console.error(`[super-admin] /${slug} failed`, err);
        return of([]);
      }),
    );
  }

  getRecentConsultations(limit = 10): Observable<SuperAdminRecentItem[]> {
    return this.getSuperAdminRecent('recent-consultations', limit);
  }

  getRecentLabOrders(limit = 10): Observable<SuperAdminRecentItem[]> {
    return this.getSuperAdminRecent('recent-lab-orders', limit);
  }

  getRecentLabResults(limit = 10): Observable<SuperAdminRecentItem[]> {
    return this.getSuperAdminRecent('recent-lab-results', limit);
  }

  getRecentLabTestDefinitions(limit = 10): Observable<SuperAdminRecentItem[]> {
    return this.getSuperAdminRecent('recent-lab-test-definitions', limit);
  }

  getRecentAdmissions(limit = 10): Observable<SuperAdminRecentItem[]> {
    return this.getSuperAdminRecent('recent-admissions', limit);
  }

  getRecentPrescriptions(limit = 10): Observable<SuperAdminRecentItem[]> {
    return this.getSuperAdminRecent('recent-prescriptions', limit);
  }

  getRecentTreatmentPlans(limit = 10): Observable<SuperAdminRecentItem[]> {
    return this.getSuperAdminRecent('recent-treatment-plans', limit);
  }

  getRecentReferrals(limit = 10): Observable<SuperAdminRecentItem[]> {
    return this.getSuperAdminRecent('recent-referrals', limit);
  }

  /**
   * Aggregate recent-activity feed (F5 in
   * docs/super-admin-cross-tenant-design.md). Replaces the eight
   * individual `getRecent*` calls in `super-admin.ts`'s `loadAll()`
   * with a single round-trip. Keys mirror the per-feed slugs:
   *
   *   consultations / labOrders / labResults / labTestDefinitions /
   *   admissions / prescriptions / treatmentPlans / referrals / encounters
   *
   * A transport failure returns null so callers distinguish unavailable
   * data from a successful response containing no recent records.
   */
  getRecentActivity(limit = 10): Observable<SuperAdminRecentActivityBundle | null> {
    const params = new HttpParams().set('limit', limit);
    return this.http
      .get<SuperAdminRecentActivityBundle>('/api/super-admin/recent-activity', { params })
      .pipe(
        catchError((err) => {
          console.error('[super-admin] /recent-activity failed', err);
          return of(null);
        }),
      );
  }

  /* ── Clinical Dashboard (doctor / physician / surgeon) ── */

  getClinicalDashboard(): Observable<ClinicalDashboard> {
    return this.http
      .get<ApiWrapper<ClinicalDashboard>>('/me/clinical-dashboard')
      .pipe(map((res) => res.data));
  }

  getCriticalAlerts(hours = 24): Observable<ClinicalAlert[]> {
    const params = new HttpParams().set('hours', hours);
    return this.http.get<ApiWrapper<ClinicalAlert[]>>('/me/critical-alerts', { params }).pipe(
      map((res) => res.data ?? []),
      catchError(() => of([])),
    );
  }

  acknowledgeAlert(alertId: string): Observable<void> {
    return this.http.post<void>(`/me/alerts/${alertId}/acknowledge`, {});
  }

  getInboxCounts(): Observable<InboxCounts> {
    return this.http.get<ApiWrapper<InboxCounts>>('/me/inbox-counts').pipe(map((res) => res.data));
  }

  getRoomedPatients(): Observable<RoomedPatient[]> {
    return this.http.get<ApiWrapper<RoomedPatient[]>>('/me/roomed-patients').pipe(
      map((res) => res.data ?? []),
      catchError(() => of([])),
    );
  }

  getRecentPatients(): Observable<import('../services/patient.service').PatientResponse[]> {
    return this.http
      .get<ApiWrapper<import('../services/patient.service').PatientResponse[]>>(
        '/me/recent-patients',
      )
      .pipe(
        map((res) => res.data ?? []),
        catchError(() => of([])),
      );
  }

  getOnCallStatus(): Observable<OnCallStatus> {
    return this.http
      .get<ApiWrapper<OnCallStatus>>('/me/on-call-status')
      .pipe(map((res) => res.data));
  }

  /* ── Physician Cockpit endpoints ── */

  getCriticalStrip(): Observable<CriticalStrip> {
    return this.http
      .get<ApiWrapper<CriticalStrip>>('/me/critical-strip')
      .pipe(map((res) => res.data));
  }

  getWorklist(status?: string, urgency?: string, date?: string): Observable<DoctorWorklistItem[]> {
    let params = new HttpParams();
    if (status) params = params.set('status', status);
    if (urgency) params = params.set('urgency', urgency);
    if (date) params = params.set('date', date);
    return this.http.get<ApiWrapper<DoctorWorklistItem[]>>('/me/worklist', { params }).pipe(
      map((res) => res.data ?? []),
      catchError(() => of([])),
    );
  }

  getPatientFlow(): Observable<Record<string, PatientFlowItem[]>> {
    return this.http.get<ApiWrapper<Record<string, PatientFlowItem[]>>>('/me/patient-flow').pipe(
      map((res) => res.data ?? {}),
      catchError(() => of({})),
    );
  }

  getInbox(): Observable<ClinicalInboxItem[]> {
    return this.http.get<ApiWrapper<ClinicalInboxItem[]>>('/me/inbox').pipe(
      map((res) => res.data ?? []),
      catchError(() => of([])),
    );
  }

  /**
   * `GET /me/results/review-queue` — the released lab/imaging results on
   * orders this physician placed (MeController, ROLE_DOCTOR / ROLE_PHYSICIAN /
   * ROLE_SURGEON).
   *
   * The `catchError(() => of([]))` this used to carry is gone on purpose: a
   * 403 or an outage rendered as an empty queue is indistinguishable from
   * "nothing to review", which is exactly how a released result reaches
   * nobody. Callers render an explicit error state; the dashboard's own call
   * site already had an `error` handler.
   */
  getResultReviewQueue(): Observable<DoctorResultQueueItem[]> {
    return this.http
      .get<ApiWrapper<DoctorResultQueueItem[]>>('/me/results/review-queue')
      .pipe(map((res) => res.data ?? []));
  }

  getPatientSnapshot(patientId: string): Observable<PatientSnapshot> {
    return this.http
      .get<ApiWrapper<PatientSnapshot>>(`/me/patients/${patientId}/snapshot`)
      .pipe(map((res) => res.data));
  }

  /* ── Platform Analytics (Super Admin) ── */

  /**
   * The analytics of the hospital in scope: the server counts for the hospital the request is pinned
   * to (the `X-Hospital-Id` the interceptor sends for the super-admin's selection), or for every
   * hospital in global view. The answer names the hospital it was counted for.
   *
   * No `catchError` here, on purpose (QA analytics-scope): a failure answered `{}` rendered as a page of empty
   * cards, indistinguishable from a network with nothing in it. The page shows the error and a retry.
   */
  getAnalytics(trendDays = 14): Observable<PlatformAnalytics> {
    const params = new HttpParams().set('trendDays', trendDays);
    return this.http.get<PlatformAnalytics>('/super-admin/analytics', { params });
  }

  /* ── Operational KPI dashboard (row 32) ── */

  /**
   * Door-to-doctor + dispense lead time + no-show rate for the current
   * hospital context (resolved server-side from the JWT
   * `hospital_id` claim). Returns an empty rollup when the caller has
   * no active hospital pin (e.g. raw SUPER_ADMIN session).
   */
  getKpiDashboard(from: string, to: string, withTrends = false): Observable<KpiDashboard> {
    let params = new HttpParams().set('from', from).set('to', to);
    if (withTrends) {
      params = params.set('withTrends', 'true');
    }
    return this.http.get<KpiDashboard>('/api/kpi/dashboard', { params });
  }

  /* ── Hospital Admin Summary ── */

  getHospitalAdminSummary(date?: string, auditLimit = 10): Observable<HospitalAdminSummary> {
    let params = new HttpParams().set('auditLimit', auditLimit);
    if (date) params = params.set('date', date);
    return this.http
      .get<HospitalAdminSummary>('/dashboard/hospital-admin/summary', { params })
      .pipe(catchError(() => of({} as HospitalAdminSummary)));
  }

  /* ── Lab Director Summary ── */

  getLabDirectorSummary(): Observable<LabDirectorDashboard> {
    return this.http
      .get<LabDirectorDashboard>('/dashboard/lab-director/summary')
      .pipe(catchError(() => of({} as LabDirectorDashboard)));
  }

  /* ── Lab Ops Summary ── */

  getLabOpsSummary(): Observable<LabOpsSummary> {
    return this.http.get<LabOpsSummary>('/dashboard/lab-ops/summary');
  }

  /* ── Quality Manager Summary ── */

  getQualityManagerSummary(): Observable<QualityManagerDashboard> {
    return this.http
      .get<QualityManagerDashboard>('/dashboard/quality-manager/summary')
      .pipe(catchError(() => of({} as QualityManagerDashboard)));
  }
}
