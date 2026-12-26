import { allHospitalsRequestOptions } from '../core/request-scope';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export type ImagingModality =
  | 'XRAY'
  | 'CT'
  | 'MRI'
  | 'ULTRASOUND'
  | 'MAMMOGRAPHY'
  | 'FLUOROSCOPY'
  | 'PET'
  | 'NUCLEAR_MEDICINE'
  | 'INTERVENTIONAL_RADIOLOGY'
  | 'DEXA'
  | 'OTHER';
export type ImagingOrderStatus =
  | 'DRAFT'
  | 'ORDERED'
  | 'PENDING_AUTHORIZATION'
  | 'SCHEDULED'
  | 'IN_PROGRESS'
  | 'COMPLETED'
  | 'RESULTS_AVAILABLE'
  | 'CANCELLED';
export type ImagingPriority = 'ROUTINE' | 'URGENT' | 'STAT';
export type ImagingLaterality = 'LEFT' | 'RIGHT' | 'BILATERAL' | 'MIDLINE' | 'NOT_APPLICABLE';

/** Policy rule 3 (V346): how the exam went. Replaces the record: a field left out is cleared. */
export interface ImagingExamRecordRequest {
  technicalNote: string | null;
  contrastAdministered: boolean | null;
  contrastDetails: string | null;
  radiationDoseMgy: number | null;
}

export interface ImagingOrderResponse {
  /** Images this caller can open, not hidden attachment totals. */
  visibleImageCount?: number | null;
  /** QA R117-D-03: a report of this order carries a critical finding the reader may know of. */
  criticalFinding?: boolean | null;
  /** Every critical finding of this order was acknowledged. */
  criticalAcknowledged?: boolean | null;
  /** QA D1081: the user the server's author check compares with (shared/authorship.service). */
  authorUserId?: string | null;

  id: string;
  patientId: string;
  patientDisplayName: string;
  patientMrn: string;
  hospitalId: string;
  hospitalName: string;
  modality: ImagingModality;
  studyType: string;
  /** QA D3450 / D3254 (r70): the catalogue exam the order was picked from; null for free text. */
  catalogueItemId?: string | null;
  catalogueCode?: string | null;
  bodyRegion: string;
  laterality: ImagingLaterality | '';
  priority: ImagingPriority;
  status: ImagingOrderStatus;
  clinicalQuestion: string;
  orderingProviderId: string;
  orderingProviderName: string;
  /** QA D611: the ordering clinician's user id; only they may edit an unsigned order. */
  orderingProviderUserId?: string | null;
  /** QA D611: set once the order is signed; a signed order is immutable. */
  providerSignedAt?: string | null;
  /** QA D4140: who placed the request (a nurse or a midwife asks, a physician authorises). */
  requestedByUserId?: string | null;
  requestedByName?: string | null;
  /** QA D4140: the request was placed by somebody who is not a physician of the hospital. */
  physicianAuthorisationRequired?: boolean | null;
  /** QA D4140: no physician has authorised the request yet; nothing of the exam can be done. */
  awaitingPhysicianAuthorisation?: boolean;
  orderedAt: string;
  scheduledDate: string;
  scheduledTime: string;
  /** When the study was completed (r44, V294); null while it is not. */
  completedAt: string | null;
  /** Policy rule 3 (V346): the exam record, written by whoever ran the exam. */
  checkedInAt?: string | null;
  checkedInByName?: string | null;
  examStartedAt?: string | null;
  performedByUserId?: string | null;
  performedByName?: string | null;
  examTechnicalNote?: string | null;
  examContrastAdministered?: boolean | null;
  examContrastDetails?: string | null;
  examRadiationDoseMgy?: number | null;
  examRecordedAt?: string | null;
  /** False for an ultrasound where the hospital keeps ultrasound with physicians (the default). */
  technicianMayPerform?: boolean | null;
  /** QA D1922 (r53): contrast, the patient's contrast allergy, where, and the pre-authorisation. */
  contrastRequired?: boolean | null;
  contrastType?: string | null;
  hasContrastAllergy?: boolean | null;
  contrastAllergyDetails?: string | null;
  appointmentLocation?: string | null;
  workflowNotes?: string | null;
  requiresAuthorization?: boolean | null;
  authorizationNumber?: string | null;
  /** QA D1921 (r53): the server found a recent order of the same study when this one was placed. */
  duplicateOfRecentOrder?: boolean | null;
  duplicateReferenceOrderId?: string | null;
  duplicateMatches?: ImagingDuplicateMatch[] | null;
  /** Provisional rule 2 (2026-11-15): placed with « Commander quand même », and why. */
  duplicateOverride?: boolean | null;
  duplicateOverrideReason?: ImagingDuplicateOverrideReason | null;
  duplicateOverrideNote?: string | null;
  duplicateOverrideByName?: string | null;
  duplicateOverrideAt?: string | null;
  /** Provisional rule 1 (2026-11-15): the study was done without its pre-authorisation number. */
  authorizationPending?: boolean | null;
  authorizationPendingSince?: string | null;
  createdAt: string;
  updatedAt: string;
}

