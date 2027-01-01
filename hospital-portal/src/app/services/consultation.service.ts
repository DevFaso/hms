import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export type ConsultationStatus =
  | 'REQUESTED'
  | 'ASSIGNED'
  | 'ACKNOWLEDGED'
  | 'SCHEDULED'
  | 'IN_PROGRESS'
  | 'COMPLETED'
  | 'CANCELLED'
  | 'DECLINED';
export type ConsultationUrgency = 'ROUTINE' | 'URGENT' | 'EMERGENCY' | 'STAT';
export type ConsultationType =
  | 'OUTPATIENT_CONSULT'
  | 'INPATIENT_CONSULT'
  | 'FOLLOW_UP_CONSULT'
  | 'CURBSIDE_CONSULT'
  | 'EMERGENCY_CONSULT';

export interface ConsultationResponse {
  /** QA D1081: the user the server's author check compares with (shared/authorship.service). */
  authorUserId?: string | null;
  /**
   * QA r129 A-02 (review of #1955): what the reader may do on this row, decided by the server with the
   * rules its endpoints apply. Choose or change who answers (requester or super-admin, with a clinical role).
   */
  viewerMayAssign?: boolean | null;
  /** Set the date: a doctor who is the consultant, the requester or a super-admin. */
  viewerMaySchedule?: boolean | null;
  /** The consultant's own steps: the assigned doctor. */
  viewerIsConsultant?: boolean | null;

  id: string;
  patientId: string;
  patientName: string;
  patientMrn: string;
  hospitalId: string;
  hospitalName: string;
  requestingProviderId: string;
  requestingProviderName: string;
  consultantId: string;
  consultantName: string;
  encounterId: string;
  consultationType: ConsultationType;
  specialtyRequested: string;
  reasonForConsult: string;
  clinicalQuestion: string;
  relevantHistory: string;
  currentMedications: string;
  urgency: ConsultationUrgency;
  status: ConsultationStatus;
  requestedAt: string;
  acknowledgedAt: string;
  scheduledAt: string;
  completedAt: string;
  cancelledAt: string;
  cancellationReason: string;
  consultantNote: string;
  recommendations: string;
  followUpRequired: boolean;
  followUpInstructions: string;
  slaDueBy: string;
  isCurbside: boolean;
  assignedAt: string;
  assignedById: string;
  startedAt: string;
  declinedAt: string;
  declineReason: string;
  createdAt: string;
  updatedAt: string;
}

export interface ConsultationRequest {
  patientId: string;
  hospitalId: string;
  encounterId?: string;
  consultationType: ConsultationType;
  specialtyRequested: string;
  reasonForConsult: string;
  clinicalQuestion?: string;
  relevantHistory?: string;
  currentMedications?: string;
  urgency: ConsultationUrgency;
  preferredConsultantId?: string;
  preferredDateTime?: string;
  isCurbside?: boolean;
}

export interface ConsultationUpdateRequest {
  consultantId: string;
  scheduledAt?: string;
  consultantNote?: string;
  recommendations?: string;
  followUpRequired?: boolean;
  followUpInstructions?: string;
}

export interface ConsultationStats {
  total: number;
  requested: number;
  active: number;
  completed: number;
  cancelled: number;
  declined: number;
  overdue: number;
  avgHoursToAssign: number;
  avgHoursToComplete: number;
  bySpecialty: Record<string, number>;
}

