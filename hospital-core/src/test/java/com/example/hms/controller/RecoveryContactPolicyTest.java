package com.example.hms.controller;

import com.example.hms.service.RoleService;
import com.example.hms.service.UserCredentialLifecycleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@SpringJUnitConfig(RecoveryContactPolicyTest.PolicyConfiguration.class)
class RecoveryContactPolicyTest {
    @Configuration
    @EnableMethodSecurity
    static class PolicyConfiguration {
        @Bean
        RoleService roles() {
            return mock(RoleService.class);
        }

        @Bean
        UserCredentialLifecycleService credentials() {
            return mock(UserCredentialLifecycleService.class);
        }
    }

    @Autowired private RoleService roleService;
    @Autowired private UserCredentialLifecycleService userCredentialLifecycleService;

    @Test
    @WithMockUser(roles = "SUPER_ADMIN")
    void administrativeWritesAreDeniedAtTheServiceBoundary() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> roleService.assignPermissions(id, Set.of(UUID.randomUUID())))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> new RoleController(roleService).setPermissions(id, Set.of()))
            .isInstanceOf(AccessDeniedException.class);
        var controller = new SuperAdminCredentialLifecycleController(userCredentialLifecycleService);
        assertThatThrownBy(() -> controller.upsertRecoveryContacts(id, List.of()))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @WithMockUser
    void selfServiceChangesAreDeniedToo() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> userCredentialLifecycleService.upsertRecoveryContacts(id, List.of()))
            .isInstanceOf(AccessDeniedException.class);
    }
}
