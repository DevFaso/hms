package com.example.hms.repository;

import com.example.hms.enums.LabQcEventLevel;
import com.example.hms.model.LabQcTarget;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** r63 D2304: every read is scoped by the hospital the caller acts for. */
@Repository
public interface LabQcTargetRepository extends JpaRepository<LabQcTarget, UUID> {

    Optional<LabQcTarget> findByHospitalIdAndTestDefinition_IdAndQcLevel(UUID hospitalId, UUID testDefinitionId,
                                                                        LabQcEventLevel qcLevel);

    List<LabQcTarget> findByHospitalIdAndTestDefinition_Id(UUID hospitalId, UUID testDefinitionId);

    List<LabQcTarget> findByHospitalId(UUID hospitalId);

    /**
     * Takes the targets of one test at one hospital, every level, in a fixed order, until the transaction ends.
     * Recording a control holds them while it reads the earlier controls and inserts its own, so two controls of
     * the same test recorded at the same moment are read one after the other (LabQcEventServiceImpl).
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("""
        SELECT t FROM LabQcTarget t
         WHERE t.hospitalId = :hospitalId
           AND t.testDefinition.id = :testDefinitionId
         ORDER BY t.qcLevel
        """)
    List<LabQcTarget> lockTargetsOfTest(
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("testDefinitionId") UUID testDefinitionId);
}
