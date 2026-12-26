import { Injectable, inject } from '@angular/core';
import { SessionEndService } from '../core/session-end.service';

/** A dispensing page that can take over the queue claim of a row it is working on. */
export interface QueueClaimPage {
  /** Takes the claim on the row when the page holds or is claiming that row; false when it does not. */
  acceptQueueClaim(rowId: string): boolean;
}

/**
 * S1750-12: the dispensing page now on screen, for a page already left.
 *
 * The server holds one claim per prescription and holder. A claim answer that reaches a page the user
 * has left used to release that claim at once, although the page opened since may have renewed it.
 * The page left offers it here first and releases it only when nobody takes it.
 *
 * Only the current page is kept, never a record per identity, hospital and row. A claim answer ends
 * with the identity that asked for it (`untilIdentityEnds`), so nothing is offered to the next one;
 * and a row is a prescription, which belongs to one hospital.
 */
@Injectable({ providedIn: 'root' })
export class QueueClaimCoordinatorService {
  private current: QueueClaimPage | null = null;

  constructor() {
    // The page shows a patient's order: this root service lets it go with the identity it was shown to.
    inject(SessionEndService).identityEnded$.subscribe(() => (this.current = null));
  }

  pageOpened(page: QueueClaimPage): void {
    this.current = page;
  }

  /** A page left after the next one opened does not remove that one. */
  pageLeft(page: QueueClaimPage): void {
    if (this.current === page) this.current = null;
  }

  /** Whether the page now on screen took the claim; when false, the caller releases it. */
  offer(rowId: string): boolean {
    return this.current?.acceptQueueClaim(rowId) ?? false;
  }
}
