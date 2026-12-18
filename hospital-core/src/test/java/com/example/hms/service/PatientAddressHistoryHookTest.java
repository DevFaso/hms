package com.example.hms.service;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientAddressHistory;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.User;
import com.example.hms.payload.dto.PatientProfileUpdateRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.repository.PatientAddressHistoryRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.mapper.PatientMapper;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tier 2 item 38 — the address-history hooks and the PHI read path. The
 * contract worth pinning: a real move records the OLD address; a first
 * fill-in of a blank address and a re-statement of the same address record
 * NOTHING; a legacy address-only patient (no component fields) still
 * records when the composed line changes; and the read collapses foreign
 * and nonexistent patients into the IDENTICAL not-found (no existence
 * oracle).
 *
 * <p>LENIENT strictness: PatientServiceImpl has ~20 collaborators and these
 * tests exercise one seam through two long methods — pinning every
 * incidental stub would drown the contract being tested. The recorder is
 * REAL (wrapping the mocked repository), because the recorder's comparison
 * rules are exactly what these tests exist to pin.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PatientAddressHistoryHookTest {

    @Mock private PatientRepository patientRepository;
    @Mock private PatientAddressHistoryRepository addressHistoryRepository;
    @Mock private UserRepository userRepository;
    @Mock private PatientMapper patientMapper;

    @InjectMocks
    private PatientServiceImpl patientService;

    private UUID patientId;
    private UUID hospitalId;
    private Patient patient;

    @BeforeEach
    void setUp() {
        // Real recorder over the mocked repo — @InjectMocks would hand the
        // service a mock recorder and these tests would pin nothing.
        PatientAddressHistoryRecorder recorder = new PatientAddressHistoryRecorder(
            addressHistoryRepository, mock(RoleValidator.class), mock(AuditEventLogService.class));
        ReflectionTestUtils.setField(patientService, "addressHistoryRecorder", recorder);
        // D-SMS-1: the full replace writes the primary phone through its one writer.
        ReflectionTestUtils.setField(patientService, "primaryPhone", new PatientPrimaryPhoneService(
            userRepository, patientRepository, mock(PatientAccountLinkGuard.class),
            mock(PhoneVerificationService.class), mock(AuditEventLogService.class), mock(RoleValidator.class)));

        patientId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        patient = new Patient();
        patient.setId(patientId);
        patient.setFirstName("Awa");
        patient.setLastName("Traore");
        patient.setAddressLine1("Secteur 4, Rue 12");
        patient.setCity("Bobo-Dioulasso");
        patient.setCountry("Burkina Faso");
        patient.setAddress("Secteur 4, Rue 12, Bobo-Dioulasso, Burkina Faso");
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        PatientHospitalRegistration reg = new PatientHospitalRegistration();
        reg.setHospital(hospital);
        reg.setActive(true);
        Set<PatientHospitalRegistration> regs = new HashSet<>();
        regs.add(reg);
        patient.setHospitalRegistrations(regs);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(patientRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        // A writer of the record's own organisation, acting at its hospital.
        var ownOrganisation = mock(com.example.hms.service.support.PatientOrganisationBoundary.class);
        org.mockito.Mockito.lenient().when(ownOrganisation.foreignAmong(any(), any())).thenReturn(Set.of());
        patientService.setOrganisationBoundary(ownOrganisation);
        com.example.hms.security.tenant.ActingScopeTestSupport.actingAt(UUID.randomUUID(), hospitalId);
    }

    @org.junit.jupiter.api.AfterEach
    void clearActingScope() {
        com.example.hms.security.context.HospitalContextHolder.clear();
    }

    @Test
    @DisplayName("QA r70 D3223: a nurse records the personal medical history; a hospital admin's value is ignored")
    void theMedicalHistoryIsWrittenByAClinicianOnly() {
        try {
            signInAs("ROLE_NURSE");
            PatientProfileUpdateRequestDTO request = new PatientProfileUpdateRequestDTO();
            request.setMedicalHistorySummary("  HTA depuis 2019, drépanocytose AS  ");
            patientService.patchPatient(patientId, request, null, Locale.FRENCH);
            assertThat(patient.getMedicalHistorySummary()).isEqualTo("HTA depuis 2019, drépanocytose AS");

            signInAs("ROLE_HOSPITAL_ADMIN");
            PatientProfileUpdateRequestDTO byAdmin = new PatientProfileUpdateRequestDTO();
            byAdmin.setMedicalHistorySummary("écrasé");
            patientService.patchPatient(patientId, byAdmin, null, Locale.FRENCH);
            assertThat(patient.getMedicalHistorySummary()).isEqualTo("HTA depuis 2019, drépanocytose AS");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    @DisplayName("QA r70 review: a clinician's change to the history or the blood group is audited by field name, never by value")
    void clinicalFieldChangesAreAuditedByNameOnly() {
        AuditEventLogService audit = mock(AuditEventLogService.class);
        ReflectionTestUtils.setField(patientService, "auditEventLogService", audit);
        ReflectionTestUtils.setField(patientService, "roleValidator", mock(RoleValidator.class));
        try {
            signInAs("ROLE_DOCTOR");
            PatientProfileUpdateRequestDTO request = new PatientProfileUpdateRequestDTO();
            request.setMedicalHistorySummary("HTA depuis 2019");
            request.setBloodType("B-");
            // No transaction here: the after-commit audit runs at once.
            patientService.patchPatient(patientId, request, null, Locale.FRENCH);

            ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> row =
                ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(audit).logEvent(row.capture());
            assertThat(row.getValue().getEventDescription())
                .contains("bloodType").contains("medicalHistorySummary")
                .doesNotContain("HTA").doesNotContain("B-");
            assertThat(String.valueOf(row.getValue().getDetails())).doesNotContain("HTA");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    private static void signInAs(String role) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("u", "p",
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(role))));
    }

    @Test
    @DisplayName("patchPatient with a NEW address records the OLD one as history")
    void patchRecordsTheSupersededAddress() {
        PatientProfileUpdateRequestDTO request = new PatientProfileUpdateRequestDTO();
        request.setAddressLine1("Secteur 22, Avenue de la Nation");
        request.setCity("Ouagadougou");

        patientService.patchPatient(patientId, request, null, Locale.FRENCH);

        ArgumentCaptor<PatientAddressHistory> captor =
            ArgumentCaptor.forClass(PatientAddressHistory.class);
        verify(addressHistoryRepository).save(captor.capture());
        PatientAddressHistory history = captor.getValue();
        assertThat(history.getAddress()).contains("Secteur 4, Rue 12");
        assertThat(history.getCity()).isEqualTo("Bobo-Dioulasso");
        assertThat(history.getPatient()).isSameAs(patient);
        // The CURRENT address on the patient is the new one.
        assertThat(patient.getCity()).isEqualTo("Ouagadougou");
    }

    @Test
    @DisplayName("QA D1414: a record stored before the rules stays editable on its other fields, also when the client resends them")
    void aStoredImpossibleIdentityStaysEditable() {
        patient.setDateOfBirth(java.time.LocalDate.of(1800, 1, 1));
        patient.setLastName("12345");
        PatientProfileUpdateRequestDTO request = new PatientProfileUpdateRequestDTO();
        request.setCity("Ouagadougou");
        patientService.patchPatient(patientId, request, null, Locale.FRENCH);
        assertThat(patient.getCity()).isEqualTo("Ouagadougou");

        PatientProfileUpdateRequestDTO resent = new PatientProfileUpdateRequestDTO();
        resent.setDateOfBirth(java.time.LocalDate.of(1800, 1, 1));
        resent.setLastName("12345");
        resent.setCity("Bobo-Dioulasso");
        patientService.patchPatient(patientId, resent, null, Locale.FRENCH);
        assertThat(patient.getCity()).isEqualTo("Bobo-Dioulasso");
    }

    @Test
    @DisplayName("QA D1414: the full replace judges a change and lets a stored value through")
    void theFullReplaceJudgesOnlyAChange() {
        patient.setDateOfBirth(java.time.LocalDate.of(1800, 1, 1));
        patient.setLastName("12345");
        UUID userId = UUID.randomUUID();
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setId(userId);
        patient.setUser(user);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        com.example.hms.payload.dto.PatientRequestDTO same = com.example.hms.payload.dto.PatientRequestDTO.builder()
            .userId(userId).firstName("Awa").lastName("12345").dateOfBirth(java.time.LocalDate.of(1800, 1, 1)).build();
        org.assertj.core.api.Assertions.assertThatCode(() -> patientService.updatePatient(patientId, same, Locale.FRENCH))
            .doesNotThrowAnyException();

        same.setDateOfBirth(java.time.LocalDate.of(1801, 1, 1));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> patientService.updatePatient(patientId, same, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getFieldErrors()).containsKey("dateOfBirth"));
    }

    @Test
    @DisplayName("QA D1403 + D1414: a future date, an impossible date and a digit name are refused on their field at the edit and at the registration")
    void theImpossibleIsRefusedOnItsField() {
        patient.setDateOfBirth(java.time.LocalDate.of(1990, 1, 1));
        for (java.time.LocalDate bad : List.of(java.time.LocalDate.of(2999, 1, 1), java.time.LocalDate.of(1800, 1, 1))) {
            PatientProfileUpdateRequestDTO edit = new PatientProfileUpdateRequestDTO();
            edit.setDateOfBirth(bad);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> patientService.patchPatient(patientId, edit, null, Locale.FRENCH))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getFieldErrors()).containsKey("dateOfBirth"));
            com.example.hms.payload.dto.PatientRequestDTO create = com.example.hms.payload.dto.PatientRequestDTO.builder()
                .firstName("Awa").lastName("Sana").dateOfBirth(bad).build();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> patientService.createPatientByStaff(create, Locale.FRENCH))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getFieldErrors()).containsKey("dateOfBirth"));
        }
        PatientProfileUpdateRequestDTO digits = new PatientProfileUpdateRequestDTO();
        digits.setLastName("12345");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> patientService.patchPatient(patientId, digits, null, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getFieldErrors()).containsKey("lastName"));
    }

    @Test
    @DisplayName("re-stating the same address records nothing")
    void restatingTheSameAddressRecordsNothing() {
        PatientProfileUpdateRequestDTO request = new PatientProfileUpdateRequestDTO();
        request.setAddressLine1("Secteur 4, Rue 12");
        request.setCity("Bobo-Dioulasso");

        patientService.patchPatient(patientId, request, null, Locale.FRENCH);

        // buildMailingAddress recomposes, but the snapshot comparison sees
        // the same components — pressing save is not a move.
        verify(addressHistoryRepository, never()).save(any());
    }

    @Test
    @DisplayName("the FIRST fill-in of a blank address is not a move — nothing recorded")
    void firstFillInRecordsNothing() {
        patient.setAddress(null);
        patient.setAddressLine1(null);
        patient.setCity(null);
        patient.setCountry(null);
        PatientProfileUpdateRequestDTO request = new PatientProfileUpdateRequestDTO();
        request.setAddressLine1("Secteur 9");
        request.setCity("Koudougou");

        patientService.patchPatient(patientId, request, null, Locale.FRENCH);

        verify(addressHistoryRepository, never()).save(any());
    }

    @Test
    @DisplayName("a LEGACY address-only patient (no component fields) still records a move")
    void legacyAddressOnlyChangeRecords() {
        // Old rows carry only the composed line; ignoring it entirely would
        // let these patients move forever without a single history row
        // (PR #550 review High).
        patient.setAddressLine1(null);
        patient.setCity(null);
        patient.setCountry(null);
        patient.setAddress("Ancien quartier, Ouahigouya");
        UUID userId = UUID.randomUUID();
        when(userRepository.findById(userId)).thenReturn(Optional.of(new User()));
        doAnswer(inv -> {
            Patient target = inv.getArgument(1);
            target.setAddress("Nouveau quartier, Ouahigouya");
            return null;
        }).when(patientMapper).updatePatientFromDto(any(), any(), any());
        PatientRequestDTO dto = new PatientRequestDTO();
        dto.setUserId(userId);

        patientService.updatePatient(patientId, dto, Locale.FRENCH);

        ArgumentCaptor<PatientAddressHistory> captor =
            ArgumentCaptor.forClass(PatientAddressHistory.class);
        verify(addressHistoryRepository).save(captor.capture());
        assertThat(captor.getValue().getAddress()).isEqualTo("Ancien quartier, Ouahigouya");
    }

    @Test
    @DisplayName("patchPatient accepts self-reported ethnicity")
    void patchAcceptsEthnicity() {
        PatientProfileUpdateRequestDTO request = new PatientProfileUpdateRequestDTO();
        request.setEthnicity("Mossi");

        patientService.patchPatient(patientId, request, null, Locale.FRENCH);

        assertThat(patient.getEthnicity()).isEqualTo("Mossi");
        verify(patientRepository).save(patient);
    }

    @Test
    @DisplayName("the full-form update path records a move through the mapper too")
    void updatePatientRecordsMoveThroughTheMapperPath() {
        UUID userId = UUID.randomUUID();
        when(userRepository.findById(userId)).thenReturn(Optional.of(new User()));
        // The mocked mapper mutates the entity the way the real one would.
        doAnswer(inv -> {
            Patient target = inv.getArgument(1);
            target.setAddressLine1("Secteur 30");
            target.setCity("Ouagadougou");
            return null;
        }).when(patientMapper).updatePatientFromDto(any(), any(), any());

        PatientRequestDTO dto = new PatientRequestDTO();
        dto.setUserId(userId);

        patientService.updatePatient(patientId, dto, Locale.FRENCH);

        ArgumentCaptor<PatientAddressHistory> captor =
            ArgumentCaptor.forClass(PatientAddressHistory.class);
        verify(addressHistoryRepository).save(captor.capture());
        assertThat(captor.getValue().getCity()).isEqualTo("Bobo-Dioulasso");
    }

    // ── the PHI read path ───────────────────────────────────────────────

    @Test
    @DisplayName("getAddressHistory maps rows newest-first with replacedAt = createdAt")
    void addressHistoryReadMapsRows() {
        PatientAddressHistory row = PatientAddressHistory.builder()
            .patient(patient)
            .address("Ancien quartier")
            .city("Bobo-Dioulasso")
            .country("Burkina Faso")
            .build();
        row.setId(UUID.randomUUID());
        row.setCreatedAt(LocalDateTime.of(2026, 8, 1, 10, 0));
        when(addressHistoryRepository.findByPatient_IdOrderByCreatedAtDesc(patientId))
            .thenReturn(List.of(row));

        var rows = patientService.getAddressHistory(patientId, hospitalId);

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getAddress()).isEqualTo("Ancien quartier");
        assertThat(rows.get(0).getReplacedAt()).isEqualTo(LocalDateTime.of(2026, 8, 1, 10, 0));
    }

    @Test
    @DisplayName("foreign and NONEXISTENT patients collapse to the identical not-found — no existence oracle")
    void addressHistoryReadCollapsesForeignAndUnknownAlike() {
        UUID unknownId = UUID.randomUUID();
        when(patientRepository.findByIdUnscoped(unknownId)).thenReturn(Optional.empty());
        UUID foreignHospital = UUID.randomUUID();

        Throwable unknown = org.assertj.core.api.Assertions.catchThrowable(
            () -> patientService.getAddressHistory(unknownId, hospitalId));
        Throwable foreign = org.assertj.core.api.Assertions.catchThrowable(
            () -> patientService.getAddressHistory(patientId, foreignHospital));

        assertThat(unknown).isInstanceOf(ResourceNotFoundException.class);
        assertThat(foreign).isInstanceOf(ResourceNotFoundException.class);
        // The messages differ only by the probed id — a caller cannot tell
        // "exists elsewhere" from "does not exist".
        assertThat(foreign.getMessage().replace(patientId.toString(), "<id>"))
            .isEqualTo(unknown.getMessage().replace(unknownId.toString(), "<id>"));
        verify(addressHistoryRepository, never()).findByPatient_IdOrderByCreatedAtDesc(any());
    }
}
