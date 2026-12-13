import { Injectable, signal } from '@angular/core';

/** The response header a patient search describes itself in. */
export const PATIENT_SEARCH_HEADER = 'X-Patient-Search';

/** Whether a request is one of the patient searches that send the header. */
export function isPatientSearchUrl(url: string): boolean {
  const path = url.split('?')[0];
  return /\/patients\/(?:search|term-search)$/.test(path);
}

/**
 * What the last patient search said about itself (`X-Patient-Search`):
 * - `wordStart`: the server matches a name by the start of its words, and a
 *   phone number or an e-mail address whole. The search boxes then show the
 *   help text that says so.
 * - `refine`: more patients matched than the server reads. The search box asks
 *   for a more precise search.
 *
 * Fed by `patientSearchNoticeInterceptor`. With no header (the server compares
 * the values as it always did) both stay off and nothing is shown.
 */
@Injectable({ providedIn: 'root' })
export class PatientSearchNoticeService {
  readonly wordStart = signal(false);
  readonly refine = signal(false);

  /** Records the header of a patient search's response (null: no header). */
  note(header: string | null): void {
    this.wordStart.set(header === 'WORD_START' || header === 'WORD_START_REFINE');
    this.refine.set(header === 'WORD_START_REFINE');
  }
}
