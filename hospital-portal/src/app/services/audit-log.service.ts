import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export interface AuditEventLog {
  id?: string;
  userName: string;
  hospitalName: string;
  roleName: string;
  eventType: string;
  eventDescription: string;
  details: string;
  eventTimestamp: string;
  ipAddress: string;
  status: string;
  resourceId: string;
  resourceName: string;
  entityType: string;
  /** The record's own name (a hospital, an organisation), when the row keeps one; never a person. */
  entityName?: string | null;
}

export interface AuditEventTypeStatus {
  eventType: string;
  count: number;
}

@Injectable({ providedIn: 'root' })
export class AuditLogService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = '/audit-logs';

  list(params?: {
    page?: number;
    size?: number;
    eventType?: string;
    fromDate?: string;
    toDate?: string;
    /** QA D794: free text, matched by the server over every row. */
    search?: string;
  }): Observable<{ content: AuditEventLog[]; totalElements: number; totalPages: number }> {
    let httpParams = new HttpParams();
    if (params?.page != null) httpParams = httpParams.set('page', params.page);
    if (params?.size) httpParams = httpParams.set('size', params.size);
    if (params?.eventType) httpParams = httpParams.set('eventType', params.eventType);
    if (params?.fromDate) httpParams = httpParams.set('fromDate', params.fromDate);
    if (params?.toDate) httpParams = httpParams.set('toDate', params.toDate);
    // QA D3750: the typed term names people (an actor, a patient in a description), so it is
    // posted in the body, never put in the URL; the other filters stay in the query.
    const search = params?.search?.trim();
    return search
      ? this.http.post<{ content: AuditEventLog[]; totalElements: number; totalPages: number }>(
          `${this.baseUrl}/term-search`,
          { search },
          { params: httpParams },
        )
      : this.http.get<{ content: AuditEventLog[]; totalElements: number; totalPages: number }>(
          this.baseUrl,
          { params: httpParams },
        );
  }

  getByUser(
    userId: string,
    params?: { page?: number; size?: number },
  ): Observable<{ content: AuditEventLog[] }> {
    let httpParams = new HttpParams();
    if (params?.page != null) httpParams = httpParams.set('page', params.page);
    if (params?.size) httpParams = httpParams.set('size', params.size);
    return this.http.get<{ content: AuditEventLog[] }>(`${this.baseUrl}/user/${userId}`, {
      params: httpParams,
    });
  }

  getEventTypeStatus(): Observable<AuditEventTypeStatus[]> {
    return this.http.get<AuditEventTypeStatus[]>(`${this.baseUrl}/event-types-summary`);
  }

  create(event: {
    eventType: string;
    eventDescription: string;
    details?: string;
  }): Observable<AuditEventLog> {
    return this.http.post<AuditEventLog>(this.baseUrl, event);
  }

  getByHospital(
    hospitalId: string,
    params?: { page?: number; size?: number },
  ): Observable<{ content: AuditEventLog[]; totalElements: number; totalPages: number }> {
    let httpParams = new HttpParams();
    if (params?.page != null) httpParams = httpParams.set('page', params.page);
    if (params?.size) httpParams = httpParams.set('size', params.size);
    return this.http.get<{ content: AuditEventLog[]; totalElements: number; totalPages: number }>(
      `${this.baseUrl}/hospital/${hospitalId}`,
      { params: httpParams },
    );
  }
}
