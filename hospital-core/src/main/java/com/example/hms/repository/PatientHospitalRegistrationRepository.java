package com.example.hms.repository;

import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.payload.dto.PatientMultiHospitalSummaryDTO;
import com.example.hms.payload.dto.RegistrationDeskRow;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.security.index.PatientSearchTerms;
import com.example.hms.security.index.RegistrationMrnIndex;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PatientHospitalRegistrationRepository
    extends JpaRepository<PatientHospitalRegistration, UUID>, RegistrationMrnEntries {

    Optional<PatientHospitalRegistration> findByPatientIdAndHospitalId(UUID patientId, UUID hospitalId);

    List<PatientHospitalRegistration> findByPatientId(UUID patientId);

    List<PatientHospitalRegistration> findByHospitalId(UUID hospitalId);

    /** The bulk-export runner's patient iteration (P3 #24) — paged, stable order. */
    org.springframework.data.domain.Page<PatientHospitalRegistration> findByHospitalIdAndActiveTrue(
        UUID hospitalId, org.springframework.data.domain.Pageable pageable);

    long countByHospitalIdAndActiveTrue(UUID hospitalId);

    /**
     * Desk list for one hospital, as a flat column projection.
     *
     * <p>This replaced a {@code LEFT JOIN FETCH} of the entity graph. The fetch
     * variant read correctly but could not survive the data: {@code r.patient} is
     * mapped {@code optional = false}, so a registration whose {@code patient_id}
     * points at a deleted row made Hibernate raise {@code FetchNotFoundException}
     * while assembling the result set rather than yielding null — one orphan
     * returned a bare 500 for the entire page, and because the throw happened
     * inside this call, the mapper's per-row guards never ran. The schema has no
     * foreign keys (V1 came from Hibernate SchemaExport, which emits none), so
     * orphans are a reachable state, not a hypothetical.
     *
     * <p>Projecting also drops the fetch from ~6 statements per row to one. The
     * entity path pulled {@code Patient} → {@code User} → ({@code userRoles} →
     * {@code Role}, {@code patientProfile}) for every row,
     * the last two forced EAGER by {@code @NotFound}.
     *
     * <p>Filtered on {@code r.hospital.id} rather than the joined {@code h.id}:
     * the former reads the FK column directly, so a registration pointing at a
     * missing hospital still lists (with null hospital fields) instead of being
     * silently filtered out of the desk.
     */
    @Query("""
           SELECT new com.example.hms.payload.dto.RegistrationDeskRow(
               r.id, r.mrn,
               p.id, u.username, p.firstName, p.middleName, p.lastName,
               p.email, p.phoneNumberPrimary, p.gender,
               h.id, h.name, h.code, h.address,
               r.registrationDate, r.active,
               r.stayStatus, r.stayStatusUpdatedAt,
               r.currentRoom, r.currentBed, r.attendingPhysicianName,
               r.readyForDischargeNote, r.readyByStaffId, r.deactivationReason
           )
           FROM PatientHospitalRegistration r
           LEFT JOIN r.patient p
           LEFT JOIN p.user u
           LEFT JOIN r.hospital h
           WHERE r.hospital.id = :hospitalId
           """)
    List<RegistrationDeskRow> findDeskRowsByHospitalId(@Param("hospitalId") UUID hospitalId);

    Optional<PatientHospitalRegistration> findByPatientUserIdAndHospitalIdAndActiveTrue(UUID userId, UUID hospitalId);
    // 🔍 Add a method to find active registrations by patient user ID(Could not create query for public abstract )
    List<PatientHospitalRegistration> findByPatientUserIdAndActiveTrue(UUID userId);

    /**
     * The hospital of every registration, in ANY status, of every patient
     * record linked to this account. Ids only: an authorisation check has no
     * business decrypting a patient row.
     */
    @Query("SELECT r.hospital.id FROM PatientHospitalRegistration r WHERE r.patient.user.id = :userId")
    List<UUID> findHospitalIdsByPatientUserId(@Param("userId") UUID userId);

    // Add query to find by patient username and hospital name
    @Query("SELECT r FROM PatientHospitalRegistration r WHERE r.patient.user.username = :username AND r.hospital.name = :hospitalName")
    Optional<PatientHospitalRegistration> findByPatientUsernameAndHospitalName(@Param("username") String username, @Param("hospitalName") String hospitalName);

    @Query("SELECT r FROM PatientHospitalRegistration r WHERE r.patient.user.username = :username")
    List<PatientHospitalRegistration> findByPatientUsername(@Param("username") String username);

    @Query("SELECT r FROM PatientHospitalRegistration r WHERE r.hospital.name = :hospitalName")
    List<PatientHospitalRegistration> findByHospitalName(@Param("hospitalName") String hospitalName);

    /**
     * Whether a registration at the hospital holds this record number.
     *
     * <p>With an index key the rows are found through the blind-index entry of the number (and, until
     * the numbers are stored encrypted, through the column too), and a row counts when it holds the
     * number in any letter case: the rule of the database's own unique index on the active rows (V101,
     * V531), so a number this says is free can be written. With no index key the column is compared, as
     * before.
     */
    default boolean existsByMrnAndHospitalId(
            @NotBlank(message = "MRN is required.") String mrn,
            @NotNull(message = "Hospital ID is required.") UUID hospitalId
    ) {
        if (!BlindIndex.isConfigured()) {
            return plainExistsByMrnAndHospitalId(mrn, hospitalId);
        }
        return indexedFindByMrnAtHospital(hospitalId, RegistrationMrnIndex.candidates(hospitalId, mrn),
                RegistrationMrnIndex.columnReadable(), mrn).stream()
            .anyMatch(registration -> RegistrationMrnIndex.inAnyCase(registration.getMrn(), mrn));
    }

    /** {@link #existsByMrnAndHospitalId} by comparing the column: the query it always was. */
    @Query("SELECT COUNT(r) > 0 FROM PatientHospitalRegistration r WHERE r.mrn = :mrn AND r.hospital.id = :hospitalId")
    boolean plainExistsByMrnAndHospitalId(@Param("mrn") String mrn, @Param("hospitalId") UUID hospitalId);

    /**
     * The registrations at the hospital that the entries of a record number name, and, while the column
     * can still be compared ({@code columnReadable}), those whose column is the number. They are
     * candidates: the caller keeps the rows whose number is the one it asked for.
     */
    @Query("""
        SELECT r FROM PatientHospitalRegistration r
        WHERE r.hospital.id = :hospitalId
          AND (r.mrnBidx IN :entries OR (:columnReadable = true AND r.mrn = :mrn))
        """)
    List<PatientHospitalRegistration> indexedFindByMrnAtHospital(
        @Param("hospitalId") UUID hospitalId, @Param("entries") List<String> entries,
        @Param("columnReadable") boolean columnReadable, @Param("mrn") String mrn);
    boolean existsByPatientIdAndHospitalId(UUID patientId, UUID hospitalId);

    /** Whether the patient holds any registration, active or not (a home resolves from the earliest). */
    boolean existsByPatientId(UUID patientId);

    /** The patient holds a registration (any state) at one of these hospitals. */
    boolean existsByPatientIdAndHospitalIdIn(UUID patientId, java.util.Collection<UUID> hospitalIds);

    /** QA D1476: the patient holds a registration here and the desk deactivated it. */
    boolean existsByPatientIdAndHospitalIdAndActiveFalse(UUID patientId, UUID hospitalId);

    // 🔍 Add Spring Data fallback method
    Optional<PatientHospitalRegistration> findByPatientIdAndHospitalIdAndActiveTrue(UUID patientId, UUID hospitalId);

    // ✅ Fallback with proper logging
    default boolean isPatientRegisteredInHospitalFixed(UUID patientId, UUID hospitalId) {
        Optional<PatientHospitalRegistration> result = findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId);
        return result.isPresent();
    }

    /**
     * The registration that holds this record number, as it is written, at the hospital of this name.
     *
     * <p>With an index key the rows are found through the blind-index entries of the number (and, until
     * the numbers are stored encrypted, through the column too), and a row is kept when its number is
     * exactly the one asked for. With no index key the column is compared, as before.
     *
     * @throws IncorrectResultSizeDataAccessException when more than one registration answers, as before
     */
    default Optional<PatientHospitalRegistration> findByMrnAndHospitalName(String mrn, String hospitalName) {
        if (!BlindIndex.isConfigured()) {
            return plainFindByMrnAndHospitalName(mrn, hospitalName);
        }
        List<PatientHospitalRegistration> found = indexedFindByMrnAndHospitalName(hospitalName,
                mrnEntriesAtEveryHospital(mrn), RegistrationMrnIndex.columnReadable(), mrn).stream()
            .filter(registration -> RegistrationMrnIndex.exactly(registration.getMrn(), mrn))
            .toList();
        if (found.size() > 1) {
            throw new IncorrectResultSizeDataAccessException(1, found.size());
        }
        return found.stream().findFirst();
    }

    /** {@link #findByMrnAndHospitalName} by comparing the column: the query it always was. */
    @Query("SELECT r FROM PatientHospitalRegistration r WHERE r.mrn = :mrn AND r.hospital.name = :hospitalName")
    Optional<PatientHospitalRegistration> plainFindByMrnAndHospitalName(@Param("mrn") String mrn, @Param("hospitalName") String hospitalName);

    /** The candidates of {@link #findByMrnAndHospitalName}, as {@link #indexedFindByMrnAtHospital}. */
    @Query("""
        SELECT r FROM PatientHospitalRegistration r
        WHERE r.hospital.name = :hospitalName
          AND (r.mrnBidx IN :entries OR (:columnReadable = true AND r.mrn = :mrn))
        """)
    List<PatientHospitalRegistration> indexedFindByMrnAndHospitalName(
        @Param("hospitalName") String hospitalName, @Param("entries") List<String> entries,
        @Param("columnReadable") boolean columnReadable, @Param("mrn") String mrn);

    /**
     * The active registrations at the hospital whose record number, patient e-mail address, account
     * name, registration name or patient name (first and last, or first, middle and last) is the
     * identifier, in any letter case.
     *
     * <p>When patients are read through their indexes ({@link PatientIndexReads#on()}) the patient's
     * e-mail address and name are matched through the blind index and the name search tokens, the
     * record number through its own entry, and each candidate is then checked against its own decrypted
     * values: an encrypted column cannot be compared by the database. Until the record number and the
     * registration name are stored encrypted their columns are compared too, as before; once they are,
     * the registration name is found through the patient's name it is a copy of. Otherwise the columns
     * are compared, as before.
     */
    default List<PatientHospitalRegistration> findActiveByHospitalIdAndIdentifier(UUID hospitalId, String identifier) {
        if (PatientIndexReads.on()) {
            if (identifier == null || identifier.isBlank()) {
                return List.of();
            }
            PatientSearchTerms terms = PatientSearchTerms.of(identifier, identifier, null);
            return indexedFindActiveByHospitalIdAndIdentifier(hospitalId, identifier, terms,
                    RegistrationMrnIndex.candidates(hospitalId, identifier),
                    RegistrationMrnIndex.columnReadable()).stream()
                .filter(registration -> RegistrationIdentifierMatch.matches(registration, identifier))
                .toList();
        }
        return plainFindActiveByHospitalIdAndIdentifier(hospitalId, identifier);
    }

    @Query("""
        SELECT r FROM PatientHospitalRegistration r
        JOIN FETCH r.patient p
        LEFT JOIN FETCH p.user u
        WHERE r.hospital.id = :hospitalId
          AND r.active = true
          AND (
                r.mrnBidx IN :mrnEntries
             OR (:columnReadable = true AND LOWER(r.mrn) = LOWER(CAST(:identifier AS string)))
             OR (""" + PatientContactMatch.OF_OWN_ORGANISATION + """
                 AND p.emailBidx IN :#{#terms.emails})
             OR LOWER(COALESCE(u.username, '')) = LOWER(CAST(:identifier AS string))
             OR (:columnReadable = true
                 AND LOWER(COALESCE(r.patientFullName, '')) = LOWER(CAST(:identifier AS string)))
             OR """ + PatientSearchTerms.NAME_HELD_BY_P + """
          )
    """)
    List<PatientHospitalRegistration> indexedFindActiveByHospitalIdAndIdentifier(
        @Param("hospitalId") UUID hospitalId, @Param("identifier") String identifier,
        @Param("terms") PatientSearchTerms terms, @Param("mrnEntries") List<String> mrnEntries,
        @Param("columnReadable") boolean columnReadable);

    @Query("""
        SELECT r FROM PatientHospitalRegistration r
        JOIN FETCH r.patient p
        WHERE r.hospital.id = :hospitalId
          AND r.active = true
          AND (
                LOWER(r.mrn) = LOWER(CAST(:identifier AS string))
             OR (""" + PatientContactMatch.OF_OWN_ORGANISATION + """
                 AND LOWER(COALESCE(p.email, '')) = LOWER(CAST(:identifier AS string)))
             OR LOWER(COALESCE(p.user.username, '')) = LOWER(CAST(:identifier AS string))
             OR LOWER(COALESCE(r.patientFullName, '')) = LOWER(CAST(:identifier AS string))
             OR LOWER(CONCAT(COALESCE(p.firstName, ''), ' ', COALESCE(p.lastName, ''))) = LOWER(CAST(:identifier AS string))
             OR (p.middleName IS NOT NULL AND LOWER(CONCAT(COALESCE(p.firstName, ''), ' ', p.middleName, ' ',
                 COALESCE(p.lastName, ''))) = LOWER(CAST(:identifier AS string)))
          )
    """)
    List<PatientHospitalRegistration> plainFindActiveByHospitalIdAndIdentifier(@Param("hospitalId") UUID hospitalId,
                                                                               @Param("identifier") String identifier);

        @Query("""
                SELECT r FROM PatientHospitalRegistration r
                JOIN FETCH r.patient p
                LEFT JOIN FETCH p.user u
                LEFT JOIN FETCH u.patientProfile
                WHERE r.hospital.id = :hospitalId
                    AND r.active = true
        """)
        List<PatientHospitalRegistration> findActiveForHospitalWithPatient(@Param("hospitalId") UUID hospitalId);

    /**
     * QA D1314: who a nurse's lists are for, and nothing else. They built each
     * row from {@link #findActiveForHospitalWithPatient}, which loads the
     * patient and the account (and more statements per account), then enriched
     * it with the vitals and the allergies: for every registered patient, on
     * every read.
     */
    @Query("""
        SELECT new com.example.hms.payload.dto.nurse.NursePatientNameRow(
            p.id, p.firstName, p.middleName, p.lastName, r.patientFullName, r.registrationDate, r.readyByStaffId)
        FROM PatientHospitalRegistration r
        JOIN r.patient p
        WHERE r.hospital.id = :hospitalId
          AND r.active = true
        """)
    List<com.example.hms.payload.dto.nurse.NursePatientNameRow> findActiveNamesForHospital(@Param("hospitalId") UUID hospitalId);

    /**
     * The patients registered at more than one hospital, one row per registration, by patient name
     * (last, then first) and hospital name. The name parts are read as attributes and joined here: the
     * columns may be stored encrypted, so the database can neither join nor order them.
     */
    default List<PatientMultiHospitalSummaryDTO> findPatientsRegisteredInMultipleHospitals() {
        return findMultiHospitalRegistrationRows().stream()
            .sorted(MultiHospitalRegistrationRow.ORDER)
            .map(MultiHospitalRegistrationRow::toSummary)
            .toList();
    }

    @Query("""
        SELECT new com.example.hms.repository.MultiHospitalRegistrationRow(
            p.id, p.firstName, p.middleName, p.lastName, h.id, h.name)
        FROM PatientHospitalRegistration r
        JOIN r.patient p
        JOIN r.hospital h
        WHERE p.id IN (
            SELECT r2.patient.id
            FROM PatientHospitalRegistration r2
            GROUP BY r2.patient.id
            HAVING COUNT(DISTINCT r2.hospital.id) > 1
        )
    """)
    List<MultiHospitalRegistrationRow> findMultiHospitalRegistrationRows();

    /**
     * {@link #findPatientsRegisteredInMultipleHospitals()} for the patients registered at one hospital: every
     * active registration of each, that hospital's and the others'. A registration that was deactivated is
     * neither counted nor named. Which of the others a caller may be shown is the service's to decide.
     */
    default List<PatientMultiHospitalSummaryDTO> findPatientsRegisteredInMultipleHospitalsIncluding(UUID hospitalId) {
        return findMultiHospitalRegistrationRowsIncluding(hospitalId).stream()
            .sorted(MultiHospitalRegistrationRow.ORDER)
            .map(MultiHospitalRegistrationRow::toSummary)
            .toList();
    }

    @Query("""
        SELECT new com.example.hms.repository.MultiHospitalRegistrationRow(
            p.id, p.firstName, p.middleName, p.lastName, h.id, h.name)
        FROM PatientHospitalRegistration r
        JOIN r.patient p
        JOIN r.hospital h
        WHERE r.active = true
        AND p.id IN (
            SELECT r2.patient.id
            FROM PatientHospitalRegistration r2
            WHERE r2.active = true
            GROUP BY r2.patient.id
            HAVING COUNT(DISTINCT r2.hospital.id) > 1
        )
        AND p.id IN (
            SELECT r3.patient.id
            FROM PatientHospitalRegistration r3
            WHERE r3.hospital.id = :hospitalId
              AND r3.active = true
        )
    """)
    List<MultiHospitalRegistrationRow> findMultiHospitalRegistrationRowsIncluding(@Param("hospitalId") UUID hospitalId);

    /** The patients a hospital registers whose chart is restricted, in one query. */
    @Query("""
        SELECT DISTINCT r.patient.id
        FROM PatientHospitalRegistration r
        WHERE r.hospital.id = :hospitalId
          AND r.patient.chartRestricted = true
        """)
    List<UUID> findChartRestrictedPatientIdsRegisteredAt(@Param("hospitalId") UUID hospitalId);

    /** Every hospital that registers a patient of this hospital (itself included), in one query. */
    @Query("""
        SELECT DISTINCT h
        FROM PatientHospitalRegistration r
        JOIN r.hospital h
        WHERE r.patient.id IN (
            SELECT r3.patient.id FROM PatientHospitalRegistration r3 WHERE r3.hospital.id = :hospitalId)
        """)
    List<com.example.hms.model.Hospital> findHospitalsOfPatientsRegisteredAt(@Param("hospitalId") UUID hospitalId);

    /**
     * QA r115: this patient's registration here, locked until the caller's transaction ends, so two orders carried out
     * without a visit are billed one after the other.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM PatientHospitalRegistration r WHERE r.patient.id = :patientId AND r.hospital.id = :hospitalId "
        + "ORDER BY r.id")
    List<PatientHospitalRegistration> lockForBilling(@Param("patientId") UUID patientId,
                                                     @Param("hospitalId") UUID hospitalId);

    /**
     * The analytics' registration trend of one hospital: its registrations per day of a window, both ends
     * included, by the day the patient was registered THERE. A registration since deactivated still happened
     * that day, so it stays on the trend.
     */
    @Query("SELECT r.registrationDate AS day, COUNT(r) AS total FROM PatientHospitalRegistration r "
        + "WHERE r.hospital.id = :hospitalId AND r.registrationDate BETWEEN :from AND :to GROUP BY r.registrationDate")
    List<PlatformCountRows.DayCount> countRegistrationsPerDay(@Param("from") java.time.LocalDate from,
                                                              @Param("to") java.time.LocalDate to,
                                                              @Param("hospitalId") UUID hospitalId);
}
