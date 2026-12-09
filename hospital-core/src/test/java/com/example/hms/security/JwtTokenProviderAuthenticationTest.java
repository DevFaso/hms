package com.example.hms.security;

import com.example.hms.security.oidc.KeycloakJwtAuthenticationConverter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * Behaviour test for {@link JwtTokenProvider#getAuthenticationFromJwt(String)} —
 * specifically the email-verification gate that rejects JWTs whose subject
 * resolves to a disabled / unverified {@link HospitalUserDetails}.
 *
 * <p>The login endpoint already throws {@link DisabledException} via Spring's
 * {@code DaoAuthenticationProvider}; this test guards the parallel JWT path so
 * a token issued through any other code path (cookie refresh, MFA exchange,
 * cross-service handoff) cannot grant role-based access to an inactive account.
 */
@ExtendWith(MockitoExtension.class)
class JwtTokenProviderAuthenticationTest {

    @Mock
    private HospitalUserDetailsService userDetailsService;

    @Mock
    private com.example.hms.security.auth.TenantRoleAssignmentAccessor tenantRoleAssignmentAccessor;

    private JwtTokenProvider provider;

    @BeforeEach
    void setUp() {
        provider = new JwtTokenProvider(userDetailsService, tenantRoleAssignmentAccessor);
        // HMAC mode is plenty for getAuthenticationFromJwt — the asymmetric path is
        // exercised in JwtTokenProviderAsymmetricTest.
        ReflectionTestUtils.setField(provider, "jwtSecret",
            "dev-secret-change-me-in-production-minimum-256-bits-long!!");
        ReflectionTestUtils.setField(provider, "accessTokenExpirationMs", 900_000L);
        ReflectionTestUtils.setField(provider, "refreshTokenExpirationMs", 172_800_000L);
        ReflectionTestUtils.setField(provider, "rsaPrivateKeyPem", "");
        ReflectionTestUtils.setField(provider, "rsaPublicKeyPem", "");
        ReflectionTestUtils.setField(provider, "previousPublicKeyPem", "");
        provider.init();
    }

    @Test
    @DisplayName("getAuthenticationFromJwt rejects token for a disabled user with DisabledException")
    void rejectsDisabledUser() {
        UUID userId = UUID.randomUUID();
        String username = "unverified.patient";
        TokenUserDescriptor descriptor = new TokenUserDescriptor(
            userId, username, List.of("ROLE_PATIENT"));

        // A signed, valid JWT bound to this username
        String token = provider.generateAccessToken(descriptor);
        assertThat(token).isNotBlank();

        when(userDetailsService.loadUserByUsername(username))
            .thenReturn(new StubHospitalUserDetails(userId, username, /*enabled=*/ false,
                List.of(new SimpleGrantedAuthority("ROLE_PATIENT"))));

        assertThatThrownBy(() -> provider.getAuthenticationFromJwt(token))
            .isInstanceOf(DisabledException.class)
            // The exception message must NOT contain the username — defense-in-depth
            // against future call sites that might serialize the exception (audit logs,
            // error pages). The username belongs in the structured server log only.
            .hasMessage("Account is disabled or unverified.");
    }

    private static com.example.hms.model.User user(UUID id, String username, java.time.LocalDateTime changedAt) {
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setId(id);
        user.setUsername(username);
        user.setPasswordHash("x");
        user.setActive(true);
        user.setPasswordChangedAt(changedAt);
        return user;
    }

    @Test
    @DisplayName("QA D114: a token issued before the last password change is refused")
    void rejectsTokenIssuedBeforePasswordChange() {
        UUID userId = UUID.randomUUID();
        String username = "changed.password";
        String token = provider.generateAccessToken(new TokenUserDescriptor(userId, username, List.of("ROLE_PATIENT")));
        java.time.LocalDateTime changedLater = java.time.LocalDateTime.now().plusSeconds(5);
        CustomUserDetails details = new CustomUserDetails(
            user(userId, username, changedLater),
            List.of(new SimpleGrantedAuthority("ROLE_PATIENT")));
        when(userDetailsService.loadUserByUsername(username)).thenReturn(details);

        assertThatThrownBy(() -> provider.getAuthenticationFromJwt(token))
            .isInstanceOf(org.springframework.security.authentication.CredentialsExpiredException.class);
    }

    @Test
    @DisplayName("QA D114: a token issued after the last password change still works")
    void acceptsTokenIssuedAfterPasswordChange() {
        UUID userId = UUID.randomUUID();
        String username = "changed.earlier";
        String token = provider.generateAccessToken(new TokenUserDescriptor(userId, username, List.of("ROLE_PATIENT")));
        CustomUserDetails details = new CustomUserDetails(
            user(userId, username, java.time.LocalDateTime.now().minusMinutes(5)),
            List.of(new SimpleGrantedAuthority("ROLE_PATIENT")));
        when(userDetailsService.loadUserByUsername(username)).thenReturn(details);
        lenient().when(tenantRoleAssignmentAccessor.findAssignmentsForUser(userId)).thenReturn(List.of());

        assertThat(provider.getAuthenticationFromJwt(token)).isNotNull();
    }

    @Test
    @DisplayName("getAuthenticationFromJwt returns Authentication for an enabled user")
    void enabledUserAuthenticatesNormally() {
        UUID userId = UUID.randomUUID();
        String username = "verified.doctor";
        TokenUserDescriptor descriptor = new TokenUserDescriptor(
            userId, username, List.of("ROLE_DOCTOR"));

        String token = provider.generateAccessToken(descriptor);

        StubHospitalUserDetails details = new StubHospitalUserDetails(
            userId, username, /*enabled=*/ true,
            List.of(new SimpleGrantedAuthority("ROLE_DOCTOR")));
        when(userDetailsService.loadUserByUsername(username)).thenReturn(details);
        // tenantRoleAssignmentAccessor isn't consulted on the happy path because the
        // descriptor already supplied roles; declared lenient just in case the impl
        // changes to fall back to tenant lookup.
        lenient().when(tenantRoleAssignmentAccessor.findAssignmentsForUser(userId))
            .thenReturn(List.of());

        Authentication auth = provider.getAuthenticationFromJwt(token);

        assertThat(auth).isNotNull();
        assertThat(auth.getName()).isEqualTo(username);
        assertThat(auth.getAuthorities())
            .extracting(GrantedAuthority::getAuthority)
            .contains("ROLE_DOCTOR");
        assertThat(auth.getPrincipal()).isSameAs(details);
    }

    @Test
    @DisplayName("a super-admin's request authorities are exactly RoleExpansion's — the JWT path has no list of its own")
    void superAdminAuthoritiesComeFromRoleExpansion() {
        UUID userId = UUID.randomUUID();
        String username = "platform.admin";
        String token = provider.generateAccessToken(
            new TokenUserDescriptor(userId, username, List.of("ROLE_SUPER_ADMIN")));
        when(userDetailsService.loadUserByUsername(username)).thenReturn(new StubHospitalUserDetails(
            userId, username, true, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
        lenient().when(tenantRoleAssignmentAccessor.findAssignmentsForUser(userId)).thenReturn(List.of());

        Authentication auth = provider.getAuthenticationFromJwt(token);

        assertThat(auth.getAuthorities())
            .extracting(GrantedAuthority::getAuthority)
            .containsExactlyElementsOf(RoleExpansion.expand(List.of("ROLE_SUPER_ADMIN")));
    }

    /**
     * The same CANONICAL role list ({@code ROLE_} + upper case, as the role
     * table stores them), once on a token HMS minted and once on a Keycloak
     * token, must authenticate with the same authorities in the same order:
     * both paths widen through {@link RoleExpansion} and nothing else. For a
     * non-canonical name the paths differ; see the test after this one.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("roleLists")
    @DisplayName("a Keycloak token and an HMS token with the same canonical role names carry the same authorities")
    void sameCanonicalRolesSameAuthoritiesOnBothPaths(List<String> roles) {
        UUID userId = UUID.randomUUID();
        String username = "parity.user";
        String token = provider.generateAccessToken(new TokenUserDescriptor(userId, username, roles));
        when(userDetailsService.loadUserByUsername(username)).thenReturn(new StubHospitalUserDetails(
            userId, username, true, List.of()));
        lenient().when(tenantRoleAssignmentAccessor.findAssignmentsForUser(userId)).thenReturn(List.of());

        List<String> passwordPath = provider.getAuthenticationFromJwt(token).getAuthorities().stream()
            .map(GrantedAuthority::getAuthority).toList();
        Jwt keycloakToken = Jwt.withTokenValue("kc")
            .header("alg", "RS256")
            .subject(username)
            .claim("realm_access", Map.of("roles", roles))
            .build();
        List<String> keycloakPath = new KeycloakJwtAuthenticationConverter().convert(keycloakToken)
            .getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();

        assertThat(keycloakPath).containsExactlyElementsOf(passwordPath);
    }

    /**
     * Documents, does not endorse: the Keycloak converter upper-cases a role
     * name before prefixing it, the HMS path only prefixes it. So a
     * non-canonical {@code physician} is {@code ROLE_PHYSICIAN} (and therefore
     * a doctor) over Keycloak but {@code ROLE_physician}, matching no guard,
     * over an HMS token. HMS tokens carry role codes from the role table,
     * which are canonical, so this does not arise there today; it is why the
     * parity test above is scoped to canonical names.
     */
    @Test
    @DisplayName("known difference: a non-canonical role name is upper-cased over Keycloak only")
    void nonCanonicalRoleNamesDifferBetweenThePaths() {
        UUID userId = UUID.randomUUID();
        String username = "lowercase.user";
        String token = provider.generateAccessToken(new TokenUserDescriptor(userId, username, List.of("physician")));
        when(userDetailsService.loadUserByUsername(username)).thenReturn(new StubHospitalUserDetails(
            userId, username, true, List.of()));
        lenient().when(tenantRoleAssignmentAccessor.findAssignmentsForUser(userId)).thenReturn(List.of());

        List<String> passwordPath = provider.getAuthenticationFromJwt(token).getAuthorities().stream()
            .map(GrantedAuthority::getAuthority).toList();
        Jwt keycloakToken = Jwt.withTokenValue("kc")
            .header("alg", "RS256")
            .subject(username)
            .claim("realm_access", Map.of("roles", List.of("physician")))
            .build();
        List<String> keycloakPath = new KeycloakJwtAuthenticationConverter().convert(keycloakToken)
            .getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();

        assertThat(passwordPath).containsExactly("ROLE_physician");
        assertThat(keycloakPath).containsExactly("ROLE_PHYSICIAN", "ROLE_DOCTOR");
    }

    @Test
    void rejectsAnAccountIdDifferentFromTheTokenEvenWhenTheUsernameMatches() {
        String name = "canonical.patient";
        String token = provider.generateAccessToken(new TokenUserDescriptor(UUID.randomUUID(), name, List.of("ROLE_PATIENT")));
        when(userDetailsService.loadUserByUsername(name)).thenReturn(new StubHospitalUserDetails(
            UUID.randomUUID(), name, true, List.of()));
        assertThatThrownBy(() -> provider.getAuthenticationFromJwt(token))
            .isInstanceOf(org.springframework.security.authentication.BadCredentialsException.class)
            .hasMessage("Invalid session identity.");
    }

    @Test
    void rejectsADifferentCanonicalUsernameEvenWhenTheAccountIdMatches() {
        UUID id = UUID.randomUUID();
        String token = provider.generateAccessToken(new TokenUserDescriptor(id, "before", List.of("ROLE_PATIENT")));
        when(userDetailsService.loadUserByUsername("before")).thenReturn(new StubHospitalUserDetails(
            id, "different", true, List.of()));
        assertThatThrownBy(() -> provider.getAuthenticationFromJwt(token))
            .isInstanceOf(org.springframework.security.authentication.BadCredentialsException.class);
    }

    static Stream<List<String>> roleLists() {
        return Stream.of(
            List.of("ROLE_SUPER_ADMIN"),
            List.of("ROLE_PHYSICIAN"),
            List.of("ROLE_SURGEON", "ROLE_PATIENT"),
            List.of("ROLE_HOSPITAL_ADMIN", "ROLE_DOCTOR"),
            List.of("ROLE_NURSE", "ROLE_STAFF"));
    }

    /**
     * Minimal HospitalUserDetails stub. Building the full Spring Security UserDetails
     * surface as a Mockito mock is unwieldy — Mockito would have to stub each of the
     * eight UserDetails methods, and the relevant flag (isEnabled) needs to flip
     * between cases. A typed test double makes the contract explicit.
     */
    private record StubHospitalUserDetails(
        UUID userId,
        String username,
        boolean enabled,
        Collection<? extends GrantedAuthority> authorities
    ) implements HospitalUserDetails {

        @Override public UUID getUserId() { return userId; }
        @Override public Collection<? extends GrantedAuthority> getAuthorities() { return authorities; }
        @Override public String getPassword() { return "irrelevant"; }
        @Override public String getUsername() { return username; }
        @Override public boolean isAccountNonExpired() { return true; }
        @Override public boolean isAccountNonLocked() { return true; }
        @Override public boolean isCredentialsNonExpired() { return true; }
        @Override public boolean isEnabled() { return enabled; }
    }
}
