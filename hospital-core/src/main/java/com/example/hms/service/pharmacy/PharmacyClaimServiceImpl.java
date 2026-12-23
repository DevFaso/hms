package com.example.hms.service.pharmacy;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.pharmacy.PharmacyClaimMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.PharmacyClaim;
import com.example.hms.payload.dto.pharmacy.PharmacyClaimRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyClaimResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.PharmacyClaimRepository;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * T-47 / T-49 / T-51: pharmacy claim service.
 * All writes are scoped to the caller's active hospital and emit
 * {@link AuditEventType#CLAIM_SUBMITTED} audit entries on status transitions.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PharmacyClaimServiceImpl implements PharmacyClaimService {

    private static final String AUDIT_ENTITY = "PHARMACY_CLAIM";

    private final PharmacyClaimRepository claimRepository;
    private final DispenseRepository dispenseRepository;
    private final PatientRepository patientRepository;
    private final HospitalRepository hospitalRepository;
    private final UserRepository userRepository;
    private final PharmacyClaimMapper claimMapper;
    /** QA D1613: what a dispense costs and what the patient already paid for it. */
    private final com.example.hms.repository.pharmacy.InventoryItemRepository inventoryItemRepository;
    private final com.example.hms.repository.pharmacy.PharmacyPaymentRepository paymentRepository;
    private final RoleValidator roleValidator;
    private final PharmacyServiceSupport support;

    @Override
    @Transactional
    public PharmacyClaimResponseDTO createClaim(PharmacyClaimRequestDTO dto) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        validateRequest(dto);

        // SUPER_ADMIN may have no active hospital; require one to create a claim.
        if (hospitalId == null) {
            throw new BusinessException("pharmacy.claim.hospitalRequired");
        }
        if (!hospitalId.equals(dto.getHospitalId())) {
            throw new com.example.hms.exception.FieldBusinessException("hospitalId", "pharmacy.claim.hospitalMismatch");
        }

        // QA D1613: locked, so two claims for one dispense cannot both pass the live-claim check.
        Dispense dispense = dispenseRepository.findLockedById(dto.getDispenseId())
                .orElseThrow(() -> new ResourceNotFoundException("dispense.notfound"));
        if (dispense.getPatient() == null
                || !dispense.getPatient().getId().equals(dto.getPatientId())) {
            throw new com.example.hms.exception.FieldBusinessException("patientId", "pharmacy.claim.patientMismatch");
        }
        if (dispense.getPharmacy() == null
                || dispense.getPharmacy().getHospital() == null
                || !hospitalId.equals(dispense.getPharmacy().getHospital().getId())) {
            throw new ResourceNotFoundException("dispense.notfound");
        }

        // QA D3408 (r70): the claim is the insurer share by the coverage rule, never a typed figure.
        dto.setAmount(insurerShareClaimed(dispense, dto.getAmount(), hospitalId));
        requireClaimableDispense(dispense, dto.getAmount());

        Patient patient = patientRepository.findById(dto.getPatientId())
                .orElseThrow(() -> new ResourceNotFoundException("patient.notfound", dto.getPatientId()));
        Hospital hospital = hospitalRepository.findById(hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notfound", hospitalId));

        PharmacyClaim entity = claimMapper.toEntity(dto, dispense, patient, hospital);
        // QA D1613: a claim reaches SUBMITTED, ACCEPTED or PAID only through its transitions.
        entity.setClaimStatus(PharmacyClaimStatus.DRAFT);
        // R116-P1-02: the claim names the insurer it is asked of, read here; never a value the request carries (review
        // of #1775: it is shown as the insurer, and could be a policy number, which this column does not encrypt).
        entity.setCoverageReference(fillCoverShare == null ? null
                : fillCoverShare.insurerName(dispense, hospitalId).orElse(null));
        PharmacyClaim saved = claimRepository.save(entity);
        if (insuredFillReturns != null) {
            insuredFillReturns.afterClaimCreated(saved, roleValidator.getCurrentUserId());
        }

        support.logAudit(AuditEventType.CLAIM_SUBMITTED,
                "Pharmacy claim created (" + saved.getClaimStatus() + ") amount "
                        + saved.getAmount() + " " + saved.getCurrency()
                        + " for dispense " + dispense.getId(),
                saved.getId().toString(),
                AUDIT_ENTITY);

        return forReader(saved);
    }

    @Override
    @Transactional
    public PharmacyClaimResponseDTO submitClaim(UUID id) {
        PharmacyClaim claim = loadLockedInScope(id);
        if (claim.getClaimStatus() != PharmacyClaimStatus.DRAFT) {
            throw new BusinessException("pharmacy.claim.submitDraftOnly");
        }
        User currentUser = resolveCurrentUser();
        claim.setClaimStatus(PharmacyClaimStatus.SUBMITTED);
        claim.setSubmittedAt(LocalDateTime.now());
        claim.setSubmittedByUser(currentUser);
        // Policy rule 6: a money desk that sends the claim stands behind it, from now on.
        ClaimVouching.recordVoucher(claim, currentUser.getId(), roleValidator, claim.getSubmittedAt());
        PharmacyClaim saved = claimRepository.save(claim);

        support.logAudit(AuditEventType.CLAIM_SUBMITTED,
                "Pharmacy claim submitted to payer; amount "
                        + saved.getAmount() + " " + saved.getCurrency(),
                saved.getId().toString(),
                AUDIT_ENTITY);
        return forReader(saved);
    }

    @Override
    @Transactional
    public PharmacyClaimResponseDTO markAccepted(UUID id, String notes) {
        return transition(id, PharmacyClaimStatus.ACCEPTED,
                EnumSet.of(PharmacyClaimStatus.SUBMITTED),
                notes, null, "accepted");
    }

    @Override
    @Transactional
    public PharmacyClaimResponseDTO markRejected(UUID id, String rejectionReason) {
        if (rejectionReason == null || rejectionReason.isBlank()) {
            // QA round 29 sweep (D1333 class): named, so the form marks the reason.
            throw new com.example.hms.exception.FieldBusinessException("rejectionReason",
                    "pharmacy.claim.rejectionReasonRequired");
        }
        return transition(id, PharmacyClaimStatus.REJECTED,
                EnumSet.of(PharmacyClaimStatus.SUBMITTED),
                null, rejectionReason, "rejected");
    }

    /**
     * QA D5041 (review of #1482): a money desk records that what patient returns took off a PAID claim has been
     * settled with the payer (a credit note, a deduction from the next remittance): the reconciliation stops listing
     * it as CLAIM_CREDIT_DUE. Only what is due is recorded, and only by whoever records the payer's decisions.
     */
    @Override
    @Transactional
    public PharmacyClaimResponseDTO markCreditCleared(UUID id) {
        PharmacyClaim claim = loadLockedInScope(id);
        requirePayerDecisionDesk(claim);
        requirePaymentDesk(claim);
        BigDecimal due = claim.creditDue();
        if (due.signum() <= 0) {
            throw new BusinessException("pharmacy.claim.noCreditDue");
        }
        claim.setCreditClearedAmount(claim.getReturnedAmount());
        claim.setCreditClearedAt(LocalDateTime.now(java.time.ZoneId.systemDefault()));
        claim.setCreditClearedBy(roleValidator.getCurrentUserId());
        PharmacyClaim saved = claimRepository.save(claim);
        support.logAudit(AuditEventType.PHARMACY_CLAIM_CREDIT_CLEARED,
                "Pharmacy claim credit settled with the payer: " + due + " " + saved.getCurrency(),
                saved.getId().toString(),
                AUDIT_ENTITY);
        return forReader(saved);
    }

    @Override
    @Transactional
    public PharmacyClaimResponseDTO markPaid(UUID id, String notes) {
        return transition(id, PharmacyClaimStatus.PAID,
                EnumSet.of(PharmacyClaimStatus.ACCEPTED),
                notes, null, "paid");
    }

    private PharmacyClaimResponseDTO transition(UUID id,
                                                PharmacyClaimStatus target,
                                                Set<PharmacyClaimStatus> allowedFrom,
                                                String notes,
                                                String rejectionReason,
                                                String verb) {
        PharmacyClaim claim = loadLockedInScope(id);
        requirePayerDecisionDesk(claim);
        if (target == PharmacyClaimStatus.PAID) {
            requirePaymentDesk(claim);
        }
        // QA D2925 (r66): a claim left ACCEPTED with nobody of a money desk behind it (the pharmacy recorded the
        // acceptance itself, before that was refused) is confirmed by a money desk, once: the voucher is written
        // and the claim covers its fill. A claim somebody already stands behind is not accepted twice.
        boolean confirmsUnvouched = target == PharmacyClaimStatus.ACCEPTED
                && claim.getClaimStatus() == PharmacyClaimStatus.ACCEPTED && claim.getVouchedBy() == null;
        if (!allowedFrom.contains(claim.getClaimStatus()) && !confirmsUnvouched) {
            // QA D1000: both statuses read in the caller's language.
            throw new BusinessException("pharmacy.claim.transitionRefused",
                    com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.status." + target.name()),
                    com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.status." + claim.getClaimStatus().name()));
        }
        claim.setClaimStatus(target);
        // Policy rule 6 (review round 2 of #1244): a money desk that records the payer's acceptance or payment
        // stands behind the claim, recorded now, each slot once (ClaimVouching): a later decision erases nobody.
        if (target != PharmacyClaimStatus.REJECTED) {
            ClaimVouching.recordVoucher(claim, roleValidator.getCurrentUserId(), roleValidator,
                    LocalDateTime.now(java.time.ZoneId.systemDefault()));
        }
        if (notes != null && !notes.isBlank()) {
            claim.setNotes(notes);
        }
        if (rejectionReason != null) {
            claim.setRejectionReason(rejectionReason);
        }
        PharmacyClaim saved = claimRepository.save(claim);

        if (confirmsUnvouched) {
            support.logAudit(AuditEventType.CLAIM_SUBMITTED,
                    "Pharmacy claim acceptance confirmed by a money desk",
                    saved.getId().toString(),
                    AUDIT_ENTITY);
        } else {
            support.logAudit(AuditEventType.CLAIM_SUBMITTED,
                    "Pharmacy claim " + verb + " (status=" + target + ")",
                    saved.getId().toString(),
                    AUDIT_ENTITY);
        }
        return forReader(saved);
    }

    /**
     * QA D2925 (r66): the payer's decision on a claim (accepted, rejected, paid) is recorded by a money desk or a
     * hospital admin of the claim's own hospital, on their assignment there: never by the pharmacy that sent the
     * claim, and never on a role held at another hospital. Asked after the scope check, so a claim of another
     * hospital still answers as a missing one.
     */
    private void requirePayerDecisionDesk(PharmacyClaim claim) {
        UUID claimHospitalId = claim.getHospital() != null ? claim.getHospital().getId() : null;
        if (!roleValidator.canRecordPayerDecision(roleValidator.getCurrentUserId(), claimHospitalId)) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException(
                    com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.payerDecisionDeskOnly"));
        }
    }

    /**
     * Owner's decision of 2026-11-26: the insurer's payment (a claim PAID, a credit settled with the payer) is
     * recorded by the hospital admin or the accountant of the claim's own hospital, never by a billing role.
     */
    private void requirePaymentDesk(PharmacyClaim claim) {
        UUID claimHospitalId = claim.getHospital() != null ? claim.getHospital().getId() : null;
        if (claimHospitalId == null
                || !roleValidator.canSettleInsurerClaims(roleValidator.getCurrentUserId(), claimHospitalId)) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException(
                    com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.paymentDeskOnly"));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public PharmacyClaimResponseDTO getClaim(UUID id) {
        PharmacyClaim claim = loadInScope(id);
        PharmacyClaimResponseDTO dto = forReader(claim);
        // QA D5041 (r83): what patient returns took off it, each with its reason.
        if (dto != null && adjustmentRepository != null) {
            dto.setAdjustments(adjustmentRepository.findByClaimIdOrderByCreatedAtAsc(claim.getId()).stream()
                    .map(a -> com.example.hms.payload.dto.pharmacy.PharmacyClaimAdjustmentDTO.builder()
                            .id(a.getId())
                            .returnTransactionId(a.getReturnTransactionId())
                            .amount(a.getAmount())
                            .claimStatus(a.getClaimStatus() != null ? a.getClaimStatus().name() : null)
                            .reason(a.getReason())
                            .createdAt(a.getCreatedAt())
                            .build())
                    .toList());
        }
        return dto;
    }

    /** QA D5041 (r83): a claim's adjustments. Optional: a unit test built by hand may omit it. */
    private com.example.hms.repository.pharmacy.PharmacyClaimAdjustmentRepository adjustmentRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAdjustmentRepository(com.example.hms.repository.pharmacy.PharmacyClaimAdjustmentRepository repository) {
        this.adjustmentRepository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PharmacyClaimResponseDTO> listByHospital(Pageable pageable) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            // SUPER_ADMIN unscoped read — return claims across hospitals.
            return claimRepository.findAll(pageable).map(claimMapper::toResponseDTO);
        }
        boolean desk = recordsPayerDecisionsAt(hospitalId);
        boolean payments = recordsPaymentsAt(hospitalId);
        return claimRepository.findByHospitalId(hospitalId, pageable).map(claim -> forReader(claim, desk, payments));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PharmacyClaimResponseDTO> listByDispense(UUID dispenseId, Pageable pageable) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            return claimRepository.findByDispenseId(dispenseId, pageable).map(claimMapper::toResponseDTO);
        }
        boolean desk = recordsPayerDecisionsAt(hospitalId);
        boolean payments = recordsPaymentsAt(hospitalId);
        return claimRepository.findByDispenseIdAndHospitalId(dispenseId, hospitalId, pageable)
                .map(claim -> forReader(claim, desk, payments));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PharmacyClaimResponseDTO> listByPatient(UUID patientId, Pageable pageable) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            return claimRepository.findByPatientId(patientId, pageable).map(claimMapper::toResponseDTO);
        }
        boolean desk = recordsPayerDecisionsAt(hospitalId);
        boolean payments = recordsPaymentsAt(hospitalId);
        return claimRepository.findByPatientIdAndHospitalId(patientId, hospitalId, pageable)
                .map(claim -> forReader(claim, desk, payments));
    }

    /**
     * Patient self-service read path: does NOT call {@link RoleValidator#requireActiveHospitalId()}
     * because a patient caller has no staff hospital assignment. The caller (patient portal
     * controller) is responsible for verifying that {@code patientId} is the authenticated
     * patient's own ID before invoking this method.
     */
    @Override
    @Transactional(readOnly = true)
    public Page<PharmacyClaimResponseDTO> listByPatientForSelf(UUID patientId, Pageable pageable) {
        return claimRepository.findByPatientId(patientId, pageable).map(claimMapper::toResponseDTO)
                .map(com.example.hms.service.support.PatientSafeView::pharmacyClaim);
    }

    /** QA D2925 (r66): whether the caller records the payer's answers at {@code hospitalId}; asked once per list. */
    private boolean recordsPayerDecisionsAt(UUID hospitalId) {
        return hospitalId != null && roleValidator.canRecordPayerDecision(roleValidator.getCurrentUserId(), hospitalId);
    }

    /** The claim as its staff reader sees it: with whether they may record the payer's answer to it. */
    private PharmacyClaimResponseDTO forReader(PharmacyClaim claim) {
        UUID hospitalId = claim.getHospital() != null ? claim.getHospital().getId() : null;
        return forReader(claim, recordsPayerDecisionsAt(hospitalId), recordsPaymentsAt(hospitalId));
    }

    /** Whether the caller records the insurer's payment at {@code hospitalId}: hospital admin or accountant there. */
    private boolean recordsPaymentsAt(UUID hospitalId) {
        return hospitalId != null && roleValidator.canSettleInsurerClaims(roleValidator.getCurrentUserId(), hospitalId);
    }

    private PharmacyClaimResponseDTO forReader(PharmacyClaim claim, boolean desk, boolean payments) {
        PharmacyClaimResponseDTO dto = claimMapper.toResponseDTO(claim);
        if (dto != null) {
            dto.setCanRecordPayerDecision(desk);
            dto.setCanRecordPayment(payments);
        }
        return dto;
    }

    /**
     * Review of #1482: a claim about to be written, read under its fill's row lock, the lock a return, a cancel and
     * a new claim of that fill take first. The claim is read after the lock, so a return that committed meanwhile
     * (its returned amount, its adjustment) is the row this write starts from, never overwritten by a stale copy;
     * the claim's version catches any writer that skipped the lock.
     */
    private PharmacyClaim loadLockedInScope(UUID id) {
        claimRepository.findDispenseIdById(id).ifPresent(dispenseRepository::findLockedById);
        return loadInScope(id);
    }

    /**
     * Review of #1482 (finding 4): what the fill was sold for: the line total kept on its first payment, else its
     * charge at today's list price; the claim is priced on the sale, not on a price changed since.
     */
    private java.util.Optional<BigDecimal> saleChargeOf(Dispense dispense) {
        return insuredFillReturns != null ? insuredFillReturns.grossOf(dispense)
                : DispenseCharge.of(dispense, inventoryItemRepository);
    }

    private PharmacyClaim loadInScope(UUID id) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        PharmacyClaim claim = claimRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("pharmacy.claim.notfound"));
        // SUPER_ADMIN without an active hospital may read across hospitals; otherwise enforce tenant scope.
        if (hospitalId != null
                && (claim.getHospital() == null || !hospitalId.equals(claim.getHospital().getId()))) {
            throw new ResourceNotFoundException("pharmacy.claim.notfound");
        }
        return claim;
    }

    private User resolveCurrentUser() {
        UUID uid = roleValidator.getCurrentUserId();
        if (uid == null) {
            throw new BusinessException("pharmacy.currentUserUnknown");
        }
        return userRepository.findById(uid)
                .orElseThrow(() -> new ResourceNotFoundException("user.current.notfound"));
    }

    private void validateRequest(PharmacyClaimRequestDTO dto) {
        if (dto == null) {
            throw new BusinessException("pharmacy.claim.requestRequired");
        }
        // QA D3408: an amount may be left out (the server takes the insurer share); one given must be positive.
        if (dto.getAmount() != null && dto.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new com.example.hms.exception.FieldBusinessException("amount", "pharmacy.claim.amountPositive");
        }
        // QA D1613: a new claim is a draft; a status sent with it used to be stored as is,
        // so a claim could be created already ACCEPTED or PAID.
        if (dto.getClaimStatus() != null && dto.getClaimStatus() != PharmacyClaimStatus.DRAFT) {
            throw new com.example.hms.exception.FieldBusinessException("claimStatus", "pharmacy.claim.startsAsDraft");
        }
    }

    /**
     * QA D3408 (r70): what a claim asks the insurer for. The share recorded on the third-party cover the fill left
     * on, else the share of the patient coverage at this hospital today ({@link FillCoverShare}), at most what the
     * patient did not pay. A typed amount that differs is refused, naming the share. Only a coverage with no plan
     * (free-text) leaves the amount to the person, as before.
     */
    private BigDecimal insurerShareClaimed(Dispense dispense, BigDecimal typed, UUID hospitalId) {
        java.util.Optional<BigDecimal> share = insurerShareOf(dispense, hospitalId);
        if (share.isPresent() && share.get().signum() <= 0) {
            // Review of #1284: a plan applies and pays nothing of this fill (0 %, ceiling used, lapsed that day):
            // there is nothing to claim, never a typed figure instead.
            throw new com.example.hms.exception.FieldBusinessException("amount", "pharmacy.claim.planPaysNothing");
        }
        if (share.isEmpty()) {
            if (typed == null) {
                throw new com.example.hms.exception.FieldBusinessException("amount", "pharmacy.claim.amountPositive");
            }
            return typed;
        }
        BigDecimal paid = java.util.Objects.requireNonNullElse(
                paymentRepository.sumPostedForDispense(dispense.getId()), BigDecimal.ZERO);
        BigDecimal billable = saleChargeOf(dispense)
                .map(charge -> charge.subtract(paid).max(BigDecimal.ZERO))
                .orElse(share.get());
        BigDecimal insurer = share.get().min(billable);
        // QA D5041 (r83): units the patient already returned are not asked of the payer. The claim keeps the share of
        // the sale and the returns are counted on it when it is made (InsuredFillReturns.afterClaimCreated); what the
        // screen shows, and a typed amount must match, is what is left.
        BigDecimal left = insuredFillReturns == null ? insurer
                : insurer.subtract(insuredFillReturns.insurerReturnedOf(dispense, insurer));
        if (insurer.signum() > 0 && left.signum() <= 0) {
            // Review of #1482: nothing was paid at the checkout for these units; the patient brought them back.
            throw new com.example.hms.exception.FieldBusinessException("dispenseId", "pharmacy.claim.everythingReturned");
        }
        if (typed != null && typed.compareTo(left) != 0) {
            throw new com.example.hms.exception.FieldBusinessException("amount", "pharmacy.claim.amountIsInsurerShare",
                    left);
        }
        return insurer.signum() > 0 ? insurer : typed;
    }

    /**
     * The insurer share by the cover the fill left on, else by the patient coverage; empty when neither. QA D4753
     * (r82): the rule lives in {@link FillCoverShare#claimRuleShare}, which the checkout reads too.
     */
    private java.util.Optional<BigDecimal> insurerShareOf(Dispense dispense, UUID hospitalId) {
        return fillCoverShare == null ? java.util.Optional.empty() : fillCoverShare.claimRuleShare(dispense, hospitalId);
    }

    /** QA D5041 (r83): what returns take off a claim. Optional: a unit test built by hand may omit it. */
    private InsuredFillReturns insuredFillReturns;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInsuredFillReturns(InsuredFillReturns insuredFillReturns) {
        this.insuredFillReturns = insuredFillReturns;
    }

    /** QA D3408: the insurer share of a fill. A required setter; a unit test built by hand may omit it. */
    private FillCoverShare fillCoverShare;

    @org.springframework.beans.factory.annotation.Autowired
    void setFillCoverShare(FillCoverShare fillCoverShare) {
        this.fillCoverShare = fillCoverShare;
    }

    /**
     * QA D1613 (round 44): a claim asks the payer for part of what a dispense
     * costs, so it is bounded by it. A 999 999 F CFA claim was accepted for a
     * 150 F CFA dispense, and one dispense carried two payable claims.
     *
     * <ul>
     *   <li>a cancelled dispense has nothing to claim;</li>
     *   <li>an unpriced one has no billable amount to bound the claim;</li>
     *   <li>the claim is at most the charge less what the patient already paid at the checkout;</li>
     *   <li>one live claim per dispense: a new one replaces only a REJECTED claim.</li>
     * </ul>
     * The caller holds the dispense lock, so two concurrent creates are serialised.
     */
    private void requireClaimableDispense(Dispense dispense, BigDecimal amount) {
        if (dispense.getStatus() == com.example.hms.enums.DispenseStatus.CANCELLED) {
            throw new com.example.hms.exception.FieldBusinessException("dispenseId", "pharmacy.claim.dispenseCancelled");
        }
        if (claimRepository.existsByDispenseIdAndClaimStatusNot(dispense.getId(), PharmacyClaimStatus.REJECTED)) {
            throw new com.example.hms.exception.FieldBusinessException("dispenseId", "pharmacy.claim.liveClaimExists");
        }
        BigDecimal charge = saleChargeOf(dispense)
                .orElseThrow(() -> new com.example.hms.exception.FieldBusinessException("dispenseId",
                        "pharmacy.claim.noPrice"));
        BigDecimal paid = java.util.Objects.requireNonNullElse(
                paymentRepository.sumPostedForDispense(dispense.getId()), BigDecimal.ZERO);
        BigDecimal billable = charge.subtract(paid).max(BigDecimal.ZERO);
        if (billable.signum() == 0) {
            throw new com.example.hms.exception.FieldBusinessException("dispenseId", "pharmacy.claim.nothingBillable");
        }
        if (amount.compareTo(billable) > 0) {
            throw new com.example.hms.exception.FieldBusinessException("amount", "pharmacy.claim.amountAboveBillable",
                    billable);
        }
    }
}
