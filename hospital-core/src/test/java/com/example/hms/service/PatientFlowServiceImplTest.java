package com.example.hms.service;

import com.example.hms.enums.AcuityLevel;
import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.EncounterUrgency;
import com.example.hms.model.Admission;
import com.example.hms.model.Encounter;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.clinical.PatientFlowItemDTO;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.StaffRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("java:S100")
class PatientFlowServiceImplTest {

    @Mock private StaffRepository staffRepository;
    @Mock private EncounterRepository encounterRepository;
    @Mock private AdmissionRepository admissionRepository;

    private PatientFlowServiceImpl service;

    /** The service reading the wall clock, as in production. */
    private PatientFlowServiceImpl serviceAt(java.time.Clock clock) {
        return new PatientFlowServiceImpl(staffRepository, encounterRepository, admissionRepository, clock);
    }

    /** Default stub: no active admissions. Overridden per-test as needed. */
    @BeforeEach
    void stubNoAdmissions() {
        service = serviceAt(java.time.Clock.systemDefaultZone());
        lenient().when(admissionRepository.findActiveByAdmittingProvider(any(UUID.class), any()))
                .thenReturn(Collections.emptyList());
    }

    // ========== Helpers ==========

    private Staff stubStaff(UUID staffId) {
        Staff staff = mock(Staff.class);
        when(staff.getId()).thenReturn(staffId);
        return staff;
    }

