import { HttpClient, HttpContext, HttpContextToken } from '@angular/common/http';
import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import {
  MonoTypeOperatorFunction,
  EMPTY,
  Observable,
  catchError,
  defer,
  filter,
  map,
  mergeMap,
  of,
  takeUntil,
  tap,
  throwError,
} from 'rxjs';

import { AuthService, JwtPayload, LoginUserProfile } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { SessionScopeService } from '../core/session-scope.service';
import { SessionEndService } from '../core/session-end.service';
import {
  ImpersonationActiveResponse,
  ImpersonationRolesResponse,
  ImpersonationStartRequest,
  ImpersonationStartResponse,
} from './impersonation.model';
import { stepUpRequestOptions } from './step-up';

/**
 * MVP-4 — Support impersonation client.
 *
 * Keep the original super-admin token and profile snapshot in memory (never
 * in web storage; dropped when the session ends) before swapping in the
 * impersonation token; restore both on stop. A reload during impersonation
 * ends it: the tab stays bound to the super admin, and the restore's refresh
 * makes the server end the tracked impersonation (audited) and return the
 * super admin's own session. A new sign-in by the super admin ends it too.
 *
 * <p>Beyond the obvious token swap, the service also re-hydrates
 * {@link RoleContextService} and the persisted user profile from the new
 * JWT's claims so the shell, role guards, and side-nav reflect the
 * impersonated identity immediately — closing Copilot review #1 + #3 on
 * PR #224 (without this, the super-admin nav stays visible during
 * impersonation and `RoleGuard` bounces the operator to /error/403 on
 * exit until they reload the page).
 *
 * <p>The {@link active} signal mirrors the banner state so any component
 * can conditionally render off it without subscribing to an HTTP call.
 */

/**
 * MVP-4b — surface a countdown to the active impersonation TTL so the
 * banner can warn the operator before the token silently expires.
 *
 * Tick frequency is 1 s — cheap, drives a smooth visible countdown, and
 * means the auto-stop fires within a second of the actual expiry rather
 * than waiting for the next user request to surface a 401.
 */
const COUNTDOWN_TICK_MS = 1_000;
/**
 * Review of #1742: the support session a stop request was sent for. The error interceptor reads it, so a stop that
 * answers 401 after a newer support session started never ends that newer one.
 */
export const SUPPORT_SESSION = new HttpContextToken<number | null>(() => null);

/**
 * Review of #1742: a start answered after the signed-in identity changed. Nothing was installed; the caller shows
 * its own translated message (the key stays in the lazily loaded screen, out of the sign-in bundle).
 */
export class ImpersonationIdentityChangedError extends Error {
  constructor() {
    super('The signed-in identity changed while the support session was starting.');
    this.name = 'ImpersonationIdentityChangedError';
  }
}

/** Threshold (ms) below which the banner switches to "warning" styling. */
const COUNTDOWN_WARN_MS = 2 * 60 * 1000;

@Injectable({ providedIn: 'root' })
export class ImpersonationService {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly sessionScope = inject(SessionScopeService);
  private readonly destroyRef = inject(DestroyRef);

  readonly active = signal<ImpersonationActiveResponse | null>(null);

  /**
   * Wall-clock expiry of the active impersonation token, mirrored from
   * the start response (or re-read from the server by refreshActive()).
   * Null when no impersonation is active.
   */
  readonly expiresAt = signal<Date | null>(null);

  /**
   * Tick signal (ms remaining until expiry). Updated by the 1 s
   * countdown interval; computed views read this for live UI.
   */
  readonly remainingMs = signal<number | null>(null);

  /** Convenience computed view: ≤ 2 min and impersonation is active. */
  readonly nearingExpiry = computed(() => {
    const remaining = this.remainingMs();
    return this.isActive() && remaining !== null && remaining <= COUNTDOWN_WARN_MS && remaining > 0;
  });

