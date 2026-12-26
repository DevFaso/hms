import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Observable } from 'rxjs';
import { MobileMoneyOperator } from '../shared/mobile-money-operator';
import { compactBody } from '../shared/identifier-body';

export type CheckInVisitType = 'CONSULTATION' | 'CPN' | 'CPON' | 'FOLLOW_UP' | 'EMERGENCY';

export interface ReceptionDashboardSummary {
  date: string;
  hospitalId: string;
  scheduledToday: number;
  arrivedCount: number;
  waitingCount: number;
  inProgressCount: number;
  noShowCount: number;
  completedCount: number;
  walkInCount: number;
  /** QA D6201 (r94): of these rows, the visits still open from an earlier day. */
  carriedOverCount?: number;
}

export type QueueStatus =
  | 'SCHEDULED'
  | 'CONFIRMED'
  | 'CHECKED_IN'
  | 'ARRIVED'
  | 'IN_PROGRESS'
  | 'NO_SHOW'
  | 'COMPLETED'
  | 'WALK_IN'
  | 'CANCELLED'
  | 'LEFT_WITHOUT_BEING_SEEN'
  | string;

export interface ReceptionQueueItem {
  /** QA D1489: a check-in on either is refused, so the row does not offer one. */
  patientDeceased?: boolean;
  registrationInactive?: boolean;
  appointmentId: string | null;
  patientId: string;
  patientName: string;
  mrn: string | null;
  dateOfBirth: string | null;
  appointmentTime: string | null;
  providerName: string | null;
  departmentName: string | null;
  appointmentReason: string | null;
  status: QueueStatus;
  /** QA D1400 + D1401: the filters that open this row, by the rule the summary counts through. */
  queueFilters?: string[];
  waitMinutes: number;
  encounterId: string | null;
  hasInsuranceIssue: boolean;
  /** R116-P1-09: which one, as the worklist names it: a patient with no insurance is not « a problem ». */
  insuranceIssueType?: InsuranceIssue['issueType'] | null;
  hasOutstandingBalance: boolean;
  /** QA D4236: on the « Paiements en attente » rows, what the patient owes here and on which invoice. */
  openInvoiceCount?: number | null;
  balanceDue?: number | null;
  oldestOpenInvoiceNumber?: string | null;
  /** QA D1591: the patient pre-checked in from the portal, when, and whether they consented there. */
  preCheckedIn?: boolean;
  preCheckinTimestamp?: string | null;
  preCheckInConsent?: boolean;
  /** QA D6201 (r94): the visit's own day (its appointment's, or a walk-in's arrival). */
  visitDate?: string | null;
  /** QA D6201 (r94): a visit of an earlier day, still open, carried on today's queue. */
  carriedOver?: boolean;
}

export interface InsuranceSummary {
  insuranceId: string | null;
  hasActiveCoverage: boolean;
  primaryPayer: string | null;
  policyNumber: string | null;
  expiresOn: string | null;
  expired: boolean;
  hasPrimary: boolean;
  verifiedAt: string | null;
  verifiedBy: string | null;
  /** QA D3150: the verifier's name, never their login; null when it names nobody. */
  verifiedByName?: string | null;
  /** QA D3258 (r70): the payer's name (never its code), the plan and when the coverage starts. */
  payerName?: string | null;
  planName?: string | null;
  effectiveFrom?: string | null;
  coveragePercent?: number | null;
  /** QA D3258: the default consultation tariff, and the payer's and the patient's share of it. */
  consultationFee?: number | null;
  consultationLabel?: string | null;
  suggestedPayerShare?: number | null;
  suggestedCopay?: number | null;
  /**
   * QA R97-01: the patient declared they have no insurance and pay for their own care here, and no
   * coverage is in force. Never an insurance problem.
   */
  selfPay?: boolean;
  selfPayDeclaredAt?: string | null;
}

