import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export type UnbilledOrderType = 'PROCEDURE_ORDER' | 'TRANSFUSION' | 'LAB_ORDER' | 'IMAGING_ORDER';
export type SetAsideReason = 'BILLED_BY_HAND' | 'NOT_CHARGED';

/** An order carried out that no invoice names (UnbilledOrderDTO). */
export interface UnbilledOrder {
  type: UnbilledOrderType;
  orderId: string;
  patientId: string;
  patientName?: string | null;
  /** The order's name, in the reader's language. */
  label?: string | null;
  servedAt?: string | null;
}

export type UnbilledCounts = Partial<Record<UnbilledOrderType, number>>;

export interface UnbilledOrderPage {
  content: UnbilledOrder[];
  totalElements: number;
}

/** QA r115: the orders carried out without a visit to bill them (UnbilledOrderController). */
@Injectable({ providedIn: 'root' })
export class UnbilledOrdersService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = '/billing-invoices/unbilled-orders';

  /** How many there are of each kind; a kind with none is absent. */
  counts(): Observable<UnbilledCounts> {
    return this.http.get<UnbilledCounts>(`${this.baseUrl}/counts`);
  }

  page(type: UnbilledOrderType, page: number, size: number): Observable<UnbilledOrderPage> {
    const params = new HttpParams().set('type', type).set('page', page).set('size', size);
    return this.http.get<UnbilledOrderPage>(this.baseUrl, { params });
  }

  bill(order: UnbilledOrder): Observable<{ invoiceId: string }> {
    return this.http.post<{ invoiceId: string }>(
      `${this.baseUrl}/${order.type}/${order.orderId}/bill`,
      null,
    );
  }

  setAside(order: UnbilledOrder, reason: SetAsideReason): Observable<void> {
    return this.http.post<void>(`${this.baseUrl}/${order.type}/${order.orderId}/set-aside`, {
      reason,
    });
  }
}
