package com.example.hms.security.index;

import com.example.hms.model.Patient;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The write path, with real commits: a patient saved through the repository carries its index entries
 * and its name search tokens when an index key is configured, and nothing at all when none is.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(EncryptionKeyHolder.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Patient identifier indexes are written with the patient, in its transaction")
class PatientIdentifierIndexDualWriteTest {

    @Autowired private PatientRepository patients;
    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    private PatientIndexFixture fixture;
    private EncryptionKeyRing before;

    @BeforeEach
    void setUp() {
        before = BlindIndexKeyHolder.getRing();
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        fixture = new PatientIndexFixture(patients, users, jdbc);
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp();
        BlindIndexKeyHolder.setRingForTesting(before);
    }

    /** Loads the patient, changes it and commits, as a service method does. */
    private void change(UUID id, Consumer<Patient> edit) {
        new TransactionTemplate(transactionManager).executeWithoutResult(
            status -> edit.accept(patients.findById(id).orElseThrow()));
    }

    @Test
    @DisplayName("with no index key, creating and updating a patient writes no entry and no token")
    void nothingWithoutAKey() {
        BlindIndexKeyHolder.setRingForTesting(null);

        UUID id = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.dw1@example.org");
        change(id, patient -> patient.setLastName("Sawadogo"));

        assertThat(fixture.columns(id).values()).containsOnlyNulls();
        assertThat(fixture.tokens(id)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT last_name FROM clinical.patients WHERE id = ?", String.class, id))
            .isEqualTo("Sawadogo");
    }

    @Test
    @DisplayName("a created patient carries every entry and its tokens, under the active key")
    void createdPatientIsIndexed() {
        UUID id = fixture.patient("Awa", "Mariam", "Kaboré", "+226 70 00 10 02", "Awa.DW2@Example.org");

        Map<String, Object> columns = fixture.columns(id);
        assertThat(columns).containsEntry("search_index_key_id", "legacy");
        assertThat(columns).containsEntry("email_bidx", BlindIndex.of(Label.PATIENT_EMAIL, "awa.dw2@example.org"));
        assertThat(columns).containsEntry("phone_primary_e164_bidx", BlindIndex.of(Label.PATIENT_PHONE_E164, "22670001002"));
        assertThat(columns).containsEntry("phone_primary_sub8_bidx", BlindIndex.of(Label.PATIENT_PHONE_SUB8, "70001002"));
        assertThat(columns.get("phone_secondary_e164_bidx")).isNull();
        assertThat(columns.get("phone_secondary_sub8_bidx")).isNull();
        assertThat(columns).containsEntry("family_key_bidx", BlindIndex.of(Label.PATIENT_FAMILY_KEY, "kabore"));
        assertThat(fixture.tokens(id)).isEqualTo(PatientIndexFixture.expectedTokens("legacy", "awa", "mariam", "kabore"))
            .hasSize(2 + 5 + 5);
    }

    @Test
    @DisplayName("a changed name replaces the tokens and the family entry; a changed phone or e-mail, its entry")
    void updatesFollowTheValues() {
        UUID id = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.dw3@example.org");

        change(id, patient -> {
            patient.setLastName("Ki-Zerbo");
            patient.setPhoneNumberPrimary("+22676111213");
            patient.setPhoneNumberSecondary("76 00 00 01");
            patient.setEmail("awa.autre@example.org");
        });

        Map<String, Object> columns = fixture.columns(id);
        assertThat(columns).containsEntry("family_key_bidx", BlindIndex.of(Label.PATIENT_FAMILY_KEY, "Ki Zerbo"));
        assertThat(columns).containsEntry("phone_primary_e164_bidx", BlindIndex.of(Label.PATIENT_PHONE_E164, "76111213"));
        assertThat(columns).containsEntry("phone_secondary_e164_bidx", BlindIndex.of(Label.PATIENT_PHONE_E164, "+22676000001"));
        assertThat(columns).containsEntry("phone_secondary_sub8_bidx", BlindIndex.of(Label.PATIENT_PHONE_SUB8, "76000001"));
        assertThat(columns).containsEntry("email_bidx", BlindIndex.of(Label.PATIENT_EMAIL, "awa.autre@example.org"));
        assertThat(fixture.tokens(id)).isEqualTo(PatientIndexFixture.expectedTokens("legacy", "awa", null, "ki zerbo"));
    }

    @Test
    @DisplayName("an update that changes no name does not rewrite the tokens")
    void tokensAreRewrittenOnlyWhenANameChanges() {
        UUID id = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.dw4@example.org");
        Set<String> written = fixture.tokens(id);
        // A marker: were the tokens rewritten, this row would be gone and the removed one back.
        jdbc.update("UPDATE clinical.patient_search_tokens SET key_id = 'marker' WHERE patient_id = ? AND kind = 0", id);

        change(id, patient -> patient.setCity("Bobo-Dioulasso"));

        assertThat(fixture.tokens(id)).isNotEqualTo(written).anyMatch(token -> token.endsWith(":marker"));
        assertThat(fixture.columns(id).get("search_index_key_id")).isEqualTo("legacy");
    }

    @Test
    @DisplayName("after an index-key rotation, the next write of a patient moves its entries and tokens to the new key")
    void aWriteAfterRotationMovesTheRowToTheActiveKey() {
        UUID id = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.dw5@example.org");
        Object underOldKey = fixture.columns(id).get("email_bidx");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());

        change(id, patient -> patient.setCity("Koudougou"));

        Map<String, Object> columns = fixture.columns(id);
        assertThat(columns).containsEntry("search_index_key_id", "k2");
        assertThat((String) columns.get("email_bidx")).startsWith("k2.").isNotEqualTo(underOldKey);
        assertThat(fixture.tokens(id)).isEqualTo(PatientIndexFixture.expectedTokens("k2", "awa", null, "kabore"));
    }

    @Test
    @DisplayName("with the index key gone, the next write of an indexed patient clears its entries and tokens")
    void keyRemovedClearsOnTheNextWrite() {
        UUID id = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.dw6@example.org");
        assertThat(fixture.tokens(id)).isNotEmpty();
        BlindIndexKeyHolder.setRingForTesting(null);

        change(id, patient -> patient.setLastName("Sawadogo"));

        assertThat(fixture.columns(id).values()).containsOnlyNulls();
        assertThat(fixture.tokens(id)).isEmpty();
    }

    @Test
    @DisplayName("two transactions that change different parts of one name leave entries of the name the row holds")
    void concurrentNameEditsLeaveTheIndexOfTheCommittedName() {
        UUID id = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.dw9@example.org");
        TransactionTemplate outer = new TransactionTemplate(transactionManager);
        TransactionTemplate inner = new TransactionTemplate(transactionManager);
        inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        // The first desk reads the patient; while it works, a second desk changes the first name and
        // commits; then the first desk changes the family name, knowing nothing of the other change.
        outer.executeWithoutResult(status -> {
            Patient stale = patients.findById(id).orElseThrow();
            inner.executeWithoutResult(other -> patients.findById(id).orElseThrow().setFirstName("Aminata"));
            stale.setLastName("Sawadogo");
        });

        assertThat(jdbc.queryForMap("SELECT first_name, last_name FROM clinical.patients WHERE id = ?", id))
            .as("each update wrote only the column it changed").containsEntry("FIRST_NAME", "Aminata")
            .containsEntry("LAST_NAME", "Sawadogo");
        Map<String, Object> columns = fixture.columns(id);
        assertThat(columns).containsEntry("name_bidx", PatientSearchIndex.nameEntry("Aminata", null, "Sawadogo"));
        assertThat(columns).containsEntry("family_key_bidx", BlindIndex.of(Label.PATIENT_FAMILY_KEY, "sawadogo"));
        assertThat(fixture.tokens(id))
            .isEqualTo(PatientIndexFixture.expectedTokens("legacy", "aminata", null, "sawadogo"));
    }

    @Test
    @DisplayName("a transaction that rolls back leaves neither the patient's change nor new tokens")
    void rollbackLeavesNothing() {
        UUID id = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.dw7@example.org");
        Set<String> written = fixture.tokens(id);
        Map<String, Object> columns = fixture.columns(id);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Patient patient = patients.findById(id).orElseThrow();
            patient.setLastName("Sawadogo");
            patients.saveAndFlush(patient);
            status.setRollbackOnly();
        });

        assertThat(fixture.tokens(id)).isEqualTo(written);
        assertThat(fixture.columns(id)).isEqualTo(columns);
    }

    @Test
    @DisplayName("a patient created and removed in one transaction leaves no token behind")
    void createdAndRemovedInOneTransaction() {
        UUID id = fixture.patient("Issa", null, "Zongo", "+22670001003", "issa.dw8@example.org");
        fixture.cleanUp();
        UUID[] second = new UUID[1];

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            com.example.hms.model.User user = users.save(com.example.hms.model.User.builder()
                .username("idx-gone-" + UUID.randomUUID()).passwordHash("hashed-password")
                .email(UUID.randomUUID() + "@index.test").firstName("Compte").lastName("Fictif")
                .phoneNumber("+22659990001").isActive(true).build());
            Patient patient = patients.saveAndFlush(Patient.builder().firstName("Issa").lastName("Zongo")
                .dateOfBirth(java.time.LocalDate.of(1988, 1, 1)).phoneNumberPrimary("+22670001003").user(user).build());
            second[0] = patient.getId();
            patients.delete(patient);
            patients.flush();
            users.delete(user);
        });

        assertThat(id).isNotEqualTo(second[0]);
        assertThat(fixture.tokens(second[0])).isEmpty();
        assertThat(patients.existsById(second[0])).isFalse();
    }
}
