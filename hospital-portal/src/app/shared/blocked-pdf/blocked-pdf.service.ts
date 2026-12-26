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

  /**
   * Which request the arriving PDF must answer. Each document asked for takes the next ticket
   * ({@link begin}); a PDF whose ticket is not the latest is the answer to a request the reader
   * has since replaced (specimen A's label while B's is asked for) and is neither opened nor
   * offered.
   */
  private ticket = 0;

  constructor() {
    // Review of #1729: the offer lives outside the router outlet, in this root
    // service; a sign-out lets the document go, so the next person at a shared
    // workstation is never offered the previous patient's PDF on the login page.
    const subscription = this.auth?.identityEnded$?.subscribe(() => {
      this.ended = true;
      this.letGo();
    });
    // Review of #1729: the offer belongs to the page, patient and hospital it was asked from. Moving to another
    // patient's chart, or another hospital, lets it go: patient A's wristband is never offered on patient B's chart.
    const pageChange = inject(DocumentContextService, {
      optional: true,
    })?.contextChanged$.subscribe(() => this.letGo());
    inject(DestroyRef).onDestroy(() => {
      subscription?.unsubscribe();
      pageChange?.unsubscribe();
    });
  }

  /**
   * The reader asks for a document. The offer of the previous one is let go now, not when the
   * new one arrives: while specimen B's label loads, « Télécharger le PDF » never saves specimen
   * A's. Returns the ticket {@link open} must be given with the document that answers it.
   */
  begin(): number {
    this.blocked.set(null);
    return ++this.ticket;
  }

  /**
   * Review of #1745: whether `ticket` is still the request the reader is waiting for. A print that
   * takes several requests asks before reading its document, so a copy reserved for order A is not
   * even asked for once the reader has moved to order B.
   */
  isCurrent(ticket: number): boolean {
    return ticket === this.ticket;
  }

  /**
   * Another page, patient, order or hospital, or the end of the session: the offer goes, and every
   * ticket already taken, including one reserved for a document not yet asked for, is spent.
   */
  private letGo(): void {
    this.blocked.set(null);
    this.ticket++;
  }

  /**
   * Opens `blob`, the answer to the request that took `ticket`, in a tab; returns whether it
   * opened. Blocked, it offers the save instead, under `filename`, which the offer names. An
   * answer to a request since replaced is dropped.
   */
  open(blob: Blob, filename: string, ticket: number): boolean {
    if (ticket !== this.ticket) return false;
    if (this.ended) {
      if (!this.auth?.currentProfile()) return false;
      this.ended = false;
    }
    const opened = openBlob(blob);
    this.blocked.set(opened ? null : { blob, filename });
    return opened;
  }

  /**
   * The reader's explicit choice: saves the blocked PDF under its name. Review of #1743: the
   * button saves the offer it was drawn for, `offer`, and only while that offer is still the
   * current one: a click on a button still naming specimen A never saves B's label that replaced
   * it before the view caught up.
   */
  download(offer: BlockedPdf): void {
    const pdf = this.blocked();
    if (!pdf || pdf !== offer) return;
    saveBlob(pdf.blob, pdf.filename);
    this.blocked.set(null);
  }

  /** Dismissed: nothing is saved, and `offer` is let go (a newer offer stays). */
  dismiss(offer: BlockedPdf): void {
    if (this.blocked() === offer) this.blocked.set(null);
  }
}
