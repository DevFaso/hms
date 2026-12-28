package com.example.hms.repository.pharmacy;

import com.example.hms.model.pharmacy.StockWitnessConfirmation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.UUID;

/** QA D2679 (V388): the confirmations witnesses gave for controlled-drug movements. */
public interface StockWitnessConfirmationRepository extends JpaRepository<StockWitnessConfirmation, UUID> {

    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("""
        UPDATE StockWitnessConfirmation c SET c.expiresAt = :now
        WHERE c.witnessUserId = :witness AND c.performedByUserId = :performer AND c.hospitalId = :hospital
          AND c.purpose = com.example.hms.enums.WitnessConfirmationPurpose.ADMINISTRATION AND c.expiresAt > :now
        """)
    int consumeAdministration(UUID witness, UUID performer, UUID hospital, LocalDateTime now);

    /**
     * QA R117-D-13: the second person's confirmation is spent by the one stock adjustment it was given for.
     * Run in the adjustment's transaction: an adjustment refused afterwards rolls this back with it.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("""
        UPDATE StockWitnessConfirmation c SET c.expiresAt = :now
        WHERE c.witnessUserId = :witness AND c.performedByUserId = :performer AND c.hospitalId = :hospital
          AND c.purpose = com.example.hms.enums.WitnessConfirmationPurpose.STOCK_ADJUSTMENT AND c.expiresAt > :now
        """)
    int consumeStockAdjustment(UUID witness, UUID performer, UUID hospital, LocalDateTime now);


    /**
     * An unexpired confirmation by this witness, for this performer, at this hospital, given for this purpose.
     * All four are part of the question: a confirmation given to one colleague, at another hospital, or for
     * something else, confirms nothing here.
     */
    boolean existsByWitnessUserIdAndPerformedByUserIdAndHospitalIdAndPurposeAndExpiresAtAfter(
        UUID witnessUserId, UUID performedByUserId, UUID hospitalId,
        com.example.hms.enums.WitnessConfirmationPurpose purpose, LocalDateTime now);
}
