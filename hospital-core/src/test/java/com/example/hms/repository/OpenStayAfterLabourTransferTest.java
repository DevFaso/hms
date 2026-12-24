package com.example.hms.repository;

import com.example.hms.enums.AcuityLevel;
import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.LaborStatus;
import com.example.hms.model.Admission;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.labor.LaborEpisode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R117-I-01: she was admitted in labour at one hospital and handed over to another; the second one could not admit
 * her, because the first one's stay was still open. One open stay per patient (QA D304) still holds everywhere else.
 */
@TenantScopedDataJpaTest
class OpenStayAfterLabourTransferTest {

    @Autowired AdmissionRepository admissions;
    @Autowired TestEntityManager entities;

    private final LocalDateTime admitted = LocalDateTime.now().minusHours(6);
    private final String tag = UUID.randomUUID().toString().substring(0, 8);
    private Hospital sending;
    private Hospital receiving;
    private Patient patient;

    @BeforeEach
    void aWomanAdmittedAtTheFirstHospital() {
        sending = hospital("S");
        receiving = hospital("R");
        patient = entities.persist(Patient.builder().firstName("Synthetic").lastName("Patient")
            .dateOfBirth(LocalDate.of(1990, 1, 1)).phoneNumberPrimary("stay-" + tag).user(user("patient"))
            .hospitalId(sending.getId()).active(true).build());
        stay(sending);
    }

    @Test
    @DisplayName("the stay she left in labour does not refuse her admission where she is, handed over or not")
    void theStaySheLeftDoesNotBlock() {
        assertThat(blockedAt(receiving)).as("before the transfer").isTrue();

        LaborEpisode episode = episode(LaborStatus.ACTIVE, null);
        assertThat(blockedAt(receiving)).as("in labour there").isTrue();
        for (LaborStatus left : List.of(LaborStatus.TRANSFERRED_OUT, LaborStatus.LEFT_WITHOUT_HANDOVER)) {
            episode.setStatus(left);
            episode.setTransferredAt(admitted.plusHours(2));
            episode.setTransferHospital(receiving);
            entities.flush();
            assertThat(blockedAt(receiving)).as(left.name()).isFalse();
            assertThat(blockedAt(hospital("X" + left.ordinal()))).as(left + ", a third hospital").isTrue();
        }
    }

    @Test
    @DisplayName("that stay still refuses a second one at its own hospital, which can close it")
    void itsOwnHospitalStillRefuses() {
        episode(LaborStatus.TRANSFERRED_OUT, admitted.plusHours(2));

        assertThat(blockedAt(sending)).isTrue();
        assertThat(admissions.existsOpenAdmissionAt(patient.getId(), sending.getId())).isTrue();
        assertThat(admissions.existsOpenAdmissionAt(patient.getId(), receiving.getId())).isFalse();
    }

    @Test
    @DisplayName("a stay that began after an earlier transfer is not one she left, and one open stay is still the rule")
    void anEarlierTransferDoesNotOpenTheRule() {
        episode(LaborStatus.TRANSFERRED_OUT, admitted.minusDays(400));
        assertThat(blockedAt(receiving)).isTrue();

        episode(LaborStatus.TRANSFERRED_OUT, admitted.plusHours(2));
        assertThat(blockedAt(receiving)).isFalse();
        stay(receiving);
        assertThat(blockedAt(receiving)).as("admitted where she is").isTrue();
    }

    @Test
    @DisplayName("the hospital she left reads its own open stay as one still to close, and only once she has left it")
    void theSendingHospitalReadsTheStayItStillHasToClose() {
        assertThat(admissions.findOpenStaysLeftInLabour(sending.getId())).as("in no labour").isEmpty();
        LaborEpisode episode = episode(LaborStatus.ACTIVE, null);
        assertThat(admissions.findOpenStaysLeftInLabour(sending.getId())).as("in labour there").isEmpty();

        episode.setStatus(LaborStatus.TRANSFERRED_OUT);
        episode.setTransferredAt(admitted.plusHours(2));
        episode.setTransferHospital(receiving);
        entities.flush();

        assertThat(admissions.findOpenStaysLeftInLabour(sending.getId())).singleElement().satisfies(row -> {
            assertThat(row.patientId()).isEqualTo(patient.getId());
            assertThat(row.destinationHospitalName()).isEqualTo(receiving.getName());
            assertThat(row.leftAt()).isCloseTo(admitted.plusHours(2), org.assertj.core.api.Assertions.within(1, java.time.temporal.ChronoUnit.MILLIS));
            assertThat(row.handedOver()).isTrue();
        });
        assertThat(admissions.findOpenStaysLeftInLabour(receiving.getId())).as("the receiving hospital has none").isEmpty();

        episode.setStatus(LaborStatus.LEFT_WITHOUT_HANDOVER);
        entities.flush();
        assertThat(admissions.findOpenStaysLeftInLabour(sending.getId())).singleElement()
            .satisfies(row -> assertThat(row.handedOver()).isFalse());

        episode.setTransferredAt(admitted.minusDays(400));
        entities.flush();
        assertThat(admissions.findOpenStaysLeftInLabour(sending.getId())).as("a transfer before this stay").isEmpty();
    }

