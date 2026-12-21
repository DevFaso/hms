import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, defer, tap } from 'rxjs';

import { BlockedPdfService } from '../shared/blocked-pdf/blocked-pdf.service';

/**
 * The name a printable PDF is saved under when the browser blocks its tab:
 * what it is, and the first characters of its record's id to tell two apart
 * (`ordonnance-1a2b3c4d.pdf`). Never a patient's name: the downloads folder
 * of a shared desk computer is not private.
 */
export function printFileName(
  kind: 'ordonnance' | 'bracelet' | 'etiquette-prelevement' | 'etiquette-lot' | 'imagerie',
  id: string,
): string {
  const short = id.replace(/[^A-Za-z0-9]/g, '').slice(0, 8);
  return short ? `${kind}-${short}.pdf` : `${kind}.pdf`;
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
  printPdf(request: Observable<Blob>, filename: string): Observable<Blob> {
    return defer(() => {
      const ticket = this.pdf.begin();
      return request.pipe(tap((blob) => this.pdf.open(blob, filename, ticket)));
    });
  }
}
