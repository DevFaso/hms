package com.example.hms.security;

import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.context.ImpersonationContext;
import com.example.hms.security.context.ImpersonationContextHolder;
import com.example.hms.security.tenant.ActingScopeResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

import static com.example.hms.config.SecurityConstants.HEADER_STRING;
import static com.example.hms.config.SecurityConstants.TOKEN_PREFIX;

@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenProvider tokenProvider;
    private final TokenBlacklistService tokenBlacklistService;
    private final WsTicketService wsTicketService;
    private final HospitalUserDetailsService hospitalUserDetailsService;
    private final TenantLifecycleGate tenantLifecycleGate;
    private final ActingScopeResolver actingScopeResolver;
    private final GlobalSessionRevocationService globalSessionRevocationService;
    private final IdleSessionGate idleSessionGate;

    private static final Set<String> EXACT_SKIP_PATHS = Set.of(
        "/", "/index.html", "/favicon.ico",
        "/manifest.webmanifest", "/site.webmanifest",
        "/feature-flags"
    );

    private static final List<String> PREFIX_SKIP_PATHS = List.of(
        "/assets/", "/static/", "/dist/"
    );

    private static final int MAX_MISSING_PRINCIPAL_CACHE_SIZE = 2048;
    private static final long MISSING_PRINCIPAL_CACHE_TTL_MS = 30_000; // 30 seconds

    private final Set<String> missingPrincipalSubjects = ConcurrentHashMap.newKeySet();
    private final Deque<String> missingPrincipalOrder = new ConcurrentLinkedDeque<>();
    private final ConcurrentHashMap<String, Long> missingPrincipalTimestamps = new ConcurrentHashMap<>();

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        long start = System.nanoTime();
        // Logged on every request at trace: a secret path segment is masked first (QA D4712 review).
        String path = SensitivePaths.redact(request.getRequestURI());
        if (log.isTraceEnabled()) {
            log.trace("[JWT] Incoming path={} method={} thread={}", path, request.getMethod(),
                Thread.currentThread().getName());
        }

        try {
            // ── WebSocket ticket-based auth (T-38) ──
            // Tickets are reusable within their TTL so SockJS can hit /info and the
            // transport upgrade with the same value (see WsTicketService Javadoc).
            if (path != null && path.startsWith("/api/ws-chat")
                    && handleWsTicketAuth(request, response, filterChain, path)) {
                return;
            }

            String jwt = getJwtFromRequest(request);

            if (StringUtils.hasText(jwt)) {
                boolean continueChain = handleJwtAuthentication(request, response, path, jwt);
                if (!continueChain) {
                    return;
                }
            } else if (log.isTraceEnabled()) {
                log.trace("[JWT] No token on request path={}", path);
            }

            filterChain.doFilter(request, response);
        } catch (RuntimeException ex) {
            log.error("Could not set user authentication in security context", ex);
            // Whatever a gate had not finished checking, the request goes on
            // unauthenticated: never with an authentication set before it failed.
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
            ImpersonationContextHolder.clear();
            filterChain.doFilter(request, response);
        } finally {
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            HospitalContextHolder.clear();
            ImpersonationContextHolder.clear();
            if (log.isTraceEnabled()) {
                log.trace("[JWT] Completed filter for path={} in {}ms status={}", path, elapsed, response.getStatus());
            }
        }
    }

    /**
     * Handle WebSocket ticket-based authentication.
     * Returns {@code true} if the request was fully handled (authenticated or rejected),
     * or {@code false} if no ticket was present and normal JWT auth should proceed.
     */
    private boolean handleWsTicketAuth(HttpServletRequest request, HttpServletResponse response,
                                       FilterChain filterChain, String path) throws ServletException, IOException {
        String ticket = request.getParameter("ticket");
        if (!StringUtils.hasText(ticket)) {
            return false; // no ticket — fall through to JWT auth
        }
        WsTicketService.Session session = wsTicketService.redeem(ticket);
        if (session != null) {
            try {
                var userDetails = hospitalUserDetailsService.loadUserByUsername(session.username());
                if (!userDetails.isEnabled()) {
                    // Ticket-based handshake must respect the same email-verification
                    // gate as JWT auth. A redeemed ticket for an unverified or disabled
                    // account is not sufficient to attach role-based authorities.
                    // Username is redacted from the log line and from respondUnauthorized
                    // (defense-in-depth against log-aggregator misconfiguration / PII leak);
                    // the path + the ticket-issuance trail let ops correlate when needed.
                    log.warn("[WS-TICKET] Refusing ticket for a disabled/unverified account on path={}", path);
                    respondUnauthorized(response);
                    return true;
                }
                if (userDetails.isPasswordChangeRequired()) {
                    // Same rule as a bearer (PasswordChangeGate): a temporary
                    // password opens no chat until the holder sets their own.
                    log.debug("[WS-TICKET] Refusing ticket until the account sets its own password on path={}", path);
                    PasswordChangeGate.writeRefusal(response);
                    return true;
                }
                // The socket acts as the session the ticket was issued to: its roles that the
                // account still holds (SessionRoles.stillHeld, the rule of every continued
                // session), never every role of the account; its hospital rides along as the
                // authentication's details (WsTicketScope) for the subscription checks.
                List<String> roles = SessionRoles.stillHeld(session.roles(), userDetails.getAuthorities().stream()
                        .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                        .toList()).roles();
                if (roles.isEmpty()) {
                    log.debug("[WS-TICKET] Refusing a ticket whose session roles the account no longer holds on path={}",
                            path);
                    respondUnauthorized(response);
                    return true;
                }
                var auth = org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                        userDetails, null, org.springframework.security.core.authority.AuthorityUtils
                                .createAuthorityList(roles.toArray(String[]::new)));
                auth.setDetails(new WsTicketScope(session.hospitalId()));
                SecurityContextHolder.getContext().setAuthentication(auth);
                log.debug("[WS-TICKET] Authenticated via ticket on path={}", path);
                filterChain.doFilter(request, response);
                return true;
            } catch (Exception ex) {
                log.warn("[WS-TICKET] Failed to load the ticket's user: {}", ex.getClass().getSimpleName());
            }
        }
        log.warn("[WS-TICKET] Invalid or expired ticket on path={}", path);
        respondUnauthorized(response);
        return true;
    }

    /**
     * MVP-7: returns {@code true} when the token's {@code iat} claim is
     * older than the global revocation timestamp. Tolerates tokens without
     * an iat claim (treats them as not-revoked) and exceptions during
     * extraction (treats them as not-revoked, so a parser hiccup never
     * locks every user out — the {@link #tokenProvider#validateToken}
     * call already guarded structural validity).
     */
    private boolean isRevokedByGlobalIat(String jwt) {
        // The one rule, shared with the MFA challenge and refresh paths.
        try {
            return globalSessionRevocationService.revokes(tokenProvider.getIssuedAt(jwt));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private boolean handleJwtAuthentication(HttpServletRequest request, HttpServletResponse response,
                                            String path, String jwt) {
        String extractedSubject = safeExtractSubject(jwt);

        if (isKnownMissingPrincipal(extractedSubject)) {
            log.debug("[JWT] Short-circuiting cached missing user on path={}", path);
            respondUnauthorized(response);
            return false;
        }

        if (tokenProvider.validateToken(jwt)) {
            return handleValidatedToken(request, response, path, jwt, extractedSubject);
        } else {
            // Do NOT log the raw Authorization header — even an invalid/expired token
            // still embeds the user's subject claim and could be a partial credential
            // leak through log aggregators. Log only the structural facts (was the
            // header present, did it start with "Bearer ", and the token length) so
            // ops can distinguish "no auth header" from "garbled header" from
            // "expired token" without ever shipping token bytes off the box.
            String rawHeader = request.getHeader(HEADER_STRING);
            boolean prefixOk = rawHeader != null && rawHeader.startsWith(TOKEN_PREFIX);
            int tokenLen = prefixOk ? rawHeader.length() - TOKEN_PREFIX.length() : 0;
            // DEBUG: an expired token (routine, the portal refreshes) lands here too;
            // JwtTokenProvider#validateToken already logs the probing-shaped rejections at WARN.
            log.debug("[JWT] Token provided but invalid for path={} headerPresent={} headerPrefixOk={} tokenLen={}",
                path, rawHeader != null, prefixOk, tokenLen);
        }
        return true;
    }

    /**
     * The token itself was revoked (logout, refresh rotation), or the sign-in
     * session it belongs to was ended (QA D2184: logout, lock-screen lockout),
     * which also covers an access token a refresh superseded and the logout
     * never saw. Both are lookups in the same store.
     */
    private boolean isRevokedTokenOrSession(String jwt, String path) {
        String jti = tokenProvider.getJtiFromToken(jwt);
        if (jti != null && tokenBlacklistService.isBlacklisted(jti)) {
            // DEBUG, not WARN. "Fires only on a rejection" is not the same as "fires rarely":
            // a stale browser tab polling with a revoked token hits this once per REQUEST, which
            // on a SockJS poll cycle is thousands of lines a day from one client. Making it WARN
            // would have clawed back a slice of the volume reduction this change exists for, and
            // the trigger is client-controlled. The gap this leaves on dev — a blacklist
            // rejection with no line at INFO — is real and recorded in tasklist.md; the fix is a
            // warn-once-per-jti path like isKnownMissingPrincipal's, not a blanket level change.
            log.debug("[JWT] Token jti={} is blacklisted, rejecting on path={}", jti, path);
            return true;
        }
        if (tokenBlacklistService.isSessionRevoked(tokenProvider.getSessionId(jwt))) {
            log.debug("[JWT] Token's session was revoked, rejecting on path={}", path);
            return true;
        }
        return false;
    }

    /**
     * Extracted from {@link #handleJwtAuthentication} (PR #228 SonarCloud
     * review — was driving cognitive complexity past the 15 threshold).
     * Runs the post-validation gates in order: token and session revocation
     * ({@link #isRevokedTokenOrSession}), global revocation (MVP-7),
     * authentication, and tenant lifecycle (MVP-2). Each gate that rejects
     * writes the unauthorized response and returns false; on success the
     * filter chain continues.
     */
    private boolean handleValidatedToken(
        HttpServletRequest request, HttpServletResponse response,
        String path, String jwt, String extractedSubject
    ) {
        if (isRevokedTokenOrSession(jwt, path)) {
            respondUnauthorized(response);
            return false;
        }

        // ── Global session revocation gate (MVP-7) ─────────────────────
        // Force-logout-all bumps `globalMinTokenIat` to "now"; any token
        // issued before that instant is rejected. Cached + refreshed every
        // 30 s by GlobalSessionRevocationService so this stays a hot path.
        if (isRevokedByGlobalIat(jwt)) {
            log.warn("[JWT] Token rejected by global session revocation on path={}", path);
            respondUnauthorized(response);
            return false;
        }

        if (log.isTraceEnabled()) {
            log.trace("[JWT] Token present and valid (len={})", jwt.length());
        }
        if (!applyAuthentication(jwt, request, extractedSubject)) {
            respondUnauthorized(response);
            return false;
        }

        HospitalContext context = HospitalContextHolder.getContextOrEmpty();
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        // ── MFA challenge token (MfaChallengeScope) ─────────────────────
        // It proves the password and nothing more, so outside the MFA step
        // it is no authentication at all: the request goes on as if no token
        // had been sent, and an endpoint that needs a caller answers 401.
        boolean challenge = MfaChallengeScope.isChallengeSession(authentication);
        if (challenge && leaveChallengeAnonymous(request, path)) {
            return true;
        }

        // ── Idle session timeout gate (v1.0 row 7) ───────────────────────
        // Reject requests where the user has gone idle past the configured
        // window. Service-to-server clients (FHIR / HL7 / CDS / DHIS2 /
        // partner webhook) bypass via the role carve-out inside the gate.
        // Sits AFTER applyAuthentication so we have a stable userId UUID,
        // and BEFORE the tenant-lifecycle gate so an idle clinician sees
        // an idle 401 (not a 423 tenant-blocked) when both apply.
        // The challenge is no session either: its token lives five minutes
        // and the login that minted it touched no idle window, so it is
        // neither held to one nor allowed to extend one.
        // A support session is the super admin's: it is held to the
        // impersonator's own window (the id the verified token carries, see
        // applyAuthentication), and the target account's is left alone.
        ImpersonationContext supportSession = ImpersonationContextHolder.get().orElse(null);
        if (!challenge && isIdle(supportSession, context, authentication)) {
            log.warn("[JWT] Refusing request on path={} — user has been idle past the configured window", path);
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
            ImpersonationContextHolder.clear();
            respondIdleTimeout(response);
            return false;
        }

        // ── Password change first (PasswordChangeGate) ──────────────────
        // An account on a temporary password sets its own password before
        // anything else: every other request is refused here,
        // whatever the client does. The challenge token is no session and
        // is already confined to the MFA step.
        if (!challenge && PasswordChangeGate.applies(authentication) && !PasswordChangeGate.admits(request)) {
            log.debug("[JWT] Refusing request on path={} until the account sets its own password", path);
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
            ImpersonationContextHolder.clear();
            PasswordChangeGate.writeRefusal(response);
            return false;
        }

        // ── Locked screen (SessionLockGate) ─────────────────────────────
        // The session's screen is locked: until its holder authenticates
        // again it may only unlock, read who it is, refresh and sign out.
        if (!challenge && tokenBlacklistService.isSessionLocked(tokenProvider.getSessionId(jwt))
                && !SessionLockGate.admits(request)) {
            log.debug("[JWT] Refusing request on path={} while the session's screen is locked", path);
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
            ImpersonationContextHolder.clear();
            SessionLockGate.writeRefusal(response);
            return false;
        }

        // ── Tenant lifecycle gate (MVP-2) ────────────────────────────────
        // After authentication has populated the HospitalContext, refuse
        // requests whose user is attached to an org in a non-active state
        // (SUSPENDED / ARCHIVED / PENDING_PURGE / PURGED). Super admins
        // bypass — they need cross-tenant access to manage these orgs.
        if (tenantLifecycleGate.isBlocked(context)) {
            log.warn("[JWT] Refusing request on path={} — user's organization is blocked by tenant lifecycle", path);
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
            ImpersonationContextHolder.clear();
            HospitalScopeResponses.writeTenantBlocked(response, tenantLifecycleGate.noticeFor(context));
            return false;
        }

        // ── Refused X-Hospital-Id (design Q3, option A) ─────────────────
        // A hospital the caller may not act at, named explicitly, is refused
        // before any controller runs — never silently replaced by another
        // hospital. The refusal is audited (hourly per actor, hospital and
        // reason) and the 403 carries the reason, so the portal re-reads its
        // scope on a stale chip (NO_LONGER_PERMITTED).
        if (actingScopeResolver.answerRefusedHeader(context, response)) {
            ImpersonationContextHolder.clear();
            return false;
        }

        // Touch the idle window only after every other gate has passed —
        // a rejected request must not extend the user's session.
        if (!challenge) {
            if (supportSession != null) {
                idleSessionGate.touchSupportSession(supportSession.impersonatorUserId());
            } else {
                idleSessionGate.touchIfHuman(context.getPrincipalUserId(),
                    authentication == null ? null : authentication.getAuthorities());
            }
        }
        return true;
    }

    /** Whose idle window the request is held to: the impersonator's in a support session, else the caller's own. */
    private boolean isIdle(ImpersonationContext supportSession, HospitalContext context, Authentication authentication) {
        if (supportSession != null) {
            return idleSessionGate.shouldRejectSupportSession(supportSession.impersonatorUserId());
        }
        return idleSessionGate.shouldReject(context.getPrincipalUserId(),
            authentication == null ? null : authentication.getAuthorities());
    }

    /**
     * A challenge session outside the MFA step ({@link MfaChallengeScope#admits})
     * is dropped, and the request goes on unauthenticated. Returns whether it
     * was dropped.
     */
    private boolean leaveChallengeAnonymous(HttpServletRequest request, String path) {
        if (MfaChallengeScope.admits(request)) {
            return false;
        }
        // DEBUG for the same reason as the blacklist rejection above: a client holding a
        // challenge-scoped token can repeat this on every request.
        log.debug("[JWT] MFA challenge token outside the MFA step on path={}; request left anonymous", path);
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        ImpersonationContextHolder.clear();
        return true;
    }

    private String getJwtFromRequest(HttpServletRequest request) {
        // 1. Standard Authorization header
        String bearerToken = request.getHeader(HEADER_STRING);
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith(TOKEN_PREFIX)) {
            return bearerToken.substring(TOKEN_PREFIX.length());
        }
        // 2. WebSocket handshake paths now use single-use ticket auth (T-38)
        //    handled earlier in doFilterInternal. No JWT query-param fallback needed.
        return null;
    }

    private boolean applyAuthentication(String jwt, HttpServletRequest request, String extractedSubject) {
        try {
            Authentication authentication = tokenProvider.getAuthenticationFromJwt(jwt);
            // The one live computation (ActingScopeResolver), then the header.
            HospitalContext context = tokenProvider.extractHospitalContext(jwt, authentication);
            context = actingScopeResolver.withHeader(context, request);
            // Q10, option A: a token still asserting ROLE_SUPER_ADMIN for a
            // caller with no live SUPER_ADMIN assignment loses it, and the
            // roles it inherited, on this request — not at refresh.
            authentication = SuperAdminAuthorities.reconcile(authentication, context);
            log.debug("[JWT] Setting authentication authorities={}", authentication.getAuthorities());

            SecurityContextHolder.getContext().setAuthentication(authentication);
            HospitalContextHolder.setContext(context);
            tokenProvider.extractImpersonationContext(jwt)
                .ifPresent(ImpersonationContextHolder::set);
            forgetMissingPrincipal(extractedSubject);
            return true;
        } catch (UsernameNotFoundException missingPrincipal) {
            handleMissingPrincipal(jwt, extractedSubject, missingPrincipal);
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
            ImpersonationContextHolder.clear();
            return false;
        } catch (DisabledException disabled) {
            // The JWT is signed and unexpired but belongs to a user whose account is
            // disabled (most commonly: email not yet verified). Refuse the request rather
            // than letting the generic catch-all in doFilterInternal pass it through
            // unauthenticated.
            //
            // Subject + DisabledException.getMessage() are kept out of the log line
            // (the message is already generic; the subject is PII). Operators who
            // need to investigate can correlate via the JTI from the request log.
            log.warn("[JWT] Rejecting token for a disabled/unverified principal.");
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
            ImpersonationContextHolder.clear();
            return false;
        } catch (org.springframework.security.authentication.CredentialsExpiredException beforePasswordChange) {
            // QA D114: issued before the account's last password change.
            log.warn("[JWT] Rejecting a token issued before the last password change.");
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
            ImpersonationContextHolder.clear();
            return false;
        } catch (BadCredentialsException notAnAccessToken) {
            // A refresh token presented as a bearer (TokenUse), or a token whose
            // support-session claims are incomplete: 401, it is no session.
            log.warn("[JWT] Rejecting a token that is not a well-formed access token.");
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
            ImpersonationContextHolder.clear();
            return false;
        }
    }

    private void forgetMissingPrincipal(String subject) {
        if (!StringUtils.hasText(subject)) {
            return;
        }

        if (missingPrincipalSubjects.remove(subject)) {
            missingPrincipalOrder.remove(subject);
            missingPrincipalTimestamps.remove(subject);
            if (log.isDebugEnabled()) {
                log.debug("[JWT] Removed a subject from the missing-principal cache after successful authentication");
            }
        }
    }

    private void handleMissingPrincipal(String jwt, String knownSubject, UsernameNotFoundException ex) {
        String subject = StringUtils.hasText(knownSubject) ? knownSubject : safeExtractSubject(jwt);
        if (!StringUtils.hasText(subject)) {
            log.debug("[JWT] Skipping token for missing principal (unable to extract subject): {}", ex.getMessage());
            return;
        }

        if (missingPrincipalSubjects.add(subject)) {
            rememberMissingPrincipal(subject);
            // Subject is a username — kept out of the warn log (defense-in-depth
            // against PII bleed into log aggregators). At trace level a follow-up
            // line carries the subject for deep debugging in dev only.
            log.warn("[JWT] Ignoring token for a missing user (suppressing future warnings).");
            if (log.isTraceEnabled()) {
                log.trace("[JWT] First missing-user record");
            }
        } else if (log.isTraceEnabled()) {
            log.trace("[JWT] Already warned about a missing user, suppressing log");
        }
    }

    private void rememberMissingPrincipal(String subject) {
        missingPrincipalOrder.addLast(subject);
        missingPrincipalTimestamps.put(subject, System.currentTimeMillis());
        while (missingPrincipalOrder.size() > MAX_MISSING_PRINCIPAL_CACHE_SIZE) {
            String removed = missingPrincipalOrder.pollFirst();
            if (removed != null) {
                missingPrincipalSubjects.remove(removed);
                missingPrincipalTimestamps.remove(removed);
            }
        }
    }

    private String safeExtractSubject(String jwt) {
        if (!StringUtils.hasText(jwt)) {
            return null;
        }
        try {
            return tokenProvider.getUsernameFromJWT(jwt);
        } catch (RuntimeException extractionFailure) {
            if (log.isDebugEnabled()) {
                log.debug("[JWT] Unable to extract subject from token: {}", extractionFailure.getMessage());
            }
            return null;
        }
    }

    private boolean isKnownMissingPrincipal(String subject) {
        if (!StringUtils.hasText(subject) || !missingPrincipalSubjects.contains(subject)) {
            return false;
        }
        
        // Check if the cached entry has expired
        Long timestamp = missingPrincipalTimestamps.get(subject);
        if (timestamp != null && System.currentTimeMillis() - timestamp > MISSING_PRINCIPAL_CACHE_TTL_MS) {
            // Entry expired, remove from cache
            log.debug("[JWT] Missing principal cache entry expired");
            forgetMissingPrincipal(subject);
            return false;
        }
        
        return true;
    }

    private void respondUnauthorized(HttpServletResponse response) {
        if (!response.isCommitted()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setHeader("WWW-Authenticate", "Bearer realm=\"Hospital\"");
        }
        if (log.isTraceEnabled()) {
            log.trace("[JWT] Responded 401 for a missing user");
        }
    }

    /**
     * 401 with a {@code WWW-Authenticate: ... error_description="idle_timeout"}
     * challenge so the frontend interceptor can render a session-timed-out
     * toast instead of the generic "session ended" message.
     */
    private void respondIdleTimeout(HttpServletResponse response) {
        if (!response.isCommitted()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setHeader("WWW-Authenticate", IdleSessionGate.WWW_AUTHENTICATE_CHALLENGE);
        }
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (!StringUtils.hasText(uri)) {
            return false;
        }

        if (EXACT_SKIP_PATHS.contains(uri)) {
            return true;
        }

        // Logout reads the bearer itself and only ever revokes what it is
        // handed. Running this filter first would answer a valid-but-refused
        // bearer (idle window passed, tenant suspended, already blacklisted,
        // revoked by a global IAT) with a 401/423 before the controller runs,
        // and the refresh token the client hands back would never be revoked.
        if ("POST".equalsIgnoreCase(request.getMethod())
                && uri.equals(request.getContextPath() + "/auth/logout")) {
            return true;
        }

        return PREFIX_SKIP_PATHS.stream().anyMatch(uri::startsWith);
    }
}
