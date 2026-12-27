package com.example.hms.controller;

import com.example.hms.service.UserCredentialLifecycleService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class RecoveryContactPolicyTest {
    @Test
    void administrativeUpdatesLeaveStoredContactsAlone() {
        var service = mock(UserCredentialLifecycleService.class);
        var controller = new SuperAdminCredentialLifecycleController(service);
        var response = controller.upsertRecoveryContacts(UUID.randomUUID(), List.of());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        verifyNoInteractions(service);
    }
}
