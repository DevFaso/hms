package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.User;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R117-P-01: the platform's patients-per-hospital figure is the hospital's own list
 * ({@link PatientRepository#findByHospitalId}). It counted {@code Patient.hospitalId}, the first hospital a
 * patient was registered at, so a patient of three hospitals was missing from two of them.
 */
@TenantScopedDataJpaTest
class PatientCountPerHospitalTest {

    @Autowired PatientRepository patients;
    @Autowired HospitalRepository hospitals;
    @Autowired UserRepository users;
    @Autowired PatientHospitalRegistrationRepository registrations;

    private final String tag = UUID.randomUUID().toString().substring(0, 8);

    @AfterEach
    void clearScope() {
        HospitalContextHolder.clear();
    }

    @Test
    @DisplayName("a patient counts at every hospital with an active registration, and nowhere else")
    void countsActiveRegistrationsNotTheFirstHospital() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        Hospital first = hospital("A");
        Hospital second = hospital("B");
        Hospital left = hospital("C");
        Patient shared = patient("1", first);
        register(shared, first, true);
        register(shared, second, true);
        register(shared, left, false);
        register(patient("2", first), first, true);
        registrations.flush();

        for (Hospital hospital : List.of(first, second, left)) {
            assertThat(counted(hospital)).as(hospital.getName())
                .isEqualTo(patients.findByHospitalId(hospital.getId()).size());
        }
        assertThat(counted(first)).isEqualTo(2);
        assertThat(counted(second)).isEqualTo(1);
        assertThat(counted(left)).isZero();
    }

    private long counted(Hospital hospital) {
        // The same hospital asked for alone (the analytics of one hospital) answers the same count, and no other row.
        assertThat(patients.countPerHospital(hospital.getId()))
            .allSatisfy(row -> assertThat(row.getOwnerId()).isEqualTo(hospital.getId()));
        assertThat(patients.countPerHospital(hospital.getId()).stream()
            .mapToLong(PlatformCountRows.IdCount::getTotal).sum())
            .isEqualTo(patients.countForAnalytics(hospital.getId()));
        return patients.countPerHospital(null).stream()
            .filter(row -> hospital.getId().equals(row.getOwnerId()))
            .mapToLong(PlatformCountRows.IdCount::getTotal).sum();
    }

    private Hospital hospital(String name) {
        return hospitals.save(Hospital.builder().name("Synthetic " + name).code("P" + name + "-" + tag).build());
    }

    private Patient patient(String number, Hospital firstHospital) {
        User user = users.save(User.builder().username("count-" + number + tag).email(number + tag + "@example.invalid")
            .passwordHash("synthetic-no-login").firstName("Synthetic").lastName("Patient").isActive(true).build());
        return patients.save(Patient.builder().firstName("Synthetic").lastName("Patient")
            .dateOfBirth(LocalDate.of(1990, 1, 1))
            .phoneNumberPrimary("+2260" + number + String.format("%06d", Math.floorMod(tag.hashCode(), 1_000_000)))
            .user(user).hospitalId(firstHospital.getId()).build());
    }

    private void register(Patient patient, Hospital hospital, boolean active) {
        patient.getHospitalRegistrations().add(registrations.save(PatientHospitalRegistration.builder()
            .patient(patient).hospital(hospital).mrn(UUID.randomUUID().toString())
            .registrationDate(LocalDate.now()).active(active).build()));
    }
}
