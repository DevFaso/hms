package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.IdentifierEncryptionSwitch;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.index.IndexTestKeys;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.security.index.RegistrationMrnIndex;
import com.example.hms.security.index.UserIndexFixture;
import com.example.hms.security.index.UserIndexFixture.State;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The lookups by a registration's record number (MRN) answer the same whether the number is compared
 * in SQL (no index key), found through its blind-index entry as well (an index key), or stored
 * encrypted and found through the entry alone (the switch on): the number as it is written, within the
 * lookup's own hospital scope. That is what the desk, the FHIR identifier search and the FHIR
 * conditional create ask.
 */
@TenantScopedDataJpaTest
@Import(PatientIndexSearchTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Record number lookups: the same answer with no index key, with an index key, and encrypted")
class RegistrationMrnLookupTest {

    private static final PageRequest FIRST_PAGE = PageRequest.of(0, 20);

    @Autowired PatientRepository patients;
    @Autowired private UserRepository users;
    @Autowired private HospitalRepository hospitals;
    @Autowired PatientHospitalRegistrationRepository registrations;
    @Autowired JdbcTemplate jdbc;

    IndexedPatientFixture fixture;
    private UserIndexFixture keys;
    private boolean completeBefore;

    Hospital here;
    Hospital elsewhere;
    UUID awa;
    UUID salif;
    UUID aminata;

    @BeforeEach
    void setUp() {
        completeBefore = PatientIndexReads.complete();
        keys = new UserIndexFixture(users, jdbc);
        fixture = new IndexedPatientFixture(patients, users, hospitals, registrations, jdbc);
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp();
        keys.cleanUp();
        PatientIndexReads.setCompleteForTesting(completeBefore);
        HospitalContextHolder.clear();
    }

    /** Enters the state and writes, in it: Awa and Salif registered at this hospital, Aminata at the other. */
    void given(State state) {
        keys.enter(state);
        PatientIndexReads.setCompleteForTesting(state == State.INDEXED);
        here = fixture.hospital("Clinique fictive");
        elsewhere = fixture.hospital("Autre clinique fictive");
        awa = fixture.patient(here, "Awa", null, "Kaboré", "+22670001002", "awa@exemple.test");
        salif = fixture.patient(here, "Salif", null, "Ouédraogo", "+22676111213", null);
        aminata = fixture.patient(elsewhere, "Aminata", null, "Kaboré", "+22675000005", null);
    }

    String entry(UUID patientId, Hospital hospital) {
        return jdbc.queryForObject("SELECT mrn_bidx FROM clinical.patient_hospital_registrations"
            + " WHERE patient_id = ? AND hospital_id = ?", String.class, patientId, hospital.getId());
    }

    private String storedName(UUID patientId, Hospital hospital) {
        return jdbc.queryForObject("SELECT patient_name FROM clinical.patient_hospital_registrations"
            + " WHERE patient_id = ? AND hospital_id = ?", String.class, patientId, hospital.getId());
    }

    private static List<UUID> ids(List<Patient> found) {
        return found.stream().map(Patient::getId).toList();
    }

    private List<UUID> activeByIdentifier(Hospital hospital, String identifier) {
        return registrations.findActiveByHospitalIdAndIdentifier(hospital.getId(), identifier).stream()
            .map(registration -> registration.getPatient().getId()).toList();
    }

    /** The search the FHIR {@code Patient?identifier=<system>|<value>} read makes: the exact number, at one hospital. */
    private List<UUID> searchByRecordNumber(String mrn, Hospital hospital) {
        return ids(patients.searchPatientsExtended(mrn, null, null, null, null,
            hospital == null ? null : hospital.getId(), null, FIRST_PAGE).getContent());
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("what is stored: readable or encrypted as the switch says, with an entry whenever there is an index key")
    void whatIsStored(State state) {
        given(state);
        String mrn = fixture.mrn(awa, here);

        assertThat(mrn).as("the entity reads the number in every state").startsWith(here.getCode() + "-");
        assertThat(registrations.findByPatientIdAndHospitalId(awa, here.getId()).orElseThrow().getPatientFullName())
            .isEqualTo("Awa Kaboré");
        if (state == State.ENCRYPTED) {
            assertThat(fixture.storedMrn(awa, here)).startsWith("gcm").doesNotContain(mrn);
            assertThat(storedName(awa, here)).startsWith("gcm").doesNotContain("Awa");
        } else {
            assertThat(fixture.storedMrn(awa, here)).isEqualTo(mrn);
            assertThat(storedName(awa, here)).isEqualTo("Awa Kaboré");
        }
        if (state == State.NO_KEY) {
            assertThat(entry(awa, here)).isNull();
        } else {
            assertThat(entry(awa, here)).isEqualTo(RegistrationMrnIndex.entry(here.getId(), mrn))
                .startsWith("legacy.").doesNotContain(mrn);
            assertThat(entry(awa, here)).as("the same number at another hospital is another entry")
                .isNotEqualTo(RegistrationMrnIndex.entry(elsewhere.getId(), mrn));
        }
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the desk's lookups find the registration by its number as written, at its hospital only")
    void theLookupsAnswerTheSameInEveryState(State state) {
        given(state);
        String mrn = fixture.mrn(awa, here);

        // Is this number taken at this hospital?
        assertThat(registrations.existsByMrnAndHospitalId(mrn, here.getId())).isTrue();
        assertThat(registrations.existsByMrnAndHospitalId(mrn, elsewhere.getId())).isFalse();
        assertThat(registrations.existsByMrnAndHospitalId("NO-SUCH-NUMBER", here.getId())).isFalse();

        // The registration of this number at the hospital of this name.
        Optional<PatientHospitalRegistration> found = registrations.findByMrnAndHospitalName(mrn, here.getName());
        assertThat(found).map(registration -> registration.getPatient().getId()).contains(awa);
        assertThat(registrations.findByMrnAndHospitalName(mrn, elsewhere.getName())).isEmpty();
        assertThat(registrations.findByMrnAndHospitalName(mrn.toLowerCase(), here.getName()))
            .as("in another letter case: not the number").isEmpty();
        assertThat(registrations.findByMrnAndHospitalName("NO-SUCH-NUMBER", here.getName())).isEmpty();

        // The patients of this number, at any hospital.
        assertThat(ids(patients.findByMrn(mrn))).containsExactly(awa);
        assertThat(ids(patients.findByMrn(fixture.mrn(aminata, elsewhere)))).containsExactly(aminata);
        assertThat(patients.findByMrn(mrn.toLowerCase())).as("in another letter case: not the number").isEmpty();
        assertThat(patients.findByMrn("NO-SUCH-NUMBER")).isEmpty();
        assertThat(patients.findByMrn(" ")).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("FHIR identifier search: the exact number at the bound hospital, never another hospital's")
    void theFhirIdentifierSearch(State state) {
        given(state);
        String mrn = fixture.mrn(salif, here);

        assertThat(searchByRecordNumber(mrn, here)).containsExactly(salif);
        assertThat(searchByRecordNumber(mrn, null)).as("every hospital, for a caller that has them all")
            .containsExactly(salif);
        assertThat(searchByRecordNumber(mrn, elsewhere)).as("the number of a patient of another hospital").isEmpty();
        assertThat(searchByRecordNumber(mrn.toLowerCase(), here)).as("a token is matched as it is written").isEmpty();
        assertThat(searchByRecordNumber(mrn + "0", here)).isEmpty();
        assertThat(searchByRecordNumber(mrn.substring(0, mrn.length() - 1), here)).as("a part of it").isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("FHIR conditional create: the active registration of the number, in any letter case, at that hospital")
    void theFhirConditionalCreateLookup(State state) {
        given(state);
        String mrn = fixture.mrn(salif, here);

        assertThat(activeByIdentifier(here, mrn)).containsExactly(salif);
        assertThat(activeByIdentifier(here, mrn.toLowerCase())).containsExactly(salif);
        assertThat(activeByIdentifier(elsewhere, mrn)).isEmpty();
        assertThat(activeByIdentifier(here, mrn.substring(1))).as("a part of it").isEmpty();
        // The registration name is a copy of the patient's name: found as the patient's name is.
        assertThat(activeByIdentifier(here, "salif ouédraogo")).containsExactly(salif);

        jdbc.update("UPDATE clinical.patient_hospital_registrations SET is_active = false WHERE patient_id = ?", salif);
        assertThat(activeByIdentifier(here, mrn)).as("a deactivated registration").isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("with the indexes not yet complete, the lookups still answer")
    void theLookupsAnswerBeforeThePatientIndexesAreComplete(State state) {
        given(state);
        PatientIndexReads.setCompleteForTesting(false);
        String mrn = fixture.mrn(salif, here);

        assertThat(activeByIdentifier(here, mrn.toLowerCase())).containsExactly(salif);
        assertThat(searchByRecordNumber(mrn, here)).containsExactly(salif);
        assertThat(ids(patients.findByMrn(mrn))).containsExactly(salif);
    }

    @Test
    @DisplayName("a row written before the index key was set has no entry, and is found through its column")
    void aRowNotIndexedYetIsFoundThroughItsColumn() {
        given(State.NO_KEY);
        String mrn = fixture.mrn(awa, here);
        assertThat(entry(awa, here)).isNull();

        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        assertThat(registrations.existsByMrnAndHospitalId(mrn, here.getId())).isTrue();
        assertThat(registrations.findByMrnAndHospitalName(mrn, here.getName())).isPresent();
        assertThat(ids(patients.findByMrn(mrn))).containsExactly(awa);
    }

    @Test
    @DisplayName("the switch turned off again: a number still stored encrypted is found through its entry")
    void anEncryptedRowIsFoundAfterTheSwitchGoesOffAgain() {
        given(State.ENCRYPTED);
        String mrn = fixture.mrn(awa, here);
        assertThat(fixture.storedMrn(awa, here)).startsWith("gcm");

        IdentifierEncryptionSwitch.setForTesting(false);
        // A deployed instance has run the rebuild: its patient lookups read the indexes.
        PatientIndexReads.setCompleteForTesting(true);
        UUID binta = fixture.patient(here, "Binta", null, "Sawadogo", "+22675000009", null);
        assertThat(fixture.storedMrn(binta, here)).as("written readable").isEqualTo(fixture.mrn(binta, here));

        assertThat(registrations.existsByMrnAndHospitalId(mrn, here.getId())).isTrue();
        assertThat(ids(patients.findByMrn(mrn))).containsExactly(awa);
        assertThat(ids(patients.findByMrn(fixture.mrn(binta, here)))).containsExactly(binta);
        assertThat(searchByRecordNumber(mrn, here)).containsExactly(awa);
    }

    @Test
    @DisplayName("during an index-key rotation an entry under the previous key still finds its row")
    void anEntryUnderThePreviousKeyStillAnswers() {
        given(State.ENCRYPTED);
        String mrn = fixture.mrn(awa, here);
        assertThat(entry(awa, here)).startsWith("legacy.");

        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());

        assertThat(BlindIndex.activeKeyId()).isEqualTo("k2");
        assertThat(registrations.existsByMrnAndHospitalId(mrn, here.getId())).isTrue();
        assertThat(ids(patients.findByMrn(mrn))).containsExactly(awa);
        assertThat(searchByRecordNumber(mrn, here)).containsExactly(awa);
        assertThat(activeByIdentifier(here, mrn)).containsExactly(awa);
    }

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"INDEXED", "ENCRYPTED"})
    @DisplayName("the entry follows the number and the hospital when the registration is changed")
    void theEntryFollowsTheRow(State state) {
        given(state);
        PatientHospitalRegistration registration = registrations.findByPatientIdAndHospitalId(awa, here.getId())
            .orElseThrow();
        String before = registration.getMrn();

        registration.setMrn("  nv-0042 ");
        registrations.saveAndFlush(registration);

        assertThat(entry(awa, here)).isEqualTo(RegistrationMrnIndex.entry(here.getId(), "NV-0042"));
        assertThat(registrations.existsByMrnAndHospitalId("nv-0042", here.getId())).isTrue();
        assertThat(registrations.existsByMrnAndHospitalId(before, here.getId())).isFalse();
        assertThat(ids(patients.findByMrn("nv-0042"))).containsExactly(awa);
    }

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"INDEXED", "ENCRYPTED"})
    @DisplayName("with an index key, a number is taken at a hospital in any letter case, as the database's own rule says")
    void aNumberIsTakenInAnyLetterCase(State state) {
        given(state);
        String mrn = fixture.mrn(awa, here);

        assertThat(registrations.existsByMrnAndHospitalId(mrn.toLowerCase(), here.getId())).isTrue();
        assertThat(registrations.existsByMrnAndHospitalId(" " + mrn + " ", here.getId())).isTrue();
        assertThat(registrations.existsByMrnAndHospitalId(mrn.toLowerCase(), elsewhere.getId())).isFalse();
    }

    @Test
    @DisplayName("the registration date and the other columns are untouched by the entry")
    void theRowKeepsItsOtherColumns() {
        given(State.ENCRYPTED);
        PatientHospitalRegistration registration = registrations.findByPatientIdAndHospitalId(salif, here.getId())
            .orElseThrow();
        assertThat(registration.getRegistrationDate()).isEqualTo(LocalDate.of(2026, 9, 1));
        assertThat(registration.isActive()).isTrue();
        assertThat(registration.toString()).doesNotContain(entry(salif, here));
    }
}
