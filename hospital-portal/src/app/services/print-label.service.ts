import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { openBlob } from '../shared/download-file';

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
   */
  openForPrint(blob: Blob, filename = 'etiquette.pdf'): void {
    openBlob(blob, filename);
  }
}
