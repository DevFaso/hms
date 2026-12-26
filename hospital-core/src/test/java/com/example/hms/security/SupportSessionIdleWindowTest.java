package com.example.hms.security;

import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.ImpersonationContextHolder;
import com.example.hms.security.tenant.ActingScopeResolver;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Whose idle window a request is held to. An ordinary session is held to its
 * own. A support session is the super admin's: it is held to the window of the
 * impersonator the verified token names, it extends that window and no other,
 * and the target account's window is neither read nor written.
 *
 * <p>The filter runs here with the real token provider (real signatures, real
 * claims) and the real gate over the in-memory tracker on a clock the test
 * moves; only what the filter reads from the database is stubbed.
 */
class SupportSessionIdleWindowTest {

    private static final String SECRET = "support-session-idle-test-secret-minimum-256-bits-long!!";
    private static final long WINDOW_MS = Duration.ofMinutes(15).toMillis();
    private static final long SUPPORT_TTL_MS = Duration.ofMinutes(30).toMillis();

    private final UUID targetId = UUID.randomUUID();
    private final UUID superAdminId = UUID.randomUUID();
    private final UUID otherUserId = UUID.randomUUID();

    private final AtomicLong now = new AtomicLong(10_000_000L);
    private InMemoryIdleSessionTracker tracker;
    private JwtTokenProvider tokens;
    private JwtAuthenticationFilter filter;
    private HospitalUserDetailsService users;

    @BeforeEach
    void setUp() {
        users = mock(HospitalUserDetailsService.class);
        TenantRoleAssignmentAccessor assignments = mock(TenantRoleAssignmentAccessor.class);
        when(assignments.findAssignmentsForUser(any())).thenReturn(List.of());
        tokens = new JwtTokenProvider(users, assignments);
        ReflectionTestUtils.setField(tokens, "jwtSecret", SECRET);
        ReflectionTestUtils.setField(tokens, "accessTokenExpirationMs", 900_000L);
        ReflectionTestUtils.setField(tokens, "refreshTokenExpirationMs", 172_800_000L);
        ReflectionTestUtils.setField(tokens, "rsaPrivateKeyPem", "");
        ReflectionTestUtils.setField(tokens, "rsaPublicKeyPem", "");
        ReflectionTestUtils.setField(tokens, "previousPublicKeyPem", "");
        tokens.init();

        tracker = new InMemoryIdleSessionTracker(Duration.ofMinutes(15), new MovableClock(now));
        IdleSessionGate gate = new IdleSessionGate(tracker, "");

        ActingScopeResolver scope = mock(ActingScopeResolver.class);
        when(scope.withHeader(any(), any())).thenAnswer(call -> call.getArgument(0, HospitalContext.class));
        TenantLifecycleGate lifecycle = mock(TenantLifecycleGate.class);
        TokenBlacklistService blacklist = mock(TokenBlacklistService.class);
        GlobalSessionRevocationService revocation = mock(GlobalSessionRevocationService.class);

        filter = new JwtAuthenticationFilter(tokens, blacklist, mock(WsTicketService.class), users,
            lifecycle, scope, revocation, gate);

        account("target.doctor", targetId);
        account("integration.client", otherUserId);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        ImpersonationContextHolder.clear();
    }

    private void account(String username, UUID id) {
        HospitalUserDetails details = mock(HospitalUserDetails.class);
        when(details.getUserId()).thenReturn(id);
        when(details.getUsername()).thenReturn(username);
        when(details.isEnabled()).thenReturn(true);
        when(users.loadUserByUsername(username)).thenReturn(details);
    }

    private String supportToken(String targetRole) {
        return tokens.generateImpersonationAccessToken(
            new TokenUserDescriptor(targetId, "target.doctor", List.of(targetRole)),
            superAdminId, "root.admin", SUPPORT_TTL_MS, null);
    }

    private String ownToken(UUID userId, String username, String role) {
        return tokens.generateAccessToken(new TokenUserDescriptor(userId, username, List.of(role)), null, "sid-own");
    }

