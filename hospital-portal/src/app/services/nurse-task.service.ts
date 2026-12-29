import { OrganDamageSymptom } from '../shared/organ-damage-symptoms';
import { MaternalConcern } from '../shared/maternal-concerns';
import { HttpClient, HttpContext, HttpParams } from '@angular/common/http';
import { API_TIMEOUT_OUTCOME_HANDLED } from '../core/api-request-timeout';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import type { AllergyReviewState } from '../shared/allergy-acknowledgement/allergy-acknowledgement';
import { CdsCard } from '../shared/cds-card/cds-card.model';
import { NewbornVitalAlert } from '../shared/newborn-vital-alerts';
import type { BloodGroupStatus } from '../shared/blood-group-status/blood-group-status';

export interface NurseVitalTask {
  id: string;
  patientId: string;
  patientName: string;
  type: string;
  dueTime: string;
  overdue: boolean;
  /**
   * Policy 2026-11-20 (provisional): for a pregnant or postpartum woman, the maternal early-warning
   * total of her last set and its level; the round's type then reads MEWS_…, never NEWS2_….
   */
  mewsScore?: number | null;
  mewsTier?: 'LOW' | 'LOW_MEDIUM' | 'MEDIUM' | 'HIGH' | null;
}

/** QA D922: a colleague who may witness a controlled dose. */
export interface AdministrationWitnessCandidate {
  userId: string;
  displayName: string;
  /** QA R97-28: what the witness types to confirm; UNAVAILABLE when their account has neither factor. */
  confirmationMethod?: 'TOTP' | 'PASSWORD' | 'UNAVAILABLE';
  fallback?: boolean;
}

/** QA R97-28: the witness's own confirmation at the bedside, good until `expiresAt`. */
export interface AdministrationWitnessConfirmation {
  witnessedBy: string;
  displayName?: string | null;
  method: 'TOTP' | 'PASSWORD';
  confirmedAt: string;
  expiresAt: string;
}

/**
 * QA D1225 (round 24): one closed dose of a MAR row, read back with WHY —
 * the hold or refusal reason, the early-dose reason (QA D1210) and the
 * five-rights override reason the administer call required.
 */
export interface MarDoseHistoryEntry {
  id: string;
  /** GIVEN, HELD, REFUSED or MISSED. */
  status: string;
  scheduledTime?: string | null;
  /** When the outcome was recorded. */
  recordedAt?: string | null;
  reason?: string | null;
  /** A GIVEN dose recorded before the minimum interval, with a reason. */
  givenEarly?: boolean;
  overrideReason?: string | null;
  administeredBy?: string | null;
  witnessName?: string | null;
  /**
   * A dose given although the order's name and catalogue item stated two strengths: the line the
   * nurse's acknowledgement left on it (both strengths, the strength given, the reason).
   */
  strengthConflictNote?: string | null;
  /**
   * What the nurse wrote on a dose given, always shown with it. When `strengthConflictNote` holds
   * the acknowledgement's line, this is the rest of the note.
   */
  note?: string | null;
}

