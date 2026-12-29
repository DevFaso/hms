package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D1181 class (round 22): a weight, a height, a glucose or a pain score
 * recorded alone restarted the nurse's 4-hour vitals round, exactly as a mood
 * note restarted the postpartum 15-minute clock. The round's clock runs from
 * the latest OBSERVATION SET, on the real query.
 */
@DataJpaTest
@ActiveProfiles("test")
class PatientVitalSignObservationSetQueryTest {

    @Autowired private PatientVitalSignRepository repository;
    @Autowired private TestEntityManager entityManager;

    private Hospital hospital;
    private Patient patient;

    @BeforeEach
    void setUp() {
        String n = suffix();
        hospital = entityManager.persistAndFlush(Hospital.builder()
            .name("Vitals " + n).code("VS" + n).address("1 Main St").phoneNumber("555" + n).build());
        User user = entityManager.persistAndFlush(User.builder()
            .username("vs" + n).email("vs" + n + "@example.test").passwordHash("x")
            .phoneNumber("7" + Math.abs(n.hashCode())).isActive(true).build());
        patient = entityManager.persistAndFlush(Patient.builder()
            .firstName("Test").lastName("Patient").dateOfBirth(LocalDate.now().minusYears(30))
            .gender("FEMALE").phoneNumberPrimary("6" + Math.abs(n.hashCode())).email("p" + n + "@example.test")
            .hospitalId(hospital.getId()).user(user).build());
    }

    @Test
    void aMeasurementAloneIsNotTheLatestObservationSet() {
        LocalDateTime t = LocalDateTime.of(2026, 11, 1, 8, 0);
        PatientVitalSign round = row(t, v -> v.setHeartRateBpm(88));
        row(t.plusHours(3), v -> v.setWeightKg(72.0));
        row(t.plusHours(3).plusMinutes(5), v -> v.setHeightCm(175.0));
        row(t.plusHours(3).plusMinutes(10), v -> v.setPainScore(0));
        row(t.plusHours(3).plusMinutes(15), v -> v.setBloodGlucoseMgDl(110));
        row(t.plusHours(3).plusMinutes(20), v -> v.setOnOxygen(Boolean.FALSE));
        entityManager.flush();

        assertThat(repository.findLatestObservationSet(patient.getId(), hospital.getId()))
            .get().extracting(PatientVitalSign::getId).isEqualTo(round.getId());
        assertThat(repository.findFirstByPatient_IdAndHospital_IdOrderByRecordedAtDesc(patient.getId(), hospital.getId()))
            .get().extracting(PatientVitalSign::getId).isNotEqualTo(round.getId());
    }

    @Test
    void aSetWhoseTimeIsUncertainIsNotTheLatestObservationSetAndStaysInTheRecord() {
        LocalDateTime t = LocalDateTime.of(2026, 11, 1, 8, 0);
        PatientVitalSign round = row(t, v -> v.setHeartRateBpm(88));
        PatientVitalSign uncertain = row(t.plusHours(3), v -> {
            v.setHeartRateBpm(90);
            v.setTimeUncertain(true);
        });
        entityManager.flush();

        // The round's clock, for one patient and for a ward, runs from the last set whose time is known.
        assertThat(repository.findLatestObservationSet(patient.getId(), hospital.getId()))
            .get().extracting(PatientVitalSign::getId).isEqualTo(round.getId());
        assertThat(repository.findLatestObservationSets(hospital.getId(), java.util.List.of(patient.getId())))
            .extracting(PatientVitalSign::getId).containsExactly(round.getId());
        // Neither is it "the latest vital signs" of a screen, for one patient or for a list of them.
        assertThat(repository.findFirstByPatient_IdAndHospital_IdOrderByRecordedAtDesc(patient.getId(), hospital.getId()))
            .get().extracting(PatientVitalSign::getId).isEqualTo(round.getId());
        assertThat(repository.findFirstByPatient_IdOrderByRecordedAtDesc(patient.getId()))
            .get().extracting(PatientVitalSign::getId).isEqualTo(round.getId());
        assertThat(repository.findLatestAtHospital(hospital.getId(), java.util.List.of(patient.getId())))
            .extracting(PatientVitalSign::getId).containsExactly(round.getId());
        // Nor a set a rule decides on, or the set of a visit's summary.
        org.springframework.data.domain.Pageable all = org.springframework.data.domain.PageRequest.of(0, 10);
        assertThat(repository.findTimeKnownWithinRange(patient.getId(), hospital.getId(), t.minusHours(1), null, all))
            .extracting(PatientVitalSign::getId).containsExactly(round.getId());
        assertThat(repository.findObservationSetsWithinRange(patient.getId(), hospital.getId(), t.minusHours(1),
            t.plusHours(4), all)).extracting(PatientVitalSign::getId).containsExactly(round.getId());
        // The reading itself stays in the record, first in its history.
        assertThat(repository.findByPatient_IdAndHospital_IdInOrderByRecordedAtDesc(patient.getId(),
            java.util.List.of(hospital.getId()), all))
            .extracting(PatientVitalSign::getId).containsExactly(uncertain.getId(), round.getId());
        assertThat(repository.findWithinRange(patient.getId(), hospital.getId(), t.minusHours(1), null, all))
            .extracting(PatientVitalSign::getId).containsExactly(uncertain.getId(), round.getId());
    }

