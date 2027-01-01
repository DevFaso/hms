import { Pipe, PipeTransform } from '@angular/core';

import { shownInvoiceStatus } from '../invoice-tone';

/** QA r129 B-07: the status an invoice is shown with (`shownInvoiceStatus`), for `enumLabel`. */
@Pipe({ name: 'shownInvoiceStatus', standalone: true })
export class ShownInvoiceStatusPipe implements PipeTransform {
  transform(
    inv: { status?: string | null; fullyCredited?: boolean | null } | null | undefined,
  ): string {
    return shownInvoiceStatus(inv);
  }
}
