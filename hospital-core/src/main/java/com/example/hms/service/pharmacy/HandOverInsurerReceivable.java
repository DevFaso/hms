package com.example.hms.service.pharmacy;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.PharmacyClaim;
import com.example.hms.repository.pharmacy.PharmacyClaimRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * QA R97-15: what the insurer owes for a fill that leaves the counter on the plan's share.
 *
 * <p>An insured patient who has paid their share takes the medicine; the share the plan's rules put on the insurer
 * is a receivable. Left to a button, that receivable existed nowhere until somebody pressed it: the plan's annual
 * ceiling did not count the fill, and the day's reconciliation recomputed the share from today's coverage and
 * claims. So, in the hand-over's own transaction:
 * <ul>
 *   <li>the share is recorded on the fill ({@code insurer_share_at_handover}, V651), the figure the reconciliation
 *       and the « still due » balance read from then on: a closed day does not move when the claim is refused or the
 *       coverage is edited later;</li>
 *   <li>the claim for it is created as a DRAFT, unless the fill already has a live claim (one claim per fill, as
 *       {@code PharmacyClaimServiceImpl} holds for the button). A draft is never sent by itself: a money desk
 *       submits it, and it covers nothing at the counter ({@link FillClaimCover}).</li>
 * </ul>
 * Never refuses: a hand-over is not undone because its claim could not be drafted (nothing left to bill once the
 * patient's payments are counted). Called once per fill, after the conditional hand-over update succeeded; a replay
 * of the hand-over never reaches it, and the dispense lock serialises it with the button.
 */
@Component
@RequiredArgsConstructor
public class HandOverInsurerReceivable {

    private static final String AUDIT_ENTITY = "PHARMACY_CLAIM";

    private final PharmacyClaimRepository claimRepository;
    private final PharmacyServiceSupport support;

    /**
     * Records {@code planShare} on {@code fill} and drafts the claim for it. {@code charge} and {@code paid} are the
     * counter's figures at hand-over; the claim asks for the plan's share, at most what the patient did not pay.
     */
    public void record(Dispense fill, BigDecimal charge, BigDecimal paid, BigDecimal planShare, UUID actorId) {
        if (fill == null || fill.getId() == null || planShare == null || planShare.signum() <= 0
                || charge == null) {
            return;
        }
        fill.setInsurerShareAtHandOver(planShare);
        if (claimRepository.existsByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED)) {
            return;
        }
        BigDecimal billable = charge.subtract(paid != null ? paid : BigDecimal.ZERO);
        BigDecimal amount = planShare.min(billable);
        if (amount.signum() <= 0 || fill.getPatient() == null || fill.getPharmacy() == null
                || fill.getPharmacy().getHospital() == null) {
            return;
        }
        PharmacyClaim saved = claimRepository.save(PharmacyClaim.builder()
                .dispense(fill)
                .patient(fill.getPatient())
                .hospital(fill.getPharmacy().getHospital())
                .coverageReference(fillCoverShare == null ? null
                        : fillCoverShare.insurerNameAtHandOver(fill, fill.getPharmacy().getHospital().getId()).orElse(null))
                .claimStatus(PharmacyClaimStatus.DRAFT)
                .amount(amount)
                .currency("XOF")
                .build());
        if (insuredFillReturns != null) {
            insuredFillReturns.afterClaimCreated(saved, actorId);
        }
        support.logAudit(AuditEventType.CLAIM_SUBMITTED,
                "Pharmacy claim created (" + saved.getClaimStatus() + ") amount "
                        + saved.getAmount() + " " + saved.getCurrency()
                        + " for dispense " + fill.getId(),
                saved.getId() != null ? saved.getId().toString() : null,
                AUDIT_ENTITY);
    }

    /** R116-P1-02: who the claim is asked of. Optional: a unit test built by hand may omit it. */
    private FillCoverShare fillCoverShare;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setFillCoverShare(FillCoverShare fillCoverShare) {
        this.fillCoverShare = fillCoverShare;
    }

    /** QA D5041 (r83): what returns take off a claim. Optional: a unit test built by hand may omit it. */
    private InsuredFillReturns insuredFillReturns;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInsuredFillReturns(InsuredFillReturns insuredFillReturns) {
        this.insuredFillReturns = insuredFillReturns;
    }
}
