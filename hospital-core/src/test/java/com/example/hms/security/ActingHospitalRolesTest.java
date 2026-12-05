package com.example.hms.security;

import com.example.hms.enums.FacilityType;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.security.auth.TenantRoleAssignment;
import com.example.hms.security.context.HospitalContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** QA D5204: the rule itself ({@link ActingHospitalRoles}) and the second-factor rule ({@link SecondFactorRule}). */
@DisplayName("D5204: ActingHospitalRoles and SecondFactorRule")
class ActingHospitalRolesTest {

    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();

    @Test
    @DisplayName("a session acts through the rows of its own roles, a doctor session through a surgeon's row, and every patient row")
    void ofSessionKeepsTheSessionsRows() {
        List<TenantRoleAssignment> rows = List.of(row(A, "ROLE_SURGEON"), row(B, "ROLE_HOSPITAL_ADMIN"),
            row(B, "PATIENT"), new TenantRoleAssignment(null, null, "ROLE_SUPER_ADMIN", "SA", true, null));

        assertThat(ActingHospitalRoles.ofSession(rows, Set.of("ROLE_DOCTOR")))
            .extracting(TenantRoleAssignment::roleCode).containsExactly("ROLE_SURGEON", "PATIENT");
        assertThat(ActingHospitalRoles.ofSession(rows, Set.of("ROLE_HOSPITAL_ADMIN")))
            .extracting(TenantRoleAssignment::roleCode).containsExactly("ROLE_HOSPITAL_ADMIN", "PATIENT");
        assertThat(ActingHospitalRoles.ofSession(rows, null)).isSameAs(rows);
    }

    @Test
    @DisplayName("the MFA challenge carries no session role set; a role session carries its ROLE_ authorities")
    void sessionRolesOf() {
        var challenge = new UsernamePasswordAuthenticationToken("u", "t",
            List.of(new SimpleGrantedAuthority(MfaChallengeScope.AUTHORITY)));
        var doctor = new UsernamePasswordAuthenticationToken("u", "t",
            List.of(new SimpleGrantedAuthority("ROLE_DOCTOR"), new SimpleGrantedAuthority("SCOPE_x")));

        assertThat(ActingHospitalRoles.sessionRolesOf(challenge)).isNull();
        assertThat(ActingHospitalRoles.sessionRolesOf(null)).isNull();
        assertThat(ActingHospitalRoles.sessionRolesOf(doctor)).containsExactly("ROLE_DOCTOR");
    }

    @Test
    @DisplayName("pinned to B, a role held only at A goes; global roles, non-role authorities and a super-admin keep theirs")
    void authoritiesAtTheActingHospital() {
        HospitalContext atB = HospitalContext.builder()
            .activeHospitalId(B).permittedHospitalIds(Set.of(A, B))
            .hospitalRoles(Map.of(A, Set.of("ROLE_SURGEON"), B, Set.of("ROLE_HOSPITAL_ADMIN")))
            .globalRoles(Set.of("ROLE_PATIENT"))
            .build();
        List<String> authorities = List.of("ROLE_SURGEON", "ROLE_DOCTOR", "ROLE_HOSPITAL_ADMIN", "ROLE_PATIENT",
            "ROLE_LEGACY_ONLY", "SCOPE_openid");

        assertThat(ActingHospitalRoles.authoritiesAt(authorities, atB, false))
            .containsExactly("ROLE_HOSPITAL_ADMIN", "ROLE_PATIENT", "ROLE_LEGACY_ONLY", "SCOPE_openid");
        assertThat(ActingHospitalRoles.authoritiesAt(authorities, atB.toBuilder().activeHospitalId(A).build(), false))
            .containsExactly("ROLE_SURGEON", "ROLE_DOCTOR", "ROLE_PATIENT", "ROLE_LEGACY_ONLY", "SCOPE_openid");
        assertThat(ActingHospitalRoles.authoritiesAt(authorities, atB.toBuilder().superAdmin(true).headerOverridden(true).build(), true))
            .containsExactlyElementsOf(authorities);
        assertThat(ActingHospitalRoles.authoritiesAt(authorities, atB.toBuilder().activeHospitalId(null).build(), false))
            .as("pinned nowhere: nothing to narrow to")
            .containsExactlyElementsOf(authorities);
    }

    @Test
    @DisplayName("the second factor is decided from every role held, whatever the session picked")
    void secondFactorFromEveryRoleHeld() {
        User user = User.builder().username("dual").build();
        List<UserRoleHospitalAssignment> held = List.of(assignment(user, "ROLE_DOCTOR"),
            assignment(user, "ROLE_HOSPITAL_ADMIN"));

        assertThat(SecondFactorRule.requiredFor(user, held, List.of("ROLE_HOSPITAL_ADMIN"))).isTrue();
        assertThat(SecondFactorRule.requiredFor(user, List.of(assignment(user, "ROLE_DOCTOR")),
            List.of("ROLE_HOSPITAL_ADMIN"))).isFalse();
        assertThat(SecondFactorRule.requiredFor(user, List.of(assignment(user, "ROLE_SURGEON")),
            List.of("ROLE_DOCTOR"))).as("a surgeon is a doctor").isTrue();
        assertThat(SecondFactorRule.requiredFor(user, held, List.of())).isFalse();
    }

    private static TenantRoleAssignment row(UUID hospital, String role) {
        return new TenantRoleAssignment(hospital, null, role, role, true, FacilityType.HOSPITAL);
    }

    private static UserRoleHospitalAssignment assignment(User user, String code) {
        return UserRoleHospitalAssignment.builder().user(user).role(Role.builder().code(code).build())
            .active(true).build();
    }
}
