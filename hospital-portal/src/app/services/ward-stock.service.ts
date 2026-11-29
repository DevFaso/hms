import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';

/** QA D2681: a ward store of the nurse's hospital (« Pharmacie d'hospitalisation »). */
export interface WardStore {
  id: string;
  name: string;
}

/** QA D2681: one medicine on a ward store's shelf. */
export interface WardStockItem {
  inventoryItemId: string;
  medicationName?: string | null;
  strength?: string | null;
  form?: string | null;
  unit?: string | null;
  quantityOnHand: number;
  /** A controlled medicine is never taken from the ward store: it is witnessed at the pharmacy. */
  controlled: boolean;
}

export interface WardDrawRequest {
  inventoryItemId: string;
  quantity: number;
  reason: string;
}

export interface WardDrawResult {
  inventoryItemId: string;
  medicationName?: string | null;
  unit?: string | null;
  quantity: number;
  quantityOnHand: number;
  lots: { lotNumber?: string | null; expiryDate?: string | null; quantity: number }[];
}

/** QA D2681 (r65 to r82): the nurse reads the ward store and records what the ward takes off it. */
@Injectable({ providedIn: 'root' })
export class WardStockService {
  private readonly http = inject(HttpClient);

  stores(): Observable<WardStore[]> {
    return this.http.get<WardStore[]>('/pharmacy/ward-stock/stores');
  }

  items(storeId: string): Observable<WardStockItem[]> {
    return this.http.get<WardStockItem[]>(`/pharmacy/ward-stock/stores/${storeId}/items`);
  }

  draw(storeId: string, body: WardDrawRequest): Observable<WardDrawResult> {
    return this.http.post<WardDrawResult>(`/pharmacy/ward-stock/stores/${storeId}/draws`, body);
  }
}
