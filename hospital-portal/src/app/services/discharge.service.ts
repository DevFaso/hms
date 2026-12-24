import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, of } from 'rxjs';
import { backgroundRequestOptions } from './ws-transport';

/* ── Approvals ─────────────────────────────────────────────── */

export type DischargeStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELLED';

export interface DischargeApprovalRequest {
  registrationId: string;
  nurseStaffId: string;
  nurseAssignmentId: string;
  nurseSummary?: string;
}

export interface DischargeApprovalDecision {
  doctorStaffId: string;
  doctorAssignmentId: string;
  doctorNote?: string;
  rejectionReason?: string;
  dischargeDiagnosis?: string;
  /** QA R117: the keys of the open urgent alerts the doctor was shown, and discharges with all the same. */
  confirmedOpenAlerts?: readonly string[];
}

/** QA R117: an urgent alert of the patient nobody has acknowledged, worded by the server. */
export interface DischargeOpenAlert {
  /** Names the alert as it reads now; a worse reading of the same alert has another key. */
  key: string;
  /** The kind of alert, in the reader's language. */
  label: string | null;
  message: string | null;
  raisedAt: string | null;
}

/** What the dialog discharges: the stay itself, or a nurse's request the doctor approves. */
export type DischargeOpenAlertsSource = 'stay' | 'approval';

export interface DischargeApproval {
  id: string;
  status: DischargeStatus;
  patientId: string;
  patientName: string;
  registrationId: string;
  hospitalId: string;
  hospitalName: string;
  nurseStaffId: string;
  /** QA D1081: the requesting nurse's user (shared/authorship.service). */
  authorUserId?: string | null;
  nurseName: string;
  nurseAssignmentId: string;
  doctorStaffId?: string;
  doctorName?: string;
  doctorAssignmentId?: string;
  nurseSummary?: string;
  doctorNote?: string;
  rejectionReason?: string;
  requestedAt: string;
  approvedAt?: string;
  resolvedAt?: string;
  currentStayStatus?: string;
  stayStatusUpdatedAt?: string;
}

/* ── Summaries ─────────────────────────────────────────────── */

export type DischargeDisposition =
  | 'HOME'
  | 'HOME_WITH_HOME_HEALTH'
  | 'SKILLED_NURSING_FACILITY'
  | 'LONG_TERM_CARE_FACILITY'
  | 'REHABILITATION_FACILITY'
  | 'HOSPICE_HOME'
  | 'HOSPICE_FACILITY'
  | 'PSYCHIATRIC_FACILITY'
  | 'AGAINST_MEDICAL_ADVICE'
  | 'LEFT_WITHOUT_BEING_SEEN'
  | 'TRANSFERRED_TO_ANOTHER_HOSPITAL'
  | 'EXPIRED'
  | 'OTHER';

export type MedicationReconciliationAction =
  | 'CONTINUED'
  | 'DISCONTINUED'
  | 'NEW_STARTED'
  | 'MODIFIED'
  | 'RESUMED'
  | 'REPLACED'
  | 'TEMPORARY_ONLY';

export interface MedicationReconciliationItem {
  medicationName: string;
  dosage?: string;
  route?: string;
  frequency?: string;
  reconciliationAction: MedicationReconciliationAction;
  continueAtDischarge?: boolean;
  patientInstructions?: string;
}

export interface PendingTestResultItem {
  testType: string;
  testName: string;
  expectedResultDate?: string;
  followUpProvider?: string;
  isCritical?: boolean;
}

export interface FollowUpAppointmentItem {
  appointmentType: string;
  providerName?: string;
  specialty?: string;
  appointmentDate?: string;
  location?: string;
  purpose?: string;
}

export interface DischargeSummaryRequest {
  patientId: string;
  encounterId: string;
  hospitalId: string;
  dischargingProviderId: string;
  assignmentId: string;
  approvalRecordId?: string;
  dischargeDate: string;
  dischargeTime?: string;
  disposition: DischargeDisposition;
  dischargeDiagnosis: string;
  hospitalCourse?: string;
  dischargeCondition?: string;
  activityRestrictions?: string;
  dietInstructions?: string;
  woundCareInstructions?: string;
  followUpInstructions?: string;
  warningSigns?: string;
  patientEducationProvided?: string;
  medicationReconciliation?: MedicationReconciliationItem[];
  pendingTestResults?: PendingTestResultItem[];
  followUpAppointments?: FollowUpAppointmentItem[];
  additionalNotes?: string;
}

export interface DischargeSummary {
  id: string;
  patientId: string;
  patientName: string;
  patientMrn?: string;
  encounterId: string;
  encounterType?: string;
  hospitalId: string;
  hospitalName: string;
  dischargingProviderId: string;
  dischargingProviderName: string;
  assignmentId?: string;
  approvalRecordId?: string;
  dischargeDate: string;
  dischargeTime?: string;
  disposition: DischargeDisposition;
  dischargeDiagnosis: string;
  hospitalCourse?: string;
  dischargeCondition?: string;
  activityRestrictions?: string;
  dietInstructions?: string;
  woundCareInstructions?: string;
  followUpInstructions?: string;
  warningSigns?: string;
  patientEducationProvided?: string;
  medicationReconciliation?: MedicationReconciliationItem[];
  pendingTestResults?: PendingTestResultItem[];
  followUpAppointments?: FollowUpAppointmentItem[];
  providerSignature?: string;
  providerSignatureDateTime?: string;
  isFinalized: boolean;
  /** Review of #971 (D930): whether the signed-in user may update or delete this draft, as the server decides. */
  editableByCaller?: boolean | null;
  /** The signed-in user is its discharging provider, under any of their staff records. */
  writtenByCaller?: boolean | null;
  finalizedAt?: string;
  additionalNotes?: string;
  createdAt?: string;
  updatedAt?: string;
}

