package com.example.hms.service.pharmacy;

import com.example.hms.enums.DispenseBillingDeferralKind;
import com.example.hms.enums.DispenseBillingDeferralStatus;
import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.DispenseBillingDeferral;
import com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyClaimRepository;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.service.billing.InvoiceCoverageService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * QA D3406 / D3408 (r70): what a pharmacy fill costs, and who pays which part of it, read the same way by the
 * deferral cards, their approval, the checkout and the claim.
 *
 * <ul>
 *   <li>The <b>prepared fill</b> of a prescription (its PENDING dispense, at most one) is what a deferral is asked
 *       for: its charge, what was paid on it, and what is still due. The approver sees it, and an outpatient credit
 *       below it is refused at approval (D3406), not at the hand-over.</li>
 *   <li>The <b>insurer share</b> of a fill comes from the patient's coverage by the invoice's rule
 *       ({@link InvoiceCoverageService#quote}), never from a typed figure (D3408). A third-party cover records it at
 *       approval as the most that may leave on it; the patient's share is paid at the checkout (or the fill stays
 *       at the counter), and the claim is that share.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class FillCoverShare {

    /** A third-party cover that still stands: approved, or a fill left on it. */
    static final Set<DispenseBillingDeferralStatus> COVER_STANDING = EnumSet.of(DispenseBillingDeferralStatus.APPROVED,
            DispenseBillingDeferralStatus.EXECUTED);

    private final DispenseRepository dispenseRepository;
    private final DispenseBillingDeferralRepository deferralRepository;
    private final InventoryItemRepository inventoryItemRepository;
    private final PharmacyPaymentRepository paymentRepository;
    private final PharmacyClaimRepository claimRepository;
    private final InvoiceCoverageService invoiceCoverage;
    private final Clock clock;

    /** The prepared fill of a prescription: its charge, what was paid on it, and what is still due. */
    public record PreparedFill(UUID dispenseId, BigDecimal charge, BigDecimal paid, BigDecimal due) {
    }

    /** The prepared (PENDING) fill of {@code prescriptionId} at {@code hospitalId}, priced; empty when none. */
    public Optional<PreparedFill> preparedFill(UUID prescriptionId, UUID hospitalId) {
        if (prescriptionId == null || hospitalId == null) {
            return Optional.empty();
        }
        return dispenseRepository.findFirstByPrescription_IdAndStatus(prescriptionId, DispenseStatus.PENDING)
                .filter(fill -> atHospital(fill, hospitalId))
                .flatMap(fill -> DispenseCharge.of(fill, inventoryItemRepository).map(charge -> {
                    BigDecimal paid = paidOn(fill);
                    return new PreparedFill(fill.getId(), charge, paid, charge.subtract(paid).max(BigDecimal.ZERO));
                }));
    }

    /**
     * The insurer share of {@code charge} for the patient at {@code hospitalId} today, by the coverage rule an invoice
     * uses (QA R97-14: under the medicine's category, so the plan's rule for medicines applies, then its ceilings);
     * empty when no coverage with a plan applies.
     */
    public Optional<BigDecimal> planShare(UUID patientId, UUID hospitalId, BigDecimal charge, UUID prescriptionId) {
        return planShareOn(patientId, hospitalId, charge, prescriptionId, LocalDate.now(clock));
    }

    /**
     * Review of #1284: {@link #planShare} on {@code day}. A fill already handed over is priced on its hand-over day
     * ({@link #serviceDay}): a policy that ended, or a rate lowered, between the hand-over and the claim never changes
     * what the insurer owes for it.
     */
    public Optional<BigDecimal> planShareOn(UUID patientId, UUID hospitalId, BigDecimal charge, UUID prescriptionId,
                                            LocalDate day) {
        if (patientId == null || hospitalId == null || charge == null || day == null) {
            return Optional.empty();
        }
        return invoiceCoverage.quoteForPrescription(patientId, hospitalId, day, charge, prescriptionId)
                .map(InvoiceCoverageService.CoverageQuote::payerShare);
    }

    /**
     * Review of #1418 (F4): {@link #planShareOn} for a share ALREADY recorded (a cover approved, a fill handed over):
     * measured on the patient's coverage without the checks that choose a new share (a plan of another payer, a
     * payer deactivated since), so what the insurer already owes is never taken back from it.
     */
    public Optional<BigDecimal> recordedPlanShareOn(UUID patientId, UUID hospitalId, BigDecimal charge,
                                                    UUID prescriptionId, LocalDate day) {
        if (patientId == null || hospitalId == null || charge == null || day == null) {
            return Optional.empty();
        }
        return invoiceCoverage.quoteForRecordedPrescription(patientId, hospitalId, day, charge, prescriptionId)
                .map(InvoiceCoverageService.CoverageQuote::payerShare);
    }

    /**
     * R116-P1-02: the insurer a claim for this fill is asked of, by name, on the coverage {@link #claimRuleShare} takes
     * the claim's amount from; empty when no coverage is in force.
     */
    public Optional<String> insurerName(Dispense fill, UUID hospitalId) {
        boolean handedOver = fill != null && (fill.getStatus() == DispenseStatus.COMPLETED
                || fill.getStatus() == DispenseStatus.PARTIAL);
        return insurerName(fill, hospitalId, !handedOver && coverShare(fill, hospitalId).isEmpty());
    }

    /**
     * The same at the hand-over itself (review of #1775): the share was chosen as a new one just before the fill left
     * ({@link #planReceivable}), so the insurer is the one that rule chose, though the fill now reads as handed over.
     */
    public Optional<String> insurerNameAtHandOver(Dispense fill, UUID hospitalId) {
        return insurerName(fill, hospitalId, true);
    }

    private Optional<String> insurerName(Dispense fill, UUID hospitalId, boolean newShare) {
        return fill == null || fill.getPatient() == null ? Optional.empty()
                : invoiceCoverage.insurerNameOn(fill.getPatient().getId(), hospitalId, serviceDay(fill), newShare);
    }

    /** The day a fill's insurer share is read on: its hand-over day once it left, else today. */
    public LocalDate serviceDay(Dispense fill) {
        boolean handedOver = fill != null && (fill.getStatus() == DispenseStatus.COMPLETED
                || fill.getStatus() == DispenseStatus.PARTIAL) && fill.getDispensedAt() != null;
        return handedOver ? fill.getDispensedAt().toLocalDate() : LocalDate.now(clock);
    }

    /**
     * Review of #1284: the share a cover recorded is of the fill prepared when it was approved; the fill that leaves
     * may be another one (cancelled, prepared again, smaller). What the insurer pays of THIS fill is the recorded share
     * or the plan's share of this fill's charge, whichever is less; nothing when the plan no longer applies.
     */
    public BigDecimal capOf(BigDecimal recorded, UUID patientId, UUID hospitalId, BigDecimal charge,
                            UUID prescriptionId) {
        return capOn(recorded, patientId, hospitalId, charge, prescriptionId, LocalDate.now(clock));
    }

    /** {@link #capOf} with the plan share read on {@code day} (a fill's hand-over day once it left). */
    @SuppressWarnings("java:S107") // the share's own inputs; a parameter object would only rename them
    public BigDecimal capOn(BigDecimal recorded, UUID patientId, UUID hospitalId, BigDecimal charge,
                            UUID prescriptionId, LocalDate day) {
        if (recorded == null) {
            return BigDecimal.ZERO;
        }
        if (charge == null) {
            return recorded;
        }
        return recorded.min(recordedPlanShareOn(patientId, hospitalId, charge, prescriptionId, day)
                .orElse(BigDecimal.ZERO));
    }

    /**
     * The insurer share recorded on the third-party cover this fill left on, or that stands approved for its
     * prescription; empty when the fill has none.
     */
    public Optional<BigDecimal> coverShare(Dispense fill, UUID hospitalId) {
        if (fill == null || hospitalId == null) {
            return Optional.empty();
        }
        UUID patientId = fill.getPatient() != null ? fill.getPatient().getId() : null;
        UUID prescriptionId = fill.getPrescription() != null ? fill.getPrescription().getId() : null;
        BigDecimal charge = saleCharge(fill).orElse(null);
        LocalDate day = serviceDay(fill);
        return recordedCoverShare(fill, hospitalId)
                .map(recorded -> capOn(recorded, patientId, hospitalId, charge, prescriptionId, day));
    }

    /** The share the cover recorded at approval, before it is measured against this fill. */
    private Optional<BigDecimal> recordedCoverShare(Dispense fill, UUID hospitalId) {
        if (fill.getBillingDeferralId() != null) {
            return deferralRepository.findByHospitalIdAndIdIn(hospitalId, java.util.List.of(fill.getBillingDeferralId()))
                    .stream()
                    .filter(FillCoverShare::isCover)
                    .map(DispenseBillingDeferral::getCreditLimit)
                    .filter(Objects::nonNull)
                    .findFirst();
        }
        UUID prescriptionId = fill.getPrescription() != null ? fill.getPrescription().getId() : null;
        if (prescriptionId == null) {
            return Optional.empty();
        }
        return deferralRepository.findByHospitalIdAndPrescriptionIdAndStatusInOrderByRequestedAtAsc(hospitalId,
                        prescriptionId, EnumSet.of(DispenseBillingDeferralStatus.APPROVED)).stream()
                .filter(FillCoverShare::isCover)
                .map(DispenseBillingDeferral::getCreditLimit)
                .filter(Objects::nonNull)
                .findFirst();
    }

    /**
     * QA R97-15: what the patient's own plan pays of a fill still at the counter, of {@code charge}. Once the patient
     * has paid the rest, this is a receivable the hospital claims from the insurer, not money the patient owes: the
     * fill leaves without a deferral. It is read from the coverage on file and the plan's rules alone (the desk
     * records the first, the price roles the second), through the invoice's rule: never from a claim, so a claim
     * the dispenser drafted, or an amount typed for a coverage with no plan, takes nothing off the fill (review of
     * #1244). Zero when no plan applies, when the plan excludes the medicine, or once the insurer has refused the
     * claim for this fill and none replaces it.
     */
    public BigDecimal planReceivable(Dispense fill, UUID hospitalId, BigDecimal charge) {
        if (fill == null || fill.getId() == null || hospitalId == null || charge == null || charge.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        boolean refused = claimRepository.existsByDispenseIdAndClaimStatus(fill.getId(), PharmacyClaimStatus.REJECTED)
                && !claimRepository.existsByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED);
        if (refused) {
            return BigDecimal.ZERO;
        }
        UUID patientId = fill.getPatient() != null ? fill.getPatient().getId() : null;
        UUID prescriptionId = fill.getPrescription() != null ? fill.getPrescription().getId() : null;
        // Review of #1418 (F4): a fill already handed over keeps the share of its hand-over day.
        boolean handedOver = fill.getStatus() == DispenseStatus.COMPLETED || fill.getStatus() == DispenseStatus.PARTIAL;
        Optional<BigDecimal> share = handedOver
                ? recordedPlanShareOn(patientId, hospitalId, charge, prescriptionId, serviceDay(fill))
                : planShareOn(patientId, hospitalId, charge, prescriptionId, serviceDay(fill));
        return share.map(charge::min).orElse(BigDecimal.ZERO).max(BigDecimal.ZERO);
    }

    /**
     * QA D4753 (r82): the insurer share of this fill by the rule a claim for it uses: the share its third-party cover
     * recorded, else the plan share of the patient's coverage ({@link InvoiceCoverageService#quoteForPrescription},
     * the invoice's rule) on the fill's service day; empty when no coverage with a plan applies. The claim takes this
     * figure, and so does the checkout before any claim exists, so the patient's share does not depend on which of
     * the two came first.
     */
    public Optional<BigDecimal> claimRuleShare(Dispense fill, UUID hospitalId) {
        Optional<BigDecimal> cover = coverShare(fill, hospitalId);
        if (cover.isPresent() || fill == null) {
            return cover;
        }
        UUID patientId = fill.getPatient() != null ? fill.getPatient().getId() : null;
        UUID prescriptionId = fill.getPrescription() != null ? fill.getPrescription().getId() : null;
        // Review of #1418 (F4): a fill handed over already owes its insurer share; only a fill still at the counter is
        // chosen as a new share.
        boolean handedOver = fill.getStatus() == DispenseStatus.COMPLETED || fill.getStatus() == DispenseStatus.PARTIAL;
        return saleCharge(fill).flatMap(charge -> handedOver
                ? recordedPlanShareOn(patientId, hospitalId, charge, prescriptionId, serviceDay(fill))
                : planShareOn(patientId, hospitalId, charge, prescriptionId, serviceDay(fill)));
    }

    /**
     * What the insurer pays of this fill: the share a live claim asks for, else the share the claim rule gives
     * ({@link #claimRuleShare}: its third-party cover, else the patient's plan); zero when neither. The patient owes
     * the charge less this. QA D4753 (r82): before, a fill with neither a claim nor a cover read zero here, so the
     * checkout took the whole charge from an insured patient and the claim was then refused as already paid. A fill
     * whose claim the insurer rejected (and none replaces) is the patient's to pay whole, unless a cover stands. Every
     * read here runs in the caller's transaction (the counter's, the checkout's, the claim's, the card's).
     */
    public BigDecimal insurerShare(Dispense fill, UUID hospitalId) {
        if (fill == null || fill.getId() == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal claimed = Objects.requireNonNullElse(claimRepository.sumLiveForDispense(fill.getId()),
                BigDecimal.ZERO);
        if (insuredFillReturns != null) {
            // QA D5041 (r83), review of #1482 (finding 4): a live claim is what the insurer pays, net of the returns
            // it was adjusted for; without one, the rule is priced on the sale (the line total kept on the payment)
            // and the returned units are taken off it the same way. Never the larger of the two, never today's price.
            BigDecimal share = claimRepository.existsByDispenseIdAndClaimStatusNot(fill.getId(),
                    PharmacyClaimStatus.REJECTED) ? claimed
                    : saleCharge(fill).map(gross -> ruleShareAfter(fill, hospitalId, gross,
                            insuredFillReturns.returnedUnits(fill))).orElse(BigDecimal.ZERO);
            return insuredFillReturns.netCharge(fill).map(share::min).orElse(share);
        }
        boolean refused = claimed.signum() <= 0
                && claimRepository.existsByDispenseIdAndClaimStatus(fill.getId(), PharmacyClaimStatus.REJECTED);
        BigDecimal byRule = (refused ? coverShare(fill, hospitalId) : claimRuleShare(fill, hospitalId))
                .orElse(BigDecimal.ZERO);
        BigDecimal share = claimed.max(byRule);
        return DispenseCharge.of(fill, inventoryItemRepository).map(share::min).orElse(share);
    }

    /**
     * The insurer's share by the rule (the cover, else the plan; the cover alone once the payer rejected a claim) of a
     * fill sold for {@code gross}, after {@code returned} units came back.
     */
    private BigDecimal ruleShareAfter(Dispense fill, UUID hospitalId, BigDecimal gross, BigDecimal returned) {
        boolean refused = claimRepository.existsByDispenseIdAndClaimStatus(fill.getId(), PharmacyClaimStatus.REJECTED);
        BigDecimal byRule = (refused ? coverShare(fill, hospitalId) : claimRuleShare(fill, hospitalId))
                .orElse(BigDecimal.ZERO);
        return byRule.subtract(InsuredFillReturns.insurerReturned(gross, byRule, returned, fill.getQuantityDispensed()));
    }

    /**
     * The insurer's share of a fill sold for {@code gross} once {@code returned} units are back: each live claim less
     * what that many returns take off it, else the rule's share less the same.
     */
    private BigDecimal insurerShareAfter(Dispense fill, UUID hospitalId, BigDecimal gross, BigDecimal returned) {
        java.util.List<com.example.hms.model.pharmacy.PharmacyClaim> live = Objects.requireNonNullElse(
                claimRepository.findByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED),
                java.util.List.of());
        if (live.isEmpty()) {
            return ruleShareAfter(fill, hospitalId, gross, returned);
        }
        BigDecimal share = BigDecimal.ZERO;
        for (com.example.hms.model.pharmacy.PharmacyClaim claim : live) {
            BigDecimal asked = Objects.requireNonNullElse(claim.getAmount(), BigDecimal.ZERO);
            share = share.add(asked.subtract(
                    InsuredFillReturns.insurerReturned(gross, asked, returned, fill.getQuantityDispensed())));
        }
        return share;
    }

    /** What the fill was sold for: the line total kept on its first payment, else its charge at today's price. */
    private Optional<BigDecimal> saleCharge(Dispense fill) {
        return insuredFillReturns != null ? insuredFillReturns.grossOf(fill)
                : DispenseCharge.of(fill, inventoryItemRepository);
    }

    /**
     * QA D5041 (r83): what the fill comes to after the patient's returns (its charge less the returned part); the
     * charge when nothing came back. Empty when unpriced.
     */
    public Optional<BigDecimal> netCharge(Dispense fill) {
        if (insuredFillReturns != null) {
            return insuredFillReturns.netCharge(fill);
        }
        return DispenseCharge.of(fill, inventoryItemRepository);
    }

    /**
     * QA D5041 (r83), review of #1482 (finding 2): what the patient gets back for the return {@code ret} of this fill:
     * what they are owed back with the returns up to and including it, less what they were owed back with the earlier
     * ones. What they are owed back is what they paid above what they owe once that many units are back (the net sale
     * less the insurer's share left, both priced on the sale). Each return gives back what it adds, so two returns
     * refunded in either order, or long after, give back the same; their sum is what the patient paid above what
     * they owe now. Zero on a cancelled fill (its payment was voided) and without the returns reader.
     */
    public BigDecimal refundDueFor(Dispense fill, UUID hospitalId,
                                   com.example.hms.model.pharmacy.StockTransaction ret) {
        if (insuredFillReturns == null || fill == null || fill.getId() == null || ret == null
                || fill.getStatus() == DispenseStatus.CANCELLED) {
            return BigDecimal.ZERO;
        }
        Optional<BigDecimal> gross = saleCharge(fill);
        if (gross.isEmpty()) {
            return BigDecimal.ZERO;
        }
        BigDecimal before = insuredFillReturns.returnedBefore(fill, ret);
        BigDecimal through = before.add(PharmacyRefundAmount.inSourceUnits(ret, fill.getCreatedAt()));
        BigDecimal paid = paidOn(fill);
        return owedBackAt(fill, hospitalId, gross.get(), paid, through)
                .subtract(owedBackAt(fill, hospitalId, gross.get(), paid, before)).max(BigDecimal.ZERO);
    }

    /** What the patient is owed back of {@code paid} once {@code returned} units of a fill sold for {@code gross} are back. */
    private BigDecimal owedBackAt(Dispense fill, UUID hospitalId, BigDecimal gross, BigDecimal paid,
                                  BigDecimal returned) {
        BigDecimal net = gross.subtract(InsuredFillReturns.returnedPart(gross, returned, fill.getQuantityDispensed()));
        BigDecimal owed = net.subtract(insurerShareAfter(fill, hospitalId, gross, returned).min(net))
                .max(BigDecimal.ZERO);
        return paid.subtract(owed).max(BigDecimal.ZERO);
    }

    /**
     * QA D5041 (r83): what the hospital holds from the patient on a fill (payments less the refunds asked for); the
     * payments alone when built by hand without the returns reader.
     */
    public BigDecimal patientHeld(Dispense fill) {
        if (insuredFillReturns != null) {
            return insuredFillReturns.heldFrom(fill);
        }
        return fill == null || fill.getId() == null ? BigDecimal.ZERO : paidOn(fill);
    }

    /** QA D5041 (r83): the returns of a fill. Optional: a unit test built by hand may omit it. */
    private InsuredFillReturns insuredFillReturns;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInsuredFillReturns(InsuredFillReturns insuredFillReturns) {
        this.insuredFillReturns = insuredFillReturns;
    }

    private static boolean isCover(DispenseBillingDeferral deferral) {
        return deferral.getKind() == DispenseBillingDeferralKind.THIRD_PARTY_COVER
                && COVER_STANDING.contains(deferral.getStatus());
    }

    private BigDecimal paidOn(Dispense fill) {
        return Objects.requireNonNullElse(paymentRepository.sumPostedForDispense(fill.getId()), BigDecimal.ZERO);
    }

    private static boolean atHospital(Dispense fill, UUID hospitalId) {
        return fill.getPharmacy() != null && fill.getPharmacy().getHospital() != null
                && hospitalId.equals(fill.getPharmacy().getHospital().getId());
    }
}
