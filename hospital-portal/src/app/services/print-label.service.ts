import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { EMPTY, Observable, defer, tap } from 'rxjs';

import { BlockedPdfService } from '../shared/blocked-pdf/blocked-pdf.service';

/**
 * The name a printable PDF is saved under when the browser blocks its tab, and
 * which the offer shows: what it is, and its record's identifier in full
 * (`etiquette-prelevement-LAB20261221-0042.pdf`). Never a patient's name: the
 * downloads folder of a shared desk computer is not private.
 *
 * Review of #1743 (gpt-6.2-astra): the first eight characters used to stand
 * for the record, and two specimens whose ids start alike (`specimen-a1`,
 * `specimen-a2`) were offered and saved under one name. The whole identifier
 * tells any two apart.
 */
export function printFileName(
  kind: 'ordonnance' | 'bracelet' | 'etiquette-prelevement' | 'etiquette-lot' | 'imagerie',
  id: string,
): string {
  const whole = id
    .replace(/[^A-Za-z0-9-]/g, '')
    .replace(/^-+|-+$/g, '')
    .slice(0, 64);
  return whole ? `${kind}-${whole}.pdf` : `${kind}.pdf`;
}

/** Which request a printed PDF answers ({@link PrintLabelService.reserve}). */
export interface PrintTicket {
  readonly value: number;
}

/**
 * Wristband + specimen label PDFs (P3 #23b). Fetched as authenticated
 * blobs (the billing getInvoicePdf pattern) and opened in a viewer tab
 * for printing — the wristband QR encodes the bare patient UUID, the
 * eMAR five-rights scan contract.
 */
@Injectable({ providedIn: 'root' })
export class PrintLabelService {
  private readonly http = inject(HttpClient);
  private readonly pdf = inject(BlockedPdfService);

  getWristbandPdf(patientId: string): Observable<Blob> {
    return this.http.get(`/patients/${patientId}/wristband.pdf`, { responseType: 'blob' });
  }

  getSpecimenLabelPdf(specimenId: string): Observable<Blob> {
    return this.http.get(`/lab-specimens/${specimenId}/label.pdf`, { responseType: 'blob' });
  }

  /**
   * Reads a PDF and opens it in a new tab for printing. The PDF arrives after the click, and a
   * browser may block a tab opened that late (Safari does): the reader is then offered to save
   * it ("Télécharger le PDF"), and nothing is written to disk unless they accept
   * (shared/blocked-pdf/blocked-pdf.service.ts).
   *
   * Review of #1729: the save is keyed to the document it was asked for. Asking lets the
   * previous offer go at once, and the answer is opened or offered only while it is still the
   * latest one asked for, under `filename` ({@link printFileName}), which the offer shows.
   * `scripts/lib/print-file-name.test.mjs` fails the build for a call that does not name it,
   * and `scripts/lib/print-keyed.test.mjs` for a PDF opened any other way.
   */
  printPdf(request: Observable<Blob>, filename: string, ticket?: PrintTicket): Observable<Blob> {
    return defer(() => {
      const taken = ticket ?? this.reserve();
      // Review of #1745: a ticket spent since it was reserved (the reader moved to another order
      // while the decision was recorded) asks for nothing: the document is not even read.
      if (!this.pdf.isCurrent(taken.value)) return EMPTY;
      return request.pipe(tap((blob) => this.pdf.open(blob, filename, taken.value)));
    });
  }

  /**
   * Review of #1743: the reader's click asks for a document, or chooses something that replaces
   * the one asked for (another picture). Call it at the click, never in an answer's callback: the
   * previous offer goes at once, and any document still on its way is dropped. A print that takes
   * several requests (record the decision, then read the copy) takes its ticket here, at the click,
   * and gives it to {@link printPdf}.
   */
  reserve(): PrintTicket {
    return { value: this.pdf.begin() };
  }

  /**
   * Review of #1745: whether `ticket` is still the reader's latest choice. An answer that is not a
   * PDF (a picture drawn in the page's own viewer) asks this before it is shown, so an earlier
   * selection answering last never replaces the latest one.
   */
  isCurrent(ticket: PrintTicket): boolean {
    return this.pdf.isCurrent(ticket.value);
  }
}
