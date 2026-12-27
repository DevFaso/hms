import { targetHospitalRequestOptions } from '../core/request-scope';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export type AdmissionType =
  | 'EMERGENCY'
  | 'ELECTIVE'
  | 'URGENT'
  | 'NEWBORN'
  | 'TRANSFER'
  | 'OBSERVATION'
  | 'DAY_CASE'
  | 'LABOR_DELIVERY'
  | 'PSYCHIATRIC';
export type AcuityLevel =
  'LEVEL_1_MINIMAL' | 'LEVEL_2_MODERATE' | 'LEVEL_3_MAJOR' | 'LEVEL_4_SEVERE' | 'LEVEL_5_CRITICAL';
export type AdmissionStatus =
  | 'PENDING'
  | 'ACTIVE'
  | 'ON_LEAVE'
  | 'AWAITING_DISCHARGE'
  | 'DISCHARGED'
  | 'CANCELLED'
  | 'TRANSFERRED'
  | 'DECEASED'
  /** QA D1516: closed by a death later entered in error; neither a death nor a discharge. */
  | 'CLOSED_IN_ERROR';

export interface AdmissionResponse {
  customOrders?: {
    sourceOrderSetId?: string;
    orderType?: string;
    dietType?: string;
    activityLevel?: string;
    monitoringType?: string;
    frequency?: string;
    restrictions?: string[] | string;
    notes?: string;
  }[];
  id: string;
  patientId: string;
  patientName: string;
  /** This hospital's MRN for the patient (AdmissionMapper resolves it per hospital). */
  patientMrn?: string | null;
  hospitalId: string;
  hospitalName: string;
  departmentId: string;
  departmentName: string;
  admittingProviderId: string;
  admittingProviderName: string;
  /** Most-recent non-terminal encounter for this admission's patient at the
   *  admission's hospital. Populated by the backend mapper; null when no
   *  open encounter exists. Used by the CPOE order-set picker. */
  currentEncounterId?: string | null;
  /** The stay's own INPATIENT encounter, open or closed (D135). */
  encounterId?: string | null;
  /** QA D219: the stay's encounter code, which billing links an invoice by. */
  encounterCode?: string | null;
  attendingPhysicianId: string;
  attendingPhysicianName: string;
  roomBed: string;
  /** Structured bed reference (P0 #4); null when only free-text roomBed is set. */
  bedId?: string | null;
  /** The ward type of the stay's structured bed (MATERNITY, NICU, ...); absent from an older server. */
  bedWardType?: string | null;
  admissionType: AdmissionType;
  acuityLevel: AcuityLevel;
  status: AdmissionStatus;
  admissionDateTime: string;
  expectedDischargeDateTime: string;
  actualDischargeDateTime: string;
  chiefComplaint: string;
  primaryDiagnosisCode: string;
  primaryDiagnosisDescription: string;
  admissionSource: string;
  admissionNotes: string;
  insuranceAuthNumber: string;
  createdAt: string;
  updatedAt: string;
}

export interface AdmissionRequest {
  patientId: string;
  hospitalId: string;
  admittingProviderId: string;
  departmentId?: string;
  roomBed?: string;
  admissionType: AdmissionType;
  acuityLevel: AcuityLevel;
  admissionDateTime: string;
  expectedDischargeDateTime?: string;
  chiefComplaint: string;
  primaryDiagnosisCode?: string;
  primaryDiagnosisDescription?: string;
  admissionSource?: string;
  admissionNotes?: string;
  attendingPhysicianId?: string;
  insuranceAuthNumber?: string;
  orderSetIds?: string[];
  customOrders?: Record<string, unknown>[];
}

/**
 * QA D1672: what the admission update takes (AdmissionUpdateRequestDTO). The
 * server refuses any other property by name: the patient, hospital, type, time
 * and admitting clinician record the admission and are read-only once admitted.
 */
export interface AdmissionUpdateRequest {
  departmentId?: string;
  roomBed?: string;
  acuityLevel?: AcuityLevel;
  expectedDischargeDateTime?: string;
  admissionNotes?: string;
  chiefComplaint?: string;
  attendingPhysicianId?: string;
}

export interface DischargeApprovalResponse {
  id: string;
  status: string;
  patientId: string;
  patientName: string;
  hospitalId: string;
  hospitalName: string;
  nurseStaffId: string;
  nurseName: string;
  doctorStaffId: string;
  doctorName: string;
  nurseSummary: string;
  doctorNote: string;
  rejectionReason: string;
  requestedAt: string;
  approvedAt: string;
  resolvedAt: string;
  currentStayStatus: string;
}

