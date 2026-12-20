import { HttpContext, HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_TIMEOUT_PROFILE } from '../core/api-request-timeout';
import { PageResponse } from './maternity.service';

/*
 * Assignment administration — /assignments.
 * SecurityConfig hard-gates the whole controller to HOSPITAL_ADMIN/SUPER_ADMIN
 * at the URL layer (public GET/POST /assignments/public/** excepted); the
 * method @PreAuthorize lists match, and GET /minimal is SUPER_ADMIN-only.
 * ⚠ The backend applies NO tenant scoping: hospitalId on the list endpoint is
 * a caller-supplied filter, not a security boundary.
 * Responses are @JsonInclude(NON_NULL) — most fields may be absent.
 */

import { NotificationDeliveryStatus } from '../shared/delivery-warnings';
import { ServerRowAction } from '../shared/server-actions';

export interface AssignmentResponse {
  id: string;
  assignmentCode?: string;
  userId?: string;
  userEmail?: string;
  userName?: string;
  hospitalId?: string;
  hospitalName?: string;
  hospitalCode?: string;
  roleId?: string;
  roleName?: string;
  roleCode?: string;
  active: boolean;
  assignedAt?: string;
  createdAt?: string;
  updatedAt?: string;
  startDate?: string;
  confirmationSentAt?: string;
  confirmationVerifiedAt?: string;
  confirmationVerified: boolean;
  /** Present after regenerate-with-resend: did the new code go anywhere? */
  activationDelivery?: NotificationDeliveryStatus[];
  /**
   * R112-K3-02: the last activation-message outcome per channel, kept by the server since the
   * registration or the last re-send. Only on an invitation still waiting for its code.
   */
  lastActivationDelivery?: ActivationDeliveryState[];
  registeredByUserId?: string;
  registeredByUserName?: string;
  profileCompletionUrl?: string;
  assignerConfirmationUrl?: string;
  profileChecklist?: string[];
  /** QA R107-07: the row actions the server takes from this caller; no button without it. */
  availableActions?: ServerRowAction[];
}

/**
 * R112-K3-02: one channel's last activation-message outcome. The target is masked by the server;
 * the reason is a fixed code the page translates (ASSIGN_ADMIN.DELIVERY.REASON.*).
 */
export interface ActivationDeliveryState {
  channel: 'SMS' | 'EMAIL';
  outcome: 'SENT' | 'QUEUED' | 'FAILED' | 'SKIPPED' | 'UNKNOWN';
  reasonCode?: string | null;
  target?: string | null;
  /** Server clock, without a zone (as every assignment timestamp). */
  attemptedAt?: string;
  attemptCount: number;
  resolution?: 'CODE_SHOWN' | 'ACTIVATED' | null;
  resolvedAt?: string | null;
  /** The message did not reach the person and nothing has resolved it since. */
  needsAttention: boolean;
}

/** QA r65 D2764: a pending assignment's one-time activation code and when it stops working. */
export interface AssignmentActivationCode {
  assignmentId: string;
  confirmationCode: string;
  /** Server clock, without a zone (as every assignment timestamp). */
  expiresAt?: string | null;
}

/** Provide exactly one of roleId/roleName and one of userId/userIdentifier. */
export interface AssignmentRequest {
  userId?: string;
  userIdentifier?: string;
  hospitalId?: string;
  roleId?: string;
  roleName?: string;
  active?: boolean;
  startDate?: string;
}

export interface AssignmentMultiRequest {
  userId?: string;
  userIdentifier?: string;
  roleId?: string;
  roleName?: string;
  hospitalIds?: string[];
  organizationIds?: string[];
  active?: boolean;
  startDate?: string;
  sendNotifications?: boolean;
  skipConflicts?: boolean;
}

export interface AssignmentFailure {
  hospitalId?: string;
  organizationId?: string;
  scopeLabel?: string;
  message?: string;
}

export interface AssignmentBatchResponse {
  requestedAssignments: number;
  createdAssignments: number;
  skippedAssignments: number;
  assignments: AssignmentResponse[];
  failures: AssignmentFailure[];
}

/** CSV goes in as a JSON string field — the endpoint is NOT multipart. */
export interface AssignmentBulkImportRequest {
  csvContent: string;
  delimiter?: string;
  defaultRoleId?: string;
  defaultRoleName?: string;
  defaultHospitalId?: string;
  defaultActive?: boolean;
  sendNotifications?: boolean;
  skipConflicts?: boolean;
}

