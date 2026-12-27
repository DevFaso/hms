package com.example.hms.controller;

import com.example.hms.payload.dto.superadmin.PlatformRegistrySnapshotDTO;
import com.example.hms.payload.dto.superadmin.SuperAdminPlatformRegistrySummaryDTO;
import com.example.hms.service.SuperAdminPlatformRegistryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SuperAdminPlatformRegistryControllerTest {

    @Mock
    private SuperAdminPlatformRegistryService registryService;

    @InjectMocks
    private SuperAdminPlatformRegistryController controller;

    @Test
    void getRegistrySummaryReturnsServiceResponse() {
        SuperAdminPlatformRegistrySummaryDTO summary = SuperAdminPlatformRegistrySummaryDTO.builder()
            .modules(List.of())
            .automationTasks(List.of())
            .actions(SuperAdminPlatformRegistrySummaryDTO.ActionPanelDTO.builder()
                .totalIntegrations(5)
                .pendingIntegrations(2)
                .disabledLinks(1)
                .build())
            .build();

        when(registryService.getRegistrySummary()).thenReturn(summary);

        ResponseEntity<SuperAdminPlatformRegistrySummaryDTO> response = controller.getRegistrySummary();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo(summary);
        verify(registryService).getRegistrySummary();
    }

    @Test
    void exportSnapshotReturnsLatestSnapshot() {
        PlatformRegistrySnapshotDTO snapshot = PlatformRegistrySnapshotDTO.builder()
            .generatedAt(LocalDateTime.now())
            .summary(SuperAdminPlatformRegistrySummaryDTO.builder().build())
            .build();

        when(registryService.getRegistrySnapshot()).thenReturn(snapshot);

        ResponseEntity<PlatformRegistrySnapshotDTO> response = controller.exportSnapshot();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo(snapshot);
        verify(registryService).getRegistrySnapshot();
    }
}
