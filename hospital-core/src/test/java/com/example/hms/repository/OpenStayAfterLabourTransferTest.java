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
import com.example.hms.service.support.OpenStayRule;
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

        assertThat(OpenStayRule.refusal(admissions, patient.getId(), sending.getId()))
            .contains(OpenStayRule.Refusal.OPEN_HERE);
        assertThat(OpenStayRule.refusal(admissions, patient.getId(), receiving.getId())).isEmpty();
        assertThat(OpenStayRule.refusal(admissions, patient.getId(), hospital("T").getId()))
            .contains(OpenStayRule.Refusal.OPEN_ELSEWHERE);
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
        assertThat(leftAt(sending)).as("in no labour").isEmpty();
        LaborEpisode episode = episode(LaborStatus.ACTIVE, null);
        assertThat(leftAt(sending)).as("in labour there").isEmpty();

        episode.setStatus(LaborStatus.TRANSFERRED_OUT);
        episode.setTransferredAt(admitted.plusHours(2));
        episode.setTransferHospital(receiving);
        entities.flush();

        assertThat(leftAt(sending)).singleElement().satisfies(row -> {
            assertThat(row.patientId()).isEqualTo(patient.getId());
            assertThat(row.destinationHospitalName()).isEqualTo(receiving.getName());
            assertThat(row.leftAt()).isCloseTo(admitted.plusHours(2), org.assertj.core.api.Assertions.within(1, java.time.temporal.ChronoUnit.MILLIS));
            assertThat(row.handedOver()).isTrue();
            assertThat(row.bedHeld()).as("admitted without a bed").isFalse();
        });
        assertThat(leftAt(receiving)).as("the receiving hospital has none").isEmpty();
        assertThat(OpenStayRule.leftInLabourAt(admissions, sending.getId(), UUID.randomUUID())).as("another patient").isEmpty();

        episode.setStatus(LaborStatus.LEFT_WITHOUT_HANDOVER);
        entities.flush();
        assertThat(leftAt(sending)).singleElement().satisfies(row -> assertThat(row.handedOver()).isFalse());

        // Review of #1800: the bed sentence is only said of a stay that holds one.
        entities.getEntityManager().createQuery("UPDATE Admission a SET a.roomBed = '12-B' WHERE a.patient.id = :p")
            .setParameter("p", patient.getId()).executeUpdate();
        assertThat(leftAt(sending)).singleElement().satisfies(row -> assertThat(row.bedHeld()).isTrue());

        episode.setTransferredAt(admitted.minusDays(400));
        entities.flush();
        assertThat(leftAt(sending)).as("a transfer before this stay").isEmpty();
    }

    /** Review of #1800: the chain table, through the entities. The same table runs on PostgreSQL. */
    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.MethodSource("com.example.hms.repository.LabourChainTable#cases")
    void whereTheLabourIsNowDecidesBothAnswers(LabourChainTable.Case scenario) {
        Patient woman = entities.persist(Patient.builder().firstName("Synthetic").lastName("Chain")
            .dateOfBirth(LocalDate.of(1990, 1, 1)).phoneNumberPrimary("chain-" + tag).user(user("chain"))
            .hospitalId(sending.getId()).active(true).build());
        java.util.Map<UUID, Hospital> hospitals = new java.util.HashMap<>();
        LabourChainTable.World world = new LabourChainTable.World() {
            @Override
            public UUID hospital(String name) {
                Hospital created = OpenStayAfterLabourTransferTest.this.hospital("T" + name);
                hospitals.put(created.getId(), created);
                return created.getId();
            }

            @Override
            public void stay(UUID hospital, LocalDateTime admittedAt) {
                OpenStayAfterLabourTransferTest.this.stay(woman, hospitals.get(hospital), admittedAt);
            }

            @Override
            public UUID episode(UUID hospital, LaborStatus status, LocalDateTime admittedAt, LocalDateTime leftAt,
                                UUID handedTo, UUID continues) {
                return entities.persistAndFlush(LaborEpisode.builder().patient(woman).hospital(hospitals.get(hospital))
                    .admittedAt(admittedAt).status(status).transferredAt(leftAt)
                    .transferHospital(handedTo == null ? null : hospitals.get(handedTo))
                    .transferredFrom(continues == null ? null : entities.find(LaborEpisode.class, continues))
                    .build()).getId();
            }
        };
        LabourChainTable.check(scenario, world, admissions, woman.getId());
    }

    private List<com.example.hms.payload.dto.StayLeftInLabourDTO> leftAt(Hospital hospital) {
        return OpenStayRule.leftInLabourAt(admissions, hospital.getId(), patient.getId());
    }

    private boolean blockedAt(Hospital hospital) {
        return OpenStayRule.refusal(admissions, patient.getId(), hospital.getId()).isPresent();
    }

    private Hospital hospital(String name) {
        return entities.persist(Hospital.builder().name("Synthetic " + name).code(name + "-" + tag).build());
    }

    private User user(String name) {
        return entities.persist(User.builder().username(name + "-" + tag).passwordHash("synthetic-no-login")
            .email(name + "-" + tag + "@example.invalid").firstName("Synthetic").lastName(name).build());
    }

    private void stay(Hospital hospital) {
        stay(patient, hospital, admitted);
    }

    private void stay(Patient patient, Hospital hospital, LocalDateTime admitted) {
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
