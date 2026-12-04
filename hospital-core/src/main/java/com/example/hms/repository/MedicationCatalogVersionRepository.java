package com.example.hms.repository;

import com.example.hms.enums.MedicationCatalogVersionKind;
import com.example.hms.enums.MedicationCatalogVersionStatus;
import com.example.hms.model.medication.MedicationCatalogVersion;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Go-live D2 (V385): the versions of the medication catalogue. Every read names the hospital it is for
 * ({@code hospitalId} null: the platform's own entries), so a hospital never reads the queue or the history of
 * another.
 */
@Repository
public interface MedicationCatalogVersionRepository extends JpaRepository<MedicationCatalogVersion, UUID> {

    /**
     * One version, only at the hospital it belongs to, locked for the decision: an approval and a withdrawal
     * cannot both land on it.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        SELECT v FROM MedicationCatalogVersion v
        WHERE v.id = :id
          AND ((:hospitalId IS NULL AND v.hospitalId IS NULL) OR v.hospitalId = :hospitalId)
        """)
    Optional<MedicationCatalogVersion> findForDecision(@Param("id") UUID id, @Param("hospitalId") UUID hospitalId);

    /** The queue and the decided versions of one hospital, the newest proposal first. */
    @Query(value = """
        SELECT v FROM MedicationCatalogVersion v
        WHERE ((:hospitalId IS NULL AND v.hospitalId IS NULL) OR v.hospitalId = :hospitalId)
          AND (:status IS NULL OR v.status = :status)
          AND (:kind IS NULL OR v.kind = :kind)
        ORDER BY v.proposedAt DESC
        """, countQuery = """
        SELECT COUNT(v) FROM MedicationCatalogVersion v
        WHERE ((:hospitalId IS NULL AND v.hospitalId IS NULL) OR v.hospitalId = :hospitalId)
          AND (:status IS NULL OR v.status = :status)
          AND (:kind IS NULL OR v.kind = :kind)
        """)
    Page<MedicationCatalogVersion> findInScope(@Param("hospitalId") UUID hospitalId,
                                               @Param("status") MedicationCatalogVersionStatus status,
                                               @Param("kind") MedicationCatalogVersionKind kind,
                                               Pageable pageable);

    /**
     * QA r82 D5156: the queue a hospital reads. Its own versions, and the national proposals it made (a platform
     * version, {@code hospitalId} null, proposed from this hospital), so that their authors follow them and may take
     * them back. Global view ({@code hospitalId} null) reads the platform's versions, as {@link #findInScope}.
     */
    @Query(value = """
        SELECT v FROM MedicationCatalogVersion v
        WHERE ((:hospitalId IS NULL AND v.hospitalId IS NULL) OR v.hospitalId = :hospitalId
               OR (v.hospitalId IS NULL AND v.proposedByHospitalId = :hospitalId))
          AND (:status IS NULL OR v.status = :status)
          AND (:kind IS NULL OR v.kind = :kind)
        ORDER BY v.proposedAt DESC
        """, countQuery = """
        SELECT COUNT(v) FROM MedicationCatalogVersion v
        WHERE ((:hospitalId IS NULL AND v.hospitalId IS NULL) OR v.hospitalId = :hospitalId
               OR (v.hospitalId IS NULL AND v.proposedByHospitalId = :hospitalId))
          AND (:status IS NULL OR v.status = :status)
          AND (:kind IS NULL OR v.kind = :kind)
        """)
    Page<MedicationCatalogVersion> findQueueAt(@Param("hospitalId") UUID hospitalId,
                                               @Param("status") MedicationCatalogVersionStatus status,
                                               @Param("kind") MedicationCatalogVersionKind kind,
                                               Pageable pageable);

    /**
     * QA r82 D5156: a version its author takes back, locked: one of the hospital's own, or a national proposal the
     * hospital made. Only its author withdraws it (the service checks).
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        SELECT v FROM MedicationCatalogVersion v
        WHERE v.id = :id
          AND ((:hospitalId IS NULL AND v.hospitalId IS NULL) OR v.hospitalId = :hospitalId
               OR (v.hospitalId IS NULL AND v.proposedByHospitalId = :hospitalId))
        """)
    Optional<MedicationCatalogVersion> findForWithdrawal(@Param("id") UUID id, @Param("hospitalId") UUID hospitalId);

    /**
     * QA r82 D5154: the versions of one hospital (or of the platform) decided as {@code status} since a moment, the
     * latest first: the proposals refused recently, shown beside a new one that looks like them.
     */
    @Query("""
        SELECT v FROM MedicationCatalogVersion v
        WHERE ((:hospitalId IS NULL AND v.hospitalId IS NULL) OR v.hospitalId = :hospitalId)
          AND v.status = :status
          AND v.kind = :kind
          AND v.decidedAt >= :since
        ORDER BY v.decidedAt DESC
        """)
    List<MedicationCatalogVersion> findDecidedInScopeSince(@Param("hospitalId") UUID hospitalId,
                                                           @Param("status") MedicationCatalogVersionStatus status,
                                                           @Param("kind") MedicationCatalogVersionKind kind,
                                                           @Param("since") java.time.LocalDateTime since);

    /** The history of one entry at its hospital, the latest version first. */
    @Query("""
        SELECT v FROM MedicationCatalogVersion v
        WHERE v.catalogItemId = :catalogItemId
          AND ((:hospitalId IS NULL AND v.hospitalId IS NULL) OR v.hospitalId = :hospitalId)
        ORDER BY v.proposedAt DESC
        """)
    List<MedicationCatalogVersion> findHistoryInScope(@Param("catalogItemId") UUID catalogItemId,
                                                      @Param("hospitalId") UUID hospitalId);

    List<MedicationCatalogVersion> findByCatalogItemIdAndKindAndStatus(UUID catalogItemId,
                                                                       MedicationCatalogVersionKind kind,
                                                                       MedicationCatalogVersionStatus status);

    /** The versions awaiting a decision among these entries: one statement for a page of the catalogue. */
    List<MedicationCatalogVersion> findByCatalogItemIdInAndStatus(Collection<UUID> catalogItemIds,
                                                                  MedicationCatalogVersionStatus status);

    @Query("""
        SELECT COALESCE(MAX(v.versionNumber), 0) FROM MedicationCatalogVersion v
        WHERE v.catalogItemId = :catalogItemId AND v.kind = :kind
        """)
    int highestVersionNumber(@Param("catalogItemId") UUID catalogItemId,
                             @Param("kind") MedicationCatalogVersionKind kind);
}
