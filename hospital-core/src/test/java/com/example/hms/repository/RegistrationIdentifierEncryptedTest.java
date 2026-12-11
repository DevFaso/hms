package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.payload.dto.PatientMultiHospitalSummaryDTO;
import com.example.hms.repository.support.TenantAwareJpaRepository;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.IdentifierEncryptionSwitch;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.index.IndexTestKeys;
import com.example.hms.security.index.PatientIndexReads;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The registration lookups that read a patient's name and e-mail address, with those columns stored
 * encrypted: the exact-identifier lookup finds the patient through the indexes and keeps only a whole
 * match, and the multi-hospital list shows and orders the decrypted names.
 */
@TenantScopedDataJpaTest
@Import(RegistrationIdentifierEncryptedTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Registration lookups with encrypted patient identifiers")
class RegistrationIdentifierEncryptedTest {

    @Autowired private PatientRepository patients;
    @Autowired private UserRepository users;
    @Autowired private HospitalRepository hospitals;
    @Autowired private PatientHospitalRegistrationRepository registrations;
    @Autowired private JdbcTemplate jdbc;

    private IndexedPatientFixture fixture;
    private EncryptionKeyRing fieldBefore;
    private EncryptionKeyRing indexBefore;
    private boolean switchBefore;
    private boolean completeBefore;

    private Hospital here;
    private Hospital elsewhere;
    private UUID awa;
    private UUID fatimata;
    private UUID zongo;

    @BeforeEach
    void setUp() {
        fieldBefore = EncryptionKeyHolder.getRing();
        indexBefore = BlindIndexKeyHolder.getRing();
        switchBefore = IdentifierEncryptionSwitch.isOn();
        completeBefore = PatientIndexReads.complete();
        EncryptionKeyHolder.setRingForTesting(IndexTestKeys.field());
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        IdentifierEncryptionSwitch.setForTesting(true);
        PatientIndexReads.setCompleteForTesting(false);
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        fixture = new IndexedPatientFixture(patients, users, hospitals, registrations, jdbc);
        here = fixture.hospital("Clinique fictive");
        elsewhere = fixture.hospital("Autre clinique fictive");
        awa = fixture.patient(here, "Awa", null, "Kaboré", "+22670001002", "Awa.Kabore@Exemple.test");
        fatimata = fixture.patient(here, "Fatimata", "Wendkouni", "N'Diaye", "+22675000002", null);
        zongo = fixture.patient(here, "Kinda", null, "Zongo", "+22675000004", null);
        alsoRegisteredAt(elsewhere, fatimata, 1);
        alsoRegisteredAt(elsewhere, zongo, 2);
    }

    @AfterEach
    void tearDown() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        fixture.cleanUp();
        HospitalContextHolder.clear();
        IdentifierEncryptionSwitch.setForTesting(switchBefore);
        EncryptionKeyHolder.setRingForTesting(fieldBefore);
        BlindIndexKeyHolder.setRingForTesting(indexBefore);
        PatientIndexReads.setCompleteForTesting(completeBefore);
    }

    private void alsoRegisteredAt(Hospital hospital, UUID patientId, int n) {
        Patient patient = patients.findById(patientId).orElseThrow();
        registrations.save(PatientHospitalRegistration.builder().patient(patient).hospital(hospital)
            .mrn(hospital.getCode() + "-X" + n).registrationDate(LocalDate.of(2026, 9, 2)).active(true).build());
    }

    private List<UUID> byIdentifier(Hospital hospital, String identifier) {
        return registrations.findActiveByHospitalIdAndIdentifier(hospital.getId(),
                identifier.trim().toLowerCase(Locale.ENGLISH))
            .stream().map(r -> r.getPatient().getId()).toList();
    }

    @Test
    @DisplayName("the columns are stored encrypted, and the indexes are what is read")
    void theColumnsAreEncrypted() {
        String stored = jdbc.queryForObject("SELECT first_name FROM clinical.patients WHERE id = ?", String.class, awa);
        assertThat(stored).isNotEqualTo("Awa");
        assertThat(PatientIndexReads.on()).isTrue();
    }

    @Test
    @DisplayName("the whole name, with or without the middle name, finds the patient in any letter case")
    void theWholeNameFindsThePatient() {
        assertThat(byIdentifier(here, "Awa Kaboré")).containsExactly(awa);
        assertThat(byIdentifier(here, "AWA KABORÉ")).containsExactly(awa);
        assertThat(byIdentifier(here, "Fatimata Wendkouni N'Diaye")).containsExactly(fatimata);
        assertThat(byIdentifier(here, "Fatimata N'Diaye")).containsExactly(fatimata);
    }

    @Test
    @DisplayName("the e-mail address, the record number and the account name find the patient")
    void theOtherIdentifiersFindThePatient() {
        assertThat(byIdentifier(here, "awa.kabore@exemple.test")).containsExactly(awa);
        assertThat(byIdentifier(here, fixture.mrn(awa, here))).containsExactly(awa);
        assertThat(byIdentifier(here, fixture.username(awa))).containsExactly(awa);
    }

    @Test
    @DisplayName("a part of a name is not an identifier: the indexes narrow, the decrypted values decide")
    void aPartOfANameIsNoMatch() {
        assertThat(byIdentifier(here, "Awa")).isEmpty();
        assertThat(byIdentifier(here, "Kab")).isEmpty();
        assertThat(byIdentifier(here, "Awa Kab")).isEmpty();
        assertThat(byIdentifier(here, "awa.kabore@exemple")).isEmpty();
    }

    @Test
    @DisplayName("the lookup stays inside the hospital")
    void theLookupStaysInsideTheHospital() {
        assertThat(byIdentifier(elsewhere, "Awa Kaboré")).isEmpty();
        assertThat(byIdentifier(elsewhere, "Kinda Zongo")).containsExactly(zongo);
    }

    @Test
    @DisplayName("the multi-hospital list shows the decrypted names, in name order")
    void theMultiHospitalListShowsDecryptedNamesInOrder() {
        List<PatientMultiHospitalSummaryDTO> rows = registrations.findPatientsRegisteredInMultipleHospitals().stream()
            .filter(row -> row.getPatientId().equals(fatimata) || row.getPatientId().equals(zongo))
            .toList();
        assertThat(rows).extracting(PatientMultiHospitalSummaryDTO::getPatientName).containsExactly(
            "Fatimata Wendkouni N'Diaye", "Fatimata Wendkouni N'Diaye", "Kinda Zongo", "Kinda Zongo");
        assertThat(rows).extracting(PatientMultiHospitalSummaryDTO::getHospitalName).containsExactly(
            elsewhere.getName(), here.getName(), elsewhere.getName(), here.getName());
        assertThat(rows).noneMatch(row -> row.getPatientId().equals(awa));
    }

    @Configuration
    @EnableJpaRepositories(basePackages = "com.example.hms.repository",
        repositoryBaseClass = TenantAwareJpaRepository.class)
    @EntityScan(basePackageClasses = Patient.class)
    static class JpaConfig {
    }
}
