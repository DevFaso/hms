package com.example.hms.service.pharmacy;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.MobileMoneyOperator;
import com.example.hms.enums.PharmacyPaymentMethod;
import com.example.hms.enums.PharmacyRefundStatus;
import com.example.hms.enums.PharmacySaleStatus;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.RequiredFields;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.PharmacyRefund;
import com.example.hms.model.pharmacy.PharmacySale;
import com.example.hms.model.pharmacy.SaleLine;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.pharmacy.PharmacyRefundDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyRefundPayRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyRefundReasonRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyRefundRequestDTO;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.repository.pharmacy.PharmacyRefundRepository;
import com.example.hms.repository.pharmacy.PharmacySaleRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.payment.MobileMoneyOperators;
import com.example.hms.service.payment.PaymentReferenceRegistry;
import com.example.hms.service.payment.TillPaymentMethods;
import com.example.hms.utility.CardNumbers;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.hms.service.billing.RefundPolicy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;

/**
 * QA D2676 (r65, V311; billing-money plan PR 13): money given back for a patient return, under the same two-person
 * rule as an invoice refund (owner decision D-3).
 *
 * <p><b>What it pays for.</b> A refund names the RETURN stock movement that put the medication back, and that movement
 * names the counter sale or the dispense it returns. The amount is the server's ({@link PharmacyRefundAmount}): the
 * returned quantity at the sale line's price, or the returned share of what the patient paid for a dispense (review of
 * #1239: never today's list price), bounded by what the patient paid on that sale or dispense less its other live
 * refunds. One live refund per return movement.
 *
 * <p><b>Never twice.</b> Review of #1239: a fill with a live refund cannot be cancelled (its cancel voids the whole
 * payment, {@link PharmacyPaymentVoider}), and the payout re-reads the source under its row lock: the payment must
 * still be counted and still hold the amount.
 *
 * <p><b>Vente ferme.</b> Owner decision 2026-12-05: a sale of medicine is final. A refund gives a listed reason
 * ({@code MedicineRefundReason}) that the hospital allows ({@link RefundPolicy}); any other request is refused.
 *
 * <p><b>Steps.</b> REQUESTED (a pharmacist, a hospital admin, an accountant or a cashier, with a listed reason),
 * APPROVED or REJECTED by ANOTHER person, a pharmacist or a hospital admin, and only a hospital admin above the
 * hospital's threshold (no self-approval; the V311 CHECK holds it in the database too),
 * PAID when handed to the patient (money out on {@code paid_at}, out of the payer's PHARMACY cash session: QA
 * D2950), or CANCELLED before payment. A sale whose live refunds reach its total becomes REFUNDED (the status had no
 * path before, plan finding 8).
 *
 * <p><b>Who and where.</b> The roles are checked on the assignment at the acting hospital before any lookup; every
 * row is read by its hospital, and another hospital's answers as a missing one. A support session impersonating a
 * user never moves money. No card data: reason and reference are refused when they hold a card number.
 */
@Service
@RequiredArgsConstructor
public class PharmacyRefundService {

    static final String NOT_FOUND = "pharmacy.refund.notFound";
    private static final String FIELD_REASON = "reason";
    private static final String FIELD_RETURN = "returnTransactionId";
    private static final String FIELD_REASON_CODE = "reasonCode";
    private static final String APPROVERS_ONLY = "pharmacy.refund.approversOnly";
    private static final String REQUESTERS_ONLY = "pharmacy.refund.requestersOnly";
    private static final String FIELD_REFERENCE = "reference";
    private static final String FIELD_METHOD = "method";
    private static final String AUDIT_ENTITY = "PHARMACY_REFUND";
    private static final int TEXT_MAX = 500;
    private static final int REFERENCE_MAX = 120;