    private void givenStaffFor(UUID userId, Staff staff) {
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId))
                .thenReturn(Optional.of(staff));
    }

    // ========== getPatientFlow() ==========

    @Test
    void getPatientFlow_noStaff_shouldReturnEmptyMap() {
        UUID userId = UUID.randomUUID();
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId))
                .thenReturn(Optional.empty());

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    void getPatientFlow_withStaff_shouldInitializeAllColumns() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        // No encounters for any status
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any(EncounterStatus.class)))
                .thenReturn(Collections.emptyList());

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        assertNotNull(result);
        assertTrue(result.containsKey("ARRIVED"));
        assertTrue(result.containsKey("IN_PROGRESS"));
        assertTrue(result.containsKey("COMPLETED"));
        assertTrue(result.containsKey("CANCELLED"));
    }

    @Test
    void getPatientFlow_populatesColumnsFromEncounters() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        UUID patientId = UUID.randomUUID();
        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(patientId);
        lenient().when(patient.getFullName()).thenReturn("John Doe"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("John");
        lenient().when(patient.getLastName()).thenReturn("Doe");

        UUID encId = UUID.randomUUID();
        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn(encId);
        when(enc.getPatient()).thenReturn(patient);
        when(enc.getEncounterDate()).thenReturn(LocalDateTime.now().minusMinutes(15));

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        // Other statuses return empty
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.COMPLETED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.CANCELLED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.TRIAGE)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.WAITING_FOR_PHYSICIAN)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.AWAITING_RESULTS)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.READY_FOR_DISCHARGE)))
                .thenReturn(Collections.emptyList());

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        List<PatientFlowItemDTO> inProgress = result.get("IN_PROGRESS");
        assertFalse(inProgress.isEmpty());
        PatientFlowItemDTO item = inProgress.get(0);
        assertEquals("John Doe", item.getPatientName());
        assertEquals(patientId, item.getPatientId());
        assertEquals(encId, item.getEncounterId());
        assertEquals(enc.getEncounterDate(), item.getStartedAt());
        assertEquals("IN_PROGRESS", item.getState());
        assertTrue(item.getElapsedMinutes() >= 0);
    }

    @Test
    void qaD994_anEmergencyCardCarriesItsTypeAndWaitsFromArrival() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("Boukaré Kiemtoré"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Boukaré");
        lenient().when(patient.getLastName()).thenReturn("Kiemtoré");
        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn(UUID.randomUUID());
        when(enc.getPatient()).thenReturn(patient);
        when(enc.getEncounterType()).thenReturn(com.example.hms.enums.EncounterType.EMERGENCY);
        // The visit day's midnight, but the patient arrived ten minutes ago (QA D990).
        org.mockito.Mockito.lenient().when(enc.getEncounterDate())
            .thenReturn(java.time.LocalDate.now().atStartOfDay());
        when(enc.getArrivalTimestamp()).thenReturn(LocalDateTime.now().minusMinutes(10));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any(EncounterStatus.class)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(List.of(enc));

        PatientFlowItemDTO item = service.getPatientFlow(userId).values().stream()
            .flatMap(List::stream).findFirst().orElseThrow();

        assertEquals("EMERGENCY", item.getEncounterType());
        assertTrue(item.getElapsedMinutes() >= 9 && item.getElapsedMinutes() <= 11,
            "waits from arrival, not midnight: " + item.getElapsedMinutes());
    }

    /** Either side of midnight: the wait must not depend on when the suite runs. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"2026-11-13T23:59:59", "2026-11-14T00:00:01", "2026-11-14T12:00:00"})
    void reviewOf971_aVisitWithNoArrivalWaitsFromItsEntryNotFromMidnight(String at) {
        java.time.ZoneId zone = java.time.ZoneId.of("UTC");
        LocalDateTime now = LocalDateTime.parse(at);
        PatientFlowServiceImpl service = serviceAt(java.time.Clock.fixed(now.atZone(zone).toInstant(), zone));
        LocalDateTime entered = now.minusMinutes(5);
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(UUID.randomUUID());
        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn(UUID.randomUUID());
        when(enc.getPatient()).thenReturn(patient);
        org.mockito.Mockito.lenient().when(enc.getEncounterDate())
            .thenReturn(entered.toLocalDate().atStartOfDay());
        when(enc.getArrivalTimestamp()).thenReturn(null);
        when(enc.getCreatedAt()).thenReturn(entered);
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any(EncounterStatus.class)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));

        PatientFlowItemDTO item = service.getPatientFlow(userId).values().stream()
            .flatMap(List::stream).findFirst().orElseThrow();

        assertTrue(item.getElapsedMinutes() >= 4 && item.getElapsedMinutes() <= 6,
            "waits from entry, not midnight: " + item.getElapsedMinutes());
    }

    @Test
    void getPatientFlow_skipsNullPatient() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Encounter enc = mock(Encounter.class);
        when(enc.getPatient()).thenReturn(null);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.COMPLETED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.CANCELLED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.TRIAGE)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.WAITING_FOR_PHYSICIAN)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.AWAITING_RESULTS)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.READY_FOR_DISCHARGE)))
                .thenReturn(Collections.emptyList());

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        assertTrue(result.get("ARRIVED").isEmpty(), "Encounters with null patient should be skipped");
    }

    @Test
    void getPatientFlow_elapsedMinutesNonNegativeWhenDateNull() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("Jane Doe"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Jane");
        lenient().when(patient.getLastName()).thenReturn("Doe");

        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn(UUID.randomUUID());
        when(enc.getPatient()).thenReturn(patient);
        when(enc.getEncounterDate()).thenReturn(null); // no encounter date

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.COMPLETED)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.CANCELLED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.TRIAGE)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.WAITING_FOR_PHYSICIAN)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.AWAITING_RESULTS)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.READY_FOR_DISCHARGE)))
                .thenReturn(Collections.emptyList());

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        PatientFlowItemDTO item = result.get("COMPLETED").get(0);
        assertEquals(0L, item.getElapsedMinutes());
    }

    @Test
    void getPatientFlow_multipleEncountersInSameColumn() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient p1 = mock(Patient.class);
        when(p1.getId()).thenReturn(UUID.randomUUID());
        lenient().when(p1.getFullName()).thenReturn("A B"); // QA D1036: the whole name
        lenient().when(p1.getFirstName()).thenReturn("A");
        lenient().when(p1.getLastName()).thenReturn("B");

        Patient p2 = mock(Patient.class);
        when(p2.getId()).thenReturn(UUID.randomUUID());
        lenient().when(p2.getFullName()).thenReturn("C D"); // QA D1036: the whole name
        lenient().when(p2.getFirstName()).thenReturn("C");
        lenient().when(p2.getLastName()).thenReturn("D");

        Encounter enc1 = mock(Encounter.class);
        when(enc1.getId()).thenReturn(UUID.randomUUID());
        when(enc1.getPatient()).thenReturn(p1);
        when(enc1.getEncounterDate()).thenReturn(LocalDateTime.now());

        Encounter enc2 = mock(Encounter.class);
        when(enc2.getId()).thenReturn(UUID.randomUUID());
        when(enc2.getPatient()).thenReturn(p2);
        when(enc2.getEncounterDate()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(List.of(enc1, enc2));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.COMPLETED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.CANCELLED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.TRIAGE)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.WAITING_FOR_PHYSICIAN)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.AWAITING_RESULTS)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.READY_FOR_DISCHARGE)))
                .thenReturn(Collections.emptyList());

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        assertEquals(2, result.get("ARRIVED").size());
    }

    // ========== Branch coverage: explicit urgency, elapsed time derivation ==========

    @Test
    void getPatientFlow_encounterWithExplicitUrgency_shouldUseIt() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient p = mock(Patient.class);
        when(p.getId()).thenReturn(UUID.randomUUID());
        lenient().when(p.getFullName()).thenReturn("Explicit Urgency"); // QA D1036: the whole name
        lenient().when(p.getFirstName()).thenReturn("Explicit");
        lenient().when(p.getLastName()).thenReturn("Urgency");

        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn(UUID.randomUUID());
        when(enc.getPatient()).thenReturn(p);
        when(enc.getEncounterDate()).thenReturn(LocalDateTime.now().minusMinutes(10));
        when(enc.getUrgency()).thenReturn(EncounterUrgency.URGENT);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(List.of(enc));
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.COMPLETED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.CANCELLED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.TRIAGE)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.WAITING_FOR_PHYSICIAN)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.AWAITING_RESULTS)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.READY_FOR_DISCHARGE)))
                .thenReturn(Collections.emptyList());

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        assertEquals("URGENT", result.get("ARRIVED").get(0).getUrgency());
    }

    @Test
    void getPatientFlow_longElapsedTime_shouldDeriveEmergentUrgency() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient p = mock(Patient.class);
        when(p.getId()).thenReturn(UUID.randomUUID());
        lenient().when(p.getFullName()).thenReturn("Long Wait"); // QA D1036: the whole name
        lenient().when(p.getFirstName()).thenReturn("Long");
        lenient().when(p.getLastName()).thenReturn("Wait");

        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn(UUID.randomUUID());
        when(enc.getPatient()).thenReturn(p);
        when(enc.getEncounterDate()).thenReturn(LocalDateTime.now().minusMinutes(90)); // >= 60
        when(enc.getUrgency()).thenReturn(null); // no explicit urgency

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.COMPLETED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.CANCELLED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.TRIAGE)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.WAITING_FOR_PHYSICIAN)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.AWAITING_RESULTS)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.READY_FOR_DISCHARGE)))
                .thenReturn(Collections.emptyList());

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        assertEquals("EMERGENT", result.get("IN_PROGRESS").get(0).getUrgency());
    }

    @Test
    void getPatientFlow_mediumElapsedTime_shouldDeriveUrgentUrgency() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient p = mock(Patient.class);
        when(p.getId()).thenReturn(UUID.randomUUID());
        lenient().when(p.getFullName()).thenReturn("Med Wait"); // QA D1036: the whole name
        lenient().when(p.getFirstName()).thenReturn("Med");
        lenient().when(p.getLastName()).thenReturn("Wait");

        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn(UUID.randomUUID());
        when(enc.getPatient()).thenReturn(p);
        when(enc.getEncounterDate()).thenReturn(LocalDateTime.now().minusMinutes(45)); // >= 30 but < 60
        when(enc.getUrgency()).thenReturn(null);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(List.of(enc));
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.COMPLETED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.CANCELLED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.TRIAGE)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.WAITING_FOR_PHYSICIAN)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.AWAITING_RESULTS)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.READY_FOR_DISCHARGE)))
                .thenReturn(Collections.emptyList());

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        assertEquals("URGENT", result.get("ARRIVED").get(0).getUrgency());
    }

    // ========== Admission (ADMISSION source) tests ==========

    @Test
    void getPatientFlow_activeAdmission_appearsInInProgressColumn() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any(EncounterStatus.class)))
                .thenReturn(Collections.emptyList());

        Patient p = mock(Patient.class);
        UUID admPatientId = UUID.randomUUID();
        when(p.getId()).thenReturn(admPatientId);
        lenient().when(p.getFullName()).thenReturn("Jane Smith"); // QA D1036: the whole name
        lenient().when(p.getFirstName()).thenReturn("Jane");
        lenient().when(p.getLastName()).thenReturn("Smith");

        UUID admId = UUID.randomUUID();
        Admission adm = mock(Admission.class);
        when(adm.getId()).thenReturn(admId);
        when(adm.getPatient()).thenReturn(p);
        when(adm.getStatus()).thenReturn(AdmissionStatus.ACTIVE);
        when(adm.getRoomBed()).thenReturn("3B");
        when(adm.getAdmissionDateTime()).thenReturn(LocalDateTime.now().minusHours(2));
        when(adm.getAcuityLevel()).thenReturn(AcuityLevel.LEVEL_4_SEVERE);

        when(admissionRepository.findActiveByAdmittingProvider(eq(staffId), any())).thenReturn(List.of(adm));

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        List<PatientFlowItemDTO> inProgress = result.get("IN_PROGRESS");
        assertFalse(inProgress.isEmpty());
        PatientFlowItemDTO item = inProgress.get(0);
        assertEquals(admId, item.getAdmissionId());
        assertEquals(adm.getAdmissionDateTime(), item.getStartedAt());
        assertEquals(admPatientId, item.getPatientId());
        assertEquals("Jane Smith", item.getPatientName());
        assertEquals("3B", item.getRoom());
        assertEquals("ADMISSION", item.getFlowSource());
        assertEquals("LEVEL_4_SEVERE", item.getUrgency());
    }

    @Test
    void getPatientFlow_awaitingDischargeAdmission_appearsInReadyForDischargeColumn() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any(EncounterStatus.class)))
                .thenReturn(Collections.emptyList());

        Patient p = mock(Patient.class);
        when(p.getId()).thenReturn(UUID.randomUUID());
        lenient().when(p.getFullName()).thenReturn("Bob Jones"); // QA D1036: the whole name
        lenient().when(p.getFirstName()).thenReturn("Bob");
        lenient().when(p.getLastName()).thenReturn("Jones");

        Admission adm = mock(Admission.class);
        when(adm.getId()).thenReturn(UUID.randomUUID());
        when(adm.getPatient()).thenReturn(p);
        when(adm.getStatus()).thenReturn(AdmissionStatus.AWAITING_DISCHARGE);
        when(adm.getRoomBed()).thenReturn(null);
        when(adm.getAdmissionDateTime()).thenReturn(LocalDateTime.now().minusDays(3));
        when(adm.getAcuityLevel()).thenReturn(null);

        when(admissionRepository.findActiveByAdmittingProvider(eq(staffId), any())).thenReturn(List.of(adm));

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        List<PatientFlowItemDTO> rfd = result.get("READY_FOR_DISCHARGE");
        assertFalse(rfd.isEmpty());
        assertEquals("ADMISSION", rfd.get(0).getFlowSource());
        assertEquals("ROUTINE", rfd.get(0).getUrgency()); // null acuity → ROUTINE
    }

    @Test
    void getPatientFlow_admissionNullPatient_isSkipped() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any(EncounterStatus.class)))
                .thenReturn(Collections.emptyList());

        Admission adm = mock(Admission.class);
        when(adm.getStatus()).thenReturn(AdmissionStatus.ACTIVE);
        when(adm.getPatient()).thenReturn(null);

        when(admissionRepository.findActiveByAdmittingProvider(eq(staffId), any())).thenReturn(List.of(adm));

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        assertTrue(result.get("IN_PROGRESS").isEmpty(), "Admission with null patient should be skipped");
    }

    @Test
    void getPatientFlow_encounterAndAdmissionCoexistInSameColumn() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        // Outpatient encounter — IN_PROGRESS
        Patient encPatient = mock(Patient.class);
        when(encPatient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(encPatient.getFullName()).thenReturn("Enc Patient"); // QA D1036: the whole name
        lenient().when(encPatient.getFirstName()).thenReturn("Enc");
        lenient().when(encPatient.getLastName()).thenReturn("Patient");

        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn(UUID.randomUUID());
        when(enc.getPatient()).thenReturn(encPatient);
        when(enc.getEncounterDate()).thenReturn(LocalDateTime.now().minusMinutes(10));

        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any(EncounterStatus.class)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));

        // Inpatient admission — also IN_PROGRESS (ACTIVE)
        Patient admPatient = mock(Patient.class);
        when(admPatient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(admPatient.getFullName()).thenReturn("Adm Patient"); // QA D1036: the whole name
        lenient().when(admPatient.getFirstName()).thenReturn("Adm");
        lenient().when(admPatient.getLastName()).thenReturn("Patient");

        Admission adm = mock(Admission.class);
        when(adm.getId()).thenReturn(UUID.randomUUID());
        when(adm.getPatient()).thenReturn(admPatient);
        when(adm.getStatus()).thenReturn(AdmissionStatus.ACTIVE);
        when(adm.getAdmissionDateTime()).thenReturn(LocalDateTime.now().minusHours(1));
        when(adm.getAcuityLevel()).thenReturn(AcuityLevel.LEVEL_1_MINIMAL);

        when(admissionRepository.findActiveByAdmittingProvider(eq(staffId), any())).thenReturn(List.of(adm));

        Map<String, List<PatientFlowItemDTO>> result = service.getPatientFlow(userId);

        List<PatientFlowItemDTO> inProgress = result.get("IN_PROGRESS");
        assertEquals(2, inProgress.size());
        long encounterCount = inProgress.stream().filter(i -> "ENCOUNTER".equals(i.getFlowSource())).count();
        long admissionCount = inProgress.stream().filter(i -> "ADMISSION".equals(i.getFlowSource())).count();
        assertEquals(1, encounterCount);
        assertEquals(1, admissionCount);
    }
}
