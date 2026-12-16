import { isPlatformBrowser } from '@angular/common';
import { Injectable, PLATFORM_ID, inject, signal } from '@angular/core';
import { AuthConfig, OAuthService } from 'angular-oauth2-oidc';

import { environment } from '../../environments/environment';
import { AuthService, LoginUserProfile } from './auth.service';
import { RoleContextService } from '../core/role-context.service';
import { SessionScopeService } from '../core/session-scope.service';
import {
  markSsoSignInAgain,
  markSsoTab,
  ssoSignInAgain,
  ssoTabState,
} from '../core/browser-storage';

/**
 * A refusal this soon after the tab came back from the sign-in the server asked
 * for is that new sign-in's own refusal, not a later event.
 */
const SIGN_IN_AGAIN_SETTLE_MS = 60_000;

/**
 * KC-2b — Keycloak / OIDC Authorization Code + PKCE driver for the portal.
 *
 * <p>Design intent: this service is purely additive. After Keycloak issues
 * an access token we copy it into the existing {@link AuthService} storage
 * so the rest of the portal (HTTP interceptor, role guards, profile cache,
 * idle lock) keeps working unchanged. The legacy form-based `/auth/login`
 * flow continues to function during the rollout window, gated by
 * `environment.oidc.enabled`.
 *
 * <p>Lifecycle:
 *  - {@link initialize} is called once at app bootstrap.
 *  - On the post-login redirect, {@link initialize} resolves the
 *    `?code=...&state=...` query, exchanges it for tokens, hydrates
 *    {@link AuthService}, and clears the URL.
 *  - If a refresh token is present (offline_access scope), silent refresh
 *    is scheduled automatically by `OAuthService`.
 */
