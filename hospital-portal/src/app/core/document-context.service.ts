import { Injectable, inject } from '@angular/core';
import { toObservable } from '@angular/core/rxjs-interop';
import { NavigationStart, Router } from '@angular/router';
import { Observable, distinctUntilChanged, filter, map, merge, share, skip } from 'rxjs';

import { RoleContextService } from './role-context.service';
import { SessionEndService } from './session-end.service';

/** The path of a URL, without query string or fragment: a tab or a filter change is the same page. */
export function pagePath(url: string): string {
  return url.split(/[?#]/, 1)[0];
}

/**
 * Review of #1729: a document (a wristband, a prescription, an imaging report)
 * belongs to the patient and the hospital on screen when it was asked for.
 * This stream fires when that is no longer true:
 * - the person changed (sign-out, support session start or stop: identityEnded$);
 * - the page changed to another path (patient A's chart to patient B's), not a
 *   tab or a filter on the same page;
 * - the acting hospital changed.
 * The blocked-PDF offer is cleared on it, and every document request still on
 * its way is cancelled (session-document.interceptor.ts), so a clinician on
 * patient B's chart is never offered patient A's document.
 */
@Injectable({ providedIn: 'root' })
export class DocumentContextService {
  private readonly router = inject(Router);

  readonly contextChanged$: Observable<void> = merge(
    inject(SessionEndService).identityEnded$,
    this.router.events.pipe(
      filter((e): e is NavigationStart => e instanceof NavigationStart),
      filter((e) => pagePath(e.url) !== pagePath(this.router.url)),
    ),
    toObservable(inject(RoleContextService).effectiveHospitalIdForRequest).pipe(
      distinctUntilChanged(),
      skip(1),
    ),
  ).pipe(
    map(() => undefined),
    share(),
  );
}