export interface NurseMedicationTask {
  /**
   * The order's name states another strength than its catalogue item (both in `strengthInName` and
   * `strengthOfCatalogItem`). A dose is recorded as given only with the strength actually given and
   * a reason. A controlled or co-signed order also waits for the pharmacist's verification.
   */
  strengthConflict?: boolean;
  strengthInName?: string | null;
  strengthOfCatalogItem?: string | null;
  /**
   * The same two strengths written for no particular reader: sent back with the nurse's answer, so
   * the server knows which pair she was shown.
   */
  strengthInNameToken?: string | null;
  strengthOfCatalogItemToken?: string | null;
  /** Existing when a recorded death was disputed: a prescriber reviews it first. */
  heldForReview?: boolean;
  id: string;
  patientId: string;
  patientName: string;
  medication: string;
  dose: string;
  route: string;
  /** QA D950: the route as a form code (PO, IV…) whatever way it was stored; null when unknown. */
  routeCode?: string | null;
  dueTime: string;
  /** DUE, OVERDUE, UPCOMING (next slot not yet open, QA D949) or COMPLETED (no dose left). */
  status: string;
  /** QA D929: GIVEN, HELD, REFUSED or MISSED for the last closed dose; null when none. */
  lastOutcome?: string | null;
  /** QA D1225: when the last closed dose was recorded. */
  lastOutcomeAt?: string | null;
  /** QA D1225: the reason on the last closed dose (held, refused or given early). */
  lastReason?: string | null;
  /** QA D1225: the last dose was given early, with a reason. */
  lastGivenEarly?: boolean;
  /** QA D1225: the recent closed doses of this row, newest first. */
  doseHistory?: MarDoseHistoryEntry[];
  /** QA D922: a controlled substance (prescriber's tick or the catalogue's flag). */
  controlledSubstance?: boolean;
  /**
   * QA D1237: the order's frequency is written but cannot be read as a
   * schedule. The course stays open (status DUE) and every later dose asks for
   * a reason (the server's `earlyDoseReason` refusal); the prescriber should
   * restate the frequency.
   */
  frequencyUnread?: boolean;
  /** QA D1419: a continuous infusion: `prnLabel` says so; once started it is never late. */
  continuousInfusion?: boolean;
  /**
   * QA round 30 (user decision 2026-11-02): an as-needed (PRN) order, given on
   * demand: always offered (DUE, never OVERDUE); `earlyDose` flags a dose
   * inside the prescriber's minimum interval since the last one given.
   */
  asNeeded?: boolean;
  /** QA round 30: the prescriber's minimum hours between two doses, or null. */
  prnMinIntervalHours?: number | null;
  /** QA round 30: the as-needed rule in the reader's language, composed by the server. */
  prnLabel?: string | null;
  /**
   * QA D1254 (round 26): the dose is offered now (status DUE) but falls inside
   * the minimum interval since the last dose given: Give asks for a reason
   * (the server's `earlyDoseReason` refusal opens the early-dose dialog).
   */
  earlyDose?: boolean;
  /**
   * Pharmacist verification (Tier 2 item 33). Both flags come from the server
   * on the task itself rather than being derived in the UI, so a nurse sees
   * WHY a dose is blocked before pressing the button rather than after.
   *
   * True on `requiresPharmacistVerification` means this medication cannot be
   * given until a pharmacist has verified it; `pharmacistVerified` says
   * whether that has happened for the version of the prescription currently
   * in force. Optional because rows served before V139 carry neither.
   */
  requiresPharmacistVerification?: boolean;
  pharmacistVerified?: boolean;
  /**
   * QA D799: non-blocking advisories for this dose (the beta-lactam
   * cross-reactivity warning the prescriber saw), shown before the dose is
   * given. Empty when there is nothing to say.
   */
  cdsAdvisories?: CdsCard[];
  /** QA D1584: the allergy stop's review state (awaiting, CONTINUE with the plan, STOP). */
  allergyReview?: AllergyReviewState | null;
  /**
   * QA D3941: what the pharmacy has supplied on this order: NOT_SUPPLIED,
   * PARTIALLY_SUPPLIED, SUPPLIED, OUT_OF_STOCK, PHARMACY_QUERY, EXTERNAL_PENDING
   * (sent to a partner or printed, not confirmed supplied) or EXTERNAL_SUPPLIED.
   * Information only: a supplied order stays on the MAR until the prescriber
   * stops it or its course or stay ends.
   */
  supplyStatus?: string | null;
  /** QA D3941: the quantity the hospital's pharmacy handed over (zero when none). */
  quantitySupplied?: number | null;
  /** QA D3941: the quantity the order asks for, or null when it states none. */
  quantityOrdered?: number | null;
  /** QA D3941: the supply in the reader's language, composed by the server (« Pharmacie : fourni 3/9 »). */
  supplyLabel?: string | null;
}

/** Bedside five-rights barcode-scan check (P1 #8). */
export type FiveRightsCheck = 'PATIENT' | 'DRUG' | 'DOSE' | 'ROUTE' | 'TIME';

export interface MarVerificationRequest {
  patientScanValue: string;
  medicationScanValue: string;
  doseScanValue: string;
  routeScanValue: string;
  administeredAt?: string;
}

export interface MarVerificationResponse {
  marId: string;
  outcomes: Record<FiveRightsCheck, boolean>;
  failedChecks: FiveRightsCheck[];
  failureReasons: Partial<Record<FiveRightsCheck, string>>;
  allPassed: boolean;
  verifiedAt: string;
  /** QA D799: advisories that never fail a right (allPassed stays true). */
  cdsAdvisories?: CdsCard[];
  /** QA D1584: the allergy stop's review state, read with the cards. */
  allergyReview?: AllergyReviewState | null;
  /** The order's name and its catalogue item state two strengths; part of what the check answers. */
  strengthConflict?: boolean;
  strengthInName?: string | null;
  strengthOfCatalogItem?: string | null;
  /**
   * The same two strengths written for no particular reader: sent back with the nurse's answer, so
   * the server knows which pair she was shown.
   */
  strengthInNameToken?: string | null;
  strengthOfCatalogItemToken?: string | null;
}

