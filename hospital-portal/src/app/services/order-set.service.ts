import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { CdsCard } from '../shared/cds-card/cds-card.model';

/**
 * Order item types recognized by the backend dispatcher
 * ({@code OrderSetItemDispatcher}). MEDICATION/LAB/IMAGING fan out into
 * orders on apply; DIET/ACTIVITY/MONITORING are stored on the admission.
 * Any other value is silently skipped on apply,
 * so the editor must constrain to this list.
 */
export type OrderItemType = 'MEDICATION' | 'LAB' | 'IMAGING' | 'DIET' | 'ACTIVITY' | 'MONITORING';

/**
 * Structured shape for a single item in an order-set template. Persisted as
 * JSONB on the backend (no schema migration required); legacy items written
 * with extra unknown keys round-trip via the index signature.
 *
 * <p>Synonyms enable type-ahead matching against locally-known names
 * (e.g. "Tylenol" → paracetamol). Dose-range fields drive the structured
 * editor that replaced the v0 raw-JSON textarea (gap #19).
 *
 * <p>Name field is type-specific and matches what the backend dispatcher
 * reads: {@code medicationName} for MEDICATION, {@code orderName} for LAB,
 * {@code studyType} for IMAGING, {@code dietType} for DIET, {@code
 * activityLevel} for ACTIVITY, {@code monitoringType} for MONITORING.
 */
export interface OrderSetItem {
  orderType?: string;
  medicationName?: string;
  orderName?: string;
  testName?: string;
  studyType?: string;
  dietType?: string;
  activityLevel?: string;
  monitoringType?: string;
  dose?: string;
  route?: string;
  frequency?: string;
  synonyms?: string[];
  doseRangeMin?: number;
  doseRangeMax?: number;
  doseUnit?: string;
  /** QA round 30: the minimum hours between two doses of an as-needed (PRN) item. */
  prnMinIntervalHours?: number | null;
  /** QA D1378 (round 32): the author's explicit "as needed (PRN)" tick on a medication item. */
  asNeeded?: boolean;
  /** QA D1419: the author confirmed a wording the MAR cannot schedule (`orderItems[i].frequencyConfirmed`). */
  frequencyConfirmed?: boolean;
  /**
   * QA D1396: the quantity to hand over per fill and what it counts. Required at
   * save for a drug the hospital's catalogue marks controlled (the server names
   * the item on `orderItems[i].quantity`).
   */
  quantity?: number | null;
  /** QA D1396: the exact catalogue item, when several carry this name. */
  medicationCatalogItemId?: string | null;
  quantityUnit?: string | null;
  notes?: string;
  [key: string]: unknown;
}

export interface OrderSetSummary {
  id: string;
  name: string;
  description?: string | null;
  admissionType: string;
  departmentId?: string | null;
  departmentName?: string | null;
  hospitalId: string;
  hospitalName?: string | null;
  orderItems: OrderSetItem[];
  clinicalGuidelines?: string | null;
  active: boolean;
  version: number;
  createdById?: string | null;
  createdByName?: string | null;
  lastModifiedById?: string | null;
  lastModifiedByName?: string | null;
  createdAt?: string | null;
  updatedAt?: string | null;
  deactivatedAt?: string | null;
  deactivationReason?: string | null;
  orderCount: number;
}

export interface OrderSetRequest {
  name: string;
  description?: string | null;
  admissionType: string;
  departmentId?: string | null;
  hospitalId: string;
  orderItems: OrderSetItem[];
  clinicalGuidelines?: string | null;
  active?: boolean;
  createdByStaffId: string;
}

export interface ApplyOrderSetRequest {
  encounterId: string;
  orderingStaffId: string;
  forceOverride?: boolean;
  /** Round 18: required with forceOverride when a critical alert is passed. */
  overrideReason?: string;
}

export interface AppliedOrderSetSummary {
  orderSetId: string;
  orderSetName: string;
  orderSetVersion: number;
  admissionId: string;
  encounterId: string;
  prescriptionIds: string[];
  labOrderIds: string[];
  imagingOrderIds: string[];
  instructionCount?: number;
  skippedItemCount: number;
  cdsAdvisories: CdsCard[];
}

interface PageEnvelope<T> {
  content: T[];
  totalElements: number;
  number: number;
  size: number;
}

/**
 * Wraps the {@code /api/order-sets} REST endpoints. The auth interceptor
 * prepends {@code /api}, so the resolved paths are
 * {@code /api/order-sets/...}.
 */
@Injectable({ providedIn: 'root' })
export class OrderSetService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = '/order-sets';

  list(
    hospitalId: string,
    search?: string,
    page = 0,
    size = 20,
  ): Observable<PageEnvelope<OrderSetSummary>> {
    let params = new HttpParams().set('hospitalId', hospitalId).set('page', page).set('size', size);
    if (search && search.trim()) params = params.set('search', search.trim());
    return this.http.get<PageEnvelope<OrderSetSummary>>(this.baseUrl, { params });
  }

  getById(id: string): Observable<OrderSetSummary> {
    return this.http.get<OrderSetSummary>(`${this.baseUrl}/${id}`);
  }

  versions(id: string): Observable<OrderSetSummary[]> {
    return this.http.get<OrderSetSummary[]>(`${this.baseUrl}/${id}/versions`);
  }

  create(request: OrderSetRequest): Observable<OrderSetSummary> {
    return this.http.post<OrderSetSummary>(this.baseUrl, request);
  }

  update(id: string, request: OrderSetRequest): Observable<OrderSetSummary> {
    return this.http.put<OrderSetSummary>(`${this.baseUrl}/${id}`, request);
  }

  deactivate(id: string, reason: string, actingStaffId: string): Observable<OrderSetSummary> {
    const params = new HttpParams().set('reason', reason).set('actingStaffId', actingStaffId);
    return this.http.delete<OrderSetSummary>(`${this.baseUrl}/${id}`, { params });
  }

  apply(
    orderSetId: string,
    admissionId: string,
    request: ApplyOrderSetRequest,
  ): Observable<AppliedOrderSetSummary> {
    return this.http.post<AppliedOrderSetSummary>(
      `${this.baseUrl}/${orderSetId}/apply/${admissionId}`,
      request,
    );
  }
}

/** QA D1439: the orders an apply created, counted the same on the panel and in the toast. */
export function appliedOrderCount(summary: AppliedOrderSetSummary): number {
  return (
    summary.prescriptionIds.length +
    summary.labOrderIds.length +
    summary.imagingOrderIds.length +
    (summary.instructionCount ?? 0)
  );
}

/** QA D1439: the sentence that says so, singular for one. */
export function appliedResultKey(count: number): string {
  return count === 1 ? 'ORDER_SETS.APPLIED_RESULT_ONE' : 'ORDER_SETS.APPLIED_RESULT';
}
