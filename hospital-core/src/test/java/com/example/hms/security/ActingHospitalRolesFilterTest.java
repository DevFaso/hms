package com.example.hms.security;

import com.example.hms.enums.FacilityType;
import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.audit.CrossTenantReadAudit;
import com.example.hms.security.auth.TenantRoleAssignment;
import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.context.HospitalContextRequestOverrides;
import com.example.hms.security.oidc.KeycloakHospitalContextFilter;
import com.example.hms.security.oidc.KeycloakHospitalContextResolver;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.HospitalLifecycleStatusService;
import com.example.hms.service.OrganizationLifecycleStatusService;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA D5204: roles follow the hospital the request acts at, through the two real authentication
 * filters. The account under test is a doctor at hospital A and the hospital administrator of
 * hospital B, with one login.
 *
 * <ul>
 *   <li>Its doctor session acts at A only: B is refused before any controller runs, and at A it
 *       reads as a doctor (lab values included).</li>
 *   <li>Its administrator session acts at B only, as an administrator (no lab values).</li>
 *   <li>A session carrying both roles (an identity-provider token lists every realm role) is, at
 *       each hospital, only what it holds there: at B no doctor authority and no lab values, at A no
 *       administrator authority; a hospital named later by the controller narrows the roles too.</li>
 * </ul>
 */
