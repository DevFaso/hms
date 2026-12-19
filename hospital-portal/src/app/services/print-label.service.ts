import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { openBlob } from '../shared/download-file';

/**
 * The name a printable PDF is saved under when the browser blocks its tab:
 * what it is, and the first characters of its record's id to tell two apart
 * (`ordonnance-1a2b3c4d.pdf`). Never a patient's name: the downloads folder
 * of a shared desk computer is not private.
 */
export function printFileName(
  kind: 'ordonnance' | 'bracelet' | 'etiquette-prelevement' | 'etiquette-lot',
  id: string,
): string {
  const short = id.replace(/[^A-Za-z0-9]/g, '').slice(0, 8);
  return short ? `${kind}-${short}.pdf` : `${kind}.pdf`;
}

/** Saved under this name when a caller says nothing of what it prints (never a wrong kind). */
const UNNAMED_PDF = 'document.pdf';

/**
 * Wristband + specimen label PDFs (P3 #23b). Fetched as authenticated
 * blobs (the billing getInvoicePdf pattern) and opened in a viewer tab
 * for printing — the wristband QR encodes the bare patient UUID, the
 * eMAR five-rights scan contract.
 */
@Injectable({ providedIn: 'root' })
export class PrintLabelService {
  private readonly http = inject(HttpClient);

  getWristbandPdf(patientId: string): Observable<Blob> {
    return this.http.get(`/patients/${patientId}/wristband.pdf`, { responseType: 'blob' });
  }

  getSpecimenLabelPdf(specimenId: string): Observable<Blob> {
    return this.http.get(`/lab-specimens/${specimenId}/label.pdf`, { responseType: 'blob' });
  }

  /**
   * Open a PDF blob in a new tab for printing. The PDF arrives after the click,
   * and a browser may block a tab opened that late (Safari does): it is then
   * saved, to print from the downloads, rather than nothing happening.
   *
   * `filename` names what is printed ({@link printFileName}): a prescription
   * was saved as "etiquette.pdf". `scripts/lib/print-file-name.test.mjs`
   * fails the build for a call that leaves it out.
   */
  openForPrint(blob: Blob, filename: string = UNNAMED_PDF): void {
    openBlob(blob, filename);
  }
}
