package com.example.hms.security.oidc;

import com.example.hms.repository.UserRepository;
import com.example.hms.security.GlobalSessionRevocationService;
import com.example.hms.security.HospitalScopeResponses;
import com.example.hms.security.IdleSessionGate;
import com.example.hms.security.SessionLockGate;
import com.example.hms.security.TokenBlacklistService;
import com.example.hms.security.SuperAdminAuthorities;
import com.example.hms.security.TenantLifecycleGate;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScopeResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Servlet filter that mirrors the legacy
 * {@link com.example.hms.security.JwtAuthenticationFilter} contract for
 * Keycloak-issued JWTs: once OAuth2 resource-server has authenticated the
 * caller, this filter populates {@link HospitalContextHolder} from the SAME
 * live computation the password path uses ({@link KeycloakHospitalContextResolver}
 * → {@link ActingScopeResolver#liveContext}), then applies the same gates in
 * the same order: the kill switch, local account, the second factor
 * ({@link OidcSecondFactorGate}; both let the public sign-out through with the
 * token's identity dropped, {@link OidcSecondFactorGate#admits}), idle window,
 * tenant lifecycle (423 — until this filter enforced it a Keycloak user at a
 * suspended hospital kept working, D14), and a refused {@code X-Hospital-Id}
 * (403).
 *
 * <p>Wired in {@link com.example.hms.config.SecurityConfig} immediately
 * after Spring's {@code BearerTokenAuthenticationFilter} so the
 * {@code SecurityContextHolder} is already populated when this runs.
 * Registered only when {@code app.auth.oidc.issuer-uri} is set, matching
 * the rest of the OIDC stack.</p>
 *
 * <p>The filter clears {@link HospitalContextHolder} in {@code finally} so
 * the thread-local cannot leak across requests served by pooled threads.
 * It only clears state it set itself — for legacy bearers,
 * {@code JwtAuthenticationFilter} owns the lifecycle.</p>
 */
@Slf4j
@Component
@ConditionalOnExpression("'${app.auth.oidc.issuer-uri:}' != ''")
public class KeycloakHospitalContextFilter extends OncePerRequestFilter {

    /**
     * The kill switch's refusal, told apart from any other 401: the provider's
     * own session still answers a silent sign-in with the same {@code auth_time},
     * so the client must send its holder to sign in again there
     * ({@code prompt=login}) rather than ask for a new token.
     */
    public static final String SESSION_REVOKED_CHALLENGE =
        "Bearer error=\"invalid_token\", error_description=\"session_revoked\"";

    private final KeycloakHospitalContextResolver resolver;
    private final ActingScopeResolver actingScopeResolver;
    private final IdleSessionGate idleSessionGate;
    private final TenantLifecycleGate tenantLifecycleGate;
    private final UserRepository userRepository;
    /** Where a locked screen is recorded. Set by the container; absent in a hand-built filter. */
    private TokenBlacklistService tokenBlacklistService;

    /**
     * The container hands the one store the configuration switched on (in
     * memory, or Redis: their conditions exclude each other), or none.
     */
    @org.springframework.beans.factory.annotation.Autowired
    void useTokenBlacklistService(org.springframework.beans.factory.ObjectProvider<TokenBlacklistService> stores) {
        this.tokenBlacklistService = stores.getIfAvailable();
    }

    /** The force-logout-all cut-off (the kill switch). Absent in a hand-built filter. */
    private GlobalSessionRevocationService globalSessionRevocationService;
    /** The second-factor rule for Keycloak tokens. Absent in a hand-built filter. */
    private OidcSecondFactorGate secondFactorGate;

    @org.springframework.beans.factory.annotation.Autowired
    void useGlobalSessionRevocationService(
            org.springframework.beans.factory.ObjectProvider<GlobalSessionRevocationService> services) {
        this.globalSessionRevocationService = services.getIfAvailable();
    }

    @org.springframework.beans.factory.annotation.Autowired
    void useSecondFactorGate(org.springframework.beans.factory.ObjectProvider<OidcSecondFactorGate> gates) {
        this.secondFactorGate = gates.getIfAvailable();
    }

    /** Sets the kill-switch service directly (a hand-built filter). */
    public void setGlobalSessionRevocationService(GlobalSessionRevocationService service) {
        this.globalSessionRevocationService = service;
    }

    /** Sets the second-factor gate directly (a hand-built filter). */
    public void setSecondFactorGate(OidcSecondFactorGate gate) {
        this.secondFactorGate = gate;
    }

    /** Sets the store directly (a hand-built filter). */
    public void setTokenBlacklistService(TokenBlacklistService tokenBlacklistService) {
        this.tokenBlacklistService = tokenBlacklistService;
    }

    public KeycloakHospitalContextFilter(KeycloakHospitalContextResolver resolver,
                                         ActingScopeResolver actingScopeResolver,
                                         IdleSessionGate idleSessionGate,
                                         TenantLifecycleGate tenantLifecycleGate,
                                         UserRepository userRepository) {
        this.resolver = resolver;
        this.actingScopeResolver = actingScopeResolver;
        this.idleSessionGate = idleSessionGate;
        this.tenantLifecycleGate = tenantLifecycleGate;
        this.userRepository = userRepository;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        boolean populated = false;
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth instanceof JwtAuthenticationToken jwtAuth && auth.isAuthenticated()) {
                // ── Force-logout-all (the kill switch), as on the password path ──
                // A sign-in at the provider that predates the cut-off is over:
                // the token is refused until its holder signs in again.
                if (revokedByKillSwitch(jwtAuth.getToken())) {
                    log.debug("[OIDC] Refusing request: the sign-in predates the global revocation");
                    SecurityContextHolder.clearContext();
                    if (OidcSecondFactorGate.admits(request)) {
                        // The public sign-out, answered without the token's identity.
                        filterChain.doFilter(request, response);
                        return;
                    }
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    response.setHeader("WWW-Authenticate", SESSION_REVOKED_CHALLENGE);
                    return;
                }
                // ── Local verification gate (option A, 2026-09-02) ────────
                // A Keycloak token proves the IdP authenticated the caller,
                // but verification state lives on the LOCAL row: accounts
                // start inactive until the emailed code is entered, and the
                // legacy path enforces that via CustomUserDetails.isEnabled().
                // Until Phase C mirrors enable/disable into the realm, an
                // inactive or soft-deleted local account must be just as
                // unusable under OIDC. No local row means a Keycloak-only
                // identity (pre-provisioning) — allowed, as before, but with
                // no hospital scope (NO_LOCAL_USER).
                if (localAccountBlocked(jwtAuth.getName())) {
                    log.warn("[OIDC] Refusing request — local account is inactive or deleted");
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    return;
                }
                HospitalContext context = resolver.resolve(jwtAuth.getToken(), jwtAuth.getName(),
                    com.example.hms.security.ActingHospitalRoles.sessionRolesOf(jwtAuth));
                context = actingScopeResolver.withHeader(context, request);
                // Q10, option A: a SUPER_ADMIN realm role the assignment table
                // does not back grants no authority either.
                SecurityContextHolder.getContext().setAuthentication(SuperAdminAuthorities.reconcile(jwtAuth, context));
                HospitalContextHolder.setContext(context);
                populated = true;

                // ── Second factor, by the rule of the password path ───────
                if (secondFactorGate != null && secondFactorGate.refuses(jwtAuth, context.getPrincipalUserId())) {
                    log.debug("[OIDC] Refusing request: a role requires a second factor the token does not carry");
                    HospitalContextHolder.clear();
                    SecurityContextHolder.clearContext();
                    if (OidcSecondFactorGate.admits(request)) {
                        // The public sign-out, answered without the token's identity.
                        filterChain.doFilter(request, response);
                        return;
                    }
                    OidcSecondFactorGate.writeRefusal(response);
                    return;
                }

                // ── Idle session timeout gate (v1.0 row 7) ────────────────
                // principalUserId is the linked local account (appUserId), so
                // the gate enforces here exactly as on the password path; an
                // unlinked principal has none and the gate short-circuits.
                if (idleSessionGate.shouldReject(context.getPrincipalUserId(), jwtAuth.getAuthorities())) {
                    log.warn("[OIDC] Refusing request — user has been idle past the configured window");
                    HospitalContextHolder.clear();
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    response.setHeader("WWW-Authenticate", IdleSessionGate.WWW_AUTHENTICATE_CHALLENGE);
                    return;
                }

                // ── Locked screen (SessionLockGate), as on the password path ──
                String lockKey = SessionLockGate.providerLockKey(jwtAuth.getToken());
                if (tokenBlacklistService != null && tokenBlacklistService.isSessionLocked(lockKey)
                        && SessionLockGate.providerLocked(
                            tokenBlacklistService.sessionLockedAt(lockKey), jwtAuth.getToken())
                        && !SessionLockGate.admits(request)) {
                    log.debug("[OIDC] Refusing request while the session's screen is locked");
                    HospitalContextHolder.clear();
                    SecurityContextHolder.clearContext();
                    SessionLockGate.writeRefusal(response);
                    return;
                }

                // ── Tenant lifecycle gate (MVP-2), same semantics as the password path ──
                if (tenantLifecycleGate.isBlocked(context)) {
                    log.warn("[OIDC] Refusing request — user's organization is blocked by tenant lifecycle");
                    HospitalContextHolder.clear();
                    SecurityContextHolder.clearContext();
                    HospitalScopeResponses.writeTenantBlocked(response, tenantLifecycleGate.noticeFor(context));
                    return;
                }

                // ── Refused X-Hospital-Id (design Q3, option A) ───────────
                if (actingScopeResolver.answerRefusedHeader(context, response)) {
                    return;
                }

                // Touch on the way through so the OIDC user's window resets.
                idleSessionGate.touchIfHuman(context.getPrincipalUserId(), jwtAuth.getAuthorities());
            }
            filterChain.doFilter(request, response);
        } finally {
            if (populated) {
                HospitalContextHolder.clear();
            }
        }
    }

    /**
     * Whether the kill switch revokes the token. What counts is the sign-in at
     * the provider ({@code auth_time}): an access token the provider re-issued
     * after the cut-off still belongs to the session the switch ended. A token
     * without it is judged on its own issue time; one with neither is not
     * revoked, as on the password path.
     */
    private boolean revokedByKillSwitch(org.springframework.security.oauth2.jwt.Jwt token) {
        if (globalSessionRevocationService == null) {
            return false;
        }
        java.time.Instant signedInAt;
        try {
            signedInAt = token.getClaimAsInstant("auth_time");
        } catch (RuntimeException unreadable) {
            signedInAt = null;
        }
        if (signedInAt == null) {
            signedInAt = token.getIssuedAt();
        }
        return signedInAt != null && globalSessionRevocationService.revokes(java.util.Date.from(signedInAt));
    }

    /**
     * The principal name is {@code preferred_username}, falling back to
     * {@code email} then {@code sub} (see KeycloakJwtAuthenticationConverter),
     * so the lookup mirrors that order. One extra query per OIDC request —
     * the same price the legacy path already pays in
     * {@code CustomUserDetailsService.loadUserByUsername}.
     */
    private boolean localAccountBlocked(String principalName) {
        if (principalName == null || principalName.isBlank()) {
            return false;
        }
        return userRepository.findByUsernameIgnoreCase(principalName)
            .or(() -> userRepository.findByEmail(principalName.toLowerCase(java.util.Locale.ROOT)))
            .map(user -> !user.isActive() || user.isDeleted())
            .orElse(false);
    }
}
