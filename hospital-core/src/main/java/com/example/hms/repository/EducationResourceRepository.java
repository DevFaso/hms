package com.example.hms.repository;

import com.example.hms.enums.EducationCategory;
import com.example.hms.enums.EducationResourceType;
import com.example.hms.model.education.EducationResource;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface EducationResourceRepository extends JpaRepository<EducationResource, UUID> {

    /**
     * QA R101-01: a typed search compares both sides folded as a patient name is (lower case, accents
     * removed), so a word is found whatever its accents.
     */
    String FOLD_OPEN = PatientRepository.FOLD_OPEN;
    /** Closes {@link #FOLD_OPEN}. */
    String FOLD_CLOSE = PatientRepository.FOLD_CLOSE;
    /** The typed text as a {@code %text%} pattern, folded. */
    String TYPED = FOLD_OPEN + "CONCAT('%', CAST(:searchTerm AS string), '%')" + FOLD_CLOSE;

    List<EducationResource> findByIsActiveTrueOrderByCreatedAtDesc();

    List<EducationResource> findByCategoryAndIsActiveTrue(EducationCategory category);

    List<EducationResource> findByResourceTypeAndIsActiveTrue(EducationResourceType resourceType);

    List<EducationResource> findByIsWarningSignContentTrueAndIsActiveTrue();

    List<EducationResource> findByIsHighRiskRelevantTrueAndIsActiveTrue();

    List<EducationResource> findByHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(UUID hospitalId);

    List<EducationResource> findByCategoryAndHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(
        EducationCategory category,
        UUID hospitalId
    );

    List<EducationResource> findByResourceTypeAndHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(
        EducationResourceType resourceType,
        UUID hospitalId
    );

    List<EducationResource> findByPrimaryLanguageAndHospitalIdAndIsActiveTrueOrderByCreatedAtDesc(
        String primaryLanguage,
        UUID hospitalId
    );

    // Unscoped variants for super-admin global view (null hospital scope).
    List<EducationResource> findByCategoryAndIsActiveTrueOrderByCreatedAtDesc(EducationCategory category);

    List<EducationResource> findByResourceTypeAndIsActiveTrueOrderByCreatedAtDesc(EducationResourceType resourceType);

    List<EducationResource> findByPrimaryLanguageAndIsActiveTrueOrderByCreatedAtDesc(String primaryLanguage);

    @Query("SELECT er FROM EducationResource er WHERE er.isActive = true AND " +
           "(er.organizationId = :organizationId OR er.hospitalId = :hospitalId OR " +
           "(er.organizationId IS NULL AND er.hospitalId IS NULL)) " +
           "ORDER BY er.createdAt DESC")
    List<EducationResource> findResourcesForOrganizationOrHospital(
        @Param("organizationId") UUID organizationId,
        @Param("hospitalId") UUID hospitalId
    );

    @Query("SELECT er FROM EducationResource er WHERE er.isActive = true AND " +
           "(:hospitalId IS NULL OR er.hospitalId = :hospitalId) AND (" +
           FOLD_OPEN + "er.title" + FOLD_CLOSE + " LIKE " + TYPED + " OR " +
           FOLD_OPEN + "er.description" + FOLD_CLOSE + " LIKE " + TYPED + ") " +
           "ORDER BY er.createdAt DESC")
    List<EducationResource> searchResources(
        @Param("searchTerm") String searchTerm,
        @Param("hospitalId") UUID hospitalId
    );

    @Query("SELECT er FROM EducationResource er WHERE er.isActive = true AND " +
           "(:hospitalId IS NULL OR er.hospitalId = :hospitalId) AND er.category = :category " +
           "ORDER BY er.viewCount DESC, er.averageRating DESC")
    List<EducationResource> findPopularResourcesByCategory(
        @Param("category") EducationCategory category,
        @Param("hospitalId") UUID hospitalId
    );

    @Query("SELECT er FROM EducationResource er JOIN er.tags t WHERE t = :tag AND er.isActive = true")
    List<EducationResource> findByTag(@Param("tag") String tag);
}
