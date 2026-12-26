import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import {
  IntegrationHealthRow,
  IntegrationHealthSummary,
  IntegrationHistoryBucket,
  IntegrationProbeResult,
} from './integration-health.model';

const BASE = '/super-admin/integrations';

/**
 * QA R117-P-07: the id goes in the query, never in the path. A partner connector's id holds a slash
 * (« MLLP:application/établissement »), and the server refuses an encoded slash in a path.
 */
function byId(integrationId: string): HttpParams {
  return new HttpParams().set('integrationId', integrationId);
}

@Injectable({ providedIn: 'root' })
export class IntegrationHealthService {
  private readonly http = inject(HttpClient);

  getInventory(): Observable<IntegrationHealthSummary> {
    return this.http.get<IntegrationHealthSummary>(BASE);
  }

  getIntegration(integrationId: string): Observable<IntegrationHealthRow> {
    return this.http.get<IntegrationHealthRow>(`${BASE}/detail`, {
      params: byId(integrationId),
    });
  }

  /**
   * MVP-3b — synchronous connectivity probe. Backend records the
   * outcome through the existing recorder, then returns the result so
   * the UI can paint a status pill without a follow-up GET.
   */
  probe(integrationId: string): Observable<IntegrationProbeResult> {
    return this.http.post<IntegrationProbeResult>(
      `${BASE}/probe`,
      {},
      { params: byId(integrationId) },
    );
  }

  /**
   * MVP-3b — fire-and-forget re-sync. Backend dispatches the work
   * asynchronously and answers 202 with no body (QA D851: the console took
   * that empty body for a failure).
   */
  resync(integrationId: string): Observable<void> {
    return this.http.post<void>(`${BASE}/resync`, {}, { params: byId(integrationId) });
  }

  /**
   * MVP-3b — bucketed history for the sparkline drawer. Default window
   * is 24 hours.
   */
  getHistory(integrationId: string, windowHours = 24): Observable<IntegrationHistoryBucket[]> {
    return this.http.get<IntegrationHistoryBucket[]>(`${BASE}/history`, {
      params: byId(integrationId).set('windowHours', String(windowHours)),
    });
  }
}
