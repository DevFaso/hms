package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.mapper.AuditEventLogMapper;
import com.example.hms.model.AuditEventLog;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventLogResponseDTO;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.AuditEventLogRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.audit.AuditSubjectNames;
import com.example.hms.security.audit.AuditSubjectRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Data minimisation in audit text, end to end through the audit service and
 * the mapper the audit screens read through: a new row about a patient or an
 * account stores a reference, and the reader still sees the name.
 */
class AuditTextDataMinimisationTest {

    private static final String PATIENT_NAME = "Awa Ouedraogo";

    private final UserRepository userRepository = mock(UserRepository.class);
    private final AuditEventLogRepository auditRepository = mock(AuditEventLogRepository.class);
    private final PatientRepository patientRepository = mock(PatientRepository.class);
    private final UserRoleHospitalAssignmentRepository assignmentsRead =
        mock(UserRoleHospitalAssignmentRepository.class);
    private final AuditEventLogMapper mapper =
        new AuditEventLogMapper(new AuditSubjectNames(patientRepository, userRepository, assignmentsRead,
            mock(com.example.hms.repository.PatientProxyRepository.class)),
            org.mockito.Mockito.mock(com.example.hms.repository.EncounterRepository.class));

    private final AuditEventLogServiceImpl auditService = new AuditEventLogServiceImpl(
        userRepository, auditRepository, mapper, mock(UserRoleHospitalAssignmentRepository.class),
        JsonMapper.builder().build(), patientRepository, mock(PatientHospitalRegistrationRepository.class),
        mock(HospitalRepository.class), mock(StaffRepository.class),
        mock(org.springframework.transaction.PlatformTransactionManager.class));

    private final Patient patient = new Patient();
    private final User assignee = new User();

    @BeforeEach
    void setUp() {
        patient.setId(UUID.randomUUID());
        patient.setFirstName("Awa");
        patient.setLastName("Ouedraogo");
        patient.setPhoneNumberPrimary("22670001002");
        patient.setEmail("awa@example.test");
        when(patientRepository.findAllById(any())).thenReturn(List.of(patient));
        when(patientRepository.findById(patient.getId())).thenReturn(Optional.of(patient));

        assignee.setId(UUID.randomUUID());
        assignee.setFirstName("Moussa");
        assignee.setLastName("Kabore");
        assignee.setUsername("moussa.kabore");
        assignee.setEmail("moussa@example.test");
        when(userRepository.findAllById(any())).thenReturn(List.of(assignee));
        when(userRepository.findById(assignee.getId())).thenReturn(Optional.of(assignee));

        when(auditRepository.save(any())).thenAnswer(saved -> saved.getArgument(0));
    }

    private AuditEventLog stored() {
        ArgumentCaptor<AuditEventLog> captor = ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(captor.capture());
        return captor.getValue();
    }

    private static String everyTextColumn(AuditEventLog row) {
        return row.getResourceName() + "|" + row.getEventDescription() + "|" + row.getDetails();
    }

    @Test
    @DisplayName("a new row for a patient event carries no name, and the audit screen still shows it")
    void patientRowStoresAReferenceAndReadsAsTheName() {
        AuditEventLogResponseDTO shown = auditService.logEvent(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.PATIENT_ACCESS)
            .entityType("PATIENT")
            .resourceId(patient.getId().toString())
            .eventDescription("Doctor record view")
            .build());

        AuditEventLog row = stored();
        assertThat(everyTextColumn(row)).doesNotContain("Awa", "Ouedraogo", "22670001002", "awa@example.test");
        assertThat(row.getResourceName()).isEqualTo("{patient:" + patient.getId() + "}");
        assertThat(row.getPatientId()).isEqualTo(patient.getId());

