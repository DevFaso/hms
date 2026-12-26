import type { InventoryItemResponse } from '../services/pharmacy.service';

/** A documented free item requires no sale price. Zero alone is not a free declaration. */
export function needsSalePrice(item: InventoryItemResponse): boolean {
  return !item.freeOfCharge && !(Number(item.unitPrice) > 0);
}
