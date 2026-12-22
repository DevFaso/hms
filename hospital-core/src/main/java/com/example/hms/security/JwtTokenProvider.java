package com.example.hms.security;

import com.example.hms.security.auth.TenantRoleAssignment;
import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.tenant.ActingScopeResolver;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import javax.crypto.SecretKey;
import java.security.Key;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.example.hms.config.SecurityConstants.AMR_OTP;
import static com.example.hms.config.SecurityConstants.AMR_PASSWORD;
import static com.example.hms.config.SecurityConstants.CLAIM_AMR;
import static com.example.hms.config.SecurityConstants.CLAIM_OTP_AT;
import static com.example.hms.config.SecurityConstants.CLAIM_IMPERSONATOR_USERNAME;
import static com.example.hms.config.SecurityConstants.CLAIM_IMPERSONATOR_USER_ID;
import static com.example.hms.config.SecurityConstants.CLAIM_IS_HOSPITAL_ADMIN;
import static com.example.hms.config.SecurityConstants.CLAIM_IS_SUPER_ADMIN;
import static com.example.hms.config.SecurityConstants.CLAIM_PERMITTED_DEPARTMENT_IDS;
import static com.example.hms.config.SecurityConstants.CLAIM_PERMITTED_HOSPITAL_IDS;
import static com.example.hms.config.SecurityConstants.CLAIM_PERMITTED_ORGANIZATION_IDS;
import static com.example.hms.config.SecurityConstants.CLAIM_PRIMARY_HOSPITAL_ID;
import static com.example.hms.config.SecurityConstants.CLAIM_PRIMARY_ORGANIZATION_ID;
import static com.example.hms.config.SecurityConstants.ROLE_DOCTOR;
import static com.example.hms.config.SecurityConstants.ROLE_HOSPITAL_ADMIN;
import static com.example.hms.config.SecurityConstants.ROLE_NURSE;
import static com.example.hms.config.SecurityConstants.ROLE_PATIENT;
import static com.example.hms.config.SecurityConstants.ROLE_SUPER_ADMIN;

@Slf4j
@Component
public class JwtTokenProvider {

    private static final String ROLES_CLAIM = "roles";
    private static final String ROLE_PREFIX = "ROLE_";
    /** What a token minted after a verified TOTP code asserts (RFC 8176): a password, then a one-time password. */
    private static final List<String> SECOND_FACTOR_AMR = List.of(AMR_PASSWORD, AMR_OTP);
    private static final long CLOCK_SKEW_SECONDS = 60;

    /**
     * How long a verified TOTP code counts for a legacy session (AC-13): 48 h,
     * the realm's Authenticator Reference max age, so both auth paths
     * re-challenge on the same clock. A session itself ends sooner
     * ({@link SessionLifetime}; the realm's SSO max lifespan).
     */
    @Value("${app.mfa.second-factor-max-age-seconds:172800}")
    private long secondFactorMaxAgeSeconds = 172_800L;

    /** The roles a user picked at login, carried by the MFA challenge token to the session it opens. */
    static final String MFA_SELECTED_ROLES_CLAIM = "sel_roles";

    /**
     * QA D2184: the sign-in session a token belongs to. Every access and
     * refresh token one sign-in mints, and every pair its refresh chain
     * rotates to, carries the same value, so logout revokes the whole family
     * ({@link TokenBlacklistService#revokeSession}), not only the tokens it is shown.
     */
    public static final String SESSION_ID_CLAIM = "sid";

    /**
     * When the session a refresh token belongs to was signed in to (OIDC
     * {@code auth_time}, epoch seconds). Set at sign-in and carried unchanged by
     * every rotation, so {@link SessionLifetime} can end the session a fixed
     * time after it, however often it is refreshed.
     */
    public static final String SIGNED_IN_AT_CLAIM = "auth_time";

    private final HospitalUserDetailsService userDetailsService;
    private final TenantRoleAssignmentAccessor tenantRoleAssignmentAccessor;

    @Value("${app.jwt.secret}")
    private String jwtSecret;

    @Value("${app.jwt.access-token-expiration-ms}")
    private long accessTokenExpirationMs;

    @Value("${app.jwt.refresh-token-expiration-ms}")
    private long refreshTokenExpirationMs;

    @Value("${app.jwt.private-key:}")
    private String rsaPrivateKeyPem;

    @Value("${app.jwt.public-key:}")
    private String rsaPublicKeyPem;

    @Value("${app.jwt.previous-public-key:}")
    private String previousPublicKeyPem;

    /** Signing key — either HMAC SecretKey or RSA PrivateKey. */
    private Key signingKey;

    /** Verification key — either HMAC SecretKey or RSA PublicKey. */
    @Getter
    private Key verificationKey;

    /** Current RSA public key (null when using HMAC). */
    @Getter
    private RSAPublicKey rsaPublicKey;

    /** Previous RSA public key for rotation grace period (null when not set). */
    @Getter
    private RSAPublicKey previousRsaPublicKey;

