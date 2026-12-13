package com.example.hms.repository.pharmacy;

import com.example.hms.model.pharmacy.StockWitnessConfirmation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.UUID;

/** QA D2679 (V388): the confirmations witnesses gave for controlled-drug movements. */
public interface StockWitnessConfirmationRepository extends JpaRepository<StockWitnessConfirmation, UUID> {

    /**
     * An unexpired confirmation by this witness, for this performer, at this hospital, given for this purpose.
     * All four are part of the question: a confirmation given to one colleague, at another hospital, or for
     * something else, confirms nothing here.
     */
    boolean existsByWitnessUserIdAndPerformedByUserIdAndHospitalIdAndPurposeAndExpiresAtAfter(
        UUID witnessUserId, UUID performedByUserId, UUID hospitalId,
        com.example.hms.enums.WitnessConfirmationPurpose purpose, LocalDateTime now);
}