    /** Asked, approved or paid: they hold part of what a sale or a dispense can give back. */
    static final Set<PharmacyRefundStatus> LIVE = EnumSet.of(PharmacyRefundStatus.REQUESTED,
            PharmacyRefundStatus.APPROVED, PharmacyRefundStatus.PAID);
    static final Set<PharmacyRefundStatus> CANCELLABLE_STATUSES = EnumSet.of(PharmacyRefundStatus.REQUESTED,
            PharmacyRefundStatus.APPROVED);

    private final PharmacyRefundRepository refundRepository;
    private final StockTransactionRepository stockTransactionRepository;
    private final PharmacySaleRepository saleRepository;
    private final DispenseRepository dispenseRepository;
    private final PharmacyPaymentRepository paymentRepository;
    private final UserRepository userRepository;
    private final PaymentReferenceRegistry referenceRegistry;
    private final RoleValidator roleValidator;
    private final PharmacyServiceSupport support;
    private final com.example.hms.service.AuditEventLogService auditEventLogService;
    private final Clock clock;

    record Actor(UUID userId, UUID hospitalId) {
    }

    /** What the return gives back ({@code amount}, before the bound) and from what it was paid. */
    private record Source(UUID saleId, UUID dispenseId, BigDecimal amount, BigDecimal paid,
                          PharmacyPaymentMethod paidBy) {
    }

    /**
     * QA r117: what the refund of this return would be asked for, so the desk reads the amount before it asks:
     * the figure {@link #request} would store, by the same reads; zero when nothing paid is left to give back.
     * The sale or the fill is locked as {@link #request} locks it, for the time of the read.
     */
    @Transactional
    public BigDecimal proposedFor(UUID returnTransactionId) {
        // A read: no money moves, so a support session reading as the user is not refused as a money write.
        Actor actor = actorHolding(roleValidator::canRequestPharmacyRefund, REQUESTERS_ONLY);
        StockTransaction ret = returnTransactionId == null ? null
                : stockTransactionRepository.findById(returnTransactionId)
                        .filter(t -> t.getTransactionType() == StockTransactionType.RETURN)
                        .filter(t -> inHospital(t.getInventoryItem(), actor.hospitalId()))
                        .orElse(null);
        if (ret == null) {
            throw new ResourceNotFoundException("pharmacy.refund.returnNotFound");
        }
        if (ret.getReferenceId() == null || refundRepository.existsByReturnTransactionIdAndStatusIn(ret.getId(), LIVE)) {
            return BigDecimal.ZERO;
        }
        return dueFrom(sourceOf(ret, actor.hospitalId()));
    }

    /** What the return gives back, within what was paid on its sale or fill and is not refunded yet; never negative. */
    private BigDecimal dueFrom(Source source) {
        BigDecimal already = source.saleId() != null
                ? refundRepository.sumForSale(source.saleId(), LIVE)
                : refundRepository.sumForDispense(source.dispenseId(), LIVE);
        BigDecimal refundable = source.paid().subtract(nz(already)).max(BigDecimal.ZERO);
        return source.amount().min(refundable).max(BigDecimal.ZERO);
    }

    // ───────────────────────────── writes ─────────────────────────────

