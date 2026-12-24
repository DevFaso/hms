import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { MobileMoneyOperator } from '../shared/mobile-money-operator';
import { ApiResponse, InventoryItemResponse } from './pharmacy.service';
import { BillingDeferralKind } from './billing-deferral.service';

/* QA r65 D2673–D2676: pharmacy money and stock (reconciliation, refunds, pack size, payment status). */

/**
 * QA D4181 (r81): `NO_CHARGE` is a fill of an item the pharmacy documented as free of charge; `NOT_PRICED` is a
 * fill of an item with neither a selling price nor such a reason, which the server refuses to hand over.
 */
export type DispensePaymentState =
  'NO_CHARGE' | 'NOT_PRICED' | 'PAID' | 'COVERED' | 'DEFERRED' | 'UNPAID';

/** QA D2675: what a fill costs and how it is settled. */
export interface DispensePaymentStatus {
  dispenseId: string;
  quantity: number;
  unit?: string | null;
  charge: number;
  paid: number;
  claimed: number;
  due: number;
  status: DispensePaymentState;
  billingDeferredReason?: string | null;
  billingDeferredAt?: string | null;
  /** Policy rule 6: an inpatient item; what is due goes on the account of the open stay. */
  onOpenStay?: boolean;
  /**
   * QA D2931 (r66): why a claim sent for this fill does not cover it for the reader, when money is
   * still due: they alone stand behind it, or no money desk has confirmed it yet.
   */
  claimCoverGap?: 'OWN_VOUCHER' | 'NO_VOUCHER' | null;
  /** QA D4181: PRICED, FREE or UNPRICED at the dispensing pharmacy. */
  priceStanding?: 'PRICED' | 'FREE' | 'UNPRICED' | null;
  /** QA D4181: on a free fill, the reason the pharmacy recorded on its inventory item. */
  freeOfChargeReason?: string | null;
  /**
   * QA D4753 (r82): the insurer's share by the claim's rule (a live claim, a cover, or the patient's
   * plan), known before any claim exists; 0 when no plan covers the fill.
   */
  insurerShare?: number | null;
  /** QA D4753: what the patient pays of the charge. */
  patientShare?: number | null;
  /** QA D4753: the patient's share less what was paid. */
  patientDue?: number | null;
  /** QA R97-15: the insurer owes its share and no claim asks for it yet; the counter can create it. */
  insurerClaimMissing?: boolean;
  /** QA R97-15: what a claim created from the counter names. */
  patientId?: string | null;
  hospitalId?: string | null;
}

/** QA D2674: set once, the stock is counted in `unit`, `unitsPerPack` to a pack. */
export interface PackSizeRequest {
  unitsPerPack: number;
  unit: string;
  packUnit?: string;
  reason: string;
  /** QA D3400: true when the stock is already counted in `unit` (nothing is multiplied). */
  alreadyInUnits?: boolean;
}

export type PharmacyRefundStatus = 'REQUESTED' | 'APPROVED' | 'REJECTED' | 'PAID' | 'CANCELLED';

export interface PharmacyRefund {
  id: string;
  pharmacyId: string;
  returnTransactionId: string;
  saleId?: string | null;
  dispenseId?: string | null;
  medicationName?: string | null;
  quantity: number;
  amount: number;
  method: 'CASH' | 'MOBILE_MONEY';
  mobileMoneyOperator?: MobileMoneyOperator | null;
  reference?: string | null;
  reason: string;
  /** The listed reason; absent on a refund asked before the list existed. */
  reasonCode?: string | null;
  /** Above the hospital's threshold: only a hospital administrator approves it. */
  needsAdministrator?: boolean;
  status: PharmacyRefundStatus;
  requestedBy: string;
  requestedByName?: string | null;
  requestedAt: string;
  decidedAt?: string | null;
  decisionReason?: string | null;
  paidAt?: string | null;
  cancelReason?: string | null;
  canDecide: boolean;
}

export interface PharmacyRefundRequest {
  returnTransactionId: string;
  reasonCode: string;
  reason: string;
  method?: 'CASH' | 'MOBILE_MONEY';
  mobileMoneyOperator?: MobileMoneyOperator;
  reference?: string;
}

export type ReconciliationDifferenceType =
  | 'SALE_STOCK_MISMATCH'
  | 'DISPENSE_STOCK_MISMATCH'
  | 'PRICE_NOT_LIST'
  | 'UNPAID_HANDED_OVER'
  | 'CONTROLLED_BALANCE';

