import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

/**
 * Morbidity surveillance: which diagnoses were recorded most in a month.
 * Mirrors MorbidityDashboardDTO field-for-field.
 *
 * Aggregate-only — counts per ICD code, never patient rows.
 */

/** NETWORK spans every hospital (unscoped super-admin); HOSPITAL is one facility. */
export type MorbidityScope = 'HOSPITAL' | 'NETWORK';

export interface DiagnosisSlice {
  rowId?: string;
  /** ICD code as recorded; null when the diagnosis was free-text. */
  code: string | null;
  display: string;
  count: number;
  /** QA D4087: the listed disease these codes count as (MALARIA, CHOLERA…); null for any other diagnosis. */
  diseaseKey?: string | null;
  /** QA D4087: every code counted in this row. */
  codes?: string[];
  /** QA D4087: a disease reported immediately (provisional list, SURVEILLANCE_DISEASES). */
  immediatelyNotifiable?: boolean;
}

/** QA D4087: a hospital the caller may narrow the page to (their own only). */
export interface HospitalOption {
  hospitalId: string;
  hospitalName: string;
}

export type MorbidityPeriodType = 'MONTH' | 'WEEK';

export interface HospitalBreakdown {
  hospitalId: string;
  hospitalName: string;
  top: DiagnosisSlice[];
  /** Every diagnosis at this hospital, including those below the chart cut-off. */
  totalRecorded: number;
}

export interface MorbidityDashboard {
  /** The month these counts cover, as yyyy-MM; null for a week. */
  month: string | null;
  /** QA D4087: yyyy-MM or the ISO week yyyy-Www. */
  period?: string;
  periodType?: MorbidityPeriodType;
  /** QA D4087: the hospitals the caller may choose; empty when there is no choice. */
  hospitalOptions?: HospitalOption[];
  scope: MorbidityScope;
  /** Name of the single hospital in scope; null for NETWORK. */
  hospitalName: string | null;
  overall: DiagnosisSlice[];
  /** Empty unless the caller is an unscoped super-admin. */
  byHospital: HospitalBreakdown[];
}

/** One hospital and the visits it received in the period. */
export interface HospitalVisits {
  hospitalCode?: string;
  hospitalId: string;
  hospitalName: string;
  visits: number;
}

/**
 * Visits per hospital for one month or ISO week. Mirrors HospitalVisitsDTO: totals only. One row
 * per hospital for a super-admin in global view, the caller's own hospital alone otherwise.
 */
export interface HospitalVisitsReport {
  period: string;
  periodType: MorbidityPeriodType;
  scope: MorbidityScope;
  /** The sum of the rows. */
  totalVisits: number;
  hospitals: HospitalVisits[];
}

@Injectable({ providedIn: 'root' })
export class MorbidityService {
  private readonly http = inject(HttpClient);
  private readonly base = '/morbidity';

  /**
   * Scope is decided by the backend from the caller's own authorities. QA D4087: `hospitalId`
   * only narrows to one of the caller's own hospitals (the server answers 404 for any other).
   */
  topDiagnoses(
    period: string,
    options: { periodType?: MorbidityPeriodType; hospitalId?: string | null; limit?: number } = {},
  ): Observable<MorbidityDashboard> {
    let params = new HttpParams().set(options.periodType === 'WEEK' ? 'week' : 'month', period);
    if (options.hospitalId) params = params.set('hospitalId', options.hospitalId);
    if (options.limit != null) params = params.set('limit', String(options.limit));
    return this.http.get<MorbidityDashboard>(`${this.base}/top-diagnoses`, { params });
  }

  /**
   * Visits per hospital, totals only. Same scope rule as the diagnoses: the backend decides, and
   * `hospitalId` only narrows to a hospital the caller may read (404 for any other).
   */
  visitsByHospital(
    period: string,
    options: { periodType?: MorbidityPeriodType; hospitalId?: string | null } = {},
  ): Observable<HospitalVisitsReport> {
    let params = new HttpParams().set(options.periodType === 'WEEK' ? 'week' : 'month', period);
    if (options.hospitalId) params = params.set('hospitalId', options.hospitalId);
    return this.http.get<HospitalVisitsReport>(`${this.base}/visits-by-hospital`, { params });
  }
}