    /** Asks for the money of a patient return to be given back (REQUESTED). */
    @Transactional
    public PharmacyRefundDTO request(PharmacyRefundRequestDTO body) {
        Actor actor = requireActor(roleValidator::canRequestPharmacyRefund, REQUESTERS_ONLY);
        PharmacyRefundRequestDTO request = body != null ? body : new PharmacyRefundRequestDTO();
        String reason = trimToNull(request.getReason());
        RequiredFields.check()
                .require(request.getReturnTransactionId() != null, FIELD_RETURN,
                        "pharmacy.refund.returnRequired")
                .require(request.getReasonCode() != null, FIELD_REASON_CODE, "pharmacy.refund.reasonCodeRequired")
                .require(reason != null, FIELD_REASON, "billing.refund.reasonRequired")
                .orThrow();
        requireText(reason, FIELD_REASON);
        // Owner decision 2026-12-05: a sale of medicine is final. It is refunded only for a reason the hospital
        // allows; nothing is read or locked for a reason it does not.
        requireAllowedReason(request.getReasonCode(), actor.hospitalId());

        StockTransaction ret = stockTransactionRepository.findById(request.getReturnTransactionId())
                .filter(t -> t.getTransactionType() == StockTransactionType.RETURN)
                .filter(t -> inHospital(t.getInventoryItem(), actor.hospitalId()))
                .orElseThrow(() -> new ResourceNotFoundException("pharmacy.refund.returnNotFound"));
        if (ret.getReferenceId() == null) {
            throw new FieldBusinessException(FIELD_RETURN, "pharmacy.refund.returnUnreferenced");
        }
        // The sale or the dispense row locked: two refunds of it are counted in turn.
        Source source = sourceOf(ret, actor.hospitalId());
        if (refundRepository.existsByReturnTransactionIdAndStatusIn(ret.getId(), LIVE)) {
            throw new ConflictException(MessageUtil.resolve("pharmacy.refund.alreadyRequested"));
        }
        BigDecimal amount = dueFrom(source);
        if (amount.signum() <= 0) {
            throw new FieldBusinessException(FIELD_RETURN, "pharmacy.refund.nothingPaid");
        }

        PharmacyPaymentMethod method = refundMethod(request, source);
        TillPaymentMethods.requireReceivedAtTill(method, FIELD_METHOD);
        MobileMoneyOperator operator = method == PharmacyPaymentMethod.MOBILE_MONEY
                ? request.getMobileMoneyOperator() : null;
        String reference = trimToNull(request.getReference());
        if (reference != null) {
            requireReference(reference);
            if (method != PharmacyPaymentMethod.CASH) {
                referenceRegistry.requireUnused(actor.hospitalId(), reference, FIELD_REFERENCE);
            }
        }

        PharmacyRefund refund = refundRepository.save(PharmacyRefund.builder()
                .hospitalId(actor.hospitalId())
                .pharmacyId(ret.getInventoryItem().getPharmacy().getId())
                .returnTransactionId(ret.getId())
                .saleId(source.saleId())
                .dispenseId(source.dispenseId())
                .quantity(ret.getQuantity())
                .amount(amount)
                .method(method)
                .mobileMoneyOperator(operator)
                .reference(reference)
                .reason(reason)
                .reasonCode(request.getReasonCode())
                .status(PharmacyRefundStatus.REQUESTED)
                .requestedBy(actor.userId())
                .requestedAt(now())
                .build());
        audit(AuditEventType.PHARMACY_REFUND_REQUESTED, "Pharmacy refund requested", refund);
        return toDto(refund, actor);
    }

    /**
     * Another person approves a requested refund (owner decision D-3): a pharmacist or a hospital admin (owner
     * decision 2026-12-05), and only a hospital admin above the hospital's threshold.
     */
    @Transactional
    public PharmacyRefundDTO approve(UUID refundId) {
        Actor actor = requireActor(roleValidator::canApprovePharmacyRefund, APPROVERS_ONLY);
        PharmacyRefund refund = lock(refundId, actor);
        requireDecidable(refund, actor);
        RefundPolicy.requireTier(refundPolicy, roleValidator, actor.userId(), actor.hospitalId(), refund.getAmount());
        refund.setStatus(PharmacyRefundStatus.APPROVED);
        refund.setDecidedBy(actor.userId());
        refund.setDecidedAt(now());
        audit(AuditEventType.PHARMACY_REFUND_APPROVED, "Pharmacy refund approved", refund);
        return toDto(refund, actor);
    }

