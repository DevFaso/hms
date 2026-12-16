import {
  HttpErrorResponse,
  HttpEvent,
  HttpHandlerFn,
  HttpInterceptorFn,
  HttpRequest,
} from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { EMPTY, Observable, throwError } from 'rxjs';

import { environment } from '../../environments/environment';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ALL_HOSPITALS_REQUEST, TARGET_HOSPITAL_REQUEST } from '../core/request-scope';

function handleExpiredToken(
  auth: AuthService,
  router: Router,
  modified: HttpRequest<unknown>,
  next: HttpHandlerFn,
  expiredToken: string,
): Observable<HttpEvent<unknown>> {
  if (!auth.getRefreshToken() && !auth.getUserProfile()) {
    // No legacy refresh token AND no recorded user profile — we have no
    // evidence of a session, so the cookie won't help either. Hard logout.
    // (S-01: refresh token now lives in an HttpOnly cookie that JS cannot read,
    //  so we use the persisted user profile as proof of an active session.)
    auth.logout();
    void router.navigate(['/login']);
    return EMPTY;
  }

  const withExpiredBearer = modified.clone({
    setHeaders: { Authorization: `Bearer ${expiredToken}` },
  });
  return next(withExpiredBearer);
}

/**
 * Calls the portal makes to (re)establish its hospital scope, or to leave.
 * They carry the token but never `X-Hospital-Id`: a selection the user has
 * lost must not travel on the very request that replaces it. Mirrors
 * `ActingScopeResolver.SCOPE_ESTABLISHING_PATHS` on the backend, which
 * ignores a stale header on these paths for callers that still send one.
 */
export const SCOPE_ESTABLISHING_PATTERNS: readonly RegExp[] = [
  /\/auth\/session\/bootstrap(?:[/?#]|$)/i,
  /\/auth\/logout(?:[/?#]|$)/i,
  /\/auth\/token\/refresh(?:[/?#]|$)/i,
  /\/me\/assignments(?:[?#]|$)/i,
  // The caller's own credentials on the forced first sign-in: run before any
  // role is confirmed, so they must not name a hospital (D22).
  /\/auth\/me\/(?:complete-setup|change-password|change-username)(?:[?#]|$)/i,
];

export const apiPrefixInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(AuthService);
  const roleCtx = inject(RoleContextService);
  const router = inject(Router);

  // Skip absolute URLs and i18n assets — they bypass all API logic.
  if (
    /^https?:\/\//i.test(req.url) ||
    /^assets\/i18n\//i.test(req.url) ||
    req.url.includes('assets/i18n/')
  ) {
    return next(req);
  }

  // Normalize path — prevent double /api/api prefix
  const path = /^\/?api\//i.test(req.url) ? req.url.replace(/^\/?api\//i, '/') : req.url;

  // Build final URL
  const finalUrl = `${environment.apiBase}${path.startsWith('/') ? path : '/' + path}`;

  let modified = req.clone({ url: finalUrl });

  // Public auth endpoints that must never carry (possibly stale) credentials.
  // bootstrap-status & bootstrap-signup must work before any user exists,
  // and a leftover expired token would cause the request to silently die.
  const isPublicAuth =
    /\/auth\/login(?:[/?#]|$)/i.test(modified.url) ||
    /\/auth\/bootstrap/i.test(modified.url) ||
    /\/auth\/register/i.test(modified.url) ||
    /\/auth\/password\/request/i.test(modified.url) ||
    /\/auth\/verify-email/i.test(modified.url) ||
    /\/auth\/resend-verification/i.test(modified.url) ||
    /\/auth\/csrf-token/i.test(modified.url) ||
    /\/assignments\/public\//i.test(modified.url);

  if (!isPublicAuth) {
    const token = auth.getToken();

    if (token && auth.isExpired(token)) {
      return handleExpiredToken(auth, router, modified, next, token);
    }

    const headers: Record<string, string> = {};
    if (token && !modified.headers.has('Authorization')) {
      headers['Authorization'] = `Bearer ${token}`;
    }
    // Cross-tenant: super-admins in "global view" must NOT send
    // X-Hospital-Id, otherwise list endpoints filter to one tenant and
    // the all-hospitals view becomes a single-hospital view in disguise
    // (this is exactly the bug that
    //  docs/super-admin-cross-tenant-design.md was written to fix).
    // For non-super-admins this resolves to their active hospital,
    // preserving the existing single-tenant behaviour.
    const hid = roleCtx.effectiveHospitalIdForRequest();
    const establishesScope = SCOPE_ESTABLISHING_PATTERNS.some((pattern) =>
      pattern.test(modified.url),
    );
    // « Tous les hôpitaux » (PR #1163): a super-admin's explicit all-hospitals read.
    const allHospitals = modified.context.get(ALL_HOSPITALS_REQUEST) && roleCtx.isSuperAdmin();
    // Never silently retarget a staff write after the active hospital changes.
    if (
      modified.context.get(TARGET_HOSPITAL_REQUEST) &&
      !roleCtx.isSuperAdmin() &&
      (!hid || modified.headers.get('X-Hospital-Id') !== hid)
    ) {
      return throwError(() => new HttpErrorResponse({ status: 403, url: modified.url }));
    }
    const explicitTarget =
      roleCtx.isSuperAdmin() &&
      modified.context.get(TARGET_HOSPITAL_REQUEST) &&
      !!modified.headers.get('X-Hospital-Id');
    if (hid && !establishesScope && !allHospitals && !explicitTarget) {
      headers['X-Hospital-Id'] = hid;
    }
    if (Object.keys(headers).length) {
      modified = modified.clone({ setHeaders: headers });
    }
  }

  return next(modified);
};
