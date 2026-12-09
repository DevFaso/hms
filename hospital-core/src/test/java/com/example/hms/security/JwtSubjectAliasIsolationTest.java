package com.example.hms.security;

import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class JwtSubjectAliasIsolationTest {
    @Test
    void tokenSubjectsNeverResolveThroughPasswordContactAliases() {
        var users = mock(UserRepository.class);
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        var details = new CustomUserDetailsService(users, assignments);
        var tokens = new JwtTokenProvider(details, mock(TenantRoleAssignmentAccessor.class));
        ReflectionTestUtils.setField(tokens, "jwtSecret", "subject-isolation-fixture-secret-minimum-256-bits-long!!");
        ReflectionTestUtils.setField(tokens, "accessTokenExpirationMs", 900_000L);
        ReflectionTestUtils.setField(tokens, "refreshTokenExpirationMs", 172_800_000L);
        ReflectionTestUtils.setField(tokens, "rsaPrivateKeyPem", "");
        ReflectionTestUtils.setField(tokens, "rsaPublicKeyPem", "");
        ReflectionTestUtils.setField(tokens, "previousPublicKeyPem", "");
        tokens.init();
        String subject = "00001009";
        String token = tokens.generateAccessToken(new TokenUserDescriptor(UUID.randomUUID(), subject, List.of("ROLE_PATIENT")));
        User contactOwner = User.builder().username("patient.contact").phoneNumber("+22600001009")
            .loginByPhone(true).loginVerifiedPhone("+22600001009").build();
        contactOwner.setId(UUID.randomUUID());
        Role role = new Role(); role.setCode("ROLE_PATIENT");
        contactOwner.getUserRoles().add(UserRole.builder().role(role).build());
        when(users.findByUsernameIgnoreCase(subject)).thenReturn(Optional.empty());
        when(assignments.findByUser(contactOwner)).thenReturn(Set.of());
        when(users.findLoginCandidates(anyString(), anyCollection(), anyCollection(), anyCollection(), anyBoolean(), any()))
            .thenReturn(List.of(contactOwner));
        assertThat(details.loadForPasswordLogin(subject).getUserId()).isEqualTo(contactOwner.getId());
        clearInvocations(users);
        assertThatThrownBy(() -> tokens.getAuthenticationFromJwt(token)).isInstanceOf(UsernameNotFoundException.class);
        verify(users, never()).findLoginCandidates(anyString(), anyCollection(), anyCollection(), anyCollection(), anyBoolean(), any());
    }
}
