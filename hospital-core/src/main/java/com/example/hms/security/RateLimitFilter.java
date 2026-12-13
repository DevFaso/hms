package com.example.hms.security;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.lang.NonNull;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rate-limiting filter for authentication endpoints using Bucket4j token-bucket algorithm.
 * <p>
 * Only applies to auth-related paths ({@code /api/auth/**}).
 * Authenticated requests are rate-limited per username; anonymous requests per IP.
 * When the limit is exceeded the filter returns {@code 429 Too Many Requests}.
 *
 * <p>Anonymous requests to the credential endpoints (sign-in, password reset,
 * username reminder, activation codes) also draw from a smaller bucket per
 * client address, so one client cannot try many names or send many codes.
 * That bucket applies only where the client's address is known: a direct
 * connection, or a deployment that told {@link ClientAddress} how its edge
 * reports the client ({@code app.audit.trusted-proxies},
 * {@code app.audit.client-address-header}). Behind an edge nobody described,
 * every caller shares the edge's address, and a per-client limit on it would
 * refuse a whole region at once.
 *
 * <p>Configuration:
 * <ul>
 *   <li>{@code app.rate-limit.requests-per-minute} — default 30 (for auth endpoints)</li>
 *   <li>{@code app.rate-limit.anonymous-requests-per-minute} — default 20, the per-client
 *       bucket of the anonymous credential endpoints</li>
 *   <li>{@code app.rate-limit.trust-proxy} — default false; true says the forwarded
 *       address is the client's even when {@link ClientAddress} was not configured</li>
 * </ul>
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Set<String> RATE_LIMITED_PREFIXES = Set.of(
            "/api/auth/login",
            "/api/auth/register",
            "/api/auth/token/refresh",
            "/api/auth/mfa/verify",
            // D2001: the endpoints that check a signed-in user's own password
            // (the lock screen, the current password of a change, the forced
            // setup, the e-mail change). Each also counts in the account's
            // sign-in bucket (LoginAttemptService#checkPassword).
            "/api/auth/verify-password",
            "/api/auth/me/change-password",
            "/api/auth/me/complete-setup",
            "/api/auth/me/change-email",
            "/api/auth/me/login-preferences",
            "/api/auth/password",
            // Anonymous and able to send an SMS or an e-mail: the username
            // reminder. The service adds a cooldown per account.
            "/api/auth/username",
            // The MFA step-up endpoints (a code in X-Mfa-Token): enrolment or
            // replacement, and rewriting the MFA records. MfaService also locks
            // the step-up per user after repeated wrong codes.
            "/api/auth/mfa/enroll",
            "/api/auth/credentials/mfa",
            // D2000: the recovery-contact routes, whose send-code texts or mails a
            // code (a paid SMS for a phone). The service adds a per-contact
            // cooldown and an hourly cap per user on top of this bucket.
            "/api/auth/credentials/recovery",
            // Anonymous and able to send an SMS or an e-mail (QA D418): per IP
            // here, per assignment in AuthController.
            "/api/auth/resend-verification",
            // The legacy reset pair (QA D787): the request sends an e-mail or an
            // SMS to the named account; the confirm takes a token. The current
            // ones are under /api/auth/password above.
            "/api/auth/request-reset",
            "/api/auth/reset-password",
            // Anonymous and taking a one-time code (QA D1123): the assignment
            // view, the code check by reference and the code check by phone.
            "/api/assignments/public"
    );

    /**
     * The anonymous endpoints that check a credential or send a code or a link:
     * they also draw from the per-client {@link #anonymousRequestsPerMinute} bucket.
     */
    private static final Set<String> ANONYMOUS_CREDENTIAL_PREFIXES = Set.of(
            "/api/auth/login",
            "/api/auth/register",
            "/api/auth/mfa/verify",
            "/api/auth/password",
            "/api/auth/username",
            "/api/auth/resend-verification",
            "/api/auth/request-reset",
            "/api/auth/reset-password",
            "/api/assignments/public"
    );

    private final int requestsPerMinute;
    private final int anonymousRequestsPerMinute;
    private final boolean trustProxy;
    private final Map<String, BucketEntry> buckets = new ConcurrentHashMap<>();

    /** The general bucket only (the anonymous one gets the same size). */
    public RateLimitFilter(int requestsPerMinute, boolean trustProxy) {
        this(requestsPerMinute, requestsPerMinute, trustProxy);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public RateLimitFilter(
            @Value("${app.rate-limit.requests-per-minute:30}") int requestsPerMinute,
            @Value("${app.rate-limit.anonymous-requests-per-minute:20}") int anonymousRequestsPerMinute,
            @Value("${app.rate-limit.trust-proxy:false}") boolean trustProxy) {
        this.requestsPerMinute = requestsPerMinute;
        this.anonymousRequestsPerMinute = anonymousRequestsPerMinute;
        this.trustProxy = trustProxy;
        log.info("[RATE-LIMIT] Auth endpoints: {} requests/minute, anonymous credential requests: {}/minute per client,"
                + " trustProxy={}", requestsPerMinute, anonymousRequestsPerMinute, trustProxy);
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String user = authenticatedName();
        String client = user == null ? knownClient(request) : null;
        String key = user != null ? "user:" + user
                : "ip:" + (client != null ? client : request.getRemoteAddr());
        if (!consume(key, requestsPerMinute)) {
            refuse(request, response, key);
            return;
        }
        if (client != null && isAnonymousCredentialPath(request.getRequestURI())) {
            String anonymousKey = "anon:" + client;
            if (!consume(anonymousKey, anonymousRequestsPerMinute)) {
                refuse(request, response, anonymousKey);
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    private boolean consume(String key, int perMinute) {
        BucketEntry entry = buckets.computeIfAbsent(key, k -> new BucketEntry(createBucket(perMinute)));
        entry.lastAccessed = Instant.now();
        return entry.bucket.tryConsume(1);
    }

    private static void refuse(HttpServletRequest request, HttpServletResponse response, String key)
            throws IOException {
        // The key kind only: a "user:" key would put the username in the log.
        log.warn("[RATE-LIMIT] 429 for {} key path={}", key.startsWith("user:") ? "user" : key,
            SensitivePaths.redact(request.getRequestURI()));
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", "60");
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"Too many requests. Please try again later.\"}");
    }

    static boolean isAnonymousCredentialPath(String path) {
        return path != null && ANONYMOUS_CREDENTIAL_PREFIXES.stream().anyMatch(path::startsWith);
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        String path = request.getRequestURI();
        // Only rate-limit auth endpoints
        return RATE_LIMITED_PREFIXES.stream().noneMatch(path::startsWith);
    }

    private static String authenticatedName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal())) {
            return auth.getName();
        }
        return null;
    }

    /**
     * The caller's own address, when it can be known: the connection's when it
     * comes from outside our network; behind our own hops, the address
     * {@link ClientAddress} reads (never the caller's own claim at the left of
     * the forwarded chain), but only when the deployment described its edge or
     * {@code trust-proxy} says the forwarded address is the client's. Otherwise
     * {@code null}: the address could be the edge's, shared by every caller.
     */
    private String knownClient(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        boolean direct = peer != null && !ClientAddress.isOurOwn(peer);
        if (!direct && !trustProxy && !ClientAddress.isConfigured()) {
            return null;
        }
        return ClientAddress.of(request);
    }

    private static Bucket createBucket(int perMinute) {
        return Bucket.builder()
                .addLimit(Bandwidth.builder()
                        .capacity(perMinute)
                        .refillGreedy(perMinute, Duration.ofMinutes(1))
                        .build())
                .build();
    }

    /** Evict stale bucket entries every 5 minutes to prevent unbounded memory growth. */
    @Scheduled(fixedRate = 300_000)
    public void evictStaleBuckets() {
        Instant cutoff = Instant.now().minus(Duration.ofMinutes(5));
        int before = buckets.size();
        buckets.entrySet().removeIf(e -> e.getValue().lastAccessed.isBefore(cutoff));
        int evicted = before - buckets.size();
        if (evicted > 0) {
            log.debug("[RATE-LIMIT] Evicted {} stale bucket entries", evicted);
        }
    }

    private static class BucketEntry {
        final Bucket bucket;
        volatile Instant lastAccessed;

        BucketEntry(Bucket bucket) {
            this.bucket = bucket;
            this.lastAccessed = Instant.now();
        }
    }
}
