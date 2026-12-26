package com.example.hms.repository;

import com.example.hms.model.LabQcEvent;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface LabQcEventRepository extends JpaRepository<LabQcEvent, UUID> {

    Page<LabQcEvent> findByHospitalId(UUID hospitalId, Pageable pageable);

    Page<LabQcEvent> findByTestDefinitionId(UUID testDefinitionId, Pageable pageable);

    Page<LabQcEvent> findByTestDefinitionIdAndHospitalId(UUID testDefinitionId, UUID hospitalId, Pageable pageable);

    /**
     * r63 D2304: the latest run of one test at one control level at a
     * hospital: the run the release gate reads.
     */
    java.util.Optional<LabQcEvent> findFirstByHospitalIdAndTestDefinition_IdAndQcLevelOrderByRecordedAtDescCreatedAtDesc(
        UUID hospitalId, UUID testDefinitionId, com.example.hms.enums.LabQcEventLevel qcLevel);

    /**
     * QA r117: the same, among the runs that could be judged. A control recorded with no target is not a
     * conforming control: it neither holds results nor lifts the hold of the rejected run before it.
     */
    java.util.Optional<LabQcEvent> findFirstByHospitalIdAndTestDefinition_IdAndQcLevelAndEvaluableTrueOrderByRecordedAtDescCreatedAtDesc(
        UUID hospitalId, UUID testDefinitionId, com.example.hms.enums.LabQcEventLevel qcLevel);

    /**
     * The controls of one test at one level on one analyzer at a hospital recorded up to a moment, newest first:
     * the sequence the Westgard multirules read (LabQcWestgardRules). The analyzer is filtered here, before the
     * page cuts the list, so another analyzer's controls never push this one's out of reach.
     */
    @Query("""
        SELECT e FROM LabQcEvent e
         WHERE e.hospitalId = :hospitalId
           AND e.testDefinition.id = :testDefinitionId
           AND e.qcLevel = :qcLevel
           AND e.analyzerId = :analyzerId
           AND e.recordedAt <= :upTo
         ORDER BY e.recordedAt DESC, e.createdAt DESC
        """)
    List<LabQcEvent> findSequenceOnAnalyzerUpTo(@Param("hospitalId") UUID hospitalId,
                                                @Param("testDefinitionId") UUID testDefinitionId,
                                                @Param("qcLevel") com.example.hms.enums.LabQcEventLevel qcLevel,
                                                @Param("analyzerId") String analyzerId,
                                                @Param("upTo") java.time.LocalDateTime upTo,
                                                Pageable pageable);

    /** The same sequence for the controls recorded with no analyzer named: they form their own sequence. */
    @Query("""
        SELECT e FROM LabQcEvent e
         WHERE e.hospitalId = :hospitalId
           AND e.testDefinition.id = :testDefinitionId
           AND e.qcLevel = :qcLevel
           AND e.analyzerId IS NULL
           AND e.recordedAt <= :upTo
         ORDER BY e.recordedAt DESC, e.createdAt DESC
        """)
    List<LabQcEvent> findSequenceWithoutAnalyzerUpTo(@Param("hospitalId") UUID hospitalId,
                                                     @Param("testDefinitionId") UUID testDefinitionId,
                                                     @Param("qcLevel") com.example.hms.enums.LabQcEventLevel qcLevel,
                                                     @Param("upTo") java.time.LocalDateTime upTo,
                                                     Pageable pageable);

    /** r63: a single event, only at the caller's hospital. */
    java.util.Optional<LabQcEvent> findByIdAndHospitalId(UUID id, UUID hospitalId);

    /**
     * Aggregated QC stats per test definition for a given hospital.
     * Returns: [testDefinitionId, testName, totalEvents, passedEvents, failedEvents, lastEventDate,
     * notEvaluableEvents]. A control that could not be judged (QA r117) is neither passed nor failed.
     */
    @Query("""
        SELECT e.testDefinition.id,
               e.testDefinition.name,
               COUNT(e),
               SUM(CASE WHEN e.passed = true THEN 1 ELSE 0 END),
               SUM(CASE WHEN e.passed = false AND e.evaluable = true THEN 1 ELSE 0 END),
               MAX(e.recordedAt),
               SUM(CASE WHEN e.evaluable = false THEN 1 ELSE 0 END)
          FROM LabQcEvent e
         WHERE e.hospitalId = :hospitalId
           AND e.testDefinition IS NOT NULL
         GROUP BY e.testDefinition.id, e.testDefinition.name
         ORDER BY MAX(e.recordedAt) DESC
        """)
    List<Object[]> findQcSummaryByHospitalId(@Param("hospitalId") UUID hospitalId);

    /**
     * Aggregated QC stats across all hospitals (for SUPER_ADMIN).
     */
    @Query("""
        SELECT e.testDefinition.id,
               e.testDefinition.name,
               COUNT(e),
               SUM(CASE WHEN e.passed = true THEN 1 ELSE 0 END),
               SUM(CASE WHEN e.passed = false AND e.evaluable = true THEN 1 ELSE 0 END),
               MAX(e.recordedAt),
               SUM(CASE WHEN e.evaluable = false THEN 1 ELSE 0 END)
          FROM LabQcEvent e
         WHERE e.testDefinition IS NOT NULL
         GROUP BY e.testDefinition.id, e.testDefinition.name
         ORDER BY MAX(e.recordedAt) DESC
        """)
    List<Object[]> findQcSummaryAll();
}