  private countdownHandle: ReturnType<typeof setInterval> | null = null;
  private readonly sessionEnd = inject(SessionEndService);
  /**
   * Review of #1742: bumped each time the identity on screen changes (a sign-out, a support session starting or
   * stopping). Every impersonation request remembers the value it was sent under, and its answer is dropped once
   * the identity has changed since: a late "not impersonating" never takes the banner and countdown away from a
   * support session that started meanwhile, and a late start or stop never replaces a newer identity.
   */
  private identityGeneration = 0;
  /**
   * Review of #1742: the support session on screen, bumped each time a start installs a token. A stop or a forced
   * stop meant for one support session never touches the next one.
   */
  private supportSession = 0;

  constructor() {
    // Clean up the interval on destroy (e.g. test teardown). The service
    // is `providedIn: 'root'` so DestroyRef fires on root-injector shutdown.
    this.destroyRef.onDestroy(() => this.stopCountdown());
    // Review of #1729: a sign-out during a support session lets it go: the
    // target account's name leaves the banner, and the countdown stops, so it
    // never fires a stop into the next person's session.
    const subscription = this.sessionEnd.sessionEnded$.subscribe(() => {
      this.stopCountdown();
      this.active.set(null);
    });
    this.destroyRef.onDestroy(() => subscription.unsubscribe());
    const identity = this.sessionEnd.identityEnded$.subscribe(() => this.identityGeneration++);
    this.destroyRef.onDestroy(() => identity.unsubscribe());
  }

  /** True while an impersonation token is active. The 401 interceptor checks
   *  this before letting itself trigger a refresh — see Copilot review #4. */
  isActive(): boolean {
    return this.active()?.impersonating === true;
  }

  /** Review of #1742: the support session on screen, or null when none is. Callers keep it to end that one only. */
  currentSupportSession(): number | null {
    return this.isActive() ? this.supportSession : null;
  }

  /**
   * The roles a support session as `targetUserId` may act through, as the
   * target is offered them at sign-in: the session acts through one of them.
   */
  selectableRoles(targetUserId: string): Observable<string[]> {
    return this.http
      .get<ImpersonationRolesResponse>('/super-admin/impersonation/roles', {
        params: { targetUserId },
      })
      .pipe(
        // Review of #1742: a picker opened under another identity is not filled by a late answer.
        takeUntil(this.sessionEnd.identityEnded$),
        map((response) => response?.roles ?? []),
      );
  }

  start(
    request: ImpersonationStartRequest,
    mfaToken?: string,
  ): Observable<ImpersonationStartResponse> {
    return this.http
      .post<ImpersonationStartResponse>(
        '/super-admin/impersonation/start',
        request,
        stepUpRequestOptions(mfaToken),
      )
      .pipe(
        // A sign-out cancels a pending start: an answer that arrives after it installs nothing.
        takeUntil(this.sessionEnd.sessionEnded$),
        // Review of #1742: nor does one that arrives after another identity change. It fails instead, so the
        // caller's dialog stops waiting.
        this.failIfIdentityChanged(),
        tap((response) => {
          // A new support session: a stop or forced stop meant for the previous one leaves it alone.
          this.supportSession++;
          // 1. Save original session state so stop() can restore it.
          this.preserveOriginalSession();

          // 2. Swap in the impersonation token (memory only, like every
          //    access token).
          this.auth.setToken(response.accessToken);

          // 3. Roles from the new token at once so the shell, the guards and
          //    the side-nav reflect the impersonated identity immediately;
          //    the hospital scope and the full profile come from the live
          //    session as the target (E9 #55b) — the token's hospital
          //    claims are never read.
          this.hydrateFromImpersonationToken(response.accessToken, response);
          this.sessionScope.hydrate().subscribe();

          this.active.set({
            impersonating: true,
            impersonatorUserId: response.impersonatorUserId,
            impersonatorUsername: response.impersonatorUsername,
            targetUserId: response.targetUserId,
            targetUsername: response.targetUsername,
            expiresAt: response.expiresAt,
          });

          // MVP-4b: arm the countdown from the server-issued expiry so
          // the banner can show "expires in 4:59" and auto-stop when the
          // token actually expires (rather than waiting for the next
          // request to surface a 401).
          this.startCountdown(response.expiresAt);
        }),
      );
  }