    /** True when using RS256, false for HMAC-SHA256. */
    @Getter
    private boolean asymmetric;

    public JwtTokenProvider(HospitalUserDetailsService userDetailsService,
                             TenantRoleAssignmentAccessor tenantRoleAssignmentAccessor) {
        this.userDetailsService = userDetailsService;
        this.tenantRoleAssignmentAccessor = tenantRoleAssignmentAccessor;
    }

    @PostConstruct
    public void init() {
        // Zero or less would make every proof stale at once: every provider
        // user refused, every refresh sent back to sign-in, nothing logged.
        if (secondFactorMaxAgeSeconds <= 0) {
            throw new IllegalStateException("app.mfa.second-factor-max-age-seconds must be positive, was "
                + secondFactorMaxAgeSeconds);
        }
        if (StringUtils.hasText(rsaPrivateKeyPem) && StringUtils.hasText(rsaPublicKeyPem)) {
            initAsymmetric();
        } else {
            initHmac();
        }
    }

    private void initAsymmetric() {
        try {
            PrivateKey privateKey = loadPrivateKey(rsaPrivateKeyPem);
            this.rsaPublicKey = (RSAPublicKey) loadPublicKey(rsaPublicKeyPem);
            this.signingKey = privateKey;
            this.verificationKey = this.rsaPublicKey;
            this.asymmetric = true;

            if (StringUtils.hasText(previousPublicKeyPem)) {
                this.previousRsaPublicKey = (RSAPublicKey) loadPublicKey(previousPublicKeyPem);
                log.info("RS256 JWT configured with key rotation — previous public key loaded");
            }

            log.info("JWT configured with RS256 asymmetric signing (RSA key size={} bits)",
                    rsaPublicKey.getModulus().bitLength());
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize RSA keys for JWT signing", e);
        }
    }

    private void initHmac() {
        String value = Objects.requireNonNull(jwtSecret, "app.jwt.secret is required");
        byte[] keyBytes = JwtSecretBytes.decode(value);

        if (keyBytes.length < 32) { // 256 bits
            throw new IllegalStateException(
                "app.jwt.secret must be >= 256 bits. Use 'base64:<key>' or 'hex:<key>' (32+ bytes). " +
                    "Current length=" + keyBytes.length + " bytes.");
        }

        SecretKey hmacKey = Keys.hmacShaKeyFor(keyBytes);
        this.signingKey = hmacKey;
        this.verificationKey = hmacKey;
        this.asymmetric = false;
        String active = Optional.ofNullable(System.getProperty("spring.profiles.active")).orElse("(sys-prop none)");
        log.info("JWT configured with HMAC-SHA256 ({} bytes) activeProfile={}", keyBytes.length, active);
    }

    static PrivateKey loadPrivateKey(String pem) throws java.security.GeneralSecurityException {
        String base64 = pem
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s+", "");
        byte[] decoded = Base64.getDecoder().decode(base64);
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(decoded);
        return KeyFactory.getInstance("RSA").generatePrivate(spec);
    }

    static PublicKey loadPublicKey(String pem) throws java.security.GeneralSecurityException {
        String base64 = pem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s+", "");
        byte[] decoded = Base64.getDecoder().decode(base64);
        X509EncodedKeySpec spec = new X509EncodedKeySpec(decoded);
        return KeyFactory.getInstance("RSA").generatePublic(spec);
    }

    /**
     * Build a configured JWT parser using the current verification key.
     * Supports both HMAC (SecretKey) and RSA (PublicKey) modes.
     * When key rotation is active, also accepts the previous public key.
     */
    private io.jsonwebtoken.JwtParser jwtParser() {
        var builder = Jwts.parser();
        if (verificationKey instanceof SecretKey sk) {
            builder.verifyWith(sk);
        } else if (verificationKey instanceof PublicKey pk) {
            builder.verifyWith(pk);
            if (previousRsaPublicKey != null) {
                // jjwt key locator for rotation: try current first, fallback to previous
                // For simplicity we use the current key; rotation validation is handled separately
            }
        }
        return builder.build();
    }

    /**
     * Parse and verify claims, trying the previous RSA key if the current one fails (rotation support).
     */
    private Claims parseClaimsWithRotation(String token) {
        try {
            return jwtParser().parseSignedClaims(token).getPayload();
        } catch (JwtException e) {
            if (previousRsaPublicKey != null) {
                return Jwts.parser().verifyWith(previousRsaPublicKey).build()
                        .parseSignedClaims(token).getPayload();
            }
            throw e;
        }
    }

    public String generateAccessToken(TokenUserDescriptor descriptor) {
        return generateAccessToken(descriptor, null);
    }

    /**
     * An access token for the descriptor. {@code secondFactorAt} is when a TOTP
     * code was verified for this session ({@code null}: never): while it is
     * within {@link #secondFactorMaxAgeSeconds} the token is stamped
     * {@code amr: ["pwd", "otp"]} and {@code otp_at} (provider plan AC-13).
     * Only a caller that has just verified a code, or that carries the time a
     * refresh token was minted with, may pass a time.
     */
    public String generateAccessToken(TokenUserDescriptor descriptor, Instant secondFactorAt) {
        return generateAccessToken(descriptor, secondFactorAt, null);
    }

