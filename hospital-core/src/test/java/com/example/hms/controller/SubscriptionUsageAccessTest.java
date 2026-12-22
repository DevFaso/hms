package com.example.hms.controller;

import com.example.hms.service.subscription.HospitalPlanAccess;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * R115-P4b-M1: the platform reads every subscription's seats and out-of-plan modules without
 * picking a hospital, and nobody else reads another organisation's, through real method security.
 */
@AutoConfigureMockMvc(addFilters = false)
@WebMvcTest(
    controllers = HospitalPlanController.class,
    excludeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = "com\\.example\\.hms\\.security\\..*"))
@Import(SubscriptionUsageAccessTest.MethodSecurity.class)
@DisplayName("R115-P4b-M1: subscription usage is the platform super-admin's read")
class SubscriptionUsageAccessTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class MethodSecurity {
    }

    private static final String URL = "/super-admin/subscriptions/usage";

    @Autowired private MockMvc mockMvc;
    @MockitoBean private HospitalPlanAccess plans;

    @Test
    @WithMockUser(authorities = "ROLE_SUPER_ADMIN")
    void theSuperAdminReadsSeatsAndOutOfPlanModulesOfEveryOrganisation() throws Exception {
        UUID organization = UUID.randomUUID();
        UUID hospital = UUID.randomUUID();
        when(plans.organizations()).thenReturn(List.of(new HospitalPlanAccess.OrganizationUse(
            organization, "Fixture", "FIX", "Essential", 5, 3, null,
            List.of(new HospitalPlanAccess.HospitalUse(hospital, "Fixture hospital",
                List.of(new HospitalPlanAccess.ModuleUse("pharmacy", 4, Instant.parse("2026-12-20T10:00:00Z"))))))));

        mockMvc.perform(get(URL))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].organizationId").value(organization.toString()))
            .andExpect(jsonPath("$[0].planName").value("Essential"))
            .andExpect(jsonPath("$[0].used").value(5))
            .andExpect(jsonPath("$[0].allowed").value(3))
            .andExpect(jsonPath("$[0].hospitals[0].hospitalId").value(hospital.toString()))
            .andExpect(jsonPath("$[0].hospitals[0].outOfPlan[0].module").value("pharmacy"))
            .andExpect(jsonPath("$[0].hospitals[0].outOfPlan[0].uses").value(4));
        verify(plans, never()).hospital();
    }

    @Test
    @WithMockUser(authorities = "ROLE_HOSPITAL_ADMIN")
    void aHospitalAdministratorIsRefused() throws Exception {
        mockMvc.perform(get(URL)).andExpect(status().isForbidden());
        verify(plans, never()).organizations();
    }

    @Test
    @WithMockUser(authorities = {"ROLE_DOCTOR", "ROLE_BILLING_SPECIALIST", "ROLE_ACCOUNTANT", "ROLE_PATIENT"})
    void everyOtherRoleIsRefused() throws Exception {
        String body = mockMvc.perform(get(URL)).andExpect(status().isForbidden())
            .andReturn().getResponse().getContentAsString();

        // Refused before anything is read, and the refusal carries nothing of a subscription.
        assertThat(body).doesNotContain("planName", "organizationId");
        verifyNoInteractions(plans);
    }

    @Test
    @WithMockUser(authorities = "ROLE_HOSPITAL_ADMIN")
    void aHospitalAdministratorStillReadsTheirOwnPlan() throws Exception {
        when(plans.summary(any()))
            .thenReturn(new HospitalPlanAccess.Summary("Essential", java.util.Set.of("lab"), List.of(), 1, 3, null));

        mockMvc.perform(get("/me/hospital-plan")).andExpect(status().isOk());
        verify(plans, never()).organizations();
    }
}
