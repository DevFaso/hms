package com.example.hms.controller;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.exception.BusinessException;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.NurseDashboardService;
import com.example.hms.service.PatientChartUpdateService;
import com.example.hms.service.PatientService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PatientControllerTest {

    private static final String ROLE_RECEPTIONIST_CODE = "ROLE_RECEPTIONIST";

    @Mock
    private PatientService patientService;
    @Mock
    private NurseDashboardService nurseDashboardService;
    @Mock
    private PatientChartUpdateService patientChartUpdateService;
    @Mock
    private MessageSource messageSource;
    @Mock
    private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock
    private ControllerAuthUtils authUtils;

    private PatientController controller;

    @BeforeEach
    void setUp() {
        controller = new PatientController(
            patientService,
            nurseDashboardService,
            patientChartUpdateService,
            messageSource,
            assignmentRepository,
            authUtils
        );
    }

    @Test
    void listsPatientsInTheScopeAuthUtilsResolves() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();

        List<PatientResponseDTO> expected = List.of(PatientResponseDTO.builder().id(UUID.randomUUID()).build());
        when(patientService.getAllPatients(eq(hospitalId), any(Locale.class))).thenReturn(expected);

        Jwt jwt = Jwt.withTokenValue("token")
            .header("alg", "none")
            .claim("sub", userId.toString())
            .build();
        JwtAuthenticationToken auth = new JwtAuthenticationToken(jwt,
            List.of(new SimpleGrantedAuthority(ROLE_RECEPTIONIST_CODE)));

        // E9 #55: the controller no longer resolves scope itself — one resolver.
        when(authUtils.resolveHospitalScope(auth, null, true)).thenReturn(hospitalId);

        ResponseEntity<List<PatientResponseDTO>> response = controller.getAllPatients(null, null, null, null, auth);

        assertEquals(expected, response.getBody());
        verify(patientService).getAllPatients(eq(hospitalId), any(Locale.class));
    }

    /** RCPT-CLIN: the desk corrects demographics by PATCH, and cannot overwrite clinical text it cannot read. */
    @org.junit.jupiter.api.Nested
    class ClinicalTextAtTheDesk {
        private final UUID patientId = UUID.randomUUID();

        private org.springframework.security.core.Authentication signedInAs(String... roles) {
            var auth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("someone", "n/a",
                org.springframework.security.core.authority.AuthorityUtils.createAuthorityList(roles));
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
            return auth;
        }

        @org.junit.jupiter.api.AfterEach
        void signOut() {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }

        @Test
        void aReceptionistCannotPatchCareTeamNotesOrChronicConditions() {
            var auth = signedInAs(ROLE_RECEPTIONIST_CODE);
            var notes = new com.example.hms.payload.dto.PatientProfileUpdateRequestDTO();
            notes.setCareTeamNotes("");
            var conditions = new com.example.hms.payload.dto.PatientProfileUpdateRequestDTO();
            conditions.setChronicConditions(List.of());

            org.junit.jupiter.api.Assertions.assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> controller.patchPatient(patientId, notes, null, auth));
            org.junit.jupiter.api.Assertions.assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> controller.patchPatient(patientId, conditions, null, auth));
            org.mockito.Mockito.verifyNoInteractions(patientService);
        }

        @Test
        void aReceptionistStillCorrectsDemographicsAndNoLongerABloodType() {
            var auth = signedInAs(ROLE_RECEPTIONIST_CODE);
            var body = new com.example.hms.payload.dto.PatientProfileUpdateRequestDTO();
            body.setFirstName("Awa");

            controller.patchPatient(patientId, body, null, auth);

            verify(patientService).patchPatient(eq(patientId), eq(body), any(), any(Locale.class));

            // User decision 2026-11-06: the desk does not read it, so it does not write it.
            var bloodType = new com.example.hms.payload.dto.PatientProfileUpdateRequestDTO();
            bloodType.setBloodType("O+");
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.patchPatient(patientId, bloodType, null, auth))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }

        /** QA r70 D3223: the personal history is clinical text; the desk neither reads nor writes it. */
        @Test
        void aReceptionistCannotPatchTheMedicalHistory() {
            var auth = signedInAs(ROLE_RECEPTIONIST_CODE);
            var history = new com.example.hms.payload.dto.PatientProfileUpdateRequestDTO();
            history.setMedicalHistorySummary("HTA depuis 2019");

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.patchPatient(patientId, history, null, auth))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            org.mockito.Mockito.verifyNoInteractions(patientService);
        }

        @Test
        void aDoctorStillWritesThem() {
            var auth = signedInAs("ROLE_DOCTOR", ROLE_RECEPTIONIST_CODE);
            var body = new com.example.hms.payload.dto.PatientProfileUpdateRequestDTO();
            body.setCareTeamNotes("Vu en consultation");

            controller.patchPatient(patientId, body, null, auth);

            verify(patientService).patchPatient(eq(patientId), eq(body), any(), any(Locale.class));
        }
    }

    @Test
    void theTypedTermFiltersInsteadOfBeingDropped() {
        // QA D79: the admission typeahead's term used to be ignored, so the
        // first patients of the hospital were offered. QA D3750: it is in the body.
        UUID hospitalId = UUID.randomUUID();
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none")
            .claim("sub", UUID.randomUUID().toString()).build();
        JwtAuthenticationToken auth = new JwtAuthenticationToken(jwt,
            List.of(new SimpleGrantedAuthority(ROLE_RECEPTIONIST_CODE)));
        when(authUtils.resolveHospitalScope(auth, null, true)).thenReturn(hospitalId);
        List<PatientResponseDTO> expected = List.of(PatientResponseDTO.builder().id(UUID.randomUUID()).build());
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.PatientSearchCriteria> criteria =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.PatientSearchCriteria.class);
        when(patientService.searchPatients(criteria.capture(), eq(0), org.mockito.ArgumentMatchers.anyInt(),
            any(Locale.class))).thenReturn(expected);

        ResponseEntity<List<PatientResponseDTO>> response =
            controller.termSearchPatients(
                new com.example.hms.payload.dto.identifiersearch.SearchTermRequestDTO(" QAH5769 "), null, null, auth);

        assertEquals(expected, response.getBody());
        assertEquals("QAH5769", criteria.getValue().getName());
        assertEquals(hospitalId, criteria.getValue().getHospitalId());
        org.junit.jupiter.api.Assertions.assertTrue(criteria.getValue().isIncludeInactive());
        verify(patientService, never()).getAllPatients(any(), any());
    }

    @Test
    void aSearchReadThroughTheNameIndexSaysSoInItsHeader() {
        UUID hospitalId = UUID.randomUUID();
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none")
            .claim("sub", UUID.randomUUID().toString()).build();
        JwtAuthenticationToken auth = new JwtAuthenticationToken(jwt,
            List.of(new SimpleGrantedAuthority(ROLE_RECEPTIONIST_CODE)));
        when(authUtils.resolveHospitalScope(auth, null, true)).thenReturn(hospitalId);
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
            new org.springframework.web.context.request.ServletRequestAttributes(
                new org.springframework.mock.web.MockHttpServletRequest()));
        try {
            // The service records what the search says; here, that more patients matched than it read.
            when(patientService.searchPatients(any(), eq(0), org.mockito.ArgumentMatchers.anyInt(), any(Locale.class)))
                .thenAnswer(call -> {
                    com.example.hms.utility.PatientSearchNotice.record(new com.example.hms.repository.PatientSearchPage(
                        List.of(), org.springframework.data.domain.PageRequest.of(0, 20), 0, true));
                    return List.of();
                });

            ResponseEntity<List<PatientResponseDTO>> response = controller.termSearchPatients(
                new com.example.hms.payload.dto.identifiersearch.SearchTermRequestDTO("oue"), null, null, auth);

            assertEquals(List.of("WORD_START_REFINE"), response.getHeaders().get("X-Patient-Search"));
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void aSearchThatComparedTheColumnsCarriesNoSearchHeader() {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none")
            .claim("sub", UUID.randomUUID().toString()).build();
        JwtAuthenticationToken auth = new JwtAuthenticationToken(jwt,
            List.of(new SimpleGrantedAuthority(ROLE_RECEPTIONIST_CODE)));
        when(authUtils.resolveHospitalScope(auth, null, true)).thenReturn(UUID.randomUUID());
        when(patientService.searchPatients(any(), eq(0), org.mockito.ArgumentMatchers.anyInt(), any(Locale.class)))
            .thenReturn(List.of());

        ResponseEntity<List<PatientResponseDTO>> response = controller.termSearchPatients(
            new com.example.hms.payload.dto.identifiersearch.SearchTermRequestDTO("oue"), null, null, auth);

        org.junit.jupiter.api.Assertions.assertFalse(response.getHeaders().containsHeader("X-Patient-Search"));
    }

    @Test
    void propagatesTheResolverRefusal() {
        UUID userId = UUID.randomUUID();

        Jwt jwt = Jwt.withTokenValue("token")
            .header("alg", "none")
            .claim("sub", userId.toString())
            .build();
        JwtAuthenticationToken auth = new JwtAuthenticationToken(jwt,
            List.of(new SimpleGrantedAuthority(ROLE_RECEPTIONIST_CODE)));

        when(authUtils.resolveHospitalScope(auth, null, true))
            .thenThrow(new BusinessException("Receptionist must be affiliated with a hospital."));

        assertThrows(BusinessException.class, () -> controller.getAllPatients(null, null, null, null, auth));
    }

    // QA D504: an allergy list narrowed by the patient's sharing opt-out says so in a header;
    // without it the chart shows a silent, complete-looking list.
    private JwtAuthenticationToken clinician(UUID userId) {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none")
            .claim("sub", userId.toString()).build();
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_DOCTOR")));
    }

    @Test
    void allergyListNarrowedByAnOptOutCarriesTheWithheldHeader() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();
        JwtAuthenticationToken auth = clinician(userId);
        when(authUtils.resolveUserId(auth)).thenReturn(java.util.Optional.of(userId));
        when(authUtils.resolveHospitalScope(auth, null, false)).thenReturn(hospitalId);
        when(patientService.getPatientAllergies(patientId, hospitalId, userId)).thenReturn(List.of());
        when(patientService.foreignAllergiesWithheld(patientId, hospitalId, userId)).thenReturn(true);

        ResponseEntity<List<com.example.hms.payload.dto.PatientAllergyResponseDTO>> response =
            controller.getPatientAllergies(patientId, null, auth);

        assertEquals(PatientController.RECORDS_WITHHELD_OTHER_HOSPITALS,
            response.getHeaders().getFirst(PatientController.RECORDS_WITHHELD_HEADER));
    }

    @Test
    void allergyListUnderBreakGlassHasNoWithheldHeader() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();
        JwtAuthenticationToken auth = clinician(userId);
        when(authUtils.resolveUserId(auth)).thenReturn(java.util.Optional.of(userId));
        when(authUtils.resolveHospitalScope(auth, null, false)).thenReturn(hospitalId);
        when(patientService.getPatientAllergies(patientId, hospitalId, userId)).thenReturn(List.of());
        when(patientService.foreignAllergiesWithheld(patientId, hospitalId, userId)).thenReturn(false);

        ResponseEntity<List<com.example.hms.payload.dto.PatientAllergyResponseDTO>> response =
            controller.getPatientAllergies(patientId, null, auth);

        org.junit.jupiter.api.Assertions.assertNull(
            response.getHeaders().getFirst(PatientController.RECORDS_WITHHELD_HEADER));
    }

    // QA D504 (round 3): every clinical list, not just allergies, says when the opt-out narrowed it.
    @Test
    void diagnosisListNarrowedByAnOptOutCarriesTheWithheldHeader() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();
        JwtAuthenticationToken auth = clinician(userId);
        when(authUtils.resolveUserId(auth)).thenReturn(java.util.Optional.of(userId));
        when(authUtils.resolveHospitalScope(auth, null, false)).thenReturn(hospitalId);
        when(patientService.listPatientDiagnoses(patientId, hospitalId, false)).thenReturn(List.of());
        when(patientService.foreignRecordsWithheld(patientId, hospitalId, userId)).thenReturn(true);

        assertEquals(PatientController.RECORDS_WITHHELD_OTHER_HOSPITALS,
            controller.listPatientDiagnoses(patientId, null, false, auth)
                .getHeaders().getFirst(PatientController.RECORDS_WITHHELD_HEADER));

        when(patientService.foreignRecordsWithheld(patientId, hospitalId, userId)).thenReturn(false);
        org.junit.jupiter.api.Assertions.assertNull(controller.listPatientDiagnoses(patientId, null, false, auth)
            .getHeaders().getFirst(PatientController.RECORDS_WITHHELD_HEADER));
    }

    @Test
    void chartUpdateListNarrowedByAnOptOutCarriesTheWithheldHeader() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();
        JwtAuthenticationToken auth = clinician(userId);
        when(authUtils.resolveUserId(auth)).thenReturn(java.util.Optional.of(userId));
        when(authUtils.resolveHospitalScope(auth, null, false)).thenReturn(hospitalId);
        when(assignmentRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            eq(userId), eq(hospitalId), any()))
            .thenReturn(java.util.Optional.of(new com.example.hms.model.UserRoleHospitalAssignment()));
        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        when(patientChartUpdateService.listPatientChartUpdates(patientId, hospitalId, pageable))
            .thenReturn(org.springframework.data.domain.Page.empty());
        when(patientService.foreignRecordsWithheld(patientId, hospitalId, userId)).thenReturn(true);

        assertEquals(PatientController.RECORDS_WITHHELD_OTHER_HOSPITALS,
            controller.listPatientChartUpdates(patientId, null, pageable, auth)
                .getHeaders().getFirst(PatientController.RECORDS_WITHHELD_HEADER));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ROLE_LAB_TECHNICIAN", "ROLE_LAB_DIRECTOR"})
    void bloodGroupPickerIsPinnedAndOnlySendsIdentificationAndDeclaredGroup(String role) throws Exception {
        UUID hospital = UUID.randomUUID();
        var auth = new org.springframework.security.authentication.TestingAuthenticationToken("staff", null, role);
        var method = PatientController.class.getMethod("bloodGroupPicker",
            com.example.hms.payload.dto.identifiersearch.SearchTermRequestDTO.class, String.class,
            org.springframework.security.core.Authentication.class);
        org.assertj.core.api.Assertions.assertThat(method.getAnnotation(
            org.springframework.security.access.prepost.PreAuthorize.class).value()).contains("'" + role + "'");
        var term = new com.example.hms.payload.dto.identifiersearch.SearchTermRequestDTO("test");
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
            () -> controller.bloodGroupPicker(term, "fr", auth));
        when(authUtils.resolveHospitalScope(auth, null, true)).thenReturn(hospital);
        var criteria = org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.PatientSearchCriteria.class);
        when(patientService.searchPatients(criteria.capture(), eq(0), org.mockito.ArgumentMatchers.anyInt(),
            any(Locale.class))).thenReturn(List.of(PatientResponseDTO.builder().id(UUID.randomUUID()).bloodType("A+").build()));
        var rows = controller.bloodGroupPicker(term, "fr", auth).getBody();
        assertEquals(hospital, criteria.getValue().getHospitalId());
        assertEquals("A+", rows.getFirst().bloodType());
        org.assertj.core.api.Assertions.assertThat(PatientController.BloodGroupCandidate.class.getRecordComponents())
            .extracting(java.lang.reflect.RecordComponent::getName)
            .containsExactly("patientId", "firstName", "lastName", "mrn", "bloodType");
    }
}
