import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, map, of, throwError } from 'rxjs';

export type KeyRingFamily = 'FIELD' | 'TOTP';

/** One ring: key ids and column names only, never key material or a stored value. */
export interface FamilyUsage {
  activeKeyId: string | null;
  configuredKeyIds: string[];
  referencedKeyIds: string[];
  missingKeyIds: string[];
  staleKeyIds: string[];
  columnsScanned: number;
  columnsNotScanned: string[];
}

export interface KeyUsageReport {
  scannedAt: string;
  families: Partial<Record<KeyRingFamily, FamilyUsage>>;
  unsupportedMappings: string[];
}

export type ReEncryptOutcome = 'COMPLETE' | 'PARTIAL' | 'INCOMPLETE' | 'ALREADY_RUNNING';

export interface ReEncryptColumnResult {
  column: string;
  examined: number;
  reEncrypted: number;
  changedMeanwhile: number;
  missingKey: number;
  unreadable: number;
  failed: boolean;
}

export interface ReEncryptionReport {
  outcome: ReEncryptOutcome;
  activeKeyIds: Partial<Record<KeyRingFamily, string>>;
  examined: number;
  reEncrypted: number;
  changedMeanwhile: number;
  missingKey: number;
  unreadable: number;
  moreRemaining: boolean;
  columns: ReEncryptColumnResult[];
}

export const KEY_RING_MAX_ROWS_DEFAULT = 5000;
export const KEY_RING_MAX_ROWS_LIMIT = 100000;

/** Super-admin key ring endpoints (docs/runbooks/key-rotation.md). */
@Injectable({ providedIn: 'root' })
export class KeyRingService {
  private readonly http = inject(HttpClient);

  /** Runs a scan of every encrypted table on the server: call it on demand only. */
  usage(): Observable<KeyUsageReport> {
    return this.http.get<KeyUsageReport>('/super-admin/encryption-keys/usage');
  }

  /**
   * One bounded re-encryption run. The server answers 409 with an ALREADY_RUNNING report when
   * another run is in progress; that is an outcome here, not an error.
   */
  reEncrypt(maxRows: number): Observable<ReEncryptionReport> {
    const params = new HttpParams().set('maxRows', String(maxRows));
    return this.http
      .post<ReEncryptionReport>('/super-admin/encryption-keys/re-encrypt', null, { params })
      .pipe(
        map((report) => report),
        catchError((err: unknown) => {
          if (err instanceof HttpErrorResponse && err.status === 409) {
            return of<ReEncryptionReport>({
              outcome: 'ALREADY_RUNNING',
              activeKeyIds: {},
              examined: 0,
              reEncrypted: 0,
              changedMeanwhile: 0,
              missingKey: 0,
              unreadable: 0,
              moreRemaining: false,
              columns: [],
            });
          }
          return throwError(() => err);
        }),
      );
  }
}
