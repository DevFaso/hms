import { Injectable } from '@angular/core';
import { Observable, Subject, merge } from 'rxjs';

/**
 * The end of a signed-in session (sign-out, the server ending it, another
 * account taking over the tab), as one stream with no dependency of its own.
 * AuthService raises it and re-exposes it as `AuthService.sessionEnded$`.
 *
 * Review of #1729: every root service that holds patient data (an offer, a
 * cache, a last-opened document, a draft, an open question) lets it go on
 * this stream, so nothing of one person's session is shown to the next one at
 * a shared workstation. `scripts/lib/session-end-reset.test.mjs` fails the
 * build for a stateful root service that is neither subscribed nor listed
 * with the reason it holds nothing of the patient.
 */
@Injectable({ providedIn: 'root' })
export class SessionEndService {
  private readonly ended = new Subject<void>();
  private readonly identityChanged = new Subject<void>();
  readonly sessionEnded$: Observable<void> = this.ended.asObservable();

  /**
   * The person whose data is on screen is no longer the same: the session
   * ended, or a support session started or stopped (the profile is replaced
   * without a sign-out). Root services holding patient data, and document
   * requests still running, let it go on this stream (review of #1729).
   */
  readonly identityEnded$: Observable<void> = merge(this.ended, this.identityChanged);

  /** Raised by AuthService only. */
  end(): void {
    this.ended.next();
  }

  /** Raised by ImpersonationService before it replaces the profile (start and stop). */
  changeIdentity(): void {
    this.identityChanged.next();
  }
}