export interface BillingSummary {
  openInvoiceCount: number;
  /** QA D3985 (r77): the open invoices plus the pharmacy fills still due. */
  totalBalanceDue: number;
  invoiceBalanceDue?: number | null;
  /** QA D3985: pharmacy fills that left « à facturer » and are still due. */
  pharmacyCreditCount?: number;
  pharmacyCreditDue?: number | null;
}

export interface AlertFlags {
  incompleteDemographics: boolean;
  missingInsurance: boolean;
  expiredInsurance: boolean;
  noPrimaryInsurance: boolean;
  outstandingBalance: boolean;
  /** QA D3985: a pharmacy fill left « à facturer » and is not settled. */
  pharmacyCreditDue?: boolean;
}

export interface FrontDeskPatientSnapshot {
  patientId: string;
  fullName: string;
  mrn: string | null;
  dob: string | null;
  phone: string | null;
  email: string | null;
  address: string | null;
  insurance: InsuranceSummary;
  billing: BillingSummary;
  alerts: AlertFlags;
}

export interface InsuranceIssue {
  appointmentId: string | null;
  encounterId?: string | null;
  patientId: string;
  patientName: string;
  mrn: string | null;
  appointmentTime: string | null;
  issueType: 'MISSING_INSURANCE' | 'EXPIRED_INSURANCE' | 'NO_PRIMARY';
  providerName: string | null;
  departmentName: string | null;
}

export interface FlowBoard {
  scheduled: ReceptionQueueItem[];
  confirmed: ReceptionQueueItem[];
  arrived: ReceptionQueueItem[];
  inProgress: ReceptionQueueItem[];
  noShow: ReceptionQueueItem[];
  completed: ReceptionQueueItem[];
  walkIn: ReceptionQueueItem[];
}

// ── MVP 11 types ────────────────────────────────────────────────────────────

export interface DuplicateCandidate {
  patientId: string;
  fullName: string;
  mrn: string | null;
  dateOfBirth: string | null;
  phone: string | null;
  email: string | null;
  confidenceScore: number;
}

export interface WaitlistEntryRequest {
  patientId: string;
  departmentId: string;
  preferredProviderId?: string | null;
  requestedDateFrom?: string | null;
  requestedDateTo?: string | null;
  priority?: 'ROUTINE' | 'URGENT' | 'STAT';
  reason?: string | null;
}

export interface WaitlistEntryResponse {
  id: string;
  hospitalId: string;
  patientId: string;
  patientName: string;
  mrn: string | null;
  departmentId: string;
  departmentName: string;
  preferredProviderId: string | null;
  preferredProviderName: string | null;
  requestedDateFrom: string | null;
  requestedDateTo: string | null;
  priority: string;
  reason: string | null;
  /** WAITING | OFFERED | CLOSED */
  status: string;
  offeredAppointmentId: string | null;
  /** The slot currently offered, while status is OFFERED (P3 #22). */
  offeredSlotId: string | null;
  offeredSlotStartAt: string | null;
  offeredAt: string | null;
  offerExpiresAt: string | null;
  createdAt: string;
  createdBy: string | null;
}

/** A birth here whose babies have no patient record yet. */
export interface PendingNewbornRegistration {
  deliveryRecordId: string;
  motherPatientId: string;
  motherName: string;
  birthDateTime: string;
  babiesToRegister: number;
}

/** The contact the family gives for the babies, typed at the desk. */
export interface NewbornContact {
  contactName: string;
  contactPhone: string;
  contactRelationship: string;
}

export interface RegisteredNewborn {
  patientId: string;
  displayName: string;
  mrn?: string | null;
  birthOrder: number;
}

// ── P3 #22: Patient recall types ────────────────────────────────────────────

export type RecallStatus = 'PENDING' | 'NOTIFIED' | 'SCHEDULED' | 'CLOSED' | 'CANCELLED';
export type RecallType = 'FOLLOW_UP' | 'PREVENTIVE' | 'RESULT_FOLLOW_UP' | 'OTHER';