        // The hospital's audit log (toDto) and the cross-hospital search and its CSV (toDtosLite).
        assertThat(shown.getResourceName()).isEqualTo(PATIENT_NAME);
        assertThat(mapper.toDtosLite(List.of(row)).get(0).getResourceName()).isEqualTo(PATIENT_NAME);
    }

    @Test
    @DisplayName("a caller that still names the patient (a name, a phone number) has that label dropped, not stored")
    void aCallersPatientLabelIsNeverStored() {
        auditService.logEvent(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.PATIENT_ACCESS)
            .entityType("PATIENT")
            .resourceId(patient.getId().toString())
            .resourceName(PATIENT_NAME)
            .eventDescription("chart opened")
            .build());

        assertThat(stored().getResourceName()).isEqualTo("{patient:" + patient.getId() + "}");
    }

    @Test
    @DisplayName("a patient row whose patient cannot be told keeps the entity, never the phone number it was named by")
    void unresolvedPatientRowKeepsNoIdentifier() {
        auditService.logEvent(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.PATIENT_ACCESS)
            .entityType("PATIENT")
            .resourceName("22670001002")
            .eventDescription("chart opened")
            .build());

        AuditEventLog row = stored();
        assertThat(row.getResourceName()).isEqualTo("PATIENT");
        assertThat(everyTextColumn(row)).doesNotContain("22670001002");
    }

    @Test
    @DisplayName("a row about an account stores the reference in its name, its sentence and its details; the reader"
        + " sees the same sentence as before")
    void accountRowStoresReferencesAndReadsAsBefore() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("assigneeId", assignee.getId());
        details.put("beneficiary", AuditSubjectRef.USERNAME);
        // The assignment the row is about belongs to the assignee: that is what lets the row name them.
        com.example.hms.model.UserRoleHospitalAssignment assignment =
            new com.example.hms.model.UserRoleHospitalAssignment();
        assignment.setId(UUID.randomUUID());
        assignment.setUser(assignee);
        when(assignmentsRead.findById(assignment.getId())).thenReturn(java.util.Optional.of(assignment));

        AuditEventLogResponseDTO shown = auditService.logEvent(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.ROLE_ASSIGNED)
            .entityType("USER_ROLE_ASSIGNMENT")
            .resourceId(assignment.getId().toString())
            .subjectUserId(assignee.getId())
            .resourceName(AuditSubjectRef.USER)
            .eventDescription("Assigned role 'NURSE' to " + AuditSubjectRef.USER)
            .details(details)
            .build());

        AuditEventLog row = stored();
        assertThat(everyTextColumn(row)).doesNotContain("Moussa", "Kabore", "moussa.kabore", "moussa@example.test");
        assertThat(row.getEventDescription()).isEqualTo("Assigned role 'NURSE' to {user:" + assignee.getId() + "}");
        assertThat(row.getResourceName()).isEqualTo("{user:" + assignee.getId() + "}");

        assertThat(shown.getEventDescription()).isEqualTo("Assigned role 'NURSE' to Moussa Kabore");
        assertThat(shown.getDetails()).contains("\"beneficiary\":\"moussa.kabore\"");
        assertThat(mapper.toDtosLite(List.of(row)).get(0).getResourceName()).isEqualTo("Moussa Kabore");
    }

    @Test
    @DisplayName("a USER row needs no subject id: the account it is about is its resource")
    void userRowRefersToItsResource() {
        auditService.logEvent(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.USER_UPDATE)
            .entityType("USER")
            .resourceId(assignee.getId().toString())
            .resourceName(AuditSubjectRef.USER)
            .eventDescription("User profile updated")
            .details("Profile updated for user: " + AuditSubjectRef.USERNAME)
            .build());

        AuditEventLog row = stored();
        assertThat(row.getResourceName()).isEqualTo("{user:" + assignee.getId() + "}");
        assertThat(row.getDetails()).isEqualTo("Profile updated for user: {username:" + assignee.getId() + "}");
        assertThat(mapper.toDto(row).getDetails()).isEqualTo("Profile updated for user: moussa.kabore");
    }

    @Test
    @DisplayName("a reference typed into free text (a reason, a note) is defused: only the audit service writes one, so"
        + " a reader's screen never looks up a name somebody asked for")
    void aReferenceWrittenByACallerIsDefused() {
        UUID somebodyElse = UUID.randomUUID();
        String typed = "see {patient:" + somebodyElse + "} and {user:" + somebodyElse + "} and {username:"
            + somebodyElse + "}";

        auditService.logEvent(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.IMPERSONATION_STARTED)
            .entityType("USER")
            .resourceId(assignee.getId().toString())
            .resourceName(typed)
            .eventDescription("Started impersonating " + AuditSubjectRef.USERNAME + ". Reason: " + typed)
            .details(Map.of("reason", typed))
            .build());

        AuditEventLog row = stored();
        assertThat(AuditSubjectRef.STORED.matcher(row.getResourceName()).find()).isFalse();
        assertThat(AuditSubjectRef.STORED.matcher(row.getDetails()).find()).isFalse();
        assertThat(row.getEventDescription())
            .startsWith("Started impersonating {username:" + assignee.getId() + "}. Reason: see (patient:")
            .doesNotContain("{patient:", "{user:");
        assertThat(mapper.toDto(row).getEventDescription())
            .startsWith("Started impersonating moussa.kabore. Reason: see (patient:" + somebodyElse);
    }

    @Test
    @DisplayName("a row written before references existed is shown as it was stored: text in it that has the shape of"
        + " a reference is not read as one, on any audit screen")
    void aRowWrittenBeforeReferencesExistedIsShownAsStored() {
        UUID somebodyElse = UUID.randomUUID();
        String typed = "Reason: see {patient:" + somebodyElse + "} and {user:" + somebodyElse + "} and {username:"
            + somebodyElse + "}";
        // Built as the table holds it: this row never went through the audit service of this change.
        AuditEventLog earlier = AuditEventLog.builder()
            .eventType(AuditEventType.IMPERSONATION_STARTED)
            .entityType("User")
            .resourceId(assignee.getId().toString())
            .resourceName("moussa.kabore")
            .eventDescription("Started impersonating moussa.kabore. " + typed)
            .details("{\"reason\":\"" + typed + "\"}")
            .build();

        AuditEventLogResponseDTO full = mapper.toDto(earlier);
        AuditEventLogResponseDTO lite = mapper.toDtosLite(List.of(earlier)).get(0);

        for (AuditEventLogResponseDTO shown : List.of(full, lite)) {
            assertThat(shown.getEventDescription()).isEqualTo(earlier.getEventDescription());
            assertThat(shown.getDetails()).isEqualTo(earlier.getDetails());
        }
        assertThat(lite.getResourceName()).isEqualTo("moussa.kabore");
        verify(patientRepository, never()).findById(somebodyElse);
        verify(userRepository, never()).findById(somebodyElse);
        verify(patientRepository, never()).findAllById(any());
        verify(userRepository, never()).findAllById(any());
    }

    @Test
    @DisplayName("a placeholder with nobody to point at reads as unknown, never as a raw placeholder")
    void placeholderWithoutAnIdReadsAsUnknown() {
        auditService.logEvent(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.ROLE_ASSIGNED)
            .entityType("USER_ROLE_ASSIGNMENT")
            .resourceId(UUID.randomUUID().toString())
            .eventDescription("Assigned role 'NURSE' to " + AuditSubjectRef.USER)
            .build());

        assertThat(stored().getEventDescription()).isEqualTo("Assigned role 'NURSE' to unknown user");
    }
}
