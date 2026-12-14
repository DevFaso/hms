package com.example.hms.repository.pharmacy;

import com.example.hms.enums.PharmacyType;
import com.example.hms.model.pharmacy.Pharmacy;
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

@Repository
public interface PharmacyRepository extends JpaRepository<Pharmacy, UUID> {

    /**
     * QA R101-01: a typed search compares both sides folded as a patient name is (lower case, accents
     * removed), so a word is found whatever its accents.
     */
    String FOLD_OPEN = com.example.hms.repository.PatientRepository.FOLD_OPEN;
    /** Closes {@link #FOLD_OPEN}. */
    String FOLD_CLOSE = com.example.hms.repository.PatientRepository.FOLD_CLOSE;
    /** The typed text as a {@code %text%} pattern, folded. */
    String TYPED = FOLD_OPEN + "CONCAT('%', CAST(:search AS string), '%')" + FOLD_CLOSE;

    Page<Pharmacy> findByHospitalIdAndActiveTrue(UUID hospitalId, Pageable pageable);

    /**
     * Cross-tenant page used by super-admin global view. The {@code hospitalId}
     * filter is optional — null means "every hospital". Mirrors the InBasket
     * pattern (PR #292) so the controller can drop the
     * {@code @RequestParam(required = true)} requirement for super-admins.
     */
    @Query(value = """
        SELECT p FROM Pharmacy p
        WHERE p.active = true
          AND (:hospitalId IS NULL OR p.hospital.id = :hospitalId)
        ORDER BY LOWER(p.name)
        """, countQuery = """
        SELECT COUNT(p) FROM Pharmacy p
        WHERE p.active = true
          AND (:hospitalId IS NULL OR p.hospital.id = :hospitalId)
        """)
    Page<Pharmacy> findActivePage(@Param("hospitalId") UUID hospitalId, Pageable pageable);

    /**
     * QA D4182 (r81): the hospital's own stores, the list behind every store picker. Partner and community
     * pharmacies are in the registry too, and are never offered where stock is held, moved or sold.
     */
    @Query(value = """
        SELECT p FROM Pharmacy p
        WHERE p.active = true
          AND p.pharmacyType = com.example.hms.enums.PharmacyType.HOSPITAL_DISPENSARY
          AND (:hospitalId IS NULL OR p.hospital.id = :hospitalId)
        ORDER BY LOWER(p.name)
        """, countQuery = """
        SELECT COUNT(p) FROM Pharmacy p
        WHERE p.active = true
          AND p.pharmacyType = com.example.hms.enums.PharmacyType.HOSPITAL_DISPENSARY
          AND (:hospitalId IS NULL OR p.hospital.id = :hospitalId)
        """)
    Page<Pharmacy> findActiveStoresPage(@Param("hospitalId") UUID hospitalId, Pageable pageable);

    List<Pharmacy> findByHospitalIdAndActiveTrue(UUID hospitalId);

    List<Pharmacy> findByHospitalIdAndActiveTrueOrderByNameAsc(UUID hospitalId);

    @Query("SELECT p FROM Pharmacy p WHERE p.hospital.id = :hospitalId AND p.active = true " +
           "AND (" + FOLD_OPEN + "p.name" + FOLD_CLOSE + " LIKE " + TYPED + " " +
           "OR " + FOLD_OPEN + "p.city" + FOLD_CLOSE + " LIKE " + TYPED + ") ORDER BY LOWER(p.name)")
    Page<Pharmacy> searchByHospital(
            @Param("hospitalId") UUID hospitalId,
            @Param("search") String search,
            Pageable pageable);

    /** Review of #975: the super-admin's global-view search, every tenant's active pharmacies. */
    @Query("SELECT p FROM Pharmacy p WHERE p.active = true " +
           "AND (" + FOLD_OPEN + "p.name" + FOLD_CLOSE + " LIKE " + TYPED + " " +
           "OR " + FOLD_OPEN + "p.city" + FOLD_CLOSE + " LIKE " + TYPED + ") ORDER BY LOWER(p.name)")
    Page<Pharmacy> searchAllActive(@Param("search") String search, Pageable pageable);

    Optional<Pharmacy> findByIdAndHospital_Id(UUID id, UUID hospitalId);

    Optional<Pharmacy> findByLicenseNumberAndHospital_Id(String licenseNumber, UUID hospitalId);

    List<Pharmacy> findByHospitalIdAndPharmacyTypeAndActiveTrue(UUID hospitalId, PharmacyType pharmacyType);

    /** Active pharmacies of any of the given types (stock-out routing options, G2). */
    List<Pharmacy> findByHospitalIdAndPharmacyTypeInAndActiveTrue(UUID hospitalId,
                                                                   Collection<PharmacyType> pharmacyTypes);

    /**
     * Billing plan PR 11 (QA D2430): the pharmacy row locked, so two counter sales carrying one client request
     * key are serialised and the second answers with the first.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT p FROM Pharmacy p WHERE p.id = :id AND p.hospital.id = :hospitalId")
    Optional<Pharmacy> findLockedByIdAndHospitalId(@org.springframework.data.repository.query.Param("id") UUID id,
                                                  @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);
}