    @Test
    @DisplayName("handed on a second time, she is admitted at the third hospital with the first one's stay still open")
    void theSecondReceivingHospitalIsNotBlockedByTheFirstStay() {
        Hospital onward = hospital("O");
        LaborEpisode first = episode(LaborStatus.TRANSFERRED_OUT, admitted.plusHours(2));
        assertThat(blockedAt(onward)).as("a hospital that received nothing").isTrue();

        entities.persistAndFlush(LaborEpisode.builder().patient(patient).hospital(receiving)
            .admittedAt(admitted.plusHours(2)).status(LaborStatus.TRANSFERRED_OUT).transferredFrom(first)
            .transferredAt(admitted.plusHours(4)).transferHospital(onward).build());
        assertThat(blockedAt(onward)).as("handed on, not yet received").isTrue();
        LaborEpisode second = entities.getEntityManager().createQuery(
            "SELECT e FROM LaborEpisode e WHERE e.hospital.id = :h", LaborEpisode.class)
            .setParameter("h", receiving.getId()).getSingleResult();
        entities.persistAndFlush(LaborEpisode.builder().patient(patient).hospital(onward)
            .admittedAt(admitted.plusHours(4)).status(LaborStatus.ACTIVE).transferredFrom(second).build());

        assertThat(blockedAt(onward)).as("received by transfer after she left the first hospital").isFalse();
        assertThat(blockedAt(hospital("Z"))).as("a fourth hospital").isTrue();
    }

    private boolean blockedAt(Hospital hospital) {
        return admissions.existsOpenAdmissionBlocking(patient.getId(), hospital.getId());
    }

    private Hospital hospital(String name) {
        return entities.persist(Hospital.builder().name("Synthetic " + name).code(name + "-" + tag).build());
    }

    private User user(String name) {
        return entities.persist(User.builder().username(name + "-" + tag).passwordHash("synthetic-no-login")
            .email(name + "-" + tag + "@example.invalid").firstName("Synthetic").lastName(name).build());
    }

    private void stay(Hospital hospital) {
        User doctor = user("doctor-" + hospital.getCode());
        Role role = entities.persist(Role.builder().name("Doctor " + hospital.getCode()).code("D-" + hospital.getCode()).build());
        UserRoleHospitalAssignment assignment = entities.persist(UserRoleHospitalAssignment.builder()
            .user(doctor).role(role).hospital(hospital).assignmentCode("A-" + hospital.getCode()).active(true).build());
        Admission stay = new Admission();
        stay.setPatient(patient);
        stay.setHospital(hospital);
        stay.setAdmittingProvider(entities.persist(Staff.builder().user(doctor).hospital(hospital).assignment(assignment)
            .jobTitle(JobTitle.PHYSICIAN).employmentType(EmploymentType.FULL_TIME).active(true).build()));
        stay.setAdmissionType(AdmissionType.LABOR_DELIVERY);
        stay.setAcuityLevel(AcuityLevel.LEVEL_1_MINIMAL);
        stay.setAdmissionDateTime(admitted);
        stay.setChiefComplaint("synthetic");
        stay.setStatus(AdmissionStatus.ACTIVE);
        // H2's JSONB domain double-encodes the empty-array defaults (OrganisationIsolationJpaTest).
        stay.setSecondaryDiagnoses(null);
        stay.setCustomOrders(null);
        stay.setConsultingPhysicians(null);
        stay.setFollowUpAppointments(null);
        entities.persistAndFlush(stay);
    }

    private LaborEpisode episode(LaborStatus status, LocalDateTime transferredAt) {
        return entities.persistAndFlush(LaborEpisode.builder().patient(patient).hospital(sending).admittedAt(admitted)
            .status(status).transferredAt(transferredAt).transferHospital(transferredAt == null ? null : receiving).build());
    }
}
