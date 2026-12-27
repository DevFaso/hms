package com.example.hms.controller;

import com.example.hms.enums.RoleBlueprint;
import com.example.hms.payload.dto.RoleRequestDTO;
import com.example.hms.service.RoleService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class RolePermissionPolicyTest {
    private final RoleService roles = mock(RoleService.class);
    private final RoleController controller = new RoleController(roles);
    private final UUID id = UUID.randomUUID();

    @Test
    void permissionAssignmentsAreReadOnly() {
        assertThat(controller.setPermissions(id, Set.of()).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        for (var request : List.of(
                RoleRequestDTO.builder().permissionIds(Set.of()).build(),
                RoleRequestDTO.builder().permissionIds(Set.of(id)).build(),
                RoleRequestDTO.builder().templateRoleId(id).build(),
                RoleRequestDTO.builder().blueprint(RoleBlueprint.CLINICAL_LEADERSHIP).build())) {
            assertThat(controller.update(id, request).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(controller.create(request).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        }
        verifyNoInteractions(roles);
    }

    @Test
    void metadataIsStillEditable() {
        var request = RoleRequestDTO.builder().build();
        controller.create(request);
        controller.update(id, request);
        verify(roles).create(request);
        verify(roles).update(id, request);
    }
}
