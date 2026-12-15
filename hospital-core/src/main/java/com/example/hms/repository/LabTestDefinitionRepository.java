package com.example.hms.repository;

import com.example.hms.enums.LabTestDefinitionApprovalStatus;
import com.example.hms.model.LabTestDefinition;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface LabTestDefinitionRepository extends JpaRepository<LabTestDefinition, UUID> {

    /**
     * QA R101-01: a typed search compares both sides folded as a patient name is (lower case, accents
     * removed), so a word is found whatever its accents.
     */
    String FOLD_OPEN = PatientRepository.FOLD_OPEN;
    /** Closes {@link #FOLD_OPEN}. */
    String FOLD_CLOSE = PatientRepository.FOLD_CLOSE;
    /** The typed text as a {@code %text%} pattern, folded. */
    String TYPED = FOLD_OPEN + "CONCAT('%', CAST(:keyword AS string), '%')" + FOLD_CLOSE;
    boolean existsByName(String name);

    @Query("""
        SELECT l FROM LabTestDefinition l
        WHERE l.hospital.id = :hospitalId
          AND l.active = true
          AND (
                UPPER(l.testCode) = UPPER(CAST(:identifier AS string))
             OR LOWER(l.name) = LOWER(CAST(:identifier AS string))
          )
    """)
    Optional<LabTestDefinition> findActiveByHospitalIdAndIdentifier(@Param("hospitalId") UUID hospitalId,
                                                                     @Param("identifier") String identifier);

    List<LabTestDefinition> findByHospital_IdAndActiveTrue(UUID hospitalId);

    /**
     * QA D1120: the definitions of one hospital's catalogue that carry
     * {@code testCode} and are not retired - the live code a new definition
     * there may not reuse.
     */
    @Query("""
        SELECT l FROM LabTestDefinition l
        WHERE UPPER(l.testCode) = UPPER(CAST(:testCode AS string))
          AND l.approvalStatus <> com.example.hms.enums.LabTestDefinitionApprovalStatus.RETIRED
          AND l.hospital.id = :hospitalId
    """)
    List<LabTestDefinition> findLiveByCodeAtHospital(@Param("testCode") String testCode,
                                                     @Param("hospitalId") UUID hospitalId);

    /** QA D1120: as {@link #findLiveByCodeAtHospital}, in the global (platform) catalogue. */
    @Query("""
        SELECT l FROM LabTestDefinition l
        WHERE UPPER(l.testCode) = UPPER(CAST(:testCode AS string))
          AND l.approvalStatus <> com.example.hms.enums.LabTestDefinitionApprovalStatus.RETIRED
          AND l.hospital IS NULL
    """)
    List<LabTestDefinition> findLiveGlobalByCode(@Param("testCode") String testCode);

    /**
     * Policy 2026-11-20 (combined panels): the ACTIVE definitions of a hospital's catalogue that carry a
     * sensitive category. A panel that contains one of them, by component code, is withheld from a proxy.
     */
    @Query("""
        SELECT l FROM LabTestDefinition l
        WHERE l.sensitivityCategory IS NOT NULL
          AND l.approvalStatus = com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE
          AND l.hospital.id = :hospitalId
    """)
    List<LabTestDefinition> findLiveTaggedAtHospital(@Param("hospitalId") UUID hospitalId);

    /** As {@link #findLiveTaggedAtHospital}, in the global (platform) catalogue. */
    @Query("""
        SELECT l FROM LabTestDefinition l
        WHERE l.sensitivityCategory IS NOT NULL
          AND l.approvalStatus = com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE
          AND l.hospital IS NULL
    """)
    List<LabTestDefinition> findLiveTaggedGlobal();

    /**
     * Policy 2026-11-20 (recommended categories): every definition of a hospital's catalogue that is not
     * retired - what the lab director is shown a recommendation for.
     */
    @Query("""
        SELECT l FROM LabTestDefinition l
        WHERE l.approvalStatus <> com.example.hms.enums.LabTestDefinitionApprovalStatus.RETIRED
          AND l.hospital.id = :hospitalId
        ORDER BY l.name ASC
    """)
    List<LabTestDefinition> findNotRetiredAtHospital(@Param("hospitalId") UUID hospitalId);

    /** As {@link #findNotRetiredAtHospital}, in the global (platform) catalogue. */
    @Query("""
        SELECT l FROM LabTestDefinition l
        WHERE l.approvalStatus <> com.example.hms.enums.LabTestDefinitionApprovalStatus.RETIRED
          AND l.hospital IS NULL
        ORDER BY l.name ASC
    """)
    List<LabTestDefinition> findNotRetiredGlobal();

    /** QA D1120: the versions that replace {@code definitionId} (a draft in progress, or retired history). */
    List<LabTestDefinition> findBySupersedesDefinitionId(UUID definitionId);

    List<LabTestDefinition> findByHospitalIsNullAndActiveTrue();

    /**
     * Search lab test definitions with all filters optional.
     *
     * <p><b>Postgres NULL-bind workaround.</b> The {@code :keyword} /
     * {@code :unit} / {@code :category} parameters are wrapped in
     * {@code CAST(:p AS string)} so Postgres can type-infer the
     * placeholder when the caller passes {@code null}. Without the cast,
     * an SQL like {@code lower('%' || ? || '%')} with {@code ?} bound as
     * {@code SQL NULL} resolves to type {@code bytea} on Postgres
     * (Hibernate's default {@code setNull} type), and the query fails
     * with {@code ERROR: function lower(bytea) does not exist} at parse
     * time — Postgres type-checks every branch of an OR-short-circuit
     * even when the leading {@code :keyword IS NULL} would skip the
     * concatenation at runtime. H2 is more lenient (treats NULL as
     * {@code varchar} by default) which is why the bug only surfaced on
     * UAT. Same fix pattern as {@code UserRepository#searchByCriteria}
     * and {@code HospitalRepository#findAllWithDepartments} — any
     * existing JPQL with {@code CONCAT('%', CAST(:param AS string), '%')} where
     * {@code :param} can be null needs the same cast.</p>
     */
    @Query("""
        SELECT l FROM LabTestDefinition l
        WHERE (:keyword IS NULL OR (
                 """ + " " + FOLD_OPEN + "l.name" + FOLD_CLOSE + " LIKE " + TYPED + " " + """
                 OR """ + " " + FOLD_OPEN + "l.testCode" + FOLD_CLOSE + " LIKE " + TYPED + " " + """
                 OR """ + " " + FOLD_OPEN + "COALESCE(l.description, '')" + FOLD_CLOSE + " LIKE " + TYPED + " " + """
              ))
          AND (:unit IS NULL OR LOWER(l.unit) = LOWER(CAST(:unit AS string)))
          AND (:category IS NULL OR LOWER(l.category) = LOWER(CAST(:category AS string)))
          AND (:active IS NULL OR l.active = :active)
          AND (:approvalStatus IS NULL OR l.approvalStatus = :approvalStatus)
          AND (:everyHospital = true OR l.hospital IS NULL OR l.hospital.id = :hospitalId)
    """)
    Page<LabTestDefinition> search(@Param("keyword") String keyword,
                                   @Param("unit") String unit,
                                   @Param("category") String category,
                                   @Param("active") Boolean active,
                                   @Param("approvalStatus") LabTestDefinitionApprovalStatus approvalStatus,
                                   @Param("everyHospital") boolean everyHospital,
                                   @Param("hospitalId") UUID hospitalId,
                                   Pageable pageable);

    /**
     * D30: the global catalog plus one hospital's own rows. A null hospital
     * id reads the global rows only.
     */
    @Query("""
        SELECT l FROM LabTestDefinition l
        WHERE l.hospital IS NULL OR l.hospital.id = :hospitalId
    """)
    List<LabTestDefinition> findVisibleAt(@Param("hospitalId") UUID hospitalId);

    @Query("""
        SELECT l FROM LabTestDefinition l
        WHERE l.active = true
            AND l.hospital IS NULL
            AND (
                UPPER(l.testCode) = UPPER(CAST(:identifier AS string))
             OR LOWER(l.name) = LOWER(CAST(:identifier AS string))
            )
    """)
    Optional<LabTestDefinition> findActiveGlobalByIdentifier(@Param("identifier") String identifier);

    @Query("""
        SELECT l FROM LabTestDefinition l
        WHERE l.active = true
            AND (
                UPPER(l.testCode) = UPPER(CAST(:identifier AS string))
             OR LOWER(l.name) = LOWER(CAST(:identifier AS string))
            )
    """)
    List<LabTestDefinition> findActiveByIdentifier(@Param("identifier") String identifier);

    Optional<LabTestDefinition> findByNameIgnoreCase(String name);

    // ── Dashboard count queries ──────────────────────────────────────────────

    /** Count definitions by approval status within a specific hospital. */
    long countByApprovalStatusAndHospital_Id(LabTestDefinitionApprovalStatus approvalStatus, UUID hospitalId);

    /** Count active definitions within a specific hospital. */
    long countByActiveTrueAndHospital_Id(UUID hospitalId);

    /**
     * QA r70 D3213 (onboarding checklist): the tests a doctor can order at this hospital today, its own and the
     * platform catalogue's, in their ACTIVE version.
     */
    @Query("""
        SELECT COUNT(l) FROM LabTestDefinition l LEFT JOIN l.hospital h
        WHERE l.approvalStatus = com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE
          AND l.active = true
          AND (h IS NULL OR h.id = :hospitalId)
    """)
    long countOrderableAt(@Param("hospitalId") UUID hospitalId);
}
