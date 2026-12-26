package com.example.hms.security.oidc;

import com.example.hms.enums.FacilityType;
import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.IdleSessionGate;
import com.example.hms.security.IdleSessionTracker;
import com.example.hms.security.TenantLifecycleGate;
import com.example.hms.security.audit.CrossTenantReadAudit;
import com.example.hms.security.auth.TenantRoleAssignment;
import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.context.HospitalContextRequestOverrides;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.HospitalLifecycleStatusService;
import com.example.hms.service.OrganizationLifecycleStatusService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link KeycloakHospitalContextFilter}: the Keycloak path gets the same
 * context, and the same gates in the same order, as the password path
 * (docs/security/tenant-resolution.md §3.2, §3.6): a live context keyed on
 * the local account, the {@code X-Hospital-Id} header refused when it names a
 * hospital the caller may not use, the tenant lifecycle gate (D14), and the
 * authorities reconciled with the live super-admin signal (Q10, option A).
 */
class KeycloakHospitalContextFilterTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID HOSPITAL_A = UUID.randomUUID();
    private static final UUID HOSPITAL_B = UUID.randomUUID();

    private final UserRepository userRepository = mock(UserRepository.class);
    private final TenantRoleAssignmentAccessor assignments = mock(TenantRoleAssignmentAccessor.class);
    private final UserRoleHospitalAssignmentRepository assignmentRepository =
        mock(UserRoleHospitalAssignmentRepository.class);
    private final CrossTenantReadAudit audit = mock(CrossTenantReadAudit.class);
    private final HospitalLifecycleStatusService hospitalLifecycle = mock(HospitalLifecycleStatusService.class);
    private final OrganizationLifecycleStatusService organizationLifecycle =
        mock(OrganizationLifecycleStatusService.class);
    // Tracker disabled so the idle gate short-circuits; idle behaviour is
    // covered by IdleSessionGateTest.
    private final IdleSessionGate idleSessionGate = new IdleSessionGate(mock(IdleSessionTracker.class), "");
    private KeycloakHospitalContextFilter filter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<CrossTenantReadAudit> auditProvider = mock(ObjectProvider.class);
        when(auditProvider.getIfAvailable()).thenReturn(audit);
        ActingScopeResolver actingScopeResolver = new ActingScopeResolver(assignments, assignmentRepository, auditProvider);
        filter = new KeycloakHospitalContextFilter(
            new KeycloakHospitalContextResolver(userRepository, actingScopeResolver),
            actingScopeResolver, idleSessionGate,
            new TenantLifecycleGate(organizationLifecycle, hospitalLifecycle), userRepository);
        when(hospitalLifecycle.getBlockedHospitalIds()).thenReturn(Set.of());
        when(organizationLifecycle.getBlockedOrganizationIds()).thenReturn(Set.of());
        User local = new User();
        local.setId(USER_ID);
        local.setUsername("dr.alice");
        local.setActive(true);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(local));
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
    }

    @Test
    @DisplayName("populates the context from the linked account's live assignments and clears it afterwards")
    void populatesContextFromLiveAssignmentsAndClearsAfterwards() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        signIn(List.of("ROLE_DOCTOR"));

        HospitalContext seen = run(new MockHttpServletRequest(), new MockHttpServletResponse());

        assertThat(seen.getPrincipalUserId()).as("principalUserId is set on Keycloak too").isEqualTo(USER_ID);
        assertThat(seen.getActiveHospitalId()).isEqualTo(HOSPITAL_A);
        assertThat(seen.getPermittedHospitalIds()).containsExactly(HOSPITAL_A);
        assertThat(HospitalContextHolder.getContext()).as("cleared after the chain").isEmpty();
    }

    @Test
    @DisplayName("X-Hospital-Id naming a held hospital settles a multi-hospital caller's scope")
    void honoursAHeldHeader() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"), assignment(HOSPITAL_B, "ROLE_DOCTOR"));
        signIn(List.of("ROLE_DOCTOR"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HospitalContextRequestOverrides.HEADER_HOSPITAL_ID, HOSPITAL_B.toString());

        HospitalContext seen = run(request, new MockHttpServletResponse());

        assertThat(ActingScopeResolver.scopeOf(seen))
            .isEqualTo(new ActingScope.Pinned(HOSPITAL_B, ActingScope.Source.HEADER));
    }

    @Test
    @DisplayName("X-Hospital-Id naming a hospital held once is refused 403 NO_LONGER_PERMITTED, audited, before the chain")
    void refusesAStaleHeader() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        when(assignmentRepository.existsByUserIdAndHospitalIdAndActiveFalse(USER_ID, HOSPITAL_B)).thenReturn(true);
        signIn(List.of("ROLE_DOCTOR"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HospitalContextRequestOverrides.HEADER_HOSPITAL_ID, HOSPITAL_B.toString());
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("\"reason\":\"NO_LONGER_PERMITTED\"");
        verify(chain, never()).doFilter(any(), any());
        verify(audit).recordRefusal(USER_ID, "dr.alice", HOSPITAL_B,
            ActingScope.Reason.NO_LONGER_PERMITTED, ActingScope.Source.HEADER);
    }

    @Test
    @DisplayName("a hospital suspended by its lifecycle answers 423 on Keycloak, as on the password path (D14)")
    void enforcesTheLifecycleGate() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        when(hospitalLifecycle.getBlockedHospitalIds()).thenReturn(Set.of(HOSPITAL_A));
        signIn(List.of("ROLE_DOCTOR"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(new MockHttpServletRequest(), response, chain);

        assertThat(response.getStatus()).isEqualTo(423);
        // QA PC-2 (r123): the refusal says what it is, for the portal to show.
        assertThat(response.getContentAsString())
            .contains("\"error\":\"tenant_blocked\"").contains("\"code\":\"TENANT_BLOCKED\"");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    @DisplayName("QA PC-2: the 423 names the caller's suspended hospital and the reason it was suspended for")
    @SuppressWarnings("unchecked")
    void theLifecycleRefusalNamesTheSuspendedHospital() throws Exception {
        com.example.hms.repository.HospitalRepository hospitalRepository =
            mock(com.example.hms.repository.HospitalRepository.class);
        com.example.hms.repository.HospitalRepository.LifecycleNotice row =
            mock(com.example.hms.repository.HospitalRepository.LifecycleNotice.class);
        when(row.getName()).thenReturn("Centre Test");
        when(row.getLifecycleState()).thenReturn(com.example.hms.enums.HospitalLifecycleState.SUSPENDED);
        when(row.getSuspensionReason()).thenReturn("Inspection en cours");
        when(hospitalRepository.findLifecycleNoticeById(HOSPITAL_A)).thenReturn(Optional.of(row));
        ObjectProvider<com.example.hms.repository.HospitalRepository> repositoryProvider = mock(ObjectProvider.class);
        when(repositoryProvider.getIfAvailable()).thenReturn(hospitalRepository);
        ObjectProvider<CrossTenantReadAudit> auditProvider = mock(ObjectProvider.class);
        when(auditProvider.getIfAvailable()).thenReturn(audit);
        ActingScopeResolver actingScopeResolver = new ActingScopeResolver(assignments, assignmentRepository, auditProvider);
        KeycloakHospitalContextFilter naming = new KeycloakHospitalContextFilter(
            new KeycloakHospitalContextResolver(userRepository, actingScopeResolver),
            actingScopeResolver, idleSessionGate,
            new TenantLifecycleGate(organizationLifecycle, hospitalLifecycle, repositoryProvider), userRepository);
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        when(hospitalLifecycle.getBlockedHospitalIds()).thenReturn(Set.of(HOSPITAL_A));
        signIn(List.of("ROLE_DOCTOR"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        naming.doFilter(new MockHttpServletRequest(), response, chain);

        assertThat(response.getStatus()).isEqualTo(423);
        assertThat(response.getContentAsString())
            .contains("\"code\":\"HOSPITAL_SUSPENDED\"")
            .contains("\"facilityName\":\"Centre Test\"")
            .contains("\"reason\":\"Inspection en cours\"");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    @DisplayName("a SUPER_ADMIN realm role with no live assignment loses the authority and what it inherited (Q10)")
    void reconcilesAnUnbackedSuperAdminRole() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        signIn(List.of("ROLE_SUPER_ADMIN", "ROLE_HOSPITAL_ADMIN", "ROLE_DOCTOR", "ROLE_PATIENT"));
        AtomicReference<Authentication> seen = new AtomicReference<>();
        FilterChain chain = (req, resp) -> seen.set(SecurityContextHolder.getContext().getAuthentication());

        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

        assertThat(seen.get().getAuthorities()).extracting(GrantedAuthority::getAuthority)
            .containsExactly("ROLE_DOCTOR");
        assertThat(seen.get()).isInstanceOf(JwtAuthenticationToken.class);
    }

    @Test
    @DisplayName("a live SUPER_ADMIN assignment keeps the authorities and is global view")
    void keepsABackedSuperAdmin() throws Exception {
        holds(assignment(null, "ROLE_SUPER_ADMIN"));
        signIn(List.of("ROLE_SUPER_ADMIN", "ROLE_DOCTOR"));
        AtomicReference<Authentication> seenAuth = new AtomicReference<>();
        AtomicReference<HospitalContext> seenContext = new AtomicReference<>();
        FilterChain chain = (req, resp) -> {
            seenAuth.set(SecurityContextHolder.getContext().getAuthentication());
            seenContext.set(HospitalContextHolder.getContextOrEmpty());
        };

        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

        assertThat(seenAuth.get().getAuthorities()).extracting(GrantedAuthority::getAuthority)
            .containsExactly("ROLE_SUPER_ADMIN", "ROLE_DOCTOR");
        assertThat(seenContext.get().isGlobalView()).isTrue();
    }

    @Test
    void leavesContextUntouchedForNonJwtAuthentication() throws Exception {
        Authentication anon = new AnonymousAuthenticationToken("k", "anon",
                List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS")));
        SecurityContextHolder.getContext().setAuthentication(anon);

        FilterChain chain = mock(FilterChain.class);
        filter.doFilter(mock(HttpServletRequest.class), mock(HttpServletResponse.class), chain);

        verify(chain, times(1)).doFilter(any(), any());
        assertThat(HospitalContextHolder.getContext()).isEmpty();
    }

    @Test
    void clearsContextEvenWhenDownstreamThrows() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        signIn(List.of("ROLE_DOCTOR"));

        FilterChain throwing = mock(FilterChain.class);
        doThrow(new RuntimeException("boom")).when(throwing).doFilter(any(), any());

        try {
            filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), throwing);
        } catch (RuntimeException expected) {
            // swallow — we only care about the cleanup assertion below
        }

        assertThat(HospitalContextHolder.getContext())
                .as("context must be cleared even when downstream throws")
                .isEmpty();
    }

    @Test
    void refusesKeycloakTokenWhenLocalAccountIsInactive() throws Exception {
        // Option A: accounts start inactive until the emailed code is
        // verified; a valid Keycloak token cannot outrun that.
        User localUser = new User();
        localUser.setActive(false);
        when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(localUser));
        signIn(List.of("ROLE_DOCTOR"));

        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(), response, chain);

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
        verify(chain, times(0)).doFilter(any(), any());
        assertThat(HospitalContextHolder.getContext())
                .as("no hospital context may be populated for a refused request")
                .isEmpty();
    }

    // ── The kill switch (force-logout-all) ends identity-provider sessions too ──

    /** The kill switch was pulled at {@code cutOff}: a sign-in before it is revoked. */
    private void killSwitchPulledAt(Instant cutOff) {
        var service = mock(com.example.hms.security.GlobalSessionRevocationService.class);
        when(service.revokes(any())).thenAnswer(call ->
            call.<java.util.Date>getArgument(0).toInstant().isBefore(cutOff));
        filter.setGlobalSessionRevocationService(service);
    }

    @Test
    @DisplayName("a sign-in at the provider before the kill switch is refused 401, whenever the token was issued")
    void killSwitchRefusesAnEarlierSignIn() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        Instant cutOff = Instant.now().minusSeconds(30);
        killSwitchPulledAt(cutOff);
        // The token itself is issued now (a silent re-issue), the sign-in is older.
        signInAt("kc-subject", "kc-session", cutOff.minusSeconds(600));
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(new MockHttpServletRequest(), response, chain);

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
        verify(chain, never()).doFilter(any(), any());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(HospitalContextHolder.getContext()).isEmpty();
    }

    @Test
    @DisplayName("a sign-in after the kill switch goes through")
    void killSwitchAdmitsALaterSignIn() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        Instant cutOff = Instant.now().minusSeconds(600);
        killSwitchPulledAt(cutOff);
        signInAt("kc-subject", "kc-session", cutOff.plusSeconds(60));

        HospitalContext seen = run(new MockHttpServletRequest(), new MockHttpServletResponse());

        assertThat(seen).isNotNull();
        assertThat(seen.getPrincipalUserId()).isEqualTo(USER_ID);
    }

    @Test
    @DisplayName("a token with no sign-in time is judged on its issue time")
    void killSwitchFallsBackToTheIssueTime() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        // Issued now (signIn stamps iat = now); the switch is pulled a minute later.
        killSwitchPulledAt(Instant.now().plusSeconds(60));
        signIn(List.of("ROLE_DOCTOR"));
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(new MockHttpServletRequest(), response, chain);

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
        verify(chain, never()).doFilter(any(), any());
    }

    // ── The second factor, by the rule of the password path ──

    /** The gate as the container builds it, with hospital administrators required to hold a second factor. */
    private void hospitalAdministratorsNeedASecondFactor() {
        filter.setSecondFactorGate(new OidcSecondFactorGate(userRepository, assignmentRepository,
            new com.example.hms.controller.support.AuthControllerProperties(
                "https://localhost", List.of("ROLE_HOSPITAL_ADMIN"), false, "", "", "", "")));
    }

    private static void signInWithAmr(List<String> amr, String role) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("sub", UUID.randomUUID().toString());
        claims.put("preferred_username", "dr.alice");
        claims.put("appUserId", USER_ID.toString());
        claims.put("amr", amr);
        Instant now = Instant.now();
        Jwt jwt = new Jwt("token", now, now.plusSeconds(60), Map.of("alg", "RS256"), claims);
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
            jwt, List.<GrantedAuthority>of(new SimpleGrantedAuthority(role)), "dr.alice"));
    }

    @Test
    @DisplayName("a password-only token for a role that requires a second factor gets the 401 step-up challenge")
    void refusesARequiredRoleWithoutASecondFactor() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_HOSPITAL_ADMIN"));
        hospitalAdministratorsNeedASecondFactor();
        signInWithAmr(List.of("pwd"), "ROLE_HOSPITAL_ADMIN");
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(new MockHttpServletRequest(), response, chain);

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
        assertThat(response.getHeader("WWW-Authenticate")).contains("insufficient_user_authentication");
        verify(chain, never()).doFilter(any(), any());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(HospitalContextHolder.getContext()).isEmpty();
    }

    @Test
    @DisplayName("the same role with otp in amr goes through; so does a role that requires none")
    void admitsTheSecondFactorAndUnlistedRoles() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_HOSPITAL_ADMIN"));
        hospitalAdministratorsNeedASecondFactor();
        signInWithAmr(List.of("pwd", "otp"), "ROLE_HOSPITAL_ADMIN");
        assertThat(run(new MockHttpServletRequest(), new MockHttpServletResponse())).isNotNull();

        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        signInWithAmr(List.of("pwd"), "ROLE_DOCTOR");
        assertThat(run(new MockHttpServletRequest(), new MockHttpServletResponse())).isNotNull();
    }

    // ── A refused token still signs out, and is told which sign-in to repeat ──

    private static MockHttpServletRequest request(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setContextPath("/api");
        return request;
    }

    /** What the chain saw: whether it ran, and with which authentication. */
    private boolean[] runAnonymously(MockHttpServletRequest request, MockHttpServletResponse response)
            throws Exception {
        boolean[] ranWithoutIdentity = {false, false};
        filter.doFilter(request, response, (req, resp) -> {
            ranWithoutIdentity[0] = true;
            ranWithoutIdentity[1] = SecurityContextHolder.getContext().getAuthentication() == null
                && HospitalContextHolder.getContext().isEmpty();
        });
        return ranWithoutIdentity;
    }

    @Test
    @DisplayName("a token without the required second factor still reaches the sign-out, with its identity dropped")
    void aTokenWithoutTheSecondFactorStillSignsOut() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_HOSPITAL_ADMIN"));
        hospitalAdministratorsNeedASecondFactor();
        signInWithAmr(List.of("pwd"), "ROLE_HOSPITAL_ADMIN");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean[] chain = runAnonymously(request("POST", "/api/auth/logout"), response);

        assertThat(chain[0]).as("the sign-out is answered").isTrue();
        assertThat(chain[1]).as("without the token's identity or scope").isTrue();
        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
    }

    @Test
    @DisplayName("nothing else is open to it: the bootstrap, MFA enrolment and any other method on the sign-out path get the challenge")
    void aTokenWithoutTheSecondFactorReachesNothingElse() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_HOSPITAL_ADMIN"));
        hospitalAdministratorsNeedASecondFactor();
        for (MockHttpServletRequest refused : List.of(
                request("GET", "/api/auth/session/bootstrap"),
                request("POST", "/api/auth/mfa/enroll"),
                request("GET", "/api/auth/logout"),
                request("POST", "/api/auth/logout/all"),
                request("GET", "/api/patients"))) {
            signInWithAmr(List.of("pwd"), "ROLE_HOSPITAL_ADMIN");
            FilterChain chain = mock(FilterChain.class);
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(refused, response, chain);

            assertThat(response.getStatus()).as(refused.getMethod() + " " + refused.getRequestURI())
                .isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
            assertThat(response.getHeader("WWW-Authenticate")).contains("insufficient_user_authentication");
            verify(chain, never()).doFilter(any(), any());
        }
    }

    @Test
    @DisplayName("a sign-in the kill switch ended still reaches the sign-out; anything else is told the session was revoked")
    void aRevokedSignInStillSignsOutAndIsToldWhy() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        Instant cutOff = Instant.now().minusSeconds(30);
        killSwitchPulledAt(cutOff);

        signInAt("kc-subject", "kc-session", cutOff.minusSeconds(600));
        MockHttpServletResponse signOut = new MockHttpServletResponse();
        boolean[] chain = runAnonymously(request("POST", "/api/auth/logout"), signOut);
        assertThat(chain[0]).as("the sign-out is answered").isTrue();
        assertThat(chain[1]).as("without the token's identity or scope").isTrue();

        signInAt("kc-subject", "kc-session", cutOff.minusSeconds(600));
        FilterChain refusedChain = mock(FilterChain.class);
        MockHttpServletResponse refused = new MockHttpServletResponse();
        filter.doFilter(request("GET", "/api/auth/session/bootstrap"), refused, refusedChain);
        assertThat(refused.getStatus()).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
        assertThat(refused.getHeader("WWW-Authenticate"))
            .isEqualTo(KeycloakHospitalContextFilter.SESSION_REVOKED_CHALLENGE)
            .contains("session_revoked");
        verify(refusedChain, never()).doFilter(any(), any());
    }

    // ── r81 D4262: a locked screen holds every token of its session signed in before the lock ──

    private void lockedSince(String lockKey, long lockedAt) {
        var store = new com.example.hms.security.InMemoryTokenBlacklistService();
        store.lockSession(lockKey, lockedAt, lockedAt + 172_800_000L);
        // As the container hands it: the one store switched on.
        @SuppressWarnings("unchecked")
        ObjectProvider<com.example.hms.security.TokenBlacklistService> stores = mock(ObjectProvider.class);
        when(stores.getIfAvailable()).thenReturn(store);
        filter.useTokenBlacklistService(stores);
    }

    private static void signInAt(String subject, String sid, Instant authTime) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("sub", subject);
        if (sid != null) {
            claims.put("sid", sid);
        }
        claims.put("preferred_username", "dr.alice");
        claims.put("appUserId", USER_ID.toString());
        if (authTime != null) {
            claims.put("auth_time", authTime);
        }
        Instant now = Instant.now();
        Jwt jwt = new Jwt("token", now, now.plusSeconds(60), Map.of("alg", "RS256"), claims);
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
            jwt, List.<GrantedAuthority>of(new SimpleGrantedAuthority("ROLE_DOCTOR")), "dr.alice"));
    }

    private MockHttpServletRequest api(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api" + path);
        request.setContextPath("/api");
        return request;
    }

    @Test
    @DisplayName("a token of the locked session signed in before the lock, or with no sign-in time, is refused everything but the way out")
    void aLockHoldsEveryTokenOfItsSessionSignedInBeforeIt() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        long lockedAt = System.currentTimeMillis();
        lockedSince("oidc:sid:kc-session-1", lockedAt);

        for (Instant authTime : new Instant[] {Instant.ofEpochMilli(lockedAt - 60_000), null}) {
            signInAt("kc-user-1", "kc-session-1", authTime);
            MockHttpServletResponse refused = new MockHttpServletResponse();
            assertThat(run(api("GET", "/patients"), refused)).as("the chain did not run").isNull();
            assertThat(refused.getStatus()).isEqualTo(403);
            assertThat(refused.getContentAsString()).contains("\"code\":\"session_locked\"");

            signInAt("kc-user-1", "kc-session-1", authTime);
            MockHttpServletResponse wayOut = new MockHttpServletResponse();
            assertThat(run(api("POST", "/auth/session/unlock"), wayOut)).isNotNull();
        }
    }

    @Test
    @DisplayName("a token with no provider session is held by the person's lock")
    void aTokenWithNoSessionIsHeldByThePersonsLock() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        long lockedAt = System.currentTimeMillis();
        lockedSince("oidc:sub:kc-user-1", lockedAt);

        signInAt("kc-user-1", null, Instant.ofEpochMilli(lockedAt - 60_000));
        MockHttpServletResponse refused = new MockHttpServletResponse();
        assertThat(run(api("GET", "/patients"), refused)).isNull();
        assertThat(refused.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("a sign-in after the lock is let through; the person's other session and another person are untouched")
    void aSignInAfterTheLockIsLetThrough() throws Exception {
        holds(assignment(HOSPITAL_A, "ROLE_DOCTOR"));
        long lockedAt = System.currentTimeMillis() - 60_000;
        lockedSince("oidc:sid:kc-session-1", lockedAt);

        signInAt("kc-user-1", "kc-session-1", Instant.ofEpochMilli(lockedAt + 5_000));
        assertThat(run(api("GET", "/patients"), new MockHttpServletResponse())).isNotNull();

        signInAt("kc-user-1", "kc-session-2", Instant.ofEpochMilli(lockedAt - 60_000));
        assertThat(run(api("GET", "/patients"), new MockHttpServletResponse())).isNotNull();

        signInAt("kc-user-2", "kc-session-3", Instant.ofEpochMilli(lockedAt - 60_000));
        assertThat(run(api("GET", "/patients"), new MockHttpServletResponse())).isNotNull();
    }

    private HospitalContext run(MockHttpServletRequest request, MockHttpServletResponse response) throws Exception {
        AtomicReference<HospitalContext> seen = new AtomicReference<>();
        filter.doFilter(request, response, (req, resp) -> seen.set(HospitalContextHolder.getContextOrEmpty()));
        return seen.get();
    }

    private void holds(TenantRoleAssignment... held) {
        when(assignments.findAssignmentsForUser(USER_ID)).thenReturn(List.of(held));
    }

    private static TenantRoleAssignment assignment(UUID hospitalId, String role) {
        return new TenantRoleAssignment(hospitalId, null, role, role, true, FacilityType.HOSPITAL);
    }

    private static void signIn(List<String> realmRoles) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("sub", UUID.randomUUID().toString());
        claims.put("preferred_username", "dr.alice");
        claims.put("appUserId", USER_ID.toString());
        Instant now = Instant.now();
        Jwt jwt = new Jwt("token", now, now.plusSeconds(60), Map.of("alg", "RS256"), claims);
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
            jwt, realmRoles.stream().<GrantedAuthority>map(SimpleGrantedAuthority::new).toList(), "dr.alice"));
    }
}
