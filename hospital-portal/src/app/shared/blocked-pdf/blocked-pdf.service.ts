import { DestroyRef, Injectable, inject, signal } from '@angular/core';

import { AuthService } from '../../auth/auth.service';
import { DocumentContextService } from '../../core/document-context.service';

import { openBlob, saveBlob } from '../download-file';

/** A PDF whose tab the browser blocked, waiting for the reader to choose to save it. */
export interface BlockedPdf {
  readonly blob: Blob;
  readonly filename: string;
}

/**
 * Opens a PDF (a prescription, a label, a patient's imaging report) in a new
 * tab to read or print. A browser may block a tab opened once the document
 * has arrived rather than on the click (Safari's pop-up blocker does). The PDF
 * used to be saved to the downloads then, unasked: on a shared workstation the
 * patient's document stayed on disk after the session ended. Now nothing is
 * saved until the reader presses "Télécharger le PDF" in the offer the
 * root component shows (blocked-pdf-offer.component.ts), or dismisses it.
 */
@Injectable({ providedIn: 'root' })
export class BlockedPdfService {
  private readonly auth = inject(AuthService, { optional: true });

  /** The PDF the reader may choose to save; null when there is none. */
  readonly blocked = signal<BlockedPdf | null>(null);

  /**
   * Set by a sign-out, cleared by the next sign-in. A PDF still on its way when
   * the session ended arrives to nobody: it is neither opened nor offered.
   */
  private ended = false;

  constructor() {
    // Review of #1729: the offer lives outside the router outlet, in this root
    // service; a sign-out lets the document go, so the next person at a shared
    // workstation is never offered the previous patient's PDF on the login page.
    const subscription = this.auth?.identityEnded$?.subscribe(() => {
      this.ended = true;
      this.blocked.set(null);
    });
    // Review of #1729: the offer belongs to the page, patient and hospital it was asked from. Moving to another
    // patient's chart, or another hospital, lets it go: patient A's wristband is never offered on patient B's chart.
    const pageChange = inject(DocumentContextService, {
      optional: true,
    })?.contextChanged$.subscribe(() => this.blocked.set(null));
    inject(DestroyRef).onDestroy(() => {
      subscription?.unsubscribe();
      pageChange?.unsubscribe();
    });
  }

  /** Opens `blob` in a tab; returns whether it opened. Blocked, it offers the save instead. */
  open(blob: Blob, filename: string): boolean {
    if (this.ended) {
      if (!this.auth?.currentProfile()) return false;
      this.ended = false;
    }
    const opened = openBlob(blob);
    this.blocked.set(opened ? null : { blob, filename });
    return opened;
  }

  /** The reader's explicit choice: saves the blocked PDF under its name. */
  download(): void {
    const pdf = this.blocked();
    if (!pdf) return;
    saveBlob(pdf.blob, pdf.filename);
    this.blocked.set(null);
  }

  /** Dismissed: nothing is saved, and the document is let go. */
  dismiss(): void {
    this.blocked.set(null);
  }
}