    /** A token signed with {@code secret} that claims to be the target's, with the given extra claims. */
    private String craftedToken(String secret, Map<String, Object> extraClaims) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("roles", List.of("ROLE_DOCTOR"));
        claims.put("uid", targetId.toString());
        claims.putAll(extraClaims);
        return Jwts.builder()
            .id(UUID.randomUUID().toString())
            .subject("target.doctor")
            .claims(claims)
            .issuedAt(new Date())
            .expiration(new Date(System.currentTimeMillis() + 600_000L))
            .signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)))
            .compact();
    }

    /** The outcome of one request: the response, and whether the chain ran with an authenticated caller. */
    private record Outcome(MockHttpServletResponse response, boolean reachedChain, boolean authenticated) {
        boolean admitted() {
            return reachedChain && authenticated && response.getStatus() == 200;
        }

        boolean idleRefusal() {
            return !reachedChain && response.getStatus() == 401
                && IdleSessionGate.WWW_AUTHENTICATE_CHALLENGE.equals(response.getHeader("WWW-Authenticate"));
        }
    }

    private Outcome request(String bearer) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/patients");
        request.setRequestURI("/api/patients");
        request.addHeader("Authorization", "Bearer " + bearer);
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] seen = new boolean[2];
        FilterChain chain = (req, res) -> {
            seen[0] = true;
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            seen[1] = authentication != null && authentication.isAuthenticated();
        };
        filter.doFilter(request, response, chain);
        return new Outcome(response, seen[0], seen[1]);
    }

    private void minutesPass(long minutes) {
        now.addAndGet(Duration.ofMinutes(minutes).toMillis());
    }

    // ── A support session is held to the super admin's own window ──

    @Test
    @DisplayName("target idle: the support session works, and the target's window is still untouched")
    void anIdleTargetDoesNotRefuseTheSupportSession() throws Exception {
        tracker.touch(superAdminId); // the super admin's own activity (the start request)
        assertThat(tracker.isIdle(targetId)).as("the target has not used the application").isTrue();

        assertThat(request(supportToken("ROLE_DOCTOR")).admitted()).isTrue();

        assertThat(tracker.isIdle(targetId))
            .as("a support session never opens a window for the target account").isTrue();
        assertThat(tracker.isIdle(superAdminId)).isFalse();
    }

    @Test
    @DisplayName("target active: the support session does not keep the target's own window alive")
    void aSupportSessionNeverExtendsTheTargetsWindow() throws Exception {
        tracker.touch(targetId); // the target is at work at t0
        tracker.touch(superAdminId);

        minutesPass(10);
        assertThat(request(supportToken("ROLE_DOCTOR")).admitted()).isTrue();

        // 16 minutes after the target's own last activity, 6 after the support request.
        minutesPass(6);
        assertThat(tracker.isIdle(targetId))
            .as("the target's window ran out on the target's own activity alone").isTrue();
        assertThat(tracker.isIdle(superAdminId))
            .as("the support request extended the super admin's window").isFalse();
    }

    @Test
    @DisplayName("a support request extends the super admin's window, as their own requests do")
    void supportActivityKeepsTheSuperAdminsWindowAlive() throws Exception {
        tracker.touch(superAdminId);
        String token = supportToken("ROLE_DOCTOR");

        minutesPass(14);
        assertThat(request(token).admitted()).isTrue();
        minutesPass(14);
        assertThat(request(token).admitted())
            .as("28 minutes after the start, never 15 without a request").isTrue();
    }

    @Test
    @DisplayName("impersonator idle: the support session is refused with the idle challenge, whatever the target does")
    void anIdleSuperAdminIsRefusedInsideASupportSession() throws Exception {
        tracker.touch(superAdminId);
        String token = supportToken("ROLE_DOCTOR");

        minutesPass(16);
        tracker.touch(targetId); // the target is active on their own session

        Outcome refused = request(token);
        assertThat(refused.idleRefusal()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(ImpersonationContextHolder.isImpersonating()).isFalse();

        // A refused request revives nothing: the next one is refused too.
        assertThat(request(token).idleRefusal()).isTrue();
        assertThat(tracker.isIdle(superAdminId)).isTrue();
    }

    @Test
    @DisplayName("a super admin with no window at all is refused: a support session starts no window by itself")
    void aSupportSessionWithoutASuperAdminWindowIsRefused() throws Exception {
        tracker.touch(targetId);

        assertThat(request(supportToken("ROLE_DOCTOR")).idleRefusal()).isTrue();
    }

    @Test
    @DisplayName("a target holding a machine role gives the super admin no way around the idle timeout")
    void theMachineRoleCarveOutDoesNotApplyToASupportSession() throws Exception {
        tracker.touch(superAdminId);
        String token = supportToken("ROLE_FHIR_CLIENT");
        assertThat(request(token).admitted()).isTrue();

        minutesPass(16);

        assertThat(request(token).idleRefusal()).isTrue();
    }

    // ── Everybody else is held to their own window, as before ──

    @Test
    @DisplayName("ordinary user: active is admitted and extended, idle is refused")
    void anOrdinarySessionIsHeldToItsOwnWindow() throws Exception {
        String token = ownToken(targetId, "target.doctor", "ROLE_DOCTOR");
        tracker.touch(targetId);

        minutesPass(14);
        assertThat(request(token).admitted()).isTrue();
        minutesPass(14);
        assertThat(request(token).admitted()).isTrue();

        minutesPass(16);
        assertThat(request(token).idleRefusal()).isTrue();
        assertThat(request(token).idleRefusal()).as("not revived by the refused request").isTrue();
    }

    @Test
    @DisplayName("ordinary user: somebody else's support session does not keep their session alive")
    void theTargetsOwnSessionStillTimesOutDuringASupportSession() throws Exception {
        String own = ownToken(targetId, "target.doctor", "ROLE_DOCTOR");
        String support = supportToken("ROLE_DOCTOR");
        tracker.touch(targetId);
        tracker.touch(superAdminId);

        minutesPass(10);
        assertThat(request(support).admitted()).isTrue();
        minutesPass(6);

        assertThat(request(own).idleRefusal())
            .as("16 minutes without a request of their own").isTrue();
    }

    @Test
    @DisplayName("machine role: an integration client is never held to an idle window")
    void aMachineClientBypassesTheGate() throws Exception {
        String token = ownToken(otherUserId, "integration.client", "ROLE_HL7_CLIENT");

        assertThat(request(token).admitted()).isTrue();
        minutesPass(60);
        assertThat(request(token).admitted()).isTrue();
        assertThat(tracker.isIdle(otherUserId)).as("and pins no entry").isTrue();
    }

    // ── The impersonator comes from the verified token and from nothing else ──

    @Test
    @DisplayName("no impersonator claim: the token is the subject's own session, held to the subject's window")
    void aTokenWithoutTheClaimIsNotASupportSession() throws Exception {
        tracker.touch(superAdminId);
        String token = craftedToken(SECRET, Map.of());

        assertThat(request(token).idleRefusal())
            .as("the super admin's window does not carry somebody else's ordinary token").isTrue();
    }

    @Test
    @DisplayName("an impersonator named by a request header or parameter is ignored")
    void theImpersonatorIsNeverReadFromTheRequest() throws Exception {
        tracker.touch(superAdminId);
        String token = ownToken(targetId, "target.doctor", "ROLE_DOCTOR");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/patients");
        request.setRequestURI("/api/patients");
        request.addHeader("Authorization", "Bearer " + token);
        request.addHeader("X-Impersonator-User-Id", superAdminId.toString());
        request.addHeader("impersonatorUserId", superAdminId.toString());
        request.setParameter("impersonatorUserId", superAdminId.toString());
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo(IdleSessionGate.WWW_AUTHENTICATE_CHALLENGE);
    }

    @Test
    @DisplayName("incomplete or malformed impersonator claims: refused outright, and no window is touched")
    void aTokenWithHalfTheSupportClaimsIsRefused() throws Exception {
        tracker.touch(superAdminId);
        tracker.touch(targetId);
        minutesPass(10);
        List<Map<String, Object>> malformed = List.of(
            Map.of("impersonatorUserId", superAdminId.toString()),
            Map.of("impersonatorUsername", "root.admin"),
            Map.of("impersonatorUserId", "not-a-uuid", "impersonatorUsername", "root.admin"),
            Map.of("impersonatorUserId", "", "impersonatorUsername", "root.admin"),
            Map.of("impersonatorUserId", superAdminId.toString(), "impersonatorUsername", " "),
            Map.of("impersonatorUserId", 42, "impersonatorUsername", "root.admin"));

        for (Map<String, Object> claims : malformed) {
            Outcome outcome = request(craftedToken(SECRET, claims));

            assertThat(outcome.reachedChain()).as("claims %s", claims).isFalse();
            assertThat(outcome.response().getStatus()).as("claims %s", claims).isEqualTo(401);
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            assertThat(ImpersonationContextHolder.isImpersonating()).isFalse();
        }

        // Neither window moved: both still end 15 minutes after their own touch.
        minutesPass(6);
        assertThat(tracker.isIdle(superAdminId)).isTrue();
        assertThat(tracker.isIdle(targetId)).isTrue();
    }

    @Test
    @DisplayName("a support token signed with another key authenticates nobody and touches no window")
    void aForgedSupportTokenIsNoSession() throws Exception {
        tracker.touch(superAdminId);
        minutesPass(10);
        String forged = craftedToken("another-secret-that-is-also-at-least-256-bits-long-for-hmac!!",
            Map.of("impersonatorUserId", superAdminId.toString(), "impersonatorUsername", "root.admin"));

        Outcome outcome = request(forged);

        assertThat(outcome.authenticated()).isFalse();
        minutesPass(6);
        assertThat(tracker.isIdle(superAdminId)).as("not extended by the forged token").isTrue();
        assertThat(tracker.isIdle(targetId)).isTrue();
    }

    @Test
    @DisplayName("a support token whose impersonator was rewritten after signing authenticates nobody")
    void aSupportTokenWithARewrittenImpersonatorIsNoSession() throws Exception {
        UUID somebodyActive = UUID.randomUUID();
        tracker.touch(somebodyActive);
        String[] parts = supportToken("ROLE_DOCTOR").split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
            .replace(superAdminId.toString(), somebodyActive.toString());
        String rewritten = parts[0] + "."
            + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8))
            + "." + parts[2];
        minutesPass(10);

        Outcome outcome = request(rewritten);

        assertThat(outcome.authenticated()).isFalse();
        minutesPass(6);
        assertThat(tracker.isIdle(somebodyActive)).as("the named account's window was not extended").isTrue();
    }

    @Test
    @DisplayName("the support token carries the impersonator, and its own 30-minute lifetime is unchanged")
    void theSupportTokenLifetimeIsItsOwn() {
        String token = supportToken("ROLE_DOCTOR");

        assertThat(tokens.extractImpersonationContext(token)).get()
            .satisfies(context -> {
                assertThat(context.impersonatorUserId()).isEqualTo(superAdminId);
                assertThat(context.impersonatorUsername()).isEqualTo("root.admin");
            });
        long lifetime = tokens.getExpiration(token).getTime() - tokens.getIssuedAt(token).getTime();
        assertThat(lifetime).isEqualTo(SUPPORT_TTL_MS);
        assertThat(tokens.getExpiration(token).toInstant())
            .isBefore(Instant.now().plusMillis(SUPPORT_TTL_MS + 5_000L));
        assertThat(WINDOW_MS).isLessThan(SUPPORT_TTL_MS);
    }

    private static final class MovableClock extends Clock {
        private final AtomicLong now;

        MovableClock(AtomicLong now) {
            this.now = now;
        }

        @Override public long millis() { return now.get(); }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis()); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }
}