export interface NurseOrderTask {
  id: string;
  patientId: string;
  patientName: string;
  orderType: string;
  priority: string;
  dueTime: string;
}

export interface NurseHandoff {
  id: string;
  patientId: string;
  patientName: string;
  direction: string;
  updatedAt: string;
  /**
   * QA D1075: when the handoff was reported. `updatedAt` moves on completion,
   * so it is never the report time (absent only on a server that predates it).
   */
  createdAt?: string | null;
  /** SBAR situation line. */
  note: string | null;
  background: string | null;
  assessment: string | null;
  recommendation: string | null;
  status: string;
  createdByName: string | null;
  /** Set once the handoff is completed — absent on PENDING rows. */
  completedAt?: string | null;
  completedByName?: string | null;
  /** QA D776: who the handoff is addressed to (absent on legacy rows). */
  recipientUserId?: string | null;
  recipientName?: string | null;
  /** QA D776: the server's word on whether the caller may complete it. */
  completableByMe?: boolean | null;
}

/** QA D776: a colleague a handoff can be addressed to. */
export interface NurseHandoffRecipient {
  userId: string;
  displayName: string;
}

export interface NurseHandoffCreateRequest {
  patientId: string;
  direction: string;
  situation?: string;
  background?: string;
  assessment?: string;
  recommendation?: string;
  /** QA D776: required — the colleague the patient is handed over to. */
  recipientUserId: string;
}

export interface NurseAnnouncement {
  id: string;
  text: string;
  createdAt: string;
  startsAt: string;
  expiresAt: string;
  category: string;
}

export interface NurseDashboardSummary {
  assignedPatients: number;
  vitalsDue: number;
  medicationsDue: number;
  medicationsOverdue: number;
  /** QA D1402: the as-needed orders on the eMAR, which the two counts above leave out. */
  medicationsAsNeeded?: number;
  ordersPending: number;
  handoffsPending: number;
  announcements: number;
}

// ── MVP 12 interfaces ──────────────────────────────────────────────

export interface NurseWorkboardPatient {
  patientId: string;
  patientName: string;
  mrn: string;
  /** QA r70 D3220: the blood group recorded on the chart. */
  bloodType?: string | null;
  /** QA D3901: the declared group beside the laboratory's confirmed one. */
  bloodGroup?: BloodGroupStatus | null;
  roomBed: string;
  acuityLevel: string;
  admissionId: string;
  departmentName: string;
  attendingDoctor: string;
  admittedAt: string;
  lastVitalsTime: string | null;
  vitalsDue: boolean;
  medsDue: number;
}

export interface NurseFlowPatientCard {
  patientId: string;
  patientName: string;
  mrn: string;
  admissionId: string;
  acuityLevel: string;
  waitMinutes: number;
  roomBed: string;
  departmentName: string;
  admittedAt: string;
}

export interface NurseFlowBoard {
  pending: NurseFlowPatientCard[];
  active: NurseFlowPatientCard[];
  critical: NurseFlowPatientCard[];
  awaitingDischarge: NurseFlowPatientCard[];
}

export interface NurseAdmissionSummary {
  admissionId: string;
  patientId: string;
  patientName: string;
  mrn: string;
  status: string;
  acuityLevel: string;
  roomBed: string;
  departmentName: string;
  admittingDoctor: string;
  admissionDateTime: string;
  admissionType: string;
}

/** QA D1564: what a nurse-station vitals save reports back. */
export interface NurseVitalCaptureResponse {
  vitalSignId?: string;
  clinicallySignificant?: boolean;
  /** The newborn warnings on the set; empty for anyone 28 days old or more. */
  newbornAlerts?: NewbornVitalAlert[];
  /** QA D1890, r54: the obstetric severe-blood-pressure warning (pregnancy, or 42 days after a birth); empty when none. */
  postpartumAlerts?: NewbornVitalAlert[];
  /** r54: the adult severe-blood-pressure warning; empty when none. */
  hypertensionAlerts?: NewbornVitalAlert[];
  /** Policy 2026-11-20 (provisional): the maternal early warning of a pregnant or postpartum woman's set; empty when none. */
  maternalAlerts?: NewbornVitalAlert[];
  /** Offline capture: the server had already stored this set under the same identifier. */
  alreadyRecorded?: boolean;
  /** Offline capture: stored with an uncertain time of measure (the device's clock changed). */
  timeUncertain?: boolean;
}