export interface PharmacyReconciliation {
  pharmacyId: string;
  pharmacyName?: string;
  date: string;
  generatedAt: string;
  money: {
    salesCount: number;
    salesTotal: number;
    salesByMethod: Record<string, number>;
    dispensePaymentsCount: number;
    dispensePaymentsTotal: number;
    dispensePaymentsByMethod: Record<string, number>;
    refundsCount: number;
    refundsPaid: number;
    netCollected: number;
    dispenseCharges: number;
    deferredTotal: number;
    /** Policy rule 6: of the « à facturer » total, what left on an urgency override… */
    urgencyOverrideTotal?: number;
    /** …and what went on the account of an open stay. */
    admissionAccountTotal?: number;
    unpaidTotal: number;
  };
  stock: {
    inventoryItemId?: string | null;
    medicationName?: string | null;
    unit?: string | null;
    stockLotId?: string | null;
    lotNumber?: string | null;
    received: number;
    soldRecorded: number;
    soldMoved: number;
    dispensedRecorded: number;
    dispensedMoved: number;
    returned: number;
    adjusted: number;
    transferred: number;
    difference: boolean;
    /** QA R97-35: the stock was converted from this pack to its units during the day. */
    convertedFromUnit?: string | null;
    convertedPerPack?: number | null;
  }[];
  differences: {
    type: ReconciliationDifferenceType;
    medicationName?: string | null;
    lotNumber?: string | null;
    referenceId?: string | null;
    expected?: number | null;
    actual?: number | null;
    amount?: number | null;
  }[];
  controlled: {
    inventoryItemId: string;
    medicationName?: string | null;
    registerBalance: number;
    stockBalance: number;
    matches: boolean;
  }[];
  deferred: {
    dispenseId: string;
    medicationName?: string | null;
    quantity: number;
    due: number;
    reason?: string | null;
    deferredAt?: string | null;
    /** Policy rule 6: the deferral behind the fill; UNAPPROVED when it was marked before the rule. */
    kind?: BillingDeferralKind | 'UNAPPROVED' | null;
    requestedByName?: string | null;
    approvedByName?: string | null;
    handedOverByName?: string | null;
    coverReference?: string | null;
    creditLimit?: number | null;
    /** An urgency override only: whether finance reviewed it. */
    reviewed?: boolean | null;
    /** Review of #1244: who the fill was for (name, MRN at this hospital) and the stay it is charged to. */
    patientName?: string | null;
    patientMrn?: string | null;
    admissionId?: string | null;
  }[];
  /** Review of #1239: every lot over the day, opening + movements against its closing (also in the CSV). */
  lotBalances?: {
    stockLotId: string;
    medicationName?: string | null;
    lotNumber?: string | null;
    opening: number;
    movements: number;
    closing: number;
    matches: boolean;
  }[];
}

@Injectable({ providedIn: 'root' })
export class PharmacyMoneyService {
  private readonly http = inject(HttpClient);

  dispensePaymentStatus(dispenseId: string): Observable<ApiResponse<DispensePaymentStatus>> {
    return this.http.get<ApiResponse<DispensePaymentStatus>>(
      `/pharmacy/dispense/${dispenseId}/payment-status`,
    );
  }

  setPackSize(
    itemId: string,
    body: PackSizeRequest,
  ): Observable<ApiResponse<InventoryItemResponse>> {
    return this.http.put<ApiResponse<InventoryItemResponse>>(
      `/pharmacy/inventory/items/${itemId}/pack-size`,
      body,
    );
  }

  /** QA D2673: the pharmacies a reader may reconcile (an accountant cannot read the registry). */
  reconciliationPharmacies(): Observable<
    ApiResponse<{ pharmacyId: string; pharmacyName: string }[]>
  > {
    return this.http.get<ApiResponse<{ pharmacyId: string; pharmacyName: string }[]>>(
      '/pharmacy/reconciliation/pharmacies',
    );
  }

  reconciliation(
    pharmacyId: string,
    date: string,
  ): Observable<ApiResponse<PharmacyReconciliation>> {
    const params = new HttpParams().set('pharmacyId', pharmacyId).set('date', date);
    return this.http.get<ApiResponse<PharmacyReconciliation>>('/pharmacy/reconciliation', {
      params,
    });
  }

  reconciliationExport(pharmacyId: string, date: string): Observable<Blob> {
    const params = new HttpParams().set('pharmacyId', pharmacyId).set('date', date);
    return this.http.get('/pharmacy/reconciliation/export', { params, responseType: 'blob' });
  }

  refunds(statuses: PharmacyRefundStatus[] = []): Observable<ApiResponse<PharmacyRefund[]>> {
    let params = new HttpParams();
    for (const s of statuses) params = params.append('status', s);
    return this.http.get<ApiResponse<PharmacyRefund[]>>('/pharmacy/refunds', { params });
  }

  /** QA r117: what the refund of a return would be asked for, read before the request (0: nothing to give back). */
  proposedRefund(returnTransactionId: string): Observable<ApiResponse<number>> {
    const params = new HttpParams().set('returnTransactionId', returnTransactionId);
    return this.http.get<ApiResponse<number>>('/pharmacy/refunds/proposed', { params });
  }

  requestRefund(body: PharmacyRefundRequest): Observable<ApiResponse<PharmacyRefund>> {
    return this.http.post<ApiResponse<PharmacyRefund>>('/pharmacy/refunds', body);
  }

  approveRefund(id: string): Observable<ApiResponse<PharmacyRefund>> {
    return this.http.post<ApiResponse<PharmacyRefund>>(`/pharmacy/refunds/${id}/approve`, {});
  }

  rejectRefund(id: string, reason: string): Observable<ApiResponse<PharmacyRefund>> {
    return this.http.post<ApiResponse<PharmacyRefund>>(`/pharmacy/refunds/${id}/reject`, {
      reason,
    });
  }

  payRefund(
    id: string,
    body: { reference?: string; mobileMoneyOperator?: MobileMoneyOperator } = {},
  ): Observable<ApiResponse<PharmacyRefund>> {
    return this.http.post<ApiResponse<PharmacyRefund>>(`/pharmacy/refunds/${id}/pay`, body);
  }

  cancelRefund(id: string, reason: string): Observable<ApiResponse<PharmacyRefund>> {
    return this.http.post<ApiResponse<PharmacyRefund>>(`/pharmacy/refunds/${id}/cancel`, {
      reason,
    });
  }
}
