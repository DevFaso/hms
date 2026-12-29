import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, map } from 'rxjs';

export type RefillStatus =
  'REQUESTED' | 'PAUSED' | 'APPROVED' | 'DENIED' | 'DISPENSED' | 'CANCELLED';

/**
 * QA R117 RT-K: the original order of an open request, for the prescriber who decides it. The server
 * sends it to a prescriber's queue only (never to the pharmacy's view, never on a decided request).
 */
export interface RenewalOrderContext {
  dosage?: string | null;
  doseUnit?: string | null;
  route?: string | null;
  frequency?: string | null;
  duration?: string | null;
  quantity?: number | null;
  quantityUnit?: string | null;
  instructions?: string | null;
  /** When the order was signed (written, for an order with no signature time). */
  prescribedAt?: string | null;
  /** The last fill handed over; null when none is known. */
  lastDispensedAt?: string | null;
  refillsAllowed?: number | null;
  refillsUsed?: number | null;
  /** Other running orders of the same medicine the patient has at this hospital. */
  otherActiveOrders?: number | null;
}

export interface RefillRequest {
  id: string;
  prescriptionId: string;
  medicationName: string | null;
  patientId: string;
  /**
   * QA D1276 (round 27): who the refill is for, resolved by the server for the
   * caller's hospital (fix/r27-backend adds it to MedicationRefillResponseDTO).
   * Three "Paracétamol" cards could not be told apart.
   */
  patientName?: string | null;
  /** The patient's MRN at the caller's hospital. */
  patientMrn?: string | null;
  status: RefillStatus;
  preferredPharmacy: string | null;
  notes: string | null;
  providerNotes: string | null;
  requestedAt: string | null;
  updatedAt: string | null;
  /** Policy rule 1 (QA D2308): the pharmacist's flags for the prescriber, or the reason of a refusal. */
  pharmacistNote?: string | null;
  pharmacistReviewedAt?: string | null;
  /** On what authority the request was decided. */
  decisionBasis?: 'PRESCRIBER_DECISION' | 'ORIGINAL_PRESCRIPTION' | 'PHARMACIST_REFUSAL' | null;
  /** A refill the prescriber already wrote is still unused: the pharmacy may release it. */
  writtenRefillLeft?: boolean;
  /** The server answered a pharmacist: the card shows the pharmacy's steps, never a decision. */
  pharmacyView?: boolean;
  /** QA R117 RT-K: the original order, on a prescriber's open request. */
  order?: RenewalOrderContext | null;
}

export interface RefillDecisionRequest {
  providerNotes?: string;
  /**
   * QA R117 RT-K: the token of the decision-support findings the approval was shown (the server answers
   * a first approval with them); sent back so the approval passes only on those very findings.
   */
  checksToken?: string;
  /** The clinical reason a critical finding is approved with; kept on the order. */
  checksReason?: string;
}

interface ApiWrapper<T> {
  data: T;
  errors?: unknown;
}

interface PageEnvelope<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
  size: number;
  number: number;
}

/**
 * Wraps the {@code /api/refills} provider-facing endpoints used by the
 * doctor's refill-approval queue. Pairs with {@link PatientPortalService}
 * which exposes the patient-facing flow.
 */
@Injectable({ providedIn: 'root' })
export class RefillApprovalService {
  private readonly http = inject(HttpClient);
  private readonly base = '/refills';

  list(status?: RefillStatus, page = 0, size = 20): Observable<PageEnvelope<RefillRequest>> {
    let params = new HttpParams().set('page', page).set('size', size);
    if (status) params = params.set('status', status);
    return this.http
      .get<ApiWrapper<PageEnvelope<RefillRequest>>>(this.base, { params })
      .pipe(map((r) => r.data));
  }

  pendingCount(): Observable<number> {
    return this.http.get<ApiWrapper<{ pendingCount: number }>>(`${this.base}/pending-count`).pipe(
      // No catchError (Rex F5 on #1940): a count that could not be read is not zero.
      map((r) => r.data?.pendingCount ?? 0),
    );
  }

  approve(refillId: string, decision: RefillDecisionRequest = {}): Observable<RefillRequest> {
    return this.http
      .put<ApiWrapper<RefillRequest>>(`${this.base}/${refillId}/approve`, decision)
      .pipe(map((r) => r.data));
  }

  reject(refillId: string, decision: RefillDecisionRequest = {}): Observable<RefillRequest> {
    return this.http
      .put<ApiWrapper<RefillRequest>>(`${this.base}/${refillId}/reject`, decision)
      .pipe(map((r) => r.data));
  }

  /** Defers a decision. The backend requires `providerNotes` here — it relays them to the patient. */
  pause(
    refillId: string,
    decision: Required<Pick<RefillDecisionRequest, 'providerNotes'>>,
  ): Observable<RefillRequest> {
    return this.http
      .put<ApiWrapper<RefillRequest>>(`${this.base}/${refillId}/pause`, decision)
      .pipe(map((r) => r.data));
  }

  /** Policy rule 1: the pharmacist forwards the request to its prescriber with flags; decides nothing. */
  pharmacistReview(refillId: string, pharmacistNote: string): Observable<RefillRequest> {
    return this.http
      .put<ApiWrapper<RefillRequest>>(`${this.base}/${refillId}/pharmacist-review`, {
        pharmacistNote,
      })
      .pipe(map((r) => r.data));
  }

  /** Policy rule 1: the pharmacist refuses to dispense, with the reason; the prescriber is told. */
  pharmacistRefuse(refillId: string, pharmacistNote: string): Observable<RefillRequest> {
    return this.http
      .put<ApiWrapper<RefillRequest>>(`${this.base}/${refillId}/pharmacist-refuse`, {
        pharmacistNote,
      })
      .pipe(map((r) => r.data));
  }

  /** Policy rule 1: a refill already written on the prescription is released as ordinary dispensing. */
  releaseAsPrescribed(refillId: string): Observable<RefillRequest> {
    return this.http
      .put<ApiWrapper<RefillRequest>>(`${this.base}/${refillId}/release-as-prescribed`, {})
      .pipe(map((r) => r.data));
  }
}