export interface NurseVitalCaptureRequest {
  temperatureCelsius?: number;
  heartRateBpm?: number;
  respiratoryRateBpm?: number;
  systolicBpMmHg?: number;
  diastolicBpMmHg?: number;
  spo2Percent?: number;
  bloodGlucoseMgDl?: number;
  weightKg?: number;
  heightCm?: number;
  headCircumferenceCm?: number;
  /** NEWS2 (P3 #25b): supplemental oxygen at measurement time. */
  onOxygen?: boolean;
  /** NEWS2 (P3 #25b): ACVPU consciousness assessment. */
  consciousnessLevel?: 'ALERT' | 'NEW_CONFUSION' | 'VOICE' | 'PAIN' | 'UNRESPONSIVE';
  /** QA D1045: the 0-10 pain score of a ward reassessment. */
  painScale?: number;
  notes?: string;
  /** r54: the organ-damage signs ticked with the blood pressure (optional). */
  organDamageSymptoms?: OrganDamageSymptom[];
  /** Policy 2026-11-20 (provisional): the maternal score's additional concerns ticked with the set (optional). */
  maternalConcerns?: MaternalConcern[];
  /**
   * Offline capture: the identifier this browser gave the set. The server stores a set once per
   * identifier, so a request whose answer was lost can be sent again.
   */
  clientRequestId?: string;
}

// ── MVP 13 interfaces ─────────────────────────────────────────────

export interface NurseTaskItem {
  id: string;
  patientId: string;
  patientName: string;
  mrn: string;
  category: string;
  description: string;
  priority: string;
  status: string;
  dueAt: string | null;
  overdue: boolean;
  completedAt: string | null;
  completedByName: string | null;
  completionNote: string | null;
  createdByName: string | null;
}

export interface NurseTaskCreateRequest {
  patientId: string;
  category: string;
  description?: string;
  priority?: string;
  dueAt?: string;
}

export interface NurseInboxItem {
  id: string;
  message: string;
  read: boolean;
  createdAt: string;
}

export interface NurseCareNoteRequest {
  template: 'DAR' | 'SOAPIE';
  // DAR fields
  dataPart?: string;
  actionPart?: string;
  responsePart?: string;
  // SOAPIE fields
  subjective?: string;
  objective?: string;
  assessment?: string;
  plan?: string;
  implementation?: string;
  evaluation?: string;
  // shared
  narrative?: string;
  title?: string;
}

export interface NurseCareNoteResponse {
  noteId: string;
  patientId: string;
  patientName: string;
  template: string;
  title: string;
  summary: string;
  authorName: string;
  documentedAt: string;
}

/** PUT /nurse/medications/mar/{id}/administer (NurseMedicationAdministrationRequestDTO). */
export interface MedicationAdministrationRequest {
  status: string;
  note?: string;
  overrideReason?: string;
  witnessUserId?: string;
  /** QA R97-28: for a controlled dose, the quantity drawn, in the unit the pharmacy handed over. */
  quantityDrawn?: number;
  /** QA R97-28: the part of the quantity drawn that was discarded; less than the quantity drawn. */
  wasteQuantity?: number;
  /** QA D1210: why a dose is given before the minimum interval since the last one. */
  earlyDoseReason?: string;
  /** A dose given before an order was held for review: when, and why it is charted now. */
  givenBeforeHoldAt?: string;
  givenBeforeHoldReason?: string;
  /** For an order whose name and item state two strengths: why the dose is given all the same. */
  strengthConflictReason?: string;
  /** With `strengthConflictReason`: the strength actually given, as the label reads. */
  strengthGiven?: string;
  /** With the answer: the two strengths the nurse was shown (`strengthInNameToken`, `strengthOfCatalogItemToken`). */
  strengthSeenInName?: string;
  strengthSeenOfCatalogItem?: string;
}