/** Provisional rule 2 (2026-11-15): why an order was placed despite the duplicate warning. */
export type ImagingDuplicateOverrideReason =
  'CLINICAL_CHANGE' | 'PRIOR_INADEQUATE_OR_UNAVAILABLE' | 'DIFFERENT_REGION_OR_QUESTION' | 'OTHER';

export const IMAGING_DUPLICATE_OVERRIDE_REASONS: readonly ImagingDuplicateOverrideReason[] = [
  'CLINICAL_CHANGE',
  'PRIOR_INADEQUATE_OR_UNAVAILABLE',
  'DIFFERENT_REGION_OR_QUESTION',
  'OTHER',
];

/** A recent order of the same study for the patient here (GET …/duplicates, QA D1920 scope). */
export interface ImagingDuplicateMatch {
  orderId: string;
  modality: ImagingModality;
  bodyRegion?: string | null;
  studyType?: string | null;
  priority?: ImagingPriority | null;
  status: ImagingOrderStatus;
  orderedAt?: string | null;
  scheduledAt?: string | null;
}

export interface ImagingOrderRequest {
  patientId: string;
  hospitalId: string;
  encounterId?: string;
  modality: ImagingModality;
  studyType: string;
  /**
   * QA D3450 / D3254 (r70): the exam picked from the hospital's imaging catalogue. The server then
   * writes the exam's own name and modality, prices the order by it and decides a family reader's
   * access by its flag. Absent: a free-text order.
   */
  catalogueItemId?: string;
  bodyRegion?: string;
  priority: ImagingPriority;
  laterality?: ImagingLaterality;
  clinicalQuestion?: string;
  /** QA D1922 (r53): the fields the API has always stored and the form never sent. */
  contrastRequired?: boolean;
  contrastType?: string;
  hasContrastAllergy?: boolean;
  contrastAllergyDetails?: string;
  /** yyyy-MM-dd, the clinic's calendar day. */
  scheduledDate?: string;
  /** HH:mm, the clinic's wall time. */
  scheduledTime?: string;
  appointmentLocation?: string;
  requiresAuthorization?: boolean;
  authorizationNumber?: string;
  /** Provisional rule 2: « Commander quand même » carries its reason (and a note with OTHER). */
  duplicateOverride?: boolean;
  duplicateOverrideReason?: ImagingDuplicateOverrideReason;
  duplicateOverrideNote?: string;
}

export type ImagingReportStatus =
  'DRAFT' | 'PRELIMINARY' | 'FINAL' | 'ADDENDUM' | 'CORRECTED' | 'AMENDED' | 'CANCELLED' | 'ERROR';

export interface ImagingReportMeasurement {
  id: string;
  sequenceNumber: number;
  label: string;
  region: string;
  numericValue: number | null;
  textValue: string | null;
  unit: string;
  referenceMin: number | null;
  referenceMax: number | null;
  abnormal: boolean | null;
  notes: string;
}

/** r44: the history rows the server writes itself (ImagingReportHistoryEvent). */
export type ImagingReportHistoryEvent = 'AUTHORED' | 'SIGNED' | 'CRITICAL_ACKNOWLEDGED';

export interface ImagingReportStatusEntry {
  id: string;
  status: ImagingReportStatus;
  /** Set when the server wrote the row: shown translated, never as `statusReason`. */
  eventCode?: ImagingReportHistoryEvent | null;
  /** A reason a person typed (a void), or the server's English for an event. */
  statusReason: string;
  changedAt: string;
  changedByName: string;
  notes: string;
}

