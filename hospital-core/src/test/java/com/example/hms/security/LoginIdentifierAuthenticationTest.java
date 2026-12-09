package com.example.hms.security;

import com.example.hms.model.*;
import com.example.hms.repository.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.*;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LoginIdentifierAuthenticationTest {
    @Test
    void unknownOptedOutAndWrongPasswordHaveSameFailureAndAllCompareAPassword() {
        var users = mock(UserRepository.class);
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        var encoder = spy(new BCryptPasswordEncoder(4));
        var provider = new DaoAuthenticationProvider(new CustomUserDetailsService(users, assignments)::loadForPasswordLogin);
        provider.setPasswordEncoder(encoder);
        User patient = account("patient", "ROLE_PATIENT", encoder.encode("correct"));
        User staff = account("staff", "ROLE_DOCTOR", encoder.encode("correct"));
        when(users.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(users.findLoginCandidates(anyString(), anyCollection(), anyCollection(), anyCollection(), anyBoolean(), any()))
            .thenAnswer(call -> switch ((String) call.getArgument(0)) {
                case "patient@test.invalid" -> List.of(patient);
                case "staff@test.invalid" -> List.of(staff);
                default -> List.of();
            });
        when(assignments.findByUser(any())).thenReturn(Set.of());
        for (String identifier : List.of("unknown@test.invalid", "patient@test.invalid", "staff@test.invalid")) {
            clearInvocations(encoder);
            assertThatThrownBy(() -> provider.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(identifier, "wrong")))
                .isExactlyInstanceOf(BadCredentialsException.class).hasMessage("Bad credentials");
            verify(encoder).matches(eq("wrong"), anyString());
        }
        assertThat(provider.authenticate(UsernamePasswordAuthenticationToken.unauthenticated("STAFF@test.invalid", "correct")).getName())
            .isEqualTo("staff");
    }

    @Test
    void usernameAlwaysWinsOverAnotherAccountsEmail() {
        var users = mock(UserRepository.class);
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        User user = account("someone@test.invalid", "ROLE_PATIENT", "hash");
        when(users.findByUsernameIgnoreCase("someone@test.invalid")).thenReturn(Optional.of(user));
        when(assignments.findByUser(user)).thenReturn(Set.of());
        assertThat(new CustomUserDetailsService(users, assignments).loadUserByUsername("someone@test.invalid").getUserId())
            .isEqualTo(user.getId());
        verify(users, never()).findLoginCandidates(anyString(), anyCollection(), anyCollection(), anyCollection(), anyBoolean(), any());
    }

    private static User account(String username, String roleCode, String password) {
        User user = User.builder().username(username).passwordHash(password).build(); user.setId(UUID.randomUUID());
        Role role = new Role(); role.setCode(roleCode);
        user.getUserRoles().add(UserRole.builder().role(role).build());
        return user;
    }
}