@Injectable({ providedIn: 'root' })
export class NurseTaskService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = '/nurse';

  getVitalsDue(params?: {
    hospitalId?: string;
    window?: string;
    assignee?: string;
  }): Observable<NurseVitalTask[]> {
    let httpParams = new HttpParams();
    if (params?.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    if (params?.window) httpParams = httpParams.set('window', params.window);
    if (params?.assignee) httpParams = httpParams.set('assignee', params.assignee);
    return this.http.get<NurseVitalTask[]>(`${this.baseUrl}/vitals/due`, { params: httpParams });
  }

  getMedicationMAR(params?: {
    hospitalId?: string;
    assignee?: string;
    status?: string;
  }): Observable<NurseMedicationTask[]> {
    let httpParams = new HttpParams();
    if (params?.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    if (params?.assignee) httpParams = httpParams.set('assignee', params.assignee);
    if (params?.status) httpParams = httpParams.set('status', params.status);
    return this.http.get<NurseMedicationTask[]>(`${this.baseUrl}/medications/mar`, {
      params: httpParams,
    });
  }

  /**
   * QA D922: the clinicians of the active hospital, the caller excluded, who
   * may witness a controlled dose (NurseTaskController).
   */
  getAdministrationWitnessCandidates(): Observable<AdministrationWitnessCandidate[]> {
    return this.http.get<AdministrationWitnessCandidate[]>(
      `${this.baseUrl}/medications/mar/witness-candidates`,
    );
  }

  /**
   * QA R97-28: the witness of a controlled dose confirms with their own password, or the code of their
   * authenticator. The secret travels in the body of this one call and is kept nowhere.
   */
  confirmAdministrationWitness(
    witnessUserId: string,
    secret: string,
  ): Observable<AdministrationWitnessConfirmation> {
    return this.http.post<AdministrationWitnessConfirmation>(
      `${this.baseUrl}/medications/mar/witness-confirmations`,
      { witnessUserId, secret },
    );
  }

  /**
   * QA D1210 (round 23): `earlyDoseReason` answers the server's "dose too soon"
   * refusal (nurse-station/early-dose.ts); it is sent only when the nurse gave one.
   */
  administerMedication(
    taskId: string,
    data: MedicationAdministrationRequest,
  ): Observable<NurseMedicationTask> {
    return this.http.put<NurseMedicationTask>(
      `${this.baseUrl}/medications/mar/${taskId}/administer`,
      data,
    );
  }

  verifyMedication(
    taskId: string,
    data: MarVerificationRequest,
  ): Observable<MarVerificationResponse> {
    return this.http.post<MarVerificationResponse>(
      `${this.baseUrl}/medications/mar/${taskId}/verify`,
      data,
    );
  }

  getOrders(params?: {
    hospitalId?: string;
    assignee?: string;
    status?: string;
    limit?: number;
  }): Observable<NurseOrderTask[]> {
    let httpParams = new HttpParams();
    if (params?.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    if (params?.assignee) httpParams = httpParams.set('assignee', params.assignee);
    if (params?.status) httpParams = httpParams.set('status', params.status);
    if (params?.limit != null) httpParams = httpParams.set('limit', params.limit);
    return this.http.get<NurseOrderTask[]>(`${this.baseUrl}/orders`, { params: httpParams });
  }

  getHandoffs(params?: {
    hospitalId?: string;
    assignee?: string;
    /** PENDING (server default) or COMPLETED. */
    status?: 'PENDING' | 'COMPLETED';
    limit?: number;
  }): Observable<NurseHandoff[]> {
    let httpParams = new HttpParams();
    if (params?.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    if (params?.assignee) httpParams = httpParams.set('assignee', params.assignee);
    if (params?.status) httpParams = httpParams.set('status', params.status);
    if (params?.limit != null) httpParams = httpParams.set('limit', params.limit);
    return this.http.get<NurseHandoff[]>(`${this.baseUrl}/handoffs`, { params: httpParams });
  }

  createHandoff(data: NurseHandoffCreateRequest, hospitalId?: string): Observable<NurseHandoff> {
    let httpParams = new HttpParams();
    if (hospitalId) httpParams = httpParams.set('hospitalId', hospitalId);
    return this.http.post<NurseHandoff>(`${this.baseUrl}/handoffs`, data, { params: httpParams });
  }

  getHandoffRecipients(): Observable<NurseHandoffRecipient[]> {
    return this.http.get<NurseHandoffRecipient[]>(`${this.baseUrl}/handoffs/recipients`);
  }

  completeHandoff(handoffId: string): Observable<void> {
    return this.http.put<void>(`${this.baseUrl}/handoffs/${handoffId}/complete`, {});
  }

  getAnnouncements(params?: { hospitalId?: string }): Observable<NurseAnnouncement[]> {
    let httpParams = new HttpParams();
    if (params?.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    return this.http.get<NurseAnnouncement[]>(`${this.baseUrl}/announcements`, {
      params: httpParams,
    });
  }

  getDashboardSummary(params?: {
    hospitalId?: string;
    assignee?: string;
  }): Observable<NurseDashboardSummary> {
    let httpParams = new HttpParams();
    if (params?.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    if (params?.assignee) httpParams = httpParams.set('assignee', params.assignee);
    return this.http.get<NurseDashboardSummary>(`${this.baseUrl}/dashboard/summary`, {
      params: httpParams,
    });
  }

  // ── MVP 12 methods ────────────────────────────────────────────────

  getWorkboard(params?: {
    hospitalId?: string;
    assignee?: string;
  }): Observable<NurseWorkboardPatient[]> {
    let httpParams = new HttpParams();
    if (params?.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    if (params?.assignee) httpParams = httpParams.set('assignee', params.assignee);
    return this.http.get<NurseWorkboardPatient[]>(`${this.baseUrl}/workboard`, {
      params: httpParams,
    });
  }

  getPatientFlow(params?: {
    hospitalId?: string;
    departmentId?: string;
  }): Observable<NurseFlowBoard> {
    let httpParams = new HttpParams();
    if (params?.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    if (params?.departmentId) httpParams = httpParams.set('departmentId', params.departmentId);
    return this.http.get<NurseFlowBoard>(`${this.baseUrl}/patient-flow`, { params: httpParams });
  }

  captureVitals(
    patientId: string,
    data: NurseVitalCaptureRequest,
  ): Observable<NurseVitalCaptureResponse> {
    return this.http.post<NurseVitalCaptureResponse>(
      `${this.baseUrl}/patients/${patientId}/vitals`,
      data,
      // A set sent under its own identifier is kept on the device when no answer comes, and stored
      // once by the server: its timeout is not an action that « may have been saved ».
      data.clientRequestId
        ? { context: new HttpContext().set(API_TIMEOUT_OUTCOME_HANDLED, true) }
        : {},
    );
  }

  getPendingAdmissions(params?: {
    hospitalId?: string;
    departmentId?: string;
  }): Observable<NurseAdmissionSummary[]> {
    let httpParams = new HttpParams();
    if (params?.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    if (params?.departmentId) httpParams = httpParams.set('departmentId', params.departmentId);
    return this.http.get<NurseAdmissionSummary[]>(`${this.baseUrl}/admissions/pending`, {
      params: httpParams,
    });
  }

  // ── MVP 13 methods ────────────────────────────────────────────────

  getNursingTasks(params?: { hospitalId?: string; status?: string }): Observable<NurseTaskItem[]> {
    let httpParams = new HttpParams();
    if (params?.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    if (params?.status) httpParams = httpParams.set('status', params.status);
    return this.http.get<NurseTaskItem[]>(`${this.baseUrl}/tasks`, { params: httpParams });
  }

  createNursingTask(data: NurseTaskCreateRequest, hospitalId?: string): Observable<NurseTaskItem> {
    let httpParams = new HttpParams();
    if (hospitalId) httpParams = httpParams.set('hospitalId', hospitalId);
    return this.http.post<NurseTaskItem>(`${this.baseUrl}/tasks`, data, { params: httpParams });
  }

  completeNursingTask(
    taskId: string,
    data?: { completionNote?: string },
    hospitalId?: string,
  ): Observable<NurseTaskItem> {
    let httpParams = new HttpParams();
    if (hospitalId) httpParams = httpParams.set('hospitalId', hospitalId);
    return this.http.put<NurseTaskItem>(`${this.baseUrl}/tasks/${taskId}/complete`, data ?? {}, {
      params: httpParams,
    });
  }

  getNurseInbox(params?: { limit?: number }): Observable<NurseInboxItem[]> {
    let httpParams = new HttpParams();
    if (params?.limit != null) httpParams = httpParams.set('limit', params.limit);
    return this.http.get<NurseInboxItem[]>(`${this.baseUrl}/inbox`, { params: httpParams });
  }

  markInboxRead(itemId: string): Observable<void> {
    return this.http.patch<void>(`${this.baseUrl}/inbox/${itemId}/read`, {});
  }

  createCareNote(
    patientId: string,
    data: NurseCareNoteRequest,
    hospitalId?: string,
  ): Observable<NurseCareNoteResponse> {
    let httpParams = new HttpParams();
    if (hospitalId) httpParams = httpParams.set('hospitalId', hospitalId);
    return this.http.post<NurseCareNoteResponse>(
      `${this.baseUrl}/patients/${patientId}/care-note`,
      data,
      { params: httpParams },
    );
  }
}