export interface RecallRequest {
  patientId: string;
  departmentId?: string | null;
  preferredProviderId?: string | null;
  recallType?: RecallType;
  dueDate: string;
  reason: string;
  notes?: string | null;
}

export interface RecallResponse {
  id: string;
  hospitalId: string;
  patientId: string;
  patientName: string;
  mrn: string | null;
  departmentId: string | null;
  departmentName: string | null;
  preferredProviderId: string | null;
  preferredProviderName: string | null;
  encounterId: string | null;
  recallType: RecallType;
  status: RecallStatus;
  source: 'CHECKOUT' | 'MANUAL' | 'PROGRAM_RULE';
  dueDate: string;
  reason: string;
  notes: string | null;
  notifiedAt: string | null;
  linkedAppointmentId: string | null;
  closedAt: string | null;
  createdAt: string;
  createdBy: string | null;
}

// ── MVP 1: Check-In types ───────────────────────────────────────────────────

export interface CheckInRequest {
  appointmentId: string;
  patientId?: string | null;
  chiefComplaint?: string | null;
  copayAmount?: number | null;
  /** QA D975: how the copay was paid (cash when absent) and its reference. */
  copayMethod?: string | null;
  copayReference?: string | null;
  /** Billing plan PR 9: Orange Money, Moov Money or another operator, for a Mobile Money copay. */
  copayMobileMoneyOperator?: MobileMoneyOperator | null;
  /** Billing plan PR 11 (QA D2430): one key per check-in dialog, sent with a copay. */
  copayClientRequestId?: string;
  /** QA D1415: required by the server, so required here: a caller cannot forget the attestation. */
  identityConfirmed: boolean;
  insuranceVerified?: boolean;
  notes?: string | null;
  /* Consent-to-treat capture (P3 #21) — recorded as a queryable row, never
     gating: check-in proceeds either way. */
  consentObtained?: boolean;
  consentMethod?: 'ELECTRONIC' | 'VERBAL' | 'PAPER';
  consentSignedName?: string | null;
}

export interface CheckInResponse {
  appointmentId: string;
  appointmentStatus: string;
  encounterId: string;
  encounterCode: string;
  encounterStatus: string;
  patientId: string;
  patientName: string;
  arrivalTimestamp: string;
  chiefComplaint: string | null;
  message: string;
  /** QA D975: the copay's invoice and payment, for its receipt. */
  copayInvoiceId?: string | null;
  copayPaymentId?: string | null;
}

@Injectable({ providedIn: 'root' })
export class ReceptionService {
  private readonly http = inject(HttpClient);
  private readonly base = '/reception';

  getDashboardSummary(date?: string): Observable<ReceptionDashboardSummary> {
    let params = new HttpParams();
    if (date) params = params.set('date', date);
    return this.http.get<ReceptionDashboardSummary>(`${this.base}/dashboard/summary`, { params });
  }

  getQueue(opts?: {
    date?: string;
    status?: string;
    departmentId?: string;
    providerId?: string;
  }): Observable<ReceptionQueueItem[]> {
    let params = new HttpParams();
    if (opts?.date) params = params.set('date', opts.date);
    if (opts?.status) params = params.set('status', opts.status);
    if (opts?.departmentId) params = params.set('departmentId', opts.departmentId);
    if (opts?.providerId) params = params.set('providerId', opts.providerId);
    return this.http.get<ReceptionQueueItem[]>(`${this.base}/queue`, { params });
  }

  /**
   * QA D4221: with the appointment being checked in, the suggested copay is the share of the consultation tariff
   * that visit will be billed (an emergency at night, a specialty), not the general consultation.
   */
  checkInQuote(
    patientId: string,
    appointmentId: string,
    visitType: CheckInVisitType,
  ): Observable<InsuranceSummary> {
    return this.http.post<InsuranceSummary>(
      this.base + '/patients/' + patientId + '/check-in-quote',
      { appointmentId, visitType },
    );
  }

