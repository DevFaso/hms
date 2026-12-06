package com.example.hms.repository;

import com.example.hms.model.medication.MedicationCatalogItem;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface MedicationCatalogItemRepository extends JpaRepository<MedicationCatalogItem, UUID> {

    /** Display names for the platform-wide interaction catalogue; never read another hospital's formulary. */
    @Query("SELECT m FROM MedicationCatalogItem m WHERE m.hospital IS NULL AND m.active = true "
        + "AND m.rxnormCode IN :codes ORDER BY m.nameFr, m.id")
    java.util.List<MedicationCatalogItem> findActivePlatformByRxnormCodeIn(
        @Param("codes") java.util.Collection<String> codes);

    /**
     * Go-live D2 (V385): the entry, locked for a write. An approval applies a version to the row while an
     * administrator may be editing or withdrawing it; each takes the row lock first, so the second reads what
     * the first committed instead of writing its stale copy over it (an approved value undone, a withdrawn
     * medicine put back).
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM MedicationCatalogItem m WHERE m.id = :id")
    Optional<MedicationCatalogItem> findLockedById(@Param("id") UUID id);

    Page<MedicationCatalogItem> findByHospital_IdAndActiveTrue(UUID hospitalId, Pageable pageable);

    /**
     * QA D4180: {@code [id, nameFr, form, strength, strengthUnit, active, hospitalId]} of every entry a hospital's
     * catalogue shows (its own and the platform's), withdrawn ones included: what a new entry is compared with.
     */
    @Query("SELECT m.id, m.nameFr, m.form, m.strength, m.strengthUnit, m.active, h.id FROM MedicationCatalogItem m "
         + "LEFT JOIN m.hospital h WHERE h IS NULL OR h.id = :hospitalId")
    java.util.List<Object[]> identityOfEntriesVisibleAt(@Param("hospitalId") UUID hospitalId);

    /** QA D4180: the same columns for the platform's own entries (the national list). */
    @Query("SELECT m.id, m.nameFr, m.form, m.strength, m.strengthUnit, m.active, h.id FROM MedicationCatalogItem m "
         + "LEFT JOIN m.hospital h WHERE h IS NULL")
    java.util.List<Object[]> identityOfPlatformEntries();

    /**
     * Active catalog page with platform-catalog semantics (V95).
     *
     * <p>Returns:
     * <ul>
     *   <li><strong>{@code hospitalId IS NULL}</strong> (super-admin global view):
     *       every active row across every tenant, plus all global entries —
     *       the unfiltered platform catalog.</li>
     *   <li><strong>{@code hospitalId IS NOT NULL}</strong> (clinician / hospital
     *       admin): the union of global entries
     *       ({@code m.hospital IS NULL}, i.e. items on the national LNME)
     *       <em>and</em> the caller's hospital-specific overrides. A
     *       clinician at Hospital A can therefore prescribe Amoxicillin
     *       from the national list without Hospital A having to re-enter
     *       it locally.</li>
     * </ul>
     */
    @Query(value = """
        SELECT m FROM MedicationCatalogItem m
        WHERE m.active = true
          AND (:hospitalId IS NULL
               OR m.hospital IS NULL
               OR m.hospital.id = :hospitalId)
        ORDER BY LOWER(m.nameFr)
        """, countQuery = """
        SELECT COUNT(m) FROM MedicationCatalogItem m
        WHERE m.active = true
          AND (:hospitalId IS NULL
               OR m.hospital IS NULL
               OR m.hospital.id = :hospitalId)
        """)
    Page<MedicationCatalogItem> findActivePage(@Param("hospitalId") UUID hospitalId, Pageable pageable);

    /**
     * QA r82 D5152: the active catalogue as {@link #findActivePage} reads it, narrowed to one owner: {@code NATIONAL}
     * the national list only, {@code HOSPITAL} the hospitals' own entries only (one hospital's when
     * {@code hospitalId} is set, every hospital's in global view). The super-admin's global view filters by it.
     */
    @Query(value = """
        SELECT m FROM MedicationCatalogItem m
        WHERE m.active = true
          AND (:hospitalId IS NULL
               OR m.hospital IS NULL
               OR m.hospital.id = :hospitalId)
          AND ((:owner = 'NATIONAL' AND m.hospital IS NULL) OR (:owner = 'HOSPITAL' AND m.hospital IS NOT NULL))
        ORDER BY LOWER(m.nameFr)
        """, countQuery = """
        SELECT COUNT(m) FROM MedicationCatalogItem m
        WHERE m.active = true
          AND (:hospitalId IS NULL
               OR m.hospital IS NULL
               OR m.hospital.id = :hospitalId)
          AND ((:owner = 'NATIONAL' AND m.hospital IS NULL) OR (:owner = 'HOSPITAL' AND m.hospital IS NOT NULL))
        """)
    Page<MedicationCatalogItem> findActivePageByOwner(@Param("hospitalId") UUID hospitalId,
                                                      @Param("owner") String owner, Pageable pageable);

    /** QA r82 D5152: the catalogue search, narrowed to one owner as {@link #findActivePageByOwner}. */
    @Query("SELECT m FROM MedicationCatalogItem m WHERE m.active = true "
         + "AND (:hospitalId IS NULL OR m.hospital IS NULL OR m.hospital.id = :hospitalId) "
         + "AND ((:owner = 'NATIONAL' AND m.hospital IS NULL) OR (:owner = 'HOSPITAL' AND m.hospital IS NOT NULL)) "
         + "AND (LOWER(m.nameFr) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) "
         + "OR LOWER(m.genericName) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) "
         + "OR LOWER(m.brandName) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) "
         + "OR LOWER(m.atcCode) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))) ORDER BY LOWER(m.nameFr)")
    Page<MedicationCatalogItem> searchActiveByOwner(@Param("hospitalId") UUID hospitalId,
                                                    @Param("owner") String owner,
                                                    @Param("search") String search,
                                                    Pageable pageable);

    @Query("SELECT m FROM MedicationCatalogItem m WHERE m.hospital.id = :hospitalId AND m.active = true " +
           "AND (LOWER(m.nameFr) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) " +
           "OR LOWER(m.genericName) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) " +
           "OR LOWER(m.brandName) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) " +
           "OR LOWER(m.atcCode) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))) ORDER BY LOWER(m.nameFr)")
    Page<MedicationCatalogItem> searchByHospital(
            @Param("hospitalId") UUID hospitalId,
            @Param("search") String search,
            Pageable pageable);

    /** Review of #975: the super-admin's global-view search, every tenant's active items. */
    @Query("SELECT m FROM MedicationCatalogItem m WHERE m.active = true " +
           "AND (LOWER(m.nameFr) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) " +
           "OR LOWER(m.genericName) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) " +
           "OR LOWER(m.brandName) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) " +
           "OR LOWER(m.atcCode) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))) ORDER BY LOWER(m.nameFr)")
    Page<MedicationCatalogItem> searchAllActive(@Param("search") String search, Pageable pageable);

    Page<MedicationCatalogItem> findByHospital_IdAndCategoryAndActiveTrue(UUID hospitalId, String category, Pageable pageable);

    /** Review of #975: the category list in the super-admin's global view, every tenant's active items. */
    Page<MedicationCatalogItem> findByCategoryAndActiveTrue(String category, Pageable pageable);

    Optional<MedicationCatalogItem> findByIdAndHospital_Id(UUID id, UUID hospitalId);

    java.util.List<MedicationCatalogItem> findByHospital_IdAndIdIn(UUID hospitalId,
            java.util.Collection<UUID> ids);

    boolean existsByAtcCodeAndHospital_Id(String atcCode, UUID hospitalId);

    Optional<MedicationCatalogItem> findByHospitalIdAndCode(UUID hospitalId, String code);

    /**
     * Review of #1242: the catalogue items that carry a sensitive category, at one hospital or in the platform
     * catalogue. What an order with no catalogue link is compared with, by code then by name, before a family
     * proxy reads it ({@code ProxyRecordFilter}).
     */
    @Query("""
        SELECT m FROM MedicationCatalogItem m
        WHERE m.sensitivityCategory IS NOT NULL
          AND (m.hospital IS NULL OR m.hospital.id = :hospitalId)
        """)
    java.util.List<MedicationCatalogItem> findTaggedVisibleAt(@Param("hospitalId") UUID hospitalId);

    /**
     * QA D1314: which of these catalogue lines are controlled, for a page of
     * orders in one statement. Each row is {@code [item id, hospital id, code]}.
     * The prescription list read the catalogue once per row of the page.
     */
    @Query("SELECT m.id, m.hospital.id, m.code FROM MedicationCatalogItem m WHERE m.controlled = true"
        + " AND m.hospital.id IN :hospitalIds AND (m.id IN :itemIds OR m.code IN :codes)")
    java.util.List<Object[]> findControlledAmong(@Param("hospitalIds") java.util.Collection<UUID> hospitalIds,
                                                 @Param("itemIds") java.util.Collection<UUID> itemIds,
                                                 @Param("codes") java.util.Collection<String> codes);

    /**
     * Batch lookup used by {@link com.example.hms.cdshooks.rules.CdsRuleEngine}
     * to resolve the RxNorm of every active prescription on a patient
     * in a single query (avoids N+1 over the catalog).
     */
    @Query("SELECT m FROM MedicationCatalogItem m WHERE m.hospital.id = :hospitalId AND m.code IN :codes")
    java.util.List<MedicationCatalogItem> findByHospitalIdAndCodeIn(
            @Param("hospitalId") UUID hospitalId,
            @Param("codes") java.util.Collection<String> codes);

    /**
     * RxNorm-keyed lookup added in V93 for the {@code order-select} and
     * {@code medication-prescribe} CDS hooks. Backed by the partial index
     * {@code idx_med_catalog_rxnorm_active} so it stays O(log n) on the
     * active subset. Returns the first active row whose RxCUI matches —
     * the catalog model does not enforce uniqueness on rxnorm_code (a
     * single drug can have multiple SKUs / strengths sharing a code), so
     * callers are expected to treat the match as a representative entry
     * and rely on the rule engine for SKU-level decisions.
     */
    @Query("SELECT m FROM MedicationCatalogItem m " +
           "WHERE m.hospital.id = :hospitalId AND m.rxnormCode = :rxnormCode AND m.active = true")
    java.util.List<MedicationCatalogItem> findActiveByHospitalIdAndRxnormCode(
            @Param("hospitalId") UUID hospitalId,
            @Param("rxnormCode") String rxnormCode);
}