    /** Another pharmacist or hospital admin rejects a requested refund, with the reason. */
    @Transactional
    public PharmacyRefundDTO reject(UUID refundId, PharmacyRefundReasonRequestDTO body) {
        Actor actor = requireActor(roleValidator::canApprovePharmacyRefund, APPROVERS_ONLY);
        PharmacyRefund refund = lock(refundId, actor);
        requireDecidable(refund, actor);
        // Reject follows the same approval tier as approve: above the threshold only a hospital administrator decides.
        RefundPolicy.requireTier(refundPolicy, roleValidator, actor.userId(), actor.hospitalId(), refund.getAmount());
        String reason = trimToNull(body != null ? body.getReason() : null);
        RequiredFields.check().require(reason != null, FIELD_REASON, "billing.refund.rejectReasonRequired").orThrow();
        requireText(reason, FIELD_REASON);
        refund.setStatus(PharmacyRefundStatus.REJECTED);
        refund.setDecidedBy(actor.userId());
        refund.setDecidedAt(now());
        refund.setDecisionReason(reason);
        audit(AuditEventType.PHARMACY_REFUND_REJECTED, "Pharmacy refund rejected", refund);
        return toDto(refund, actor);
    }

    /**
     * The approved refund is handed to the patient: money out of the till now. A mobile-money payout needs its
     * operator and reference, recorded once across every till. A sale whose paid refunds reach its total is REFUNDED.
     */
    @Transactional
    public PharmacyRefundDTO pay(UUID refundId, PharmacyRefundPayRequestDTO body) {
        Actor actor = requireActor(roleValidator::canPayPharmacyRefund, "pharmacy.refund.payersOnly");
        PharmacyRefund refund = lock(refundId, actor);
        if (refund.getStatus() == PharmacyRefundStatus.PAID) {
            return toDto(refund, actor);
        }
        if (refund.getStatus() != PharmacyRefundStatus.APPROVED) {
            throw new ConflictException(MessageUtil.resolve("billing.refund.notApproved"));
        }
        requireSourceStillPaid(refund);
        recordHandover(refund, body, actor);
        // QA D2950 (r66): the money leaves the payer's PHARMACY till today, as a counter sale enters it; a closed
        // till refuses the payout and nothing is written.
        // QA D3410 (r70): from a PHARMACY till the payer holds open today, and never below its cash.
        refund.setCashSessionId(stampPharmacyTill(actor.hospitalId(), actor.userId(), refund));
        refund.setStatus(PharmacyRefundStatus.PAID);
        refund.setPaidBy(actor.userId());
        refund.setPaidAt(now());
        refundRepository.save(refund);
        markSaleRefundedWhenFullyPaid(refund);
        audit(AuditEventType.PHARMACY_REFUND_PAID, "Pharmacy refund paid out", refund);
        return toDto(refund, actor);
    }

    /**
     * QA D2950 (r66, V352): a pharmacy refund paid out is money out of the payer's PHARMACY cash session, so the
     * till's expected cash and the pharmacy reconciliation agree. {@code CashSessionStampGuardTest} keeps the payout
     * on it.
     */
    private com.example.hms.service.billing.cash.CashSessionService cashSessions;

    /**
     * Owner decision 2026-12-05: the hospital's refund settings (the listed reasons, the approval threshold).
     * Setter-injected so the hand-built instances of the unit tests keep working; without it the defaults apply,
     * never no rule.
     */
    private RefundPolicy refundPolicy;

    @org.springframework.beans.factory.annotation.Autowired
    void setRefundPolicy(RefundPolicy refundPolicy) {
        this.refundPolicy = refundPolicy;
    }

