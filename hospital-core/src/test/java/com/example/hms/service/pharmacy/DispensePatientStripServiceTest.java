package com.example.hms.service.pharmacy;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.payload.dto.pharmacy.DispensePatientStripDTO;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.service.PatientStoryboardService;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("R116-RT1-M1: the dispense form's patient strip opens from an order on the caller's own queue")
class DispensePatientStripServiceTest {

    private static final UUID HOSPITAL = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();
    private static final UUID PRESCRIPTION = UUID.randomUUID();

    private final PrescriptionRepository prescriptions = mock(PrescriptionRepository.class);
    private final RoleValidator roleValidator = mock(RoleValidator.class);
    private final PatientStoryboardService storyboard = mock(PatientStoryboardService.class);
    private final DispensePatientStripService service =
        new DispensePatientStripService(prescriptions, roleValidator, storyboard);

    private Prescription prescription;

    @BeforeEach
    void setUp() {
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL);
        Patient patient = new Patient();
        patient.setId(PATIENT);
        prescription = new Prescription();
        prescription.setId(PRESCRIPTION);
        prescription.setHospital(hospital);
        prescription.setPatient(patient);
        prescription.setStatus(PrescriptionStatus.SIGNED);
        when(prescriptions.findById(PRESCRIPTION)).thenReturn(Optional.of(prescription));
        when(roleValidator.requireActiveHospitalId()).thenReturn(HOSPITAL);
    }

    @Test
    @DisplayName("an order on the queue gives its patient's strip, at the active hospital")
    void anOrderOnTheQueueGivesItsStrip() {
        DispensePatientStripDTO strip =
            new DispensePatientStripDTO(PATIENT, null, 34, "FEMALE", 61.0, null, null, List.of(), false);
        when(storyboard.getDispenseStrip(PATIENT, HOSPITAL)).thenReturn(strip);

        assertThat(service.stripFor(PRESCRIPTION, PATIENT)).isSameAs(strip);
    }

    @Test
    @DisplayName("another hospital's order, another patient's order and no active hospital are not found")
    void outOfScopeIsNotFound() {
        UUID otherPatient = UUID.randomUUID();
        assertThatThrownBy(() -> service.stripFor(PRESCRIPTION, otherPatient))
            .isInstanceOf(ResourceNotFoundException.class);

        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        assertThatThrownBy(() -> service.stripFor(PRESCRIPTION, PATIENT))
            .isInstanceOf(ResourceNotFoundException.class);

        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        assertThatThrownBy(() -> service.stripFor(PRESCRIPTION, PATIENT))
            .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(storyboard);
    }

    @Test
    @DisplayName("a ward order of an ended stay is off the queue; a take-home one stays")
    void aWardOrderOfAnEndedStayIsNotFound() {
        Encounter stay = new Encounter();
        stay.setAdmissionId(UUID.randomUUID());
        stay.setStatus(EncounterStatus.COMPLETED);
        prescription.setEncounter(stay);
        assertThatThrownBy(() -> service.stripFor(PRESCRIPTION, PATIENT))
            .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(storyboard);

        prescription.setTakeHome(true);
        DispensePatientStripDTO strip =
            new DispensePatientStripDTO(PATIENT, null, 34, "FEMALE", null, null, null, List.of(), false);
        when(storyboard.getDispenseStrip(PATIENT, HOSPITAL)).thenReturn(strip);
        assertThat(service.stripFor(PRESCRIPTION, PATIENT)).isSameAs(strip);
    }

    @ParameterizedTest
    @EnumSource(PrescriptionStatus.class)
    @DisplayName("QA r126 A-02: an order awaiting its paediatric dose review opens the strip, until reviewed or withdrawn")
    void anOrderAwaitingItsDoseReviewOpensTheStrip(PrescriptionStatus status) {
        prescription.setStatus(status);
        prescription.setPediatricDoseReviewRequired(true);
        DispensePatientStripDTO strip =
            new DispensePatientStripDTO(PATIENT, null, 4, "MALE", 16.5, null, null, List.of(), false);
        when(storyboard.getDispenseStrip(PATIENT, HOSPITAL)).thenReturn(strip);

        if (!status.isWithdrawn() || DispenseServiceImpl.WORK_QUEUE_STATUSES.contains(status)) {
            assertThat(service.stripFor(PRESCRIPTION, PATIENT)).isSameAs(strip);
        } else {
            assertThatThrownBy(() -> service.stripFor(PRESCRIPTION, PATIENT))
                .isInstanceOf(ResourceNotFoundException.class);
        }

        // Reviewed: the order is judged by its queue again. Another hospital's or another patient's: never.
        prescription.setPediatricDoseReviewedAt(java.time.LocalDateTime.now());
        if (!DispenseServiceImpl.WORK_QUEUE_STATUSES.contains(status)) {
            assertThatThrownBy(() -> service.stripFor(PRESCRIPTION, PATIENT))
                .isInstanceOf(ResourceNotFoundException.class);
        }
        prescription.setPediatricDoseReviewedAt(null);
        UUID otherPatient = UUID.randomUUID();
        assertThatThrownBy(() -> service.stripFor(PRESCRIPTION, otherPatient))
            .isInstanceOf(ResourceNotFoundException.class);
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        assertThatThrownBy(() -> service.stripFor(PRESCRIPTION, PATIENT))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @ParameterizedTest
    @EnumSource(PrescriptionStatus.class)
    @DisplayName("only an order still on the queue opens the strip")
    void onlyAnOrderOnTheQueue(PrescriptionStatus status) {
        prescription.setStatus(status);
        DispensePatientStripDTO strip =
            new DispensePatientStripDTO(PATIENT, null, 34, "FEMALE", null, null, null, List.of(), false);
        when(storyboard.getDispenseStrip(PATIENT, HOSPITAL)).thenReturn(strip);

        if (DispenseServiceImpl.WORK_QUEUE_STATUSES.contains(status)) {
            assertThat(service.stripFor(PRESCRIPTION, PATIENT)).isSameAs(strip);
        } else {
            assertThatThrownBy(() -> service.stripFor(PRESCRIPTION, PATIENT))
                .isInstanceOf(ResourceNotFoundException.class);
            verifyNoInteractions(storyboard);
        }
    }
}
