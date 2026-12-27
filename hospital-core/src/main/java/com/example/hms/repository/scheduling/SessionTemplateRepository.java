package com.example.hms.repository.scheduling;

import com.example.hms.model.scheduling.SessionTemplate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface SessionTemplateRepository extends JpaRepository<SessionTemplate, UUID> {

    List<SessionTemplate> findByHospital_IdAndActiveTrue(UUID hospitalId);

    /** QA r65 D2731 (onboarding checklist): how many active rota templates one hospital has. */
    long countByHospital_IdAndActiveTrue(UUID hospitalId);

    /**
     * QA D6305 (r94): the templates still in use on {@code today}: switched on and not expired
     * ({@code SessionTemplate.isExpiredOn}). The onboarding checklist counted every switched-on template, so two
     * that had ended the day before read « Modèles de séance actifs : 2 » while no slot could be generated.
     */
    @org.springframework.data.jpa.repository.Query("SELECT COUNT(t) FROM SessionTemplate t WHERE t.hospital.id = :hospitalId "
        + "AND t.active = true AND (t.effectiveTo IS NULL OR t.effectiveTo >= :today)")
    long countInUseByHospital(@org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
                              @org.springframework.data.repository.query.Param("today") java.time.LocalDate today);

    /**
     * The nightly slot generation: the hospitals that operate (switched on, lifecycle ACTIVE, and their
     * organisation too when they have one) and have a template still in use on {@code since}. Ids only, in a
     * stable order: each hospital is then read and generated in its own transaction.
     */
    @org.springframework.data.jpa.repository.Query("SELECT DISTINCT h.id FROM SessionTemplate t JOIN t.hospital h "
        + "LEFT JOIN h.organization o WHERE t.active = true AND (t.effectiveTo IS NULL OR t.effectiveTo >= :since) "
        + "AND h.active = true AND h.lifecycleState = com.example.hms.enums.HospitalLifecycleState.ACTIVE "
        + "AND (o IS NULL OR (o.active = true "
        + "AND o.lifecycleState = com.example.hms.enums.OrganizationLifecycleState.ACTIVE)) ORDER BY h.id")
    List<UUID> findOperatingHospitalIdsWithTemplatesInUse(
        @org.springframework.data.repository.query.Param("since") java.time.LocalDate since);

    List<SessionTemplate> findByStaff_IdAndActiveTrue(UUID staffId);

    /**
     * Review of #1732: the template's practitioner, read without loading the template (to lock them first). Only a
     * template of {@code hospitalId} whose practitioner is of {@code hospitalId} answers (round 12): an edit never
     * locks another hospital's staff row.
     */
    @org.springframework.data.jpa.repository.Query("SELECT t.staff.id FROM SessionTemplate t WHERE t.id = :id"
        + " AND t.hospital.id = :hospitalId AND t.staff.hospital.id = :hospitalId")
    java.util.Optional<UUID> findStaffIdByIdAndHospitalId(@org.springframework.data.repository.query.Param("id") UUID id,
                                                          @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);

    /**
     * Review of #1732: is the template on, and still this practitioner's, read from the database now (never from
     * a copy already loaded)? A template moved to someone else meanwhile generates nothing for the old one.
     */
    @org.springframework.data.jpa.repository.Query(
        "SELECT COUNT(t) > 0 FROM SessionTemplate t WHERE t.id = :id AND t.active = true AND t.staff.id = :staffId")
    boolean isActiveForStaffNow(@org.springframework.data.repository.query.Param("id") UUID id,
                                @org.springframework.data.repository.query.Param("staffId") UUID staffId);

    /** QA r111 P3-01 (review of #1732): stops the practitioner's weekly templates, writing only the flag. */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query(
        "UPDATE SessionTemplate t SET t.active = false WHERE t.staff.id = :staffId AND t.hospital.id = :hospitalId"
            + " AND t.active = true")
    int stopActiveTemplates(@org.springframework.data.repository.query.Param("staffId") UUID staffId,
                            @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);

    /** QA r111 P3-01 (review of #1732): the practitioner's active templates at one hospital (the deactivation's). */
    List<SessionTemplate> findByStaff_IdAndHospital_IdAndActiveTrue(UUID staffId, UUID hospitalId);

    /** Admin list including retired rows, in rota order. */
    List<SessionTemplate> findByHospital_IdOrderByDayOfWeekAscStartTimeAsc(UUID hospitalId);
}
