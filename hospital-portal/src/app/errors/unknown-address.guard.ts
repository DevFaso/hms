import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';

import { AuthService } from '../auth/auth.service';

/**
 * Where an address no route matches leads (catch-all route of app.routes.ts).
 *
 * QA D2802 (r65), signed in: the « page introuvable » page inside the shell, so
 * a mistyped or stale link says so instead of landing silently on the dashboard.
 *
 * QA D6402 (r94), signed out: the public « page introuvable » page, at the
 * address that was typed, instead of a silent redirect to /login. It carries a
 * link to the sign-in page with no return address: sending a signed-out visitor
 * through `/error/404` would make the shell's AuthGuard keep it as the
 * `returnUrl`, and the first page after signing in would be « page introuvable »
 * for someone who only opened a stale bookmark.
 *
 * A protected address that exists (`/patients`, …) never reaches this route: it
 * matches the shell, whose AuthGuard sends a signed-out visitor to /login with
 * the address as `returnUrl`, as before.
 */
export const unknownAddressGuard: CanActivateFn = () =>
  inject(AuthService).isAuthenticated() ? inject(Router).parseUrl('/error/404') : true;
