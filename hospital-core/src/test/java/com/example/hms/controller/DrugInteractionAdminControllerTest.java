package com.example.hms.controller;

import com.example.hms.payload.dto.medication.DrugInteractionDTO;
import com.example.hms.service.DrugInteractionAdminService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The drug-interaction list is one platform-wide list: every hospital's prescribe, dispense and CDS-Hooks
 * checks read the same rows. Hospital roles read it; only the platform administrator changes it.
 *
 * <p>Real method security ({@code @EnableMethodSecurity}) on the web slice, so the {@code @PreAuthorize}
 * expressions are what is tested, not a mock of them. Every write endpoint is driven for every hospital role
 * that can reach the page.
 */
@AutoConfigureMockMvc(addFilters = false)
@WebMvcTest(
    controllers = DrugInteractionAdminController.class,
    excludeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = "com\\.example\\.hms\\.security\\..*"))
@Import(DrugInteractionAdminControllerTest.MethodSecurity.class)
class DrugInteractionAdminControllerTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class MethodSecurity { }

    private static final UUID ID = UUID.fromString("7d0f2a9e-3c41-4b8e-9a51-2f6c0e1d4b77");
    private static final String BODY = "{\"drug1Code\":\"11289\",\"drug1Name\":\"warfarin\","
        + "\"drug2Code\":\"1191\",\"drug2Name\":\"aspirin\",\"severity\":\"MAJOR\","
        + "\"recommendation\":\"Avoid unless a specific indication exists.\"}";

    /** Every hospital role the curation page is offered to, plus the read-only clinical roles. */
    private static final List<String> HOSPITAL_ROLES = List.of(
        "ROLE_PHARMACIST", "ROLE_HOSPITAL_ADMIN", "ROLE_DOCTOR", "ROLE_NURSE", "ROLE_MIDWIFE");

    @Autowired private MockMvc mockMvc;
    @MockitoBean private DrugInteractionAdminService service;

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    /** The slice runs without the filter chain, so the caller is set on the context the method gate reads. */
    private static void signInAs(String role) {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("staff", "n/a", List.of(new SimpleGrantedAuthority(role))));
    }

    private static Stream<String> writes() {
        return Stream.of("create", "update", "deactivate", "reactivate");
    }

    private static MockHttpServletRequestBuilder write(String name) {
        return switch (name) {
            case "create" -> post("/drug-interactions").contentType(MediaType.APPLICATION_JSON).content(BODY);
            case "update" -> put("/drug-interactions/" + ID).contentType(MediaType.APPLICATION_JSON).content(BODY);
            case "deactivate" -> put("/drug-interactions/" + ID + "/deactivate");
            case "reactivate" -> put("/drug-interactions/" + ID + "/reactivate");
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static Stream<Arguments> hospitalRoleWrites() {
        return HOSPITAL_ROLES.stream().flatMap(role -> writes().map(w -> Arguments.of(role, w)));
    }

    @ParameterizedTest(name = "{0} cannot {1} a shared interaction")
    @MethodSource("hospitalRoleWrites")
    void aHospitalRoleCannotChangeTheSharedList(String role, String endpoint) throws Exception {
        reset(service);
        signInAs(role);
        mockMvc.perform(write(endpoint)).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @ParameterizedTest(name = "the platform administrator can {0} a shared interaction")
    @MethodSource("writes")
    @WithMockUser(authorities = "ROLE_SUPER_ADMIN")
    void thePlatformAdministratorMaintainsTheList(String endpoint) throws Exception {
        when(service.create(any())).thenReturn(new DrugInteractionDTO());
        when(service.update(any(), any())).thenReturn(new DrugInteractionDTO());
        when(service.deactivate(any())).thenReturn(new DrugInteractionDTO());
        when(service.reactivate(any())).thenReturn(new DrugInteractionDTO());
        mockMvc.perform(write(endpoint))
            .andExpect("create".equals(endpoint) ? status().isCreated() : status().isOk());
    }

    @ParameterizedTest(name = "{0} still reads the list")
    @ValueSource(strings = {"ROLE_PHARMACIST", "ROLE_HOSPITAL_ADMIN", "ROLE_DOCTOR", "ROLE_NURSE", "ROLE_MIDWIFE",
        "ROLE_SUPER_ADMIN"})
    void hospitalRolesKeepReadAccess(String role) throws Exception {
        when(service.list(any(), anyBoolean())).thenReturn(List.of());
        when(service.findForDrug(any())).thenReturn(List.of());
        signInAs(role);
        mockMvc.perform(get("/drug-interactions").param("activeOnly", "false")).andExpect(status().isOk());
        mockMvc.perform(get("/drug-interactions/drug/11289")).andExpect(status().isOk());
    }
}