export interface ImagingReportResponse {
  id: string;
  imagingOrderId: string;
  /** QA D1923 (r53): whose report it is, with the MRN of the report's hospital. */
  patientId?: string | null;
  patientDisplayName?: string | null;
  patientMrn?: string | null;
  hospitalId: string;
  reportNumber: string;
  reportStatus: ImagingReportStatus;
  reportVersion: number;
  latestVersion: boolean;
  reportTitle: string;
  modality: ImagingModality;
  bodyRegion: string;
  technique: string;
  findings: string;
  impression: string;
  recommendations: string;
  comparisonStudies: string;
  contrastAdministered: boolean | null;
  contrastDetails?: string | null;
  performedByName: string;
  /**
   * QA D2912 (r66): the exam record of the report's study, as recorded on the order by whoever ran
   * the exam. Shown beside the report (screen and print); never part of the read.
   */
  examPerformedByName?: string | null;
  examStartedAt?: string | null;
  examContrastAdministered?: boolean | null;
  examContrastDetails?: string | null;
  examRadiationDoseMgy?: number | null;
  /** QA D2642 (r65): what the printed report says to identify the patient and the request. */
  hospitalName?: string | null;
  hospitalAddress?: string | null;
  patientDateOfBirth?: string | null;
  patientGender?: string | null;
  orderingProviderName?: string | null;
  clinicalQuestion?: string | null;
  orderedAt?: string | null;
  /** When the study was acquired (the report's own, else the exam record's start). */
  performedAt?: string | null;
  interpretingProviderName: string;
  signedByName: string;
  signedAt: string | null;
  criticalResultFlaggedAt: string | null;
  criticalResultAcknowledgedAt: string | null;
  criticalResultAckByName: string | null;
  /** True once signed. Drives the read-only lock on the authoring form. */
  signed: boolean;
  /**
   * Null on a signed row means "signed outside this ceremony" — an externally
   * ingested report, or one written before V132 — not a tampered one.
   */
  signatureAlgorithm: string | null;
  signatureValue: string | null;
  criticalFinding: boolean;
  criticalAcknowledged: boolean;
  lockedForEditing?: boolean | null;
  /** When the ordering provider was first told (item 27). Null = nobody called yet. */
  criticalNotifiedAt: string | null;
  criticalEscalatedAt: string | null;
  /** Escalation rounds fired. Non-zero means the chain has widened past the provider. */
  criticalEscalationLevel: number | null;
  measurements?: ImagingReportMeasurement[] | null;
  statusHistory?: ImagingReportStatusEntry[] | null;
  studyInstanceUid?: string | null;
  seriesInstanceUid?: string | null;
  accessionNumber?: string | null;
  pacsViewerUrl?: string | null;
  createdAt: string;
  updatedAt: string;
}

/**
 * Administrative void only. The backend restricts `status` to CANCELLED or
 * ERROR and requires a reason — content states come from authoring the report
 * and FINAL only from signing it. `changedByStaffId` is gone: the server
 * resolves the actor from the authenticated caller.
 */
/** r63: one prior imaging study of the same patient, at the order's hospital. */
export interface ImagingPriorStudy {
  imagingOrderId: string;
  modality?: ImagingModality | null;
  studyType?: string | null;
  bodyRegion?: string | null;
  orderedAt?: string | null;
  status?: ImagingOrderStatus | null;
  /** Its signed conclusion, when it has one. */
  reportId?: string | null;
  reportStatus?: ImagingReportStatus | null;
  signedAt?: string | null;
  impression?: string | null;
}

/**
 * r63 (imaging completion): what the record holds about the order's patient,
 * read-only and ungraded (ImagingReadingContextController).
 */
export interface ImagingReadingContext {
  imagingOrderId: string;
  patientId?: string | null;
  dateOfBirth?: string | null;
  ageYears?: number | null;
  sex?: string | null;
  pregnancy?: {
    estimatedDueDate?: string | null;
    lastMenstrualPeriod?: string | null;
    recordedAt?: string | null;
    ongoing: boolean;
  } | null;
  requiresPregnancyTest?: boolean | null;
  creatinine?: {
    testName?: string | null;
    value?: string | null;
    unit?: string | null;
    resultDate?: string | null;
    /** QA D2640: the laboratory's grade, as the lab results screen shows it (HIGH, LOW, CRITICAL…). */
    severityFlag?: string | null;
    /** QA D2640: the range it was graded against, e.g. "62 - 106 µmol/L". */
    referenceRange?: string | null;
    /** It corrects an earlier released value (QA D1016). */
    corrected?: boolean;
  } | null;
  priorStudies: ImagingPriorStudy[];
}

export interface ImagingReportStatusUpdateRequest {
  status: Extract<ImagingReportStatus, 'CANCELLED' | 'ERROR'>;
  statusReason: string;
  clientSource?: string;
  notes?: string;
}

