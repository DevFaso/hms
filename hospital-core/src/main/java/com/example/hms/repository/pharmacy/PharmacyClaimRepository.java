package com.example.hms.repository.pharmacy;

import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.model.pharmacy.PharmacyClaim;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PharmacyClaimRepository extends JpaRepository<PharmacyClaim, UUID> {

    Page<PharmacyClaim> findByDispenseId(UUID dispenseId, Pageable pageable);

    Page<PharmacyClaim> findByPatientId(UUID patientId, Pageable pageable);

    Page<PharmacyClaim> findByDispenseIdAndHospitalId(UUID dispenseId, UUID hospitalId, Pageable pageable);

    Page<PharmacyClaim> findByPatientIdAndHospitalId(UUID patientId, UUID hospitalId, Pageable pageable);

    Page<PharmacyClaim> findByHospitalId(UUID hospitalId, Pageable pageable);

    Page<PharmacyClaim> findByHospitalIdAndClaimStatus(UUID hospitalId,
                                                        PharmacyClaimStatus status,
                                                        Pageable pageable);

    List<PharmacyClaim> findByHospitalIdAndClaimStatusIn(UUID hospitalId,
                                                         List<PharmacyClaimStatus> statuses);

    /**
     * QA D1613: whether a dispense already carries a live claim (any status but
     * REJECTED). A rejected claim is the one a resubmission replaces.
     */
    boolean existsByDispenseIdAndClaimStatusNot(UUID dispenseId, PharmacyClaimStatus status);

    /**
     * QA D5041 (r83): the claims of one dispense that still ask the payer for something (every status but the one
     * given, REJECTED), to take a patient return off them. Not a cover read: what covers a fill at the counter is
     * {@code FillClaimCover}'s question alone.
     */
    java.util.List<PharmacyClaim> findByDispenseIdAndClaimStatusNot(UUID dispenseId, PharmacyClaimStatus status);

    /** QA D4753 (r82): whether the payer rejected a claim of this dispense (a fill the patient then pays whole). */
    boolean existsByDispenseIdAndClaimStatus(UUID dispenseId, PharmacyClaimStatus status);

    /**
     * Review of #1284: what the live (non-REJECTED) pharmacy claims of a patient at a hospital asked of the payers
     * in [from, to), except those of one prescription (pass a random id to exclude none). They use the plan's
     * annual ceiling as the invoice shares do.
     */
    // QA D5041 (r83): net of what patient returns took off each claim.
    @org.springframework.data.jpa.repository.Query("SELECT COALESCE(SUM(c.amount - c.returnedAmount), 0) FROM PharmacyClaim c "
         + "WHERE c.patient.id = :patientId AND c.hospital.id = :hospitalId "
         + "AND c.claimStatus <> com.example.hms.enums.PharmacyClaimStatus.REJECTED "
         + "AND c.createdAt >= :from AND c.createdAt < :to AND c.dispense.prescription.id <> :excludedPrescriptionId")
    java.math.BigDecimal sumLiveForPatientBetween(
            @org.springframework.data.repository.query.Param("patientId") UUID patientId,
            @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
            @org.springframework.data.repository.query.Param("from") java.time.LocalDateTime from,
            @org.springframework.data.repository.query.Param("to") java.time.LocalDateTime to,
            @org.springframework.data.repository.query.Param("excludedPrescriptionId") UUID excludedPrescriptionId);

    /**
     * QA D1613: what the live (non-REJECTED) claims of one dispense ask of the payer. QA D5041 (r83): net of what
     * patient returns took off them.
     */
    @org.springframework.data.jpa.repository.Query("SELECT COALESCE(SUM(c.amount - c.returnedAmount), 0) FROM PharmacyClaim c "
         + "WHERE c.dispense.id = :dispenseId AND c.claimStatus <> com.example.hms.enums.PharmacyClaimStatus.REJECTED")
    java.math.BigDecimal sumLiveForDispense(
            @org.springframework.data.repository.query.Param("dispenseId") UUID dispenseId);

    /**
     * Policy rule 6 (review of #1244): the claims of one dispense in the given states. The counter no longer adds
     * up "claims sent": a pharmacist could create and submit one alone and hand the fill over on it. Each claim is
     * read, and {@code FillClaimCover} decides whether somebody else stands behind it.
     */
    List<PharmacyClaim> findByDispenseIdAndClaimStatusIn(UUID dispenseId,
                                                         java.util.Collection<PharmacyClaimStatus> statuses);

    /**
     * Review of #1482: the fill a claim belongs to, read without loading the claim, so a writer locks the fill
     * before it reads the claim it changes (the claim it then reads is the one the lock holder left).
     */
    @org.springframework.data.jpa.repository.Query("SELECT c.dispense.id FROM PharmacyClaim c WHERE c.id = :claimId")
    java.util.Optional<UUID> findDispenseIdById(@org.springframework.data.repository.query.Param("claimId") UUID claimId);

    /**
     * QA D5041 (review of #1482): the PAID claims of a pharmacy's fills that patient returns took something off and
     * that the hospital has not yet settled with the payer (CLAIM_CREDIT_DUE).
     */
    @org.springframework.data.jpa.repository.Query("SELECT c FROM PharmacyClaim c WHERE c.dispense.pharmacy.id = :pharmacyId"
            + " AND c.claimStatus = com.example.hms.enums.PharmacyClaimStatus.PAID"
            + " AND c.returnedAmount > c.creditClearedAmount ORDER BY c.createdAt ASC, c.id ASC")
    List<PharmacyClaim> findCreditDueForPharmacy(
            @org.springframework.data.repository.query.Param("pharmacyId") UUID pharmacyId);
}
