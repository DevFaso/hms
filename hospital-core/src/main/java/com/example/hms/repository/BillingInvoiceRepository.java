package com.example.hms.repository;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.model.BillingInvoice;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.security.index.PatientSearchTerms;
import com.example.hms.security.index.RegistrationMrnIndex;
import com.example.hms.utility.PatientMatchKeys;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BillingInvoiceRepository extends JpaRepository<BillingInvoice, UUID>, RegistrationMrnEntries {

    /**
     * The invoice with a row lock held to the end of the transaction, so two
     * payment transitions on the same invoice run one after the other and the
     * amount paid is never computed from a stale read.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT bi FROM BillingInvoice bi WHERE bi.id = :id")
    Optional<BillingInvoice> findLockedById(@Param("id") UUID id);

    /** The same at one hospital: another hospital's invoice answers like an unknown one, and is not locked. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT bi FROM BillingInvoice bi WHERE bi.id = :id AND bi.hospital.id = :hospitalId")
    Optional<BillingInvoice> findLockedAtHospital(@Param("id") UUID id, @Param("hospitalId") UUID hospitalId);

    /**
     * The same for a staff request: at the hospital they act at, or any when {@code hospitalId} is null (a super-admin
     * in global view alone).
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT bi FROM BillingInvoice bi WHERE bi.id = :id AND (:hospitalId IS NULL OR bi.hospital.id = :hospitalId)")
    Optional<BillingInvoice> findLockedForStaff(@Param("id") UUID id, @Param("hospitalId") UUID hospitalId);

    /** The same for the patient it bills: another patient's invoice answers like an unknown one, and is not locked. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT bi FROM BillingInvoice bi WHERE bi.id = :id AND bi.patient.id = :patientId")
    Optional<BillingInvoice> findLockedOfPatient(@Param("id") UUID id, @Param("patientId") UUID patientId);

    /** The visit an invoice bills, without loading the invoice: the visit is locked before it. */
    @Query("SELECT bi.encounter.id FROM BillingInvoice bi WHERE bi.id = :id")
    Optional<UUID> findEncounterIdOf(@Param("id") UUID id);

    /** The same at one hospital: another hospital's invoice answers like an unknown one. */
    @Query("SELECT bi.encounter.id FROM BillingInvoice bi WHERE bi.id = :id AND bi.hospital.id = :hospitalId")
    Optional<UUID> findEncounterIdOf(@Param("id") UUID id, @Param("hospitalId") UUID hospitalId);

    @EntityGraph(attributePaths = {"patient", "hospital"})
    Page<BillingInvoice> findByPatient_Id(UUID patientId, Pageable pageable);

    /** QA D101: the patient portal never lists an invoice still being drafted. */
    Page<BillingInvoice> findByPatient_IdAndStatusNot(UUID patientId, com.example.hms.enums.InvoiceStatus status,
                                                      Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "hospital"})
    Page<BillingInvoice> findByPatient_IdAndHospital_Id(UUID patientId, UUID hospitalId, Pageable pageable);

    @EntityGraph(attributePaths = {"patient", "hospital"})
    Page<BillingInvoice> findByHospital_Id(UUID hospitalId, Pageable pageable);
    
    // -- Invoices by the patient's e-mail address --
    // Read through the patient's blind-index entry when patients are read through their indexes
    // (PatientIndexReads.on()), by comparing the column as before otherwise.

    @Query("SELECT bi FROM BillingInvoice bi JOIN bi.patient p WHERE LOWER(p.email) = LOWER(CAST(:email AS string))"
        + " AND " + PatientContactMatch.OF_OWN_ORGANISATION)
    List<BillingInvoice> plainFindByPatientEmail(@Param("email") String email);

    @Query("SELECT bi FROM BillingInvoice bi JOIN bi.patient p WHERE p.emailBidx IN :entries"
        + " AND " + PatientContactMatch.OF_OWN_ORGANISATION)
    List<BillingInvoice> indexedFindByPatientEmail(@Param("entries") Collection<String> entries);

    /** The invoices of the patients at this e-mail address, in any letter case. */
    default List<BillingInvoice> findByPatientEmail(String email) {
        if (PatientIndexReads.on()) {
            List<String> entries = BlindIndex.candidates(Label.PATIENT_EMAIL, email);
            return entries.isEmpty() ? List.of() : indexedFindByPatientEmail(entries);
        }
        return plainFindByPatientEmail(email);
    }
    
    
        // Find invoices by hospital name
        @Query("SELECT bi FROM BillingInvoice bi WHERE LOWER(bi.hospital.name) = LOWER(CAST(:hospitalName AS string))")
        List<BillingInvoice> findByHospitalName(@Param("hospitalName") String hospitalName);
    
        // Find invoices by hospital email
        @Query("SELECT bi FROM BillingInvoice bi WHERE LOWER(bi.hospital.email) = LOWER(CAST(:email AS string))")
        List<BillingInvoice> findByHospitalEmail(@Param("email") String email);

    // Only overdue if dueDate < reference and status in (SENT, PARTIALLY_PAID)
    @Query("""
           SELECT bi
             FROM BillingInvoice bi
            WHERE bi.dueDate < :referenceDate
              AND bi.status IN :eligibleStatuses
           """)
    List<BillingInvoice> findOverdue(
        @Param("referenceDate") LocalDate referenceDate,
        @Param("eligibleStatuses") List<InvoiceStatus> eligibleStatuses
    );

    /** Busy screens: {@link #findOverdue} at one hospital, counted in the database. */
    @Query("""
           SELECT COUNT(bi)
             FROM BillingInvoice bi
            WHERE bi.hospital.id = :hospitalId
              AND bi.dueDate < :referenceDate
              AND bi.status IN :eligibleStatuses
           """)
    long countOverdueAtHospital(
        @Param("hospitalId") UUID hospitalId,
        @Param("referenceDate") LocalDate referenceDate,
        @Param("eligibleStatuses") List<InvoiceStatus> eligibleStatuses
    );

    /**
     * Busy screens: the hospital admin's invoice aging, summed in the database instead of over every
     * invoice of the hospital loaded with its patient. One row: for each bucket (not yet due, 1-30,
     * 31-60, 61-90 and over 90 days past due) its count and what is still owed on it, the total less
     * what the hospital keeps ({@code HospitalAdminDashboardServiceImpl.stillOwed}: paid less refunded,
     * never below zero).
     */
    @Query("""
           SELECT
                   SUM(CASE WHEN bi.dueDate >= :today THEN 1 ELSE 0 END),
                   SUM(CASE WHEN bi.dueDate >= :today THEN (COALESCE(bi.totalAmount, 0) - CASE WHEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) >= 0 THEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) ELSE 0 END) ELSE 0 END),
                   SUM(CASE WHEN bi.dueDate <= :oneDayAgo AND bi.dueDate >= :thirtyDaysAgo THEN 1 ELSE 0 END),
                   SUM(CASE WHEN bi.dueDate <= :oneDayAgo AND bi.dueDate >= :thirtyDaysAgo THEN (COALESCE(bi.totalAmount, 0) - CASE WHEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) >= 0 THEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) ELSE 0 END) ELSE 0 END),
                   SUM(CASE WHEN bi.dueDate <= :thirtyOneDaysAgo AND bi.dueDate >= :sixtyDaysAgo THEN 1 ELSE 0 END),
                   SUM(CASE WHEN bi.dueDate <= :thirtyOneDaysAgo AND bi.dueDate >= :sixtyDaysAgo THEN (COALESCE(bi.totalAmount, 0) - CASE WHEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) >= 0 THEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) ELSE 0 END) ELSE 0 END),
                   SUM(CASE WHEN bi.dueDate <= :sixtyOneDaysAgo AND bi.dueDate >= :ninetyDaysAgo THEN 1 ELSE 0 END),
                   SUM(CASE WHEN bi.dueDate <= :sixtyOneDaysAgo AND bi.dueDate >= :ninetyDaysAgo THEN (COALESCE(bi.totalAmount, 0) - CASE WHEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) >= 0 THEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) ELSE 0 END) ELSE 0 END),
                   SUM(CASE WHEN bi.dueDate < :ninetyDaysAgo THEN 1 ELSE 0 END),
                   SUM(CASE WHEN bi.dueDate < :ninetyDaysAgo THEN (COALESCE(bi.totalAmount, 0) - CASE WHEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) >= 0 THEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) ELSE 0 END) ELSE 0 END)
             FROM BillingInvoice bi
            WHERE bi.hospital.id = :hospitalId
              AND bi.status IN :openStatuses
           """)
    List<Object[]> agingAtHospital(
        @Param("hospitalId") UUID hospitalId,
        @Param("openStatuses") List<InvoiceStatus> openStatuses,
        @Param("today") LocalDate today,
        @Param("oneDayAgo") LocalDate oneDayAgo,
        @Param("thirtyDaysAgo") LocalDate thirtyDaysAgo,
        @Param("thirtyOneDaysAgo") LocalDate thirtyOneDaysAgo,
        @Param("sixtyDaysAgo") LocalDate sixtyDaysAgo,
        @Param("sixtyOneDaysAgo") LocalDate sixtyOneDaysAgo,
        @Param("ninetyDaysAgo") LocalDate ninetyDaysAgo
    );

    /**
     * Busy screens: one row over every invoice of the hospital: its count, the sum of the totals and of the
     * amounts paid (the collection rate), and the count and the sum of total less paid of the cancelled ones
     * (the write-offs).
     */
    @Query("""
           SELECT COUNT(bi),
                  SUM(bi.totalAmount),
                  SUM(bi.amountPaid),
                  SUM(CASE WHEN bi.status = :cancelled THEN 1 ELSE 0 END),
                  SUM(CASE WHEN bi.status = :cancelled THEN bi.totalAmount - bi.amountPaid ELSE 0 END)
             FROM BillingInvoice bi
            WHERE bi.hospital.id = :hospitalId
           """)
    List<Object[]> collectionAtHospital(
        @Param("hospitalId") UUID hospitalId,
        @Param("cancelled") InvoiceStatus cancelled
    );

    @Query("""
           SELECT COALESCE(SUM(ii.totalPrice), 0)
             FROM InvoiceItem ii
            WHERE ii.billingInvoice.id = :invoiceId
           """)
    java.math.BigDecimal sumItemsByInvoiceId(@Param("invoiceId") UUID invoiceId);

    @EntityGraph(attributePaths = {
        "patient", "patient.user",
        "hospital",
        "encounter"
    })

    @Query("""
        select bi from BillingInvoice bi
        left join fetch bi.hospital h
        left join fetch bi.patient p
        where bi.id = :id
    """)
    Optional<BillingInvoice> findByIdWithRefs(UUID id);

    Optional<BillingInvoice> findWithAllById(java.util.UUID id);

    /**
     * Returns true if the patient has at least one unpaid invoice (not PAID, CANCELLED, or DRAFT)
     * with a positive balance due, scoped to the given hospital.
     * Used by the reception dashboard — one EXISTS query instead of fetching all rows.
     */
    @Query("""
           SELECT CASE WHEN COUNT(bi) > 0 THEN TRUE ELSE FALSE END
           FROM BillingInvoice bi
           WHERE bi.patient.id = :patientId
             AND bi.hospital.id = :hospitalId
             AND bi.status NOT IN ('PAID', 'CANCELLED', 'DRAFT')
             AND bi.totalAmount > bi.amountPaid
           """)
    boolean existsOutstandingBalance(
        @Param("patientId") UUID patientId,
        @Param("hospitalId") UUID hospitalId
    );

    /** Busy screens: {@link #existsOutstandingBalance} for a set of patients in one statement: those it holds for. */
    @Query("""
           SELECT DISTINCT bi.patient.id
           FROM BillingInvoice bi
           WHERE bi.patient.id IN :patientIds
             AND bi.hospital.id = :hospitalId
             AND bi.status NOT IN ('PAID', 'CANCELLED', 'DRAFT')
             AND bi.totalAmount > bi.amountPaid
           """)
    List<UUID> findPatientsWithOutstandingBalance(
        @Param("patientIds") java.util.Collection<UUID> patientIds,
        @Param("hospitalId") UUID hospitalId
    );

    /** Busy screens: {@link #findByPatient_IdAndHospital_Id} for a set of patients, every row, in {@code sort}. */
    @EntityGraph(attributePaths = {"patient", "hospital"})
    List<BillingInvoice> findByPatient_IdInAndHospital_Id(java.util.Collection<UUID> patientIds, UUID hospitalId,
                                                         org.springframework.data.domain.Sort sort);

    /**
     * QA D1310 (round 28): the list's search box. A term matches the invoice
     * number, the visit code, the patient's name parts, MRN at the invoicing
     * hospital and e-mail (whole or a piece); the name as the patient search
     * matches it ({@link PatientRepository#NAME_MATCH_ESCAPED}: every name order, accents
     * ignored on both sides, QA R101-01), against {@code :namePattern}; a birth date ({@code :dob},
     * yyyy-mm-dd) and a phone number ({@code :phonePattern}, digits) come
     * through the patient-search router, as on every patient search. Tenant
     * scope stays {@code :hospitalId}.
     */
    String TERM_MATCH = """
           AND ((CAST(:query AS String) IS NULL AND CAST(:namePattern AS String) IS NULL
                 AND CAST(:dob AS String) IS NULL AND CAST(:phonePattern AS String) IS NULL)
                OR LOWER(bi.invoiceNumber) LIKE :query
                OR""" + " " + PatientRepository.NAME_MATCH_ESCAPED + """
                OR (""" + PatientContactMatch.OF_OWN_ORGANISATION + """
                    AND LOWER(p.email) LIKE :query)
                OR LOWER(enc.code) LIKE :query
                OR EXISTS (SELECT 1 FROM PatientHospitalRegistration r
                           WHERE r.patient.id = bi.patient.id AND r.hospital.id = bi.hospital.id AND LOWER(r.mrn) LIKE :query)
                OR CAST(p.dateOfBirth AS string) = :dob
           """
        // Plain strings: a text block strips the trailing space of "OR ".
        + " OR (" + PatientContactMatch.OF_OWN_ORGANISATION
        + " AND (" + PatientRepository.PRIMARY_PHONE_DIGITS + " LIKE :phonePattern"
        + " OR " + PatientRepository.SECONDARY_PHONE_DIGITS + " LIKE :phonePattern)))\n";

    /**
     * {@link #TERM_MATCH} read through the patients' indexes ({@code :terms}, a
     * {@link PatientSearchTerms}): the invoice number, the visit code and the birth date as before; the
     * patient's name by the start of its words, the e-mail address typed whole, and a phone number by
     * its national digits. The record number is read through its blind-index entries (typed whole, in
     * any letter case) and, while its column can still be compared, by any part of it as before. No
     * patient column is compared.
     */
    String INDEXED_TERM_MATCH = """
           AND ((CAST(:query AS String) IS NULL AND CAST(:dob AS String) IS NULL
                 AND CAST(:phonePattern AS String) IS NULL)
                OR LOWER(bi.invoiceNumber) LIKE :query
                OR """ + PatientSearchTerms.NAME_HELD_BY_P + """
                OR (""" + PatientContactMatch.OF_OWN_ORGANISATION + """
                    AND p.emailBidx IN :#{#terms.emails})
                OR LOWER(enc.code) LIKE :query
                OR EXISTS (SELECT 1 FROM PatientHospitalRegistration r
                           WHERE r.patient.id = bi.patient.id AND r.hospital.id = bi.hospital.id
                             AND (r.mrnBidx IN :#{#terms.mrns}
                                  OR (:#{#terms.mrnColumnReadable} = true AND LOWER(r.mrn) LIKE :query)))
                OR CAST(p.dateOfBirth AS string) = :dob
                OR (""" + PatientContactMatch.OF_OWN_ORGANISATION + """
                    AND (p.phonePrimarySub8Bidx IN :#{#terms.phones}
                         OR p.phoneSecondarySub8Bidx IN :#{#terms.phones})))
           """;

    String FILTERED_SELECT = """
           SELECT bi FROM BillingInvoice bi
           LEFT JOIN FETCH bi.patient p
           LEFT JOIN FETCH bi.hospital h
           LEFT JOIN bi.encounter enc
           WHERE (:patientId IS NULL OR bi.patient.id = :patientId)
           AND (:hospitalId IS NULL OR bi.hospital.id = :hospitalId)
           AND (:statuses IS NULL OR bi.status IN :statuses)
           AND (CAST(:fromDate AS LocalDate) IS NULL OR bi.invoiceDate >= :fromDate)
           AND (CAST(:toDate AS LocalDate) IS NULL OR bi.invoiceDate <= :toDate)
           """;

    String FILTERED_COUNT = """
           SELECT COUNT(bi) FROM BillingInvoice bi
           LEFT JOIN bi.patient p
           LEFT JOIN bi.encounter enc
           WHERE (:patientId IS NULL OR bi.patient.id = :patientId)
           AND (:hospitalId IS NULL OR bi.hospital.id = :hospitalId)
           AND (:statuses IS NULL OR bi.status IN :statuses)
           AND (CAST(:fromDate AS LocalDate) IS NULL OR bi.invoiceDate >= :fromDate)
           AND (CAST(:toDate AS LocalDate) IS NULL OR bi.invoiceDate <= :toDate)
           """;

    /** The list search by comparing the patient's columns: the query it always was. */
    @Query(value = FILTERED_SELECT + TERM_MATCH, countQuery = FILTERED_COUNT + TERM_MATCH)
    @SuppressWarnings("java:S107")
    Page<BillingInvoice> plainFindAllWithFilters(
        @Param("patientId") UUID patientId,
        @Param("hospitalId") UUID hospitalId,
        @Param("statuses") List<InvoiceStatus> statuses,
        @Param("fromDate") LocalDate fromDate,
        @Param("toDate") LocalDate toDate,
        @Param("query") String query,
        @Param("namePattern") String namePattern,
        @Param("dob") String dob,
        @Param("phonePattern") String phonePattern,
        Pageable pageable
    );

    /** The list search through the patients' indexes ({@link #INDEXED_TERM_MATCH}). */
    @Query(value = FILTERED_SELECT + INDEXED_TERM_MATCH, countQuery = FILTERED_COUNT + INDEXED_TERM_MATCH)
    @SuppressWarnings("java:S107")
    Page<BillingInvoice> indexedFindAllWithFilters(
        @Param("patientId") UUID patientId,
        @Param("hospitalId") UUID hospitalId,
        @Param("statuses") List<InvoiceStatus> statuses,
        @Param("fromDate") LocalDate fromDate,
        @Param("toDate") LocalDate toDate,
        @Param("query") String query,
        @Param("dob") String dob,
        @Param("phonePattern") String phonePattern,
        @Param("terms") PatientSearchTerms terms,
        Pageable pageable
    );

    /**
     * The invoice list, filtered and searched (QA D1310).
     *
     * <p>When patients are read through their indexes ({@link PatientIndexReads#on()}) the term finds a
     * patient by the start of the words of the name, by the whole e-mail address, and a number by its
     * national digits ({@link #INDEXED_TERM_MATCH}); otherwise the columns are compared, as before.
     * Either way the hospital and the other filters are conditions of the one statement that reads the
     * invoices, and the database pages it.
     *
     * @param query        the lower-cased term inside {@code %…%}
     * @param phonePattern built by {@code PatientMatchKeys.phoneContainsPattern}
     */
    @SuppressWarnings("java:S107")
    default Page<BillingInvoice> findAllWithFilters(UUID patientId, UUID hospitalId, List<InvoiceStatus> statuses,
                                                    LocalDate fromDate, LocalDate toDate, String query, String dob,
                                                    String phonePattern, Pageable pageable) {
        return findAllWithFilters(patientId, hospitalId, statuses, fromDate, toDate, query,
            PatientMatchKeys.containsPatternTerm(query), dob, phonePattern, pageable);
    }

    /**
     * {@link #findAllWithFilters(UUID, UUID, List, LocalDate, LocalDate, String, String, String, Pageable)} with
     * the term as it was typed ({@code typed}), which the patient's name is matched with: its spaces kept and
     * its {@code %} and {@code _} matched as letters (review of #1675). {@code query} has them removed (QA D203).
     */
    @SuppressWarnings("java:S107")
    default Page<BillingInvoice> findAllWithFilters(UUID patientId, UUID hospitalId, List<InvoiceStatus> statuses,
                                                    LocalDate fromDate, LocalDate toDate, String query, String typed,
                                                    String dob, String phonePattern, Pageable pageable) {
        if (PatientIndexReads.on()) {
            // Review of #1675: something was typed but nothing in it can be searched through the indexes (a
            // lone "_", whose wildcards the query term drops): no invoice matches it, never every invoice.
            if (typed != null && !typed.isBlank() && query == null && dob == null && phonePattern == null) {
                return Page.empty(pageable);
            }
            String term = PatientMatchKeys.containsPatternTerm(query);
            PatientSearchTerms terms = PatientSearchTerms.of(term, term,
                PatientMatchKeys.containsPatternTerm(phonePattern))
                .withRecordNumber(hospitalId != null ? RegistrationMrnIndex.candidates(hospitalId, term)
                    : mrnEntriesAtEveryHospital(term));
            return indexedFindAllWithFilters(patientId, hospitalId, statuses, fromDate, toDate, query, dob,
                phonePattern, terms, pageable);
        }
        // QA R101-01: the name compared as the patient search compares it, folded; built from what was typed,
        // its spaces kept and its wildcards escaped (review of #1675).
        String namePattern = PatientMatchKeys.textContainsPattern(typed);
        return plainFindAllWithFilters(patientId, hospitalId, statuses, fromDate, toDate, query, namePattern, dob,
            phonePattern, pageable);
    }

    /** The list search by a term only (no birth date or phone routing): the callers before QA D1310. */
    default Page<BillingInvoice> findAllWithFilters(UUID patientId, UUID hospitalId, List<InvoiceStatus> statuses,
                                                    LocalDate fromDate, LocalDate toDate, String query,
                                                    Pageable pageable) {
        return findAllWithFilters(patientId, hospitalId, statuses, fromDate, toDate, query, null, null, pageable);
    }

    /**
     * QA D209: the billing KPIs over every invoice in scope, not one page.
     * Returns one row: {total, paid, outstanding, overdue, revenue, balance, received, refunded}.
     * QA D3981 (r77): revenue is the money kept, net of the refunds paid out ({@code InvoiceBalance.keptOf}): what
     * came in less what was handed back, as the till's day report nets them; reversed payments already left the
     * amount paid. The gross received and the refunds are returned beside it.
     * Billing-money plan PR 7: the balance is what patients owe; the payers'
     * shares are claimed from them (the bordereau, PR 12), not owed here.
     */
    @Query("""
           SELECT COUNT(bi),
                  SUM(CASE WHEN bi.status = com.example.hms.enums.InvoiceStatus.PAID THEN 1 ELSE 0 END),
                  SUM(CASE WHEN bi.status IN (com.example.hms.enums.InvoiceStatus.SENT,
                                              com.example.hms.enums.InvoiceStatus.PARTIALLY_PAID) THEN 1 ELSE 0 END),
                  SUM(CASE WHEN bi.status IN (com.example.hms.enums.InvoiceStatus.SENT,
                                              com.example.hms.enums.InvoiceStatus.PARTIALLY_PAID)
                            AND bi.dueDate < :today THEN 1 ELSE 0 END),
                  SUM(CASE WHEN bi.status <> com.example.hms.enums.InvoiceStatus.CANCELLED
                           THEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) ELSE 0 END),
                  SUM(CASE WHEN bi.status IN (com.example.hms.enums.InvoiceStatus.SENT,
                                              com.example.hms.enums.InvoiceStatus.PARTIALLY_PAID)
                           THEN COALESCE(bi.totalAmount, 0) - COALESCE(bi.payerShareTotal, 0)
                                - (COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0)) ELSE 0 END),
                  SUM(CASE WHEN bi.status <> com.example.hms.enums.InvoiceStatus.CANCELLED
                           THEN COALESCE(bi.amountPaid, 0) ELSE 0 END),
                  SUM(CASE WHEN bi.status <> com.example.hms.enums.InvoiceStatus.CANCELLED
                           THEN COALESCE(bi.amountRefunded, 0) ELSE 0 END)
             FROM BillingInvoice bi
            WHERE (:hospitalId IS NULL OR bi.hospital.id = :hospitalId)
           """)
    List<Object[]> summarize(@Param("hospitalId") UUID hospitalId, @Param("today") LocalDate today);

    /**
     * QA D1059: {@link #summarize} over the invoices dated in
     * [{@code fromDate}, {@code toDate}], so the KPI tiles follow the list's
     * date filter. No nullable date parameter (Postgres cannot type one): the
     * caller sends the widest range when a bound is open.
     */
    @Query("""
           SELECT COUNT(bi),
                  SUM(CASE WHEN bi.status = com.example.hms.enums.InvoiceStatus.PAID THEN 1 ELSE 0 END),
                  SUM(CASE WHEN bi.status IN (com.example.hms.enums.InvoiceStatus.SENT,
                                              com.example.hms.enums.InvoiceStatus.PARTIALLY_PAID) THEN 1 ELSE 0 END),
                  SUM(CASE WHEN bi.status IN (com.example.hms.enums.InvoiceStatus.SENT,
                                              com.example.hms.enums.InvoiceStatus.PARTIALLY_PAID)
                            AND bi.dueDate < :today THEN 1 ELSE 0 END),
                  SUM(CASE WHEN bi.status <> com.example.hms.enums.InvoiceStatus.CANCELLED
                           THEN COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0) ELSE 0 END),
                  SUM(CASE WHEN bi.status IN (com.example.hms.enums.InvoiceStatus.SENT,
                                              com.example.hms.enums.InvoiceStatus.PARTIALLY_PAID)
                           THEN COALESCE(bi.totalAmount, 0) - COALESCE(bi.payerShareTotal, 0)
                                - (COALESCE(bi.amountPaid, 0) - COALESCE(bi.amountRefunded, 0)) ELSE 0 END),
                  SUM(CASE WHEN bi.status <> com.example.hms.enums.InvoiceStatus.CANCELLED
                           THEN COALESCE(bi.amountPaid, 0) ELSE 0 END),
                  SUM(CASE WHEN bi.status <> com.example.hms.enums.InvoiceStatus.CANCELLED
                           THEN COALESCE(bi.amountRefunded, 0) ELSE 0 END)
             FROM BillingInvoice bi
            WHERE (:hospitalId IS NULL OR bi.hospital.id = :hospitalId)
              AND bi.invoiceDate >= :fromDate AND bi.invoiceDate <= :toDate
           """)
    List<Object[]> summarizeBetween(@Param("hospitalId") UUID hospitalId, @Param("today") LocalDate today,
                                    @Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate);

    /** QA D529: the invoices of a visit or stay, copays included (filtered by the caller). */
    List<BillingInvoice> findByEncounter_IdAndStatusNot(UUID encounterId, InvoiceStatus status);

    /** Every invoice of a visit, cancelled ones included: whether its checkout ever billed it (#1683). */
    List<BillingInvoice> findByEncounter_Id(UUID encounterId);

    /** QA D603: whether any live invoice was raised on an encounter of this stay. */
    boolean existsByEncounter_AdmissionIdAndStatusNot(UUID admissionId, InvoiceStatus status);

    /** QA D210: the paid check-in copays of a visit, still standing on their own. */
    List<BillingInvoice> findByEncounter_IdAndCheckInCopayTrueAndStatus(UUID encounterId, InvoiceStatus status);

    /**
     * QA D1165: a visit's standing check-in copays, locked: a payment taken while the visit is closed is waited for, and
     * each is read as it is once locked.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT bi FROM BillingInvoice bi WHERE bi.encounter.id = :encounterId AND bi.checkInCopay = true"
        + " AND bi.status <> com.example.hms.enums.InvoiceStatus.CANCELLED ORDER BY bi.id")
    List<BillingInvoice> findLockedStandingCopaysOf(@Param("encounterId") UUID encounterId);


    /** Review of #1276 (QA D2523): the check-in copays folded onto this visit invoice (QA D210/D428). */
    List<BillingInvoice> findByCreditedToInvoice_IdAndCheckInCopayTrue(UUID invoiceId);

    /** The invoice an earlier create with this idempotency key produced (QA D94). */
    java.util.Optional<BillingInvoice> findByHospital_IdAndClientRequestId(UUID hospitalId, UUID clientRequestId);

    /** True when the invoice carries at least one line (QA D72). */
    @Query("SELECT CASE WHEN COUNT(ii) > 0 THEN TRUE ELSE FALSE END FROM InvoiceItem ii WHERE ii.billingInvoice.id = :invoiceId")
    boolean hasItems(@Param("invoiceId") UUID invoiceId);

    /** QA CX-002: invoices per status, by the database. */
    @org.springframework.data.jpa.repository.Query("SELECT CAST(i.status AS string) AS label, COUNT(i) AS total FROM BillingInvoice i "
        + "WHERE (:hospitalId IS NULL OR i.hospital.id = :hospitalId) GROUP BY i.status")
    java.util.List<PlatformCountRows.StatusCount> countPerStatus(@Param("hospitalId") UUID hospitalId);

    /** The analytics' invoice total: one hospital's, or with a null hospital the platform's. */
    @Query("SELECT COUNT(i) FROM BillingInvoice i WHERE (:hospitalId IS NULL OR i.hospital.id = :hospitalId)")
    long countForAnalytics(@Param("hospitalId") UUID hospitalId);

    /** QA r115: this patient's unpaid drafts of the day that hold orders carried out without a visit, the oldest first. */
    @org.springframework.data.jpa.repository.Query("""
           SELECT b.id FROM BillingInvoice b
            WHERE b.patient.id = :patientId AND b.hospital.id = :hospitalId
              AND b.encounter IS NULL
              AND b.status = com.example.hms.enums.InvoiceStatus.DRAFT
              AND b.amountPaid = 0
              AND b.notesCode = :notesCode
              AND b.invoiceDate = :day
            ORDER BY b.createdAt ASC, b.id ASC
           """)
    java.util.List<UUID> findOrderDraftIds(@org.springframework.data.repository.query.Param("patientId") UUID patientId,
                                           @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
                                           @org.springframework.data.repository.query.Param("notesCode") String notesCode,
                                           @org.springframework.data.repository.query.Param("day") java.time.LocalDate day);
}
