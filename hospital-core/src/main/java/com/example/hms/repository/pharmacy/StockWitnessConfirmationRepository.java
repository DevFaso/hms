package com.example.hms.repository.pharmacy;

import com.example.hms.model.pharmacy.StockWitnessConfirmation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.UUID;

/** QA D2679 (V388): the confirmations witnesses gave for controlled-drug movements. */
public interface StockWitnessConfirmationRepository extends JpaRepository<StockWitnessConfirmation, UUID> {

    /**
     * Spends the witness's confirmation on one dose: the rows are removed, and the count says whether there was
     * one to spend. Removing, not marking with the caller's own clock (review of #1926): a mark compared with
     * each request's own « now » let a request that read the clock earlier spend the same confirmation after
     * another had committed. A removed row matches nobody, whatever the order; the audit log keeps who confirmed.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("""
        DELETE FROM StockWitnessConfirmation c
        WHERE c.witnessUserId = :witness AND c.performedByUserId = :performer AND c.hospitalId = :hospital
          AND c.purpose = com.example.hms.enums.WitnessConfirmationPurpose.ADMINISTRATION AND c.expiresAt > :now
        """)
    int consumeAdministration(UUID witness, UUID performer, UUID hospital, LocalDateTime now);

    /**
     * QA R117-D-13: the second person's confirmation is spent by the one stock adjustment it was given for,
     * removed as above. Run in the adjustment's transaction: an adjustment refused afterwards rolls this back
     * with it, and the confirmation stands again.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("""
        DELETE FROM StockWitnessConfirmation c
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