  stop(): Observable<ImpersonationActiveResponse> {
    return defer(() => {
      const identityAtSend = this.identityGeneration;
      const sessionAtSend = this.supportSession;
      return this.http
        .post<ImpersonationActiveResponse>(
          '/super-admin/impersonation/stop',
          {},
          { context: new HttpContext().set(SUPPORT_SESSION, sessionAtSend) },
        )
        .pipe(
          // After a sign-out there is nothing to restore and nothing to end: the answer is dropped and the stop
          // completes quietly, so a caller never tears down the next person's session at this workstation.
          takeUntil(this.sessionEnd.sessionEnded$),
          // Review of #1742: a support session started since; this answer, success or failure, is not about it and
          // is dropped too, so a caller neither ends nor navigates away from the newer session.
          catchError((err: unknown) =>
            this.supportSession === sessionAtSend ? throwError(() => err) : EMPTY,
          ),
          filter(() => this.supportSession === sessionAtSend),
          // An expiry that forced the stop already restored the original session: it is not restored twice, and
          // the answer still reaches the caller, which ends what it set out to end.
          tap((response) => {
            if (identityAtSend === this.identityGeneration) this.restoreOriginalSession(response);
          }),
        );
    });
  }

  /**
   * Discards the impersonation token without calling the server. Used on 401 / expiry, and by a failed stop.
   * Review of #1742: does nothing when no support session is on screen (an expiry already ended it; a second
   * restore would clear the restored token), or when `session` names an earlier support session than the one on
   * screen now.
   */
  forceStop(session?: number | null): void {
    if (!this.isActive()) return;
    if (session !== undefined && session !== this.supportSession) return;
    // The support session's own token, read before the super-admin's replaces it: it names the session dropped.
    const supportToken = this.auth.getToken();
    this.restoreOriginalSession({ impersonating: false });
    // R115: the server was not told. The super-admin's token of before the support session was revoked when it
    // started, so the next request refreshes; that refresh says the support session was dropped, and the server
    // ends it (audited) instead of refusing the refresh, which used to end on the sign-in page.
    this.auth.noteSupportSessionDropped(supportToken);
  }

  refreshActive(): Observable<ImpersonationActiveResponse> {
    return this.http.get<ImpersonationActiveResponse>('/super-admin/impersonation/active').pipe(
      // A sign-out cancels a pending check: a late answer arms no banner and no countdown. Review of #1742: so
      // does a support session starting or stopping meanwhile; this check raises no identity change itself.
      takeUntil(this.sessionEnd.identityEnded$),
      tap((response) => {
        this.active.set(response);
        // MVP-4b: re-arm countdown after a page refresh so the banner
        // shows the right remaining time even if the user reloaded
        // mid-impersonation. Tolerant when expiresAt is missing
        // (legacy backend) — countdown stays at null and the banner
        // hides the badge.
        if (response.impersonating && response.expiresAt) {
          this.startCountdown(response.expiresAt);
        } else if (!response.impersonating) {
          this.stopCountdown();
        }
      }),
    );
  }

  /**
   * Review of #1742: passes the answer only if the identity is the one the request was sent under, and fails
   * otherwise. Not takeUntil: start raises the identity change itself, inside its own handler, and must still
   * deliver its answer to the caller.
   */
  private failIfIdentityChanged<T>(): MonoTypeOperatorFunction<T> {
    return (source) =>
      defer(() => {
        const sentUnder = this.identityGeneration;
        return source.pipe(
          mergeMap((value) =>
            sentUnder === this.identityGeneration
              ? of(value)
              : throwError(() => new ImpersonationIdentityChangedError()),
          ),
        );
      });
  }

  // ── MVP-4b: countdown helpers ─────────────────────────────────────

  private startCountdown(expiresAtIso: string | null | undefined): void {
    this.stopCountdown();
    if (!expiresAtIso) {
      this.expiresAt.set(null);
      this.remainingMs.set(null);
      return;
    }
    const expiry = new Date(expiresAtIso);
    if (Number.isNaN(expiry.getTime())) {
      // Bad timestamp — fail safe and don't auto-stop. The user can
      // exit manually; the next 401 will catch any stuck session.
      this.expiresAt.set(null);
      this.remainingMs.set(null);
      return;
    }
    this.expiresAt.set(expiry);
    this.tickCountdown();
    this.countdownHandle = setInterval(() => this.tickCountdown(), COUNTDOWN_TICK_MS);
  }

