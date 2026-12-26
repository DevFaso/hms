import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, of } from 'rxjs';
import { catchError, map } from 'rxjs/operators';

export interface BreakGlassSession {
  id: string;
  patientId: string;
  /** QA D839: the patient's name and their MRN at the session's hospital. */
  patientName?: string | null;
  patientMrn?: string | null;
  userId: string;
  userName: string;
  /** QA D839: the declarer's name, not their username. */
  userDisplayName?: string | null;
  hospitalId: string;
  hospitalName: string;
  reason: string;
  startedAt: string;
  expiresAt: string;
  revokedAt: string | null;
  revokedByUserId: string | null;
  revokeReason: string | null;
  auditCount: number;
  live: boolean;
  /** E8 #54 — compliance sign-off; null until reviewed. */
  reviewedAt?: string | null;
  reviewedByUserId?: string | null;
  reviewedByUserName?: string | null;
  /** QA r111 P3-11: the reviewer's name; the username is the fallback for an account with none. */
  reviewedByDisplayName?: string | null;
  reviewOutcome?: BreakGlassReviewOutcome | null;
  reviewNote?: string | null;
  reviewed?: boolean;
}

export type BreakGlassReviewOutcome = 'JUSTIFIED' | 'NOT_JUSTIFIED' | 'FOLLOW_UP';

export interface BreakGlassReviewRequest {
  outcome: BreakGlassReviewOutcome;
  note?: string;
}

export interface BreakGlassDeclareRequest {
  patientId: string;
  hospitalId: string;
  reason: string;
  ttlMinutes?: number;
}

export interface BreakGlassRevokeRequest {
  reason?: string;
}

export interface PageResult<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
}

/**
 * Client wrapper around the /break-glass REST endpoints.
 *
 * `findMyLiveSession` returns null when the server responds 204 No Content,
 * so callers can render the "Declare break-glass" button without an error
 * branch for the no-active-session case.
 */
@Injectable({ providedIn: 'root' })
export class BreakGlassService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = '/break-glass';

  declare(request: BreakGlassDeclareRequest): Observable<BreakGlassSession> {
    return this.http.post<BreakGlassSession>(this.baseUrl, request);
  }

  revoke(sessionId: string, request: BreakGlassRevokeRequest = {}): Observable<BreakGlassSession> {
    return this.http.post<BreakGlassSession>(`${this.baseUrl}/${sessionId}/revoke`, request);
  }

  listLiveForPatient(patientId: string): Observable<BreakGlassSession[]> {
    const params = new HttpParams().set('patientId', patientId);
    return this.http.get<BreakGlassSession[]>(`${this.baseUrl}/active`, { params });
  }

  findMyLiveSession(patientId: string): Observable<BreakGlassSession | null> {
    const params = new HttpParams().set('patientId', patientId);
    return this.http
      .get<BreakGlassSession>(`${this.baseUrl}/me`, { params, observe: 'response' })
      .pipe(
        map((res) => (res.status === 204 ? null : (res.body ?? null))),
        catchError(() => of(null)),
      );
  }

  /** @param reviewed undefined = the whole register, false = the review queue, true = signed off (E8 #54). */
  listForHospital(
    hospitalId: string,
    page = 0,
    size = 20,
    reviewed?: boolean,
  ): Observable<PageResult<BreakGlassSession>> {
    let params = new HttpParams().set('hospitalId', hospitalId).set('page', page).set('size', size);
    if (reviewed !== undefined) params = params.set('reviewed', reviewed);
    return this.http.get<PageResult<BreakGlassSession>>(`${this.baseUrl}/audit`, { params });
  }

  /** E8 #54 — the compliance reviewer signs a session off. */
  review(sessionId: string, request: BreakGlassReviewRequest): Observable<BreakGlassSession> {
    return this.http.patch<BreakGlassSession>(`${this.baseUrl}/${sessionId}/review`, request);
  }
}