    /**
     * {@link #generateAccessToken(TokenUserDescriptor, Instant)} for the sign-in
     * session {@code sessionId} ({@link #SESSION_ID_CLAIM}). Every production
     * caller that opens or continues a session passes one (guarded by
     * SessionIdMintingGuardTest), so logout can revoke the family.
     */
    public String generateAccessToken(TokenUserDescriptor descriptor, Instant secondFactorAt, String sessionId) {
        Objects.requireNonNull(descriptor, "descriptor is required");
        UUID userId = descriptor.userId();

        // The roles the caller decided, and only those: an empty set mints
        // no role, never one looked up from the account's assignments.
        List<String> roles = descriptorRoles(descriptor);

        log.debug("✅ Roles for token: {}", roles);
        Date now = new Date();
        Date expiryDate = new Date(Math.min(now.getTime() + accessTokenExpirationMs,
            proofDeadlineMs(secondFactorAt, now.getTime())));
        Map<String, Object> claims = buildTenantClaims(userId, roles);
        claims.put(ROLES_CLAIM, roles);
        if (userId != null) {
            claims.put("uid", userId.toString());
        }
        claims.putAll(secondFactorClaims(secondFactorAt));
        if (StringUtils.hasText(sessionId)) {
            claims.put(SESSION_ID_CLAIM, sessionId);
        }
        return Jwts.builder()
            .id(UUID.randomUUID().toString())
            .subject(descriptor.username())
            .claims(claims)
            .issuedAt(now)
            .expiration(expiryDate)
            .signWith(signingKey)
            .compact();
    }

    /**
     * Mint a short-lived support-impersonation access token (MVP-4).
     *
     * <p>Subject + tenant claims represent the {@code target} user so the JWT
     * authentication filter, RBAC, and TenantScopeSpecification all behave
     * exactly as if the target had logged in. The two impersonator claims
     * ({@link com.example.hms.config.SecurityConstants#CLAIM_IMPERSONATOR_USER_ID}
     * + {@link com.example.hms.config.SecurityConstants#CLAIM_IMPERSONATOR_USERNAME})
     * are the only forensic trail back to the real super admin — the
     * AuditEventLogServiceImpl reads them off the request-scoped
     * ImpersonationContext and stamps every action.
     *
     * <p>No refresh token is issued; when the {@code ttlMillis} expire the
     * super admin must call {@code start} again. This caps the blast radius
     * of a leaked impersonation token at the chosen TTL (30 min default).
     *
     * <p>{@code secondFactorAt}: when the super admin's start was stepped up
     * with a verified TOTP code, so the token carries {@code amr: ["pwd", "otp"]}
     * and the provider MFA gate admits it when the target is a provider user
     * (AC-13). An unenrolled actor's non-strict bypass passes {@code null}.
     */
    public String generateImpersonationAccessToken(TokenUserDescriptor target,
                                                    UUID impersonatorUserId,
                                                    String impersonatorUsername,
                                                    long ttlMillis,
                                                    Instant secondFactorAt) {
        Objects.requireNonNull(target, "target descriptor is required");
        Objects.requireNonNull(target.username(), "target username is required");
        Objects.requireNonNull(impersonatorUserId, "impersonatorUserId is required");
        Objects.requireNonNull(impersonatorUsername, "impersonatorUsername is required");

        UUID userId = target.userId();
        List<String> roles = descriptorRoles(target);

        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + ttlMillis);
        Map<String, Object> claims = buildTenantClaims(userId, roles);
        claims.put(ROLES_CLAIM, roles);
        if (userId != null) {
            claims.put("uid", userId.toString());
        }
        claims.put(CLAIM_IMPERSONATOR_USER_ID, impersonatorUserId.toString());
        claims.put(CLAIM_IMPERSONATOR_USERNAME, impersonatorUsername);
        claims.putAll(secondFactorClaims(secondFactorAt));

