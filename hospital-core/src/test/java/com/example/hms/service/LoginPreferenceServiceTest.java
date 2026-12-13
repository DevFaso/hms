package com.example.hms.service;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.model.*;
import com.example.hms.repository.*;
import com.example.hms.security.CustomUserDetails;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LoginPreferenceServiceTest {
    @Test
    void selfOnlyVerifiedUniqueChoicesAndAudit() {
        var users = mock(UserRepository.class);
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        var audit = mock(AuditEventLogService.class);
        var service = new LoginPreferenceService(users, assignments, audit);
        User user = User.builder().username("patient").email("patient@test.invalid").phoneNumber("+22600001001").build();
        user.setId(UUID.randomUUID());
        Role role = new Role(); role.setCode("ROLE_PATIENT");
        user.getUserRoles().add(UserRole.builder().role(role).build());
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        when(users.lockForNotificationPreferences(user.getId())).thenReturn(Optional.of(user));
        when(assignments.findByUser(user)).thenReturn(Set.of());
        when(users.findLoginCandidates(anyString(), anyCollection(), anyCollection(), anyCollection(), anyBoolean(), any()))
            .thenReturn(List.of(user));
        var auth = UsernamePasswordAuthenticationToken.authenticated(new CustomUserDetails(user, List.of()), "", List.of());
        assertThat(service.read(auth).loginByEmail()).isFalse();
        assertThat(service.read(auth).emailUnavailableReason()).isEqualTo("UNVERIFIED");
        assertThatThrownBy(() -> service.update(auth, true, false)).isInstanceOf(BusinessException.class);
        user.setLoginVerifiedEmail(user.getEmail());
        assertThat(service.update(auth, true, false).loginByEmail()).isTrue();
        verify(audit).logEvent(argThat(event -> event.getUserId().equals(user.getId()) && event.getEventDescription().contains("emailEnabled=true")));
        assertThatThrownBy(() -> service.update(auth, true, true)).isInstanceOf(BusinessException.class);
        user.setLoginVerifiedPhone(user.getPhoneNumber());
        assertThat(service.update(auth, true, true).loginByPhone()).isTrue();
        when(users.findLoginCandidates(anyString(), anyCollection(), anyCollection(), anyCollection(), anyBoolean(), any()))
            .thenReturn(List.of(user, User.builder().build()));
        assertThat(service.read(auth).emailUnavailableReason()).isEqualTo("SHARED");
        assertThat(service.update(auth, false, false).loginByEmail()).isFalse();
        assertThatThrownBy(() -> service.update(auth, true, false)).isInstanceOf(BusinessException.class);
        Role staff = new Role(); staff.setCode("ROLE_DOCTOR");
        user.getUserRoles().add(UserRole.builder().role(staff).build());
        assertThat(service.read(auth).emailUnavailableReason()).isEqualTo("STAFF");
        assertThat(service.read(auth).loginByPhone()).isTrue();
        assertThatThrownBy(() -> service.update(auth, false, false)).isInstanceOf(ClientSafeAccessDeniedException.class);
        assertThatThrownBy(() -> service.read(UsernamePasswordAuthenticationToken.authenticated("someone", "", List.of())))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
    }
}
