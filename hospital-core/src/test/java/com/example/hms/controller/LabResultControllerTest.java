package com.example.hms.controller;

import com.example.hms.payload.dto.LabResultRequestDTO;
import com.example.hms.payload.dto.LabResultResponseDTO;
import com.example.hms.service.LabResultService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link LabResultController}.
 * Tests controller-layer logic and verifies @PreAuthorize role assignments
 * as regression guards for Gap 7 and Gap 10 fixes.
 */
@ExtendWith(MockitoExtension.class)
class LabResultControllerTest {

    @Mock
    private LabResultService labResultService;

    @Mock
    private com.example.hms.service.CriticalValueNotificationService criticalValueNotificationService;

    @Mock
    private MessageSource messageSource;

    @InjectMocks
    private LabResultController controller;

    // ── helpers ──────────────────────────────────────────────────────────────

    private static List<String> extractRolesFromMethod(String methodName, Class<?>... paramTypes) throws Exception {
        Method method = LabResultController.class.getDeclaredMethod(methodName, paramTypes);
        PreAuthorize annotation = method.getAnnotation(PreAuthorize.class);
        assertThat(annotation).as("@PreAuthorize on %s", methodName).isNotNull();

        Pattern p = Pattern.compile("'(\\w+)'");
        Matcher m = p.matcher(annotation.value());
        List<String> roles = new ArrayList<>();
        while (m.find()) {
            roles.add(m.group(1));
        }
        return roles;
    }

    // ── pending-release worklist ─────────────────────────────────────────────

