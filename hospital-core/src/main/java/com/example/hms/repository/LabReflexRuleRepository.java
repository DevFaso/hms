package com.example.hms.repository;

import com.example.hms.model.LabReflexRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface LabReflexRuleRepository extends JpaRepository<LabReflexRule, UUID> {

    List<LabReflexRule> findByTriggerTestDefinition_IdAndActiveTrue(UUID triggerTestDefinitionId);

    /**
     * The rules a caller acting at {@code hospitalId} reads: those whose trigger
     * test is shared by the platform, plus those whose trigger test that hospital
     * defines. {@code null} reads the shared ones only.
     */
    @Query("""
        SELECT r FROM LabReflexRule r
        WHERE r.triggerTestDefinition.hospital IS NULL OR r.triggerTestDefinition.hospital.id = :hospitalId
    """)
    List<LabReflexRule> findVisibleAt(@Param("hospitalId") UUID hospitalId);
}
