package com.example.hms.controller;

import com.example.hms.security.tenant.ActingScopeTestSupport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.hms.enums.OrganizationRegion;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import tools.jackson.databind.ObjectMapper;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@AutoConfigureMockMvc
@Transactional
class SuperAdminOrganizationControllerIT extends com.example.hms.BaseIT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private OrganizationRepository organizationRepository;

    @Autowired
    private HospitalRepository hospitalRepository;

    private Locale originalLocale;

    @BeforeEach
    void captureLocale() {
        originalLocale = LocaleContextHolder.getLocale();
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        // @WithMockUser grants the authority only; a VERIFIED super-admin is
        // what the auth filter computes from a live SUPER_ADMIN assignment,
        // and the authorities alone no longer make one.
        ActingScopeTestSupport.globalSuperAdmin(java.util.UUID.randomUUID());
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.setLocale(originalLocale);
        ActingScopeTestSupport.clear();
    }

    @Test
    @WithMockUser(username = "superadmin", roles = {"SUPER_ADMIN"})
    void createOrganization_returns201() throws Exception {
        Map<String, Object> payload = Map.of(
            "name", "Controller IT Health",
            "code", "ctrl-it",
            "timezone", "UTC",
            "contactEmail", "controller-it@example.org"
        );

        mockMvc.perform(post("/api/super-admin/organizations")
                .with(csrf())
                .contextPath("/api")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(payload)))
            .andExpect(status().isCreated());

        long count = organizationRepository.count();
        assertThat(count).isGreaterThan(0);
    }

    @Test
    @WithMockUser(username = "superadmin", roles = {"SUPER_ADMIN"})
    void assignHospitalToOrganization_linksHospital() throws Exception {
        Organization organization = organizationRepository.save(Organization.builder()
            .name("Assign Org")
            .code("ASSIGN-ORG")
            .type(OrganizationType.PRIVATE_PRACTICE)
            .build());

        Hospital hospital = hospitalRepository.save(Hospital.builder()
            .name("Assign Hospital")
            .code("ASSIGN-HOSP")
            .active(true)
            .build());

        mockMvc.perform(post("/api/super-admin/organizations/{organizationId}/hospitals/{hospitalId}",
                organization.getId(), hospital.getId())
                .with(csrf())
                .contextPath("/api"))
            .andExpect(status().isOk());

        Hospital updated = hospitalRepository.findById(hospital.getId()).orElseThrow();
        assertThat(updated.getOrganization()).isNotNull();
        assertThat(updated.getOrganization().getId()).isEqualTo(organization.getId());
    }

    @Test
    @WithMockUser(username = "superadmin", roles = {"SUPER_ADMIN"})
    void unassignHospitalFromOrganization_clearsLink() throws Exception {
        Organization organization = organizationRepository.save(Organization.builder()
            .name("Unassign Org")
            .code("UNASSIGN-ORG")
            .type(OrganizationType.PRIVATE_PRACTICE)
            .build());

        Hospital hospital = Hospital.builder()
            .name("Unassign Hospital")
            .code("UNASSIGN-HOSP")
            .active(true)
            .organization(organization)
            .build();
        hospital = hospitalRepository.save(hospital);

        mockMvc.perform(delete("/api/super-admin/organizations/{organizationId}/hospitals/{hospitalId}",
                organization.getId(), hospital.getId())
                .with(csrf())
                .contextPath("/api"))
            .andExpect(status().isOk());

        Hospital updated = hospitalRepository.findById(hospital.getId()).orElseThrow();
        assertThat(updated.getOrganization()).isNull();
    }

    // ── MVP-9: Data residency / region tagging ─────────────────────────

    @Test
    @WithMockUser(username = "superadmin", roles = {"SUPER_ADMIN"})
    void listAvailableRegions_returnsCatalogue() throws Exception {
        mockMvc.perform(get("/api/super-admin/organizations/regions")
                .contextPath("/api"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isArray())
            .andExpect(jsonPath("$[0]").value("BF"));
    }

    @Test
    @WithMockUser(username = "superadmin", roles = {"SUPER_ADMIN"})
    void getRegion_returnsCurrent() throws Exception {
        Organization organization = organizationRepository.save(Organization.builder()
            .name("Region IT Org")
            .code("REGION-IT")
            .type(OrganizationType.PRIVATE_PRACTICE)
            .build());

        mockMvc.perform(get("/api/super-admin/organizations/{id}/region", organization.getId())
                .contextPath("/api"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.region").value("BF"))
            .andExpect(jsonPath("$.organizationCode").value("REGION-IT"));
    }

    @Test
    @WithMockUser(username = "superadmin", roles = {"SUPER_ADMIN"})
    void updateRegion_persistsAndReturnsNewRegion() throws Exception {
        Organization organization = organizationRepository.save(Organization.builder()
            .name("Region Update Org")
            .code("REGION-UPDATE")
            .type(OrganizationType.PRIVATE_PRACTICE)
            .build());

        Map<String, Object> body = Map.of(
            "region", "SN", "regionConfirmed", true,
            "reason", "Tenant relocated to Senegal jurisdiction"
        );

        mockMvc.perform(post("/api/super-admin/organizations/{id}/region", organization.getId())
                .with(csrf())
                .contextPath("/api")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.region").value("SN"));

        Organization reloaded = organizationRepository.findById(organization.getId()).orElseThrow();
        assertThat(reloaded.getRegion()).isEqualTo(OrganizationRegion.SN);
    }
}
