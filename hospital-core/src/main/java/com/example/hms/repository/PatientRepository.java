package com.example.hms.repository;

import com.example.hms.model.Patient;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.utility.PatientMatchKeys;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The patients.
 *
 * <h2>Looking a patient up by a name, a phone number or an e-mail address</h2>
 * Each such lookup is a {@code default} method here, and answers in one of two ways
 * ({@link PatientIndexReads#on()}):
 * <ul>
 *   <li><b>through the blind indexes</b> ({@link BlindIndex}) and the name search tokens, when an index
 *       key is configured and the indexes are complete: the {@code …Bidx} columns are compared with
 *       the entries of the typed value, never the identifier columns themselves;</li>
 *   <li><b>by comparing the columns</b>, as before, otherwise: the queries named {@code plain…} /
 *       {@code …Plaintext…}. Nothing outside this interface calls those
 *       ({@code BlindIndexQueryGuardTest}).</li>
 * </ul>
 * A new lookup by one of these values is written the same way; a query that compares, folds, joins or
 * orders by the column directly fails the guard.
 */
@Repository
public interface PatientRepository extends JpaRepository<Patient, UUID>, PatientIndexCandidates,
    PatientNationalIdCandidates, RegistrationMrnEntries {

    @Query("""
        SELECT DISTINCT p FROM PatientHospitalRegistration r JOIN r.patient p
        WHERE p.nationalUniqueIdHash = :hash AND r.active = true
          AND (:#{@tenantContext.isGlobalView()} = true OR (
            :#{@tenantContext.hasHospitalScope()} = true AND (
              p.hospitalId IN :#{@tenantContext.effectiveHospitalIdsOrNone()}
              OR r.hospital.id IN :#{@tenantContext.effectiveHospitalIdsOrNone()})))
        """)
    List<Patient> findByNationalUniqueIdHashInScope(@Param("hash") String hash);

    @Query("""
        SELECT DISTINCT p FROM PatientHospitalRegistration r JOIN r.patient p
        WHERE p.id = :id AND r.active = true
          AND (:#{@tenantContext.isGlobalView()} = true OR (
            :#{@tenantContext.hasHospitalScope()} = true AND (
              p.hospitalId IN :#{@tenantContext.effectiveHospitalIdsOrNone()}
              OR r.hospital.id IN :#{@tenantContext.effectiveHospitalIdsOrNone()})))
        """)
    List<Patient> findNationalIdPatientInScope(@Param("id") UUID id);

    /**
     * Every record holding a national ID by its keyed hash, unscoped: for the registration form's duplicate check,
     * which proposes another organisation's record only on its full identity (PatientServiceImpl).
     */
    @Query("SELECT p FROM Patient p WHERE p.nationalUniqueIdHash = :hash")
    List<Patient> findAllByNationalUniqueIdHash(@Param("hash") String hash);

    @Query("SELECT CASE WHEN COUNT(p) > 0 THEN true ELSE false END FROM Patient p "
        + "WHERE p.nationalUniqueIdHash = :hash AND (:exclude IS NULL OR p.id <> :exclude)")
    boolean existsOtherNationalUniqueIdHash(@Param("hash") String hash, @Param("exclude") UUID exclude);

    /**
     * V810: the patients in the caller's scope whose national health code gives this lookup entry. Same
     * scope as {@link #findByNationalUniqueIdHashInScope}: an active registration, at a hospital of the caller.
     */
    @Query("""
        SELECT DISTINCT p FROM PatientHospitalRegistration r JOIN r.patient p
        WHERE p.nationalHealthCodeBidx = :entry AND r.active = true
          AND (:#{@tenantContext.isGlobalView()} = true OR (
            :#{@tenantContext.hasHospitalScope()} = true AND (
              p.hospitalId IN :#{@tenantContext.effectiveHospitalIdsOrNone()}
              OR r.hospital.id IN :#{@tenantContext.effectiveHospitalIdsOrNone()})))
        """)
    List<Patient> findByNationalHealthCodeBidxInScope(@Param("entry") String entry);

    /**
     * V810: the patients of the caller's scope who hold a national health code that has no lookup entry
     * (no index key configured, or a row the index has not reached yet), a page at a time: id and stored
     * value. One query a page; the caller compares the values and loads only the records that match.
     */
    @Query(value = """
        SELECT CAST(p.id AS varchar), p.national_health_code FROM clinical.patients p
        WHERE p.national_health_code IS NOT NULL AND p.national_health_code <> ''
          AND p.national_health_code_bidx IS NULL
          AND (:firstPage = true OR p.id > :after)
          AND EXISTS (SELECT 1 FROM clinical.patient_hospital_registrations r
              WHERE r.patient_id = p.id AND r.is_active = true
                AND (:#{@tenantContext.isGlobalView()} = true OR
                    (:#{@tenantContext.hasHospitalScope()} = true AND
                    (p.hospital_id IN (:#{@tenantContext.effectiveHospitalIdsOrNone()})
                    OR r.hospital_id IN (:#{@tenantContext.effectiveHospitalIdsOrNone()})))))
        ORDER BY p.id LIMIT 200
        """, nativeQuery = true)
    List<Object[]> findUnindexedNationalHealthCodeCandidatesInScope(@Param("after") UUID after, @Param("firstPage") boolean firstPage);

    /** Raw scoped candidates: a damaged historical value cannot abort hydration of an entire page. */
    @Query(value = """
        SELECT CAST(p.id AS varchar), p.national_unique_id FROM clinical.patients p
        WHERE p.national_unique_id IS NOT NULL
          AND (p.national_unique_id_hash IS NULL OR
               (LENGTH(p.national_unique_id_hash) = 64 AND p.national_unique_id_hash NOT LIKE '%.%'))
          AND (:firstPage = true OR p.id > :after)
          AND EXISTS (SELECT 1 FROM clinical.patient_hospital_registrations r
              WHERE r.patient_id = p.id AND r.is_active = true
                AND (:#{@tenantContext.isGlobalView()} = true OR
                    (:#{@tenantContext.hasHospitalScope()} = true AND
                    (p.hospital_id IN (:#{@tenantContext.effectiveHospitalIdsOrNone()})
                    OR r.hospital_id IN (:#{@tenantContext.effectiveHospitalIdsOrNone()})))))
        ORDER BY p.id LIMIT 200
        """, nativeQuery = true)
    List<Object[]> findLegacyNationalIdCandidatesInScope(@Param("after") UUID after, @Param("firstPage") boolean firstPage);

    // -- QA D924/D942/D943: the stored side of every name and phone comparison --
    // Folded exactly like PatientMatchKeys folds the typed side: names
    // lower-cased with accents removed, phone numbers reduced to their digits.
    // PatientMatchKeysGuardTest fails the build when a query here compares a
    // name or phone column without them.

    /** Lower-cases {@code column} and removes its accents. */
    String FOLD_OPEN = "TRANSLATE(LOWER(";
    /** Closes {@link #FOLD_OPEN}. */
    String FOLD_CLOSE = "), '" + PatientMatchKeys.NAME_FOLD_FROM + "', '" + PatientMatchKeys.NAME_FOLD_TO + "')";
    /**
     * {@link #FOLD_OPEN} of the stored text in composed form ({@code nfc}, NfcFunctionContributor), so a
     * name stored decomposed ("e" then U+0301, "S" then U+0327) folds as the typed side, read in NFC, does
     * (review of #1675). Closed by {@link #NFC_FOLD_CLOSE}.
     */
    String NFC_FOLD_OPEN = FOLD_OPEN + "nfc(";
    /** Closes {@link #NFC_FOLD_OPEN}. */
    String NFC_FOLD_CLOSE = ")" + FOLD_CLOSE;

    /** {@code p.firstName}, folded. */
    String FOLDED_FIRST = FOLD_OPEN + "p.firstName" + FOLD_CLOSE;
    /** {@code p.lastName}, folded. */
    String FOLDED_LAST = FOLD_OPEN + "p.lastName" + FOLD_CLOSE;
    /** {@code p.middleName}, folded. */
    String FOLDED_MIDDLE = FOLD_OPEN + "p.middleName" + FOLD_CLOSE;
    /** First name then last name, folded. */
    String FOLDED_FIRST_LAST = FOLD_OPEN + "CONCAT(p.firstName, ' ', p.lastName)" + FOLD_CLOSE;
    /** Last name then first name, folded. */
    String FOLDED_LAST_FIRST = FOLD_OPEN + "CONCAT(p.lastName, ' ', p.firstName)" + FOLD_CLOSE;
    /** The LIKE operator between a folded name and a pattern. */
    String LIKE = " LIKE ";
    /** {@link #LIKE} the typed pattern. */
    String LIKE_NAME = LIKE + ":namePattern";

    /**
     * QA D1103: the name orders a patient may be typed in, middle name
     * included, each folded like the typed side. "Rasmané Wend" (first +
     * middle), "Mariam Wendkouni Kiemdé" (the name exactly as displayed) and
     * "Wendkouni" (the middle name alone) found nobody: the middle name was in
     * no comparison. A row with no middle name is matched by the first two.
     */
    String NAME_MATCH = "(" + FOLDED_FIRST + LIKE_NAME
        + " OR " + FOLDED_LAST + LIKE_NAME
        + " OR " + FOLDED_FIRST_LAST + LIKE_NAME
        + " OR " + FOLDED_LAST_FIRST + LIKE_NAME
        + " OR (p.middleName IS NOT NULL AND ("
        + FOLDED_MIDDLE + LIKE_NAME
        + " OR " + FOLD_OPEN + "CONCAT(p.firstName, ' ', p.middleName, ' ', p.lastName)" + FOLD_CLOSE + LIKE_NAME
        + " OR " + FOLD_OPEN + "CONCAT(p.lastName, ' ', p.firstName, ' ', p.middleName)" + FOLD_CLOSE + LIKE_NAME
        + " OR " + FOLD_OPEN + "CONCAT(p.firstName, ' ', p.middleName)" + FOLD_CLOSE + LIKE_NAME
        + " OR " + FOLD_OPEN + "CONCAT(p.middleName, ' ', p.lastName)" + FOLD_CLOSE + LIKE_NAME
        + ")))";

    /** {@link #LIKE_NAME} with the escape character spelled out: a typed {@code %} or {@code _} matches as written. */
    String LIKE_NAME_ESCAPED = LIKE_NAME + " ESCAPE '\\'";

    /**
     * {@link #NAME_MATCH} with {@link #LIKE_NAME_ESCAPED} and the stored names in composed form
     * ({@link #NFC_FOLD_OPEN}), review of #1675: for a pattern built by
     * {@link PatientMatchKeys#textContainsPattern}, whose {@code %} and {@code _} are escaped with a backslash.
     * Without the ESCAPE clause the comparison does not read the backslash as an escape and a typed
     * {@code _} matched nothing.
     */
    String NAME_MATCH_ESCAPED = "(" + NFC_FOLD_OPEN + "p.firstName" + NFC_FOLD_CLOSE + LIKE_NAME_ESCAPED
        + " OR " + NFC_FOLD_OPEN + "p.lastName" + NFC_FOLD_CLOSE + LIKE_NAME_ESCAPED
        + " OR " + NFC_FOLD_OPEN + "CONCAT(p.firstName, ' ', p.lastName)" + NFC_FOLD_CLOSE + LIKE_NAME_ESCAPED
        + " OR " + NFC_FOLD_OPEN + "CONCAT(p.lastName, ' ', p.firstName)" + NFC_FOLD_CLOSE + LIKE_NAME_ESCAPED
        + " OR (p.middleName IS NOT NULL AND ("
        + NFC_FOLD_OPEN + "p.middleName" + NFC_FOLD_CLOSE + LIKE_NAME_ESCAPED
        + " OR " + NFC_FOLD_OPEN + "CONCAT(p.firstName, ' ', p.middleName, ' ', p.lastName)" + NFC_FOLD_CLOSE + LIKE_NAME_ESCAPED
        + " OR " + NFC_FOLD_OPEN + "CONCAT(p.lastName, ' ', p.firstName, ' ', p.middleName)" + NFC_FOLD_CLOSE + LIKE_NAME_ESCAPED
        + " OR " + NFC_FOLD_OPEN + "CONCAT(p.firstName, ' ', p.middleName)" + NFC_FOLD_CLOSE + LIKE_NAME_ESCAPED
        + " OR " + NFC_FOLD_OPEN + "CONCAT(p.middleName, ' ', p.lastName)" + NFC_FOLD_CLOSE + LIKE_NAME_ESCAPED
        + ")))";

    /**
     * {@code :namePattern} (built by {@link PatientMatchKeys#nameContainsPattern})
     * against the names in every order of {@link #NAME_MATCH} and the MRN,
     * accents ignored on both sides.
     */
    String NAME_OR_MRN_MATCH = "(:namePattern IS NULL"
        + " OR " + NAME_MATCH
        + " OR LOWER(r.mrn) LIKE :namePattern)";

    /**
     * QA D1239 (round 25): the typed text with its {@code %} wildcards
     * stripped ({@code :namePattern} is {@code %text%}), as a LIKE pattern
     * that matches the text exactly, and as one that matches it at the start.
     */
    String NAME_TERM_EXACT = "SUBSTRING(CAST(:namePattern AS string), 2, LENGTH(CAST(:namePattern AS string)) - 2)";
    /** Closes on {@code text%}: the name starts with the typed text. */
    String NAME_TERM_PREFIX = "SUBSTRING(CAST(:namePattern AS string), 2)";

    /**
     * QA D1239 (round 25): the order of a capped name search. "Awa" filled the
     * picker's eight rows with Sawadogo patients (the text inside their last
     * name) and never offered Awa Kaboré: matches were cut at the page limit
     * in no particular order. A name equal to the text comes first, then a
     * name or a name order that starts with it, then a word of the full name
     * that starts with it, then any other match - all BEFORE the page limit,
     * then by last name, first name and id so pages are stable.
     */
    String NAME_RANK_ORDER = " ORDER BY CASE"
        + " WHEN :namePattern IS NULL THEN 0"
        + " WHEN " + FOLDED_FIRST + LIKE + NAME_TERM_EXACT
        + " OR " + FOLDED_LAST + LIKE + NAME_TERM_EXACT
        + " OR " + FOLDED_FIRST_LAST + LIKE + NAME_TERM_EXACT
        + " OR " + FOLDED_LAST_FIRST + LIKE + NAME_TERM_EXACT
        + " THEN 0"
        + " WHEN " + FOLDED_FIRST + LIKE + NAME_TERM_PREFIX
        + " OR " + FOLDED_LAST + LIKE + NAME_TERM_PREFIX
        + " OR (p.middleName IS NOT NULL AND " + FOLDED_MIDDLE + LIKE + NAME_TERM_PREFIX + ")"
        + " THEN 1"
        + " WHEN " + FOLD_OPEN + "CONCAT(' ', p.firstName, ' ', COALESCE(p.middleName, ''), ' ', p.lastName)" + FOLD_CLOSE
        + " LIKE CONCAT('% ', " + NAME_TERM_PREFIX + ")"
        + " THEN 2"
        + " ELSE 3 END, p.lastName, p.firstName, p.id";

    /**
     * The registration side of a patient search: an active registration in
     * scope (tenant clause and optional hospital), with the MRN filters. An
     * EXISTS rather than a join, so the search needs no DISTINCT and can be
     * ordered by {@link #NAME_RANK_ORDER} (PostgreSQL refuses ORDER BY
     * expressions outside a DISTINCT select list).
     */
    String REGISTRATION_IN_SCOPE_OPEN = " EXISTS (SELECT 1 FROM PatientHospitalRegistration r"
        + " WHERE r.patient = p AND r.active = true"
        + " AND (:hospitalId IS NULL OR r.hospital.id = :hospitalId)"
        + " AND (:#{@tenantContext.isGlobalView()} = true OR ("
        + "(p.hospitalId IS NOT NULL AND p.hospitalId IN :#{@tenantContext.effectiveHospitalIds()})"
        + " OR (r.hospital.id IS NOT NULL AND r.hospital.id IN :#{@tenantContext.effectiveHospitalIds()})))";

    /** {@code p.phoneNumberPrimary} reduced to its digits ("+226 70-00.10/02" becomes "22670001002"). */
    String PRIMARY_PHONE_DIGITS =
        PatientMatchKeys.DIGITS_SQL_OPEN + "p.phoneNumberPrimary" + PatientMatchKeys.DIGITS_SQL_CLOSE;
    /** {@code p.phoneNumberSecondary} reduced to its digits. */
    String SECONDARY_PHONE_DIGITS =
        PatientMatchKeys.DIGITS_SQL_OPEN + "p.phoneNumberSecondary" + PatientMatchKeys.DIGITS_SQL_CLOSE;

    /**
     * {@code :phonePattern} (built by {@link PatientMatchKeys#phoneContainsPattern})
     * against the digits of either number, however it was stored. A record of another organisation than the
     * caller's is never found by its numbers or its address ({@link PatientContactMatch}).
     */
    String PHONE_MATCH = "(:phonePattern IS NULL"
        + " OR (" + PatientContactMatch.OF_OWN_ORGANISATION
        + " AND (" + PRIMARY_PHONE_DIGITS + " LIKE :phonePattern"
        + " OR " + SECONDARY_PHONE_DIGITS + " LIKE :phonePattern)))";

    /**
     * {@code :emailPattern} (the lower-cased address inside {@code %…%}) against the e-mail address.
     */
    String EMAIL_MATCH = "(:emailPattern IS NULL"
        + " OR (" + PatientContactMatch.OF_OWN_ORGANISATION + " AND LOWER(p.email) LIKE :emailPattern))";

    /**
     * Extended search for patients by MRN, name, DOB, phone, email, hospital, and active status.
     */
    @Query(
        value = """
        SELECT p FROM Patient p
        WHERE """ + REGISTRATION_IN_SCOPE_OPEN + """
              AND (:mrn IS NULL OR r.mrn = :mrn)
              AND """ + NAME_OR_MRN_MATCH + """
          )
          AND (:dob IS NULL OR CAST(p.dateOfBirth AS string) = :dob)
          AND """ + PHONE_MATCH + """
          AND """ + EMAIL_MATCH + """
          AND (:active IS NULL OR p.active = :active)
        """ + NAME_RANK_ORDER,
        countQuery = """
        SELECT COUNT(p) FROM Patient p
        WHERE """ + REGISTRATION_IN_SCOPE_OPEN + """
              AND (:mrn IS NULL OR r.mrn = :mrn)
              AND """ + NAME_OR_MRN_MATCH + """
          )
          AND (:dob IS NULL OR CAST(p.dateOfBirth AS string) = :dob)
          AND """ + PHONE_MATCH + """
          AND """ + EMAIL_MATCH + """
          AND (:active IS NULL OR p.active = :active)
        """
    )
  @SuppressWarnings("java:S107")
  Page<Patient> plainSearchPatientsExtended(
    @Param("mrn") String mrn,
    @Param("namePattern") String namePattern,
    @Param("dob") String dob,
  @Param("phonePattern") String phonePattern,
    @Param("emailPattern") String emailPattern,
        @Param("hospitalId") UUID hospitalId,
        @Param("active") Boolean active,
        Pageable pageable
    );

    /**
     * Extended search for patients by MRN, name, DOB, phone, email, hospital, and active status.
     *
     * <p>Read through the indexes ({@link PatientIndexSearch}): a name is matched by the start of its
     * words, a phone number and an e-mail address whole; at most
     * {@value PatientIndexSearch#CANDIDATE_CAP} candidates are read, and the page says when there
     * were more ({@link PatientSearchPage#refine()}).
     *
     * @param namePattern  built by {@link PatientMatchKeys#nameContainsPattern}
     * @param phonePattern built by {@link PatientMatchKeys#phoneContainsPattern}
     * @param emailPattern the lower-cased address inside {@code %…%}
     */
    @SuppressWarnings("java:S107")
    default Page<Patient> searchPatientsExtended(String mrn, String namePattern, String dob, String phonePattern,
                                                 String emailPattern, UUID hospitalId, Boolean active,
                                                 Pageable pageable) {
        if (PatientIndexReads.on()) {
            return PatientIndexSearch.search(this, new PatientIndexSearch.Terms(mrn,
                PatientMatchKeys.containsPatternTerm(namePattern), dob,
                PatientMatchKeys.containsPatternTerm(phonePattern),
                PatientMatchKeys.containsPatternTerm(emailPattern), hospitalId, active), pageable);
        }
        return plainSearchPatientsExtended(mrn, namePattern, dob, phonePattern, emailPattern, hospitalId, active,
            pageable);
    }

    // -- The index side of the search: candidate ids (PatientIndexCandidates), then the rows --

    /** The patients that hold one of these name search tokens. */
    String HOLDS_TOKEN = "p.id IN (SELECT t.patientId FROM PatientSearchToken t WHERE t.token IN ";

    /**
     * The patients in scope with no criterion at all, newest first: an unbounded list is paged by the
     * database and cannot be put in name order there.
     */
    @Query(value = "SELECT p FROM Patient p WHERE" + REGISTRATION_IN_SCOPE_OPEN + ")"
            + " AND (:active IS NULL OR p.active = :active) ORDER BY p.createdAt DESC, p.id",
        countQuery = "SELECT COUNT(p) FROM Patient p WHERE" + REGISTRATION_IN_SCOPE_OPEN + ")"
            + " AND (:active IS NULL OR p.active = :active)")
    Page<Patient> indexedListNewestFirst(@Param("hospitalId") UUID hospitalId, @Param("active") Boolean active,
                                         Pageable pageable);

    /** The candidates of an indexed search, read as rows. No scope of its own: the ids carry it. */
    @Query("SELECT p FROM Patient p WHERE p.id IN :ids")
    List<Patient> findCandidatesByIdIn(@Param("ids") Collection<UUID> ids);

    /** The entries a lookup compares for each of the given values, under every index key. */
    private static Set<String> entriesOf(Label label, Collection<String> values) {
        Set<String> entries = new LinkedHashSet<>();
        for (String value : values) {
            entries.addAll(BlindIndex.candidates(label, value));
        }
        return entries;
    }

    /**
     * The patients one of whose registrations, at any hospital, holds this record number (MRN) as it
     * is written.
     *
     * <p>With an index key the registrations are found through the blind-index entries of the number
     * (and, until the numbers are stored encrypted, through the column too), and a patient is kept
     * when a registration holds exactly the number asked for. With no index key the column is
     * compared, as before.
     */
    default List<Patient> findByMrn(String mrn) {
        if (!BlindIndex.isConfigured()) {
            return plainFindByMrn(mrn);
        }
        Set<UUID> holders = patientIdsHoldingRecordNumber(mrn);
        return holders.isEmpty() ? List.of() : findAllById(holders);
    }

    /** {@link #findByMrn} by comparing the column: the query it always was. */
    @Query("SELECT p FROM Patient p JOIN p.hospitalRegistrations r WHERE r.mrn = :mrn")
    List<Patient> plainFindByMrn(@Param("mrn") String mrn);

    // QA D926/D942: a number may be shared (a child carries the mother's
    // phone, and the database has no unique constraint), so no lookup by
    // number is single-result: these return the first holder, never throw.
    default Optional<Patient> findFirstByPhoneNumberPrimary(String phoneNumberPrimary) {
        if (PatientIndexReads.on()) {
            return findAllByPhoneNumberPrimary(phoneNumberPrimary).stream().findFirst();
        }
        return findFirstPlaintextByPhoneNumberPrimary(phoneNumberPrimary);
    }

    Optional<Patient> findFirstPlaintextByPhoneNumberPrimary(String phoneNumberPrimary);

    /** Every holder of a number stored exactly so (a short or legacy value; review round 10). */
    default List<Patient> findAllByPhoneNumberPrimary(String phoneNumberPrimary) {
        if (PatientIndexReads.on()) {
            // The entry finds every spelling of the number; "stored exactly so" is decided on the value.
            Set<String> entries = entriesOf(Label.PATIENT_PHONE_E164, nonNull(phoneNumberPrimary));
            return entries.isEmpty() ? List.of() : findAllByPhonePrimaryE164BidxInOrderByCreatedAtDescIdAsc(entries)
                .stream().filter(p -> phoneNumberPrimary.equals(p.getPhoneNumberPrimary())).toList();
        }
        return findAllPlaintextByPhoneNumberPrimary(phoneNumberPrimary);
    }

    List<Patient> findAllPlaintextByPhoneNumberPrimary(String phoneNumberPrimary);

    List<Patient> findAllByPhonePrimaryE164BidxInOrderByCreatedAtDescIdAsc(Collection<String> entries);

    default List<Patient> findAllByPhoneNumberSecondary(String phoneNumberSecondary) {
        if (PatientIndexReads.on()) {
            Set<String> entries = entriesOf(Label.PATIENT_PHONE_E164, nonNull(phoneNumberSecondary));
            return entries.isEmpty() ? List.of() : findAllByPhoneSecondaryE164BidxInOrderByCreatedAtDescIdAsc(entries)
                .stream().filter(p -> phoneNumberSecondary.equals(p.getPhoneNumberSecondary())).toList();
        }
        return findAllPlaintextByPhoneNumberSecondary(phoneNumberSecondary);
    }

    List<Patient> findAllPlaintextByPhoneNumberSecondary(String phoneNumberSecondary);

    List<Patient> findAllByPhoneSecondaryE164BidxInOrderByCreatedAtDescIdAsc(Collection<String> entries);

    /** The value alone, or nothing when there is none. */
    private static List<String> nonNull(String value) {
        return value == null ? List.of() : List.of(value);
    }

    /** Whether a record outside the caller’s account already uses a form of the number. */
    default boolean phoneOnOtherRecord(Collection<String> forms, UUID owner) {
        if (PatientIndexReads.on()) {
            Set<String> entries = entriesOf(Label.PATIENT_PHONE_E164, forms);
            return !entries.isEmpty() && indexedPhoneOnOtherRecord(entries, owner);
        }
        return plainPhoneOnOtherRecord(forms, owner);
    }

    @Query("select (count(p) > 0) from Patient p left join p.user u where p.phoneNumberPrimary in :forms and (u.id is null or u.id <> :owner)")
    boolean plainPhoneOnOtherRecord(@Param("forms") Collection<String> forms, @Param("owner") UUID owner);

    @Query("select (count(p) > 0) from Patient p left join p.user u where p.phonePrimaryE164Bidx in :entries and (u.id is null or u.id <> :owner)")
    boolean indexedPhoneOnOtherRecord(@Param("entries") Collection<String> entries, @Param("owner") UUID owner);

    /** Whether a patient other than {@code id} holds this primary number. */
    default boolean existsByPhoneNumberPrimaryAndIdNot(String phoneNumberPrimary, UUID id) {
        if (PatientIndexReads.on()) {
            Set<String> entries = entriesOf(Label.PATIENT_PHONE_E164, nonNull(phoneNumberPrimary));
            return !entries.isEmpty() && existsByPhonePrimaryE164BidxInAndIdNot(entries, id);
        }
        return existsPlaintextByPhoneNumberPrimaryAndIdNot(phoneNumberPrimary, id);
    }

    boolean existsPlaintextByPhoneNumberPrimaryAndIdNot(String phoneNumberPrimary, UUID id);

    boolean existsByPhonePrimaryE164BidxInAndIdNot(Collection<String> entries, UUID id);

    /** Another patient already holds this e-mail, in any letter case (QA D113). */
    default boolean existsEmailOnOtherPatient(String email, UUID id) {
        if (PatientIndexReads.on()) {
            Set<String> entries = entriesOf(Label.PATIENT_EMAIL, nonNull(email));
            return !entries.isEmpty() && existsByEmailBidxInAndIdNot(entries, id);
        }
        return plainExistsEmailOnOtherPatient(email, id);
    }

    @Query("SELECT COUNT(p) > 0 FROM Patient p WHERE LOWER(p.email) = LOWER(CAST(:email AS string)) AND p.id <> :id")
    boolean plainExistsEmailOnOtherPatient(@Param("email") String email, @Param("id") UUID id);

    boolean existsByEmailBidxInAndIdNot(Collection<String> entries, UUID id);

    Optional<Patient> findByUserId(UUID userId);

    /**
     * QA D1064: the patients born on {@code dateOfBirth} registered at any
     * hospital of {@code organizationId} - the candidates a registration's
     * same-name-and-birth-date match is decided among (names compared in Java,
     * accent-folded, by PatientMatchKeys.sameIdentity).
     */
    @Query("SELECT DISTINCT p FROM Patient p JOIN p.hospitalRegistrations r "
        + "WHERE p.dateOfBirth = :birthDate AND r.hospital.organization.id = :organizationId")
    List<Patient> findByDateOfBirthInOrganization(@Param("birthDate") java.time.LocalDate dateOfBirth,
                                                  @Param("organizationId") UUID organizationId);

    /**
     * Is this patient row one of the ones linked to this user account?
     *
     * <p>The question every "is this record the caller’s" check actually asks,
     * answered without loading the row. Two reasons it is shaped this way
     * rather than as {@link #findByUserId}:
     *
     * <ul>
     *   <li>{@code findByUserId} is a single-result query, and
     *       {@code V113__patients_user_id_integrity.sql} deliberately falls
     *       back to a plain index instead of failing the deploy when a tenant
     *       already carries duplicate {@code user_id} rows. On such a tenant
     *       the single-result form throws
     *       {@code IncorrectResultSizeDataAccessException} — a 500 where an
     *       authorisation check owes a decision. This form cannot, however
     *       many rows there are.</li>
     *   <li>Materialising a {@code Patient} decrypts every PHI column through
     *       {@code EncryptedStringConverter}. An authorisation check has no
     *       business reading a name to compare two UUIDs.</li>
     * </ul>
     */
    boolean existsByIdAndUserId(UUID id, UUID userId);

    /**
     * Does any patient row point at this user account? Same shape, and same
     * reasons, as {@link #existsByIdAndUserId}: an authorisation check must not
     * throw on duplicate rows nor decrypt a name to answer yes or no.
     */
    @Query("SELECT (COUNT(p) > 0) FROM Patient p WHERE p.user.id = :userId")
    boolean existsByUserId(@Param("userId") UUID userId);

    /**
     * QA r73 D3702: the patient rows of an account, ids only (an audit row needs the id, never a decrypted
     * name), in a stable order so a tenant carrying duplicate rows (V113) still answers deterministically.
     */
    @Query("SELECT p.id FROM Patient p WHERE p.user.id = :userId ORDER BY p.id")
    List<UUID> findIdsByUserId(@Param("userId") UUID userId);

    /**
     * The records of one account, not narrowed to the caller's hospitals: for a change decided on the
     * account itself (its phone), which each of its records must see ({@code PatientPrimaryPhoneService}).
     */
    @Query("SELECT p FROM Patient p WHERE p.user.id = :userId ORDER BY p.id")
    List<Patient> findAllOfAccount(@Param("userId") UUID userId);

    /**
     * QA D4803 (r82): whether a patient row of this account was born after {@code bornAfter} (so is younger than the
     * age that date marks). Ids and dates only: the guardian check never decrypts a name.
     */
    @Query("SELECT (COUNT(p) > 0) FROM Patient p WHERE p.user.id = :userId AND p.dateOfBirth > :bornAfter")
    boolean existsByUserIdBornAfter(@Param("userId") UUID userId, @Param("bornAfter") java.time.LocalDate bornAfter);

    /**
     * QA D819: is this account already the login of a patient record other
     * than {@code patientId}? Same shape as {@link #existsByUserId}.
     */
    boolean existsByUser_IdAndIdNot(UUID userId, UUID patientId);

    /**
     * Fetches a Patient by primary key WITHOUT tenant-scope filtering.
     * <p>
     * Since E9 #57 the tenant-scoped {@code findById} (via
     * {@code TenantAwareJpaRepository}) scopes a patient by their
     * registrations, so a patient registered at a second hospital is found
     * there. Before that it keyed on {@code Patient.hospitalId}, the FIRST
     * hospital, and missed them — the reason this bypass exists.
     * <p>
     * It stays for callers that resolve the patient first and authorise
     * separately (a registration check, {@code PatientChartAccess}, a
     * super-admin global view). Callers <b>must</b> enforce access control
     * themselves when they use it.
     */
    @Query("SELECT p FROM Patient p WHERE p.id = :id")
    Optional<Patient> findByIdUnscoped(@Param("id") UUID id);

    /**
     * QA D3863: the chart-restriction flag alone (E8 #54), for the central
     * restricted-chart gate. Unscoped like {@link #findByIdUnscoped}: the gate
     * only ever narrows what a caller receives.
     */
    @Query("SELECT p.chartRestricted FROM Patient p WHERE p.id = :id")
    Optional<Boolean> findChartRestrictedById(@Param("id") UUID id);

    /** QA D3863: the restricted charts among {@code ids} (one query per response the gate masks). */
    @Query("SELECT p.id FROM Patient p WHERE p.id IN :ids AND p.chartRestricted = true")
    List<UUID> findChartRestrictedIdsAmong(@Param("ids") Collection<UUID> ids);

    /** QA D3863: is any chart restricted at all? The gate skips every response while none is (V368 index). */
    @Query("SELECT COUNT(p) > 0 FROM Patient p WHERE p.chartRestricted = true")
    boolean existsAnyChartRestricted();

    /** Consent provenance needs only the account id, and only for a registration at the delivery's hospital. */
    @Query("select p.user.id from Patient p where p.id = :patientId and exists "
        + "(select r.id from PatientHospitalRegistration r where r.patient.id = p.id and r.hospital.id = :hospitalId)")
    Optional<UUID> findNotificationAccountScoped(@Param("patientId") UUID patientId, @Param("hospitalId") UUID hospitalId);

    /** A patient id and the id of the patient's own account; nothing decrypted. */
    interface PatientAccountId {
        UUID getPatientId();
        UUID getAccountId();
    }

    /**
     * QA r73 D3700: the same scoped projection as {@link #findNotificationAccountScoped} for a page of deliveries,
     * so a refusal the patient recorded can be shown as the patient's own.
     */
    @Query("select p.id as patientId, p.user.id as accountId from Patient p where p.id in :patientIds and exists "
        + "(select r.id from PatientHospitalRegistration r where r.patient.id = p.id and r.hospital.id = :hospitalId)")
    List<PatientAccountId> findNotificationAccountsScoped(@Param("patientIds") Collection<UUID> patientIds,
                                                          @Param("hospitalId") UUID hospitalId);

    /**
     * QA D624 (user decision): would the caller's patient search find this
     * patient? The same tenant clause as {@link #searchPatientsExtended}: an
     * active registration, global view for an unpinned super-admin, otherwise
     * a registration (or home hospital) among the caller's readable hospitals.
     * Break-the-glass answers an id outside this scope exactly like an unknown
     * one, so it reveals nothing the search does not already show.
     */
    @Query("""
        SELECT CASE WHEN COUNT(r) > 0 THEN true ELSE false END
        FROM PatientHospitalRegistration r JOIN r.patient p
        WHERE p.id = :patientId
          AND r.active = true
          AND (
                :#{@tenantContext.isGlobalView()} = true OR (
                  :#{@tenantContext.hasHospitalScope()} = true AND (
                    (p.hospitalId IS NOT NULL AND p.hospitalId IN :#{@tenantContext.effectiveHospitalIdsOrNone()})
                    OR (r.hospital.id IS NOT NULL AND r.hospital.id IN :#{@tenantContext.effectiveHospitalIdsOrNone()})
                  )
                )
              )
        """)
    boolean isFindableByPatientSearch(@Param("patientId") UUID patientId);

    /**
     * QA D304: row lock on the patient, so two concurrent admissions of the
     * same patient serialise and the second sees the first's open stay.
     * Same access rule as {@link #findByIdUnscoped(UUID)}.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Patient p WHERE p.id = :id")
    Optional<Patient> lockByIdUnscoped(@Param("id") UUID id);

  List<Patient> findByActive(boolean active);

    /**
     * QA D943: first name OR last name contains the typed text, accents and
     * case ignored on both sides (the EMPI matcher's name block and the audit
     * resource-name lookup). An empty text matches every name, as the derived
     * query it replaces did; a '%' or '_' in the text is a literal character,
     * escaped as the derived query escaped it (review round 14).
     */
    @Query("SELECT p FROM Patient p WHERE "
        + FOLD_OPEN + "p.firstName" + FOLD_CLOSE + " LIKE CONCAT('%', "
        + FOLD_OPEN + PatientMatchKeys.LIKE_ESCAPE_SQL_OPEN + "CAST(:firstName AS string)" + PatientMatchKeys.LIKE_ESCAPE_SQL_CLOSE
        + FOLD_CLOSE + ", '%')"
        + " OR " + FOLD_OPEN + "p.lastName" + FOLD_CLOSE + " LIKE CONCAT('%', "
        + FOLD_OPEN + PatientMatchKeys.LIKE_ESCAPE_SQL_OPEN + "CAST(:lastName AS string)" + PatientMatchKeys.LIKE_ESCAPE_SQL_CLOSE
        + FOLD_CLOSE + ", '%')")
    List<Patient> plainFindByFirstNameContainingOrLastNameContaining(
        @Param("firstName") String firstName, @Param("lastName") String lastName);

    /**
     * The patients whose first or last name contains the typed text (the EMPI matcher's name block and
     * the audit resource-name lookup).
     *
     * <p>Read through the name search tokens: see {@link #findNameBlock}, whose patients these are.
     * A caller that has to know whether the block was cut asks {@link #findNameBlock} itself.
     */
    default List<Patient> findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase(String firstName,
                                                                                            String lastName) {
        return findNameBlock(firstName, lastName).patients();
    }

    /**
     * The EMPI matcher's name block: the patients to score against a first and a last name.
     *
     * <p>Read through the name search tokens, the closest by name first: with both names, the patients
     * that hold a word of each, then those that hold a word starting like each (its first
     * {@value com.example.hms.security.index.PatientSearchIndex#MIN_PREFIX} letters, so a spelling that
     * differs after them is still scored), then those that hold a word of either; with one name, its
     * words and the words that start like them. At most {@value PatientIndexSearch#BLOCK_CAP}, in the
     * order of the patients' ids within a step, and the block says when it was cut. A blank text names
     * nobody.
     *
     * <p>Compared with the columns, the block is everything the columns give and is never cut.
     */
    default PatientNameBlock findNameBlock(String firstName, String lastName) {
        return findNameBlock(firstName, lastName, null);
    }

    /**
     * {@link #findNameBlock(String, String)} for a caller that keeps only the patients of one hospital.
     *
     * <p>Read through the name search tokens, the block is taken among the patients with an active
     * registration at that hospital, so its {@value PatientIndexSearch#BLOCK_CAP} places go to patients
     * the caller can use. Compared with the columns, the block is everything the columns give, at every
     * hospital, as it always was: the caller keeps its own.
     *
     * @param hospitalId the hospital whose patients the caller keeps; {@code null} for every hospital
     */
    default PatientNameBlock findNameBlock(String firstName, String lastName, UUID hospitalId) {
        if (PatientIndexReads.on()) {
            return PatientIndexSearch.nameBlock(this, firstName, lastName, hospitalId);
        }
        return new PatientNameBlock(plainFindByFirstNameContainingOrLastNameContaining(firstName, lastName), false);
    }

    /** An active registration of the patient at the hospital. */
    String REGISTERED_AT = " AND EXISTS (SELECT 1 FROM PatientHospitalRegistration r WHERE r.patient.id = p.id"
        + " AND r.active = true AND r.hospital.id = :hospitalId)";

    /** {@link #findAllHoldingToken} among the patients with an active registration at the hospital. */
    @Query("SELECT p FROM Patient p WHERE " + HOLDS_TOKEN + ":tokens)" + REGISTERED_AT + " ORDER BY p.id")
    List<Patient> findAllHoldingTokenAt(@Param("tokens") Collection<String> tokens,
                                        @Param("hospitalId") UUID hospitalId, Pageable pageable);

    /** {@link #findAllHoldingBothTokens} among the patients with an active registration at the hospital. */
    @Query("SELECT p FROM Patient p WHERE " + HOLDS_TOKEN + ":tokens)"
        + " AND p.id IN (SELECT o.patientId FROM PatientSearchToken o WHERE o.token IN :others)"
        + REGISTERED_AT + " ORDER BY p.id")
    List<Patient> findAllHoldingBothTokensAt(@Param("tokens") Collection<String> tokens,
                                             @Param("others") Collection<String> others,
                                             @Param("hospitalId") UUID hospitalId, Pageable pageable);

    /** The patients that hold one of these name search tokens, in the order of their ids. */
    @Query("SELECT p FROM Patient p WHERE " + HOLDS_TOKEN + ":tokens) ORDER BY p.id")
    List<Patient> findAllHoldingToken(@Param("tokens") Collection<String> tokens, Pageable pageable);

    /** The patients that hold one of these name search tokens and one of those, in the order of their ids. */
    @Query("SELECT p FROM Patient p WHERE " + HOLDS_TOKEN + ":tokens)"
        + " AND p.id IN (SELECT o.patientId FROM PatientSearchToken o WHERE o.token IN :others) ORDER BY p.id")
    List<Patient> findAllHoldingBothTokens(@Param("tokens") Collection<String> tokens,
                                           @Param("others") Collection<String> others, Pageable pageable);

    /** The patients at this e-mail address; read through the index, the whole address only. */
    default List<Patient> findByEmailContainingIgnoreCase(String email) {
        if (PatientIndexReads.on()) {
            return findAllByEmailIgnoreCase(email);
        }
        return findPlaintextByEmailContainingIgnoreCase(email);
    }

    List<Patient> findPlaintextByEmailContainingIgnoreCase(String email);

    // ── Registration-time exact matchers (cross-hospital by design) ──────────
    // Derived finders bypass tenant scoping: a receptionist at hospital B must be
    // able to discover that the person standing at the desk already exists at
    // hospital A, so the record can be LINKED instead of duplicated. Callers must
    // only expose minimal, masked fields (see RegistrationMatchDTO).
    default List<Patient> findAllByEmailIgnoreCase(String email) {
        if (PatientIndexReads.on()) {
            Set<String> entries = entriesOf(Label.PATIENT_EMAIL, nonNull(email));
            return entries.isEmpty() ? List.of() : findAllByEmailBidxInOrderByCreatedAtDescIdAsc(entries);
        }
        return findAllPlaintextByEmailIgnoreCase(email);
    }

    List<Patient> findAllPlaintextByEmailIgnoreCase(String email);

    List<Patient> findAllByEmailBidxInOrderByCreatedAtDescIdAsc(Collection<String> entries);

    /**
     * QA D942: every patient whose primary or secondary number ends with
     * {@code subscriberPattern} ({@code "%" + the eight national digits}),
     * however the number was stored ("70001002", "+22670001002",
     * "70 00 10 02"). Cross-hospital by design, like the matchers above.
     */
    @Query("SELECT p FROM Patient p WHERE " + PRIMARY_PHONE_DIGITS + " LIKE :subscriberPattern"
        + " OR " + SECONDARY_PHONE_DIGITS + " LIKE :subscriberPattern ORDER BY p.createdAt DESC, p.id")
    List<Patient> plainFindAllByPhoneSubscriber(@Param("subscriberPattern") String subscriberPattern,
                                                Pageable pageable);

    /**
     * Every patient whose primary or secondary number has these eight national digits.
     *
     * @param subscriberPattern {@code "%" + the eight national digits}
     */
    default List<Patient> findAllByPhoneSubscriber(String subscriberPattern, Pageable pageable) {
        if (PatientIndexReads.on()) {
            Set<String> entries = subscriberEntries(subscriberPattern);
            return entries.isEmpty() ? List.of() : indexedFindAllByPhoneSubscriber(entries, pageable);
        }
        return plainFindAllByPhoneSubscriber(subscriberPattern, pageable);
    }

    @Query("SELECT p FROM Patient p WHERE p.phonePrimarySub8Bidx IN :entries"
        + " OR p.phoneSecondarySub8Bidx IN :entries ORDER BY p.createdAt DESC, p.id")
    List<Patient> indexedFindAllByPhoneSubscriber(@Param("entries") Collection<String> entries, Pageable pageable);

    /** The subscriber entries of {@code "%" + key}: the caller's key, hashed as it is (QA R109-01). */
    private static Set<String> subscriberEntries(String subscriberPattern) {
        String key = subscriberPattern == null ? null : subscriberPattern.replace("%", "");
        return new LinkedHashSet<>(BlindIndex.candidatesOfKey(Label.PATIENT_PHONE_SUB8, key));
    }

    /**
     * {@link #findAllByPhoneSubscriber} at one hospital (an active
     * registration there): the duplicate check's candidates, so a number
     * shared across the country cannot crowd this hospital's patient out of
     * the capped page.
     */
    @Query("SELECT DISTINCT p FROM Patient p JOIN p.hospitalRegistrations r"
        + " WHERE r.hospital.id = :hospitalId AND r.active = true"
        + " AND (" + PRIMARY_PHONE_DIGITS + " LIKE :subscriberPattern"
        + " OR " + SECONDARY_PHONE_DIGITS + " LIKE :subscriberPattern) ORDER BY p.createdAt DESC, p.id")
    List<Patient> plainFindAllByPhoneSubscriberAtHospital(@Param("subscriberPattern") String subscriberPattern,
                                                          @Param("hospitalId") UUID hospitalId,
                                                          Pageable pageable);

    /** {@link #findAllByPhoneSubscriber} at one hospital (an active registration there). */
    default List<Patient> findAllByPhoneSubscriberAtHospital(String subscriberPattern, UUID hospitalId,
                                                             Pageable pageable) {
        if (PatientIndexReads.on()) {
            Set<String> entries = subscriberEntries(subscriberPattern);
            return entries.isEmpty() ? List.of()
                : indexedFindAllByPhoneSubscriberAtHospital(entries, hospitalId, pageable);
        }
        return plainFindAllByPhoneSubscriberAtHospital(subscriberPattern, hospitalId, pageable);
    }

    @Query("SELECT DISTINCT p FROM Patient p JOIN p.hospitalRegistrations r"
        + " WHERE r.hospital.id = :hospitalId AND r.active = true"
        + " AND (p.phonePrimarySub8Bidx IN :entries OR p.phoneSecondarySub8Bidx IN :entries)"
        + " ORDER BY p.createdAt DESC, p.id")
    List<Patient> indexedFindAllByPhoneSubscriberAtHospital(@Param("entries") Collection<String> entries,
                                                            @Param("hospitalId") UUID hospitalId,
                                                            Pageable pageable);

    /** The candidate cap of {@link #findAllByPhoneSubscriber}: a shared number never loads a crowd. */
    int PHONE_SUBSCRIBER_CAP = 50;

    /**
     * QA D2520 (r65): the active patients of one hospital (an active
     * registration there) born between two days, inclusive: the candidates a
     * near spelling of a name is compared with (in Java, by
     * PatientMatchKeys.similarName), since a LIKE on the name cannot find
     * « Awa TestDialo » from « Awa TestDiallo ».
     */
    @Query("SELECT DISTINCT p FROM Patient p JOIN p.hospitalRegistrations r"
        + " WHERE r.hospital.id = :hospitalId AND r.active = true AND p.active = true"
        + " AND p.dateOfBirth BETWEEN :bornFrom AND :bornTo ORDER BY p.createdAt DESC, p.id")
    List<Patient> findActiveBornBetweenAtHospital(@Param("bornFrom") java.time.LocalDate bornFrom,
                                                  @Param("bornTo") java.time.LocalDate bornTo,
                                                  @Param("hospitalId") UUID hospitalId,
                                                  Pageable pageable);

    /** Same-family/same-DOB candidates are targeted before the general birth-date cap. */
    @Query("SELECT DISTINCT p FROM Patient p JOIN p.hospitalRegistrations r"
        + " WHERE r.hospital.id = :hospitalId AND r.active = true AND p.active = true"
        + " AND p.dateOfBirth = :bornOn AND " + PatientMatchKeys.COMPACT_FAMILY_SQL_OPEN
        + FOLD_OPEN + "p.lastName" + FOLD_CLOSE + PatientMatchKeys.COMPACT_FAMILY_SQL_CLOSE + " IN :familyKeys"
        + " ORDER BY p.createdAt DESC, p.id")
    List<Patient> plainFindActiveFamilyBornAtHospital(@Param("familyKeys") java.util.Set<String> familyKeys,
            @Param("bornOn") java.time.LocalDate bornOn, @Param("hospitalId") UUID hospitalId, Pageable pageable);

    /** Same-family/same-DOB candidates are targeted before the general birth-date cap. */
    default List<Patient> findActiveFamilyBornAtHospital(Set<String> familyKeys, java.time.LocalDate bornOn,
                                                         UUID hospitalId, Pageable pageable) {
        if (PatientIndexReads.on()) {
            Set<String> entries = entriesOf(Label.PATIENT_FAMILY_KEY, familyKeys);
            return entries.isEmpty() ? List.of()
                : indexedFindActiveFamilyBornAtHospital(entries, bornOn, hospitalId, pageable);
        }
        return plainFindActiveFamilyBornAtHospital(familyKeys, bornOn, hospitalId, pageable);
    }

    @Query("SELECT DISTINCT p FROM Patient p JOIN p.hospitalRegistrations r"
        + " WHERE r.hospital.id = :hospitalId AND r.active = true AND p.active = true"
        + " AND p.dateOfBirth = :bornOn AND p.familyKeyBidx IN :entries"
        + " ORDER BY p.createdAt DESC, p.id")
    List<Patient> indexedFindActiveFamilyBornAtHospital(@Param("entries") Collection<String> entries,
            @Param("bornOn") java.time.LocalDate bornOn, @Param("hospitalId") UUID hospitalId, Pageable pageable);

    int FAMILY_DOB_CAP = 50;

    /** The candidate cap of {@link #findActiveBornBetweenAtHospital}: three birth days at one hospital. */
    int BORN_NEAR_CAP = 200;

    /**
     * Retrieves all patients registered to a specific hospital with active registrations.
     */
    @Query("""
        SELECT p FROM Patient p
        JOIN p.hospitalRegistrations r
        WHERE r.hospital.id = :hospitalId AND r.active = true
    """)
    List<Patient> findByHospitalId(@Param("hospitalId") UUID hospitalId);

    @Query(
        value = """
        SELECT DISTINCT p FROM Patient p
        JOIN p.hospitalRegistrations r
        WHERE r.hospital.id = :hospitalId
          AND r.active = true
          AND (:active IS NULL OR p.active = :active)
        """,
        countQuery = """
        SELECT COUNT(DISTINCT p) FROM Patient p
        JOIN p.hospitalRegistrations r
        WHERE r.hospital.id = :hospitalId
          AND r.active = true
          AND (:active IS NULL OR p.active = :active)
        """
    )
    Page<Patient> findPageByHospitalIdAndActive(
        @Param("hospitalId") UUID hospitalId,
        @Param("active") Boolean active,
        Pageable pageable
    );

    /**
     * Retrieves the MRN number for a specific patient in a hospital (if active registration exists).
     */
    @Query("""
        SELECT r.mrn FROM PatientHospitalRegistration r
        WHERE r.patient.id = :patientId AND r.hospital.id = :hospitalId AND r.active = true
    """)
  Optional<String> findMrnForHospital(@Param("patientId") UUID patientId, @Param("hospitalId") UUID hospitalId);


    /** {@link #searchPatientsExtended} by name (or record number) and e-mail address only. */
    default Page<Patient> searchPatients(String namePattern, String emailPattern, UUID hospitalId, Boolean active,
                                         Pageable pageable) {
        return searchPatientsExtended(null, namePattern, null, null, emailPattern, hospitalId, active, pageable);
    }

    Optional<Patient> findByUserUsername(String username);

    // Legacy alias if something still calls findByUsername
  /**
   * @deprecated Prefer {@link #findByUserUsername(String)} to align with naming conventions.
   */
  @Deprecated(forRemoval = false, since = "2025.09")
  @SuppressWarnings("java:S1133")
    @Query("SELECT p FROM Patient p WHERE p.user.username = :username")
    Optional<Patient> findByUsername(String username);

    /**
     * Find patient by username or email (case-insensitive search)
     */
    @Query("""
        SELECT p FROM Patient p
        WHERE LOWER(p.user.username) = LOWER(CAST(:identifier AS string))
        OR (""" + PatientContactMatch.OF_OWN_ORGANISATION + """
            AND LOWER(p.email) = LOWER(CAST(:identifier AS string)))
    """)
    Optional<Patient> plainFindByUsernameOrEmail(@Param("identifier") String identifier);

    /** Find patient by username or email (case-insensitive search). */
    default Optional<Patient> findByUsernameOrEmail(String identifier) {
        if (PatientIndexReads.on()) {
            Set<String> entries = entriesOf(Label.PATIENT_EMAIL, nonNull(identifier));
            return entries.isEmpty() ? indexedFindByUsername(identifier)
                : indexedFindByUsernameOrEmail(identifier, entries);
        }
        return plainFindByUsernameOrEmail(identifier);
    }

    @Query("SELECT p FROM Patient p WHERE LOWER(p.user.username) = LOWER(CAST(:identifier AS string))"
        + " OR (" + PatientContactMatch.OF_OWN_ORGANISATION + " AND p.emailBidx IN :entries)")
    Optional<Patient> indexedFindByUsernameOrEmail(@Param("identifier") String identifier,
                                                   @Param("entries") Collection<String> entries);

    @Query("SELECT p FROM Patient p WHERE LOWER(p.user.username) = LOWER(CAST(:identifier AS string))")
    Optional<Patient> indexedFindByUsername(@Param("identifier") String identifier);

    /**
     * QA CX-002: patients per hospital, by the database (no record is read or decrypted to count it).
     * QA R117-P-01: by active registration, the definition of {@link #findByHospitalId}: a patient of three
     * hospitals counts in each. {@code Patient.hospitalId} is only the first one they were registered at.
     */
    @Query("""
        SELECT r.hospital.id AS ownerId, COUNT(DISTINCT p.id) AS total FROM Patient p
        JOIN p.hospitalRegistrations r WHERE r.active = true
        AND (:hospitalId IS NULL OR r.hospital.id = :hospitalId) GROUP BY r.hospital.id
    """)
    java.util.List<PlatformCountRows.IdCount> countPerHospital(@Param("hospitalId") UUID hospitalId);

    /** The analytics' patient total: one hospital's, or with a null hospital the platform's. */
    @Query("""
        SELECT COUNT(p) FROM Patient p
        WHERE :hospitalId IS NULL OR EXISTS (SELECT 1 FROM PatientHospitalRegistration r
            WHERE r.patient = p AND r.active = true AND r.hospital.id = :hospitalId)
        """)
    long countForAnalytics(@Param("hospitalId") UUID hospitalId);

    /**
     * QA CX-002: new patient records per calendar day of a window, {@code from} included, {@code to} excluded:
     * the network's registration trend. A hospital's own trend reads its registrations
     * ({@code PatientHospitalRegistrationRepository.countRegistrationsPerDay}): a patient created elsewhere
     * last month who registers here today is today's registration here.
     */
    @org.springframework.data.jpa.repository.Query("SELECT CAST(p.createdAt AS LocalDate) AS day, COUNT(p) AS total FROM Patient p "
        + "WHERE p.createdAt >= :from AND p.createdAt < :to GROUP BY CAST(p.createdAt AS LocalDate)")
    java.util.List<PlatformCountRows.DayCount> countRegistrationsPerDay(
        @org.springframework.data.repository.query.Param("from") java.time.LocalDateTime from,
        @org.springframework.data.repository.query.Param("to") java.time.LocalDateTime to);
}
