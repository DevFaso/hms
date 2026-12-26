import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { PageSlice } from '../shared/all-pages';

/**
 * Mirrors the backend {@code AppointmentStatus} enum. Every value the API can
 * send belongs here — a missing one does not make the value stop arriving, it
 * just stops TypeScript from knowing about it, so `status === 'X'` reads as a
 * type error and a `Record<AppointmentStatus, …>` silently has no entry for it.
 *
 * CHECKED_IN was missing while the backend has been setting it since check-in
 * shipped.
 */
export type AppointmentStatus =
  | 'SCHEDULED'
  | 'CONFIRMED'
  | 'CHECKED_IN'
  | 'IN_PROGRESS'
  | 'COMPLETED'
  | 'CANCELLED'
  | 'RESCHEDULED'
  | 'NO_SHOW'
  | 'FAILED'
  | 'PENDING'
  | 'UNKNOWN';

export interface AppointmentResponse {
  id: string;
  patientId: string;
  patientName: string;
  patientEmail: string;
  patientPhone: string | null;
  staffId: string;
  staffName: string;
  staffEmail: string;
  hospitalId: string;
  hospitalName: string;
  hospitalAddress: string | null;
  departmentId?: string | null;
  /** The department's name (the API has always sent it). */
  departmentName?: string | null;
  createdById: string;
  createdByName: string;
  reason: string;
  notes?: string | null;
  /** QA D1126 / D1132: why the visit was cancelled or marked a no-show. */
  statusReason?: string | null;
  /** QA D1429: why this visit was booked outside any published free slot. */
  overbookReason?: string | null;
  /** QA r111 P3-01: the practitioner was deactivated; reception reassigns or cancels. */
  needsReassignment?: boolean;
  reassignmentFlaggedAt?: string | null;
  appointmentDate: string;
  startTime: string;
  endTime: string;
  status: AppointmentStatus;
  createdAt: string;
  updatedAt: string;
}

export interface AppointmentUpsertRequest {
  bookingRequestId?: string;
  appointmentDate: string;
  startTime: string;
  endTime?: string;
  status?: AppointmentStatus;
  patientId?: string;
  patientEmail?: string;
  staffId?: string;
  staffEmail?: string;
  hospitalId?: string;
  hospitalName?: string;
  departmentId?: string;
  reason?: string;
  notes?: string;
  /** QA D985: the recall this booking answers (booked from the recall list). */
  recallId?: string;
  /** QA D1429: why the visit is booked outside any published free slot; required then. */
  overbookReason?: string;
}

export interface AppointmentFilterRequest {
  patientId?: string;
  staffId?: string;
  hospitalId?: string;
  statuses?: AppointmentStatus[];
  fromDate?: string;
  toDate?: string;
  search?: string;
}

/**
 * R111-P3-01 (privacy): one row of reception's « à réaffecter » list. The server sends only these fields, never the
 * visit's notes, reasons or contact details.
 */
export interface AppointmentToReassign {
  id: string;
  appointmentDate: string;
  startTime?: string | null;
  endTime?: string | null;
  status: AppointmentStatus;
  patientName?: string | null;
  staffId?: string | null;
  staffName?: string | null;
  departmentName?: string | null;
  needsReassignment: boolean;
}

/** QA D1474 / R115-P3-06: what the desk is told about a time before it books it. */
export interface BookingTimeCheck {
  /** Why the time cannot be booked at all. */
  refusal?: string;
  /** The slot at this time was closed, and why: bookable only as an overbooking, with a reason. */
  closedSlotNotice?: string;
}

@Injectable({ providedIn: 'root' })
export class AppointmentService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = '/appointments';

  list(filters?: AppointmentFilterRequest): Observable<AppointmentResponse[]> {
    let params = new HttpParams();
    if (filters) {
      if (filters.patientId) params = params.set('patientId', filters.patientId);
      if (filters.staffId) params = params.set('staffId', filters.staffId);
      if (filters.hospitalId) params = params.set('hospitalId', filters.hospitalId);
      if (filters.fromDate) params = params.set('fromDate', filters.fromDate);
      if (filters.toDate) params = params.set('toDate', filters.toDate);
    }
    // QA D3750: the typed term (a patient's or a clinician's name, a phone number) is posted in
    // the body, never put in the URL; the other filters stay in the query.
    const term = filters?.search?.trim();
    return term
      ? this.http.post<AppointmentResponse[]>(
          `${this.baseUrl}/term-search`,
          { search: term },
          { params },
        )
      : this.http.get<AppointmentResponse[]>(this.baseUrl, { params });
  }

  /** QA r111 P3-01: the acting hospital's visits whose practitioner was deactivated. */
  toReassign(page = 0, size = 50): Observable<PageSlice<AppointmentToReassign>> {
    return this.http.get<PageSlice<AppointmentToReassign>>(`${this.baseUrl}/to-reassign`, {
      params: new HttpParams().set('page', page).set('size', size),
    });
  }

  getById(id: string): Observable<AppointmentResponse> {
    return this.http.get<AppointmentResponse>(`${this.baseUrl}/${id}`);
  }

  create(req: AppointmentUpsertRequest): Observable<AppointmentResponse> {
    return this.http.post<AppointmentResponse>(this.baseUrl, req);
  }

  /**
   * QA D1474: why a booking at this time would be refused (past, off the clinician's schedule,
   * overlapping a held visit), in the reader's language; absent when it can be booked.
   * QA R115-P3-06: `closedSlotNotice` says, when the time can still be overbooked, that its slot was
   * closed and why. Staff only: the patient's own booking never reads it.
   */
  bookingTimeCheck(
    staffId: string,
    date: string,
    time: string,
    movedAppointmentId?: string,
  ): Observable<BookingTimeCheck> {
    let params = new HttpParams().set('staffId', staffId).set('date', date).set('time', time);
    if (movedAppointmentId) params = params.set('movedAppointmentId', movedAppointmentId);
    return this.http.get<BookingTimeCheck>(`${this.baseUrl}/booking-time-check`, { params });
  }

  update(id: string, req: AppointmentUpsertRequest): Observable<AppointmentResponse> {
    return this.http.put<AppointmentResponse>(`${this.baseUrl}/${id}`, req);
  }

  updateStatus(id: string, action: string, reason?: string): Observable<AppointmentResponse> {
    // Backend exposes PUT /{id}/status?action=... (not PATCH). The action stays a
    // query parameter (sending it in the body caused 401/405 in production).
    // QA D1126 / D1132: a cancel or a no-show carries its reason in the body.
    const params = new HttpParams().set('action', action);
    const body = reason === undefined ? null : { reason };
    return this.http.put<AppointmentResponse>(`${this.baseUrl}/${id}/status`, body, { params });
  }

  delete(id: string): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/${id}`);
  }
}
