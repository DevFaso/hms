package com.example.hms.mapper;

import com.example.hms.model.AuditEventLog;
import com.example.hms.payload.dto.AuditEventLogResponseDTO;
import com.example.hms.repository.EncounterRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageImpl;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.PatientRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.when;

/**
 * The admin audit surface ({@code /audit-logs}, super-admin audit search)
 * reads role names through this mapper. It used to stamp the English sentence
 * "Unknown Role" and pass {@code ROLE_X} through, so a French clinician read
 * English and the portal had to normalise per call site.
 */
@DisplayName("AuditEventLogMapper role name")
class AuditEventLogMapperRoleTest {

    private final com.example.hms.repository.EncounterRepository encounters = mock(com.example.hms.repository.EncounterRepository.class);
    private final AuditEventLogMapper mapper = new AuditEventLogMapper(
        new com.example.hms.security.audit.AuditSubjectNames(mock(PatientRepository.class), mock(com.example.hms.repository.UserRepository.class),
            mock(com.example.hms.repository.UserRoleHospitalAssignmentRepository.class),
            mock(com.example.hms.repository.PatientProxyRepository.class)),
            encounters);

    @Test
    void legacyFeeCodesRequireTheOriginalHospitalAndPatient() {
        var hospital = UUID.randomUUID();
        var patient = UUID.randomUUID();
        var visit = UUID.randomUUID();
        var otherHospital = UUID.randomUUID();
        var otherPatient = UUID.randomUUID();
        var rows = List.of(legacyFee(visit, hospital, patient), legacyFee(visit, otherHospital, patient),
            legacyFee(visit, hospital, otherPatient), legacyFee(visit, null, patient));
        var code = mock(EncounterRepository.AuditVisitCode.class);
        when(code.getVisitId()).thenReturn(visit);
        when(code.getHospitalId()).thenReturn(hospital);
        when(code.getPatientId()).thenReturn(patient);
        when(code.getCode()).thenReturn("ENC-20261216-ABC123");
        when(encounters.auditVisitCodes(any(), any(), any())).thenReturn(List.of(code));

        String prefix = "Consultation fee not repeated: already billed on visit ";
        assertThat(mapper.toDtosLite(rows)).extracting(AuditEventLogResponseDTO::getEventDescription)
            .containsExactly(prefix + "ENC-20261216-ABC123", prefix + "—", prefix + "—", prefix + "—");
        verify(encounters).auditVisitCodes(any(), any(), any());
        assertThat(mapper.toPage(new PageImpl<>(rows)).getContent()).extracting(AuditEventLogResponseDTO::getEventDescription)
            .containsExactly(prefix + "ENC-20261216-ABC123", prefix + "—", prefix + "—", prefix + "—");
        verify(encounters, times(2)).auditVisitCodes(any(), any(), any());
    }

    private static AuditEventLog legacyFee(UUID visit, UUID hospital, UUID patient) {
        return AuditEventLog.builder().eventType(com.example.hms.enums.AuditEventType.ENCOUNTER_UPDATE)
            .displayEventType(com.example.hms.enums.AuditEventType.CONSULTATION_FEE_NOT_REPEATED)
            .eventDescription("Consultation fee not repeated on admission " + UUID.randomUUID()
                + ": already billed on visit " + visit)
            .hospitalId(hospital).patientId(patient).build();
    }

    @ParameterizedTest(name = "stored \"{0}\" -> {1}")
    @CsvSource({
        "ROLE_DOCTOR, DOCTOR",
        "NURSE, NURSE",
        "Unknown Role, ",
    })
    @DisplayName("a legacy row's stored spelling reaches the client bare, or null")
    void legacyRowsAreNormalised(String stored, String expected) {
        AuditEventLog event = new AuditEventLog();
        event.setRoleName(stored);

        assertThat(mapper.toDtoLite(event).getRoleName()).isEqualTo(expected);
        assertThat(mapper.toDto(event).getRoleName()).isEqualTo(expected);
    }

    @Test
    @DisplayName("no resolvable role is null, not an English sentence")
    void unresolvableRoleIsNull() {
        assertThat(mapper.toDtoLite(new AuditEventLog()).getRoleName()).isNull();
    }

    @Test
    @DisplayName("a role taken from the assignment is bare too")
    void assignmentRoleIsBare() {
        Role role = new Role();
        role.setName("ROLE_MIDWIFE");
        UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
        assignment.setRole(role);
        AuditEventLog event = new AuditEventLog();
        event.setAssignment(assignment);

        assertThat(mapper.toDtoLite(event).getRoleName()).isEqualTo("MIDWIFE");
    }

    @Test
    @DisplayName("a row with no recorded role does not borrow the account's first raw role link (QA D132)")
    void noFallbackToRawUserRoles() {
        Role patient = new Role();
        patient.setName("ROLE_PATIENT");
        User user = new User();
        user.getUserRoles().add(UserRole.builder().user(user).role(patient).build());
        AuditEventLog event = new AuditEventLog();
        event.setUser(user);

        assertThat(mapper.toDtoLite(event).getRoleName()).isNull();
        assertThat(mapper.toDto(event).getRoleName()).isNull();
    }
}