@DisplayName("D5204: roles follow the hospital the request acts at")
class ActingHospitalRolesFilterTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID HOSPITAL_A = UUID.randomUUID();
    private static final UUID HOSPITAL_B = UUID.randomUUID();
    private static final UUID ORG = UUID.randomUUID();
    private static final String SECRET = "dev-secret-change-me-in-production-minimum-256-bits-long!!";
    private static final String ROLE_DOCTOR = "ROLE_DOCTOR";
    private static final String ROLE_SURGEON = "ROLE_SURGEON";
    private static final String ROLE_HOSPITAL_ADMIN = "ROLE_HOSPITAL_ADMIN";
    private static final String ROLE_PATIENT = "ROLE_PATIENT";
    private static final String REQUEST_PATH = "/api/lab-results";

    private final HospitalUserDetailsService userDetailsService = mock(HospitalUserDetailsService.class);
    private final TenantRoleAssignmentAccessor accessor = mock(TenantRoleAssignmentAccessor.class);
    private final UserRoleHospitalAssignmentRepository assignmentRepository =
        mock(UserRoleHospitalAssignmentRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private JwtTokenProvider provider;
    private ActingScopeResolver resolver;
    private JwtAuthenticationFilter jwtFilter;
    private KeycloakHospitalContextFilter keycloakFilter;

    /** What the chain saw: status, context, authorities and the lab-value decision. Context null when refused. */
    private record Outcome(int status, String body, HospitalContext context, Set<String> authorities,
                           boolean administrativeLabReader, boolean labValueReaderHere) { }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        provider = new JwtTokenProvider(userDetailsService, accessor);
        ReflectionTestUtils.setField(provider, "jwtSecret", SECRET);
        ReflectionTestUtils.setField(provider, "accessTokenExpirationMs", 900_000L);
        ReflectionTestUtils.setField(provider, "refreshTokenExpirationMs", 172_800_000L);
        ReflectionTestUtils.setField(provider, "rsaPrivateKeyPem", "");
        ReflectionTestUtils.setField(provider, "rsaPublicKeyPem", "");
        ReflectionTestUtils.setField(provider, "previousPublicKeyPem", "");
        provider.init();

        ObjectProvider<CrossTenantReadAudit> auditProvider = mock(ObjectProvider.class);
        CrossTenantReadAudit audit = mock(CrossTenantReadAudit.class);
        when(auditProvider.getIfAvailable()).thenReturn(audit);
        resolver = new ActingScopeResolver(accessor, assignmentRepository, auditProvider);
        HospitalLifecycleStatusService hospitalLifecycle = mock(HospitalLifecycleStatusService.class);
        OrganizationLifecycleStatusService organizationLifecycle = mock(OrganizationLifecycleStatusService.class);
        when(hospitalLifecycle.getBlockedHospitalIds()).thenReturn(Set.of());
        when(organizationLifecycle.getBlockedOrganizationIds()).thenReturn(Set.of());
        TenantLifecycleGate lifecycleGate = new TenantLifecycleGate(organizationLifecycle, hospitalLifecycle);

        jwtFilter = new JwtAuthenticationFilter(
            provider,
            mock(TokenBlacklistService.class),
            mock(WsTicketService.class),
            userDetailsService,
            lifecycleGate,
            resolver,
            mock(GlobalSessionRevocationService.class),
            mock(IdleSessionGate.class));
        keycloakFilter = new KeycloakHospitalContextFilter(
            new KeycloakHospitalContextResolver(userRepository, resolver), resolver,
            new IdleSessionGate(mock(IdleSessionTracker.class), ""), lifecycleGate, userRepository);

        // Doctor at A, hospital administrator at B.
        when(accessor.findAssignmentsForUser(USER_ID)).thenReturn(List.of(
            at(HOSPITAL_A, ROLE_DOCTOR), at(HOSPITAL_B, ROLE_HOSPITAL_ADMIN)));
        when(userDetailsService.loadUserByUsername(anyString())).thenReturn(new PrincipalStub(
            "dual.account", List.of(new SimpleGrantedAuthority(ROLE_DOCTOR),
                new SimpleGrantedAuthority(ROLE_HOSPITAL_ADMIN))));
    }

    @AfterEach
    void cleanUp() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
    }

    // ── Password sign-in: the session's role is the one picked ─────────

    @Test
    @DisplayName("doctor session naming B, where the account only administers: refused before any controller")
    void doctorSessionIsRefusedAtTheHospitalItOnlyAdministers() throws Exception {
        Outcome outcome = throughJwtFilter(session(ROLE_DOCTOR), HOSPITAL_B);

        assertThat(outcome.status()).isEqualTo(403);
        assertThat(outcome.body()).contains("\"reason\":\"" + ActingScope.Reason.NOT_PERMITTED.name() + "\"");
        assertThat(outcome.context()).as("refused before any controller runs").isNull();
    }

    @Test
    @DisplayName("doctor session: acts at A by default and when naming it, as a doctor who reads lab values")
    void doctorSessionActsAtItsOwnHospitalAsADoctor() throws Exception {
        for (String header : new String[] {null, HOSPITAL_A.toString()}) {
            Outcome outcome = throughJwtFilter(session(ROLE_DOCTOR), header);

            assertThat(outcome.status()).isEqualTo(200);
            assertThat(ActingScopeResolver.pinnedHospitalIdOf(outcome.context())).isEqualTo(HOSPITAL_A);
            assertThat(outcome.context().getPermittedHospitalIds()).containsExactly(HOSPITAL_A);
            assertThat(outcome.authorities()).contains(ROLE_DOCTOR).doesNotContain(ROLE_HOSPITAL_ADMIN);
            assertThat(outcome.administrativeLabReader()).isFalse();
            assertThat(outcome.labValueReaderHere()).isTrue();
        }
    }

    @Test
    @DisplayName("administrator session: acts at B only, as an administrator who reads no lab value")
    void adminSessionActsAtItsOwnHospitalOnly() throws Exception {
        Outcome atB = throughJwtFilter(session(ROLE_HOSPITAL_ADMIN), HOSPITAL_B.toString());
        assertThat(atB.status()).isEqualTo(200);
        assertThat(atB.context().getPermittedHospitalIds()).containsExactly(HOSPITAL_B);
        assertThat(atB.authorities()).contains(ROLE_HOSPITAL_ADMIN).doesNotContain(ROLE_DOCTOR);
        assertThat(atB.administrativeLabReader()).isTrue();
        assertThat(atB.labValueReaderHere()).isFalse();

        Outcome atA = throughJwtFilter(session(ROLE_HOSPITAL_ADMIN), HOSPITAL_A.toString());
        assertThat(atA.status()).isEqualTo(403);
        assertThat(atA.context()).isNull();
    }

    @Test
    @DisplayName("a surgeon's doctor session is still a doctor at the surgeon's hospital")
    void surgeonSignedInAsDoctorKeepsTheirHospital() throws Exception {
        when(accessor.findAssignmentsForUser(USER_ID)).thenReturn(List.of(
            at(HOSPITAL_A, ROLE_SURGEON), at(HOSPITAL_B, ROLE_HOSPITAL_ADMIN)));

        Outcome outcome = throughJwtFilter(session(ROLE_DOCTOR), null);

        assertThat(ActingScopeResolver.pinnedHospitalIdOf(outcome.context())).isEqualTo(HOSPITAL_A);
        assertThat(outcome.authorities()).contains(ROLE_DOCTOR);
        assertThat(outcome.labValueReaderHere()).isTrue();
    }

    @Test
    @DisplayName("a patient row is never narrowed away: the doctor session still knows where its holder is a patient")
    void patientRowsAreKept() throws Exception {
        UUID hospitalP = UUID.randomUUID();
        when(accessor.findAssignmentsForUser(USER_ID)).thenReturn(List.of(
            at(HOSPITAL_A, ROLE_DOCTOR), at(HOSPITAL_B, ROLE_HOSPITAL_ADMIN), at(hospitalP, ROLE_PATIENT)));

        Outcome outcome = throughJwtFilter(session(ROLE_DOCTOR), null);

        assertThat(outcome.context().getPermittedHospitalIds()).containsExactlyInAnyOrder(HOSPITAL_A, hospitalP);
        assertThat(ActingScopeResolver.pinnedHospitalIdOf(outcome.context())).isEqualTo(HOSPITAL_A);
    }

    // ── A session carrying both roles (identity-provider token) ────────

    @Test
    @DisplayName("both roles, acting at B: no doctor authority and no lab values; at A: no administrator authority")
    void bothRolesFollowTheHospital() throws Exception {
        linkKeycloakAccount();

        Outcome atB = throughKeycloakFilter(HOSPITAL_B.toString(), null);
        assertThat(atB.status()).isEqualTo(200);
        assertThat(atB.authorities()).contains(ROLE_HOSPITAL_ADMIN).doesNotContain(ROLE_DOCTOR);
        assertThat(atB.administrativeLabReader()).isTrue();
        assertThat(atB.labValueReaderHere()).isFalse();

        Outcome atA = throughKeycloakFilter(HOSPITAL_A.toString(), null);
        assertThat(atA.authorities()).contains(ROLE_DOCTOR).doesNotContain(ROLE_HOSPITAL_ADMIN);
        assertThat(atA.administrativeLabReader()).isFalse();
        assertThat(atA.labValueReaderHere()).isTrue();
    }

    @Test
    @DisplayName("both roles held at different hospitals, no hospital named: neither role survives")
    void bothRolesWithNoHospitalNamedKeepNeither() throws Exception {
        linkKeycloakAccount();

        Outcome unpinned = throughKeycloakFilter(null, null);

        assertThat(unpinned.status()).isEqualTo(200);
        assertThat(ActingScopeResolver.pinnedHospitalIdOf(unpinned.context())).isNull();
        assertThat(unpinned.authorities()).doesNotContain(ROLE_DOCTOR, ROLE_HOSPITAL_ADMIN);
        assertThat(unpinned.labValueReaderHere()).isFalse();
    }

    @Test
    @DisplayName("a role held at every hospital worked at survives with no hospital named")
    void aRoleHeldEverywhereSurvivesUnpinned() throws Exception {
        when(accessor.findAssignmentsForUser(USER_ID)).thenReturn(List.of(
            at(HOSPITAL_A, ROLE_DOCTOR), at(HOSPITAL_B, ROLE_DOCTOR), at(HOSPITAL_B, ROLE_HOSPITAL_ADMIN)));
        linkKeycloakAccount();

        Outcome unpinned = throughKeycloakFilter(null, null);

        assertThat(ActingScopeResolver.pinnedHospitalIdOf(unpinned.context())).isNull();
        assertThat(unpinned.authorities()).contains(ROLE_DOCTOR).doesNotContain(ROLE_HOSPITAL_ADMIN);
    }

    @Test
    @DisplayName("both roles, no hospital named, then the controller narrows to B: B's roles, from the session's")
    void aHospitalNamedByTheControllerNarrowsTheRolesToo() throws Exception {
        linkKeycloakAccount();
        AtomicReference<Set<String>> beforeNarrowing = new AtomicReference<>();

        Outcome narrowed = throughKeycloakFilter(null, ignored -> {
            beforeNarrowing.set(authoritiesNow());
            resolver.narrowTo(HOSPITAL_B);
        });

        assertThat(beforeNarrowing.get()).as("unpinned").doesNotContain(ROLE_DOCTOR, ROLE_HOSPITAL_ADMIN);
        assertThat(narrowed.authorities()).contains(ROLE_HOSPITAL_ADMIN).doesNotContain(ROLE_DOCTOR);
        assertThat(narrowed.administrativeLabReader()).isTrue();
        assertThat(narrowed.labValueReaderHere()).isFalse();
    }

    @Test
    @DisplayName("header A, then the controller names B: refused, and the roles stay those held at A")
    void aSecondHospitalIsNotActedAtFromTheFirst() throws Exception {
        linkKeycloakAccount();
        AtomicReference<com.example.hms.security.tenant.ActingScope> answer = new AtomicReference<>();

        Outcome narrowed = throughKeycloakFilter(HOSPITAL_A.toString(), ignored -> {
            assertThat(authoritiesNow()).contains(ROLE_DOCTOR).doesNotContain(ROLE_HOSPITAL_ADMIN);
            answer.set(resolver.narrowTo(HOSPITAL_B));
        });

        assertThat(answer.get()).isEqualTo(new com.example.hms.security.tenant.ActingScope.Refused(
            com.example.hms.security.tenant.ActingScope.Reason.OTHER_HOSPITAL));
        assertThat(narrowed.authorities()).contains(ROLE_DOCTOR).doesNotContain(ROLE_HOSPITAL_ADMIN);
    }

    @Test
    @DisplayName("bootstrap of a session carrying both roles lists A and B, with no header and pinned at A")
    void bootstrapListsEveryHospitalOfTheSession() throws Exception {
        linkKeycloakAccount();
        User local = new User();
        local.setId(USER_ID);
        local.setUsername("dual.account");
        com.example.hms.repository.UserRepository users = mock(com.example.hms.repository.UserRepository.class);
        when(users.findByUsername("dual.account")).thenReturn(Optional.of(local));
        com.example.hms.service.AuthBootstrapServiceImpl bootstrap = new com.example.hms.service.AuthBootstrapServiceImpl(
            users, mock(com.example.hms.repository.StaffRepository.class),
            mock(com.example.hms.repository.PatientRepository.class),
            mock(com.example.hms.repository.HospitalRepository.class), accessor);

        for (String header : new String[] {null, HOSPITAL_A.toString()}) {
            AtomicReference<List<UUID>> listed = new AtomicReference<>();
            Outcome outcome = throughKeycloakFilter(header, ignored -> listed.set(bootstrap.resolveCurrentSession(
                "dual.account", ActingHospitalRoles.sessionRolesOf(
                    SecurityContextHolder.getContext().getAuthentication())).getPermittedHospitalIds()));

            assertThat(listed.get()).as("header " + header).containsExactlyInAnyOrder(HOSPITAL_A, HOSPITAL_B);
            assertThat(outcome.authorities().contains(ROLE_HOSPITAL_ADMIN))
                .as("the request itself stays narrowed").isFalse();
        }
    }

    private static Set<String> authoritiesNow() {
        Set<String> authorities = new java.util.LinkedHashSet<>();
        SecurityContextHolder.getContext().getAuthentication().getAuthorities()
            .forEach(a -> authorities.add(a.getAuthority()));
        return authorities;
    }

    // ── helpers ────────────────────────────────────────────────────────

    private String session(String role) {
        return provider.generateAccessToken(new TokenUserDescriptor(USER_ID, "dual.account", List.of(role)));
    }

    private void linkKeycloakAccount() {
        User local = new User();
        local.setId(USER_ID);
        local.setUsername("dual.account");
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(local));
    }

    private Outcome throughJwtFilter(String token, Object headerHospital) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", REQUEST_PATH);
        request.addHeader("Authorization", "Bearer " + token);
        if (headerHospital != null) {
            request.addHeader(HospitalContextRequestOverrides.HEADER_HOSPITAL_ID, headerHospital.toString());
        }
        return run(request, ignored -> { }, chain -> jwtFilter.doFilter(request, chain.response, chain.chain));
    }

    private Outcome throughKeycloakFilter(String headerHospital, Consumer<Void> inChain) throws Exception {
        Jwt jwt = Jwt.withTokenValue("kc-token")
            .header("alg", "RS256")
            .subject(UUID.randomUUID().toString())
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(300))
            .claim("preferred_username", "dual.account")
            .claim("appUserId", USER_ID.toString())
            .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt,
            List.of(new SimpleGrantedAuthority(ROLE_DOCTOR), new SimpleGrantedAuthority(ROLE_HOSPITAL_ADMIN)),
            "dual.account"));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", REQUEST_PATH);
        if (headerHospital != null) {
            request.addHeader(HospitalContextRequestOverrides.HEADER_HOSPITAL_ID, headerHospital);
        }
        return run(request, inChain == null ? ignored -> { } : inChain,
            chain -> keycloakFilter.doFilter(request, chain.response, chain.chain));
    }

    private record Chain(MockHttpServletResponse response, FilterChain chain) { }

    private interface FilterCall {
        void run(Chain chain) throws Exception;
    }

    private Outcome run(MockHttpServletRequest request, Consumer<Void> inChain, FilterCall call) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Outcome> seen = new AtomicReference<>();
        FilterChain chain = (req, resp) -> {
            {
                inChain.accept(null);
                Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
                Set<String> authorities = new java.util.LinkedHashSet<>();
                authentication.getAuthorities().forEach(a -> authorities.add(a.getAuthority()));
                seen.set(new Outcome(200, null, HospitalContextHolder.getContextOrEmpty(), authorities,
                    ClinicalActor.isAdministrativeLabReader(),
                    ClinicalActor.holdsOwnRoleWhereTheRequestActs(authentication, ClinicalActor.LAB_VALUE_READER_ROLES)));
            }
        };
        // As in the application: the request is bound before the security filters run.
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
            new org.springframework.web.context.request.ServletRequestAttributes(request));
        try {
            call.run(new Chain(response, chain));
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        if (seen.get() != null) {
            return seen.get();
        }
        return new Outcome(response.getStatus(), response.getContentAsString(), null, Set.of(), false, false);
    }

    private static TenantRoleAssignment at(UUID hospitalId, String role) {
        return new TenantRoleAssignment(hospitalId, ORG, role, role, true, FacilityType.HOSPITAL);
    }

    private static final class PrincipalStub implements HospitalUserDetails {
        private final String username;
        private final Collection<? extends GrantedAuthority> authorities;

        private PrincipalStub(String username, Collection<? extends GrantedAuthority> authorities) {
            this.username = username;
            this.authorities = authorities;
        }

        @Override public UUID getUserId() { return USER_ID; }
        @Override public Collection<? extends GrantedAuthority> getAuthorities() { return authorities; }
        @Override public String getPassword() { return ""; }
        @Override public String getUsername() { return username; }
        @Override public boolean isAccountNonExpired() { return true; }
        @Override public boolean isAccountNonLocked() { return true; }
        @Override public boolean isCredentialsNonExpired() { return true; }
        @Override public boolean isEnabled() { return true; }
    }
}
