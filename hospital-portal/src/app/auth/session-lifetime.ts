import { HttpContextToken, HttpErrorResponse } from '@angular/common/http';
import { Router } from '@angular/router';

/**
 * The `reason` query parameter of the sign-in page when a session ended a
 * fixed time after its sign-in (the server's absolute session lifetime).
 */
export const SESSION_LIFETIME_REASON = 'session-ended';

/**
 * The refresh's 401 says the session reached its absolute lifetime: the
 * server sends `WWW-Authenticate: Bearer … error_description="session_lifetime"`.
 * Any other refusal (revoked, reused, idle) is not this one.
 */
export function isSessionLifetimeEnd(error: unknown): boolean {
  if (!(error instanceof HttpErrorResponse) || error.status !== 401) return false;
  const challenge = error.headers?.get('WWW-Authenticate') ?? '';
  return /error_description="session_lifetime"/.test(challenge);
}

/**
 * The server refuses the identity provider's token until its holder signs in
 * again THERE: the token carries no second factor a role requires (RFC 9470,
 * `error="insufficient_user_authentication"`), or its sign-in predates a
 * force-logout-all (`error_description="session_revoked"`). The provider's own
 * session would answer a plain sign-in with the same token, so the client asks
 * for a new authentication (OidcAuthService.signInAgain).
 */
export function requiresProviderSignIn(error: unknown): boolean {
  if (!(error instanceof HttpErrorResponse) || error.status !== 401) return false;
  const challenge = error.headers?.get('WWW-Authenticate') ?? '';
  return (
    /error="insufficient_user_authentication"/.test(challenge) ||
    /error_description="session_revoked"/.test(challenge)
  );
}

/**
 * To the sign-in page after a refused refresh; when the session reached its
 * lifetime, the page says so (`?reason=session-ended`).
 */
export function navigateToSignIn(router: Router, error: unknown): Promise<boolean> {
  return isSessionLifetimeEnd(error)
    ? router.navigate(['/login'], { queryParams: { reason: SESSION_LIFETIME_REASON } })
    : router.navigate(['/login']);
}

/**
 * The start-up refresh that restores a reloaded tab's session (session-restore.ts).
 * Its refusal is the expected end of a signed-out cookie: the error interceptor
 * hands it back untouched (no second refresh, no server sign-out, no redirect).
 */
export const SESSION_RESTORE_REQUEST = new HttpContextToken<boolean>(() => false);

/** Sent on that refresh, so logs (and the Playwright mocks) can tell it apart. */
export const SESSION_RESTORE_HEADER = 'X-Session-Restore';

/**
 * The same header's value on the refresh that follows a support session the tab dropped (its token refused or
 * expired): the server ends that support session, audited, and the super-admin's own session continues.
 */
export const SUPPORT_SESSION_DROPPED = 'support-session';

/** The refresh minted a token for another account than the tab's (see AuthService.isTokenForShownAccount). */
export const ACCOUNT_CHANGED_CODE = 'SESSION_ACCOUNT_CHANGED';

export function accountChangedError(): HttpErrorResponse {
  return new HttpErrorResponse({
    status: 401,
    statusText: 'Unauthorized',
    error: { code: ACCOUNT_CHANGED_CODE },
  });
}

/**
 * The tab's session ended because another account signed in from this
 * browser: it is ended locally only — the server session is the other tab's.
 */
export function isAccountChanged(error: unknown): boolean {
  return (
    error instanceof HttpErrorResponse &&
    (error.error as { code?: unknown } | null)?.code === ACCOUNT_CHANGED_CODE
  );
}
