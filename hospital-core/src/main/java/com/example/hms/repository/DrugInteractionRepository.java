package com.example.hms.repository;

import com.example.hms.enums.InteractionSeverity;
import com.example.hms.model.medication.DrugInteraction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface DrugInteractionRepository extends JpaRepository<DrugInteraction, UUID> {

    /**
     * QA R117-D-01: the whole list, for {@code InteractingDrug}, the one place that says which ordered medicines a
     * row is about. A lookup by code found nothing for a medicine registered without one. The list is small (tens
     * of rows) and is read once per check.
     */
    List<DrugInteraction> findByActiveTrue();

    /**
     * Same pair lookup with NO active filter — the duplicate guard needs it.
     * An active-only lookup let a
     * deactivated pair slipped past the guard and re-creating it produced two
     * rows for one pair (one inactive, one active) instead of a clean error.
     */
    @Query("SELECT di FROM DrugInteraction di WHERE " +
           "((di.drug1Code = :code1 AND di.drug2Code = :code2) OR " +
           " (di.drug1Code = :code2 AND di.drug2Code = :code1))")
    Optional<DrugInteraction> findAnyInteractionBetween(
        @Param("code1") String drugCode1,
        @Param("code2") String drugCode2
    );

    /**
     * Find all interactions involving a specific drug.
     */
    @Query("SELECT di FROM DrugInteraction di WHERE di.active = true AND " +
           "(di.drug1Code = :drugCode OR di.drug2Code = :drugCode)")
    List<DrugInteraction> findInteractionsForDrug(@Param("drugCode") String drugCode);

    /** Severity filter without an active predicate — the admin list's "include retired" view. */
    List<DrugInteraction> findBySeverityOrderByDrug1NameAsc(InteractionSeverity severity);

    /**
     * Find all contraindicated interactions.
     */
    List<DrugInteraction> findBySeverityAndActiveOrderByDrug1NameAsc(
        InteractionSeverity severity,
        boolean active
    );

    /**
     * Find interactions by severity level.
     */
    List<DrugInteraction> findBySeverityInAndActiveOrderBySeverityAsc(
        List<InteractionSeverity> severities,
        boolean active
    );

    /**
     * Find interactions from a specific source database.
     */
    List<DrugInteraction> findBySourceDatabaseAndActiveOrderBySeverityAsc(
        String sourceDatabase,
        boolean active
    );

    /**
     * Count active interactions in the database.
     */
    long countByActive(boolean active);

    /**
     * Find interactions by external reference ID.
     */
    Optional<DrugInteraction> findByExternalReferenceId(String externalReferenceId);
}
