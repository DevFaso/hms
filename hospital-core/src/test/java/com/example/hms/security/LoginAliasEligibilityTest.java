package com.example.hms.security;

import com.example.hms.model.*;
import com.example.hms.repository.*;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LoginAliasEligibilityTest {
    enum State { OPTED_OUT, UNVERIFIED, AMBIGUOUS, INACTIVE_STAFF, PHONE_ENABLED, EMAIL_ENABLED, STAFF }
    @ParameterizedTest @EnumSource(State.class)
    void authenticationAndThrottleShareTheUsableAliasRule(State state) {
        var users = mock(UserRepository.class);
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        var store = new InMemoryLoginAttemptStore();
        var throttle = new LoginAttemptService(store, users, assignments);
        var details = new CustomUserDetailsService(users, assignments);
        User user = User.builder().username("patient-name").email("patient@example.test").phoneNumber("+22600001001")
            .loginByPhone(state == State.PHONE_ENABLED || state == State.UNVERIFIED)
            .loginByEmail(state == State.EMAIL_ENABLED).isActive(true).build();
        user.setId(UUID.randomUUID());
        user.setLoginVerifiedPhone(state == State.UNVERIFIED ? "+22300001001" : user.getPhoneNumber());
        user.setLoginVerifiedEmail(user.getEmail());
        Role role = new Role(); role.setCode(state == State.STAFF || state == State.INACTIVE_STAFF ? "ROLE_DOCTOR" : "ROLE_PATIENT");
        user.getUserRoles().add(UserRole.builder().role(role).build());
        when(assignments.findByUser(user)).thenReturn(state == State.INACTIVE_STAFF
            ? Set.of(UserRoleHospitalAssignment.builder().role(role).active(false).build()) : Set.of());
        when(users.findIdsByUsernameIgnoreCase(anyString())).thenReturn(List.of());
        when(users.findIdsByUsernameIgnoreCase(user.getUsername())).thenReturn(List.of(user.getId()));
        when(users.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(users.findLoginCandidates(anyString(), anyCollection(), anyCollection(), anyCollection(), anyBoolean(), any()))
            .thenReturn(state == State.AMBIGUOUS ? List.of(user, new User()) : List.of(user));
        String identifier = state == State.EMAIL_ENABLED ? user.getEmail() : "00001001";
        boolean allowed = state == State.PHONE_ENABLED || state == State.EMAIL_ENABLED || state == State.STAFF;
        if (allowed) assertThat(details.loadForPasswordLogin(identifier).getUserId()).isEqualTo(user.getId());
        else assertThatThrownBy(() -> details.loadForPasswordLogin(identifier)).isInstanceOf(org.springframework.security.core.userdetails.UsernameNotFoundException.class);
        assertThat(throttle.accountIdFor(identifier)).isEqualTo(allowed ? user.getId() : null);
        for (int n = 0; n < 5; n++) throttle.recordFailure(identifier);
        assertThat(throttle.isLocked(identifier)).isTrue();
        assertThat(throttle.isLocked(user.getUsername())).isEqualTo(allowed);
        assertThat(throttle.remainingAccountLockMs(user.getId()) > 0).isEqualTo(allowed);
        if (!allowed) {
            assertThat(throttle.isLocked(user.getEmail())).isFalse();
            for (int n = 0; n < 5; n++) throttle.recordFailure(user.getUsername());
            assertThat(throttle.isLocked(user.getUsername())).isTrue();
            assertThat(throttle.isLocked(user.getEmail())).isFalse();
        }
    }

    @ParameterizedTest @EnumSource(value = State.class, names = {"STAFF", "OPTED_OUT"})
    void emailAndPhoneKeepIndependentIdentifierBucketsWhenTheyAreNotUsable(State state) {
        var users = mock(UserRepository.class);
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        var service = new LoginAttemptService(new InMemoryLoginAttemptStore(), users, assignments);
        User user = User.builder().username("holder").email("holder@example.test").phoneNumber("+22600001001").build();
        user.setId(UUID.randomUUID());
        Role role = new Role(); role.setCode(state == State.STAFF ? "ROLE_DOCTOR" : "ROLE_PATIENT");
        user.getUserRoles().add(UserRole.builder().role(role).build());
        when(users.findIdsByUsernameIgnoreCase(anyString())).thenReturn(List.of());
        when(users.findIdsByUsernameIgnoreCase("holder")).thenReturn(List.of(user.getId()));
        when(users.findLoginCandidates(anyString(), anyCollection(), anyCollection(), anyCollection(), anyBoolean(), any())).thenReturn(List.of(user));
        for (int n = 0; n < 5; n++) service.recordFailure(user.getEmail());
        assertThat(service.isLocked("holder")).isEqualTo(state == State.STAFF);
        assertThat(service.isLocked(user.getPhoneNumber())).isEqualTo(state == State.STAFF);
    }
}