/**
 * What a radiologist may assert when authoring. Provenance is deliberately
 * absent — signer, sign time, acknowledger, version and latest-flag are all
 * server-owned. See ImagingReportUpsertRequestDTO on the backend.
 */
export interface ImagingReportAuthorRequest {
  imagingOrderId?: string;
  departmentId?: string;
  performedByStaffId?: string;
  interpretingProviderId?: string;
  reportNumber?: string;
  reportStatus?: Extract<
    ImagingReportStatus,
    'DRAFT' | 'PRELIMINARY' | 'ADDENDUM' | 'CORRECTED' | 'AMENDED'
  >;
  studyInstanceUid?: string;
  seriesInstanceUid?: string;
  accessionNumber?: string;
  pacsViewerUrl?: string;
  modality?: ImagingModality;
  bodyRegion?: string;
  reportTitle?: string;
  performedAt?: string;
  completedAt?: string;
  technique?: string;
  findings?: string;
  impression?: string;
  recommendations?: string;
  comparisonStudies?: string;
  contrastAdministered?: boolean;
  contrastDetails?: string;
  radiationDoseMgy?: number;
  /** Set-only: the backend never lowers a raised critical flag. */
  criticalFinding?: boolean;
}

@Injectable({ providedIn: 'root' })
export class ImagingService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = '/imaging';

  createOrder(req: ImagingOrderRequest): Observable<ImagingOrderResponse> {
    return this.http.post<ImagingOrderResponse>(`${this.baseUrl}/orders`, req);
  }

  updateOrder(
    orderId: string,
    req: Partial<ImagingOrderRequest>,
  ): Observable<ImagingOrderResponse> {
    return this.http.put<ImagingOrderResponse>(`${this.baseUrl}/orders/${orderId}`, req);
  }

  updateOrderStatus(
    orderId: string,
    statusUpdate: Record<string, unknown>,
  ): Observable<ImagingOrderResponse> {
    return this.http.put<ImagingOrderResponse>(
      `${this.baseUrl}/orders/${orderId}/status`,
      statusUpdate,
    );
  }

  /** Provisional rule 1: the pre-authorisation number obtained after an urgent study. */
  /** Policy rule 3: the patient's arrival at the imaging desk; recorded once, from the session. */
  checkInPatient(orderId: string): Observable<ImagingOrderResponse> {
    return this.http.post<ImagingOrderResponse>(`${this.baseUrl}/orders/${orderId}/check-in`, {});
  }

  /** Policy rule 3: the exam record (technical note, contrast given, radiation dose). */
  recordExam(orderId: string, record: ImagingExamRecordRequest): Observable<ImagingOrderResponse> {
    return this.http.put<ImagingOrderResponse>(
      `${this.baseUrl}/orders/${orderId}/exam-record`,
      record,
    );
  }

  recordAuthorization(
    orderId: string,
    authorizationNumber: string,
  ): Observable<ImagingOrderResponse> {
    return this.http.put<ImagingOrderResponse>(`${this.baseUrl}/orders/${orderId}/authorization`, {
      authorizationNumber,
    });
  }

  getOrder(orderId: string): Observable<ImagingOrderResponse> {
    return this.http.get<ImagingOrderResponse>(`${this.baseUrl}/orders/${orderId}`);
  }

  getOrdersByPatient(patientId: string): Observable<ImagingOrderResponse[]> {
    return this.http.get<ImagingOrderResponse[]>(`${this.baseUrl}/orders/patient/${patientId}`);
  }

  getOrdersByHospital(
    hospitalId: string,
    params?: { status?: string },
  ): Observable<ImagingOrderResponse[]> {
    let httpParams = new HttpParams();
    if (params?.status) httpParams = httpParams.set('status', params.status);
    return this.http.get<ImagingOrderResponse[]>(`${this.baseUrl}/orders/hospital/${hospitalId}`, {
      params: httpParams,
    });
  }

  /** `allHospitals`: a super-admin's « Tous les hôpitaux » read, sent without the chip's hospital. */
  getAllOrders(
    params?: { status?: string },
    opts?: { allHospitals?: boolean },
  ): Observable<ImagingOrderResponse[]> {
    let httpParams = new HttpParams();
    if (params?.status) httpParams = httpParams.set('status', params.status);
    return this.http.get<ImagingOrderResponse[]>(`${this.baseUrl}/orders`, {
      params: httpParams,
      ...(opts?.allHospitals ? allHospitalsRequestOptions() : {}),
    });
  }

  /** QA D4140: whoever placed a request that still waits for a physician withdraws it, with a reason. */
  withdrawPendingRequest(
    orderId: string,
    cancellationReason: string,
  ): Observable<ImagingOrderResponse> {
    return this.http.post<ImagingOrderResponse>(`${this.baseUrl}/orders/${orderId}/withdrawal`, {
      cancellationReason,
    });
  }

  signOrder(orderId: string, signature: Record<string, unknown>): Observable<ImagingOrderResponse> {
    return this.http.post<ImagingOrderResponse>(
      `${this.baseUrl}/orders/${orderId}/signature`,
      signature,
    );
  }

  /**
   * QA D1921 (r53): the patient's recent orders of the same modality (and
   * region) at the caller's hospital, scoped server-side (QA D1920). QA R116
   * RT1-L1: the exam too, so an order with no region is compared by its exam
   * (catalogue item, else name) and not by its modality alone.
   */
  checkDuplicates(
    patientId: string,
    modality: ImagingModality,
    bodyRegion?: string,
    exam?: {
      studyType?: string | null;
      catalogueItemId?: string | null;
      /** The order being edited: the server keeps its exam when the edit names none (Rex #1776). */
      editedOrderId?: string | null;
    },
  ): Observable<ImagingDuplicateMatch[]> {
    let params = new HttpParams().set('modality', modality);
    if (bodyRegion?.trim()) params = params.set('bodyRegion', bodyRegion.trim());
    if (exam?.studyType?.trim()) params = params.set('studyType', exam.studyType.trim());
    if (exam?.catalogueItemId) params = params.set('catalogueItemId', exam.catalogueItemId);
    if (exam?.editedOrderId) params = params.set('editedOrderId', exam.editedOrderId);
    return this.http.get<ImagingDuplicateMatch[]>(
      `${this.baseUrl}/orders/patient/${patientId}/duplicates`,
      { params },
    );
  }

  /* ── Results / reports ── */

  getReport(reportId: string): Observable<ImagingReportResponse> {
    return this.http.get<ImagingReportResponse>(`${this.baseUrl}/results/${reportId}`);
  }

  getLatestReportByOrder(orderId: string): Observable<ImagingReportResponse> {
    return this.http.get<ImagingReportResponse>(`${this.baseUrl}/results/order/${orderId}`);
  }

  getReportsForOrder(orderId: string): Observable<ImagingReportResponse[]> {
    return this.http.get<ImagingReportResponse[]>(`${this.baseUrl}/results/order/${orderId}/all`);
  }

  /** Hospital-wide reports. Backend precedence: status wins over modality; neither → FINAL. */
  getReportsByHospital(
    hospitalId: string,
    params?: { status?: ImagingReportStatus; modality?: ImagingModality },
  ): Observable<ImagingReportResponse[]> {
    let httpParams = new HttpParams();
    if (params?.status) httpParams = httpParams.set('status', params.status);
    if (params?.modality) httpParams = httpParams.set('modality', params.modality);
    return this.http.get<ImagingReportResponse[]>(
      `${this.baseUrl}/results/hospital/${hospitalId}`,
      { params: httpParams },
    );
  }

  updateReportStatus(
    reportId: string,
    update: ImagingReportStatusUpdateRequest,
  ): Observable<ImagingReportResponse> {
    return this.http.put<ImagingReportResponse>(
      `${this.baseUrl}/results/${reportId}/status`,
      update,
    );
  }

  /**
   * The acknowledging clinician is the authenticated caller. It used to be an
   * `acknowledgingStaffId` query parameter — so a caller could record someone
   * else as having taken the call — and the endpoint threw on every request
   * regardless, because it forwarded a status-update payload with no status.
   */
  acknowledgeCriticalReport(reportId: string): Observable<ImagingReportResponse> {
    return this.http.put<ImagingReportResponse>(
      `${this.baseUrl}/results/${reportId}/acknowledge-critical`,
      null,
    );
  }

  /* ── Authoring (Tier 2 item 26) ── */

  createReport(req: ImagingReportAuthorRequest): Observable<ImagingReportResponse> {
    return this.http.post<ImagingReportResponse>(`${this.baseUrl}/results`, req);
  }

  updateReport(
    reportId: string,
    req: ImagingReportAuthorRequest,
  ): Observable<ImagingReportResponse> {
    return this.http.put<ImagingReportResponse>(`${this.baseUrl}/results/${reportId}`, req);
  }

  /** The only path to FINAL. Signer and time are stamped server-side. */
  signReport(reportId: string): Observable<ImagingReportResponse> {
    return this.http.post<ImagingReportResponse>(`${this.baseUrl}/results/${reportId}/sign`, null);
  }
}
