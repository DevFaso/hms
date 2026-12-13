package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.User;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Made-up hospitals and registered patients for the patient search tests, committed for real (the name
 * search tokens are written at commit), and removed again by {@link #cleanUp()} so a cached test
 * database is left as it was found.
 */
public final class IndexedPatientFixture {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final PatientRepository patients;
    private final UserRepository users;
    private final HospitalRepository hospitals;
    private final PatientHospitalRegistrationRepository registrations;
    private final JdbcTemplate jdbc;
    private final List<UUID> patientIds = new ArrayList<>();
    private final List<UUID> userIds = new ArrayList<>();
    private final List<UUID> hospitalIds = new ArrayList<>();

    public IndexedPatientFixture(PatientRepository patients, UserRepository users, HospitalRepository hospitals,
                                 PatientHospitalRegistrationRepository registrations, JdbcTemplate jdbc) {
        this.patients = patients;
        this.users = users;
        this.hospitals = hospitals;
        this.registrations = registrations;
        this.jdbc = jdbc;
    }

    /** A committed hospital with a made-up code. */
    public Hospital hospital(String name) {
        // Digits after the one letter: a record number is built on the code, and the name box also
        // searches record numbers, so a code with letters in it would answer a search for those letters.
        String code = "S" + SEQUENCE.incrementAndGet() + "-"
            + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
        Hospital hospital = hospitals.save(Hospital.builder().name(name + " " + code).code(code).build());
        hospitalIds.add(hospital.getId());
        return hospital;
    }

    /** A committed patient born on 15 March 1990, registered (active) at the hospital. */
    public UUID patient(Hospital hospital, String firstName, String middleName, String lastName, String phone,
                        String email) {
        return patient(hospital, firstName, middleName, lastName, phone, email, LocalDate.of(1990, 3, 15));
    }

    /** A committed patient, registered (active) at the hospital. */
    public UUID patient(Hospital hospital, String firstName, String middleName, String lastName, String phone,
                        String email, LocalDate bornOn) {
        int n = SEQUENCE.incrementAndGet();
        String tag = "srch" + n + "-" + UUID.randomUUID().toString().substring(0, 8);
        User user = users.save(User.builder().username(tag).passwordHash("hashed-password")
            .email(tag + "@search.test").firstName("Compte").lastName("Fictif")
            .phoneNumber("+2264" + String.format("%07d", (n * 7919 + Math.abs(tag.hashCode())) % 10_000_000))
            .isActive(true).build());
        userIds.add(user.getId());
        Patient patient = patients.save(Patient.builder().firstName(firstName).middleName(middleName)
            .lastName(lastName).dateOfBirth(bornOn).gender("F").country("Burkina Faso")
            .phoneNumberPrimary(phone).email(email).user(user).hospitalId(hospital.getId()).build());
        patientIds.add(patient.getId());
        registrations.save(PatientHospitalRegistration.builder().patient(patient).hospital(hospital)
            .mrn(mrnOf(hospital, n)).registrationDate(LocalDate.of(2026, 9, 1)).active(true).build());
        return patient.getId();
    }

    /** The record number the fixture gives the n-th patient at a hospital. */
    public static String mrnOf(Hospital hospital, int n) {
        return hospital.getCode() + "-" + String.format("%05d", n);
    }

    /** The record number of a patient at a hospital, as the entity reads it (decrypted when stored encrypted). */
    public String mrn(UUID patientId, Hospital hospital) {
        return registrations.findByPatientIdAndHospitalId(patientId, hospital.getId()).orElseThrow().getMrn();
    }

    /** The record number column of a patient at a hospital, exactly as stored. */
    public String storedMrn(UUID patientId, Hospital hospital) {
        return jdbc.queryForObject("SELECT mrn FROM clinical.patient_hospital_registrations"
            + " WHERE patient_id = ? AND hospital_id = ?", String.class, patientId, hospital.getId());
    }

    /** The username of the made-up account behind a patient. */
    public String username(UUID patientId) {
        return jdbc.queryForObject("SELECT u.username FROM \"security\".users u JOIN clinical.patients p"
            + " ON p.user_id = u.id WHERE p.id = ?", String.class, patientId);
    }

    public void cleanUp() {
        for (UUID id : patientIds) {
            jdbc.update("DELETE FROM clinical.patient_search_tokens WHERE patient_id = ?", id);
            jdbc.update("DELETE FROM clinical.patient_hospital_registrations WHERE patient_id = ?", id);
            jdbc.update("DELETE FROM clinical.patients WHERE id = ?", id);
        }
        for (UUID id : userIds) {
            jdbc.update("DELETE FROM \"security\".users WHERE id = ?", id);
        }
        for (UUID id : hospitalIds) {
            jdbc.update("DELETE FROM hospital.hospitals WHERE id = ?", id);
        }
        patientIds.clear();
        userIds.clear();
        hospitalIds.clear();
    }
}
