package com.example.hms.repository;

import com.example.hms.enums.ConsultationStatus;
import com.example.hms.model.Consultation;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public interface ConsultationRepository extends JpaRepository<Consultation, UUID> {

    /**
     * The consultation, with its row locked until the transaction ends: every transition reads it so before it
     * checks the status, so two requests on the same consultation are served one after the other.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT c FROM Consultation c WHERE c.id = :id")
    java.util.Optional<Consultation> findByIdForUpdate(@org.springframework.data.repository.query.Param("id") java.util.UUID id);

    org.springframework.data.domain.Page<Consultation> findByHospital_Id(
        UUID hospitalId, org.springframework.data.domain.Pageable pageable);

    /*
     * Common attribute graph used by the read endpoints. Eagerly loads every
     * @ManyToOne association the response mapper dereferences (patient,
     * hospital, requesting/consultant staff, encounter) so a single SQL
     * round-trip materialises everything via LEFT OUTER JOIN. Without this,
     * the mapper triggers per-row lazy proxy initialisation; any dangling FK
     * (e.g. a Patient hard-deleted while a Consultation still references it)
     * raises EntityNotFoundException → 500 "A referenced record could not be found".
     *
     * NOTE: `patient.hospitalRegistrations` is *deliberately not* in this graph.
     * It is a nested @OneToMany collection; including it caused list endpoints
     * to return [] (rows silently filtered) — likely a Hibernate 6 quirk
     * combining nested collection fetch with derived-method ORDER BY.
     * The MRN computed in `ConsultationServiceImpl.toResponseDTO` falls back
     * to a lazy load (already wrapped in try/catch for dangling-FK safety).
     */
    String LIST_GRAPH_PATIENT = "patient";
    String LIST_GRAPH_HOSPITAL = "hospital";
    String LIST_GRAPH_REQUESTER = "requestingProvider";
    String LIST_GRAPH_CONSULTANT = "consultant";
    String LIST_GRAPH_ENCOUNTER = "encounter";

    @EntityGraph(attributePaths = {LIST_GRAPH_PATIENT, LIST_GRAPH_HOSPITAL, LIST_GRAPH_REQUESTER, LIST_GRAPH_CONSULTANT, LIST_GRAPH_ENCOUNTER})
    List<Consultation> findByPatient_IdOrderByRequestedAtDesc(UUID patientId);

    /** E9 #59b — consultations across the readable hospitals ({@code RecordAccessPolicy.readableHospitalIds}). */
    @EntityGraph(attributePaths = {LIST_GRAPH_PATIENT, LIST_GRAPH_HOSPITAL, LIST_GRAPH_REQUESTER, LIST_GRAPH_CONSULTANT, LIST_GRAPH_ENCOUNTER})
    List<Consultation> findByPatient_IdAndHospital_IdInOrderByRequestedAtDesc(UUID patientId, java.util.Collection<UUID> hospitalIds);

    @EntityGraph(attributePaths = {LIST_GRAPH_PATIENT, LIST_GRAPH_HOSPITAL, LIST_GRAPH_REQUESTER, LIST_GRAPH_CONSULTANT, LIST_GRAPH_ENCOUNTER})
    List<Consultation> findByHospital_IdAndStatusOrderByRequestedAtDesc(UUID hospitalId, ConsultationStatus status);

    /**
     * Hospital-scoped list with NO status filter — used by the
     * {@code GET /api/consultations} hospital-scoped path when the caller
     * passes no {@code status} param. Previously the code fell through to
     * {@link #findByHospitalAndStatuses} with the 4 "active" statuses
     * hard-coded, which silently hid {@code COMPLETED}/{@code CANCELLED}/
     * {@code DECLINED} rows even though the dashboard tile counts them.
     * The mismatch surfaced as "Dashboard says 3 Consultations, list shows 0"
     * for super-admins viewing a hospital with only completed work and for
     * any hospital-admin whose tenant has no active consultations.
     */
    @EntityGraph(attributePaths = {LIST_GRAPH_PATIENT, LIST_GRAPH_HOSPITAL, LIST_GRAPH_REQUESTER, LIST_GRAPH_CONSULTANT, LIST_GRAPH_ENCOUNTER})
    List<Consultation> findByHospital_IdOrderByRequestedAtDesc(UUID hospitalId);

    @EntityGraph(attributePaths = {LIST_GRAPH_PATIENT, LIST_GRAPH_HOSPITAL, LIST_GRAPH_REQUESTER, LIST_GRAPH_CONSULTANT, LIST_GRAPH_ENCOUNTER})
    @org.springframework.data.jpa.repository.Query("SELECT c FROM Consultation c WHERE c.requestingProvider.user.id" + StaffRepository.PERSON
            + " AND c.hospital.id = :hospitalId"
            + " ORDER BY c.requestedAt DESC")
    List<Consultation> findByRequestingProvider_IdOrderByRequestedAtDesc(
        @org.springframework.data.repository.query.Param("staffId") UUID staffId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);

    @EntityGraph(attributePaths = {LIST_GRAPH_PATIENT, LIST_GRAPH_HOSPITAL, LIST_GRAPH_REQUESTER, LIST_GRAPH_CONSULTANT, LIST_GRAPH_ENCOUNTER})
    @org.springframework.data.jpa.repository.Query("SELECT c FROM Consultation c WHERE c.consultant.user.id" + StaffRepository.PERSON
            + " AND c.hospital.id = :hospitalId"
            + " AND c.status = :status ORDER BY c.requestedAt DESC")
    List<Consultation> findByConsultant_IdAndStatusOrderByRequestedAtDesc(
        @org.springframework.data.repository.query.Param("staffId") UUID staffId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("status") ConsultationStatus status);

    @EntityGraph(attributePaths = {LIST_GRAPH_PATIENT, LIST_GRAPH_HOSPITAL, LIST_GRAPH_REQUESTER, LIST_GRAPH_CONSULTANT, LIST_GRAPH_ENCOUNTER})
    @org.springframework.data.jpa.repository.Query("SELECT c FROM Consultation c WHERE c.consultant.user.id" + StaffRepository.PERSON
            + " AND c.hospital.id = :hospitalId"
            + " ORDER BY c.requestedAt DESC")
    List<Consultation> findByConsultant_IdOrderByRequestedAtDesc(
        @org.springframework.data.repository.query.Param("staffId") UUID staffId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);

    @EntityGraph(attributePaths = {LIST_GRAPH_PATIENT, LIST_GRAPH_HOSPITAL, LIST_GRAPH_REQUESTER, LIST_GRAPH_CONSULTANT, LIST_GRAPH_ENCOUNTER})
    List<Consultation> findByStatusOrderByRequestedAtDesc(ConsultationStatus status);

    @EntityGraph(attributePaths = {LIST_GRAPH_PATIENT, LIST_GRAPH_HOSPITAL, LIST_GRAPH_REQUESTER, LIST_GRAPH_CONSULTANT, LIST_GRAPH_ENCOUNTER})
    List<Consultation> findAllByOrderByRequestedAtDesc();

    @EntityGraph(attributePaths = {LIST_GRAPH_PATIENT, LIST_GRAPH_HOSPITAL, LIST_GRAPH_REQUESTER, LIST_GRAPH_CONSULTANT, LIST_GRAPH_ENCOUNTER})
    @Query("SELECT c FROM Consultation c WHERE c.hospital.id = :hospitalId " +
           "AND c.status IN :statuses ORDER BY c.urgency DESC, c.requestedAt ASC")
    List<Consultation> findByHospitalAndStatuses(
        @Param("hospitalId") UUID hospitalId,
        @Param("statuses") List<ConsultationStatus> statuses
    );

    /**
     * Overdue consultations, scoped to one hospital.
     *
     * <p>The hospital predicate is in the query rather than in the callers on
     * purpose. Both callers are tenant-scoped reads, and when the scoping lived
     * in a caller-side {@code stream().filter(...)} the database still shipped
     * every tenant's overdue rows — patient name, MRN and reason-for-consult
     * included — to whichever service asked. Isolation that depends on each
     * caller remembering to filter is isolation the next caller will miss.
     *
     * <p>{@code hospitalId} is nullable so a super-admin in global view can
     * still read across tenants; that branch is the one place a caller must
     * pass null deliberately.
     */
    @EntityGraph(attributePaths = {LIST_GRAPH_PATIENT, LIST_GRAPH_HOSPITAL, LIST_GRAPH_REQUESTER, LIST_GRAPH_CONSULTANT, LIST_GRAPH_ENCOUNTER})
    @Query("SELECT c FROM Consultation c WHERE c.slaDueBy < :now AND c.status NOT IN :completedStatuses "
         + "AND (:hospitalId IS NULL OR c.hospital.id = :hospitalId)")
    List<Consultation> findOverdueConsultations(
        @Param("now") LocalDateTime now,
        @Param("completedStatuses") List<ConsultationStatus> completedStatuses,
        @Param("hospitalId") UUID hospitalId
    );

    /**
     * Hospital-scoped tile count for the super-admin dashboard. Used
     * when the chip is pinned to a specific hospital so the dashboard
     * tile agrees with the {@code /api/consultations} list page.
     * For "All hospitals" view the orchestrator falls back to the
     * unscoped {@link #count()}.
     */
    long countByHospital_Id(UUID hospitalId);
}