    @Test
    void getPendingRelease_returnsTheServicePage() {
        LabResultResponseDTO dto = LabResultResponseDTO.builder().id(UUID.randomUUID().toString()).released(false).build();
        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        when(labResultService.getPendingRelease(pageable, Locale.ENGLISH))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(dto)));

        var result = controller.getPendingRelease(pageable, Locale.ENGLISH);

        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(result.getBody()).isNotNull();
        assertThat(result.getBody().getData().getContent()).containsExactly(dto);
    }

    @Test
    void getPendingRelease_preAuthorize_isLabRolesOnly() throws Exception {
        List<String> roles = extractRolesFromMethod("getPendingRelease",
                org.springframework.data.domain.Pageable.class, Locale.class);
        assertThat(roles).containsExactlyInAnyOrder(
                "LAB_TECHNICIAN", "LAB_SCIENTIST", "LAB_MANAGER", "LAB_DIRECTOR", "QUALITY_MANAGER");
    }

    // ── createLabResult endpoint ─────────────────────────────────────────────

    @Test
    void createLabResult_returns201() {
        LabResultResponseDTO dto = LabResultResponseDTO.builder().id(UUID.randomUUID().toString()).build();
        when(labResultService.createLabResult(any(), any())).thenReturn(dto);

        ResponseEntity<LabResultResponseDTO> result = controller.createLabResult(
                new LabResultRequestDTO(), Locale.ENGLISH);

        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(result.getBody()).isNotNull();
    }

    @Test
    void createLabResult_preAuthorize_includesLabDirector() throws Exception {
        List<String> roles = extractRolesFromMethod("createLabResult",
                LabResultRequestDTO.class, Locale.class);
        assertThat(roles).contains("LAB_DIRECTOR");
    }

    @Test
    void createLabResult_preAuthorize_includesQualityManager() throws Exception {
        List<String> roles = extractRolesFromMethod("createLabResult",
                LabResultRequestDTO.class, Locale.class);
        assertThat(roles).contains("QUALITY_MANAGER");
    }

    @Test
    void createLabResult_preAuthorize_includesOriginalRoles() throws Exception {
        List<String> roles = extractRolesFromMethod("createLabResult",
                LabResultRequestDTO.class, Locale.class);
        assertThat(roles).contains("DOCTOR", "LAB_SCIENTIST", "LAB_TECHNICIAN", "LAB_MANAGER", "NURSE", "MIDWIFE");
    }

    // ── updateLabResult endpoint ─────────────────────────────────────────────

    @Test
    void updateLabResult_preAuthorize_includesLabDirector() throws Exception {
        List<String> roles = extractRolesFromMethod("updateLabResult",
                UUID.class, LabResultRequestDTO.class, Locale.class);
        assertThat(roles).contains("LAB_DIRECTOR");
    }

    @Test
    void updateLabResult_preAuthorize_includesQualityManager() throws Exception {
        List<String> roles = extractRolesFromMethod("updateLabResult",
                UUID.class, LabResultRequestDTO.class, Locale.class);
        assertThat(roles).contains("QUALITY_MANAGER");
    }

    // ── critical-escalation manual trigger (P0 #5) ───────────────────────────

    @Test
    void runCriticalEscalationSweep_returnsCount() {
        when(criticalValueNotificationService.escalateOverdue()).thenReturn(3);

        var response = controller.runCriticalEscalationSweep();

        assertThat(response.getBody()).containsEntry("escalated", 3);
    }

    @Test
    void runCriticalEscalationSweep_lockHeldElsewhereIsA409NotAFakeZero() {
        // ShedLock answers null when the scheduled sweep holds the lock: this
        // call did not run, and the operator must be able to tell.
        when(criticalValueNotificationService.escalateOverdue()).thenReturn(null);

        var response = controller.runCriticalEscalationSweep();

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getBody()).containsEntry("skipped", true).containsEntry("escalated", 0);
    }

    @Test
    void runCriticalEscalationSweep_preAuthorize_isAdminOnly() throws Exception {
        List<String> roles = extractRolesFromMethod("runCriticalEscalationSweep");
        assertThat(roles).containsExactlyInAnyOrder("HOSPITAL_ADMIN", "SUPER_ADMIN");
    }

    /**
     * r65 D2183, r70 C5: whoever the escalation tells (the doctors, the nurse in charge, the biologist, and
     * the hospital administrator who gets the incident flag) can open the critical lists it is told about;
     * acknowledging and reading back stay with the clinical roles, never the administrator nor the laboratory.
     */
    @Test
    void criticalLists_admitTheRoleTheEscalationPages_acknowledgeStaysClinical() throws Exception {
        java.util.List<String> told = java.util.List.of(
            com.example.hms.service.lab.CriticalResultRecipients.DOCTOR_ROLES.get(0),
            com.example.hms.service.lab.CriticalResultRecipients.NURSE_ROLE,
            com.example.hms.service.lab.CriticalResultRecipients.BIOLOGIST_ROLE,
            com.example.hms.service.lab.CriticalResultRecipients.ADMINISTRATOR_ROLE);
        String administrator =
            com.example.hms.service.lab.CriticalResultRecipients.ADMINISTRATOR_ROLE.replace("ROLE_", "");
        assertThat(administrator).isEqualTo("HOSPITAL_ADMIN");
        for (String role : told) {
            String paged = role.replace("ROLE_", "");
            assertThat(extractRolesFromMethod("getUnacknowledgedCriticalResults", java.util.UUID.class, Locale.class))
                .contains(paged);
            assertThat(extractRolesFromMethod("getCriticalResults", java.util.UUID.class,
                java.time.LocalDateTime.class, Locale.class)).contains(paged);
        }
        String readBack = LabResultController.class.getMethod("readBackCriticalValue",
                java.util.UUID.class, com.example.hms.payload.dto.CriticalValueReadBackRequestDTO.class, Locale.class)
            .getAnnotation(org.springframework.security.access.prepost.PreAuthorize.class).value();
        assertThat(readBack).doesNotContain(administrator).doesNotContain("LAB_DIRECTOR");
    }

    // ── QA D4152 (coordinator's decision): an administrator reads the critical lists without the value ──

    private static LabResultResponseDTO criticalWithValue() {
        return LabResultResponseDTO.builder()
            .id("r-1").labTestName("Kaliémie").patientFullName("Boukary Test").patientMrn("TWP9496")
            .resultValue("6.9").resultUnit("mmol/L").severityFlag("CRITICAL").notes("hémolysé ?")
            .criticalReadBackValue("6.9").criticalReadBackBy("Dr Test")
            .build();
    }

    private static void signedInAs(String... roles) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("u", "n/a",
                java.util.Arrays.stream(roles)
                    .map(org.springframework.security.core.authority.SimpleGrantedAuthority::new).toList()));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ROLE_HOSPITAL_ADMIN", "ROLE_SUPER_ADMIN"})
    void d4152_anAdministratorReadsBothCriticalListsWithoutTheValue(String role) {
        UUID hospitalId = UUID.randomUUID();
        when(labResultService.getCriticalResultsRequiringAcknowledgment(any(), any()))
            .thenReturn(List.of(criticalWithValue()));
        when(labResultService.getCriticalResults(any(), any(), any())).thenReturn(List.of(criticalWithValue()));
        signedInAs(role);
        try {
            List<LabResultResponseDTO> pending =
                controller.getUnacknowledgedCriticalResults(hospitalId, Locale.FRENCH).getBody();
            List<LabResultResponseDTO> recent = controller.getCriticalResults(hospitalId, null, Locale.FRENCH).getBody();
            for (List<LabResultResponseDTO> list : List.of(pending, recent)) {
                assertThat(list).singleElement().satisfies(r -> {
                    assertThat(r.getResultValue()).isNull();
                    assertThat(r.getResultUnit()).isNull();
                    assertThat(r.getSeverityFlag()).isNull();
                    assertThat(r.getNotes()).isNull();
                    assertThat(r.getCriticalReadBackValue()).isNull();
                    assertThat(r.getLabTestName()).isEqualTo("Kaliémie");
                    assertThat(r.getPatientFullName()).isEqualTo("Boukary Test");
                    assertThat(r.getCriticalReadBackBy()).isEqualTo("Dr Test");
                });
            }
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void d4152_aClinicianStillReadsTheValueOnTheCriticalList() {
        when(labResultService.getCriticalResultsRequiringAcknowledgment(any(), any()))
            .thenReturn(List.of(criticalWithValue()));
        signedInAs("ROLE_DOCTOR", "ROLE_HOSPITAL_ADMIN");
        try {
            assertThat(controller.getUnacknowledgedCriticalResults(UUID.randomUUID(), Locale.FRENCH).getBody())
                .singleElement().extracting(LabResultResponseDTO::getResultValue).isEqualTo("6.9");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    /**
     * QA D5020, review of #1481 (F1): a super-admin's token carries the roles it inherits (doctor, nurse, lab
     * scientist, …), which pass this route's gate; with no clinical assignment of their own they read no value.
     */
    @Test
    void d5020_aSuperAdminWithNoClinicalAssignmentReadsNoValueById() {
        UUID id = UUID.randomUUID();
        when(labResultService.getLabResultById(any(), any(), anyBoolean()))
            .thenReturn(criticalWithValue());
        signedInAs(com.example.hms.security.RoleExpansion.expand(List.of("ROLE_SUPER_ADMIN")).toArray(String[]::new));
        try {
            LabResultResponseDTO read = controller.getLabResultById(id, Locale.FRENCH,
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication())
                .getBody();
            assertThat(read).isNotNull();
            assertThat(read.getResultValue()).isNull();
            assertThat(read.getResultUnit()).isNull();
            assertThat(read.getSeverityFlag()).isNull();
            assertThat(read.getNotes()).isNull();
            assertThat(read.isValueWithheld()).isTrue();
            assertThat(read.getLabTestName()).isEqualTo("Kaliémie");
            // Nor is the inherited lab-scientist role taken as laboratory staff (unreleased rows stay hidden).
            verify(labResultService).getLabResultById(id, Locale.FRENCH, false);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void d5020_aDoctorStillReadsTheValueById() {
        when(labResultService.getLabResultById(any(), any(), anyBoolean()))
            .thenReturn(criticalWithValue());
        signedInAs("ROLE_DOCTOR");
        try {
            assertThat(controller.getLabResultById(UUID.randomUUID(), Locale.FRENCH,
                    org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication())
                .getBody()).extracting(LabResultResponseDTO::getResultValue).isEqualTo("6.9");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    // ── getAllLabResults must include SUPER_ADMIN for cross-tenant browsing ──

    @Test
    void getAllLabResults_preAuthorize_includesSuperAdmin() throws Exception {
        List<String> roles = extractRolesFromMethod("getAllLabResults",
                Pageable.class, java.util.UUID.class, java.util.UUID.class, Locale.class,
                org.springframework.security.core.Authentication.class);
        assertThat(roles).contains("SUPER_ADMIN");
    }

    // ── releaseLabResult should NOT include LAB_TECHNICIAN (Gap 11 — intentional) ──

    @Test
    void releaseLabResult_preAuthorize_excludesLabTechnician() throws Exception {
        // QA D1092: the endpoint also takes ungradedConfirmed.
        List<String> roles = extractRolesFromMethod("releaseLabResult",
                UUID.class, boolean.class, boolean.class,
                com.example.hms.payload.dto.LabResultReleaseRequestDTO.class, Locale.class);
        assertThat(roles).isNotEmpty()
                .doesNotContain("LAB_TECHNICIAN");
    }
}