  getPatientSnapshot(
    patientId: string,
    appointmentId?: string | null,
  ): Observable<FrontDeskPatientSnapshot> {
    const url = `${this.base}/patients/${patientId}/snapshot`;
    if (!appointmentId) return this.http.get<FrontDeskPatientSnapshot>(url);
    return this.http.get<FrontDeskPatientSnapshot>(url, {
      params: new HttpParams().set('appointmentId', appointmentId),
    });
  }

  getInsuranceIssues(date?: string): Observable<InsuranceIssue[]> {
    let params = new HttpParams();
    if (date) params = params.set('date', date);
    return this.http.get<InsuranceIssue[]>(`${this.base}/insurance/issues`, { params });
  }

  getPaymentsPending(date?: string): Observable<ReceptionQueueItem[]> {
    let params = new HttpParams();
    if (date) params = params.set('date', date);
    return this.http.get<ReceptionQueueItem[]>(`${this.base}/payments/pending`, { params });
  }

  getFlowBoard(date?: string, departmentId?: string): Observable<FlowBoard> {
    let params = new HttpParams();
    if (date) params = params.set('date', date);
    if (departmentId) params = params.set('departmentId', departmentId);
    return this.http.get<FlowBoard>(`${this.base}/flow-board`, { params });
  }

  recordPayment(
    invoiceId: string,
    amount: number,
    method = 'CASH',
    reference?: string,
    mobileMoneyOperator?: MobileMoneyOperator,
    clientRequestId?: string,
  ): Observable<unknown> {
    return this.http.post(`/billing-invoices/${invoiceId}/payments`, {
      amount,
      method,
      ...(reference ? { reference } : {}),
      ...(mobileMoneyOperator ? { mobileMoneyOperator } : {}),
      // Billing plan PR 11 (QA D2430): one key per pay dialog; a retry with it records nothing twice.
      ...(clientRequestId ? { clientRequestId } : {}),
    });
  }

  // ── MVP 11: Duplicate candidate detection ──────────────────────────────────

  getDuplicateCandidates(opts: {
    name?: string;
    dob?: string;
    phone?: string;
  }): Observable<DuplicateCandidate[]> {
    // What the desk has typed travels in the body, never in the URL.
    return this.http.post<DuplicateCandidate[]>(
      `${this.base}/patients/duplicate-candidates`,
      compactBody({ name: opts.name, dob: opts.dob, phone: opts.phone }),
    );
  }

  // ── MVP 11: Waitlist ───────────────────────────────────────────────────────

  addToWaitlist(request: WaitlistEntryRequest): Observable<WaitlistEntryResponse> {
    return this.http.post<WaitlistEntryResponse>(`${this.base}/waitlist`, request);
  }

  getWaitlist(opts?: {
    departmentId?: string;
    status?: string;
  }): Observable<WaitlistEntryResponse[]> {
    let params = new HttpParams();
    if (opts?.departmentId) params = params.set('departmentId', opts.departmentId);
    if (opts?.status) params = params.set('status', opts.status);
    return this.http.get<WaitlistEntryResponse[]>(`${this.base}/waitlist`, { params });
  }

  /** Offers a concrete slot: the backend holds it and notifies the patient. */
  offerWaitlistSlot(
    id: string,
    slotId: string,
    expiresInHours?: number,
  ): Observable<WaitlistEntryResponse> {
    let params = new HttpParams().set('slotId', slotId);
    if (expiresInHours) params = params.set('expiresInHours', expiresInHours);
    return this.http.post<WaitlistEntryResponse>(
      `${this.base}/waitlist/${id}/offer`,
      {},
      { params },
    );
  }