    /** The reason must be one the hospital allows; the default list when the hospital never chose. */
    private void requireAllowedReason(com.example.hms.enums.MedicineRefundReason reason, UUID hospitalId) {
        java.util.Set<com.example.hms.enums.MedicineRefundReason> allowed = refundPolicy != null
                ? refundPolicy.of(hospitalId).medicineReasons()
                : RefundPolicy.Settings.DEFAULTS.medicineReasons();
        if (!allowed.contains(reason)) {
            throw new FieldBusinessException(FIELD_REASON_CODE, "pharmacy.refund.reasonNotAllowed");
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCashSessionService(com.example.hms.service.billing.cash.CashSessionService service) {
        this.cashSessions = service;
    }

    /**
     * QA D5041 (r83): what a return of an insured fill gives back to the patient: what this return adds to what
     * they paid above what they owe ({@link FillCoverShare#refundDueFor}). Optional: a hand-built test instance may
     * omit it and refunds the returned share of what was paid, as before.
     */
    private FillCoverShare fillCoverShare;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setFillCoverShare(FillCoverShare fillCoverShare) {
        this.fillCoverShare = fillCoverShare;
    }

    private UUID stampPharmacyTill(UUID hospitalId, UUID payerId, PharmacyRefund refund) {
        if (cashSessions == null) {
            return null;
        }
        String method = refund.getMethod() != null ? refund.getMethod().name() : null;
        return cashSessions.stampPayout(com.example.hms.enums.CashTill.PHARMACY, hospitalId, payerId, method,
                refund.getAmount());
    }

    /**
     * Review of #1239 (money back twice): between the approval and the payout the fill may have been cancelled and
     * its payment voided, which already owes the patient the whole amount. The source row is locked (the lock a
     * cancel and a refund request take) and re-read: the payment must still be counted, and what it still holds
     * after the refunds already paid out must cover this one. Otherwise the payout is refused (409) and the refund
     * stays APPROVED, to be cancelled.
     */
    private void requireSourceStillPaid(PharmacyRefund refund) {
        BigDecimal held;
        if (refund.getDispenseId() != null) {
            Dispense dispense = dispenseRepository.findLockedById(refund.getDispenseId()).orElse(null);
            BigDecimal posted = dispense == null || dispense.getStatus() == DispenseStatus.CANCELLED
                    ? BigDecimal.ZERO : nz(paymentRepository.sumPostedForDispense(refund.getDispenseId()));
            held = posted.subtract(nz(refundRepository.sumForDispense(refund.getDispenseId(),
                    EnumSet.of(PharmacyRefundStatus.PAID))));
        } else {
            PharmacySale sale = saleRepository.findLockedById(refund.getSaleId()).orElse(null);
            BigDecimal total = sale == null || !STILL_SOLD.contains(sale.getStatus())
                    ? BigDecimal.ZERO : nz(sale.getTotalAmount());
            held = total.subtract(nz(refundRepository.sumForSale(refund.getSaleId(),
                    EnumSet.of(PharmacyRefundStatus.PAID))));
        }
        if (nz(refund.getAmount()).compareTo(held) > 0) {
            throw new ConflictException(MessageUtil.resolve("pharmacy.refund.sourceNoLongerPaid"));
        }
    }

    /** A sale whose money is still in the till: completed, or partly refunded. */
    private static final Set<PharmacySaleStatus> STILL_SOLD = EnumSet.of(PharmacySaleStatus.COMPLETED,
            PharmacySaleStatus.REFUNDED);

    /**
     * The reference and operator recorded when the money is handed over: a mobile-money payout needs both; a new
     * reference is checked for card data and recorded once across every till.
     */
    private void recordHandover(PharmacyRefund refund, PharmacyRefundPayRequestDTO body, Actor actor) {
        String given = trimToNull(body != null ? body.getReference() : null);
        String reference = given != null ? given : refund.getReference();
        MobileMoneyOperator asked = body != null ? body.getMobileMoneyOperator() : null;
        MobileMoneyOperator operator = MobileMoneyOperators.require(refund.getMethod(),
                asked != null ? asked : refund.getMobileMoneyOperator(), "mobileMoneyOperator");
        if (refund.getMethod() == PharmacyPaymentMethod.MOBILE_MONEY && reference == null) {
            throw new FieldBusinessException(FIELD_REFERENCE, "billing.refund.referenceRequired");
        }
        if (given != null && !given.equals(refund.getReference())) {
            requireReference(given);
            if (refund.getMethod() != PharmacyPaymentMethod.CASH) {
                referenceRegistry.requireUnused(actor.hospitalId(), given, FIELD_REFERENCE);
            }
        }
        refund.setReference(reference);
        refund.setMobileMoneyOperator(operator);
    }

    /** A counter sale whose paid refunds reach its total is REFUNDED (plan finding 8: the status had no path). */
    private void markSaleRefundedWhenFullyPaid(PharmacyRefund refund) {
        if (refund.getSaleId() == null) {
            return;
        }
        saleRepository.findLockedById(refund.getSaleId()).ifPresent(sale -> {
            BigDecimal paidOut = nz(refundRepository.sumForSale(sale.getId(), EnumSet.of(PharmacyRefundStatus.PAID)));
            if (sale.getTotalAmount() != null && paidOut.compareTo(sale.getTotalAmount()) >= 0) {
                sale.setStatus(PharmacySaleStatus.REFUNDED);
            }
        });
    }

    /** A refund not yet paid is withdrawn, with a reason, by the person who asked for it or by an approver. */
    @Transactional
    public PharmacyRefundDTO cancel(UUID refundId, PharmacyRefundReasonRequestDTO body) {
        Actor actor = requireActor((user, hospital) -> roleValidator.canRequestPharmacyRefund(user, hospital)
                || roleValidator.canApprovePharmacyRefund(user, hospital), REQUESTERS_ONLY);
        PharmacyRefund refund = lock(refundId, actor);
        if (!CANCELLABLE_STATUSES.contains(refund.getStatus())) {
            throw new ConflictException(MessageUtil.resolve("billing.refund.notCancellable"));
        }
        boolean requester = actor.userId().equals(refund.getRequestedBy());
        // Another person withdraws only an approved refund, and only within their approval tier.
        boolean approver = refund.getStatus() == PharmacyRefundStatus.APPROVED
                && roleValidator.canApprovePharmacyRefund(actor.userId(), actor.hospitalId());
        if (!requester && !approver) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolve("billing.refund.cancelRequesterOnly"));
        }
        if (!requester) {
            RefundPolicy.requireTier(refundPolicy, roleValidator, actor.userId(), actor.hospitalId(), refund.getAmount());
        }
        String reason = trimToNull(body != null ? body.getReason() : null);
        RequiredFields.check().require(reason != null, FIELD_REASON, "billing.refund.cancelReasonRequired").orThrow();
        requireText(reason, FIELD_REASON);
        refund.setStatus(PharmacyRefundStatus.CANCELLED);
        refund.setCancelledBy(actor.userId());
        refund.setCancelledAt(now());
        refund.setCancelReason(reason);
        audit(AuditEventType.PHARMACY_REFUND_CANCELLED, "Pharmacy refund cancelled", refund);
        return toDto(refund, actor);
    }

