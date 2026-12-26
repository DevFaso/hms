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
     * defines. {@code null} reads the shared ones only. Both tests a rule names
     * are scoped: a row whose ordered test is defined at another hospital (one
     * written before that was checked) is not listed, so neither test's id or
     * name is read outside its hospital.
     */
    @Query("""
        SELECT r FROM LabReflexRule r
        JOIN r.triggerTestDefinition t
        LEFT JOIN t.hospital th
        JOIN r.reflexTestDefinition o
        LEFT JOIN o.hospital oh
        WHERE (th IS NULL OR th.id = :hospitalId)
          AND (oh IS NULL OR oh.id = :hospitalId)
    """)
    List<LabReflexRule> findVisibleAt(@Param("hospitalId") UUID hospitalId);
}