  /** Front-desk confirmation: books the offered slot and closes the entry. */
  acceptWaitlistOffer(id: string): Observable<WaitlistEntryResponse> {
    return this.http.post<WaitlistEntryResponse>(`${this.base}/waitlist/${id}/accept-offer`, {});
  }

  /** The patient passed: frees the slot, entry returns to WAITING. */
  declineWaitlistOffer(id: string): Observable<WaitlistEntryResponse> {
    return this.http.post<WaitlistEntryResponse>(`${this.base}/waitlist/${id}/decline-offer`, {});
  }

  /** QA D1157: a waitlist entry is closed with the reason it was closed for. */
  closeWaitlistEntry(id: string, reason: string): Observable<void> {
    // In the body only: free text in a query string lands in proxy and access logs.
    return this.http.post<void>(`${this.base}/waitlist/${id}/close`, { reason });
  }

  /** The births of this hospital whose babies wait to be registered as patients. */
  getPendingNewborns(): Observable<PendingNewbornRegistration[]> {
    return this.http.get<PendingNewbornRegistration[]>(`${this.base}/newborn-registrations`);
  }

  /** Registers the babies of a birth. Sent again, it answers with the babies already registered. */
  registerNewborns(
    deliveryRecordId: string,
    contact: NewbornContact,
  ): Observable<RegisteredNewborn[]> {
    return this.http.post<RegisteredNewborn[]>(
      `${this.base}/newborn-registrations/${deliveryRecordId}`,
      contact,
    );
  }

  // ── P3 #22: Patient recalls ────────────────────────────────────────────────

  createRecall(request: RecallRequest): Observable<RecallResponse> {
    return this.http.post<RecallResponse>('/recalls', request);
  }

  getRecalls(opts?: { status?: RecallStatus; patientId?: string }): Observable<RecallResponse[]> {
    let params = new HttpParams();
    if (opts?.status) params = params.set('status', opts.status);
    if (opts?.patientId) params = params.set('patientId', opts.patientId);
    return this.http.get<RecallResponse[]>('/recalls', { params });
  }

  closeRecall(id: string): Observable<RecallResponse> {
    return this.http.post<RecallResponse>(`/recalls/${id}/close`, {});
  }

  /** QA D1157: a recall is cancelled with the reason it was cancelled for. */
  cancelRecall(id: string, reason: string): Observable<RecallResponse> {
    return this.http.post<RecallResponse>(`/recalls/${id}/cancel`, { reason });
  }

  linkRecallAppointment(id: string, appointmentId: string): Observable<RecallResponse> {
    const params = new HttpParams().set('appointmentId', appointmentId);
    return this.http.post<RecallResponse>(`/recalls/${id}/link-appointment`, {}, { params });
  }

  // ── MVP 11: Eligibility attestation ───────────────────────────────────────

  attestEligibility(insuranceId: string, eligibilityNotes: string): Observable<void> {
    return this.http.post<void>(`${this.base}/insurance/${insuranceId}/attest-eligibility`, {
      eligibilityNotes,
    });
  }

  // ── QA R97-01: self-pay declaration ────────────────────────────────────────

  /** The patient has no insurance and pays for their own care at this hospital. */
  declareSelfPay(patientId: string): Observable<void> {
    return this.http.put<void>(`${this.base}/patients/${patientId}/self-pay`, {});
  }

  withdrawSelfPay(patientId: string): Observable<void> {
    return this.http.delete<void>(`${this.base}/patients/${patientId}/self-pay`);
  }

  // ── MVP 11: Flow board encounter status update ─────────────────────────────

  updateEncounterStatus(encounterId: string, status: string): Observable<void> {
    return this.http.patch<void>(`${this.base}/encounters/${encounterId}/status`, { status });
  }

  // ── MVP 1: Patient Check-In ──────────────────────────────────────────────

  checkInPatient(request: CheckInRequest): Observable<CheckInResponse> {
    return this.http.post<CheckInResponse>(`${this.base}/check-in`, request);
  }
}
