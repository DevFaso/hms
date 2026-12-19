import { Injectable, signal } from '@angular/core';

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
  /** The PDF the reader may choose to save; null when there is none. */
  readonly blocked = signal<BlockedPdf | null>(null);

  /** Opens `blob` in a tab; returns whether it opened. Blocked, it offers the save instead. */
  open(blob: Blob, filename: string): boolean {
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
