import { HttpClient, HttpResponse } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { WatchFinding, WatchOverview } from './watch.model';

const BASE = '/super-admin/watch';

@Injectable({ providedIn: 'root' })
export class WatchService {
  private readonly http = inject(HttpClient);

  overview(): Observable<WatchOverview> {
    return this.http.get<WatchOverview>(BASE);
  }

  workbook(): Observable<HttpResponse<Blob>> {
    return this.http.get(`${BASE}/findings.xlsx`, { responseType: 'blob', observe: 'response' });
  }

  /** `pullRequest`: the one that fixed it, null when none did. */
  resolve(id: string, pullRequest: number | null): Observable<WatchFinding> {
    return this.http.post<WatchFinding>(`${BASE}/findings/${encodeURIComponent(id)}/resolve`, {
      pullRequest,
    });
  }
}