@Injectable({ providedIn: 'root' })
export class OidcAuthService {
  private readonly oauth = inject(OAuthService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly sessionScope = inject(SessionScopeService);
  private readonly platformId = inject(PLATFORM_ID);
  private readonly isBrowser = isPlatformBrowser(this.platformId);

  /** True once the OAuth library has finished its initial discovery + login attempt. */
  readonly ready = signal(false);

  /** True when an OIDC session is currently active (valid access token). */
  readonly authenticated = signal(false);

  /**
   * True when {@code environment.oidc.enabled} is set but the issuer's
   * discovery document could not be fetched (network down, realm
   * misconfigured, container not yet healthy, etc.). Login UIs should
   * hide the SSO button and surface a "temporarily unavailable" banner
   * so users fall back to the legacy form rather than tripping over a
   * 502 mid-flow.
   */
  readonly discoveryFailed = signal(false);

  /**
   * True once, right after the tab came back from the sign-in the lock screen
   * asked for ({@link reauthenticate}): the only moment the lock screen asks
   * the server whether it may open.
   */
  readonly reauthenticated = signal(false);

  /** The tab is on its way to the provider ({@link signInAgain}); every further refusal is the same one. */
  private leavingForProvider = false;

  /** True when the SSO feature flag is on. */
  isEnabled(): boolean {
    return !!environment.oidc?.enabled;
  }

  /**
   * True when SSO is enabled <em>and</em> the issuer is reachable.
   * Login templates should bind to this — not {@link isEnabled} — when
   * deciding whether to render the SSO button.
   */
  isAvailable(): boolean {
    return this.isEnabled() && !this.discoveryFailed();
  }

  /**
   * Bootstrap the OAuth client. Safe to call when OIDC is disabled — it
   * becomes a no-op that resolves immediately.
   */
  async initialize(): Promise<void> {
    if (!this.isBrowser || !this.isEnabled()) {
      this.ready.set(true);
      return;
    }

    // KC-2b (G-8): clear any prior discoveryFailed flag at the start
    // so a retry — e.g. after the issuer comes back online or an
    // operator hot-fixes the realm — can succeed without forcing the
    // user to hard-refresh. Without this, a transient startup failure
    // would permanently hide the SSO button for the lifetime of the
    // SPA.
    this.discoveryFailed.set(false);

    const cfg = environment.oidc;
    const authConfig: AuthConfig = {
      issuer: cfg.issuer,
      clientId: cfg.clientId,
      redirectUri: cfg.redirectUri,
      postLogoutRedirectUri: cfg.postLogoutRedirectUri,
      responseType: 'code',
      scope: cfg.scope,
      // PKCE is implicit when using Authorization Code with a public client.
      requireHttps: cfg.issuer.startsWith('https://'),
      showDebugInformation: !environment.production,
      // Use the access token's aud claim verbatim against our backend client ID.
      // Keycloak's `aud` for this flow is `hms-portal`; backend resource server
      // validates audience server-side via NimbusJwtDecoder.
      strictDiscoveryDocumentValidation: true,
      // Keycloak rotates refresh tokens by default. Honour the rotation.
      useSilentRefresh: false,
    };

    this.oauth.configure(authConfig);

    try {
      await this.oauth.loadDiscoveryDocumentAndTryLogin();
    } catch (error) {
      // Discovery failure is recoverable — legacy login still works.
      // Flag it so the UI can hide the SSO button and surface a banner
      // rather than letting users click into a 502.
      console.warn('[OidcAuthService] discovery / token exchange failed', error);
      this.discoveryFailed.set(true);
      // An SSO tab reloaded while the provider is unreachable cannot get its session back.
      if (ssoTabState()) this.auth.endLocalSession();
      this.ready.set(true);
      return;
    }

    const sso = ssoTabState();
    if (this.oauth.hasValidAccessToken()) {
      // Back from a reload's round trip: only the account this tab signed in as is restored.
      if (
        (sso === 'restoring' || sso === 'unlocking') &&
        !(await this.auth.isTokenForThisTab(this.oauth.getAccessToken()))
      ) {
        this.auth.endLocalSession();
        this.ready.set(true);
        return;
      }
      this.reauthenticated.set(sso === 'unlocking');
      // Back from the sign-in the server asked for: a refusal from now on is this sign-in's.
      if (ssoSignInAgain() === 'sent') markSsoSignInAgain(`back:${Date.now()}`);
      this.hydrateLegacyAuthFromOidc();
      this.oauth.setupAutomaticSilentRefresh();
      this.authenticated.set(true);
    } else if (sso === 'bound' && this.auth.hasTabSession()) {
      // A reload of a tab signed in by SSO: its tokens were in memory and it has no
      // refresh cookie, so the session comes back from the identity provider (whose own
      // session answers without a prompt). Once only: a return without a token signs in again.
      markSsoTab('restoring');
      this.oauth.initCodeFlow();
      return new Promise<void>(() => undefined); // the page is leaving for the provider
    } else if (sso) {
      this.auth.endLocalSession();
    }

    this.ready.set(true);
  }

  /**
   * The lock screen of a tab signed in here: the holder signs in again at the
   * provider (`prompt=login`, so its own session does not answer for them).
   * The tab comes back as after a reload, marked as coming back from this
   * sign-in, and the server lets through only a sign-in later than the lock.
   */
  reauthenticate(): void {
    if (!this.isEnabled()) return;
    markSsoTab('unlocking');
    this.oauth.initCodeFlow('', { prompt: 'login' });
  }

  /**
   * The server refused this tab's provider token until its holder signs in
   * again there (session-lifetime.ts, requiresProviderSignIn): the token has no
   * second factor a role requires, or its sign-in predates a force-logout-all.
   * A plain sign-in would be answered by the provider's own session with the
   * same token, so the tab's session is ended and the holder is sent to
   * authenticate again (`prompt=login`, `max_age=0`): the provider runs its
   * forms, the second factor included, and stamps a new sign-in time.
   *
   * Once only: when the token of that new sign-in is refused as well (the
   * provider does not ask this account for a second factor), the provider
   * session is ended too and the sign-in page says why, instead of a loop.
   *
   * @returns whether the tab is leaving for the provider (the caller stops there)
   */
  signInAgain(): boolean {
    if (!this.isBrowser || !this.isEnabled()) return false;
    if (this.leavingForProvider) return true;
    if (!ssoTabState()) return false;
    const refusedAgain = this.cameBackJustNow();
    this.leavingForProvider = true;
    // Ends the server-side and local session; the marks are written after it clears them.
    this.auth.logout();
    this.authenticated.set(false);
    if (refusedAgain) {
      markSsoSignInAgain('refused');
      this.oauth.logOut();
    } else {
      markSsoSignInAgain('sent');
      this.oauth.initCodeFlow('', { prompt: 'login', max_age: '0' });
    }
    return true;
  }

  /** The tab is at, or came back moments ago from, the sign-in {@link signInAgain} asked for. */
  private cameBackJustNow(): boolean {
    const state = ssoSignInAgain();
    if (state === 'sent') return true;
    if (!state?.startsWith('back:')) return false;
    const elapsed = Date.now() - Number(state.slice('back:'.length));
    return elapsed >= 0 && elapsed < SIGN_IN_AGAIN_SETTLE_MS;
  }

  /** Kick off Authorization Code + PKCE — browser navigates to Keycloak. */
  login(): void {
    if (!this.isEnabled()) return;
    this.oauth.initCodeFlow();
  }

  /**
   * End the Keycloak session AND clear local state.
   * Falls through to the legacy {@link AuthService.logout} so any remaining
   * legacy session data is also wiped.
   */
  logout(): void {
    this.auth.logout();
    if (!this.isEnabled()) return;
    if (this.oauth.hasValidIdToken() || this.oauth.hasValidAccessToken()) {
      this.oauth.logOut();
    }
    this.authenticated.set(false);
  }

  /**
   * Copies the OIDC access token + identity claims into {@link AuthService}
   * so the existing interceptor + guards continue to work without change.
   */
  private hydrateLegacyAuthFromOidc(): void {
    const accessToken = this.oauth.getAccessToken();
    if (!accessToken) return;

    // The token lives in memory only. This also runs on a reload, so the idle
    // lock is left as it is. The tab is marked SSO: a reload restores it through
    // the identity provider, never through the native refresh cookie.
    this.auth.setToken(accessToken);
    markSsoTab('bound');

    const claims = this.oauth.getIdentityClaims() as Record<string, unknown> | null;
    if (!claims) return;

    const realmAccess = claims['realm_access'] as { roles?: unknown } | undefined;
    const realmRolesRaw = Array.isArray(realmAccess?.roles) ? realmAccess.roles : [];
    const roles = realmRolesRaw
      .filter((r): r is string => typeof r === 'string')
      .map((r) => (r.startsWith('ROLE_') ? r : `ROLE_${r}`));

    const primaryHospitalId =
      (claims['hospital_id'] as string) ?? (claims['primaryHospitalId'] as string) ?? undefined;

    const profile: LoginUserProfile = {
      id: (claims['sub'] as string) ?? '',
      username: (claims['preferred_username'] as string) ?? (claims['email'] as string) ?? '',
      email: (claims['email'] as string) ?? '',
      firstName: (claims['given_name'] as string) ?? undefined,
      lastName: (claims['family_name'] as string) ?? undefined,
      roles,
      active: true,
      primaryHospitalId,
    };

    this.auth.setUserProfile(profile);

    // E9 #55b: roles from the claims at once (the guards run on the
    // redirect), the hospital scope from the live session; the profile just
    // stored is the fallback until the server answers.
    this.roleContext.setRoles(roles);
    this.sessionScope.applyStoredProfile();
    this.sessionScope.hydrate().subscribe();
  }
}
