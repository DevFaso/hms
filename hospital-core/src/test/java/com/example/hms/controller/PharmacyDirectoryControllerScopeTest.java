package com.example.hms.controller;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.enums.PharmacyType;
import com.example.hms.exception.HospitalScopeRefusedException;
import com.example.hms.security.tenant.ActingScopeTestSupport;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.security.RoleExpansion;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.PharmacyDirectoryService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The pharmacy directory resolves its hospital through the validated request
 * context and {@link ControllerAuthUtils#resolveHospitalScope}, never from a
 * raw caller-supplied value.
 *
 * <p>{@code /pharmacies/patients/{id}} used to return the {@code hospitalId}
 * parameter, then the {@code X-Hospital-Id} header, unchecked. Driven through
 * MockMvc so the tests exercise the request as a client sends it, with the
 * {@link HospitalContextHolder} set the way the security filters leave it.
 */
class PharmacyDirectoryControllerScopeTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID HOSPITAL_A = UUID.randomUUID();
    private static final UUID HOSPITAL_B = UUID.randomUUID();
    private static final UUID PATIENT_ID = UUID.randomUUID();
    private static final String HEADER = "X-Hospital-Id";
    private static final String PATIENT_PATH = "/pharmacies/patients/{patientId}";
    private static final String COMMUNITY_PATH = "/pharmacies/community";

    private final PharmacyDirectoryService directoryService = mock(PharmacyDirectoryService.class);
    private final PharmacyRepository pharmacyRepository = mock(PharmacyRepository.class);
    private final UserRoleHospitalAssignmentRepository assignmentRepository =
        mock(UserRoleHospitalAssignmentRepository.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        PharmacyDirectoryController controller = new PharmacyDirectoryController(
            directoryService, pharmacyRepository, new ControllerAuthUtils(ActingScopeTestSupport.resolver(assignmentRepository, null)));
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        when(directoryService.listPatientPharmacies(any(), any())).thenReturn(List.of());
        when(pharmacyRepository.findByHospitalIdAndPharmacyTypeAndActiveTrue(any(), any())).thenReturn(List.of());
    }

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
    }

    // ── /pharmacies/patients/{patientId} ──────────────────────────────

    @Test
    @DisplayName("patients: a hospitalId the doctor does not hold is refused, not served")
    void patientPharmaciesRefuseAnUnheldHospitalParameter() {
        clinicianAt(HOSPITAL_A);

        // The one resolver refuses a named hospital outside the live permitted
        // set with a 403 carrying the reason; standalone MockMvc has no advice
        // to render it, so the exception itself is the answer here.
        assertThatThrownBy(() -> mockMvc.perform(get(PATIENT_PATH, PATIENT_ID)
                .param("hospitalId", HOSPITAL_B.toString())
                .principal(doctor())))
            .hasCauseInstanceOf(HospitalScopeRefusedException.class);
        verify(directoryService, never()).listPatientPharmacies(any(), any());
    }

    @Test
    @DisplayName("patients: a raw X-Hospital-Id the filter rejected is not consulted")
    void patientPharmaciesIgnoreARejectedHeader() throws Exception {
        clinicianAt(HOSPITAL_A);

        mockMvc.perform(get(PATIENT_PATH, PATIENT_ID)
                .header(HEADER, HOSPITAL_B.toString())
                .principal(doctor()))
            .andExpect(status().isOk());

        verify(directoryService).listPatientPharmacies(PATIENT_ID, HOSPITAL_A);
        verify(directoryService, never()).listPatientPharmacies(PATIENT_ID, HOSPITAL_B);
    }

    @Test
    @DisplayName("patients: with no hospital selected, a hospitalId the doctor holds is honoured")
    void patientPharmaciesHonourAHeldHospitalParameter() throws Exception {
        // Holding A and B live, neither selected (no header).
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(USER_ID)
            .permittedHospitalIds(Set.of(HOSPITAL_A, HOSPITAL_B))
            .scopeRefusal(com.example.hms.security.tenant.ActingScope.Reason.AMBIGUOUS)
            .build());

        mockMvc.perform(get(PATIENT_PATH, PATIENT_ID)
                .param("hospitalId", HOSPITAL_B.toString())
                .principal(doctor()))
            .andExpect(status().isOk());

        verify(directoryService).listPatientPharmacies(PATIENT_ID, HOSPITAL_B);
    }

    @Test
    @DisplayName("patients: acting at A, a hospitalId naming B (held as well) is refused and the directory is not read")
    void patientPharmaciesRefuseAnotherHeldHospitalWhileActingAtOne() {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(USER_ID)
            .activeHospitalId(HOSPITAL_A)
            .headerOverridden(true)
            .permittedHospitalIds(Set.of(HOSPITAL_A, HOSPITAL_B))
            .build());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> mockMvc.perform(get(PATIENT_PATH, PATIENT_ID)
                .param("hospitalId", HOSPITAL_B.toString())
                .principal(doctor())))
            .hasRootCauseInstanceOf(com.example.hms.exception.HospitalScopeRefusedException.class);

        org.mockito.Mockito.verifyNoInteractions(directoryService);
    }

    @Test
    @DisplayName("patients: a super-admin's scope chip (a validated header) still scopes the call")
    void patientPharmaciesFollowASuperAdminChip() throws Exception {
        // Standalone MockMvc skips @PreAuthorize, so first show a real
        // super-admin passes it: the JWT path expands ROLE_SUPER_ADMIN
        // through RoleExpansion, which grants ROLE_DOCTOR and ROLE_NURSE.
        Set<String> superAdminAuthorities = RoleExpansion.expand(List.of("ROLE_SUPER_ADMIN"));
        assertThat(superAdminAuthorities)
            .as("the handlers admit DOCTOR/NURSE/MIDWIFE/PHARMACIST; a super-admin holds some of them")
            .containsAnyOf("ROLE_DOCTOR", "ROLE_NURSE", "ROLE_MIDWIFE", "ROLE_PHARMACIST");
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(USER_ID)
            .activeHospitalId(HOSPITAL_B)
            .superAdmin(true)
            .headerOverridden(true)
            .build());

        mockMvc.perform(get(PATIENT_PATH, PATIENT_ID)
                .header(HEADER, HOSPITAL_B.toString())
                .principal(auth(superAdminAuthorities)))
            .andExpect(status().isOk());

        verify(directoryService).listPatientPharmacies(PATIENT_ID, HOSPITAL_B);
    }

    // ── /pharmacies/community ──────────────────────────────────────────

    @Test
    @DisplayName("community: a hospitalId the doctor does not hold is refused, not served")
    void communityPharmaciesRefuseAnUnheldHospitalParameter() {
        clinicianAt(HOSPITAL_A);

        assertThatThrownBy(() -> mockMvc.perform(get(COMMUNITY_PATH)
                .param("hospitalId", HOSPITAL_B.toString())
                .principal(doctor())))
            .hasCauseInstanceOf(HospitalScopeRefusedException.class);
        verify(pharmacyRepository, never()).findByHospitalIdAndPharmacyTypeAndActiveTrue(any(), any());
    }

    @Test
    @DisplayName("community: a raw X-Hospital-Id the filter rejected is not consulted")
    void communityPharmaciesIgnoreARejectedHeader() throws Exception {
        clinicianAt(HOSPITAL_A);

        mockMvc.perform(get(COMMUNITY_PATH)
                .header(HEADER, HOSPITAL_B.toString())
                .principal(doctor()))
            .andExpect(status().isOk());

        verify(pharmacyRepository).findByHospitalIdAndPharmacyTypeAndActiveTrue(HOSPITAL_A, PharmacyType.COMMUNITY_PHARMACY);
        verify(pharmacyRepository, never()).findByHospitalIdAndPharmacyTypeAndActiveTrue(HOSPITAL_B, PharmacyType.COMMUNITY_PHARMACY);
    }

    // ── helpers ────────────────────────────────────────────────────────

    /** The context the filters leave for a clinician assigned at one hospital. */
    private static void clinicianAt(UUID hospital) {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(USER_ID)
            .activeHospitalId(hospital)
            .permittedHospitalIds(Set.of(hospital))
            .build());
    }

    private static Authentication doctor() {
        return auth("ROLE_DOCTOR");
    }

    private static Authentication auth(String role) {
        return auth(List.of(role));
    }

    private static Authentication auth(java.util.Collection<String> roles) {
        Jwt jwt = Jwt.withTokenValue("token")
            .header("alg", "none")
            .claim("uid", USER_ID.toString())
            .build();
        return new JwtAuthenticationToken(jwt, roles.stream().map(SimpleGrantedAuthority::new).toList());
    }
}