/**
 * Re-test of QA R117-I-01: an open stay of this hospital whose patient has left in labour for another hospital.
 * Her labour continues there; the stay here is still to be closed by a physician.
 */
export interface StayLeftInLabour {
  admissionId: string;
  patientId: string;
  destinationHospitalName: string | null;
  leftAt: string | null;
  /** A transfer with a handover; false when she arrived there without one. */
  handedOver: boolean;
  /** The stay still holds a bed here (a bed of the board, or a room typed at admission). */
  bedHeld: boolean;
}

@Injectable({ providedIn: 'root' })
export class AdmissionService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = '/admissions';

  create(req: AdmissionRequest): Observable<AdmissionResponse> {
    return this.http.post<AdmissionResponse>(
      this.baseUrl,
      req,
      req.hospitalId ? targetHospitalRequestOptions(req.hospitalId) : {},
    );
  }

  getById(id: string): Observable<AdmissionResponse> {
    return this.http.get<AdmissionResponse>(`${this.baseUrl}/${id}`);
  }

  update(id: string, req: AdmissionUpdateRequest): Observable<AdmissionResponse> {
    return this.http.put<AdmissionResponse>(`${this.baseUrl}/${id}`, req);
  }

  /** QA D1381 (round 32): a stay is cancelled with its reason (sent in the body, never the URL). */
  delete(id: string, reason: string): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/${id}`, { body: { reason } });
  }

  discharge(id: string, data: Record<string, unknown>): Observable<AdmissionResponse> {
    return this.http.post<AdmissionResponse>(`${this.baseUrl}/${id}/discharge`, data);
  }

  applyOrderSets(id: string, orderSetIds: string[]): Observable<AdmissionResponse> {
    return this.http.post<AdmissionResponse>(`${this.baseUrl}/${id}/apply-order-sets`, {
      orderSetIds,
    });
  }

  assignBed(id: string, bedId: string, hospitalId?: string): Observable<AdmissionResponse> {
    return this.http.post<AdmissionResponse>(
      `${this.baseUrl}/${id}/assign-bed`,
      { bedId },
      hospitalId ? targetHospitalRequestOptions(hospitalId) : {},
    );
  }

  /** QA D1100: freeing an inpatient's bed states why (required, audited by the server). */
  unassignBed(id: string, reason: string): Observable<AdmissionResponse> {
    return this.http.delete<AdmissionResponse>(`${this.baseUrl}/${id}/bed`, { body: { reason } });
  }

  getByPatient(patientId: string): Observable<AdmissionResponse[]> {
    return this.http.get<AdmissionResponse[]>(`${this.baseUrl}/patient/${patientId}`);
  }

  /** The acting hospital's open stays whose patient left in labour for another hospital; of one patient if given. */
  leftInLabour(patientId?: string): Observable<StayLeftInLabour[]> {
    const params = patientId ? new HttpParams().set('patientId', patientId) : new HttpParams();
    return this.http.get<StayLeftInLabour[]>(`${this.baseUrl}/left-in-labour`, { params });
  }

  /** QA D1082 class: null (204 No Content) when the patient has no open stay. */
  getCurrentByPatient(patientId: string): Observable<AdmissionResponse | null> {
    return this.http.get<AdmissionResponse | null>(`${this.baseUrl}/patient/${patientId}/current`);
  }

  getByHospital(
    hospitalId: string,
    params?: { status?: string; startDate?: string; endDate?: string },
  ): Observable<AdmissionResponse[]> {
    let httpParams = new HttpParams();
    if (params?.status) httpParams = httpParams.set('status', params.status);
    if (params?.startDate) httpParams = httpParams.set('startDate', params.startDate);
    if (params?.endDate) httpParams = httpParams.set('endDate', params.endDate);
    return this.http.get<AdmissionResponse[]>(`${this.baseUrl}/hospital/${hospitalId}`, {
      params: httpParams,
    });
  }

  getAll(params?: {
    status?: string;
    startDate?: string;
    endDate?: string;
  }): Observable<AdmissionResponse[]> {
    let httpParams = new HttpParams();
    if (params?.status) httpParams = httpParams.set('status', params.status);
    if (params?.startDate) httpParams = httpParams.set('startDate', params.startDate);
    if (params?.endDate) httpParams = httpParams.set('endDate', params.endDate);
    return this.http.get<AdmissionResponse[]>(this.baseUrl, { params: httpParams });
  }
}
