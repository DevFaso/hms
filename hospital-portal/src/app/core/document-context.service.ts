import { Injectable, inject } from '@angular/core';
import { toObservable } from '@angular/core/rxjs-interop';
import { NavigationStart, Router } from '@angular/router';
import { Observable, Subject, distinctUntilChanged, filter, map, merge, share, skip } from 'rxjs';

import { RoleContextService } from './role-context.service';
import { SessionEndService } from './session-end.service';

/** The path of a URL, without query string or fragment: a tab or a filter change is the same page. */
export function pagePath(url: string): string {
  return url.split(/[?#]/, 1)[0];
}

/**
 * Review of #1729: the query parameters that name whose record, or which record,
 * a page shows. A change of one is another subject on the same path
 * (/prescriptions?patientId=A to ?patientId=B); a change of any other parameter
 * (?tab=, ?page=, a filter) is the same subject.
 */
export const SUBJECT_QUERY_KEYS: readonly string[] = [
  'patientId',
  'encounterId',
  'admissionId',
  'order',
  'orderId',
  'specimenId',
  'resultId',
  'culture',
  'invoiceId',
  'prescriptionId',
  'hospitalId',
];

/** The subject a URL names: its path and its subject query parameters, in a fixed order. */
export function pageSubject(url: string): string {
  const query = /\?([^#]*)/.exec(url)?.[1] ?? '';
  const params = new URLSearchParams(query);
  const named = SUBJECT_QUERY_KEYS.map((key) => `${key}=${params.getAll(key).join(',')}`);
  return `${pagePath(url)}?${named.join('&')}`;
}

/**
 * Review of #1729: a document (a wristband, a prescription, an imaging report)
 * belongs to the patient and the hospital on screen when it was asked for.
 * This stream fires when that is no longer true:
 * - the person changed (sign-out, support session start or stop: identityEnded$);
 * - the page changed to another path (patient A's chart to patient B's), or to
 *   another subject on the same path (?patientId=A to ?patientId=B:
 *   SUBJECT_QUERY_KEYS), not a tab or a filter on the same page;
 * - the page switched subject without navigating (a specimen dialog opened for
 *   another order, a search that names another patient): the page calls
 *   subjectChanged() (guard: scripts/lib/document-subject.test.mjs);
 * - the acting hospital changed.
 * The blocked-PDF offer is cleared on it, and every document request still on
 * its way is cancelled (session-document.interceptor.ts), so a clinician on
 * patient B's chart is never offered patient A's document.
 */
@Injectable({ providedIn: 'root' })
export class DocumentContextService {
  private readonly router = inject(Router);
  private readonly subject$ = new Subject<void>();

  readonly contextChanged$: Observable<void> = merge(
    inject(SessionEndService).identityEnded$,
    this.router.events.pipe(
      filter((e): e is NavigationStart => e instanceof NavigationStart),
      filter((e) => pageSubject(e.url) !== pageSubject(this.router.url)),
    ),
    this.subject$,
    toObservable(inject(RoleContextService).effectiveHospitalIdForRequest).pipe(
      distinctUntilChanged(),
      skip(1),
    ),
  ).pipe(
    map(() => undefined),
    share(),
  );

  /**
   * The page now shows another patient, order, specimen, encounter or invoice
   * without changing its path: the document reads still on their way are
   * cancelled and the blocked-PDF offer is let go. Call it BEFORE starting the
   * new subject's own reads, which it would cancel too.
   */
  subjectChanged(): void {
    this.subject$.next();
  }
}
