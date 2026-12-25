package com.example.hms.controller;

import com.example.hms.payload.dto.UserRoleHospitalAssignmentResponseDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentBatchResponseDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentBulkImportRequestDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentBulkImportResponseDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentBulkImportResultDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentMultiRequestDTO;
import com.example.hms.security.HospitalUserDetailsService;
import com.example.hms.security.JwtTokenProvider;
import com.example.hms.security.TokenBlacklistService;
import com.example.hms.security.WsTicketService;
import com.example.hms.service.UserRoleHospitalAssignmentService;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = UserRoleHospitalAssignmentController.class)
@AutoConfigureMockMvc(addFilters = false)
class UserRoleHospitalAssignmentControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private UserRoleHospitalAssignmentService assignmentService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private TokenBlacklistService tokenBlacklistService;

    @MockitoBean
    private WsTicketService wsTicketService;

    @MockitoBean
    private HospitalUserDetailsService hospitalUserDetailsService;

    @MockitoBean
    private com.example.hms.service.OrganizationLifecycleStatusService lifecycleStatusService;

    /** PR #228 review fixup — JwtAuthenticationFilter now depends on
     *  GlobalSessionRevocationService (MVP-7). The slice context needs a
     *  mock or autowiring fails. */
    @MockitoBean
    private com.example.hms.security.GlobalSessionRevocationService globalSessionRevocationService;

    /** MVP-c batch fixup — JwtAuthenticationFilter now also depends on
     *  HospitalLifecycleStatusService for the per-hospital login block.
     *  Same posture as the org-level mock above. */
    @MockitoBean
    private com.example.hms.service.HospitalLifecycleStatusService hospitalLifecycleStatusService;

    /** The JWT filter's shared lifecycle gate and the one tenant resolver it builds the context with. */
    @MockitoBean
    private com.example.hms.security.TenantLifecycleGate tenantLifecycleGate;

    @MockitoBean
    private com.example.hms.security.tenant.ActingScopeResolver actingScopeResolver;

    /** v1.0 row 7 fixup — JwtAuthenticationFilter now also depends on
     *  IdleSessionGate. Slice context needs a mock or autowiring fails. */
    @MockitoBean
    private com.example.hms.security.IdleSessionGate idleSessionGate;

    @Test
    void assignAcrossMultipleScopesReturnsBatchSummary() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();

        UserRoleAssignmentMultiRequestDTO requestDTO = UserRoleAssignmentMultiRequestDTO.builder()
            .userId(userId)
            .roleId(roleId)
            .hospitalIds(List.of(hospitalId))
            .sendNotifications(true)
            .build();

        UserRoleAssignmentBatchResponseDTO responseDTO = UserRoleAssignmentBatchResponseDTO.builder()
            .requestedAssignments(1)
            .createdAssignments(1)
            .assignments(List.of(UserRoleHospitalAssignmentResponseDTO.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .hospitalId(hospitalId)
                .roleId(roleId)
                .assignmentCode("ABC123")
                .build()))
            .failures(List.of())
            .build();

        when(assignmentService.assignRoleToMultipleScopes(any(UserRoleAssignmentMultiRequestDTO.class)))
            .thenReturn(responseDTO);

        mockMvc.perform(post("/assignments/multi-scope")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(requestDTO)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.createdAssignments").value(1))
            .andExpect(jsonPath("$.failures").isEmpty());
    }

    @Test
    void theTypedTermTravelsInTheBody_D3750() throws Exception {
        UUID hospitalId = UUID.randomUUID();
        when(assignmentService.getAllAssignments(any(), any()))
            .thenReturn(org.springframework.data.domain.Page.empty());

        mockMvc.perform(post("/assignments/term-search")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"search\":\" Awa Kabore \"}")
                .param("hospitalId", hospitalId.toString())
                .param("page", "0").param("size", "20"))
            .andExpect(status().isOk());

        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.assignment.AssignmentSearchCriteria> criteria =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.assignment.AssignmentSearchCriteria.class);
        verify(assignmentService).getAllAssignments(any(), criteria.capture());
        org.assertj.core.api.Assertions.assertThat(criteria.getValue().getSearch()).isEqualTo("Awa Kabore");
        org.assertj.core.api.Assertions.assertThat(criteria.getValue().getHospitalId()).isEqualTo(hospitalId.toString());
    }

    @Test
    void theDeliveryProblemFilterReachesTheScopedListing_R112K302() throws Exception {
        when(assignmentService.getAllAssignments(any(), any()))
            .thenReturn(org.springframework.data.domain.Page.empty());

        mockMvc.perform(get("/assignments").param("deliveryProblem", "true"))
            .andExpect(status().isOk());
        mockMvc.perform(get("/assignments").param("deliveryProblem", "false"))
            .andExpect(status().isOk());

        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.assignment.AssignmentSearchCriteria> criteria =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.assignment.AssignmentSearchCriteria.class);
        verify(assignmentService, org.mockito.Mockito.times(2)).getAllAssignments(any(), criteria.capture());
        org.assertj.core.api.Assertions.assertThat(criteria.getAllValues())
            .extracting(com.example.hms.payload.dto.assignment.AssignmentSearchCriteria::getDeliveryProblem)
            .containsExactly(Boolean.TRUE, null);
    }

    @Test
    void aMisspeltTermFieldIsRefused_D3753() throws Exception {
        mockMvc.perform(post("/assignments/term-search")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"query\":\"Awa\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.field").value("query"));

        verify(assignmentService, never()).getAllAssignments(any(), any());
    }

    @Test
    void resendNotificationReturnsTheDeliveryReport() throws Exception {
        // The endpoint used to return 204 while every delivery failure
        // vanished into a WARN log; the report is now the response body, so
        // the admin can see a dead transport at the moment of the resend.
        java.util.UUID assignmentId = java.util.UUID.randomUUID();
        org.mockito.Mockito.doAnswer(inv -> {
            com.example.hms.utility.ActivationDeliveryTracker.report(
                com.example.hms.payload.dto.NotificationDeliveryStatusDTO.builder()
                    .channel("SMS").purpose("ACTIVATION").outcome("MOCKED")
                    .target("+226*****56").build());
            return null;
        }).when(assignmentService).resendNotifications(assignmentId);

        mockMvc.perform(post("/assignments/{assignmentId}/resend-notification", assignmentId))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$[0].channel").value("SMS"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$[0].outcome").value("MOCKED"));
    }

    @Test
    void resendNotificationAtAnArchivedHospitalIsAConflict_D789() throws Exception {
        // QA D789 re-test: the same call returned 200 with EMAIL and SMS
        // activations queued. The service now refuses it; the answer is a 409
        // and no delivery report.
        UUID assignmentId = UUID.randomUUID();
        doThrow(new com.example.hms.exception.ConflictException("assignment.hospital.closed"))
            .when(assignmentService).resendNotifications(assignmentId);

        mockMvc.perform(post("/assignments/{assignmentId}/resend-notification", assignmentId))
            .andExpect(status().isConflict());
    }

    @Test
    void createAssignmentReturnsTheDeliveryReportOfItsInvitation_r117() throws Exception {
        // QA r117: the invitation goes out while the creation is answered; what became of it is in
        // the body, so the page never announces a send that did not happen.
        UUID assignmentId = UUID.randomUUID();
        com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO request =
            new com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO();
        request.setUserId(UUID.randomUUID());
        request.setRoleId(UUID.randomUUID());
        request.setHospitalId(UUID.randomUUID());
        when(assignmentService.assignRole(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            com.example.hms.utility.ActivationDeliveryTracker.report(
                com.example.hms.payload.dto.NotificationDeliveryStatusDTO.builder()
                    .channel("SMS").purpose("ACTIVATION").outcome("RECIPIENT_NOT_ALLOWED")
                    .target("+226*****02").build());
            return UserRoleHospitalAssignmentResponseDTO.builder().id(assignmentId).assignmentCode("ASG-1").build();
        });

        mockMvc.perform(post("/assignments")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.assignmentCode").value("ASG-1"))
            .andExpect(jsonPath("$.activationDelivery[0].channel").value("SMS"))
            .andExpect(jsonPath("$.activationDelivery[0].outcome").value("RECIPIENT_NOT_ALLOWED"))
            .andExpect(jsonPath("$.activationDelivery[0].target").value("+226*****02"));
        // Nothing is left on the request thread for a later request to drain.
        org.assertj.core.api.Assertions.assertThat(com.example.hms.utility.ActivationDeliveryTracker.close()).isEmpty();
    }

    @Test
    void regenerateAssignmentCodeReturnsUpdatedAssignment() throws Exception {
        UUID assignmentId = UUID.randomUUID();

        UserRoleHospitalAssignmentResponseDTO responseDTO = UserRoleHospitalAssignmentResponseDTO.builder()
            .id(assignmentId)
            .assignmentCode("NEWCODE")
            .confirmationVerified(false)
            .build();

        when(assignmentService.regenerateAssignmentCode(assignmentId, true))
            .thenReturn(responseDTO);

        mockMvc.perform(post("/assignments/{assignmentId}/regenerate-code", assignmentId)
                .param("resendNotifications", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.assignmentCode").value("NEWCODE"));
    }

    @Test
    void bulkImportAssignmentsReturnsSummary() throws Exception {
        UserRoleAssignmentBulkImportRequestDTO requestDTO = UserRoleAssignmentBulkImportRequestDTO.builder()
            .csvContent("userId,roleId\n123,456")
            .delimiter(",")
            .skipConflicts(true)
            .build();

        UserRoleAssignmentBulkImportResponseDTO responseDTO = UserRoleAssignmentBulkImportResponseDTO.builder()
            .processed(1)
            .created(1)
            .skipped(0)
            .failed(0)
            .results(List.of(UserRoleAssignmentBulkImportResultDTO.builder()
                .rowNumber(2)
                .identifier("123")
                .success(true)
                .message("created")
                .assignmentId(UUID.randomUUID())
                .assignmentCode("CODE123")
                .build()))
            .build();

        when(assignmentService.bulkImportAssignments(any(UserRoleAssignmentBulkImportRequestDTO.class)))
            .thenReturn(responseDTO);

        mockMvc.perform(post("/assignments/bulk-import")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(requestDTO)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.processed").value(1))
            .andExpect(jsonPath("$.created").value(1));
    }
}
