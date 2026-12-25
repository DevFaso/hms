package com.example.hms.controller;

import com.example.hms.enums.StaffInvitationStatus;
import com.example.hms.payload.dto.MessageResponse;
import com.example.hms.payload.dto.assignment.StaffInvitationReceivedDTO;
import com.example.hms.payload.dto.assignment.StaffInvitationRequestDTO;
import com.example.hms.service.StaffInvitationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** V755: the staff invitation endpoints, their status codes and their gates. */
@AutoConfigureMockMvc(addFilters = false)
@WebMvcTest(
    controllers = StaffInvitationController.class,
    excludeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = "com\\.example\\.hms\\.security\\..*")
)
@Import(StaffInvitationControllerTest.Config.class)
class StaffInvitationControllerTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private StaffInvitationService invitationService;

    @AfterEach
    void reset() {
        Mockito.reset(invitationService);
    }

    @Test
    @WithMockUser
    @DisplayName("POST /staff-invitations answers 202 with the service's one sentence, whatever was typed")
    void inviteAnswersTheSameStatusAndBody() throws Exception {
        when(invitationService.invite(any())).thenReturn(new MessageResponse("Si un compte correspond..."));
        String first = null;
        for (String identifier : List.of("awa.nurse", "nobody@example.org", "+22670000000")) {
            MvcResult result = mockMvc.perform(post("/staff-invitations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"identifier\":\"" + identifier + "\",\"roleId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isAccepted())
                .andReturn();
            String body = result.getResponse().getContentAsString();
            assertThat(body).doesNotContain(identifier);
            if (first == null) {
                first = body;
            }
            assertThat(body).isEqualTo(first);
        }
    }

    @Test
    @WithMockUser
    @DisplayName("an invitation without identifier or role is refused before the service is asked")
    void identifierAndRoleRequired() throws Exception {
        mockMvc.perform(post("/staff-invitations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\" \",\"roleId\":\"" + UUID.randomUUID() + "\"}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/staff-invitations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"awa\"}"))
            .andExpect(status().isBadRequest());
        verify(invitationService, Mockito.never()).invite(any());
    }

    @Test
    @WithMockUser
    @DisplayName("the invitee reads and answers their own invitations")
    void inviteeEndpoints() throws Exception {
        UUID id = UUID.randomUUID();
        StaffInvitationReceivedDTO view = new StaffInvitationReceivedDTO(id, UUID.randomUUID(), "Clinique C",
            "ROLE_DOCTOR", "ROLE_DOCTOR", null, StaffInvitationStatus.PENDING, LocalDateTime.now(),
            LocalDateTime.now().plusDays(7));
        when(invitationService.listMine()).thenReturn(List.of(view));
        when(invitationService.accept(id)).thenReturn(view);
        when(invitationService.decline(id)).thenReturn(view);
        mockMvc.perform(get("/me/staff-invitations"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].hospitalName").value("Clinique C"));
        mockMvc.perform(post("/me/staff-invitations/" + id + "/accept")).andExpect(status().isOk());
        mockMvc.perform(post("/me/staff-invitations/" + id + "/decline")).andExpect(status().isOk());
        verify(invitationService).accept(id);
        verify(invitationService).decline(id);
    }

    @Test
    @DisplayName("the admin endpoints are the acting hospital admin's own role; the invitee's, any signed-in account")
    void gates() throws Exception {
        for (String method : List.of("invite", "listSent")) {
            PreAuthorize gate = java.util.Arrays.stream(StaffInvitationController.class.getMethods())
                .filter(m -> m.getName().equals(method)).findFirst().orElseThrow().getAnnotation(PreAuthorize.class);
            assertThat(gate.value()).isEqualTo(
                "T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN')");
        }
        for (String method : List.of("listMine", "accept", "decline")) {
            PreAuthorize gate = java.util.Arrays.stream(StaffInvitationController.class.getMethods())
                .filter(m -> m.getName().equals(method)).findFirst().orElseThrow().getAnnotation(PreAuthorize.class);
            assertThat(gate.value()).isEqualTo("isAuthenticated()");
        }
        assertThat(StaffInvitationRequestDTO.class.getRecordComponents()).extracting("name")
            .containsExactly("identifier", "roleId", "departmentId");
    }

    @TestConfiguration
    static class Config {
        @Bean
        StaffInvitationService staffInvitationService() {
            return Mockito.mock(StaffInvitationService.class);
        }
    }
}
