package com.example.hms.repository;

import com.example.hms.model.CountedCareRecharge;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** QA r128 (V830): the charges visits are owed for care a counted line stopped billing. */
public interface CountedCareRechargeRepository extends JpaRepository<CountedCareRecharge, UUID> {

    /**
     * The charges one visit is still owed, locked, in id order. Whoever charges takes these first: a second charge
     * of the same visit waits here, then reads none (the first stamped them) and bills nothing.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
           SELECT r FROM CountedCareRecharge r
            WHERE r.hospitalId = :hospitalId AND r.encounterId = :encounterId AND r.chargedAt IS NULL
            ORDER BY r.id
           """)
    List<CountedCareRecharge> lockOwed(@Param("hospitalId") UUID hospitalId, @Param("encounterId") UUID encounterId);

    /**
     * The visits (hospital id, visit id) owed a charge that its own after-commit run did not make: written before
     * {@code settledBefore} (the run that follows the commit has had its time) and not tried since
     * {@code notTriedSince}.
     */
    @Query("""
           SELECT DISTINCT r.hospitalId, r.encounterId FROM CountedCareRecharge r
            WHERE r.chargedAt IS NULL AND r.createdAt < :settledBefore
              AND (r.lastAttemptAt IS NULL OR r.lastAttemptAt < :notTriedSince)
           """)
    List<Object[]> findVisitsOwed(@Param("settledBefore") LocalDateTime settledBefore,
                                  @Param("notTriedSince") LocalDateTime notTriedSince);

    /** A charge of the visit failed: counted on each row still owed. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
           UPDATE CountedCareRecharge r SET r.attempts = r.attempts + 1, r.lastAttemptAt = :at, r.updatedAt = :at
            WHERE r.hospitalId = :hospitalId AND r.encounterId = :encounterId AND r.chargedAt IS NULL
           """)
    int noteFailedAttempt(@Param("hospitalId") UUID hospitalId, @Param("encounterId") UUID encounterId,
                          @Param("at") LocalDateTime at);

    /**
     * Running-app check of #1949: the visits of one patient at one hospital that were ever charged for care a
     * counted line stopped billing (a line of an invoice of the patient's): the ones whose draft may hold care an
     * invoice issued since bills.
     */
    @Query("""
           SELECT DISTINCT r.encounterId FROM CountedCareRecharge r
            WHERE r.hospitalId = :hospitalId
              AND r.reason = com.example.hms.enums.CountedCareRechargeReason.STOPPED
              AND r.invoiceItemId IN (SELECT i.id FROM InvoiceItem i WHERE i.billingInvoice.patient.id = :patientId)
           """)
    List<UUID> findVisitsChargedOfPatient(@Param("hospitalId") UUID hospitalId, @Param("patientId") UUID patientId);

    long countByChargedAtIsNull();
}
