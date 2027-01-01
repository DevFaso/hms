package com.example.hms.repository;

import com.example.hms.model.Encounter;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import com.example.hms.enums.EncounterStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface EncounterRepository
    extends JpaRepository<Encounter, UUID>, JpaSpecificationExecutor<Encounter> {

    /**
     * Owner decision 2026-12-15 (one invoice per delivery episode): serialises the automatic charges of one visit
     * (the birth charge and the checkout), row lock until the transaction ends, so two of them never each open an
     * invoice for the same episode.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM Encounter e WHERE e.id = :id")
    Optional<Encounter> lockById(@Param("id") UUID id);

    @org.springframework.data.jpa.repository.Query("""
        SELECT e FROM Encounter e
        JOIN FETCH e.patient p
        JOIN FETCH p.user pu
        LEFT JOIN FETCH pu.patientProfile
        LEFT JOIN FETCH e.staff s
        LEFT JOIN FETCH s.user su
        LEFT JOIN FETCH su.patientProfile
        LEFT JOIN FETCH e.department d
        LEFT JOIN FETCH e.hospital h
        LEFT JOIN FETCH e.appointment a
        WHERE p.id = :patientId
    """)
    List<Encounter> findByPatient_Id(@org.springframework.data.repository.query.Param("patientId") UUID patientId);

    /**
     * The patient's visits recorded at any hospital but this one, with their
     * department: what {@code RecordAccessPolicy.withheldVisits} judges.
     * Patient-wide on purpose (a restricted visit must be known to be
     * withheld); it is never mapped to a response.
     */
    @org.springframework.data.jpa.repository.Query("""
        SELECT e FROM Encounter e
        LEFT JOIN FETCH e.department
        WHERE e.patient.id = :patientId
          AND e.hospital.id <> :actingHospitalId
    """)
    List<Encounter> findRecordedElsewhere(@org.springframework.data.repository.query.Param("patientId") UUID patientId,
                                          @org.springframework.data.repository.query.Param("actingHospitalId") UUID actingHospitalId);

    // Encounters by STAFF/DOCTOR (also fully fetched)
    @org.springframework.data.jpa.repository.Query("""
        SELECT e FROM Encounter e
        JOIN FETCH e.patient p
        JOIN FETCH p.user pu
        LEFT JOIN FETCH pu.patientProfile
        JOIN FETCH e.staff s
        JOIN FETCH s.user su
        LEFT JOIN FETCH su.patientProfile
        LEFT JOIN FETCH e.department d
        LEFT JOIN FETCH e.hospital h
        LEFT JOIN FETCH e.appointment a
        WHERE s.id = :staffId
    """)
    List<Encounter> findByStaff_Id(@org.springframework.data.repository.query.Param("staffId") UUID staffId);

    /** The visits of the clinician of this record at one hospital, under any of their records. */
    @org.springframework.data.jpa.repository.Query("""
        SELECT e FROM Encounter e
        JOIN FETCH e.patient p
        JOIN FETCH p.user pu
        LEFT JOIN FETCH pu.patientProfile
        JOIN FETCH e.staff s
        JOIN FETCH s.user su
        LEFT JOIN FETCH su.patientProfile
        LEFT JOIN FETCH e.department d
        LEFT JOIN FETCH e.hospital h
        LEFT JOIN FETCH e.appointment a
        WHERE su.id = (SELECT own.user.id FROM Staff own WHERE own.id = :staffId)
          AND h.id = :hospitalId
    """)
    List<Encounter> findByStaff_IdAndHospital_Id(@org.springframework.data.repository.query.Param("staffId") UUID staffId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);

    // Advanced filtering for performance
    Page<Encounter> findByHospital_IdAndStatus(UUID hospitalId, EncounterStatus status, Pageable pageable);

    Page<Encounter> findByPatient_IdAndHospital_Id(UUID patientId, UUID hospitalId, Pageable pageable);


    Optional<Encounter> findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
        UUID patientId,
        UUID staffId,
        UUID hospitalId);

    // Date range filtering
    Page<Encounter> findByHospital_IdAndEncounterDateBetween(UUID hospitalId, LocalDateTime from, LocalDateTime to, Pageable pageable);

    // Combined filters for flexible search
    Page<Encounter> findByHospital_IdAndPatient_IdAndStatusAndEncounterDateBetween(
        UUID hospitalId,
        UUID patientId,
        EncounterStatus status,
        LocalDateTime from,
        LocalDateTime to,
        Pageable pageable
    );

    boolean existsById(UUID id);

    /** Whether any encounter was recorded under this assignment (the attending's). */
    boolean existsByAssignment_Id(UUID assignmentId);

    // Duplicate guards
    /** QA r81 D4115: an open visit of this type, for this patient, in this department, within the day. */
    boolean existsByHospital_IdAndPatient_IdAndDepartment_IdAndEncounterTypeAndStatusInAndEncounterDateBetween(
        UUID hospitalId, UUID patientId, UUID departmentId, com.example.hms.enums.EncounterType encounterType,
        java.util.Collection<com.example.hms.enums.EncounterStatus> statuses, LocalDateTime from, LocalDateTime to
    );
    boolean existsByHospital_IdAndPatient_IdAndEncounterDate(
        UUID hospitalId, UUID patientId, LocalDateTime encounterDate
    );

    boolean existsByHospital_IdAndPatient_IdAndAppointment_IdAndEncounterDate(
        UUID hospitalId, UUID patientId, UUID appointmentId, LocalDateTime encounterDate
    );

    interface AuditVisitCode {
        UUID getVisitId();
        UUID getHospitalId();
        UUID getPatientId();
        String getCode();
    }

    @Query("""
        select e.id as visitId, e.hospital.id as hospitalId, e.patient.id as patientId, e.code as code
        from Encounter e where e.id in :visits and e.hospital.id in :hospitals and e.patient.id in :patients
        """)
    List<AuditVisitCode> auditVisitCodes(@Param("visits") Collection<UUID> visits,
                                        @Param("hospitals") Collection<UUID> hospitals,
                                        @Param("patients") Collection<UUID> patients);

    Optional<Encounter> findByIdAndHospital_Id(@org.springframework.lang.NonNull UUID id, UUID hospitalId);

    /** Owner decision 2026-12-12 (V690): the visits an admission ended when it began, read inside its hospital. */
    List<Encounter> findByLedToAdmissionIdAndHospital_Id(UUID ledToAdmissionId, UUID hospitalId);

    /** Owner decision 2026-12-12: the stay's own visits (the admission's encounters), read inside its hospital. */
    List<Encounter> findByAdmissionIdAndHospital_Id(UUID admissionId, UUID hospitalId);

    Optional<Encounter> findByCode(String code);

    /** The visit a code names at {@code hospitalId} (any, when null), without loading it: it is locked before it is read. */
    @Query("SELECT e.id FROM Encounter e WHERE e.code = :code AND (:hospitalId IS NULL OR e.hospital.id = :hospitalId)")
    Optional<UUID> findIdByCode(@Param("code") String code, @Param("hospitalId") UUID hospitalId);

    // Find active (in-progress) encounters for a specific doctor — used for "roomed patients"
    @org.springframework.data.jpa.repository.Query("SELECT e FROM Encounter e WHERE e.staff.user.id" + StaffRepository.PERSON
            + " AND e.hospital.id = :hospitalId"
            + " AND e.status = :status")
    List<Encounter> findByStaff_IdAndStatus(
        @org.springframework.data.repository.query.Param("staffId") UUID staffId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("status") EncounterStatus status);

    /**
     * The same person's visits at the same hospital as {@link #findByStaff_IdAndStatus}, in any of
     * {@code statuses}, each visit once: one read, so a visit that changes status meanwhile is not
     * met under two of them.
     */
    @org.springframework.data.jpa.repository.Query("SELECT e FROM Encounter e WHERE e.staff.user.id" + StaffRepository.PERSON
            + " AND e.hospital.id = :hospitalId"
            + " AND e.status IN :statuses")
    List<Encounter> findByStaff_IdAndStatusIn(
        @org.springframework.data.repository.query.Param("staffId") UUID staffId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("statuses") Collection<EncounterStatus> statuses);

    /**
     * The patient's visits still open, with the clinician who holds each: the
     * portal's care team and message recipients (QA D115). The patient's own
     * chart across hospitals — ownership is the bound, not a hospital scope.
     */
    @Query("""
        SELECT e FROM Encounter e
        JOIN FETCH e.staff s
        JOIN FETCH s.user su
        LEFT JOIN FETCH su.patientProfile
        LEFT JOIN FETCH e.hospital
        WHERE e.patient.id = :patientId
          AND e.status NOT IN :closed
          AND """ + NOT_PRESCRIPTION_ANCHOR + """
        ORDER BY e.encounterDate DESC
    """)
    List<Encounter> findOpenWithClinicianByPatientId(@Param("patientId") UUID patientId,
                                                     @Param("closed") Collection<EncounterStatus> closed);

    /**
     * QA D6408 (r94): the patient's completed visits since a date, with the clinician who held each. A patient
     * seen and checked out had an empty care team: only open visits were read. Ownership is the bound, as above.
     * A prescription's anchor (always COMPLETED) is not a visit and names no clinician the patient saw.
     */
    @Query("""
        SELECT e FROM Encounter e
        JOIN FETCH e.staff s
        JOIN FETCH s.user su
        LEFT JOIN FETCH su.patientProfile
        LEFT JOIN FETCH e.hospital
        WHERE e.patient.id = :patientId
          AND e.status = :completed
          AND e.encounterDate >= :since
          AND """ + NOT_PRESCRIPTION_ANCHOR + """
        ORDER BY e.encounterDate DESC
    """)
    List<Encounter> findCompletedWithClinicianByPatientIdSince(@Param("patientId") UUID patientId,
                                                               @Param("completed") EncounterStatus completed,
                                                               @Param("since") java.time.LocalDateTime since);

    Optional<Encounter> findFirstByPatient_IdAndHospital_IdAndStatusInOrderByEncounterDateDesc(
        UUID patientId, UUID hospitalId, java.util.Collection<EncounterStatus> statuses);

    // Find the most recent encounter for a patient at a hospital in a given status
    Optional<Encounter> findFirstByPatient_IdAndHospital_IdAndStatusOrderByEncounterDateDesc(
        UUID patientId, UUID hospitalId, EncounterStatus status);

    @Query("SELECT e FROM Encounter e WHERE e.appointment.id IN :appointmentIds")
    List<Encounter> findByAppointmentIdIn(@Param("appointmentIds") List<UUID> appointmentIds);

    /**
     * QA D2730: the visits a set of rows was recorded in, with the department
     * their sensitivity defaults from. By id only, no tenant scope: the caller
     * already holds rows of one patient and asks only for their category.
     */
    @Query("SELECT e FROM Encounter e LEFT JOIN FETCH e.department WHERE e.id IN :ids")
    List<Encounter> findWithDepartmentByIdIn(@Param("ids") java.util.Collection<UUID> ids);

    /**
     * The day's walk-ins: encounters with no appointment. QA D791: a
     * prescription's anchor has no appointment either, and is not a walk-in.
     */
    @Query("SELECT e FROM Encounter e WHERE e.hospital.id = :hospitalId AND e.appointment IS NULL AND e.encounterDate >= :from AND e.encounterDate < :to AND " + NOT_PRESCRIPTION_ANCHOR)
    List<Encounter> findWalkInsForHospitalAndPeriod(@Param("hospitalId") UUID hospitalId, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /**
     * QA D1021: the visits of a hospital still open ({@code open}) that began
     * before {@code before}, walk-ins and booked ones alike. A visit that
     * arrived at 23:57 stays on the desk's queue after midnight until it is
     * seen, closed or marked left-without-being-seen.
     */
    @Query("SELECT e FROM Encounter e WHERE e.hospital.id = :hospitalId AND e.encounterDate < :before"
        + " AND e.status IN :open AND " + NOT_PRESCRIPTION_ANCHOR)
    List<Encounter> findOpenStartedBefore(@Param("hospitalId") UUID hospitalId,
                                          @Param("before") LocalDateTime before,
                                          @Param("open") Collection<EncounterStatus> open);

    /**
     * Fetch all encounters for a hospital within a date range, eagerly loading
     * patient, staff (with user), department, and appointment to avoid N+1 (MVP 5 tracker board).
     * QA D791: a prescription's anchor is not on the board (it read as a completed visit).
     */
    @Query("""
        SELECT DISTINCT e FROM Encounter e
        JOIN FETCH e.patient p
        LEFT JOIN FETCH p.hospitalRegistrations
        LEFT JOIN FETCH e.staff s
        LEFT JOIN FETCH s.user su
        LEFT JOIN FETCH su.patientProfile
        LEFT JOIN FETCH e.department d
        LEFT JOIN FETCH e.appointment a
        WHERE e.hospital.id = :hospitalId
          AND e.encounterDate >= :from
          AND e.encounterDate < :to
          AND """ + NOT_PRESCRIPTION_ANCHOR)
    List<Encounter> findAllByHospitalAndDateRange(
            @Param("hospitalId") UUID hospitalId,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to);

    /**
     * Carry-over encounters: active (non-terminal) encounters from <em>before</em> a
     * cut-off date.  Used by the patient tracker board to surface encounters that
     * started on a prior day and are still in progress.
     */
    @Query("""
        SELECT DISTINCT e FROM Encounter e
        JOIN FETCH e.patient p
        LEFT JOIN FETCH p.hospitalRegistrations
        LEFT JOIN FETCH e.staff s
        LEFT JOIN FETCH s.user su
        LEFT JOIN FETCH su.patientProfile
        LEFT JOIN FETCH e.department d
        LEFT JOIN FETCH e.appointment a
        WHERE e.hospital.id = :hospitalId
          AND e.encounterDate < :before
          AND e.status NOT IN :terminalStatuses
    """)
    List<Encounter> findCarryOverEncounters(
            @Param("hospitalId") UUID hospitalId,
            @Param("before") LocalDateTime before,
            @Param("terminalStatuses") Collection<EncounterStatus> terminalStatuses);

    /**
     * Find all non-terminal encounters for a patient at a specific hospital.
     * Used when discharging an admission to auto-complete the linked encounter.
     */
    List<Encounter> findByPatient_IdAndHospital_IdAndStatusNotIn(
            UUID patientId, UUID hospitalId, Collection<EncounterStatus> statuses);

    /** An admission's own open encounters (QA D134): what its discharge closes. */
    List<Encounter> findByAdmissionIdAndStatusNotIn(UUID admissionId, Collection<EncounterStatus> statuses);

    /**
     * The patient's open hospital stays at this hospital, latest first (QA
     * D136, D414): what a new order with no encounter named is filed on. QA
     * D1393: an encounter whose admission has ended ({@code endedStays}) is no
     * open stay, whatever its own status says. Cancelled stays left their
     * encounters IN_PROGRESS, so every later order landed on the stay that
     * never happened and the pharmacy refused it. {@code admissionId} is a bare
     * column with no key, so a missing admission row does not end a stay.
     */
    @Query("""
        SELECT e FROM Encounter e
        WHERE e.patient.id = :patientId
          AND e.hospital.id = :hospitalId
          AND e.admissionId IS NOT NULL
          AND e.status NOT IN :closedStatuses
          AND NOT EXISTS (
              SELECT a.id FROM Admission a
              WHERE a.id = e.admissionId AND a.status IN :endedStays)
        ORDER BY e.encounterDate DESC, e.id DESC
    """)
    List<Encounter> findOpenStayEncounters(
            @Param("patientId") UUID patientId,
            @Param("hospitalId") UUID hospitalId,
            @Param("closedStatuses") Collection<EncounterStatus> closedStatuses,
            @Param("endedStays") Collection<com.example.hms.enums.AdmissionStatus> endedStays);

    /** An admission's own encounter, most recent first (QA D135). */
    Optional<Encounter> findFirstByAdmissionIdOrderByEncounterDateDesc(UUID admissionId);

    /**
     * QA R97-38: an admission's own encounter of one type, of this patient at this hospital, most recent
     * first. The hospital, the patient and the type are part of the question, before the first row is taken:
     * a newer visit of another type, or a row of another hospital, is never the answer.
     */
    Optional<Encounter> findFirstByAdmissionIdAndHospital_IdAndPatient_IdAndEncounterTypeOrderByEncounterDateDesc(
        UUID admissionId, UUID hospitalId, UUID patientId, com.example.hms.enums.EncounterType encounterType);

    /**
     * Unpaged list of encounters for a patient at a specific hospital, eagerly fetching
     * associations to avoid N+1 (used by record sharing).
     */
    @Query("""
        SELECT e FROM Encounter e
        JOIN FETCH e.patient p
        JOIN FETCH p.user pu
        LEFT JOIN FETCH pu.patientProfile
        LEFT JOIN FETCH e.staff s
        LEFT JOIN FETCH s.user su
        LEFT JOIN FETCH su.patientProfile
        LEFT JOIN FETCH e.department d
        LEFT JOIN FETCH e.hospital h
        LEFT JOIN FETCH e.appointment a
        WHERE p.id = :patientId
          AND e.hospital.id = :hospitalId
    """)
    List<Encounter> findAllByPatient_IdAndHospital_Id(
            @Param("patientId") UUID patientId,
            @Param("hospitalId") UUID hospitalId);

    /** D6219: a projection only, scoped before execution; prescription anchors are not visits. */
    @Query("SELECT new com.example.hms.payload.dto.FrontDeskVisitDTO("
        + "e.id, e.encounterDate, e.encounterType, e.status, d.name) "
        + "FROM Encounter e LEFT JOIN e.department d "
        + "WHERE e.patient.id = :patientId AND e.hospital.id = :hospitalId AND "
        + NOT_PRESCRIPTION_ANCHOR + " ORDER BY e.encounterDate DESC, e.id DESC")
    org.springframework.data.domain.Slice<com.example.hms.payload.dto.FrontDeskVisitDTO> findFrontDeskVisitHistory(
        @Param("patientId") UUID patientId, @Param("hospitalId") UUID hospitalId, Pageable pageable);

    /**
     * r94: the inputs of {@code SensitivityClassifier.effectiveCategory(explicit, department)}
     * for the visits of one desk history page: [encounter id, explicit category, department].
     */
    @Query("SELECT e.id, e.sensitivityCategory, d FROM Encounter e LEFT JOIN e.department d WHERE e.id IN :ids")
    List<Object[]> findSensitivityInputsByIdIn(@Param("ids") Collection<UUID> ids);

    /**
     * Paged variant for the chart-review aggregator. Eagerly fetches the few
     * associations the chart-review DTO needs (staff/user, department,
     * hospital) so we avoid N+1 lookups on the rendered rows. Sort + limit
     * are applied at the DB level via the {@link Pageable} argument.
     */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "department", "hospital"})
    Page<Encounter> findByPatient_IdOrderByEncounterDateDesc(UUID patientId, Pageable pageable);

    /** Hospital-scoped paged variant for the chart-review aggregator. */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "department", "hospital"})
    Page<Encounter> findByPatient_IdAndHospital_IdOrderByEncounterDateDesc(
        UUID patientId, UUID hospitalId, Pageable pageable);

    /** E9 #59e — across the readable hospitals ({@code RecordAccessPolicy.readableHospitalIds}). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "department", "hospital"})
    List<Encounter> findByPatient_IdAndHospital_IdInOrderByEncounterDateDesc(UUID patientId, Collection<UUID> hospitalIds);

    /** E9 #60 — the paged sibling, for the chart review. */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "department", "hospital"})
    Page<Encounter> findByPatient_IdAndHospital_IdInOrderByEncounterDateDesc(
        UUID patientId, Collection<UUID> hospitalIds, Pageable pageable);

    /**
     * Find COMPLETED encounters for a patient that do NOT have a corresponding
     * discharge summary. Used by the patient portal to backfill missing summaries.
     */
    @Query("""
        SELECT e FROM Encounter e
        JOIN FETCH e.patient p
        JOIN FETCH e.staff s
        LEFT JOIN FETCH e.hospital h
        LEFT JOIN FETCH e.assignment a
        WHERE p.id = :patientId
          AND e.status = com.example.hms.enums.EncounterStatus.COMPLETED
          AND NOT EXISTS (
              SELECT 1 FROM com.example.hms.model.discharge.DischargeSummary ds
              WHERE ds.encounter.id = e.id
          )
        ORDER BY e.checkoutTimestamp DESC
    """)
    List<Encounter> findCompletedWithoutDischargeSummary(@Param("patientId") UUID patientId);

    /**
     * Look up an encounter by the HL7 v2 reconciliation key
     * (MSH-3, MSH-4, PV1-19, hospital). Backed by the partial
     * unique index {@code uk_encounter_external_visit} added in V99.
     * Used by the ADT visit-sync projection to apply A08 updates to
     * the right Encounter row without scanning by patient.
     */
    Optional<Encounter> findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospital_Id(
        String externalSendingApplication,
        String externalSendingFacility,
        String externalVisitNumber,
        UUID hospitalId
    );

    /** Hospital-scoped tile count for the super-admin dashboard. */
    long countByHospital_Id(UUID hospitalId);

    /**
     * QA D759/D791: a prescription written outside any visit hangs on an
     * encounter of its own ({@link Encounter#PRESCRIPTION_ANCHOR_NOTE}). It is
     * bookkeeping, not a visit: everything that counts or lists visits leaves
     * it out with this clause (the guard is {@code PrescriptionAnchorExclusionGuardTest}).
     * A NULL note is a visit, so the clause is not a plain {@code <>}.
     */
    String NOT_PRESCRIPTION_ANCHOR =
        "(e.notes IS NULL OR e.notes <> '" + Encounter.PRESCRIPTION_ANCHOR_NOTE + "')";

    /** QA D791: the super-admin dashboard's visit count, platform-wide. */
    @Query("SELECT COUNT(e) FROM Encounter e WHERE " + NOT_PRESCRIPTION_ANCHOR)
    long countVisits();

    /** QA D791: the super-admin dashboard's visit count at one hospital. */
    @Query("SELECT COUNT(e) FROM Encounter e WHERE e.hospital.id = :hospitalId AND " + NOT_PRESCRIPTION_ANCHOR)
    long countVisitsByHospitalId(@Param("hospitalId") UUID hospitalId);

    /** QA D791: the encounter-activity report's rows, visits only. */
    @Query(value = "SELECT e FROM Encounter e WHERE e.hospital.id = :hospitalId"
            + " AND e.encounterDate BETWEEN :from AND :to AND " + NOT_PRESCRIPTION_ANCHOR,
        countQuery = "SELECT COUNT(e) FROM Encounter e WHERE e.hospital.id = :hospitalId"
            + " AND e.encounterDate BETWEEN :from AND :to AND " + NOT_PRESCRIPTION_ANCHOR)
    Page<Encounter> findVisitsByHospitalAndDateBetween(@Param("hospitalId") UUID hospitalId,
                                                       @Param("from") LocalDateTime from,
                                                       @Param("to") LocalDateTime to,
                                                       Pageable pageable);

    /** QA D791: the chart review's Encounters tab ("Revue de dossier"), visits only, newest first. */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "department", "hospital"})
    @Query(value = "SELECT e FROM Encounter e WHERE e.patient.id = :patientId AND " + NOT_PRESCRIPTION_ANCHOR
            + " ORDER BY e.encounterDate DESC",
        countQuery = "SELECT COUNT(e) FROM Encounter e WHERE e.patient.id = :patientId AND " + NOT_PRESCRIPTION_ANCHOR)
    Page<Encounter> findVisitsByPatientId(@Param("patientId") UUID patientId, Pageable pageable);

    /** QA D791: the same across the readable hospitals ({@code RecordAccessPolicy.readableHospitalIds}). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patient", "staff", "staff.user", "staff.user.patientProfile", "department", "hospital"})
    @Query(value = "SELECT e FROM Encounter e WHERE e.patient.id = :patientId AND e.hospital.id IN :hospitalIds AND "
            + NOT_PRESCRIPTION_ANCHOR + " ORDER BY e.encounterDate DESC",
        countQuery = "SELECT COUNT(e) FROM Encounter e WHERE e.patient.id = :patientId AND e.hospital.id IN :hospitalIds AND "
            + NOT_PRESCRIPTION_ANCHOR)
    Page<Encounter> findVisitsByPatientIdAndHospitalIdIn(@Param("patientId") UUID patientId,
                                                         @Param("hospitalIds") Collection<UUID> hospitalIds,
                                                         Pageable pageable);

    /** E8 #48 — every encounter of this patient here; the resolver applies the status/decay rule. */
    List<Encounter> findByPatient_IdAndHospital_Id(UUID patientId, UUID hospitalId);

    /**
     * R116-P1-01: the visits of this patient here closed between two times (begun, for one not closed), a stay's own
     * left out. Read only by the one assembly of an admission's episode ({@code ConsultationFeeDecision#episodeMembers}).
     */
    @Query("SELECT e FROM Encounter e WHERE e.patient.id = :patientId AND e.hospital.id = :hospitalId "
        + "AND e.admissionId IS NULL AND COALESCE(e.checkoutTimestamp, e.encounterDate) BETWEEN :from AND :to AND " + NOT_PRESCRIPTION_ANCHOR
        + " ORDER BY e.encounterDate, e.id")
    List<Encounter> findDeskVisitsClosedBetween(@Param("patientId") UUID patientId, @Param("hospitalId") UUID hospitalId,
                                                @Param("from") java.time.LocalDateTime from,
                                                @Param("to") java.time.LocalDateTime to);

    /**
     * QA r125 I-02: the visits of this patient held here since a date (checked out after a consultation: neither
     * cancelled nor left without being seen), the oldest first. A hospital stay's own visits and a prescription's
     * anchor are not consultations and are left out. Read by the prenatal calendar's count of contacts held.
     */
    @Query("SELECT e FROM Encounter e LEFT JOIN FETCH e.department LEFT JOIN FETCH e.appointment "
        + "WHERE e.patient.id = :patientId AND e.hospital.id = :hospitalId "
        + "AND e.status = com.example.hms.enums.EncounterStatus.COMPLETED AND e.admissionId IS NULL "
        + "AND e.encounterDate >= :since AND " + NOT_PRESCRIPTION_ANCHOR + " ORDER BY e.encounterDate, e.id")
    List<Encounter> findHeldVisitsSince(@Param("patientId") UUID patientId, @Param("hospitalId") UUID hospitalId,
                                        @Param("since") java.time.LocalDateTime since);

    /** V742: {@code id} was billed without a consultation because {@code feeVisitId}'s invoice carries the fee. */
    @org.springframework.data.jpa.repository.Modifying
    @Query("UPDATE Encounter e SET e.consultationFeeVisitId = :feeVisitId WHERE e.id = :id")
    void recordConsultationFeeVisit(@Param("id") UUID id, @Param("feeVisitId") UUID feeVisitId);

    /** V742: the visit whose fee this one relied on, without loading either: they are locked first. */
    @Query("SELECT e.consultationFeeVisitId FROM Encounter e WHERE e.id = :id")
    Optional<UUID> findConsultationFeeVisitIdOf(@Param("id") UUID id);

    /** The admission the visit is the stay of, or led to: the episode its checkout locks before the visit. */
    @Query("SELECT COALESCE(e.admissionId, e.ledToAdmissionId) FROM Encounter e WHERE e.id = :id")
    Optional<UUID> findEpisodeAdmissionIdOf(@Param("id") UUID id);

    /** V742: the visits here billed without a consultation because this one's invoice carries it. */
    List<Encounter> findByConsultationFeeVisitIdAndHospital_Id(UUID feeVisitId, UUID hospitalId);


    /** QA CX-002: visits per department (the same definition as {@link #countVisits}). */
    @Query("SELECT e.department.id AS ownerId, COUNT(e) AS total FROM Encounter e "
        + "WHERE e.department IS NOT NULL AND " + NOT_PRESCRIPTION_ANCHOR
        + " AND (:hospitalId IS NULL OR e.hospital.id = :hospitalId) GROUP BY e.department.id")
    List<PlatformCountRows.IdCount> countVisitsPerDepartment(@Param("hospitalId") UUID hospitalId);

    /** The analytics' visit total (the definition of {@link #countVisits}): one hospital's, or with a null hospital the platform's. */
    @Query("SELECT COUNT(e) FROM Encounter e WHERE " + NOT_PRESCRIPTION_ANCHOR + " AND (:hospitalId IS NULL OR e.hospital.id = :hospitalId)")
    long countVisitsForAnalytics(@Param("hospitalId") UUID hospitalId);

    /** QA CX-002: visits per status, platform-wide (the anchors stay out, QA D791). */
    @Query("SELECT CAST(e.status AS string) AS label, COUNT(e) AS total FROM Encounter e WHERE "
        + NOT_PRESCRIPTION_ANCHOR + " AND (:hospitalId IS NULL OR e.hospital.id = :hospitalId) GROUP BY e.status")
    List<PlatformCountRows.StatusCount> countVisitsPerStatus(@Param("hospitalId") UUID hospitalId);

    /** QA CX-002: visits per calendar day of a window, {@code from} included, {@code to} excluded. */
    @Query("SELECT CAST(e.encounterDate AS LocalDate) AS day, COUNT(e) AS total FROM Encounter e "
        + "WHERE e.encounterDate >= :from AND e.encounterDate < :to AND " + NOT_PRESCRIPTION_ANCHOR
        + " AND (:hospitalId IS NULL OR e.hospital.id = :hospitalId) GROUP BY CAST(e.encounterDate AS LocalDate)")
    List<PlatformCountRows.DayCount> countVisitsPerDay(@Param("from") java.time.LocalDateTime from,
                                                       @Param("to") java.time.LocalDateTime to,
                                                       @Param("hospitalId") UUID hospitalId);

    /** One hospital and the visits it received (the comparison chart of the surveillance page). */
    interface HospitalVisitCount {
        UUID getHospitalId();
        String getHospitalName();
        String getHospitalCode();
        long getTotal();
    }

    /**
     * Visits received per CLINICAL hospital in a window, {@code from} included, {@code to} excluded:
     * every hospital, so only for a caller the service has verified as platform-wide. Counts only.
     * {@code notAVisit} are the statuses left out (not arrived yet, or closed without a consultation);
     * prescription anchors are never visits.
     */
    @Query("SELECT h.id AS hospitalId, h.name AS hospitalName, h.code AS hospitalCode, COUNT(e) AS total FROM Encounter e JOIN e.hospital h "
        + "WHERE e.encounterDate >= :from AND e.encounterDate < :to AND e.status NOT IN :notAVisit AND "
        + NOT_PRESCRIPTION_ANCHOR + " AND " + HospitalRepository.CLINICAL_ONLY
        + " GROUP BY h.id, h.name, h.code ORDER BY COUNT(e) DESC, h.name ASC, h.code ASC")
    List<HospitalVisitCount> countReceivedVisitsByHospital(@Param("from") java.time.LocalDateTime from,
                                                           @Param("to") java.time.LocalDateTime to,
                                                           @Param("notAVisit") Collection<EncounterStatus> notAVisit);

    /** The same count for one hospital (the definition of {@link #countReceivedVisitsByHospital}). */
    @Query("SELECT COUNT(e) FROM Encounter e WHERE e.hospital.id = :hospitalId "
        + "AND e.encounterDate >= :from AND e.encounterDate < :to AND e.status NOT IN :notAVisit AND "
        + NOT_PRESCRIPTION_ANCHOR)
    long countReceivedVisitsAtHospital(@Param("hospitalId") UUID hospitalId,
                                       @Param("from") java.time.LocalDateTime from,
                                       @Param("to") java.time.LocalDateTime to,
                                       @Param("notAVisit") Collection<EncounterStatus> notAVisit);
}
