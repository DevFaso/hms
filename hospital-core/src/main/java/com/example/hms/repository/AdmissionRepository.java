package com.example.hms.repository;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AdmissionType;
import com.example.hms.model.Admission;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Repository for Admission entity
 */
@Repository
public interface AdmissionRepository extends JpaRepository<Admission, UUID> {

    /**
     * Owner decision 2026-12-12: the episode lock. Locks the admission row until the caller's transaction ends, so
     * the checkouts of the visits that led to it (and of the stay) decide its one consultation fee one at a time.
     * Taken before the visit's own lock ({@code EpisodeInvoice#lockEpisode}), the order a discharge writes them in. The row is
     * locked, not loaded: nothing of the admission is read here.
     */
    @Query(value = "SELECT CAST(id AS VARCHAR) FROM public.admissions WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<String> lockById(@Param("id") UUID id);

    /**
     * The discharge lock: the same row lock as {@link #lockById}, answering the stay's status as it is
     * committed at the moment the lock is granted. Two discharges of one stay take it one after the other,
     * and the second reads what the first committed, whatever it had loaded before: a stay is closed, and
     * its discharge audited, once. Empty when there is no such admission.
     */
    @Query(value = "SELECT CAST(status AS VARCHAR) FROM public.admissions WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<String> lockStatusById(@Param("id") UUID id);

    /**
     * The ids of the admissions an inbound ADT message names (sender, facility, visit number, hospital),
     * without loading them: the projection locks each ({@link #lockStatusById}) and only then reads the row,
     * so what it reads is what is committed.
     */
    @Query("SELECT a.id FROM Admission a WHERE a.externalSendingApplication = :app"
        + " AND a.externalSendingFacility = :facility AND a.externalVisitNumber = :visit"
        + " AND a.hospital.id = :hospitalId ORDER BY a.id")
    List<UUID> findIdsByExternalVisit(@Param("app") String app, @Param("facility") String facility,
                                      @Param("visit") String visit, @Param("hospitalId") UUID hospitalId);

    /**
     * Review of #1775: when the patient's last earlier stay here ended, null when there was none. {@code notEpisodes}
     * are the statuses of a stay that is no earlier episode ({@code service.billing.EpisodeOrigin}).
     */
    @Query("SELECT MAX(a.actualDischargeDateTime) FROM Admission a WHERE a.patient.id = :patientId"
        + " AND a.hospital.id = :hospitalId AND a.id <> :id AND a.admissionDateTime < :admittedAt"
        + " AND a.status NOT IN :notEpisodes")
    java.time.LocalDateTime findLastDischargeBefore(@Param("patientId") UUID patientId,
        @Param("hospitalId") UUID hospitalId, @Param("id") UUID id,
        @Param("admittedAt") java.time.LocalDateTime admittedAt,
        @Param("notEpisodes") java.util.Collection<com.example.hms.enums.AdmissionStatus> notEpisodes);

    boolean existsByIdAndStatusIn(UUID id, java.util.Collection<com.example.hms.enums.AdmissionStatus> statuses);

    /** Owner decision 2026-12-12 (#1683): the admission's episode row, without its entity graph. */
    @Query("SELECT new com.example.hms.repository.AdmissionEpisodeRow(a.id, a.hospital.id, a.patient.id,"
        + " a.admissionType, a.admissionDateTime, a.createdAt, a.originatingEncounterId)"
        + " FROM Admission a WHERE a.id = :id")
    Optional<AdmissionEpisodeRow> findEpisodeRow(@Param("id") UUID id);

    org.springframework.data.domain.Page<Admission> findByHospital_Id(
        UUID hospitalId, org.springframework.data.domain.Pageable pageable);

    /** QA D601: any admission, current or past, that ever used this bed. */
    boolean existsByBed_Id(UUID bedId);

    /**
     * QA D1537 review (round 40): the patient's discharged stays as lean rows (no entity graph), for the
     * course status of the orders a FHIR export maps.
     */
    @Query("SELECT new com.example.hms.repository.ClosedStayRow(a.id, a.admissionDateTime, a.actualDischargeDateTime,"
        + " a.hospital.id, a.status) FROM Admission a WHERE a.patient.id = :patientId AND a.actualDischargeDateTime IS NOT NULL")
    List<ClosedStayRow> findClosedStayRows(@Param("patientId") java.util.UUID patientId);

    /**
     * Find admissions by patient
     */
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    List<Admission> findByPatientIdOrderByAdmissionDateTimeDesc(UUID patientId);

    /** E9 #59e — across the readable hospitals ({@code RecordAccessPolicy.readableHospitalIds}). */
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    List<Admission> findByPatient_IdAndHospital_IdInOrderByAdmissionDateTimeDesc(UUID patientId, java.util.Collection<UUID> hospitalIds);

    List<Admission> findByPatient_IdAndHospital_IdAndStatusIn(
        UUID patientId, UUID hospitalId, java.util.Collection<AdmissionStatus> statuses);

    /**
     * Review of #1944: the patient's stays at one hospital, most recently admitted first, by id alone. The
     * caller locks the first ({@link #lockStatusById}) and reads how it closed
     * ({@link #findDischargeDispositionOfStayAtHospital}), so nothing is decided on an entity loaded earlier.
     */
    @Query("SELECT a.id FROM Admission a WHERE a.patient.id = :patientId AND a.hospital.id = :hospitalId"
        + " ORDER BY a.admissionDateTime DESC, a.id DESC")
    List<UUID> findIdsByPatientAtHospitalMostRecentFirst(@Param("patientId") UUID patientId,
                                                         @Param("hospitalId") UUID hospitalId);

    /**
     * Review of #1944: the patient's stays at one hospital in the given statuses, by id alone, for a caller
     * that locks each ({@link #lockStatusById}) before it reads anything of them.
     */
    @Query("SELECT a.id FROM Admission a WHERE a.patient.id = :patientId AND a.hospital.id = :hospitalId"
        + " AND a.status IN :statuses")
    List<UUID> findIdsByPatientAtHospitalInStatuses(@Param("patientId") UUID patientId,
                                                    @Param("hospitalId") UUID hospitalId,
                                                    @Param("statuses") java.util.Collection<AdmissionStatus> statuses);

    /**
     * The disposition of one stay of this hospital as the database has it now, not as a loaded entity
     * remembers it. Empty for a stay of another hospital, and for one with no disposition.
     */
    @Query("SELECT a.dischargeDisposition FROM Admission a WHERE a.id = :id AND a.hospital.id = :hospitalId")
    Optional<com.example.hms.enums.DischargeDisposition> findDischargeDispositionOfStayAtHospital(
        @Param("id") UUID id, @Param("hospitalId") UUID hospitalId);

    /**
     * The occupants of the bed board (Tier 2 item 31): every admission at this
     * hospital that is holding a bed.
     *
     * <p>Patient and attending physician are fetched with it because the board
     * shows both for every occupied bed, and resolving them lazily is one
     * query per bed. {@code a.bed IS NOT NULL} rather than reading
     * {@code Bed.status}: the admission is the authority on who is in a bed,
     * and a bed marked OCCUPIED with no admission pointing at it is a defect
     * the board should make visible rather than hide.
     */
    @EntityGraph(attributePaths = {"patient", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile"})
    @Query("SELECT a FROM Admission a "
        + "WHERE a.hospital.id = :hospitalId AND a.bed IS NOT NULL AND a.status IN :statuses")
    List<Admission> findBedHoldingAdmissions(@Param("hospitalId") UUID hospitalId,
                                             @Param("statuses") java.util.Collection<AdmissionStatus> statuses);

    /**
     * Find admissions by hospital
     */
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    List<Admission> findByHospitalIdOrderByAdmissionDateTimeDesc(UUID hospitalId);

    /**
     * Find active admissions for a hospital
     */
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    @Query("SELECT a FROM Admission a WHERE a.hospital.id = :hospitalId AND a.status IN ('ACTIVE', 'ON_LEAVE') ORDER BY a.admissionDateTime DESC")
    List<Admission> findActiveAdmissionsByHospital(@Param("hospitalId") UUID hospitalId);

    /** QA D1314: the discharged stays of a whole ward at this hospital (QA D136). */
    @Query("SELECT a FROM Admission a WHERE a.hospital.id = :hospitalId AND a.patient.id IN :patientIds"
        + " AND a.actualDischargeDateTime IS NOT NULL")
    List<Admission> findDischargedAtHospital(@Param("hospitalId") UUID hospitalId,
                                             @Param("patientIds") java.util.Collection<UUID> patientIds);

    /**
     * Find admissions by admitting provider
     */
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    @org.springframework.data.jpa.repository.Query("SELECT a FROM Admission a WHERE a.admittingProvider.user.id" + StaffRepository.PERSON
            + " AND a.hospital.id = :hospitalId"
            + " ORDER BY a.admissionDateTime DESC")
    List<Admission> findByAdmittingProviderIdOrderByAdmissionDateTimeDesc(
        @org.springframework.data.repository.query.Param("staffId") UUID staffId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);

    /**
     * Find active/awaiting-discharge admissions for a given admitting provider (doctor patient-flow board).
     * Eagerly fetches patient to avoid N+1 in buildFlowItem().
     */
    @Query("SELECT a FROM Admission a " +
           "JOIN FETCH a.patient p " +
           "WHERE a.admittingProvider.user.id" + StaffRepository.PERSON +
           " AND a.hospital.id = :hospitalId " +
           "AND a.status IN ('ACTIVE', 'AWAITING_DISCHARGE', 'ON_LEAVE') " +
           "ORDER BY a.admissionDateTime DESC")
    List<Admission> findActiveByAdmittingProvider(@Param("staffId") UUID staffId, @Param("hospitalId") UUID hospitalId);

    /**
     * Find admissions by department/ward
     */
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    List<Admission> findByDepartmentIdAndStatusOrderByAdmissionDateTimeDesc(UUID departmentId, AdmissionStatus status);

    /**
     * Find admissions by status
     */
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    List<Admission> findByStatusOrderByAdmissionDateTimeDesc(AdmissionStatus status);

    /**
     * Find admissions by hospital and status
     */
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    List<Admission> findByHospitalIdAndStatusOrderByAdmissionDateTimeDesc(UUID hospitalId, AdmissionStatus status);

    /**
     * Find admissions for the flow board — fetches both statuses in one query
     * and eagerly loads patient + hospitalRegistrations to avoid N+1.
     */
    @Query("SELECT DISTINCT a FROM Admission a " +
           "JOIN FETCH a.patient p " +
           "LEFT JOIN FETCH p.hospitalRegistrations " +
           "WHERE a.hospital.id = :hospitalId " +
           "AND a.status IN :statuses " +
           "ORDER BY a.admissionDateTime DESC")
    List<Admission> findFlowBoardAdmissions(
        @Param("hospitalId") UUID hospitalId,
        @Param("statuses") List<AdmissionStatus> statuses
    );

    /**
     * Find admissions by admission type and date range
     */
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    @Query("SELECT a FROM Admission a WHERE a.hospital.id = :hospitalId AND a.admissionType = :admissionType " +
           "AND a.admissionDateTime BETWEEN :startDate AND :endDate ORDER BY a.admissionDateTime DESC")
    List<Admission> findByHospitalAndTypeAndDateRange(
        @Param("hospitalId") UUID hospitalId,
        @Param("admissionType") AdmissionType admissionType,
        @Param("startDate") LocalDateTime startDate,
        @Param("endDate") LocalDateTime endDate
    );

    /**
     * Get current admission for patient (if any)
     */
    @Query("SELECT a FROM Admission a WHERE a.patient.id = :patientId AND a.status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE') ORDER BY a.admissionDateTime DESC LIMIT 1")
    Optional<Admission> findCurrentAdmissionByPatient(@Param("patientId") UUID patientId);

    /**
     * QA D304: a patient holds at most one open stay. Every status that is not closed counts (PENDING, ACTIVE,
     * ON_LEAVE, AWAITING_DISCHARGE). These are her open stays, at every hospital; which of them refuses an
     * admission is {@code OpenStayRule}'s, read with {@link #findLabourEpisodeLinks} (QA R117-I-01: not the stay
     * she left in labour for the admitting hospital). The database only refuses a second open stay at the SAME
     * hospital (V771): callers take the patient row lock first.
     */
    @Query("""
        SELECT new com.example.hms.payload.dto.OpenStayRow(a.id, a.patient.id, a.hospital.id, a.admissionDateTime, a.roomBed, b.id)
        FROM Admission a LEFT JOIN a.bed b
        WHERE a.patient.id = :patientId AND a.status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE')
    """)
    List<com.example.hms.payload.dto.OpenStayRow> findOpenStayRowsOfPatient(@Param("patientId") UUID patientId);

    /**
     * Re-test of QA R117-I-01: the open stays of a hospital whose patient has a labour episode there that went on
     * to another hospital since the stay began. Candidates only: whether she is still away is read from her whole
     * chain ({@code LabourWhereabouts}), she may have come back.
     */
    @Query("""
        SELECT new com.example.hms.payload.dto.OpenStayRow(a.id, a.patient.id, a.hospital.id, a.admissionDateTime, a.roomBed, b.id)
        FROM Admission a LEFT JOIN a.bed b
        WHERE a.hospital.id = :hospitalId AND a.status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE')
        AND EXISTS (SELECT e.id FROM LaborEpisode e WHERE e.patient.id = a.patient.id AND e.hospital.id = a.hospital.id
            AND e.status IN ('TRANSFERRED_OUT', 'LEFT_WITHOUT_HANDOVER') AND e.transferredAt >= a.admissionDateTime)
    """)
    List<com.example.hms.payload.dto.OpenStayRow> findOpenStayRowsWithALabourDeparture(@Param("hospitalId") UUID hospitalId);

    /**
     * Every labour episode of the patients, at every hospital, as links of their transfer chains. The chain is read
     * from the episodes' own columns (where it was handed to, which episode it continues); only the name is joined.
     */
    @Query("""
        SELECT new com.example.hms.payload.dto.LabourEpisodeLink(e.id, e.patient.id, e.hospital.id, e.status,
            e.admittedAt, e.transferredAt, e.transferHospital.id, th.name, e.transferredFrom.id)
        FROM LaborEpisode e LEFT JOIN e.transferHospital th
        WHERE e.patient.id IN :patientIds
    """)
    List<com.example.hms.payload.dto.LabourEpisodeLink> findLabourEpisodeLinks(
        @Param("patientIds") java.util.Collection<UUID> patientIds);

    /**
     * Count active admissions by hospital
     */
    @Query("SELECT COUNT(a) FROM Admission a WHERE a.hospital.id = :hospitalId AND a.status IN ('ACTIVE', 'ON_LEAVE')")
    Long countActiveAdmissionsByHospital(@Param("hospitalId") UUID hospitalId);

    /**
     * QA D6304 (r94): of {@link #countActiveAdmissionsByHospital}'s stays, those with no bed assigned: the
     * difference between the dashboard's active admissions and the bed board's occupied beds.
     */
    @Query("SELECT COUNT(a) FROM Admission a WHERE a.hospital.id = :hospitalId AND a.status IN ('ACTIVE', 'ON_LEAVE') "
        + "AND a.bed IS NULL")
    long countActiveAdmissionsWithoutBedByHospital(@Param("hospitalId") UUID hospitalId);

    /**
     * Count admissions by hospital and date range. QA r127 B-02: a cancelled stay never happened, so it is
     * not an admission of the day (« Admis aujourd'hui : 2 », one cancelled). A stay closed by a death since
     * entered in error did happen and still counts.
     */
    @Query("SELECT COUNT(a) FROM Admission a WHERE a.hospital.id = :hospitalId " +
           "AND a.admissionDateTime BETWEEN :startDate AND :endDate " +
           "AND a.status <> 'CANCELLED'")
    Long countAdmissionsByHospitalAndDateRange(
        @Param("hospitalId") UUID hospitalId,
        @Param("startDate") LocalDateTime startDate,
        @Param("endDate") LocalDateTime endDate
    );

    /**
     * Find admissions awaiting discharge
     */
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    @Query("SELECT a FROM Admission a WHERE a.status = 'AWAITING_DISCHARGE' AND a.hospital.id = :hospitalId ORDER BY a.admissionDateTime ASC")
    List<Admission> findAwaitingDischarge(@Param("hospitalId") UUID hospitalId);

    /**
     * Get average length of stay by admission type
     */
    @Query("SELECT AVG(a.lengthOfStayDays) FROM Admission a WHERE a.hospital.id = :hospitalId " +
           "AND a.admissionType = :admissionType AND a.status = 'DISCHARGED' " +
           "AND a.actualDischargeDateTime BETWEEN :startDate AND :endDate")
    Double getAverageLengthOfStay(
        @Param("hospitalId") UUID hospitalId,
        @Param("admissionType") AdmissionType admissionType,
        @Param("startDate") LocalDateTime startDate,
        @Param("endDate") LocalDateTime endDate
    );

    @Override
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    List<Admission> findAll();

    /**
     * Find admissions with room/bed assignment
     */
    @EntityGraph(attributePaths = {"patient", "hospital", "admittingProvider", "admittingProvider.user", "admittingProvider.user.patientProfile", "department", "attendingPhysician", "attendingPhysician.user", "attendingPhysician.user.patientProfile", "dischargingProvider", "dischargingProvider.user", "dischargingProvider.user.patientProfile"})
    List<Admission> findByHospitalIdAndRoomBedContainingIgnoreCaseOrderByRoomBed(UUID hospitalId, String roomBedSearch);

    /**
     * Look up an admission by the HL7 v2 reconciliation key
     * (MSH-3, MSH-4, PV1-19, hospital). Backed by the partial
     * unique index {@code uk_admission_external_visit} added in V99.
     * Used by the ADT visit-sync projection to apply A08 updates to
     * the right Admission row without scanning by patient.
     */
    Optional<Admission> findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
        String externalSendingApplication,
        String externalSendingFacility,
        String externalVisitNumber,
        UUID hospitalId
    );

    /** Hospital-scoped tile count for the super-admin dashboard. */
    long countByHospital_Id(UUID hospitalId);

    /** E8 #48 — every admission of this patient here; the resolver applies the status/decay rule. */
    List<Admission> findByPatient_IdAndHospital_Id(UUID patientId, UUID hospitalId);
}