    // ───────────────────────────── reads ─────────────────────────────

    /** The hospital's refunds in the given states (REQUESTED and APPROVED by default), oldest first. */
    @Transactional(readOnly = true)
    public List<PharmacyRefundDTO> list(Collection<PharmacyRefundStatus> statuses) {
        Actor actor = requireActor((user, hospital) -> roleValidator.canRequestPharmacyRefund(user, hospital)
                || roleValidator.canApprovePharmacyRefund(user, hospital), REQUESTERS_ONLY);
        Collection<PharmacyRefundStatus> wanted = statuses == null || statuses.isEmpty()
                ? CANCELLABLE_STATUSES : statuses;
        return refundRepository.findByHospitalIdAndStatusInOrderByCreatedAtAsc(actor.hospitalId(), wanted).stream()
                .map(r -> toDto(r, actor)).toList();
    }

    // ───────────────────────────── internals ─────────────────────────────

    private Actor requireActor(BiPredicate<UUID, UUID> holdsRole, String refusalKey) {
        com.example.hms.security.context.ImpersonationLimits.refuseMoneyWrite(() -> auditEventLogService,
                "pharmacy refund");
        return actorHolding(holdsRole, refusalKey);
    }

    /** The caller, in their active hospital, holding the role asked; refused otherwise. */
    private Actor actorHolding(BiPredicate<UUID, UUID> holdsRole, String refusalKey) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        UUID userId = roleValidator.getCurrentUserId();
        if (hospitalId == null || userId == null || !holdsRole.test(userId, hospitalId)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolve(refusalKey));
        }
        return new Actor(userId, hospitalId);
    }

    private PharmacyRefund lock(UUID refundId, Actor actor) {
        return refundRepository.findLockedByIdAndHospitalId(refundId, actor.hospitalId())
                .orElseThrow(() -> new ResourceNotFoundException(NOT_FOUND));
    }

    private static void requireDecidable(PharmacyRefund refund, Actor actor) {
        if (refund.getStatus() != PharmacyRefundStatus.REQUESTED) {
            throw new ConflictException(MessageUtil.resolve("billing.refund.notRequested"));
        }
        if (actor.userId().equals(refund.getRequestedBy())) {
            throw new ConflictException(MessageUtil.resolve("billing.refund.selfApproval"));
        }
    }

    private static boolean inHospital(InventoryItem item, UUID hospitalId) {
        return item != null && item.getPharmacy() != null && item.getPharmacy().getHospital() != null
                && hospitalId.equals(item.getPharmacy().getHospital().getId());
    }

    /**
     * The sale or the dispense a return gives back, locked, with the price of one returned unit and what the
     * patient paid on it. Another pharmacy's (or hospital's) answers as a return that cannot be refunded.
     */
    private Source sourceOf(StockTransaction ret, UUID hospitalId) {
        if (ret.getReferenceId() == null) {
            throw new FieldBusinessException(FIELD_RETURN, "pharmacy.refund.returnUnreferenced");
        }
        UUID pharmacyId = ret.getInventoryItem().getPharmacy().getId();
        PharmacySale sale = saleRepository.findLockedById(ret.getReferenceId()).orElse(null);
        if (sale != null) {
            if (sale.getHospital() == null || !hospitalId.equals(sale.getHospital().getId())
                    || sale.getPharmacy() == null || !pharmacyId.equals(sale.getPharmacy().getId())) {
                throw new FieldBusinessException(FIELD_RETURN, "pharmacy.refund.returnUnreferenced");
            }
            BigDecimal unitPrice = sale.getLines().stream()
                    .filter(line -> sameStock(line, ret))
                    .map(SaleLine::getUnitPrice)
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElseThrow(() -> new FieldBusinessException(FIELD_RETURN,
                            "pharmacy.refund.returnUnreferenced"));
            return new Source(sale.getId(), null, PharmacyRefundAmount.ofSaleLine(unitPrice, ret, sale.getCreatedAt()),
                    nz(sale.getTotalAmount()), sale.getPaymentMethod());
        }
        Dispense dispense = dispenseRepository.findLockedById(ret.getReferenceId()).orElse(null);
        if (dispense == null || dispense.getPharmacy() == null || !pharmacyId.equals(dispense.getPharmacy().getId())) {
            throw new FieldBusinessException(FIELD_RETURN, "pharmacy.refund.returnUnreferenced");
        }
        // Review of #1239: the returned share of what was PAID for this fill, never today's list price.
        BigDecimal paid = dispense.getStatus() == DispenseStatus.CANCELLED
                ? BigDecimal.ZERO : nz(paymentRepository.sumPostedForDispense(dispense.getId()));
        PharmacyPaymentMethod paidBy = paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(dispense.getId())
                .map(com.example.hms.model.pharmacy.PharmacyPayment::getPaymentMethod).orElse(null);
        BigDecimal amount = fillCoverShare != null
                ? fillCoverShare.refundDueFor(dispense, hospitalId, ret)
                : PharmacyRefundAmount.ofDispense(paid, dispense.getQuantityDispensed(), ret, dispense.getCreatedAt());
        return new Source(null, dispense.getId(), amount, paid, paidBy);
    }

    /** How the money goes back: as asked, or the way it was paid. */
    private static PharmacyPaymentMethod refundMethod(PharmacyRefundRequestDTO request, Source source) {
        PharmacyPaymentMethod method = request.getMethod() != null ? request.getMethod() : source.paidBy();
        if (method == null) {
            throw new FieldBusinessException(FIELD_METHOD, "pharmacy.payment.methodRequired");
        }
        return method;
    }

    /** Whether a sale line took the stock a return puts back (the same lot, or the same unlotted medication). */
    static boolean sameStock(SaleLine line, StockTransaction ret) {
        if (ret.getStockLot() != null) {
            return line.getStockLot() != null && ret.getStockLot().getId().equals(line.getStockLot().getId());
        }
        return line.getStockLot() == null && line.getMedicationCatalogItem() != null
                && ret.getInventoryItem().getMedicationCatalogItem() != null
                && line.getMedicationCatalogItem().getId().equals(ret.getInventoryItem().getMedicationCatalogItem().getId());
    }

    private static void requireText(String text, String field) {
        if (text.length() > TEXT_MAX) {
            throw new FieldBusinessException(field, "billing.refund.reasonTooLong");
        }
        CardNumbers.requireNone(text, field);
    }

    private static void requireReference(String reference) {
        if (reference.length() > REFERENCE_MAX) {
            throw new FieldBusinessException(FIELD_REFERENCE, "billing.refund.referenceTooLong");
        }
        CardNumbers.requireNone(reference, FIELD_REFERENCE);
    }

    private void audit(AuditEventType type, String description, PharmacyRefund refund) {
        support.logAudit(type, description, refund.getId().toString(), AUDIT_ENTITY);
    }

    private PharmacyRefundDTO toDto(PharmacyRefund r, Actor actor) {
        String medication = stockTransactionRepository.findById(r.getReturnTransactionId())
                .map(StockTransaction::getInventoryItem)
                .map(InventoryItem::getMedicationCatalogItem)
                .map(m -> m.getNameFr() != null ? m.getNameFr() : m.getGenericName())
                .orElse(null);
        String requester = userRepository.findById(r.getRequestedBy())
                .map(u -> ((u.getFirstName() != null ? u.getFirstName() : "") + " "
                        + (u.getLastName() != null ? u.getLastName() : "")).trim())
                .orElse(null);
        boolean needsAdministrator = RefundPolicy.needsAdministrator(r.getAmount(),
                RefundPolicy.thresholdOf(refundPolicy, actor.hospitalId()));
        // What the reader may decide: a pharmacist or an admin, never the requester; above the threshold, an admin.
        boolean canDecide = r.getStatus() == PharmacyRefundStatus.REQUESTED
                && !actor.userId().equals(r.getRequestedBy())
                && roleValidator.canApprovePharmacyRefund(actor.userId(), actor.hospitalId())
                && (!needsAdministrator || roleValidator.isHospitalAdmin(actor.userId(), actor.hospitalId()));
        return PharmacyRefundDTO.builder()
                .id(r.getId())
                .pharmacyId(r.getPharmacyId())
                .returnTransactionId(r.getReturnTransactionId())
                .saleId(r.getSaleId())
                .dispenseId(r.getDispenseId())
                .medicationName(medication)
                .quantity(r.getQuantity())
                .amount(r.getAmount())
                .method(r.getMethod() != null ? r.getMethod().name() : null)
                .mobileMoneyOperator(r.getMobileMoneyOperator() != null ? r.getMobileMoneyOperator().name() : null)
                .reference(r.getReference())
                .reason(r.getReason())
                .reasonCode(r.getReasonCode() != null ? r.getReasonCode().name() : null)
                .needsAdministrator(needsAdministrator)
                .status(r.getStatus().name())
                .requestedBy(r.getRequestedBy())
                .requestedByName(requester)
                .requestedAt(r.getRequestedAt())
                .decidedBy(r.getDecidedBy())
                .decidedAt(r.getDecidedAt())
                .decisionReason(r.getDecisionReason())
                .paidBy(r.getPaidBy())
                .paidAt(r.getPaidAt())
                .cancelReason(r.getCancelReason())
                .canDecide(canDecide)
                .build();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
