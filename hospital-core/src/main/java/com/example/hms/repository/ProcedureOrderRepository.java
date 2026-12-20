package com.example.hms.repository;

import com.example.hms.enums.ProcedureOrderStatus;
import com.example.hms.model.ProcedureOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import java.util.Optional;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public interface ProcedureOrderRepository extends JpaRepository<ProcedureOrder, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ProcedureOrder> findWithLockById(UUID id);

    List<ProcedureOrder> findByPatient_IdOrderByOrderedAtDesc(UUID patientId);

    List<ProcedureOrder> findByPatient_IdAndHospital_IdOrderByOrderedAtDesc(UUID patientId, UUID hospitalId);

    /** E9 #59b — procedure orders across the readable hospitals ({@code RecordAccessPolicy.readableHospitalIds}). */
    List<ProcedureOrder> findByPatient_IdAndHospital_IdInOrderByOrderedAtDesc(UUID patientId, java.util.Collection<UUID> hospitalIds);

    List<ProcedureOrder> findByHospital_IdAndStatusOrderByScheduledDatetimeAsc(UUID hospitalId, ProcedureOrderStatus status);

    List<ProcedureOrder> findByHospital_IdAndStatusIn(UUID hospitalId, java.util.Collection<ProcedureOrderStatus> statuses);

    List<ProcedureOrder> findByHospital_IdOrderByOrderedAtDesc(UUID hospitalId);

    List<ProcedureOrder> findByOrderingProvider_IdOrderByOrderedAtDesc(UUID providerId);

    List<ProcedureOrder> findByOrderingProvider_IdAndHospital_IdOrderByOrderedAtDesc(UUID providerId, UUID hospitalId);

    List<ProcedureOrder> findByHospital_IdAndScheduledDatetimeBetween(
        UUID hospitalId, 
        LocalDateTime startDate, 
        LocalDateTime endDate
    );

    List<ProcedureOrder> findByStatusAndConsentObtainedFalse(ProcedureOrderStatus status);

    List<ProcedureOrder> findByHospital_IdAndStatusAndConsentObtainedFalse(UUID hospitalId, ProcedureOrderStatus status);

    /** True when the encounter has at least one procedure order whose status is NOT in the given terminal set. */
    boolean existsByEncounter_IdAndStatusNotIn(UUID encounterId, java.util.Collection<ProcedureOrderStatus> terminalStatuses);

    /** QA D972 hand-off: the ids of a visit's procedure orders, for the checkout event billing consumes. */
    @org.springframework.data.jpa.repository.Query(
        "select o.id from ProcedureOrder o where o.encounter.id = :encounterId and o.status not in :excluded")
    java.util.List<UUID> findIdsByEncounterIdAndStatusNotIn(
        @org.springframework.data.repository.query.Param("encounterId") UUID encounterId,
        @org.springframework.data.repository.query.Param("excluded") java.util.Collection<ProcedureOrderStatus> excluded);
}
