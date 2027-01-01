package com.example.hms.repository;

import java.util.Collection;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Prescription;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.security.index.PatientSearchTerms;
import com.example.hms.security.index.RegistrationMrnIndex;
import com.example.hms.utility.PatientMatchKeys;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PrescriptionRepository extends JpaRepository<Prescription, UUID> {

    /**
     * QA D1295 class: every order of one visit, in the order written. The
     * discharge reconciliation and the ward-order list read them all; they
     * read an unordered first 100 (or 200) before.
     */
    Pageable EVERY_ORDER_OF_THE_VISIT =
        Pageable.unpaged(org.springframework.data.domain.Sort.by("createdAt", "id"));

    /**
     * SUPER_ADMIN cross-tenant fallback list. Overrides {@link JpaRepository#findAll(Pageable)}
     * so the same {@link EntityGraph} as the hospital-scoped queries is applied — without it
     * the mapper triggers lazy proxy initialisation per row, and any dangling FK
     * (e.g. a Patient hard-deleted while a Prescription still references it) raises
     * {@link jakarta.persistence.EntityNotFoundException} → 500 from
     * {@code GlobalExceptionHandler.handleEntityNotFound}.
     */
    @Override
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    Page<Prescription> findAll(Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    Page<Prescription> findByPatient_Id(UUID patientId, Pageable pageable);

    /**
     * QA D1537 review: one order with what its course status reads (its encounter, the stay it ends
     * with: {@code MedicationCourseStatus}, {@code InpatientOrderEnd}), for a read that maps it outside a
     * transaction (the FHIR MedicationRequest read).
     */
    @EntityGraph(attributePaths = {"patient", "encounter", "hospital"})
    java.util.Optional<Prescription> findWithEncounterById(UUID id);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    Page<Prescription> findByStaff_Id(UUID staffId, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    Page<Prescription> findByEncounter_Id(UUID encounterId, Pageable pageable);

    /**
     * QA D1314: the orders that can be on this hospital's MAR, for the whole
     * ward in one statement: standing, not for home, and either an order that can
     * be of the patient's stay here or one written on an open emergency visit
     * (QA D514, D702). {@code NurseTaskServiceImpl.onWardMar} still decides each
     * row; this is a superset of it ({@code WardLoadPostgresIT}).
     *
     * <p>QA D3941: {@code :orderStatuses} is every status that stands, the
     * pharmacy's supply statuses included, so a supplied ward order stays listed.
     * A status list no longer narrows these rows to the live ones, so the stay
     * does: an order of the stay is filed on its encounter, or written since the
     * admission, or on an emergency visit still open at the admission
     * ({@code InpatientOrderEnd.orderOfStay}). An admitted patient's years of
     * supplied outpatient orders are not read.
     */
    @Query("""
        SELECT p FROM Prescription p
        LEFT JOIN FETCH p.encounter e
        WHERE p.hospital.id = :hospitalId
          AND p.status IN :orderStatuses
          AND p.takeHome = false
          AND (EXISTS (SELECT a.id FROM Admission a
                       WHERE a.patient.id = p.patient.id AND a.hospital.id = :hospitalId
                         AND a.status IN ('ACTIVE', 'ON_LEAVE')
                         AND (e.admissionId = a.id
                              OR p.createdAt IS NULL OR a.admissionDateTime IS NULL
                              OR p.createdAt >= a.admissionDateTime
                              OR (e.encounterType = :emergency
                                  AND (e.checkoutTimestamp IS NULL OR e.checkoutTimestamp >= a.admissionDateTime))))
               OR (e.encounterType = :emergency AND e.status NOT IN :closedVisit))
        """)
    List<Prescription> findWardMarOrders(@Param("hospitalId") UUID hospitalId,
                                         @Param("orderStatuses") Collection<PrescriptionStatus> orderStatuses,
                                         @Param("emergency") com.example.hms.enums.EncounterType emergency,
                                         @Param("closedVisit") Collection<com.example.hms.enums.EncounterStatus> closedVisit);

    /**
     * QA D1314: the search box of the prescription list. The page read every
     * row of the tab into the browser to filter it there: 26,706 statements,
     * 46 s and 3.2 GB allocated on 15,000 rows, for each search. What the box
     * matches: the drug, the patient's name, the prescriber's name (the staff
     * row's, which the list shows first, and the account's), accents ignored. {@code :namePattern} comes from {@code PatientMatchKeys.nameContainsPattern}.
     */
    String SEARCH_JOINS = " LEFT JOIN rx.patient p LEFT JOIN rx.staff s LEFT JOIN s.user u ";
    /**
     * What every comparison of the search box ends with. ESCAPE is spelled out:
     * Hibernate does not leave LIKE on PostgreSQL's default escape, and without
     * it the pattern's escaped {@code %} matched nothing ("Glucose 5%").
     */
    String SEARCH_LIKE = " LIKE :namePattern ESCAPE '\\'";
    /**
     * The prescriber's name in the search box, on the aliases of {@link #SEARCH_JOINS}. An account that
     * is not indexed (every account while no index key is configured) is matched as it always was: the
     * text anywhere in the staff row's name or the account's. An indexed account is matched through its
     * name search tokens, because its name may be stored encrypted and cannot be compared: every typed
     * word must be a word of the name or the start of one, the rule of the staff directory.
     */
    String SEARCH_STAFF_MATCH = "(" + PatientSearchTerms.STAFF_ROW_PLAIN + " AND ("
        + PatientRepository.FOLD_OPEN + "s.name" + PatientRepository.FOLD_CLOSE + SEARCH_LIKE
        + " OR " + PatientRepository.FOLD_OPEN + "CONCAT(COALESCE(u.firstName, ''), ' ', COALESCE(u.lastName, ''))"
        + PatientRepository.FOLD_CLOSE + SEARCH_LIKE + "))"
        + " OR " + PatientSearchTerms.STAFF_NAME_HELD_BY_U;
    /** The folded fields the search box reads, on the aliases of {@link #SEARCH_JOINS}: the patient's columns compared. */
    String SEARCH_MATCH = "(" + PatientRepository.FOLD_OPEN + "rx.medicationName" + PatientRepository.FOLD_CLOSE + SEARCH_LIKE
        + " OR " + PatientRepository.FOLD_OPEN + "CONCAT(p.firstName, ' ', COALESCE(CONCAT(p.middleName, ' '), ''), p.lastName)"
        + PatientRepository.FOLD_CLOSE + SEARCH_LIKE
        + " OR " + PatientRepository.FOLD_OPEN + "CONCAT(p.firstName, ' ', p.lastName)" + PatientRepository.FOLD_CLOSE + SEARCH_LIKE
        + " OR " + PatientRepository.FOLD_OPEN + "CONCAT(p.lastName, ' ', p.firstName)" + PatientRepository.FOLD_CLOSE + SEARCH_LIKE
        + " OR " + SEARCH_STAFF_MATCH + ")";
    /**
     * {@link #SEARCH_MATCH} read through the patients' name search tokens ({@code :terms}): the drug and
     * the prescriber as there, the patient by the start of the words of the name. No patient column is
     * compared.
     */
    String INDEXED_SEARCH_MATCH = "(" + PatientRepository.FOLD_OPEN + "rx.medicationName" + PatientRepository.FOLD_CLOSE + SEARCH_LIKE
        + " OR " + PatientSearchTerms.NAME_HELD_BY_P
        + " OR " + SEARCH_STAFF_MATCH + ")";

    /**
     * Order review: every order that might still be used, under its lock, in id order. A dispense holding the lock
     * finishes first and is read as it left the row; the review service then asks which of them are.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT rx FROM Prescription rx WHERE rx.patient.id = :patientId AND rx.status IN :statuses ORDER BY rx.id")
    List<Prescription> lockUncompletedForReview(@Param("patientId") UUID patientId,
                                                @Param("statuses") java.util.Collection<com.example.hms.enums.PrescriptionStatus> statuses);

    /** Order review: what can replace a held order: written since, not withdrawn. */
    @Query("SELECT rx FROM Prescription rx WHERE rx.patient.id = :patientId AND rx.hospital.id = :hospitalId "
        + "AND rx.createdAt >= :since AND rx.status NOT IN (com.example.hms.enums.PrescriptionStatus.CANCELLED, "
        + "com.example.hms.enums.PrescriptionStatus.DISCONTINUED) ORDER BY rx.createdAt DESC")
    List<Prescription> findWrittenSince(@Param("patientId") UUID patientId, @Param("hospitalId") UUID hospitalId,
                                        @Param("since") java.time.LocalDateTime since);

    // -- The search box of the prescription list --
    // The patient is matched through the name search tokens when patients are read through their
    // indexes (PatientIndexReads.on()), by comparing the name columns as before otherwise: the queries
    // named plain…, which nothing but the default method next to each one calls
    // (BlindIndexQueryGuardTest). Either way the hospital and the statuses are conditions of the one
    // statement that reads the prescriptions, and the database pages it.

    /** What the typed text of {@code :namePattern} is looked up by through the indexes. */
    private static PatientSearchTerms searchTerms(String namePattern) {
        return PatientSearchTerms.ofName(PatientMatchKeys.containsPatternTerm(namePattern));
    }

    /** {@link #searchTerms}, with the typed text also read as a record number at the queue's hospital. */
    private static PatientSearchTerms queueTerms(UUID hospitalId, String namePattern) {
        return searchTerms(namePattern).withRecordNumber(
            RegistrationMrnIndex.candidates(hospitalId, PatientMatchKeys.containsPatternTerm(namePattern)));
    }

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "SELECT rx FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.hospital.id = :hospitalId AND " + SEARCH_MATCH,
        countQuery = "SELECT COUNT(rx) FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.hospital.id = :hospitalId AND " + SEARCH_MATCH)
    Page<Prescription> plainSearchAtHospital(@Param("hospitalId") UUID hospitalId, @Param("namePattern") String namePattern,
        @Param("terms") PatientSearchTerms terms, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "SELECT rx FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.hospital.id = :hospitalId AND " + INDEXED_SEARCH_MATCH,
        countQuery = "SELECT COUNT(rx) FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.hospital.id = :hospitalId AND " + INDEXED_SEARCH_MATCH)
    Page<Prescription> indexedSearchAtHospital(@Param("hospitalId") UUID hospitalId, @Param("namePattern") String namePattern,
        @Param("terms") PatientSearchTerms terms, Pageable pageable);

    /** The search box at one hospital, every status. */
    default Page<Prescription> searchAtHospital(UUID hospitalId, String namePattern, Pageable pageable) {
        PatientSearchTerms terms = searchTerms(namePattern);
        if (PatientIndexReads.on()) {
            return indexedSearchAtHospital(hospitalId, namePattern, terms, pageable);
        }
        return plainSearchAtHospital(hospitalId, namePattern, terms, pageable);
    }

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "SELECT rx FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.hospital.id = :hospitalId AND rx.status IN :statuses AND " + SEARCH_MATCH,
        countQuery = "SELECT COUNT(rx) FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.hospital.id = :hospitalId AND rx.status IN :statuses AND " + SEARCH_MATCH)
    Page<Prescription> plainSearchAtHospitalInStatuses(@Param("hospitalId") UUID hospitalId, @Param("statuses") Collection<PrescriptionStatus> statuses, @Param("namePattern") String namePattern,
        @Param("terms") PatientSearchTerms terms, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "SELECT rx FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.hospital.id = :hospitalId AND rx.status IN :statuses AND " + INDEXED_SEARCH_MATCH,
        countQuery = "SELECT COUNT(rx) FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.hospital.id = :hospitalId AND rx.status IN :statuses AND " + INDEXED_SEARCH_MATCH)
    Page<Prescription> indexedSearchAtHospitalInStatuses(@Param("hospitalId") UUID hospitalId, @Param("statuses") Collection<PrescriptionStatus> statuses, @Param("namePattern") String namePattern,
        @Param("terms") PatientSearchTerms terms, Pageable pageable);

    /** The search box at one hospital, one tab's statuses. */
    default Page<Prescription> searchAtHospitalInStatuses(UUID hospitalId, Collection<PrescriptionStatus> statuses, String namePattern, Pageable pageable) {
        PatientSearchTerms terms = searchTerms(namePattern);
        if (PatientIndexReads.on()) {
            return indexedSearchAtHospitalInStatuses(hospitalId, statuses, namePattern, terms, pageable);
        }
        return plainSearchAtHospitalInStatuses(hospitalId, statuses, namePattern, terms, pageable);
    }

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    @Query(value = "SELECT rx FROM Prescription rx" + SEARCH_JOINS + "WHERE " + SEARCH_MATCH,
        countQuery = "SELECT COUNT(rx) FROM Prescription rx" + SEARCH_JOINS + "WHERE " + SEARCH_MATCH)
    Page<Prescription> plainSearchEveryHospital(@Param("namePattern") String namePattern,
        @Param("terms") PatientSearchTerms terms, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    @Query(value = "SELECT rx FROM Prescription rx" + SEARCH_JOINS + "WHERE " + INDEXED_SEARCH_MATCH,
        countQuery = "SELECT COUNT(rx) FROM Prescription rx" + SEARCH_JOINS + "WHERE " + INDEXED_SEARCH_MATCH)
    Page<Prescription> indexedSearchEveryHospital(@Param("namePattern") String namePattern,
        @Param("terms") PatientSearchTerms terms, Pageable pageable);

    /** The search box in a super-admin's global view, every status. */
    default Page<Prescription> searchEveryHospital(String namePattern, Pageable pageable) {
        PatientSearchTerms terms = searchTerms(namePattern);
        if (PatientIndexReads.on()) {
            return indexedSearchEveryHospital(namePattern, terms, pageable);
        }
        return plainSearchEveryHospital(namePattern, terms, pageable);
    }

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    @Query(value = "SELECT rx FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.status IN :statuses AND " + SEARCH_MATCH,
        countQuery = "SELECT COUNT(rx) FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.status IN :statuses AND " + SEARCH_MATCH)
    Page<Prescription> plainSearchEveryHospitalInStatuses(@Param("statuses") Collection<PrescriptionStatus> statuses, @Param("namePattern") String namePattern,
        @Param("terms") PatientSearchTerms terms, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    @Query(value = "SELECT rx FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.status IN :statuses AND " + INDEXED_SEARCH_MATCH,
        countQuery = "SELECT COUNT(rx) FROM Prescription rx" + SEARCH_JOINS + "WHERE rx.status IN :statuses AND " + INDEXED_SEARCH_MATCH)
    Page<Prescription> indexedSearchEveryHospitalInStatuses(@Param("statuses") Collection<PrescriptionStatus> statuses, @Param("namePattern") String namePattern,
        @Param("terms") PatientSearchTerms terms, Pageable pageable);

    /** The search box in a super-admin's global view, one tab's statuses. */
    default Page<Prescription> searchEveryHospitalInStatuses(Collection<PrescriptionStatus> statuses, String namePattern, Pageable pageable) {
        PatientSearchTerms terms = searchTerms(namePattern);
        if (PatientIndexReads.on()) {
            return indexedSearchEveryHospitalInStatuses(statuses, namePattern, terms, pageable);
        }
        return plainSearchEveryHospitalInStatuses(statuses, namePattern, terms, pageable);
    }

    /** QA D972 hand-off: a visit's prescription ids, withdrawn ones left out (checkout event). */
    @org.springframework.data.jpa.repository.Query(
        "select p.id from Prescription p where p.encounter.id = :encounterId and p.status not in :excluded")
    List<UUID> findIdsByEncounterIdAndStatusNotIn(
        @org.springframework.data.repository.query.Param("encounterId") UUID encounterId,
        @org.springframework.data.repository.query.Param("excluded") java.util.Collection<com.example.hms.enums.PrescriptionStatus> excluded);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    List<Prescription> findByPatient_IdAndHospital_Id(UUID patientId, UUID hospitalId);

    // Hospital-scoped queries for tenant isolation
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    Page<Prescription> findByHospital_Id(UUID hospitalId, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    Page<Prescription> findByPatient_IdAndHospital_Id(UUID patientId, UUID hospitalId, Pageable pageable);

    /** E9 #59c — the paged prescription list across the readable hospitals ({@code RecordAccessPolicy.readableHospitalIds}). */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    Page<Prescription> findByPatient_IdAndHospital_IdIn(UUID patientId, Collection<UUID> hospitalIds, Pageable pageable);

    /**
     * QA D652 - the paged list across the readable hospitals, less the rows
     * another hospital never sent ({@code NeverSentRule}): a foreign row in
     * {@code unsent} is that hospital's work in progress, and its by-id read
     * answers 404 here. Rows of the acting hospital are kept whatever their status, but for one
     * withdrawn before anyone signed it ({@code withdrawnBeforeSigning}, QA D1537), which no hospital
     * lists: it was never an order (the clinician's list showed it as CANCELLED).
     */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    @Query(value = "SELECT p FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.withdrawnBeforeSigning = false AND (p.hospital.id = :actingHospitalId OR p.status NOT IN :unsent)",
        countQuery = "SELECT COUNT(p) FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.withdrawnBeforeSigning = false AND (p.hospital.id = :actingHospitalId OR p.status NOT IN :unsent)")
    Page<Prescription> findSentAcrossHospitals(@Param("patientId") UUID patientId,
                                               @Param("hospitalIds") Collection<UUID> hospitalIds,
                                               @Param("actingHospitalId") UUID actingHospitalId,
                                               @Param("unsent") Collection<PrescriptionStatus> unsent,
                                               Pageable pageable);

    /**
     * QA D1537 (round 40): the patient's issued orders, paged in the query, so a capped page is never
     * thinned after it was fetched: not a proposal ({@code proposals}, {@code PrescriptionIssuance.PROPOSALS})
     * and not withdrawn as one. The rule of {@code PrescriptionIssuance.wasIssued}.
     */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "SELECT p FROM Prescription p WHERE p.patient.id = :patientId"
        + " AND p.status NOT IN :proposals AND p.withdrawnBeforeSigning = false",
        countQuery = "SELECT COUNT(p) FROM Prescription p WHERE p.patient.id = :patientId"
        + " AND p.status NOT IN :proposals AND p.withdrawnBeforeSigning = false")
    Page<Prescription> findIssuedByPatientId(@Param("patientId") UUID patientId,
                                             @Param("proposals") Collection<PrescriptionStatus> proposals,
                                             Pageable pageable);

    /** QA D1537 review: how many issued orders the patient has, counted in the database (the portal total). */
    @Query("SELECT COUNT(p) FROM Prescription p WHERE p.patient.id = :patientId"
        + " AND p.status NOT IN :proposals AND p.withdrawnBeforeSigning = false")
    long countIssuedByPatientId(@Param("patientId") UUID patientId,
                                @Param("proposals") Collection<PrescriptionStatus> proposals);

    /** {@link #findIssuedByPatientId} across a set of hospitals (the FHIR $everything section). */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    @Query(value = "SELECT p FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.status NOT IN :proposals AND p.withdrawnBeforeSigning = false",
        countQuery = "SELECT COUNT(p) FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.status NOT IN :proposals AND p.withdrawnBeforeSigning = false")
    Page<Prescription> findIssuedByPatientIdAndHospitalIdIn(@Param("patientId") UUID patientId,
                                                            @Param("hospitalIds") Collection<UUID> hospitalIds,
                                                            @Param("proposals") Collection<PrescriptionStatus> proposals,
                                                            Pageable pageable);

    /**
     * {@link #findSentAcrossHospitals} less the prescriptions written in a
     * visit the acting hospital may not read
     * ({@code RecordAccessPolicy.withheldVisits}): a prescription follows its
     * visit's restriction, in the query, so neither the page nor its count
     * includes one.
     */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    @Query(value = "SELECT p FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.withdrawnBeforeSigning = false AND (p.hospital.id = :actingHospitalId OR p.status NOT IN :unsent)"
        + " AND p.encounter.id NOT IN :withheldVisitIds",
        countQuery = "SELECT COUNT(p) FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.withdrawnBeforeSigning = false AND (p.hospital.id = :actingHospitalId OR p.status NOT IN :unsent)"
        + " AND p.encounter.id NOT IN :withheldVisitIds")
    Page<Prescription> findSentAcrossHospitalsOutsideVisits(@Param("patientId") UUID patientId,
                                                            @Param("hospitalIds") Collection<UUID> hospitalIds,
                                                            @Param("actingHospitalId") UUID actingHospitalId,
                                                            @Param("unsent") Collection<PrescriptionStatus> unsent,
                                                            @Param("withheldVisitIds") Collection<UUID> withheldVisitIds,
                                                            Pageable pageable);

    /** {@link #findSentAcrossHospitalsOutsideVisits} restricted to a set of statuses. */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    @Query(value = "SELECT p FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.withdrawnBeforeSigning = false AND (p.hospital.id = :actingHospitalId OR p.status NOT IN :unsent) AND p.status IN :statuses"
        + " AND p.encounter.id NOT IN :withheldVisitIds",
        countQuery = "SELECT COUNT(p) FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.withdrawnBeforeSigning = false AND (p.hospital.id = :actingHospitalId OR p.status NOT IN :unsent) AND p.status IN :statuses"
        + " AND p.encounter.id NOT IN :withheldVisitIds")
    Page<Prescription> findSentAcrossHospitalsAndStatusInOutsideVisits(@Param("patientId") UUID patientId,
                                                                       @Param("hospitalIds") Collection<UUID> hospitalIds,
                                                                       @Param("actingHospitalId") UUID actingHospitalId,
                                                                       @Param("unsent") Collection<PrescriptionStatus> unsent,
                                                                       @Param("statuses") Collection<PrescriptionStatus> statuses,
                                                                       @Param("withheldVisitIds") Collection<UUID> withheldVisitIds,
                                                                       Pageable pageable);

    /** {@link #findIssuedByPatientIdAndHospitalIdIn} less the prescriptions of a withheld visit. */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    @Query(value = "SELECT p FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.status NOT IN :proposals AND p.withdrawnBeforeSigning = false"
        + " AND p.encounter.id NOT IN :withheldVisitIds",
        countQuery = "SELECT COUNT(p) FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.status NOT IN :proposals AND p.withdrawnBeforeSigning = false"
        + " AND p.encounter.id NOT IN :withheldVisitIds")
    Page<Prescription> findIssuedByPatientIdAndHospitalIdInOutsideVisits(@Param("patientId") UUID patientId,
                                                                         @Param("hospitalIds") Collection<UUID> hospitalIds,
                                                                         @Param("proposals") Collection<PrescriptionStatus> proposals,
                                                                         @Param("withheldVisitIds") Collection<UUID> withheldVisitIds,
                                                                         Pageable pageable);

    /** {@link #findSentAcrossHospitals} restricted to a set of statuses (Gap G12). */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    @Query(value = "SELECT p FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.withdrawnBeforeSigning = false AND (p.hospital.id = :actingHospitalId OR p.status NOT IN :unsent) AND p.status IN :statuses",
        countQuery = "SELECT COUNT(p) FROM Prescription p WHERE p.patient.id = :patientId AND p.hospital.id IN :hospitalIds"
        + " AND p.withdrawnBeforeSigning = false AND (p.hospital.id = :actingHospitalId OR p.status NOT IN :unsent) AND p.status IN :statuses")
    Page<Prescription> findSentAcrossHospitalsAndStatusIn(@Param("patientId") UUID patientId,
                                                          @Param("hospitalIds") Collection<UUID> hospitalIds,
                                                          @Param("actingHospitalId") UUID actingHospitalId,
                                                          @Param("unsent") Collection<PrescriptionStatus> unsent,
                                                          @Param("statuses") Collection<PrescriptionStatus> statuses,
                                                          Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @org.springframework.data.jpa.repository.Query("SELECT p FROM Prescription p WHERE p.staff.user.id" + StaffRepository.PERSON
            + " AND p.hospital.id = :hospitalId")
    Page<Prescription> findByStaff_IdAndHospital_Id(
        @org.springframework.data.repository.query.Param("staffId") UUID staffId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    Page<Prescription> findByEncounter_IdAndHospital_Id(UUID encounterId, UUID hospitalId, Pageable pageable);

    /* ── Gap G12: the same finders, restricted to a set of statuses ──────
     *
     * One derived finder per branch of PrescriptionServiceImpl.list rather
     * than a Specification: every read above carries an @EntityGraph, and a
     * Specification query drops it, which would put the mapper's four lazy
     * associations back on a per-row lazy load.
     */

    /**
     * The SUPER_ADMIN cross-tenant counterpart of {@link #findAll(Pageable)},
     * and it carries that override's {@code hospital} node for the same
     * reason: the mapper reads {@code prescription.getHospital()} on every
     * row, so leaving it out is 200 lazy loads on a full page.
     */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    Page<Prescription> findByStatusIn(Collection<PrescriptionStatus> statuses, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    Page<Prescription> findByPatient_IdAndStatusIn(
        UUID patientId, Collection<PrescriptionStatus> statuses, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital", "hospital"})
    Page<Prescription> findByPatient_IdAndHospital_IdInAndStatusIn(
        UUID patientId, Collection<UUID> hospitalIds,
        Collection<PrescriptionStatus> statuses, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    Page<Prescription> findByStaff_IdAndStatusIn(
        UUID staffId, Collection<PrescriptionStatus> statuses, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @org.springframework.data.jpa.repository.Query("SELECT p FROM Prescription p WHERE p.staff.user.id" + StaffRepository.PERSON
            + " AND p.hospital.id = :hospitalId AND p.status IN :statuses")
    Page<Prescription> findByStaff_IdAndHospital_IdAndStatusIn(
        @org.springframework.data.repository.query.Param("staffId") UUID staffId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("statuses") Collection<PrescriptionStatus> statuses,
        Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    Page<Prescription> findByEncounter_IdAndStatusIn(
        UUID encounterId, Collection<PrescriptionStatus> statuses, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    Page<Prescription> findByEncounter_IdAndHospital_IdAndStatusIn(
        UUID encounterId, UUID hospitalId, Collection<PrescriptionStatus> statuses, Pageable pageable);

    /** Count prescriptions by prescribing staff and status (e.g. PENDING_CLARIFICATION). */
    @org.springframework.data.jpa.repository.Query("SELECT COUNT(p) FROM Prescription p WHERE p.staff.user.id" + StaffRepository.PERSON
            + " AND p.hospital.id = :hospitalId"
            + " AND p.status = :status")
    long countByStaff_IdAndStatus(
        @org.springframework.data.repository.query.Param("staffId") UUID staffId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("status") PrescriptionStatus status);

    /** Pharmacist work queue: dispensable prescriptions at a hospital, ordered by creation date. */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    Page<Prescription> findByHospital_IdAndStatusIn(UUID hospitalId, List<PrescriptionStatus> statuses, Pageable pageable);

    /**
     * Pharmacist work queue, filter ALL: the rows of
     * {@link #findByHospital_IdAndStatusIn} less the ward orders of a stay
     * that has ended (QA D757): an order filed on a stay's own encounter once
     * that encounter is closed, unless it is marked take-home. Same rule as
     * {@code InpatientOrderEnd.endedWithItsStay}; the MINE and UNCLAIMED
     * queries carry it too.
     */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "select p from Prescription p where p.hospital.id = :hospitalId and p.status in :statuses "
            + "and (p.takeHome = true or not exists (select se.id from Encounter se where se = p.encounter "
            + "and se.admissionId is not null and se.status in (com.example.hms.enums.EncounterStatus.COMPLETED, com.example.hms.enums.EncounterStatus.CANCELLED, com.example.hms.enums.EncounterStatus.LEFT_WITHOUT_BEING_SEEN))) ",
        countQuery = "select count(p) from Prescription p where p.hospital.id = :hospitalId and p.status in :statuses "
            + "and (p.takeHome = true or not exists (select se.id from Encounter se where se = p.encounter "
            + "and se.admissionId is not null and se.status in (com.example.hms.enums.EncounterStatus.COMPLETED, com.example.hms.enums.EncounterStatus.CANCELLED, com.example.hms.enums.EncounterStatus.LEFT_WITHOUT_BEING_SEEN))) ")
    Page<Prescription> findWorkQueue(@Param("hospitalId") UUID hospitalId,
                                     @Param("statuses") List<PrescriptionStatus> statuses,
                                     Pageable pageable);

    /**
     * G13 work queue, filter MINE: the rows of {@link #findByHospital_IdAndStatusIn}
     * with an active claim by {@code userId}. Active means stamped after
     * {@code activeAfter} (now minus the TTL, from the service clock), so a
     * test can drive time. Its own count query, with the same predicate.
     */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "select p from Prescription p where p.hospital.id = :hospitalId and p.status in :statuses "
            + "and (p.takeHome = true or not exists (select se.id from Encounter se where se = p.encounter "
            + "and se.admissionId is not null and se.status in (com.example.hms.enums.EncounterStatus.COMPLETED, com.example.hms.enums.EncounterStatus.CANCELLED, com.example.hms.enums.EncounterStatus.LEFT_WITHOUT_BEING_SEEN))) "
            + "and exists (select c.id from PrescriptionQueueClaim c where c.prescription = p "
            + "and c.claimedBy.id = :userId and c.claimedAt > :activeAfter)",
        countQuery = "select count(p) from Prescription p where p.hospital.id = :hospitalId and p.status in :statuses "
            + "and (p.takeHome = true or not exists (select se.id from Encounter se where se = p.encounter "
            + "and se.admissionId is not null and se.status in (com.example.hms.enums.EncounterStatus.COMPLETED, com.example.hms.enums.EncounterStatus.CANCELLED, com.example.hms.enums.EncounterStatus.LEFT_WITHOUT_BEING_SEEN))) "
            + "and exists (select c.id from PrescriptionQueueClaim c where c.prescription = p "
            + "and c.claimedBy.id = :userId and c.claimedAt > :activeAfter)")
    Page<Prescription> findWorkQueueClaimedBy(@Param("hospitalId") UUID hospitalId,
                                              @Param("statuses") List<PrescriptionStatus> statuses,
                                              @Param("userId") UUID userId,
                                              @Param("activeAfter") LocalDateTime activeAfter,
                                              Pageable pageable);

    /**
     * G13 work queue, filter UNCLAIMED: the rows nobody holds an active claim
     * on AND no fill is prepared for (a prepared row cannot be claimed, so it
     * is not work someone could pick up). Its own count query, with the same
     * predicate.
     */
    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "select p from Prescription p where p.hospital.id = :hospitalId and p.status in :statuses "
            + "and (p.takeHome = true or not exists (select se.id from Encounter se where se = p.encounter "
            + "and se.admissionId is not null and se.status in (com.example.hms.enums.EncounterStatus.COMPLETED, com.example.hms.enums.EncounterStatus.CANCELLED, com.example.hms.enums.EncounterStatus.LEFT_WITHOUT_BEING_SEEN))) "
            + "and not exists (select c.id from PrescriptionQueueClaim c where c.prescription = p "
            + "and c.claimedAt > :activeAfter) "
            + "and not exists (select d.id from Dispense d where d.prescription = p "
            + "and d.status = com.example.hms.enums.DispenseStatus.PENDING)",
        countQuery = "select count(p) from Prescription p where p.hospital.id = :hospitalId and p.status in :statuses "
            + "and (p.takeHome = true or not exists (select se.id from Encounter se where se = p.encounter "
            + "and se.admissionId is not null and se.status in (com.example.hms.enums.EncounterStatus.COMPLETED, com.example.hms.enums.EncounterStatus.CANCELLED, com.example.hms.enums.EncounterStatus.LEFT_WITHOUT_BEING_SEEN))) "
            + "and not exists (select c.id from PrescriptionQueueClaim c where c.prescription = p "
            + "and c.claimedAt > :activeAfter) "
            + "and not exists (select d.id from Dispense d where d.prescription = p "
            + "and d.status = com.example.hms.enums.DispenseStatus.PENDING)")
    Page<Prescription> findWorkQueueUnclaimed(@Param("hospitalId") UUID hospitalId,
                                              @Param("statuses") List<PrescriptionStatus> statuses,
                                              @Param("activeAfter") LocalDateTime activeAfter,
                                              Pageable pageable);

    /**
     * QA D2319: the work queue narrowed by its search box. The rows are the queue's own (same hospital, same
     * statuses, same ended-stay rule as {@link #findWorkQueue}); the term matches the patient's name (either
     * order, accents ignored), the patient's record number AT THIS HOSPITAL (never another hospital's), or the
     * medication.
     */
    String WORK_QUEUE_SEARCH_ROWS = " from Prescription p left join p.patient pt "
            + "where p.hospital.id = :hospitalId and p.status in :statuses "
            + "and (p.takeHome = true or not exists (select se.id from Encounter se where se = p.encounter "
            + "and se.admissionId is not null and se.status in (com.example.hms.enums.EncounterStatus.COMPLETED, com.example.hms.enums.EncounterStatus.CANCELLED, com.example.hms.enums.EncounterStatus.LEFT_WITHOUT_BEING_SEEN))) "
            + "and (" + PatientRepository.FOLD_OPEN + "p.medicationName" + PatientRepository.FOLD_CLOSE + SEARCH_LIKE;
    /** The record number at this hospital, which closes the term of the queue's search. */
    String WORK_QUEUE_SEARCH_RECORD_NUMBER = " or exists (select r.id from PatientHospitalRegistration r where r.patient = pt "
            + "and r.hospital.id = :hospitalId and LOWER(r.mrn)" + SEARCH_LIKE + ")) ";
    /** The queue's search with the patient's name columns compared: the query it always was. */
    String WORK_QUEUE_SEARCH_FROM = WORK_QUEUE_SEARCH_ROWS
            + " or " + PatientRepository.FOLD_OPEN + "CONCAT(pt.firstName, ' ', COALESCE(CONCAT(pt.middleName, ' '), ''), pt.lastName)"
            + PatientRepository.FOLD_CLOSE + SEARCH_LIKE
            + " or " + PatientRepository.FOLD_OPEN + "CONCAT(pt.firstName, ' ', pt.lastName)" + PatientRepository.FOLD_CLOSE + SEARCH_LIKE
            + " or " + PatientRepository.FOLD_OPEN + "CONCAT(pt.lastName, ' ', pt.firstName)" + PatientRepository.FOLD_CLOSE + SEARCH_LIKE
            + WORK_QUEUE_SEARCH_RECORD_NUMBER;
    /**
     * {@link #WORK_QUEUE_SEARCH_RECORD_NUMBER} read through the blind-index entries of the record number
     * ({@code :terms}: typed whole, in any letter case) and, while its column can still be compared, by
     * any part of it as before.
     */
    String INDEXED_WORK_QUEUE_SEARCH_RECORD_NUMBER = " or exists (select r.id from PatientHospitalRegistration r where r.patient = pt "
            + "and r.hospital.id = :hospitalId and (r.mrnBidx in :#{#terms.mrns} "
            + "or (:#{#terms.mrnColumnReadable} = true and LOWER(r.mrn)" + SEARCH_LIKE + ")))) ";
    /** The queue's search with the patient matched through the name search tokens ({@code :terms}). */
    String INDEXED_WORK_QUEUE_SEARCH_FROM = WORK_QUEUE_SEARCH_ROWS
            + " or " + PatientSearchTerms.NAME_HELD_BY_PT
            + INDEXED_WORK_QUEUE_SEARCH_RECORD_NUMBER;
    /** The MINE filter of {@link #findWorkQueueClaimedBy}, on the search. */
    String WORK_QUEUE_SEARCH_MINE = "and exists (select c.id from PrescriptionQueueClaim c where c.prescription = p "
            + "and c.claimedBy.id = :userId and c.claimedAt > :activeAfter)";
    /** The UNCLAIMED filter of {@link #findWorkQueueUnclaimed}, on the search. */
    String WORK_QUEUE_SEARCH_UNCLAIMED = "and not exists (select c.id from PrescriptionQueueClaim c where c.prescription = p "
            + "and c.claimedAt > :activeAfter) "
            + "and not exists (select d.id from Dispense d where d.prescription = p "
            + "and d.status = com.example.hms.enums.DispenseStatus.PENDING)";

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "select p" + WORK_QUEUE_SEARCH_FROM,
        countQuery = "select count(p)" + WORK_QUEUE_SEARCH_FROM)
    Page<Prescription> plainSearchWorkQueue(@Param("hospitalId") UUID hospitalId, @Param("statuses") List<PrescriptionStatus> statuses,
        @Param("namePattern") String namePattern, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "select p" + INDEXED_WORK_QUEUE_SEARCH_FROM,
        countQuery = "select count(p)" + INDEXED_WORK_QUEUE_SEARCH_FROM)
    Page<Prescription> indexedSearchWorkQueue(@Param("hospitalId") UUID hospitalId, @Param("statuses") List<PrescriptionStatus> statuses,
        @Param("namePattern") String namePattern, @Param("terms") PatientSearchTerms terms, Pageable pageable);

    /** QA D2319: the queue's search box, filter ALL. */
    default Page<Prescription> searchWorkQueue(UUID hospitalId, List<PrescriptionStatus> statuses, String namePattern,
                                               Pageable pageable) {
        if (PatientIndexReads.on()) {
            return indexedSearchWorkQueue(hospitalId, statuses, namePattern, queueTerms(hospitalId, namePattern), pageable);
        }
        return plainSearchWorkQueue(hospitalId, statuses, namePattern, pageable);
    }

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "select p" + WORK_QUEUE_SEARCH_FROM + WORK_QUEUE_SEARCH_MINE,
        countQuery = "select count(p)" + WORK_QUEUE_SEARCH_FROM + WORK_QUEUE_SEARCH_MINE)
    Page<Prescription> plainSearchWorkQueueClaimedBy(@Param("hospitalId") UUID hospitalId, @Param("statuses") List<PrescriptionStatus> statuses,
        @Param("namePattern") String namePattern, @Param("userId") UUID userId,
        @Param("activeAfter") LocalDateTime activeAfter, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "select p" + INDEXED_WORK_QUEUE_SEARCH_FROM + WORK_QUEUE_SEARCH_MINE,
        countQuery = "select count(p)" + INDEXED_WORK_QUEUE_SEARCH_FROM + WORK_QUEUE_SEARCH_MINE)
    @SuppressWarnings("java:S107")
    Page<Prescription> indexedSearchWorkQueueClaimedBy(@Param("hospitalId") UUID hospitalId, @Param("statuses") List<PrescriptionStatus> statuses,
        @Param("namePattern") String namePattern, @Param("userId") UUID userId,
        @Param("activeAfter") LocalDateTime activeAfter, @Param("terms") PatientSearchTerms terms, Pageable pageable);

    /** QA D2319: the queue's search box, filter MINE. */
    default Page<Prescription> searchWorkQueueClaimedBy(UUID hospitalId, List<PrescriptionStatus> statuses, String namePattern,
                                               UUID userId, LocalDateTime activeAfter, Pageable pageable) {
        if (PatientIndexReads.on()) {
            return indexedSearchWorkQueueClaimedBy(hospitalId, statuses, namePattern, userId, activeAfter, queueTerms(hospitalId, namePattern), pageable);
        }
        return plainSearchWorkQueueClaimedBy(hospitalId, statuses, namePattern, userId, activeAfter, pageable);
    }

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "select p" + WORK_QUEUE_SEARCH_FROM + WORK_QUEUE_SEARCH_UNCLAIMED,
        countQuery = "select count(p)" + WORK_QUEUE_SEARCH_FROM + WORK_QUEUE_SEARCH_UNCLAIMED)
    Page<Prescription> plainSearchWorkQueueUnclaimed(@Param("hospitalId") UUID hospitalId, @Param("statuses") List<PrescriptionStatus> statuses,
        @Param("namePattern") String namePattern, @Param("activeAfter") LocalDateTime activeAfter, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "encounter", "encounter.hospital"})
    @Query(value = "select p" + INDEXED_WORK_QUEUE_SEARCH_FROM + WORK_QUEUE_SEARCH_UNCLAIMED,
        countQuery = "select count(p)" + INDEXED_WORK_QUEUE_SEARCH_FROM + WORK_QUEUE_SEARCH_UNCLAIMED)
    Page<Prescription> indexedSearchWorkQueueUnclaimed(@Param("hospitalId") UUID hospitalId, @Param("statuses") List<PrescriptionStatus> statuses,
        @Param("namePattern") String namePattern, @Param("activeAfter") LocalDateTime activeAfter, @Param("terms") PatientSearchTerms terms, Pageable pageable);

    /** QA D2319: the queue's search box, filter UNCLAIMED. */
    default Page<Prescription> searchWorkQueueUnclaimed(UUID hospitalId, List<PrescriptionStatus> statuses, String namePattern,
                                               LocalDateTime activeAfter, Pageable pageable) {
        if (PatientIndexReads.on()) {
            return indexedSearchWorkQueueUnclaimed(hospitalId, statuses, namePattern, activeAfter, queueTerms(hospitalId, namePattern), pageable);
        }
        return plainSearchWorkQueueUnclaimed(hospitalId, statuses, namePattern, activeAfter, pageable);
    }

    /**
     * The prescription with its row locked, for a caller about to make an
     * exclusive decision about it — SMS dispatch, which may hold at most one
     * open offer at a time. Two concurrent dispatches would otherwise both read
     * no open decision, supersede nothing, and leave two live offers that could
     * each be accepted.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Prescription p where p.id = :id")
    Optional<Prescription> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Review of #1955: the ids only, in the order written, for a caller that then takes each row under
     * {@link #findByIdForUpdate}. Loading the orders first and locking them afterwards fails on the version of
     * any order written in between.
     */
    @Query("select p.id from Prescription p where p.encounter.id = :encounterId and p.status in :statuses "
        + "order by p.createdAt, p.id")
    List<UUID> findIdsByEncounterAndStatusIn(@Param("encounterId") UUID encounterId,
                                             @Param("statuses") Collection<PrescriptionStatus> statuses);

    /**
     * {@link #findByIdForUpdate}, but only within one hospital: the
     * hospital is part of the locking query, so a caller can never take the
     * row lock on another tenant's prescription (#825 security finding 3).
     * Empty when the id is unknown OR belongs elsewhere; the caller answers
     * both with the same 404. For hospital-scoped writes; a super-admin in
     * global view (no hospital) uses {@link #findByIdForUpdate}.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Prescription p where p.id = :id and p.hospital.id = :hospitalId")
    Optional<Prescription> findByIdAndHospitalIdForUpdate(@Param("id") UUID id,
                                                          @Param("hospitalId") UUID hospitalId);

    /** Hospital-scoped tile count for the super-admin dashboard. */
    long countByHospital_Id(UUID hospitalId);

    /**
     * E8 #49 — the same read across every hospital the caller may read for this patient.
     *
     * <p>The graph must reach {@code staff.user}, not just {@code staff}: the
     * timeline renders the prescriber via {@code Staff.getFullName()}, which
     * dereferences the user, so stopping at {@code staff} would halve the round
     * trips instead of removing them.
     *
     * <p>It deliberately does NOT match the sibling finders above. They fetch
     * {@code encounter.hospital} because their callers render it; this caller
     * reads {@code prescription.getHospital()} directly, and needs
     * {@code encounter.department} instead — the sensitivity filter runs
     * {@code effectiveCategory(getEncounter())}, which falls back to the
     * department's default, so stopping at {@code encounter} leaves one lazy
     * load per row. {@code patient} is not fetched: this caller never touches
     * the association, and the row carries a dozen encrypted columns.
     */
    @EntityGraph(attributePaths = {"staff", "staff.user", "staff.user.patientProfile", "hospital", "encounter", "encounter.department"})
    List<Prescription> findByPatient_IdAndHospital_IdIn(UUID patientId, Collection<UUID> hospitalIds);

    /**
     * QA R117-J-10 (follow-up): for each of {@code prescriptionIds}, {@code [id, last hand-over, last refill release]}
     * in one query: the newest {@code dispensedAt} among its fills in {@code handedOver}, and the newest decision
     * time among its refill requests in {@code released}. Either is null when there is none. The ids are orders the
     * caller already read; nothing of the fill or the request but its time is returned.
     *
     * <p>Deliberately not narrowed to the fills of one hospital's pharmacies. The question is whether the patient
     * holds medicine for the order, and a fill belongs to its order wherever it was handed over: the order of
     * another hospital the caller reads under the record-sharing rules is supplied by that hospital's pharmacy,
     * and an order of this hospital filled elsewhere was filled all the same. A hospital predicate would make
     * the malaria advisory call such a patient untreated. Access is decided where the ids are read (the caller
     * passes only orders it may see); this query adds a time to them and nothing else.
     */
    @Query("SELECT p.id, "
        + "(SELECT MAX(d.dispensedAt) FROM Dispense d WHERE d.prescription.id = p.id AND d.status IN :handedOver), "
        + "(SELECT MAX(r.decidedAt) FROM RefillRequest r WHERE r.prescription.id = p.id AND r.status IN :released) "
        + "FROM Prescription p WHERE p.id IN :prescriptionIds")
    List<Object[]> findSupplyHistory(
        @Param("prescriptionIds") Collection<UUID> prescriptionIds,
        @Param("handedOver") Collection<com.example.hms.enums.DispenseStatus> handedOver,
        @Param("released") Collection<com.example.hms.enums.RefillStatus> released);

    /**
     * V757: copies the prescriber's licence and specialization onto the orders they have signed, before their record
     * changes profession. An order not signed yet, or already holding what it was signed with, is left alone.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("UPDATE Prescription rx SET rx.prescriberLicenseNumber = :licence, rx.prescriberSpecialization = :specialization, "
        + "rx.prescriberCredentialsKeptAt = :at WHERE rx.staff.id = :staffId AND rx.prescriberCredentialsKeptAt IS NULL "
        + "AND rx.status NOT IN (com.example.hms.enums.PrescriptionStatus.DRAFT, "
        + "com.example.hms.enums.PrescriptionStatus.PENDING_SIGNATURE)")
    int keepSigningCredentials(@Param("staffId") UUID staffId, @Param("licence") String licence,
                               @Param("specialization") String specialization, @Param("at") java.time.LocalDateTime at);

    /** The analytics' prescription total: one hospital's, or with a null hospital the platform's. */
    @Query("SELECT COUNT(rx) FROM Prescription rx WHERE (:hospitalId IS NULL OR rx.hospital.id = :hospitalId)")
    long countForAnalytics(@Param("hospitalId") UUID hospitalId);
}