        return Jwts.builder()
            .id(UUID.randomUUID().toString())
            .subject(target.username())
            .claims(claims)
            .issuedAt(now)
            .expiration(expiryDate)
            .signWith(signingKey)
            .compact();
    }

    /**
     * Generate a refresh token for a specific user with an explicit set of roles.
     * Used when the user selects a single role at login so the refresh token
     * contains only the chosen role.
     */
    public String generateRefreshToken(TokenUserDescriptor descriptor) {
        return generateRefreshToken(descriptor, null);
    }

    /** {@link #generateRefreshToken(TokenUserDescriptor)}, carrying the second factor verified at {@code secondFactorAt}. */
    public String generateRefreshToken(TokenUserDescriptor descriptor, Instant secondFactorAt) {
        return generateRefreshToken(descriptor, secondFactorAt, null);
    }

    /**
     * {@link #generateRefreshToken(TokenUserDescriptor, Instant)} for the sign-in
     * session {@code sessionId}, which this sign-in opens now: the token's
     * {@link #SIGNED_IN_AT_CLAIM} is its issue time. Only a sign-in calls this;
     * a refresh continues the session with
     * {@link #generateRefreshToken(TokenUserDescriptor, Instant, String, SessionLifetime.Live)}
     * (guarded by SessionLifetimeGuardTest).
     */
    public String generateRefreshToken(TokenUserDescriptor descriptor, Instant secondFactorAt, String sessionId) {
        return mintRefreshToken(descriptor, secondFactorAt, sessionId, null);
    }

    /**
     * The refresh token that continues a session {@link SessionLifetime#live}
     * found within its lifetime: it carries the session's original sign-in
     * time on, so the session still ends a fixed time after its sign-in.
     */
    public String generateRefreshToken(TokenUserDescriptor descriptor, Instant secondFactorAt, String sessionId,
                                       SessionLifetime.Live session) {
        Objects.requireNonNull(session, "a continued session must pass the lifetime check");
        return mintRefreshToken(descriptor, secondFactorAt, sessionId, session.signedInAt());
    }

    /** {@code signedInAt} {@code null}: the session opens now. */
    private String mintRefreshToken(TokenUserDescriptor descriptor, Instant secondFactorAt, String sessionId,
                                    Instant signedInAt) {
        Objects.requireNonNull(descriptor, "descriptor is required");

        List<String> roles = descriptorRoles(descriptor);

        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + refreshTokenExpirationMs);
        long signedInAtSeconds = signedInAt != null ? signedInAt.getEpochSecond() : now.getTime() / 1000;

        return Jwts.builder()
            .claim(TokenUse.CLAIM, TokenUse.REFRESH)
            .id(UUID.randomUUID().toString())
            .subject(descriptor.username())
            .claim(ROLES_CLAIM, roles)
            .claims(secondFactorClaims(secondFactorAt))
            .claims(sessionClaim(sessionId))
            .claim(SIGNED_IN_AT_CLAIM, signedInAtSeconds)
            .issuedAt(now)
            .expiration(expiryDate)
            .signWith(signingKey)
            .compact();
    }

    /**
     * The roles a token is minted with: the descriptor's, normalised, and
     * nothing else. An empty or missing set mints a token with no role.
     */
    private List<String> descriptorRoles(TokenUserDescriptor descriptor) {
        return descriptor.roles() == null || descriptor.roles().isEmpty()
            ? List.of()
            : normalizeRoleCollection(descriptor.roles());
    }

    /**
     * Generate a short-lived MFA challenge token (5 minutes).
     * This token is NOT a full access token — it only authorises the MFA verification step.
     */
    public String generateMfaToken(String username) {
        return generateMfaToken(username, null);
    }

    /**
     * {@link #generateMfaToken(String)} for a user who picked a role at login:
     * the challenge carries it, so the session minted after the code holds
     * that role only, as a sign-in without the challenge would.
     */
    public String generateMfaToken(String username, List<String> selectedRoles) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + 300_000); // 5 minutes

        var builder = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(username)
                .claim(MfaChallengeScope.PURPOSE_CLAIM, MfaChallengeScope.PURPOSE);
        if (selectedRoles != null && !selectedRoles.isEmpty()) {
            builder.claim(MFA_SELECTED_ROLES_CLAIM, List.copyOf(selectedRoles));
        }
        return builder
                .issuedAt(now)
                .expiration(expiryDate)
                .signWith(signingKey)
                .compact();
    }

    /**
     * The roles picked at login that a challenge token carries: an empty list
     * when none was picked, and {@link Optional#empty()} when the token does
     * not parse (expired, tampered), so a caller refuses instead of widening
     * the session to every role.
     */
    public Optional<List<String>> mfaTokenSelectedRoles(String mfaToken) {
        try {
            Object roles = jwtParser().parseSignedClaims(mfaToken).getPayload().get(MFA_SELECTED_ROLES_CLAIM);
            if (roles instanceof java.util.Collection<?> picked) {
                return Optional.of(picked.stream().map(String::valueOf).toList());
            }
            return Optional.of(List.of());
        } catch (RuntimeException unparsable) {
            return Optional.empty();
        }
    }

    /**
     * Validate that a token is a valid MFA challenge token.
     */
    public boolean isMfaToken(String token) {
        try {
            Claims claims = jwtParser()
                    .parseSignedClaims(token)
                    .getPayload();
            return MfaChallengeScope.PURPOSE.equals(claims.get(MfaChallengeScope.PURPOSE_CLAIM, String.class));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * The token is one this issuer minted after a verified second factor that
     * is still fresh enough: {@link #secondFactorAt} is not {@code null}.
     */
    public boolean hasSecondFactor(String token) {
        return secondFactorAt(token) != null;
    }

    /**
     * When the token's second factor was verified, or {@code null}: its
     * {@code amr} holds {@code otp} AND its {@code otp_at} is within
     * {@link #secondFactorMaxAgeSeconds} (the same 48 h Keycloak's Authenticator
     * Reference max age uses), so a refresh chain cannot carry one TOTP code
     * forever: past the max age the gate challenges again (provider plan
     * AC-13). A token that fails to parse, the MFA challenge token and a
     * password-only token answer {@code null}.
     */
    public Instant secondFactorAt(String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        try {
            Claims claims = parseClaimsWithRotation(token);
            if (!amrHoldsOtp(claims.get(CLAIM_AMR)) || !(claims.get(CLAIM_OTP_AT) instanceof Number seconds)) {
                return null;
            }
            Instant at = Instant.ofEpochSecond(seconds.longValue());
            return fresh(at) ? at : null;
        } catch (RuntimeException unparsable) {
            return null;
        }
    }

    /**
     * When the proof verified at {@code at} stops counting, so an access token
     * carrying it expires with it: past the max age its holder gets a 401 and
     * refreshes or signs in again, never a 403 "set up MFA" for a factor it
     * already has. No proof, or one already stale, sets no deadline.
     */
    private long proofDeadlineMs(Instant at, long nowMs) {
        if (!mintable(at)) {
            return Long.MAX_VALUE;
        }
        // At the very edge (a proof read as fresh a moment ago) this may be
        // just past: the token is born expired, so its holder gets a 401 and
        // the refresh sends them to sign in, never a pair without the proof.
        return Math.max(at.plusSeconds(secondFactorMaxAgeSeconds).toEpochMilli(), nowMs - 1);
    }

    /**
     * A proof the caller read as fresh may be stamped: the freshness rule
     * with one clock-skew of grace at the old end, so a time that was fresh
     * when {@link #secondFactorAt} read it a moment earlier is not silently
     * dropped at mint (the token's expiry still ends with the proof).
     */
    private boolean mintable(Instant at) {
        Instant now = Instant.now();
        return at != null && !at.isAfter(now.plusSeconds(CLOCK_SKEW_SECONDS))
            && !at.isBefore(now.minusSeconds(secondFactorMaxAgeSeconds + CLOCK_SKEW_SECONDS));
    }

    /** A second factor verified at {@code at} still counts: not in the future, not older than the max age. */
    private boolean fresh(Instant at) {
        Instant now = Instant.now();
        return at != null && !at.isAfter(now.plusSeconds(CLOCK_SKEW_SECONDS))
            && !at.isBefore(now.minusSeconds(secondFactorMaxAgeSeconds));
    }

    /**
     * The claims a token carries for a second factor verified at {@code at}
     * ({@code null}: none). Its age is checked here and again where it is read
     * ({@link #secondFactorAt}), which is what ages a long-lived token out.
     */
    private Map<String, Object> secondFactorClaims(Instant at) {
        // No proof claimed for a time that is no proof: a stale or future one
        // would read as otp to anything that checks amr alone.
        if (!mintable(at)) {
            return Map.of();
        }
        return Map.of(CLAIM_AMR, SECOND_FACTOR_AMR, CLAIM_OTP_AT, at.getEpochSecond());
    }

    /**
     * An {@code amr} claim value (a JSON array, or a lone string) holds
     * {@code otp}. The Keycloak path reads its claim with the same rule.
     */
    public static boolean amrHoldsOtp(Object amr) {
        if (amr instanceof String single) {
            return AMR_OTP.equals(single);
        }
        if (amr instanceof Collection<?> values) {
            return values.contains(AMR_OTP);
        }
        return false;
    }

    /**
     * Extract the impersonator identity from a token, if present (MVP-4).
     * Returns {@code Optional.empty()} for normal tokens. Safe to call on any
     * already-validated token; callers must validate first.
     *
     * <p>A support session is recognised by these two claims together, and
     * everything it is held to (the audit stamp, the idle window, the acts it
     * may not perform) hangs on them. A token that carries one without the
     * other, or an id that is not one, is therefore no ordinary session of
     * the subject: it is refused.
     *
     * @throws BadCredentialsException when the impersonator claims are incomplete or malformed
     */
    public Optional<com.example.hms.security.context.ImpersonationContext> extractImpersonationContext(String token) {
        Claims claims = parseClaimsWithRotation(token);
        Object id = claims.get(CLAIM_IMPERSONATOR_USER_ID);
        Object username = claims.get(CLAIM_IMPERSONATOR_USERNAME);
        if (id == null && username == null) {
            return Optional.empty();
        }
        if (!(id instanceof String idText) || !(username instanceof String usernameText)
                || !StringUtils.hasText(idText) || !StringUtils.hasText(usernameText)) {
            throw new BadCredentialsException("Incomplete support-session claims.");
        }
        try {
            return Optional.of(com.example.hms.security.context.ImpersonationContext.of(
                UUID.fromString(idText.trim()), usernameText));
        } catch (IllegalArgumentException malformed) {
            throw new BadCredentialsException("Malformed support-session claims.");
        }
    }

    private Map<String, Object> buildTenantClaims(UUID userId, List<String> roles) {
        Map<String, Object> claims = new HashMap<>();
        boolean isSuperAdmin = roles.stream().anyMatch(ROLE_SUPER_ADMIN::equalsIgnoreCase);
        boolean isHospitalAdmin = roles.stream().anyMatch(ROLE_HOSPITAL_ADMIN::equalsIgnoreCase);

        claims.put(CLAIM_IS_SUPER_ADMIN, isSuperAdmin);
        claims.put(CLAIM_IS_HOSPITAL_ADMIN, isHospitalAdmin);

        if (userId == null) {
            claims.putIfAbsent(CLAIM_PERMITTED_DEPARTMENT_IDS, List.of());
            return claims;
        }

        List<TenantRoleAssignment> assignments = tenantRoleAssignmentAccessor.findAssignmentsForUser(userId);
        if (CollectionUtils.isEmpty(assignments)) {
            claims.putIfAbsent(CLAIM_PERMITTED_DEPARTMENT_IDS, List.of());
            return claims;
        }

        LinkedHashSet<UUID> hospitalIds = new LinkedHashSet<>();
        LinkedHashSet<UUID> organizationIds = new LinkedHashSet<>();

        assignments.stream()
            .filter(TenantRoleAssignment::active)
            .forEach(a -> {
                if (a.hospitalId() != null) {
                    hospitalIds.add(a.hospitalId());
                }
                if (a.organizationId() != null) {
                    organizationIds.add(a.organizationId());
                }
            });

        if (!hospitalIds.isEmpty()) {
            claims.put(CLAIM_PERMITTED_HOSPITAL_IDS, hospitalIds.stream().map(UUID::toString).toList());
            claims.put(CLAIM_PRIMARY_HOSPITAL_ID, hospitalIds.iterator().next().toString());
        }

        if (!organizationIds.isEmpty()) {
            claims.put(CLAIM_PERMITTED_ORGANIZATION_IDS, organizationIds.stream().map(UUID::toString).toList());
            claims.put(CLAIM_PRIMARY_ORGANIZATION_ID, organizationIds.iterator().next().toString());
        }

        claims.putIfAbsent(CLAIM_PERMITTED_DEPARTMENT_IDS, List.of());
        return claims;
    }

    private List<String> normalizeRoleCollection(Collection<String> roles) {
        return roles.stream()
            .filter(StringUtils::hasText)
            .map(String::trim)
            .map(this::ensureRolePrefix)
            .distinct()
            .toList();
    }

    private String ensureRolePrefix(String value) {
        return value.startsWith(ROLE_PREFIX) ? value : ROLE_PREFIX + value;
    }

    /**
     * The request's tenant context, computed from the LIVE assignment table by
     * {@link ActingScopeResolver#liveContext} — the one computation both auth
     * paths share (docs/security/tenant-resolution.md §3.2). The token is only
     * checked to be parseable: its hospital, organisation, primary-hospital
     * and {@code isSuperAdmin} claims are UI hints at most and never an
     * authorization input, so an assignment granted, revoked or re-scoped
     * after sign-in counts on the next request, and a demoted super-admin
     * loses global view on the next request (Q4, option B).
     */
    public HospitalContext extractHospitalContext(String token, Authentication authentication) {
        if (!StringUtils.hasText(token) || parseClaimsSafely(token).isEmpty()) {
            return HospitalContext.empty();
        }
        if (authentication != null && authentication.getPrincipal() instanceof HospitalUserDetails details
            && details.getUserId() != null) {
            // QA D5204: only the assignments the session acts through (ActingHospitalRoles).
            return ActingScopeResolver.sessionContext(details.getUserId(), details.getUsername(),
                tenantRoleAssignmentAccessor.findAssignmentsForUser(details.getUserId()),
                ActingHospitalRoles.sessionRolesOf(authentication));
        }
        return ActingScopeResolver.unlinkedContext(authentication != null ? authentication.getName() : null);
    }

    private Optional<Claims> parseClaimsSafely(String token) {
        try {
            return Optional.of(parseClaimsWithRotation(token));
        } catch (JwtException | IllegalArgumentException ex) {
            log.warn("Unable to parse JWT claims for tenant context: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    public String getUsernameFromJWT(String token) {
        Claims claims = parseClaimsWithRotation(token);
        return claims.getSubject();
    }

    public Authentication getAuthenticationFromJwt(String token) {
        Claims claims = parseClaimsWithRotation(token);
        // A refresh token is no access token: it lives for days, so as a
        // bearer it would outlast every access-token expiry.
        if (TokenUse.isRefreshShaped(claims)) {
            throw new BadCredentialsException("A refresh token is not an access token.");
        }

        String username = claims.getSubject();

        @SuppressWarnings("unchecked")
        List<String> roles = Optional.ofNullable((List<String>) claims.get(ROLES_CLAIM))
            .orElseGet(Collections::emptyList);

        LinkedHashSet<String> normalizedRoles = roles.stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(r -> !r.isEmpty())
            .map(this::ensureRolePrefix)
            .collect(Collectors.toCollection(LinkedHashSet::new));

        // E9 #67 (D6): super-admin inheritance and doctor equivalence live in
        // RoleExpansion, shared with SecurityConfig.authoritiesMapper so the
        // two auth paths cannot drift again.
        List<SimpleGrantedAuthority> authorities = RoleExpansion.expand(normalizedRoles).stream()
            .map(SimpleGrantedAuthority::new)
            .toList();
        // The MFA challenge token proves the password only. It holds one
        // marker authority and no role, whatever else it claims, so the
        // filter can confine it to the MFA step (MfaChallengeScope).
        if (MfaChallengeScope.PURPOSE.equals(claims.get(MfaChallengeScope.PURPOSE_CLAIM))) {
            authorities = List.of(new SimpleGrantedAuthority(MfaChallengeScope.AUTHORITY));
        }

        HospitalUserDetails userDetails = userDetailsService.loadUserByUsername(username);
        requireSameIdentity(claims, userDetails);

        if (!userDetails.isEnabled()) {
            // Reject every JWT-bearing request from an unverified or deactivated account.
            // The login endpoint already blocks initial sign-in via DisabledException; this
            // closes the gap for tokens issued through any other path or held across a
            // post-issuance deactivation.
            //
            // Defense-in-depth: keep this branch free of identifying information so
            // an attacker cannot use it to enumerate accounts via response/timing
            // signals or via leaked logs:
            //  - This code path is reachable only with a valid signature on a token
            //    we minted (Keycloak-issued tokens go through OidcResourceServer,
            //    not this method), so an unauthenticated attacker cannot probe
            //    arbitrary usernames here. Still — operator log aggregators
            //    (Datadog/Loki/etc.) can be misconfigured, so we don't log the
            //    username on the rejection branch. The corresponding request log
            //    line already carries the JTI, IP, and timestamp, which is enough
            //    to correlate back to a user when ops needs to investigate.
            //  - The exception message is generic so it stays safe to serialize
            //    if it ever flows into an error page or audit event.
            log.warn("JWT presented for a disabled or unverified account — rejecting authentication.");
            throw new DisabledException("Account is disabled or unverified.");
        }

        // QA D114: a token minted before the last password change is no session.
        if (PasswordChangeCutoff.predates(claims.getIssuedAt(), userDetails.getPasswordChangedAt())) {
            log.warn("JWT predates the account's last password change — rejecting authentication.");
            throw new org.springframework.security.authentication.CredentialsExpiredException(
                "Session predates the last password change.");
        }

        log.debug("JWT token contains authorities: {}", authorities);

        return new UsernamePasswordAuthenticationToken(userDetails, token, authorities);
    }

    private static void requireSameIdentity(Claims claims, HospitalUserDetails details) {
        Object accountId = claims.get("uid");
        boolean sameAccount = accountId == null || (details.getUserId() != null
            && details.getUserId().toString().equalsIgnoreCase(accountId.toString()));
        // Legacy and MFA tokens without uid remain username-only; there is never an alias fallback.
        if (!sameAccount || claims.getSubject() == null
                || !claims.getSubject().equalsIgnoreCase(details.getUsername())) {
            throw new BadCredentialsException("Invalid session identity.");
        }
    }

    public boolean validateToken(String authToken) {
        try {
            jwtParser()
                .parseSignedClaims(authToken);
            return true;
        } catch (ExpiredJwtException ex) {
            // Normal client condition: the portal refreshes. Not a fault, so never ERROR
            // (log panels and alerts key on it); the token and its claims are not logged.
            log.debug("JWT rejected: access token expired.");
            return false;
        } catch (JwtException | IllegalArgumentException ex) {
            // Malformed, bad signature, unsupported or blank: can indicate probing, so WARN.
            // Only the failure class is logged, never the token or the exception message.
            log.warn("JWT rejected: {}.", ex.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * The token is a refresh token this issuer minted: signed, unexpired and
     * marked {@code token_use=refresh}, or of the exact shape a refresh token
     * had before the mark ({@link TokenUse#isLegacyRefreshShape}), up to its
     * own expiry, so the deploy signs nobody out. Only tokens minted before the
     * mark have that shape (rotation always issues the marked one), they all
     * expire within the refresh lifetime, and forging one needs the signing
     * key. An access, impersonation or MFA challenge token is never one,
     * though the same key signs it.
     */
    public boolean isRefreshToken(String token) {
        if (!StringUtils.hasText(token)) {
            return false;
        }
        try {
            Claims claims = jwtParser().parseSignedClaims(token).getPayload();
            return TokenUse.isMarkedRefresh(claims) || TokenUse.isLegacyRefreshShape(claims);
        } catch (JwtException | IllegalArgumentException ex) {
            return false;
        }
    }

    public List<String> getRolesFromToken(String token) {
        Claims claims = jwtParser()
            .parseSignedClaims(token)
            .getPayload();

        @SuppressWarnings("unchecked")
        List<String> roles = (List<String>) claims.get(ROLES_CLAIM);
        return roles != null ? roles : new ArrayList<>();
    }

    /**
     * The roles a token says its session was opened with, or
     * {@link Optional#empty()} when it carries no {@code roles} list (an older
     * shape, or a token that does not parse). A caller continuing a session
     * refuses on empty, never falls back to every role the account holds.
     */
    public Optional<List<String>> carriedRoles(String token) {
        try {
            Object roles = jwtParser().parseSignedClaims(token).getPayload().get(ROLES_CLAIM);
            if (roles instanceof Collection<?> carried) {
                return Optional.of(carried.stream().filter(Objects::nonNull).map(String::valueOf).toList());
            }
            return Optional.empty();
        } catch (RuntimeException unparsable) {
            return Optional.empty();
        }
    }

    public String resolvePreferredRole(List<String> roles) {
    List<String> priority = List.of("ROLE_DOCTOR", "ROLE_NURSE", "ROLE_MIDWIFE", "ROLE_LAB_SCIENTIST", "ROLE_PATIENT");
        for (String preferred : priority) {
            if (roles.contains(preferred)) return preferred;
        }
        return roles.isEmpty() ? null : roles.get(0);
    }

    public Date getIssuedAt(String token) {
        return jwtParser()
            .parseSignedClaims(token).getPayload().getIssuedAt();
    }

    public Date getExpiration(String token) {
        return jwtParser()
            .parseSignedClaims(token).getPayload().getExpiration();
    }

    /** A new sign-in session id ({@link #SESSION_ID_CLAIM}). */
    public static String newSessionId() {
        return UUID.randomUUID().toString();
    }

    private static Map<String, Object> sessionClaim(String sessionId) {
        return StringUtils.hasText(sessionId) ? Map.of(SESSION_ID_CLAIM, sessionId) : Map.of();
    }

    /**
     * The sign-in session a token belongs to ({@link #SESSION_ID_CLAIM}), or
     * {@code null} for a token minted before sessions were stamped, or one
     * that does not parse (expired, tampered).
     */
    public String getSessionId(String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        try {
            Object sid = jwtParser().parseSignedClaims(token).getPayload().get(SESSION_ID_CLAIM);
            return sid instanceof String value && StringUtils.hasText(value) ? value : null;
        } catch (RuntimeException unparsable) {
            return null;
        }
    }

    /**
     * The session a refresh token continues, as {@link SessionLifetime#live}
     * judges it: its sign-in time, its own issue time and the role set it
     * carries, read from a token whose signature and expiry are verified here.
     * Empty for anything that is not a refresh token this issuer minted. The
     * only way to build a {@link SessionLifetime.Presented}, so no caller can
     * hand the lifetime check a time of its own.
     */
    public Optional<SessionLifetime.Presented> presentedSession(String refreshToken) {
        if (!StringUtils.hasText(refreshToken)) {
            return Optional.empty();
        }
        try {
            Claims claims = jwtParser().parseSignedClaims(refreshToken).getPayload();
            if (!(TokenUse.isMarkedRefresh(claims) || TokenUse.isLegacyRefreshShape(claims))
                    || claims.getIssuedAt() == null) {
                return Optional.empty();
            }
            Instant signedInAt = claims.get(SIGNED_IN_AT_CLAIM) instanceof Number seconds
                ? Instant.ofEpochSecond(seconds.longValue()) : null;
            List<String> roles = claims.get(ROLES_CLAIM) instanceof Collection<?> carried
                ? carried.stream().filter(Objects::nonNull).map(String::valueOf).toList()
                : List.of();
            return Optional.of(new SessionLifetime.Presented(signedInAt, claims.getIssuedAt().toInstant(), roles));
        } catch (JwtException | IllegalArgumentException unusable) {
            return Optional.empty();
        }
    }

    /**
     * When the session a token belongs to was signed in to
     * ({@link #SIGNED_IN_AT_CLAIM}), or {@code null} for a token minted before
     * the claim existed, or one that does not parse. {@link SessionLifetime}
     * then counts from the token's own issue time.
     */
    public Instant signedInAt(String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        try {
            Object at = jwtParser().parseSignedClaims(token).getPayload().get(SIGNED_IN_AT_CLAIM);
            return at instanceof Number seconds ? Instant.ofEpochSecond(seconds.longValue()) : null;
        } catch (RuntimeException unparsable) {
            return null;
        }
    }

    /** The refresh token lifetime: how long a revoked session can still have a live token. */
    public long getRefreshTokenExpirationMs() {
        return refreshTokenExpirationMs;
    }

    /**
     * Extract the JWT ID (jti) claim from a token.
     */
    public String getJtiFromToken(String token) {
        return jwtParser()
            .parseSignedClaims(token).getPayload().getId();
    }
}
