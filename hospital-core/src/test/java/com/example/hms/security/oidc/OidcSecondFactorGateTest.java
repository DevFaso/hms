package com.example.hms.security.oidc;

import com.example.hms.controller.support.AuthControllerProperties;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("A Keycloak token for a role that requires a second factor is accepted only with otp in amr")
class OidcSecondFactorGateTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final List<String> REQUIRED = List.of("ROLE_SUPER_ADMIN", "ROLE_ADMIN", "ROLE_HOSPITAL_ADMIN");

    private final UserRepository userRepository = mock(UserRepository.class);
    private final UserRoleHospitalAssignmentRepository assignmentRepository =
        mock(UserRoleHospitalAssignmentRepository.class);

    private OidcSecondFactorGate gate(List<String> requiredRoles) {
        return new OidcSecondFactorGate(userRepository, assignmentRepository,
            new AuthControllerProperties("https://localhost", requiredRoles, false, "", "", "", ""));
    }

    private static JwtAuthenticationToken token(Object amr, String... roles) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("sub", "kc-subject");
        if (amr != null) {
            claims.put("amr", amr);
        }
        Instant now = Instant.now();
        Jwt jwt = new Jwt("token", now, now.plusSeconds(60), Map.of("alg", "RS256"), claims);
        return new JwtAuthenticationToken(jwt,
            List.of(roles).stream().<GrantedAuthority>map(SimpleGrantedAuthority::new).toList(), "someone");
    }

    /** The linked account holds {@code role} through one active assignment. */
    private void accountHolds(String role) {
        User account = new User();
        account.setId(USER_ID);
        UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
        assignment.setActive(true);
        assignment.setRole(Role.builder().code(role).build());
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(account));
        when(assignmentRepository.findByUser(account)).thenReturn(Set.of(assignment));
    }

    @Test
    @DisplayName("each administrator role claimed by a password-only token is refused, linked account or not")
    void passwordOnlyAdministratorTokenIsRefused() {
        for (String role : REQUIRED) {
            assertThat(gate(REQUIRED).refuses(token(List.of("pwd"), role), null)).as(role + ", amr pwd").isTrue();
            assertThat(gate(REQUIRED).refuses(token(null, role), null)).as(role + ", no amr").isTrue();
        }
    }

    @Test
    @DisplayName("the same token with otp in amr is accepted, without reading the account")
    void tokenWithOtpIsAccepted() {
        for (String role : REQUIRED) {
            assertThat(gate(REQUIRED).refuses(token(List.of("pwd", "otp"), role), USER_ID)).as(role).isFalse();
        }
        verifyNoInteractions(userRepository, assignmentRepository);
    }

    @Test
    @DisplayName("a role the list does not name needs no second factor")
    void unlistedRoleIsAccepted() {
        accountHolds("ROLE_NURSE");
        assertThat(gate(REQUIRED).refuses(token(List.of("pwd"), "ROLE_NURSE"), USER_ID)).isFalse();
        assertThat(gate(REQUIRED).refuses(token(List.of("pwd"), "ROLE_NURSE"), null)).isFalse();
    }

    @Test
    @DisplayName("a role the linked account holds decides too, whatever role the token claims")
    void linkedAccountRoleDecides() {
        accountHolds("ROLE_HOSPITAL_ADMIN");
        assertThat(gate(REQUIRED).refuses(token(List.of("pwd"), "ROLE_NURSE"), USER_ID)).isTrue();
        assertThat(gate(REQUIRED).refuses(token(List.of("pwd", "otp"), "ROLE_NURSE"), USER_ID)).isFalse();
    }

    @Test
    @DisplayName("a role widened to a listed one counts, as on the password path")
    void widenedRoleCounts() {
        // A surgeon is a doctor on every request (RoleExpansion).
        assertThat(gate(List.of("ROLE_DOCTOR")).refuses(token(List.of("pwd"), "ROLE_SURGEON"), null)).isTrue();
    }

    @Test
    @DisplayName("with no role listed, nothing is refused")
    void emptyListRefusesNothing() {
        assertThat(gate(List.of()).refuses(token(null, "ROLE_SUPER_ADMIN"), null)).isFalse();
    }

    @Test
    @DisplayName("the refusal is the step-up challenge: 401 insufficient_user_authentication")
    void refusalIsTheStepUpChallenge() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        OidcSecondFactorGate.writeRefusal(response);
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate"))
            .startsWith("Bearer ").contains("error=\"insufficient_user_authentication\"");
    }
}