export interface AssignmentBulkImportResult {
  rowNumber: number;
  identifier?: string;
  success: boolean;
  message?: string;
  assignmentId?: string;
  assignmentCode?: string;
  hospitalId?: string;
  hospitalCode?: string;
  roleCode?: string;
}

export interface AssignmentBulkImportResponse {
  processed: number;
  created: number;
  skipped: number;
  failed: number;
  results: AssignmentBulkImportResult[];
}

export interface AssignmentListFilters {
  hospitalId?: string;
  active?: boolean;
  search?: string;
  assignmentCode?: string;
  /** R112-K3-02: only invitations whose activation message did not reach the person. */
  deliveryProblem?: boolean;
}

@Injectable({ providedIn: 'root' })
export class AssignmentAdminService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = '/assignments';

  /** Server-side page; the backend applies no sort, so row order is unstable. */
  list(
    page: number,
    size: number,
    f: AssignmentListFilters,
  ): Observable<PageResponse<AssignmentResponse>> {
    let params = new HttpParams().set('page', page).set('size', size);
    if (f.hospitalId) params = params.set('hospitalId', f.hospitalId);
    if (f.active !== undefined) params = params.set('active', f.active);
    if (f.assignmentCode) params = params.set('assignmentCode', f.assignmentCode);
    if (f.deliveryProblem) params = params.set('deliveryProblem', true);
    // QA D3750: the typed term (a colleague's name, phone number or e-mail) is posted in the
    // body, never put in the URL; the other filters and the paging stay in the query.
    const search = f.search?.trim();
    return search
      ? this.http.post<PageResponse<AssignmentResponse>>(
          `${this.baseUrl}/term-search`,
          { search },
          { params },
        )
      : this.http.get<PageResponse<AssignmentResponse>>(this.baseUrl, { params });
  }

  getById(id: string): Observable<AssignmentResponse> {
    return this.http.get<AssignmentResponse>(`${this.baseUrl}/${encodeURIComponent(id)}`);
  }

  create(req: AssignmentRequest): Observable<AssignmentResponse> {
    return this.http.post<AssignmentResponse>(this.baseUrl, req);
  }

  createMultiScope(req: AssignmentMultiRequest): Observable<AssignmentBatchResponse> {
    return this.http.post<AssignmentBatchResponse>(`${this.baseUrl}/multi-scope`, req);
  }

  update(id: string, req: AssignmentRequest): Observable<AssignmentResponse> {
    return this.http.put<AssignmentResponse>(`${this.baseUrl}/${id}`, req);
  }

  /** ⚠ Rotates BOTH codes and RESETS confirmationVerifiedAt to null. */
  regenerateCode(id: string, resendNotifications: boolean): Observable<AssignmentResponse> {
    const params = new HttpParams().set('resendNotifications', resendNotifications);
    return this.http.post<AssignmentResponse>(`${this.baseUrl}/${id}/regenerate-code`, null, {
      params,
    });
  }

  /**
   * QA r65 D2764: the pending assignment's one-time activation code, for the
   * registrar who hands it over in person. The server shows it only to the
   * person who created the assignment, only while it is unverified, and
   * records that it was shown (never the code).
   */
  revealActivationCode(id: string): Observable<AssignmentActivationCode> {
    return this.http.post<AssignmentActivationCode>(`${this.baseUrl}/${id}/activation-code`, null);
  }

  resendNotification(id: string): Observable<NotificationDeliveryStatus[]> {
    // The endpoint returns the per-channel delivery report (it used to be a
    // 204 that looked identical whether or not any transport existed).
    return this.http.post<NotificationDeliveryStatus[]>(
      `${this.baseUrl}/${id}/resend-notification`,
      null,
    );
  }

  /** Soft path — sets active=false, idempotent. */
  deactivate(id: string): Observable<void> {
    return this.http.patch<void>(`${this.baseUrl}/${id}/deactivate`, null);
  }

  /** Hard delete; 409 when a Staff record still references the assignment. */
  delete(id: string): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/${id}`);
  }

  bulkImport(req: AssignmentBulkImportRequest): Observable<AssignmentBulkImportResponse> {
    return this.http.post<AssignmentBulkImportResponse>(`${this.baseUrl}/bulk-import`, req, {
      context: new HttpContext().set(API_TIMEOUT_PROFILE, 'upload'),
    });
  }
}
