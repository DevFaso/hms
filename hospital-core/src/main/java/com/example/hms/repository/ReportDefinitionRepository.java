package com.example.hms.repository;

import com.example.hms.model.platform.ReportDefinition;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ReportDefinitionRepository extends JpaRepository<ReportDefinition, UUID> {

    /** The sweep's selection. Unscoped — system actor. */
    List<ReportDefinition> findByActiveTrue();

    List<ReportDefinition> findByHospital_IdOrderByCreatedAtDesc(UUID hospitalId);

    /** Scoped single-row load — the 404-not-403 tenancy idiom. */
    Optional<ReportDefinition> findByIdAndHospital_Id(UUID id, UUID hospitalId);

    /**
     * QA D4703 (r82): the IANA zone of the report's hospital (else its
     * organisation's), read as a value so it works outside a persistence
     * context: whether a period has ended is judged on the hospital's day.
     */
    @Query("SELECT COALESCE(h.timeZone, o.defaultTimezone) FROM ReportDefinition d JOIN d.hospital h "
        + "LEFT JOIN h.organization o WHERE d.id = :id")
    Optional<String> findHospitalTimeZoneById(@Param("id") UUID id);
}
