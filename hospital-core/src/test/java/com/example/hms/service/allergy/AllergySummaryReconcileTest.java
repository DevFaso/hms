package com.example.hms.service.allergy;

import com.example.hms.enums.AllergyVerificationStatus;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientAllergy;
import com.example.hms.model.User;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientAllergyRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r117 (review of #1833): the pass against a real schema, each patient in its own
 * {@code REQUIRES_NEW} transaction, as on a real start. The H2 database may be shared with other
 * test classes, so every assertion is about this test's own patients.
 */
@DataJpaTest
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({AllergySummaryReconcile.class, AllergySummaryReconcileWorker.class, PatientAllergySummarySync.class,
    LegacyAllergyImportLedger.class})
@DisplayName("r117: a stored allergy summary that names a row which no longer counts is rewritten once")
class AllergySummaryReconcileTest {

    @Autowired private AllergySummaryReconcile reconcile;
    @Autowired private AllergySummaryReconcileWorker worker;
    @Autowired private PatientRepository patientRepository;
    @Autowired private PatientAllergyRepository allergyRepository;
    @Autowired private HospitalRepository hospitalRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private LegacyAllergyImportLedger ledger;

    private com.example.hms.security.crypto.EncryptionKeyRing ringBefore;

    /** The summary column is encrypted at rest; this slice starts no key bean, so the test key is installed. */
    @org.junit.jupiter.api.BeforeEach
    void installTheFieldKey() {
        ringBefore = com.example.hms.security.EncryptionKeyHolder.getRing();
        com.example.hms.security.EncryptionKeyHolder.setRingForTesting(com.example.hms.security.index.IndexTestKeys.field());
    }

    @org.junit.jupiter.api.AfterEach
    void restoreTheFieldKey() {
        com.example.hms.security.EncryptionKeyHolder.setRingForTesting(ringBefore);
    }

    @Test
    @DisplayName("the summary naming a refuted row is rewritten from the rows; a second pass writes nothing")
    void aSummaryNamingARefutedRowIsRewrittenOnce() {
        Hospital hospital = hospital();
        Patient patient = patient(hospital, "Latex, Penicillin");
        allergy(patient, hospital, "Penicillin", true, AllergyVerificationStatus.REFUTED);
        allergy(patient, hospital, "Latex", true, AllergyVerificationStatus.CONFIRMED);
        Patient onlyRefuted = patient(hospital, "Sesame");
        allergy(onlyRefuted, hospital, "Sesame", true, AllergyVerificationStatus.ENTERED_IN_ERROR);

        assertThat(candidates()).contains(patient.getId(), onlyRefuted.getId());
        assertThat(worker.reconcileOne(patient.getId())).isEqualTo(AllergySummaryReconcileWorker.Outcome.REWRITTEN);
        reconcile.pass();

        assertThat(storedSummary(patient)).isEqualTo("Latex");
        assertThat(storedSummary(onlyRefuted)).isNull();

        long versionBefore = version(patient);
        assertThat(worker.reconcileOne(patient.getId())).isEqualTo(AllergySummaryReconcileWorker.Outcome.IN_SYNC);
        assertThat(worker.reconcileOne(onlyRefuted.getId())).isEqualTo(AllergySummaryReconcileWorker.Outcome.IN_SYNC);
        reconcile.pass();
        assertThat(storedSummary(patient)).isEqualTo("Latex");
        assertThat(version(patient)).as("the second pass did not write the patient").isEqualTo(versionBefore);
    }

    @Test
    @DisplayName("a patient with no allergy row keeps the registration's text, and is never a candidate")
    void legacyOnlyTextIsLeftAlone() {
        Hospital hospital = hospital();
        Patient legacyOnly = patient(hospital, "Aucune allergie connue");
        Patient currentRows = patient(hospital, "Latex");
        allergy(currentRows, hospital, "Latex", true, AllergyVerificationStatus.CONFIRMED);

        assertThat(candidates()).doesNotContain(legacyOnly.getId(), currentRows.getId());
        reconcile.pass();
        assertThat(worker.reconcileOne(legacyOnly.getId())).isEqualTo(AllergySummaryReconcileWorker.Outcome.NO_ROWS);
        assertThat(worker.reconcileOne(UUID.randomUUID())).isEqualTo(AllergySummaryReconcileWorker.Outcome.MISSING);

        assertThat(storedSummary(legacyOnly)).isEqualTo("Aucune allergie connue");
        assertThat(storedSummary(currentRows)).isEqualTo("Latex");
    }

    @Test
    @DisplayName("free text the legacy import has not processed yet is not replaced, whichever pass runs first")
    void textNotImportedYetIsLeftForTheImport() {
        Hospital hospital = hospital();
        Patient waiting = patient(hospital, "Arachide, Penicillin");
        jdbc.update("DELETE FROM clinical.patient_allergy_legacy_imports WHERE patient_id = ?", waiting.getId());
        allergy(waiting, hospital, "Penicillin", true, AllergyVerificationStatus.REFUTED);

        assertThat(candidates()).doesNotContain(waiting.getId());
        reconcile.pass();
        assertThat(worker.reconcileOne(waiting.getId()))
            .isEqualTo(AllergySummaryReconcileWorker.Outcome.NOT_IMPORTED_YET);
        assertThat(storedSummary(waiting)).isEqualTo("Arachide, Penicillin");

        // Once the import has processed the patient, the text is a summary and is reconciled.
        ledger.markDone(waiting.getId(), LegacyAllergyTextBackfillWorker.Outcome.NOTHING_NEW, 0);
        assertThat(candidates()).contains(waiting.getId());
        reconcile.pass();
        assertThat(storedSummary(waiting)).isNull();
    }

    private List<UUID> candidates() {
        return jdbc.query(AllergySummaryReconcile.CANDIDATES_SQL, (rs, i) -> rs.getObject(1, UUID.class));
    }

    private String storedSummary(Patient patient) {
        return patientRepository.findByIdUnscoped(patient.getId()).orElseThrow().getAllergies();
    }

    private long version(Patient patient) {
        return jdbc.queryForObject("SELECT updated_at FROM clinical.patients WHERE id = ?",
            java.sql.Timestamp.class, patient.getId()).getTime();
    }

    private Hospital hospital() {
        String n = suffix();
        return hospitalRepository.save(Hospital.builder()
            .name("Summary " + n).code("SU" + n).address("1 Main St").phoneNumber("555" + n).build());
    }

    private Patient patient(Hospital hospital, String storedText) {
        String n = suffix();
        User user = userRepository.save(User.builder()
            .username("sum" + n).email("sum" + n + "@example.test").passwordHash("x")
            .phoneNumber("7" + Math.abs(n.hashCode())).isActive(true).build());
        Patient saved = patientRepository.save(Patient.builder()
            .firstName("Summary").lastName("Patient").dateOfBirth(LocalDate.now().minusYears(30))
            .gender("FEMALE").phoneNumberPrimary("6" + Math.abs(n.hashCode())).email("sp" + n + "@example.test")
            .hospitalId(hospital.getId()).user(user).build());
        // The summary as an earlier allergy write left it, written straight to the column,
        // for a patient the legacy import has already processed.
        jdbc.update("UPDATE clinical.patients SET allergies = ? WHERE id = ?", storedText, saved.getId());
        ledger.markDone(saved.getId(), LegacyAllergyTextBackfillWorker.Outcome.ALREADY_DONE, 0);
        return saved;
    }

    private void allergy(Patient patient, Hospital hospital, String display, boolean active,
                         AllergyVerificationStatus status) {
        allergyRepository.save(PatientAllergy.builder()
            .patient(patient).hospital(hospital).allergenDisplay(display)
            .verificationStatus(status).active(active).build());
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }
}
