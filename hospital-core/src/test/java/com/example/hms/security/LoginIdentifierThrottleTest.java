package com.example.hms.security;

import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LoginIdentifierThrottleTest {
    @Test
    void failuresThroughAliasesLockAccountAndIdentifierIndependently() {
        var users = mock(UserRepository.class);
        var store = new InMemoryLoginAttemptStore();
        var service = new LoginAttemptService(store, users, mock(com.example.hms.repository.UserRoleHospitalAssignmentRepository.class));
        UUID id = UUID.randomUUID();
        when(users.findIdsByUsernameIgnoreCase(anyString())).thenReturn(List.of());
        when(users.findIdsByUsernameIgnoreCase("awa")).thenReturn(List.of(id));
        User user = User.builder().username("awa").build(); user.setId(id);
        var role = new com.example.hms.model.Role(); role.setCode("ROLE_DOCTOR");
        user.getUserRoles().add(com.example.hms.model.UserRole.builder().role(role).build());
        when(users.findLoginCandidates(anyString(), anyCollection(), anyCollection(), anyCollection(), anyBoolean(), any()))
            .thenReturn(List.of(user));
        service.recordFailure("AWA@test.invalid");
        service.recordFailure("awa@test.invalid");
        service.recordFailure("00001001");
        service.recordFailure("0022600001001");
        service.recordFailure("awa");
        assertThat(service.isLocked("awa")).isTrue();
        assertThat(service.isLocked("+22600001001")).isTrue();
        service.resetAttempts(id);
        assertThat(service.isLocked("awa")).isFalse();
        for (int i = 0; i < 3; i++) service.recordFailure("awa@test.invalid");
        service.resetAttempts(id);
        assertThat(service.isLocked("awa@test.invalid")).isTrue();
        service.resetIdentifier("AWA@test.invalid");
        assertThat(service.isLocked("awa@test.invalid")).isFalse();
    }
}