  private tickCountdown(): void {
    const expiry = this.expiresAt();
    if (!expiry) {
      this.remainingMs.set(null);
      return;
    }
    const remaining = expiry.getTime() - Date.now();
    this.remainingMs.set(Math.max(0, remaining));
    if (remaining <= 0) {
      // TTL elapsed — drop the token client-side without waiting for
      // the next server hit. Restores the pre-impersonation session
      // so the operator lands back on their super-admin context.
      this.stopCountdown();
      this.forceStop();
    }
  }

  private stopCountdown(): void {
    if (this.countdownHandle !== null) {
      clearInterval(this.countdownHandle);
      this.countdownHandle = null;
    }
    // Reset the published signals so a refreshActive() that finds the
    // session ended server-side leaves no stale countdown showing in
    // the banner. restoreOriginalSession() also resets them up-front
    // so the second clear here is a no-op in the boundary path.
    this.expiresAt.set(null);
    this.remainingMs.set(null);
  }

  // ─── private helpers ──────────────────────────────────────────────

  private preserveOriginalSession(): void {
    const profile = this.auth.getUserProfile();
    this.auth.holdOriginalSession(this.auth.getToken(), profile ? { ...profile } : null);
  }

  private restoreOriginalSession(response: ImpersonationActiveResponse): void {
    // MVP-4b: tear down the countdown first so a stale tick can't
    // re-trigger forceStop() while we're already restoring.
    this.stopCountdown();
    this.expiresAt.set(null);
    this.remainingMs.set(null);

    // Review of #1729: the target's patient data (a blocked PDF, toasts, alerts) and
    // the documents still on their way leave before the original profile returns.
    this.sessionEnd.changeIdentity();
    const held = this.auth.releaseOriginalSession();
    const original = held.token;

    if (original) {
      this.auth.setToken(original);
    } else {
      this.auth.clearToken();
    }

    // Restore profile + role context from the snapshot taken at start(),
    // then re-hydrate from the live session as the original user (E9
    // #55b). Without a snapshot (legacy session) the stored profile and
    // the restored token's roles stand in until the server answers.
    const snapshot = held.profile;
    if (snapshot) {
      this.auth.setUserProfile(snapshot);
      this.sessionScope.applyStoredProfile();
    } else if (original) {
      this.sessionScope.applyStoredProfile();
    }
    if (original) {
      this.sessionScope.hydrate().subscribe();
    }

    this.active.set({ ...response, impersonating: false });
  }

  private hydrateFromImpersonationToken(
    accessToken: string,
    response: ImpersonationStartResponse,
  ): void {
    // Review of #1729: the super-admin's patient data leaves before the target's profile is shown.
    this.sessionEnd.changeIdentity();
    const claims = this.decodeJwt(accessToken);
    const roles = this.normalizeRoles(claims?.roles);
    this.roleContext.setRoles(roles);

    // Build a minimal profile reflecting the impersonated target so the
    // shell renders the target's name / role chip rather than the super
    // admin's identity. Persisted under the same USER_PROFILE_KEY as a
    // normal login so getUserProfile() returns it.
    const profile: LoginUserProfile = {
      id: response.targetUserId,
      username: response.targetUsername,
      email: '',
      roles,
      active: true,
    };
    this.auth.setUserProfile(profile);
    // No hospital scope until the session answers: an impersonated
    // request must not go out under the super admin's hospital.
    this.sessionScope.applyScope([], null);
  }

  private decodeJwt(token: string): JwtPayload | null {
    const parts = token.split('.');
    if (parts.length !== 3) return null;
    try {
      const padded = parts[1].replaceAll('-', '+').replaceAll('_', '/');
      const pad = padded.length % 4;
      const final_ = pad ? padded + '===='.slice(pad) : padded;
      return JSON.parse(atob(final_)) as JwtPayload;
    } catch {
      return null;
    }
  }

  private normalizeRoles(value: unknown): string[] {
    if (!Array.isArray(value)) return [];
    return value.filter((r): r is string => typeof r === 'string');
  }
}