@Injectable({ providedIn: 'root' })
export class ConsultationService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = '/consultations';

  create(req: ConsultationRequest): Observable<ConsultationResponse> {
    return this.http.post<ConsultationResponse>(this.baseUrl, req);
  }

  getById(id: string): Observable<ConsultationResponse> {
    return this.http.get<ConsultationResponse>(`${this.baseUrl}/${id}`);
  }

  getByPatient(patientId: string): Observable<ConsultationResponse[]> {
    return this.http.get<ConsultationResponse[]>(`${this.baseUrl}/patient/${patientId}`);
  }

  getByHospital(
    hospitalId: string,
    _params?: { page?: number; size?: number },
  ): Observable<ConsultationResponse[]> {
    return this.http.get<ConsultationResponse[]>(`${this.baseUrl}/hospital/${hospitalId}`);
  }

  getAll(): Observable<ConsultationResponse[]> {
    return this.http.get<ConsultationResponse[]>(this.baseUrl);
  }

  getPending(hospitalId: string): Observable<ConsultationResponse[]> {
    return this.http.get<ConsultationResponse[]>(`${this.baseUrl}/hospital/${hospitalId}/pending`);
  }

  getRequestedBy(providerId: string): Observable<ConsultationResponse[]> {
    return this.http.get<ConsultationResponse[]>(`${this.baseUrl}/requested-by/${providerId}`);
  }

  getAssignedTo(consultantId: string): Observable<ConsultationResponse[]> {
    return this.http.get<ConsultationResponse[]>(`${this.baseUrl}/assigned-to/${consultantId}`);
  }

  acknowledge(id: string): Observable<ConsultationResponse> {
    return this.http.post<ConsultationResponse>(`${this.baseUrl}/${id}/acknowledge`, {});
  }

  update(id: string, req: ConsultationUpdateRequest): Observable<ConsultationResponse> {
    return this.http.put<ConsultationResponse>(`${this.baseUrl}/${id}`, req);
  }

  complete(
    id: string,
    data: {
      recommendations: string;
      consultantNote?: string;
      followUpRequired?: boolean;
      followUpInstructions?: string;
    },
  ): Observable<ConsultationResponse> {
    return this.http.post<ConsultationResponse>(`${this.baseUrl}/${id}/complete`, data);
  }

  schedule(
    id: string,
    scheduledAt: string,
    scheduleNote?: string,
  ): Observable<ConsultationResponse> {
    return this.http.post<ConsultationResponse>(`${this.baseUrl}/${id}/schedule`, {
      scheduledAt,
      scheduleNote,
    });
  }

  start(id: string): Observable<ConsultationResponse> {
    return this.http.post<ConsultationResponse>(`${this.baseUrl}/${id}/start`, {});
  }

  decline(id: string, declineReason: string): Observable<ConsultationResponse> {
    return this.http.post<ConsultationResponse>(`${this.baseUrl}/${id}/decline`, { declineReason });
  }

  cancel(id: string, reason: string): Observable<ConsultationResponse> {
    return this.http.post<ConsultationResponse>(`${this.baseUrl}/${id}/cancel`, {
      cancellationReason: reason,
    });
  }

  assign(
    id: string,
    consultantId: string,
    assignmentNote?: string,
  ): Observable<ConsultationResponse> {
    return this.http.post<ConsultationResponse>(`${this.baseUrl}/${id}/assign`, {
      consultantId,
      assignmentNote,
    });
  }

  reassign(
    id: string,
    consultantId: string,
    reassignmentReason: string,
  ): Observable<ConsultationResponse> {
    return this.http.post<ConsultationResponse>(`${this.baseUrl}/${id}/reassign`, {
      consultantId,
      reassignmentReason,
    });
  }

  getMine(): Observable<ConsultationResponse[]> {
    return this.http.get<ConsultationResponse[]>(`${this.baseUrl}/mine`);
  }

  getOverdue(hospitalId?: string): Observable<ConsultationResponse[]> {
    const params = hospitalId ? `?hospitalId=${hospitalId}` : '';
    return this.http.get<ConsultationResponse[]>(`${this.baseUrl}/overdue${params}`);
  }

  getStats(hospitalId?: string): Observable<ConsultationStats> {
    const params = hospitalId ? `?hospitalId=${hospitalId}` : '';
    return this.http.get<ConsultationStats>(`${this.baseUrl}/stats${params}`);
  }
}
