package com.example.hms.service.pharmacy;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.PharmacyClaim;
import com.example.hms.model.pharmacy.PharmacyClaimAdjustment;
import com.example.hms.model.pharmacy.PharmacyPayment;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyClaimAdjustmentRepository;
import com.example.hms.repository.pharmacy.PharmacyClaimRepository;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.repository.pharmacy.PharmacyRefundRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * QA D5041 (r83, V491): what a patient return of an insured fill gives back, split by the shares recorded when the
 * fill was paid for. A return of 4 of 12 tablets of a 240 F fill (180 F insurer, 60 F patient) refunded the patient
 * 20 F and left the accepted claim at 180 F: the payer was asked for tablets that came back.
 *
 * <p><b>The rule.</b> With {@code d} units dispensed and {@code r} returned so far (every RETURN movement naming the
 * fill, counted as the fill was counted, {@link PharmacyRefundAmount#inSourceUnits}):
 * <ul>
 *   <li>the fill's returned value is {@code gross × r / d} and the patient's is {@code patientShare × r / d}, each in
 *       whole francs, half up ({@link #returnedPart});</li>
 *   <li>the insurer's is the difference ({@link #insurerReturned}), so the patient's money kept plus the claim left
 *       is exactly the fill's net sale ({@code gross - returned value}) after any number of returns
 *       ({@code InsuredReturnSplitGuardTest}).</li>
 *   <li>the patient gets back what they hold on the fill above what they owe after the return (the net sale less the
 *       insurer's share left, {@link FillCoverShare#refundDueFor}), whatever the order of the payment, the claim,
 *       the payer's answer, a top-up and the returns.</li>
 * </ul>
 *
 * <p><b>The claim.</b> The live claim of the fill keeps its amount (what was asked of the payer) and carries what the
 * returns took off it ({@code returnedAmount}); each change is a {@link PharmacyClaimAdjustment} row with the return
 * and the claim's status then. A draft is adjusted like a claim already sent, accepted or paid: it is never edited
 * silently. A claim made after the returns counts them when it is made. A rejected claim asks nothing, so a return
 * changes nothing on it.
 *
 * <p>Every read runs in the caller's transaction, which holds the fill's row lock (the lock a return, a payment, a
 * refund and a claim take).
 */
@Component
@RequiredArgsConstructor
public class InsuredFillReturns {

    static final String AUDIT_ENTITY = "PHARMACY_CLAIM";
    /** The adjustment's reason, a code ({@code PharmacyClaimAdjustmentDTO}): a patient return. */
    static final String REASON_RETURN = "PATIENT_RETURN";
    /** The fill was cancelled: the insurer owes nothing of it. */
    static final String REASON_CANCEL = "FILL_CANCELLED";
    /** The claim was made after returns were recorded. */
    static final String REASON_LATE_CLAIM = "RETURNS_BEFORE_CLAIM";

    private final DispenseRepository dispenseRepository;
    private final StockTransactionRepository stockTransactionRepository;
    private final PharmacyClaimRepository claimRepository;
    private final PharmacyClaimAdjustmentRepository adjustmentRepository;
    private final PharmacyPaymentRepository paymentRepository;
    private final PharmacyRefundRepository refundRepository;
    private final InventoryItemRepository inventoryItemRepository;
    private final PharmacyServiceSupport support;

    // ───────────────────────────── the rule ─────────────────────────────

    /** {@code amount × returned / dispensed} in whole francs, half up, within [0, amount]. */
    static BigDecimal returnedPart(BigDecimal amount, BigDecimal returned, BigDecimal dispensed) {
        if (amount == null || amount.signum() <= 0 || returned == null || returned.signum() <= 0
                || dispensed == null || dispensed.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        if (returned.compareTo(dispensed) >= 0) {
            return amount;
        }
        return amount.multiply(returned).divide(dispensed, 0, RoundingMode.HALF_UP).min(amount).max(BigDecimal.ZERO);
    }

    /**
     * What returns of {@code returned} of {@code dispensed} units take off the insurer's {@code insurerShare} of a
     * {@code gross} fill: the fill's returned value less the patient's, within [0, insurerShare].
     */
    static BigDecimal insurerReturned(BigDecimal gross, BigDecimal insurerShare, BigDecimal returned,
                                      BigDecimal dispensed) {
        if (insurerShare == null || insurerShare.signum() <= 0 || gross == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal patientShare = gross.subtract(insurerShare).max(BigDecimal.ZERO);
        BigDecimal taken = returnedPart(gross, returned, dispensed)
                .subtract(returnedPart(patientShare, returned, dispensed));
        return taken.max(BigDecimal.ZERO).min(insurerShare);
    }

    /** The fill's value after its returns: {@code gross} less its returned part. */
    static BigDecimal netOf(BigDecimal gross, BigDecimal returned, BigDecimal dispensed) {
        if (gross == null) {
            return null;
        }
        return gross.subtract(returnedPart(gross, returned, dispensed));
    }

    // ───────────────────────────── reads ─────────────────────────────

    /** The units returned against this fill so far, counted as the fill was counted. */
    public BigDecimal returnedUnits(Dispense fill) {
        if (fill == null || fill.getId() == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal total = BigDecimal.ZERO;
        for (StockTransaction ret : returnsOf(fill)) {
            total = total.add(PharmacyRefundAmount.inSourceUnits(ret, fill.getCreatedAt()));
        }
        return total;
    }

    /**
     * Review of #1482 (finding 2): the units returned against this fill BEFORE {@code ret}, in the order the returns
     * were recorded; every return so far when {@code ret} is not one of them yet. Each return's refund is what it
     * adds, whatever order the refunds are asked in.
     */
    public BigDecimal returnedBefore(Dispense fill, StockTransaction ret) {
        if (fill == null || fill.getId() == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal total = BigDecimal.ZERO;
        for (StockTransaction earlier : returnsOf(fill)) {
            if (ret != null && Objects.equals(earlier.getId(), ret.getId())) {
                break;
            }
            total = total.add(PharmacyRefundAmount.inSourceUnits(earlier, fill.getCreatedAt()));
        }
        return total;
    }

    private List<StockTransaction> returnsOf(Dispense fill) {
        return Objects.requireNonNullElse(stockTransactionRepository
                .findByReferenceIdAndTransactionTypeOrderByCreatedAtAscIdAsc(fill.getId(), StockTransactionType.RETURN),
                List.of());
    }

    /**
     * What the fill was sold for: the line total kept on its first payment (QA D4186, the price charged), else its
     * charge at today's list price ({@link DispenseCharge}); empty when unpriced.
     */
    public Optional<BigDecimal> grossOf(Dispense fill) {
        if (fill == null || fill.getId() == null) {
            return Optional.empty();
        }
        // RT-B-02: read through the receipt's rule, which counts a fill recorded in packs in the unit it was priced in.
        Optional<BigDecimal> kept = paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(fill.getId())
                .map(payment -> PharmacyReceiptDetails.chargedOf(payment, inventoryItemRepository, false))
                .map(PharmacyReceiptDetails.Charged::lineTotal);
        return kept.isPresent() ? kept : DispenseCharge.of(fill, inventoryItemRepository);
    }

    /**
     * What the hospital holds from the patient on a fill: the POSTED payments less the refunds asked for, approved
     * or paid on it. A refund of a return already gave part of a payment back, so a top-up after a rejected claim
     * asks for the rest of the patient's share, never less.
     */
    public BigDecimal heldFrom(Dispense fill) {
        if (fill == null || fill.getId() == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal paid = Objects.requireNonNullElse(paymentRepository.sumPostedForDispense(fill.getId()),
                BigDecimal.ZERO);
        BigDecimal refunded = Objects.requireNonNullElse(
                refundRepository.sumForDispense(fill.getId(), PharmacyRefundService.LIVE), BigDecimal.ZERO);
        return paid.subtract(refunded);
    }

    /**
     * What the fill comes to after its returns ({@link #grossOf} less the returned part); its charge
     * ({@link DispenseCharge}) when nothing came back. Empty when unpriced.
     */
    public Optional<BigDecimal> netCharge(Dispense fill) {
        BigDecimal returned = returnedUnits(fill);
        if (returned.signum() <= 0) {
            // Nothing came back: the charge every reader used before (QA D264), unchanged.
            return DispenseCharge.of(fill, inventoryItemRepository);
        }
        return grossOf(fill).map(gross -> netOf(gross, returned, fill.getQuantityDispensed()));
    }

    /** What the returns of this fill take off an insurer share of {@code insurerShare} recorded at the sale. */
    public BigDecimal insurerReturnedOf(Dispense fill, BigDecimal insurerShare) {
        BigDecimal returned = returnedUnits(fill);
        if (returned.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        return grossOf(fill).map(gross -> insurerReturned(gross, insurerShare, returned, fill.getQuantityDispensed()))
                .orElse(BigDecimal.ZERO);
    }

    // ───────────────────────────── writes ─────────────────────────────

    /**
     * A RETURN movement was recorded: when it names a fill with a live claim, what the returns now take off the
     * claim is recorded as an adjustment. Anything else (a counter sale, a transfer, a fill with no claim) is left.
     */
    public void afterReturn(StockTransaction ret, UUID actorId) {
        if (ret == null || ret.getTransactionType() != StockTransactionType.RETURN || ret.getReferenceId() == null) {
            return;
        }
        // Review of #1482: under the fill's row lock, the lock a payer decision on its claim takes first.
        dispenseRepository.findLockedById(ret.getReferenceId())
                .filter(fill -> fill.getStatus() != DispenseStatus.CANCELLED)
                .ifPresent(fill -> follow(fill, ret.getId(), actorId, REASON_RETURN, false));
    }

    /** The fill was cancelled: its live claim asks for nothing more. */
    public void afterCancel(Dispense fill, UUID actorId) {
        follow(fill, null, actorId, REASON_CANCEL, true);
    }

    /** A claim was just made: returns recorded before it are counted now. */
    public void afterClaimCreated(PharmacyClaim claim, UUID actorId) {
        if (claim == null || claim.getDispense() == null) {
            return;
        }
        adjust(claim, claim.getDispense(), null, actorId, REASON_LATE_CLAIM, false);
    }

    private void follow(Dispense fill, UUID returnId, UUID actorId, String reason, boolean everything) {
        if (fill == null || fill.getId() == null) {
            return;
        }
        for (PharmacyClaim claim : Objects.requireNonNullElse(
                claimRepository.findByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED), List.<PharmacyClaim>of())) {
            adjust(claim, fill, returnId, actorId, reason, everything);
        }
    }

    private void adjust(PharmacyClaim claim, Dispense fill, UUID returnId, UUID actorId, String reason,
                        boolean everything) {
        BigDecimal asked = Objects.requireNonNullElse(claim.getAmount(), BigDecimal.ZERO);
        BigDecimal target = everything ? asked : insurerReturnedOf(fill, asked);
        BigDecimal already = Objects.requireNonNullElse(claim.getReturnedAmount(), BigDecimal.ZERO);
        BigDecimal delta = target.subtract(already);
        if (delta.signum() == 0) {
            return;
        }
        if (returnId != null && claim.getId() != null
                && adjustmentRepository.existsByClaimIdAndReturnTransactionId(claim.getId(), returnId)) {
            return;
        }
        UUID hospitalId = claim.getHospital() != null ? claim.getHospital().getId() : null;
        claim.setReturnedAmount(target);
        PharmacyClaim saved = claimRepository.save(claim);
        adjustmentRepository.save(PharmacyClaimAdjustment.builder()
                .claimId(saved.getId())
                .dispenseId(fill.getId())
                .hospitalId(hospitalId)
                .returnTransactionId(returnId)
                .amount(delta.negate())
                .claimStatus(saved.getClaimStatus())
                .reason(reason)
                .recordedBy(actorId)
                .build());
        support.logAudit(AuditEventType.PHARMACY_CLAIM_ADJUSTED,
                "Pharmacy claim adjusted after a return (" + saved.getClaimStatus() + "): " + delta.negate()
                        + " " + saved.getCurrency() + ", now " + saved.netAmount() + " for dispense " + fill.getId(),
                String.valueOf(saved.getId()), AUDIT_ENTITY, hospitalId);
    }
}