    @Test
    void aWeightWhoseTimeIsUncertainIsNeverTheLatestWeight() {
        LocalDateTime t = LocalDateTime.of(2026, 11, 1, 8, 0);
        PatientVitalSign weighed = row(t, v -> v.setWeightKg(12.0));
        row(t.plusHours(3), v -> {
            v.setWeightKg(21.0);
            v.setTimeUncertain(true);
        });
        entityManager.flush();

        // The three reads a dose check, the safety header and the prescription sheet take the weight from.
        assertThat(repository.findFirstByPatient_IdAndHospital_IdAndWeightKgIsNotNullOrderByRecordedAtDesc(
            patient.getId(), hospital.getId())).get().extracting(PatientVitalSign::getId).isEqualTo(weighed.getId());
        assertThat(repository.findFirstByPatient_IdAndWeightKgIsNotNullOrderByRecordedAtDesc(patient.getId()))
            .get().extracting(PatientVitalSign::getId).isEqualTo(weighed.getId());
        assertThat(repository.findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullOrderByRecordedAtDesc(
            patient.getId(), java.util.List.of(hospital.getId()), org.springframework.data.domain.PageRequest.of(0, 5)))
            .extracting(PatientVitalSign::getId).containsExactly(weighed.getId());
        // The growth curve keeps every weighing.
        assertThat(repository.findGrowthSeries(patient.getId(), hospital.getId())).hasSize(2);
    }

    @Test
    void aPatientWithOnlyASetOfUncertainTimeHasNoObservationSet() {
        row(LocalDateTime.of(2026, 11, 1, 8, 0), v -> {
            v.setHeartRateBpm(90);
            v.setTimeUncertain(true);
        });
        entityManager.flush();

        assertThat(repository.findLatestObservationSet(patient.getId(), hospital.getId())).isEmpty();
        assertThat(repository.findLatestObservationSets(hospital.getId(), java.util.List.of(patient.getId()))).isEmpty();
    }

    @Test
    void eachRoundReadingAloneMakesAnObservationSet() {
        LocalDateTime t = LocalDateTime.of(2026, 11, 1, 8, 0);
        java.util.List<java.util.function.Consumer<PatientVitalSign>> readings = java.util.List.of(
            v -> v.setTemperatureCelsius(37.1), v -> v.setHeartRateBpm(80), v -> v.setRespiratoryRateBpm(16),
            v -> v.setSystolicBpMmHg(120), v -> v.setDiastolicBpMmHg(80), v -> v.setSpo2Percent(98),
            v -> v.setConsciousnessLevel(com.example.hms.enums.ConsciousnessLevel.values()[0]));
        for (int i = 0; i < readings.size(); i++) {
            PatientVitalSign set = row(t.plusMinutes(i), readings.get(i));
            entityManager.flush();
            assertThat(repository.findLatestObservationSet(patient.getId(), hospital.getId()))
                .as("reading %d", i).get().extracting(PatientVitalSign::getId).isEqualTo(set.getId());
        }
    }

    @Test
    void avsFindsLatestSetBehindMoreThanTwentyIsolatedMeasurements() {
        LocalDateTime from = LocalDateTime.of(2026, 11, 1, 8, 0);
        LocalDateTime to = from.plusHours(2);
        row(from.minusMinutes(1), v -> v.setTemperatureCelsius(39.0));
        row(from.plusMinutes(1), v -> v.setHeartRateBpm(80));
        PatientVitalSign latestSet = row(from.plusMinutes(2), v -> v.setHeartRateBpm(88));
        for (int i = 0; i < 25; i++) {
            row(from.plusMinutes(3 + i), v -> v.setBloodGlucoseMgDl(110));
        }
        row(to.plusMinutes(1), v -> v.setHeartRateBpm(120));
        Hospital elsewhere = entityManager.persistAndFlush(Hospital.builder()
            .name("Elsewhere").code("VS" + suffix()).address("1 Main St").phoneNumber("5550100").build());
        PatientVitalSign foreign = row(from.plusHours(1), v -> v.setHeartRateBpm(130));
        foreign.setHospital(elsewhere);
        entityManager.flush();

        assertThat(repository.findObservationSetsWithinRange(patient.getId(), hospital.getId(), from, to,
            org.springframework.data.domain.PageRequest.of(0, 1)))
            .extracting(PatientVitalSign::getId).containsExactly(latestSet.getId());
    }

    private PatientVitalSign row(LocalDateTime at, java.util.function.Consumer<PatientVitalSign> reading) {
        PatientVitalSign v = PatientVitalSign.builder().patient(patient).hospital(hospital).recordedAt(at).build();
        reading.accept(v);
        return entityManager.persist(v);
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }
}
