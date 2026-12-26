import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { PageResponse } from './maternity.service';

/**
 * V755: invitations from a hospital admin to a person who already holds a staff account at another
 * hospital. The admin names one exact identifier and always gets the same answer; the person accepts
 * or declines from their own account.
 */
export type StaffInvitationStatus = 'PENDING' | 'ACCEPTED' | 'DECLINED' | 'EXPIRED' | 'WITHDRAWN';

export interface StaffInvitationRequest {
  identifier: string;
  roleId: string;
  departmentId?: string | null;
}

/** An invitation as the inviting hospital sees it: the person is named only once they accepted. */
export interface StaffInvitationSent {
  id: string;
  roleCode?: string | null;
  roleName?: string | null;
  departmentId?: string | null;
  departmentName?: string | null;
  status: StaffInvitationStatus;
  createdAt?: string | null;
  expiresAt?: string | null;
  respondedAt?: string | null;
  acceptedByName?: string | null;
}

/** An invitation as the invited person sees it: the inviting hospital and the role. */
export interface StaffInvitationReceived {
  id: string;
  hospitalId?: string | null;
  hospitalName?: string | null;
  roleCode?: string | null;
  roleName?: string | null;
  departmentName?: string | null;
  status: StaffInvitationStatus;
  createdAt?: string | null;
  expiresAt?: string | null;
}

@Injectable({ providedIn: 'root' })
export class StaffInvitationService {
  private readonly http = inject(HttpClient);

  /** The answer is the same whatever the identifier matched: show its message as is. */
  invite(request: StaffInvitationRequest): Observable<{ message: string }> {
    return this.http.post<{ message: string }>('/staff-invitations', request);
  }

  listSent(page = 0, size = 20): Observable<PageResponse<StaffInvitationSent>> {
    const params = new HttpParams().set('page', page).set('size', size);
    return this.http.get<PageResponse<StaffInvitationSent>>('/staff-invitations', { params });
  }

  /** Takes back an invitation of the acting hospital that was not accepted yet. */
  withdraw(id: string): Observable<StaffInvitationSent> {
    return this.http.post<StaffInvitationSent>(`/staff-invitations/${id}/withdraw`, {});
  }

  listMine(): Observable<StaffInvitationReceived[]> {
    return this.http.get<StaffInvitationReceived[]>('/me/staff-invitations');
  }

  accept(id: string): Observable<StaffInvitationReceived> {
    return this.http.post<StaffInvitationReceived>(`/me/staff-invitations/${id}/accept`, {});
  }

  decline(id: string): Observable<StaffInvitationReceived> {
    return this.http.post<StaffInvitationReceived>(`/me/staff-invitations/${id}/decline`, {});
  }
}