/** Minimal shape of GET /registrations page items — used to resolve the
 *  registrationId that a discharge-approval request must reference. */
export interface PatientRegistration {
  id: string;
  patientId?: string;
  hospitalId?: string;
  active?: boolean;
}

@Injectable({ providedIn: 'root' })
export class DischargeService {
  private readonly http = inject(HttpClient);
  private readonly approvalsUrl = '/discharge-approvals';
  private readonly summariesUrl = '/discharge-summaries';

  /* ── Approvals ── */

  requestApproval(req: DischargeApprovalRequest): Observable<DischargeApproval> {
    return this.http.post<DischargeApproval>(this.approvalsUrl, req);
  }

  /** QA R117: the open urgent alerts of the patient about to be discharged. */
  openAlerts(source: DischargeOpenAlertsSource, id: string): Observable<DischargeOpenAlert[]> {
    const base = source === 'stay' ? '/admissions' : this.approvalsUrl;
    return this.http.get<DischargeOpenAlert[]>(`${base}/${id}/open-alerts`);
  }

  approve(id: string, decision: DischargeApprovalDecision): Observable<DischargeApproval> {
    return this.http.post<DischargeApproval>(`${this.approvalsUrl}/${id}/approve`, decision);
  }

  reject(id: string, decision: DischargeApprovalDecision): Observable<DischargeApproval> {
    return this.http.post<DischargeApproval>(`${this.approvalsUrl}/${id}/reject`, decision);
  }

  cancel(id: string, staffId: string, reason?: string): Observable<DischargeApproval> {
    let params = new HttpParams().set('staffId', staffId);
    if (reason) params = params.set('reason', reason);
    return this.http.post<DischargeApproval>(`${this.approvalsUrl}/${id}/cancel`, null, {
      params,
    });
  }

  approvalsByHospital(
    hospitalId: string,
    status?: DischargeStatus,
  ): Observable<DischargeApproval[]> {
    let params = new HttpParams();
    if (status) params = params.set('status', status);
    return this.http.get<DischargeApproval[]>(`${this.approvalsUrl}/hospital/${hospitalId}`, {
      params,
    });
  }

  pendingApprovals(hospitalId: string): Observable<DischargeApproval[]> {
    return this.http.get<DischargeApproval[]>(
      `${this.approvalsUrl}/hospital/${hospitalId}/pending`,
    );
  }

  approvalsByPatient(patientId: string): Observable<DischargeApproval[]> {
    return this.http.get<DischargeApproval[]>(`${this.approvalsUrl}/patient/${patientId}`);
  }

  /**
   * Resolve the active hospital registration an approval request must
   * reference. The backend returns a BARE array (no Page envelope) and, when
   * patientId is present, filters by patient only — active=true narrows it.
   */
  findActiveRegistration(patientId: string, hospitalId: string): Observable<PatientRegistration[]> {
    const params = new HttpParams()
      .set('patientId', patientId)
      .set('hospitalId', hospitalId)
      .set('active', 'true')
      .set('size', '1');
    return this.http.get<PatientRegistration[]>('/registrations', { params });
  }

  /* ── Summaries ── */

  createSummary(req: DischargeSummaryRequest): Observable<DischargeSummary> {
    return this.http.post<DischargeSummary>(this.summariesUrl, req);
  }

  updateSummary(id: string, req: DischargeSummaryRequest): Observable<DischargeSummary> {
    return this.http.put<DischargeSummary>(`${this.summariesUrl}/${id}`, req);
  }

  /** The server knows who signs: the signed-in user, under whichever of their staff records. */
  finalizeSummary(id: string, providerSignature: string): Observable<DischargeSummary> {
    const params = new HttpParams().set('providerSignature', providerSignature);
    return this.http.post<DischargeSummary>(`${this.summariesUrl}/${id}/finalize`, null, {
      params,
    });
  }

  /**
   * QA D1596: the summary already written for an encounter (the stay's), or
   * null when none is, or it cannot be read: the discharge dialog then asks
   * for the diagnosis itself, and the server still enforces the one source.
   */
  summaryForEncounter(encounterId: string): Observable<DischargeSummary | null> {
    return this.http
      .get<DischargeSummary>(
        `${this.summariesUrl}/encounter/${encodeURIComponent(encounterId)}`,
        backgroundRequestOptions(),
      )
      .pipe(catchError(() => of(null)));
  }

  getSummary(id: string): Observable<DischargeSummary> {
    return this.http.get<DischargeSummary>(`${this.summariesUrl}/${id}`);
  }

  summariesByHospital(
    hospitalId: string,
    startDate: string,
    endDate: string,
  ): Observable<DischargeSummary[]> {
    const params = new HttpParams().set('startDate', startDate).set('endDate', endDate);
    return this.http.get<DischargeSummary[]>(`${this.summariesUrl}/hospital/${hospitalId}`, {
      params,
    });
  }

  unfinalizedSummaries(hospitalId: string): Observable<DischargeSummary[]> {
    return this.http.get<DischargeSummary[]>(
      `${this.summariesUrl}/hospital/${hospitalId}/unfinalized`,
    );
  }

  summariesWithPendingResults(hospitalId: string): Observable<DischargeSummary[]> {
    return this.http.get<DischargeSummary[]>(
      `${this.summariesUrl}/hospital/${hospitalId}/pending-results`,
    );
  }

  deleteSummary(id: string, deletedByProviderId: string): Observable<void> {
    const params = new HttpParams().set('deletedByProviderId', deletedByProviderId);
    return this.http.delete<void>(`${this.summariesUrl}/${id}`, { params });
  }
}
