package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.repository.support.TenantAwareJpaRepository;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.index.IndexTestKeys;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.utility.PatientMatchKeys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The patient search and the patient lookups, read through the blind indexes and the name search
 * tokens. What the search finds, what it ranks first, what it leaves out on purpose, and that with no
 * index key, or before the indexes are complete, every query is the one it always was.
 */
@TenantScopedDataJpaTest
@Import(PatientIndexSearchTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Patient search through the blind indexes")
class PatientIndexSearchTest {

    @Autowired private PatientRepository patients;
    @Autowired private UserRepository users;
    @Autowired private HospitalRepository hospitals;
    @Autowired private PatientHospitalRegistrationRepository registrations;
    @Autowired private JdbcTemplate jdbc;

    private IndexedPatientFixture fixture;
    private EncryptionKeyRing ringBefore;
    private boolean completeBefore;

    private Hospital here;
    private Hospital elsewhere;
    private UUID awaKabore;
    private UUID salifAwa;
    private UUID kiZerbo;
    private UUID ndiaye;
    private UUID elsewhereKabore;

    @BeforeEach
    void setUp() {
        ringBefore = BlindIndexKeyHolder.getRing();
        completeBefore = PatientIndexReads.complete();
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        PatientIndexReads.setCompleteForTesting(true);
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        fixture = new IndexedPatientFixture(patients, users, hospitals, registrations, jdbc);
        here = fixture.hospital("Clinique fictive");
        elsewhere = fixture.hospital("Autre clinique fictive");
        awaKabore = fixture.patient(here, "Awa", null, "Kaboré", "+226 70 00 10 02", "Awa.Kabore@Exemple.test");
        salifAwa = fixture.patient(here, "Salif", "Awa", "Ouédraogo", "76111213", "salif@exemple.test");
        kiZerbo = fixture.patient(here, "Joseph", null, "Ki-Zerbo", "+22675000001", null);
        ndiaye = fixture.patient(here, "Fatimata", "Wendkouni", "N'Diaye", "+22675000002", null,
            LocalDate.of(1988, 11, 3));
        fixture.patient(here, "Boukaré", null, "Sawadogo", "+22675000003", null);
        fixture.patient(here, "Kinda", null, "Zongo", "+22675000004", null);
        elsewhereKabore = fixture.patient(elsewhere, "Aminata", null, "Kaboré", "+22675000005", null);
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(UUID.randomUUID())
            .activeHospitalId(here.getId()).permittedHospitalIds(Set.of(here.getId())).build());
    }

    @AfterEach
    void tearDown() {
        HospitalContextHolder.clear();
        fixture.cleanUp();
        BlindIndexKeyHolder.setRingForTesting(ringBefore);
        PatientIndexReads.setCompleteForTesting(completeBefore);
    }

    private Page<Patient> byName(String typed) {
        return patients.searchPatientsExtended(null, PatientMatchKeys.nameContainsPattern(typed), null, null, null,
            here.getId(), null, PageRequest.of(0, 20));
    }

    private List<UUID> idsByName(String typed) {
        return byName(typed).getContent().stream().map(Patient::getId).toList();
    }

    private List<UUID> idsByPhone(String typed) {
        return patients.searchPatientsExtended(null, null, null, PatientMatchKeys.phoneContainsPattern(typed), null,
            here.getId(), null, PageRequest.of(0, 20)).getContent().stream().map(Patient::getId).toList();
    }

    private List<UUID> idsByEmail(String typed) {
        return patients.searchPatientsExtended(null, null, null, null, "%" + typed.toLowerCase() + "%",
            here.getId(), null, PageRequest.of(0, 20)).getContent().stream().map(Patient::getId).toList();
    }

    // ── What the search finds ─────────────────────────────────────────────

    @Test
    @DisplayName("accents and letter case are folded on both sides")
    void foldsAccentsAndCase() {
        assertThat(idsByName("kabore")).containsExactly(awaKabore);
        assertThat(idsByName("KABORÉ")).containsExactly(awaKabore);
        assertThat(idsByName("ouedraogo")).containsExactly(salifAwa);
    }

    @Test
    @DisplayName("the start of a word finds the name, from three letters")
    void findsByTheStartOfAWord() {
        assertThat(idsByName("kab")).containsExactly(awaKabore);
        assertThat(idsByName("Oued")).containsExactly(salifAwa);
        assertThat(idsByName("fatimata")).containsExactly(ndiaye);
    }

    @Test
    @DisplayName("a whole word of two letters finds the name; it does not find a longer name that starts with it")
    void findsAShortWholeWord() {
        assertThat(idsByName("Ki")).containsExactly(kiZerbo);
        assertThat(idsByName("ki")).doesNotContain(patientsNamed("Kinda"));
    }

    @Test
    @DisplayName("two words find the name in either order")
    void findsTwoWordsInEitherOrder() {
        assertThat(idsByName("Awa Kab")).containsExactly(awaKabore);
        assertThat(idsByName("Kaboré Awa")).containsExactly(awaKabore);
        assertThat(idsByName("oued sal")).containsExactly(salifAwa);
    }

    @Test
    @DisplayName("a hyphenated name and a name with an apostrophe are found by each of their words")
    void findsHyphenatedAndApostropheNames() {
        assertThat(idsByName("Zerbo")).containsExactly(kiZerbo);
        assertThat(idsByName("Ki-Zerbo")).containsExactly(kiZerbo);
        assertThat(idsByName("Ki Zerbo")).containsExactly(kiZerbo);
        assertThat(idsByName("Diaye")).containsExactly(ndiaye);
        assertThat(idsByName("N'Diaye")).containsExactly(ndiaye);
        assertThat(idsByName("N’Diaye")).containsExactly(ndiaye);
    }

    @Test
    @DisplayName("the middle name is searched like the others")
    void findsByTheMiddleName() {
        assertThat(idsByName("Wendkouni")).containsExactly(ndiaye);
        assertThat(idsByName("Fatimata Wend N'Diaye")).containsExactly(ndiaye);
    }

    @Test
    @DisplayName("a word longer than the longest indexed start is still found, and still checked to its end")
    void findsAWordLongerThanTheIndexedStart() {
        UUID longName = fixture.patient(here, "Wendpanga", null, "Ouedraogokabore", "+22675000010", null);
        assertThat(idsByName("ouedraogokab")).containsExactly(longName);
        assertThat(idsByName("ouedraogokax")).isEmpty();
    }

    @Test
    @DisplayName("a phone number is found however it is typed: international, spaced, eight digits")
    void findsAPhoneTypedThreeWays() {
        assertThat(idsByPhone("+22670001002")).containsExactly(awaKabore);
        assertThat(idsByPhone("70 00 10 02")).containsExactly(awaKabore);
        assertThat(idsByPhone("70001002")).containsExactly(awaKabore);
        assertThat(idsByPhone("0022676111213")).containsExactly(salifAwa);
    }

    @Test
    @DisplayName("an e-mail address is found whole, in any letter case")
    void findsAWholeEmail() {
        assertThat(idsByEmail("awa.kabore@exemple.test")).containsExactly(awaKabore);
        assertThat(idsByEmail("AWA.KABORE@EXEMPLE.TEST")).containsExactly(awaKabore);
    }

    @Test
    @DisplayName("the record number is found, exact and typed into the name box")
    void findsTheRecordNumber() {
        String mrn = fixture.mrn(kiZerbo, here);
        assertThat(patients.searchPatientsExtended(mrn, null, null, null, null, here.getId(), null,
            PageRequest.of(0, 20)).getContent()).extracting(Patient::getId).containsExactly(kiZerbo);
        assertThat(idsByName(mrn)).containsExactly(kiZerbo);
    }

    @Test
    @DisplayName("a birth date narrows the search, alone or with a name")
    void narrowsByBirthDate() {
        assertThat(patients.searchPatientsExtended(null, null, "1988-11-03", null, null, here.getId(), null,
            PageRequest.of(0, 20)).getContent()).extracting(Patient::getId).containsExactly(ndiaye);
        assertThat(patients.searchPatientsExtended(null, PatientMatchKeys.nameContainsPattern("awa"), "1988-11-03",
            null, null, here.getId(), null, PageRequest.of(0, 20)).getContent()).isEmpty();
    }

    private List<UUID> ids(String mrn, String name, String dob, String phone, String email) {
        return patients.searchPatientsExtended(mrn, name == null ? null : PatientMatchKeys.nameContainsPattern(name),
                dob, phone == null ? null : PatientMatchKeys.phoneContainsPattern(phone),
                email == null ? null : "%" + email + "%", here.getId(), null, PageRequest.of(0, 20))
            .getContent().stream().map(Patient::getId).toList();
    }

    @Test
    @DisplayName("criteria given together must all hold, whichever of them the search is read by")
    void criteriaCombine() {
        String ndiayeMrn = fixture.mrn(ndiaye, here);
        String phone = "75000002";
        String awaEmail = "awa.kabore@exemple.test";
        // Read by the phone entry.
        assertThat(ids(null, null, "1988-11-03", phone, null)).containsExactly(ndiaye);
        assertThat(ids(null, null, "1990-01-01", phone, null)).isEmpty();
        assertThat(ids(ndiayeMrn, null, null, phone, null)).containsExactly(ndiaye);
        assertThat(ids(fixture.mrn(kiZerbo, here), null, null, phone, null)).isEmpty();
        assertThat(ids(null, null, null, "70001002", awaEmail)).containsExactly(awaKabore);
        assertThat(ids(null, null, null, phone, awaEmail)).isEmpty();
        // Read by the e-mail entry.
        assertThat(ids(fixture.mrn(awaKabore, here), null, null, null, awaEmail)).containsExactly(awaKabore);
        assertThat(ids(ndiayeMrn, null, null, null, awaEmail)).isEmpty();
        assertThat(ids(null, null, "1988-11-03", null, awaEmail)).isEmpty();
        // Read by the record number.
        assertThat(ids(ndiayeMrn, null, "1988-11-03", null, null)).containsExactly(ndiaye);
        assertThat(ids(ndiayeMrn, null, "1990-01-01", null, null)).isEmpty();
        // Read by the name tokens, and by the record number typed into the name box.
        assertThat(ids(null, "Fatimata", null, phone, null)).containsExactly(ndiaye);
        assertThat(ids(null, "Fatimata", null, "70001002", null)).isEmpty();
        assertThat(ids(null, "awa", null, null, awaEmail)).containsExactly(awaKabore);
        assertThat(ids(ndiayeMrn, "Fatimata", null, null, null)).containsExactly(ndiaye);
        assertThat(ids(ndiayeMrn, "awa", null, null, null)).isEmpty();
        assertThat(ids(null, ndiayeMrn, null, phone, null)).containsExactly(ndiaye);
        assertThat(ids(null, ndiayeMrn, null, "70001002", null)).isEmpty();
    }

    @Test
    @DisplayName("a phone number, an e-mail address, a record number or a birth date of another hospital finds nothing")
    void exactCriteriaStayInScope() {
        assertThat(ids(null, null, null, "75000005", null)).isEmpty();
        assertThat(ids(fixture.mrn(elsewhereKabore, elsewhere), null, null, null, null)).isEmpty();
        jdbc.update("UPDATE clinical.patients SET date_of_birth = ? WHERE id = ?", LocalDate.of(1971, 2, 3),
            elsewhereKabore);
        assertThat(ids(null, null, "1971-02-03", null, null)).isEmpty();
    }

    private List<UUID> idsAnywhere(String mrn, String name, String phone) {
        return patients.searchPatientsExtended(mrn, name == null ? null : PatientMatchKeys.nameContainsPattern(name),
                null, phone == null ? null : PatientMatchKeys.phoneContainsPattern(phone), null, null, null,
                PageRequest.of(0, 20))
            .getContent().stream().map(Patient::getId).toList();
    }

    @Test
    @DisplayName("with no hospital named, a user finds the patients of their own hospitals, a super-admin everyone's")
    void scopeWithNoHospitalNamed() {
        String elsewhereMrn = fixture.mrn(elsewhereKabore, elsewhere);
        assertThat(idsAnywhere(null, "Kaboré", null)).containsExactly(awaKabore);
        assertThat(idsAnywhere(elsewhereMrn, null, null)).isEmpty();
        assertThat(idsAnywhere(null, elsewhereMrn, null)).isEmpty();
        assertThat(idsAnywhere(null, null, "75000005")).isEmpty();

        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        assertThat(idsAnywhere(null, "Kaboré", null)).containsExactlyInAnyOrder(awaKabore, elsewhereKabore);
        assertThat(idsAnywhere(elsewhereMrn, null, null)).containsExactly(elsewhereKabore);
        assertThat(idsAnywhere(null, elsewhereMrn, null)).containsExactly(elsewhereKabore);
        assertThat(idsAnywhere(null, null, "75000005")).containsExactly(elsewhereKabore);
    }

    @Test
    @DisplayName("a patient registered at two hospitals in scope is found once")
    void aPatientOfTwoHospitalsComesOnce() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        String mrn = fixture.mrn(kiZerbo, here);
        // The same record number at the second hospital, so the typed number matches both registrations.
        registrations.save(PatientHospitalRegistration.builder().patient(patients.getReferenceById(kiZerbo))
            .hospital(elsewhere).mrn(mrn).registrationDate(LocalDate.of(2026, 9, 1)).active(true).build());
        Page<Patient> byRecordNumber = patients.searchPatientsExtended(null, PatientMatchKeys.nameContainsPattern(mrn),
            null, null, null, null, null, PageRequest.of(0, 20));
        assertThat(byRecordNumber.getContent()).extracting(Patient::getId).containsExactly(kiZerbo);
        assertThat(byRecordNumber.getTotalElements()).isEqualTo(1);
        assertThat(idsAnywhere(null, "Ki-Zerbo", null)).containsExactly(kiZerbo);
    }

    @Test
    @DisplayName("an exact record number is checked on the active registration at the hospital searched, not on another")
    void exactNumberIsCheckedOnTheSameRegistration() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        // The patient holds abc123 here and ABC123 elsewhere: the number is exact only at the second.
        PatientHospitalRegistration atHere = registrations.findByPatientIdAndHospitalId(kiZerbo, here.getId())
            .orElseThrow();
        atHere.setMrn("abc123");
        registrations.saveAndFlush(atHere);
        registrations.saveAndFlush(PatientHospitalRegistration.builder().patient(patients.getReferenceById(kiZerbo))
            .hospital(elsewhere).mrn("ABC123").registrationDate(LocalDate.of(2026, 9, 1)).active(true).build());
        assertThat(searchByNumber("ABC123", here.getId())).isEmpty();
        assertThat(searchByNumber("abc123", here.getId())).containsExactly(kiZerbo);
        assertThat(searchByNumber("ABC123", elsewhere.getId())).containsExactly(kiZerbo);
        assertThat(searchByNumber("abc123", elsewhere.getId())).isEmpty();
        // A closed registration holding the exact number does not make the match either.
        PatientHospitalRegistration atElsewhere = registrations
            .findByPatientIdAndHospitalId(kiZerbo, elsewhere.getId()).orElseThrow();
        atElsewhere.setActive(false);
        registrations.saveAndFlush(atElsewhere);
        assertThat(searchByNumber("ABC123", null)).isEmpty();
        assertThat(searchByNumber("abc123", null)).containsExactly(kiZerbo);
    }

    private List<UUID> searchByNumber(String mrn, UUID hospitalId) {
        return patients.searchPatientsExtended(mrn, null, null, null, null, hospitalId, null, PageRequest.of(0, 20))
            .getContent().stream().map(Patient::getId).toList();
    }

    @Test
    @DisplayName("the search stays in the caller's hospitals")
    void staysInScope() {
        assertThat(idsByName("Kaboré")).containsExactly(awaKabore).doesNotContain(elsewhereKabore);
        assertThat(patients.searchPatientsExtended(null, PatientMatchKeys.nameContainsPattern("Kaboré"), null, null,
            null, elsewhere.getId(), null, PageRequest.of(0, 20)).getContent()).isEmpty();
    }

    @Test
    @DisplayName("an inactive record is left out when only active ones are asked for")
    void filtersOnStatus() {
        jdbc.update("UPDATE clinical.patients SET is_active = false WHERE id = ?", awaKabore);
        assertThat(patients.searchPatientsExtended(null, PatientMatchKeys.nameContainsPattern("kabore"), null, null,
            null, here.getId(), true, PageRequest.of(0, 20)).getContent()).isEmpty();
        assertThat(idsByName("kabore")).containsExactly(awaKabore);
    }

    // ── Ranking and paging ────────────────────────────────────────────────

    @Test
    @DisplayName("a name equal to the text comes first, then a name starting with it; ties are in name order")
    void ranksAnEqualNameFirst() {
        UUID awaZongo = fixture.patient(here, "Awa", null, "Zongo", "+22675000020", null);
        UUID awatif = fixture.patient(here, "Awatif", null, "Barry", "+22675000021", null);

        assertThat(idsByName("awa")).containsExactly(awaKabore, awaZongo, awatif, salifAwa);
    }

    @Test
    @DisplayName("the pages follow each other in that order, and the total is the number of matches")
    void pagesInOrder() {
        UUID awaZongo = fixture.patient(here, "Awa", null, "Zongo", "+22675000020", null);

        Page<Patient> first = patients.searchPatientsExtended(null, PatientMatchKeys.nameContainsPattern("awa"), null,
            null, null, here.getId(), null, PageRequest.of(0, 2));
        Page<Patient> second = patients.searchPatientsExtended(null, PatientMatchKeys.nameContainsPattern("awa"),
            null, null, null, here.getId(), null, PageRequest.of(1, 2));

        assertThat(first.getContent()).extracting(Patient::getId).containsExactly(awaKabore, awaZongo);
        assertThat(second.getContent()).extracting(Patient::getId).containsExactly(salifAwa);
        assertThat(first.getTotalElements()).isEqualTo(3);
    }

    @Test
    @DisplayName("more matches than are read: the page says the search is to be refined; fewer: it does not")
    void saysWhenTheSearchIsToBeRefined() {
        for (int i = 0; i < PatientIndexSearch.CANDIDATE_CAP + 1; i++) {
            fixture.patient(here, "Prénom" + i, null, "Traoré", String.format("+2267601%04d", i), null);
        }

        Page<Patient> common = byName("tra");
        assertThat(common).isInstanceOf(PatientSearchPage.class);
        assertThat(((PatientSearchPage) common).refine()).isTrue();
        assertThat(common.getTotalElements()).isEqualTo(PatientIndexSearch.CANDIDATE_CAP);

        Page<Patient> precise = byName("kabore");
        assertThat(((PatientSearchPage) precise).refine()).isFalse();
    }

    @Test
    @DisplayName("no criterion lists the hospital's patients, newest first, paged by the database")
    void noCriterionListsNewestFirst() {
        Page<Patient> page = patients.searchPatientsExtended(null, null, null, null, null, here.getId(), null,
            PageRequest.of(0, 3));
        assertThat(page.getTotalElements()).isEqualTo(6);
        assertThat(page.getContent()).hasSize(3);
    }

    // ── What the search leaves out, on purpose ────────────────────────────

    @Test
    @DisplayName("stated loss: letters from the middle of a name do not find it")
    void doesNotFindLettersFromTheMiddleOfAName() {
        assertThat(idsByName("bore")).isEmpty();
        assertThat(idsByName("draogo")).isEmpty();
    }

    @Test
    @DisplayName("stated loss: one or two letters do not find a longer name")
    void doesNotFindALongerNameFromOneOrTwoLetters() {
        assertThat(idsByName("ka")).isEmpty();
        assertThat(idsByName("a")).isEmpty();
    }

    @Test
    @DisplayName("stated loss: a part of a phone number does not find it")
    void doesNotFindAPartOfAPhoneNumber() {
        assertThat(idsByPhone("7000")).isEmpty();
        assertThat(idsByPhone("0001002")).isEmpty();
    }

    @Test
    @DisplayName("stated loss: a part of an e-mail address does not find it")
    void doesNotFindAPartOfAnEmail() {
        assertThat(idsByEmail("awa.kabore")).isEmpty();
        assertThat(idsByEmail("exemple.test")).isEmpty();
    }

    // ── The lookups ───────────────────────────────────────────────────────

    @Test
    @DisplayName("the lookups by e-mail address read the index: any letter case, the whole address")
    void emailLookups() {
        assertThat(patients.findAllByEmailIgnoreCase(" AWA.kabore@exemple.TEST ")).extracting(Patient::getId)
            .containsExactly(awaKabore);
        assertThat(patients.findByEmailContainingIgnoreCase("awa.kabore@exemple.test")).extracting(Patient::getId)
            .containsExactly(awaKabore);
        assertThat(patients.findByEmailContainingIgnoreCase("kabore")).isEmpty();
        assertThat(patients.existsEmailOnOtherPatient("Awa.Kabore@exemple.test", salifAwa)).isTrue();
        assertThat(patients.existsEmailOnOtherPatient("Awa.Kabore@exemple.test", awaKabore)).isFalse();
        assertThat(patients.existsEmailOnOtherPatient("personne@exemple.test", salifAwa)).isFalse();
        assertThat(patients.findAllByEmailIgnoreCase(" ")).isEmpty();
    }

    @Test
    @DisplayName("an account name or an e-mail address finds the patient")
    void usernameOrEmail() {
        assertThat(patients.findByUsernameOrEmail("AWA.KABORE@exemple.test")).map(Patient::getId).contains(awaKabore);
        assertThat(patients.findByUsernameOrEmail(fixture.username(kiZerbo).toUpperCase())).map(Patient::getId)
            .contains(kiZerbo);
        assertThat(patients.findByUsernameOrEmail("personne")).isEmpty();
    }

    @Test
    @DisplayName("the eight national digits find every holder, here or anywhere")
    void subscriberLookups() {
        UUID secondHolder = fixture.patient(here, "Issa", null, "Kaboré", "+22675000099", null);
        jdbc.update("UPDATE clinical.patients SET phone_number_secondary = NULL WHERE id = ?", secondHolder);
        assertThat(patients.findAllByPhoneSubscriber("%70001002", PageRequest.of(0, 50))).extracting(Patient::getId)
            .containsExactly(awaKabore);
        assertThat(patients.findAllByPhoneSubscriber("%75000005", PageRequest.of(0, 50))).extracting(Patient::getId)
            .containsExactly(elsewhereKabore);
        assertThat(patients.findAllByPhoneSubscriberAtHospital("%75000005", here.getId(), PageRequest.of(0, 50)))
            .isEmpty();
        assertThat(patients.findAllByPhoneSubscriberAtHospital("%76111213", here.getId(), PageRequest.of(0, 50)))
            .extracting(Patient::getId).containsExactly(salifAwa);
    }

    @Test
    @DisplayName("a number stored exactly so is found; another spelling of it is not, as before")
    void exactPhoneLookups() {
        assertThat(patients.findAllByPhoneNumberPrimary("76111213")).extracting(Patient::getId)
            .containsExactly(salifAwa);
        assertThat(patients.findAllByPhoneNumberPrimary("+22676111213")).isEmpty();
        assertThat(patients.findFirstByPhoneNumberPrimary("+22675000001")).map(Patient::getId).contains(kiZerbo);
        assertThat(patients.findAllByPhoneNumberSecondary("76111213")).isEmpty();
        assertThat(patients.findAllByPhoneNumberPrimary(null)).isEmpty();
    }

    @Test
    @DisplayName("a number already on another record is seen, whatever its spelling; one's own is not")
    void phoneUniqueness() {
        assertThat(patients.existsByPhoneNumberPrimaryAndIdNot("+22675000001", awaKabore)).isTrue();
        assertThat(patients.existsByPhoneNumberPrimaryAndIdNot("+22675000001", kiZerbo)).isFalse();
        assertThat(patients.existsByPhoneNumberPrimaryAndIdNot("+22679999999", awaKabore)).isFalse();
        assertThat(patients.phoneOnOtherRecord(List.of("+22675000001", "75000001"), UUID.randomUUID())).isTrue();
        assertThat(patients.phoneOnOtherRecord(List.of("+22679999999"), UUID.randomUUID())).isFalse();
    }

    @Test
    @DisplayName("the family block of the duplicate check reads the family entry, at the hospital and on the day")
    void familyBlock() {
        LocalDate born = LocalDate.of(1990, 3, 15);
        assertThat(patients.findActiveFamilyBornAtHospital(Set.of("kizerbo"), born, here.getId(),
            PageRequest.of(0, 50))).extracting(Patient::getId).containsExactly(kiZerbo);
        assertThat(patients.findActiveFamilyBornAtHospital(Set.of("kabore", "awa"), born, here.getId(),
            PageRequest.of(0, 50))).extracting(Patient::getId).containsExactly(awaKabore);
        assertThat(patients.findActiveFamilyBornAtHospital(Set.of("kabore"), born.plusDays(1), here.getId(),
            PageRequest.of(0, 50))).isEmpty();
        assertThat(patients.findActiveFamilyBornAtHospital(Set.of("kabore"), born, elsewhere.getId(),
            PageRequest.of(0, 50))).extracting(Patient::getId).containsExactly(elsewhereKabore);
    }

    @Test
    @DisplayName("the matcher's name block takes the names that start like either text, a near spelling included")
    void matcherNameBlock() {
        assertThat(patients.findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase("", "Kaboré"))
            .extracting(Patient::getId).containsExactlyInAnyOrder(awaKabore, elsewhereKabore);
        // « Ouedroago » for « Ouédraogo »: the same first three letters.
        assertThat(patients.findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase("", "Ouedroago"))
            .extracting(Patient::getId).contains(salifAwa);
        assertThat(patients.findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase("", " ")).isEmpty();
    }

    @Test
    @DisplayName("a common family name: the old record with both names is in the block, before the many newer ones that share only the family name, and the block says it was cut")
    void anOldRecordOfACommonNameIsStillInTheBlock() {
        UUID old = fixture.patient(here, "Aminata", null, "Ouedraogo", "+22675100000", null);
        UUID nearSpelling = fixture.patient(here, "Aminatou", null, "Ouedrago", "+22675100001", null);
        for (int i = 0; i < PatientIndexSearch.BLOCK_CAP + 20; i++) {
            fixture.patient(here, "Boureima", null, "Ouédraogo", "+2267520" + String.format("%04d", i), null);
        }

        PatientNameBlock block = patients.findNameBlock("Aminata", "Ouédraogo");

        assertThat(block.patients()).hasSize(PatientIndexSearch.BLOCK_CAP);
        assertThat(block.patients().get(0).getId()).as("both names as written come first").isEqualTo(old);
        assertThat(block.patients().get(1).getId()).as("then a name that starts like each").isEqualTo(nearSpelling);
        assertThat(block.capped()).as("more share the family name than are scored").isTrue();
        assertThat(block).hasToString("PatientNameBlock[" + PatientIndexSearch.BLOCK_CAP + ", capped]");
        assertThat(patients.findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase("Aminata", "Ouédraogo"))
            .extracting(Patient::getId).contains(old, nearSpelling);

        PatientNameBlock small = patients.findNameBlock("Joseph", "Ki-Zerbo");
        assertThat(small.patients()).extracting(Patient::getId).containsExactly(kiZerbo);
        assertThat(small.capped()).isFalse();
        assertThat(patients.findNameBlock(" ", "").patients()).isEmpty();
    }

    @Test
    @DisplayName("asked for a hospital, the block is taken among that hospital's patients: more than it holds at another hospital do not take its one")
    void theBlockIsTakenAmongTheCallersHospital() {
        for (int i = 0; i < PatientIndexSearch.BLOCK_CAP + 20; i++) {
            fixture.patient(elsewhere, "Aminata", null, "Ouédraogo", "+2267530" + String.format("%04d", i), null);
        }
        UUID ours = fixture.patient(here, "Aminata", null, "Ouedraogo", "+22675400000", null);
        UUID left = fixture.patient(here, "Aminata", null, "Ouédraogo", "+22675400001", null);
        registrations.findAll().stream().filter(r -> r.getPatient().getId().equals(left))
            .forEach(r -> {
                r.setActive(false);
                registrations.save(r);
            });

        PatientNameBlock atOurs = patients.findNameBlock("Aminata", "Ouédraogo", here.getId());

        assertThat(atOurs.patients()).extracting(Patient::getId)
            .as("both names here, then the other holder of the family name here; nobody from elsewhere, nobody"
                + " whose registration here is closed")
            .containsExactly(ours, salifAwa);
        assertThat(atOurs.capped()).as("nothing was cut among this hospital's patients").isFalse();

        PatientNameBlock everywhere = patients.findNameBlock("Aminata", "Ouédraogo", null);
        assertThat(everywhere.patients()).hasSize(PatientIndexSearch.BLOCK_CAP);
        assertThat(everywhere.capped()).isTrue();
        assertThat(patients.findNameBlock("", "Kaboré", elsewhere.getId()).patients()).extracting(Patient::getId)
            .containsExactly(elsewhereKabore);
    }

    // ── The duplicate check ───────────────────────────────────────────────

    /** What the registration desk's duplicate check asks of the repository, for one typed identity. */
    private Set<UUID> duplicateSources(String name, LocalDate bornOn, String phone) {
        Set<UUID> found = new java.util.TreeSet<>();
        String pattern = PatientMatchKeys.nameContainsPattern(name);
        patients.searchPatientsExtended(null, pattern, bornOn.toString(), null, null, here.getId(), true,
            PageRequest.of(0, 20)).forEach(p -> found.add(p.getId()));
        patients.searchPatientsExtended(null, pattern, null, null, null, here.getId(), true,
            PageRequest.of(0, 20)).forEach(p -> found.add(p.getId()));
        patients.findActiveBornBetweenAtHospital(bornOn.minusDays(1), bornOn.plusDays(1), here.getId(),
                PageRequest.of(0, PatientRepository.BORN_NEAR_CAP)).stream()
            .filter(p -> PatientMatchKeys.similarName(name, p.getFirstName(), p.getMiddleName(), p.getLastName()))
            .forEach(p -> found.add(p.getId()));
        Set<String> familyKeys = PatientMatchKeys.familyNameKeys(name);
        if (!familyKeys.isEmpty()) {
            patients.findActiveFamilyBornAtHospital(familyKeys, bornOn, here.getId(),
                    PageRequest.of(0, PatientRepository.FAMILY_DOB_CAP)).stream()
                .filter(p -> PatientMatchKeys.sharedFamilyName(name, p.getLastName()))
                .forEach(p -> found.add(p.getId()));
        }
        String phoneKey = PatientMatchKeys.phoneKey(phone);
        if (PatientMatchKeys.isSubscriberKey(phoneKey)) {
            patients.findAllByPhoneSubscriberAtHospital("%" + phoneKey, here.getId(),
                PageRequest.of(0, PatientRepository.PHONE_SUBSCRIBER_CAP)).forEach(p -> found.add(p.getId()));
        }
        return found;
    }

    @Test
    @DisplayName("the duplicate check draws the same candidates through the indexes as by comparing the columns")
    void duplicateCheckDrawsTheSameCandidates() {
        LocalDate born = LocalDate.of(1990, 3, 15);
        record Typed(String name, LocalDate bornOn, String phone) {
        }
        List<Typed> desk = List.of(
            // QA D943: the name without its accent, and in capitals.
            new Typed("Awa Kabore", born, null),
            new Typed("KABORÉ AWA", born, null),
            // QA D924: a wrong birth date does not hide the same name.
            new Typed("Awa Kaboré", born.plusYears(3), null),
            // QA D942: the same number written three ways, under another name.
            new Typed("Mariam Sanou", born, "+226 70 00 10 02"),
            new Typed("Mariam Sanou", born, "70001002"),
            new Typed("Mariam Sanou", born, "0022670001002"),
            // QA D2520: a near spelling born the same day or the day after.
            new Typed("Awa Kaborré", born, null),
            new Typed("Awa Kabore", born.plusDays(1), null),
            // Family name written first, a hyphenated family name, a middle name.
            new Typed("Ki-Zerbo Joseph", born, null),
            new Typed("Joseph Ki Zerbo", born, null),
            new Typed("Fatimata Wendkouni N'Diaye", LocalDate.of(1988, 11, 3), null),
            new Typed("Salif Awa Ouédraogo", born, "76 11 12 13"),
            // Nobody.
            new Typed("Moussa Compaoré", born, "+22678000000"));

        for (Typed typed : desk) {
            PatientIndexReads.setCompleteForTesting(true);
            Set<UUID> throughTheIndexes = duplicateSources(typed.name(), typed.bornOn(), typed.phone());
            PatientIndexReads.setCompleteForTesting(false);
            Set<UUID> byTheColumns = duplicateSources(typed.name(), typed.bornOn(), typed.phone());

            assertThat(throughTheIndexes).as("%s, born %s, phone %s", typed.name(), typed.bornOn(), typed.phone())
                .isEqualTo(byTheColumns);
        }
        assertThat(duplicateSources("Awa Kabore", born, null)).contains(awaKabore);
        assertThat(duplicateSources("Mariam Sanou", born, "70001002")).contains(awaKabore);
    }

    @Test
    @DisplayName("QA R109-01: a number whose national part starts with 00 finds its holder through the indexes too")
    void subscriberStartingWithZeroZeroIsFound() {
        // Fictional number: « +226 00 12 34 56 ».
        UUID holder = fixture.patient(here, "Rasmata", null, "Fictive", "+226 00 12 34 56", null);
        for (String typed : List.of("+226 00 12 34 56", "+22600123456", "0022600123456")) {
            String pattern = "%" + PatientMatchKeys.phoneKey(typed);
            PatientIndexReads.setCompleteForTesting(true);
            List<UUID> throughTheIndexes = patients.findAllByPhoneSubscriber(pattern,
                PageRequest.of(0, PatientRepository.PHONE_SUBSCRIBER_CAP)).stream().map(Patient::getId).toList();
            List<UUID> atHospital = patients.findAllByPhoneSubscriberAtHospital(pattern, here.getId(),
                PageRequest.of(0, PatientRepository.PHONE_SUBSCRIBER_CAP)).stream().map(Patient::getId).toList();
            PatientIndexReads.setCompleteForTesting(false);
            List<UUID> byTheColumns = patients.findAllByPhoneSubscriber(pattern,
                PageRequest.of(0, PatientRepository.PHONE_SUBSCRIBER_CAP)).stream().map(Patient::getId).toList();
            assertThat(throughTheIndexes).as(typed).containsExactly(holder).isEqualTo(byTheColumns);
            assertThat(atHospital).as(typed).containsExactly(holder);
        }
    }

    @Test
    @DisplayName("review of #1720: a number stored as « 00 12 34 56 » is found by either local spelling, as by the columns")
    void localSpellingsOfAStoredNumberStartingWithZeroZero() {
        // Fictional number, written the way an older record kept it (national digits, spaced).
        UUID holder = fixture.patient(here, "Rasmata", null, "Fictive", "00 12 34 56", null);
        for (String typed : List.of("00 12 34 56", "00123456")) {
            PatientIndexReads.setCompleteForTesting(true);
            List<UUID> throughTheIndexes = idsByPhone(typed);
            PatientIndexReads.setCompleteForTesting(false);
            List<UUID> byTheColumns = idsByPhone(typed);
            assertThat(throughTheIndexes).as(typed).contains(holder).containsExactlyInAnyOrderElementsOf(byTheColumns);
        }
    }

    // ── Keys ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("while an index-key rotation rebuilds, rows indexed under the previous key are still found")
    void keepsFindingDuringAKeyRotation() {
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        PatientIndexReads.setCompleteForTesting(true);

        assertThat(byName("kabore")).isInstanceOf(PatientSearchPage.class);
        assertThat(idsByName("kabore")).containsExactly(awaKabore);
        assertThat(idsByPhone("70001002")).containsExactly(awaKabore);
        assertThat(patients.findAllByEmailIgnoreCase("awa.kabore@exemple.test")).extracting(Patient::getId)
            .containsExactly(awaKabore);
    }

    @Test
    @DisplayName("with no index key every query compares the columns, as before: a substring still matches")
    void withoutAKeyNothingChanges() {
        BlindIndexKeyHolder.setRingForTesting(null);

        Page<Patient> page = byName("bore");
        assertThat(page).isNotInstanceOf(PatientSearchPage.class);
        assertThat(page.getContent()).extracting(Patient::getId).containsExactly(awaKabore);
        assertThat(idsByPhone("7000")).contains(awaKabore);
        assertThat(patients.findByEmailContainingIgnoreCase("kabore")).extracting(Patient::getId)
            .containsExactly(awaKabore);
        assertThat(patients.findAllByPhoneSubscriber("%70001002", PageRequest.of(0, 50))).extracting(Patient::getId)
            .containsExactly(awaKabore);
    }

    @Test
    @DisplayName("with a key but before a rebuild run has found the indexes complete, the columns still answer")
    void beforeTheIndexesAreCompleteTheColumnsAnswer() {
        PatientIndexReads.setCompleteForTesting(false);
        // A row from before the key: no entry, no token.
        jdbc.update("DELETE FROM clinical.patient_search_tokens WHERE patient_id = ?", awaKabore);
        jdbc.update("UPDATE clinical.patients SET email_bidx = NULL, name_bidx = NULL, search_index_key_id = NULL"
            + " WHERE id = ?", awaKabore);

        assertThat(idsByName("kabore")).containsExactly(awaKabore);
        assertThat(patients.findAllByEmailIgnoreCase("awa.kabore@exemple.test")).extracting(Patient::getId)
            .containsExactly(awaKabore);
    }

    private UUID[] patientsNamed(String firstName) {
        return jdbc.queryForList("SELECT id FROM clinical.patients WHERE first_name = ?", UUID.class, firstName)
            .toArray(UUID[]::new);
    }

    @Configuration
    @EnableJpaRepositories(basePackages = "com.example.hms.repository",
        repositoryBaseClass = TenantAwareJpaRepository.class)
    @EntityScan(basePackageClasses = Patient.class)
    static class JpaConfig {
    }
}
