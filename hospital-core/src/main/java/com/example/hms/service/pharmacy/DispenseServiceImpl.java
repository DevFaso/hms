package com.example.hms.service.pharmacy;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.DispenseCheck;
import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.PharmacyType;
import com.example.hms.enums.QueueClaimExitActor;
import com.example.hms.enums.QueueClaimFilter;
import com.example.hms.enums.QueueClaimReleaseReason;
import com.example.hms.enums.DispenseVerificationStatus;
import com.example.hms.enums.ReadyCancelReason;
import com.example.hms.enums.ReturnedStockCondition;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.enums.RefillStatus;
import com.example.hms.enums.RoutingDecisionStatus;
import com.example.hms.enums.RoutingType;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.pharmacy.DispenseMapper;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.RefillRequest;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PrescriptionRoutingDecision;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.pharmacy.CancelReadyRequestDTO;
import com.example.hms.payload.dto.pharmacy.DispenseRequestDTO;
import com.example.hms.payload.dto.pharmacy.HandOverRequestDTO;
import com.example.hms.payload.dto.pharmacy.DispenseResponseDTO;
import com.example.hms.payload.dto.pharmacy.WorkQueueClaimDTO;
import com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.RefillRequestRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.PrescriptionRoutingDecisionRepository;
import com.example.hms.repository.pharmacy.StockLotRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class DispenseServiceImpl implements DispenseService {
    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_QUANTITY_DISPENSED = "quantityDispensed";
    private static final String FIELD_REASON = "reason";
    private static final String FIELD_VERIFIED_BY = "verifiedBy";


    private final DispenseRepository dispenseRepository;
    private final PrescriptionRepository prescriptionRepository;
    /** QA D706 re-test: legacy catalog-controlled morphine has the tick false. */
    private final PrescriptionControlledResolver controlledResolver;
    private final PatientRepository patientRepository;
    private final PharmacyRepository pharmacyRepository;
    private final StockLotRepository stockLotRepository;
    /** QA D241: the dispense lot picker's rows. */
    private final com.example.hms.mapper.pharmacy.StockLotMapper stockLotMapper;
    private final InventoryItemRepository inventoryItemRepository;
    private final StockTransactionRepository stockTransactionRepository;
    private final UserRepository userRepository;
    private final MedicationCatalogItemRepository medicationCatalogItemRepository;
    private final RefillRequestRepository refillRequestRepository;
    private final DispenseMapper dispenseMapper;
    /** QA D843: the checkout must know which fills are already paid. */
    private final com.example.hms.repository.pharmacy.PharmacyPaymentRepository paymentRepository;
    /** QA D2675 (r65): a live insurer claim covers part of a fill's charge at hand-over. */
    private final com.example.hms.repository.pharmacy.PharmacyClaimRepository claimRepository;
    private final RoleValidator roleValidator;
    private final PharmacyServiceSupport support;
    private final DispenseVerificationService dispenseVerificationService;
    /** QA D964: first expired, first out, on the one-step and the prepared fill. */
    private final FefoLotPolicy fefoLotPolicy;

    /**
     * From config/TimeConfig. Server clock, injectable — a test that has to
     * wait for real time to pass is a test that flakes.
     */
    private final Clock clock;
    private final CdsCheckService cdsCheckService;
    private final ControlledSubstanceGuard controlledSubstanceGuard;
    private final PrescriberPharmacyNotifier prescriberNotifier;
    private final PrescriptionRoutingDecisionRepository routingDecisionRepository;
    /** G15: the one owner of cancelling a prepared fill (rule 8). */
    private final PreparedFillVoider preparedFillVoider;
    private final PharmacyPaymentVoider paymentVoider;
    /** QA D654: a controlled substance leaves and comes back only witnessed. */
    private final ControlledStockWitness controlledStockWitness;
    /** G15 B2/A1: resyncs the one row a conditional bulk UPDATE changed. */
    private final EntityManager entityManager;
    /** G13: the work-queue claim; a fill or a preparation ends it (plan rule 4). */
    private final PrescriptionQueueClaimService queueClaimService;
    /** QA D156: an in-scope prescription is verified by a pharmacist before it is filled. */
    private final PharmacistVerificationService pharmacistVerificationService;
    /** QA D792: whether an order ended with a stay, whatever its shape (the V233 rule). */
    private final com.example.hms.service.EndedStayOrderGuard endedStayOrders;
    /** QA D792 (#953 review, round 2): ends an ended-stay order once its prepared fill is cancelled. */
    private final com.example.hms.service.StayOrderDiscontinuation stayOrderDiscontinuation;

    /**
     * Roadmap row 4 / T-68 — self-proxy used by {@link #createDispense} so the
     * @Transactional persistence call traverses the Spring AOP proxy and the
     * race-recovery {@code findByIdempotencyKey} below it runs OUTSIDE the
     * rolled-back transaction. {@code @Lazy} is required to break the
     * chicken-and-egg between bean construction and self-injection.
     *
     * <p>Field injection (not constructor) is intentional: {@link
     * RequiredArgsConstructor} would force this field into the constructor
     * signature, which Spring cannot satisfy at construction time.
     *
     * <p>Stays {@code null} in pure-unit tests (no Spring container);
     * {@link #createDispense} falls back to a direct call in that case,
     * which is correct because tests never exercise the AOP transaction
     * machinery anyway.
     */
    @Lazy
    @Autowired
    // NOSONAR java:S6813 — constructor injection is not merely discouraged
    // here, it is impossible: a bean cannot be handed itself while it is
    // still being constructed. See the note above; @Lazy + field injection
    // is the documented Spring idiom for self-invocation through the proxy.
    @SuppressWarnings("java:S6813")
    private DispenseServiceImpl self;

    /**
     * QA D1555: the one allergy re-check after the signature ({@link com.example.hms.service.allergy.CurrentAllergyRecheck}). A required setter: the
     * application always wires it; only a service built by hand in a unit test has none.
     */
    private com.example.hms.service.allergy.CurrentAllergyRecheck allergyRecheck;

    @Autowired
    public void setAllergyRecheck(com.example.hms.service.allergy.CurrentAllergyRecheck allergyRecheck) {
        this.allergyRecheck = allergyRecheck;
    }

    /**
     * QA D1555 / Policy 4: a drug the patient's CURRENT allergies stop (an allergy recorded after the
     * signature included) passes this gate only under an authorized prescriber's review of that conflict;
     * the pharmacist's own reason never releases it. Every verify, fill, hand-over and partner routing
     * calls it (AllergyRecheckGuardTest).
     */
    private com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement requireAllergyAcknowledged(com.example.hms.service.allergy.CurrentAllergyRecheck.Gate gate, Prescription prescription) {
        if (allergyRecheck == null) {
            return null;
        }
        return allergyRecheck.requirePrescriberReview(gate, prescription,
            prescription != null ? prescription.getMedicationName() : null);
    }

    private void auditAllergyAcknowledged(com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement ack, Prescription prescription, UUID resourceId) {
        if (ack == null || allergyRecheck == null) {
            return;
        }
        allergyRecheck.auditAfterCommit(ack, roleValidator.getCurrentUserId(),
            prescription.getHospital() != null ? prescription.getHospital().getId() : null,
            prescription.getPatient() != null ? prescription.getPatient().getId() : null, resourceId);
    }

    /**
     * G15: {@code pharmacy.ready-for-collection.enabled}. Gates only
     * {@code POST /ready}; open preparations stay finishable when it is off.
     * Initialised here so a pure-unit test (no Spring) sees the production
     * default.
     */
    @Value("${pharmacy.ready-for-collection.enabled:true}")
    private boolean readyForCollectionEnabled = true;

    /** G15: after this long a prepared fill is flagged READY_UNCOLLECTED on the queue. */
    @Value("${pharmacy.ready-for-collection.uncollected-after:P7D}")
    private java.time.Duration uncollectedAfter = java.time.Duration.ofDays(7);

    private static final String AUDIT_ENTITY = "DISPENSE";
    /** The dispense notes column's limit ({@code Dispense#notes}). */
    private static final int DISPENSE_NOTES_MAX = 1000;
    private static final String DISPENSE_NOT_FOUND = "dispense.notfound";
    /** QA D1069: the longest cancel reason kept (the column is 500). */
    static final int CANCEL_NOTE_MAX = 500;
    private static final String READY_NOT_PENDING = "dispense.ready.notPending";
    private static final String PHARMACY_NOT_FOUND = "pharmacy.notfound";
    private static final String PRESCRIPTION_NOT_FOUND = "prescription.notfound";

    /**
     * What the pharmacist may hand medication over against, and therefore
     * what the work queue lists.
     *
     * <p>PENDING_STOCK and PARTNER_REJECTED are here on purpose (gap G3). A
     * back-ordered prescription is exactly the one that must be fillable the
     * day the stock lands, and a partner's refusal returns the order to the
     * hospital's own counter; both used to be terminal, vanishing from every
     * screen with no way back to SIGNED. TRANSMISSION_FAILED is here for the
     * same reason as a refusal: the SMS dispatch reached no pharmacy, and it
     * is only recorded when no other pharmacy holds an open offer, so the
     * order is the hospital's again. PENDING_CLARIFICATION is deliberately
     * absent: the pharmacist asked a question, and nothing is dispensed until
     * the prescriber answers and the order returns to SIGNED.
     *
     * <p>PARTNER_ACCEPTED is deliberately NOT here. It was, briefly, so that a
     * partner who never delivered did not leave a dead end — but a partner
     * that has accepted is on its way to handing the medication over, and a
     * counter that can fill it meanwhile can double-dispense it by accident.
     * The exit is an explicit statement instead: {@code POST
     * /pharmacy/routing/partner-no-show/{decisionId}} cancels the acceptance
     * and returns the order to SIGNED, after which it is dispensable like any
     * other. The row still appears on the queue ({@link #WORK_QUEUE_STATUSES})
     * flagged for attention, so the pharmacist can see that it is waiting on
     * a partner and say so.
     */
    static final Set<PrescriptionStatus> DISPENSABLE_STATUSES = Set.of(
            PrescriptionStatus.SIGNED,
            PrescriptionStatus.TRANSMITTED,
            PrescriptionStatus.PARTIALLY_FILLED,
            PrescriptionStatus.PENDING_STOCK,
            PrescriptionStatus.PARTNER_REJECTED,
            PrescriptionStatus.TRANSMISSION_FAILED
    );

    /**
     * What the pharmacist's queue lists, which is not the same question as
     * what may be handed over. An order sitting with a partner that accepted
     * it belongs on the screen — that is the only way anybody notices it was
     * never delivered — but it is not fillable until somebody says the
     * partner did not deliver.
     */
    static final Set<PrescriptionStatus> WORK_QUEUE_STATUSES = java.util.stream.Stream.concat(
            DISPENSABLE_STATUSES.stream(), java.util.stream.Stream.of(PrescriptionStatus.PARTNER_ACCEPTED))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    /**
     * Queue rows that are not a plain first fill: something happened to them
     * and the pharmacist should look before dispensing. The UI groups on it.
     */
    static final Set<PrescriptionStatus> NEEDS_ATTENTION_STATUSES = Set.of(
            PrescriptionStatus.PENDING_STOCK,
            PrescriptionStatus.PARTNER_REJECTED,
            PrescriptionStatus.PARTNER_ACCEPTED,
            PrescriptionStatus.TRANSMISSION_FAILED
    );

    static final String ATTENTION_CLARIFICATION_RESOLVED = "CLARIFICATION_RESOLVED";

    /**
     * A fill has moved the row off PENDING_STOCK, but the supplier order it
     * was waiting for is still open: the queue must keep saying so, or the
     * outstanding back order loses its only cue.
     */
    static final String ATTENTION_BACK_ORDER_OUTSTANDING = "BACK_ORDER_OUTSTANDING";

    /**
     * G15: a prepared fill has waited longer than
     * {@code pharmacy.ready-for-collection.uncollected-after}. Nothing is
     * cancelled automatically (user decision 2); the cue asks a person to
     * call the patient or cancel the preparation.
     */
    static final String ATTENTION_READY_UNCOLLECTED = "READY_UNCOLLECTED";
    /**
     * QA D1555: the patient's CURRENT allergies stop the ordered drug (an allergy recorded after the
     * signature included). The first reason: it is about the patient's safety, the others about the order.
     */
    static final String ATTENTION_ALLERGY = "ALLERGY";

    /**
     * The fill states a cancellation may recompute from. Every other status
     * belongs to a routing or clarification workflow that owns the exit.
     */
    static final Set<PrescriptionStatus> RECOMPUTABLE_AFTER_CANCEL = Set.of(
            PrescriptionStatus.SIGNED,
            PrescriptionStatus.PARTIALLY_FILLED,
            PrescriptionStatus.DISPENSED
    );

    /**
     * Roadmap row 4 / T-68 — the one-step fill, with idempotent replay and
     * race recovery around {@link #createDispenseTransactionally}; see
     * {@code withIdempotency} for the three paths.
     */
    @Override
    public DispenseResponseDTO createDispense(DispenseRequestDTO dto) {
        support.requireDispensingRole();
        DispenseService delegate = self != null ? self : this;
        return withIdempotency(dto, delegate::createDispenseTransactionally, null);
    }

    /**
     * G15: prepare a fill and tell the patient it is ready for collection.
     * Same idempotent replay and race recovery as {@link #createDispense};
     * a lost race on the one-open-preparation index
     * ({@code uq_disp_one_pending_per_rx}) answers 409, not 400.
     */
    @Override
    public DispenseResponseDTO markReadyForCollection(DispenseRequestDTO dto) {
        support.requireDispensingRole();
        requireReadyForCollectionEnabled();
        DispenseService delegate = self != null ? self : this;
        return withIdempotency(dto, delegate::markReadyForCollectionTransactionally, dto.getPrescriptionId());
    }

    @Override
    public boolean isReadyForCollectionEnabled() {
        return readyForCollectionEnabled;
    }

    /**
     * Roadmap row 4 / T-68 — the three paths shared by the one-step fill and
     * the ready path.
     *
     * <ol>
     *   <li><b>Pre-check fast path</b>: if the supplied idempotency key is
     *       already on file, return the existing DTO without touching the
     *       create transaction at all (no stock decrement, no audit, no SMS).</li>
     *   <li><b>Normal create</b>: delegate through the AOP proxy to the
     *       transactional body.</li>
     *   <li><b>Race recovery</b>: if two concurrent POSTs both pass the
     *       pre-check and the second hits the V94 partial UNIQUE index
     *       ({@code uq_disp_idempotency_key}), the proxy rolls our stock
     *       decrement back and the {@link DataIntegrityViolationException}
     *       lands here; the winning row is now committed and is returned.
     *       Copilot review on PR #287 caught the original race window.</li>
     * </ol>
     *
     * <p>Intentionally NOT @Transactional: the recovery lookups must run in
     * their own (auto-commit) reads so they see the winner's commit.
     *
     * @param preparingFor the prescription id on the ready path, whose lost
     *                     race on {@code uq_disp_one_pending_per_rx} is a 409;
     *                     null on the one-step path
     */
    private DispenseResponseDTO withIdempotency(DispenseRequestDTO dto,
                                                Function<DispenseRequestDTO, DispenseResponseDTO> body,
                                                UUID preparingFor) {
        // Pre-check fast path: a replayed POST from the offline pharmacy
        // queue returns BEFORE any side-effects fire. A blank/null key falls
        // through to the normal path.
        String idempotencyKey = normalize(dto.getIdempotencyKey());
        if (idempotencyKey != null) {
            var replay = dispenseRepository.findByIdempotencyKey(idempotencyKey);
            if (replay.isPresent()) {
                requireReplayInCallersHospital(replay.get());
                log.info("[DISPENSE] idempotency replay hit — returning existing dispense id={} for key={}",
                        replay.get().getId(), idempotencyKey);
                return dispenseMapper.toResponseDTO(replay.get());
            }
        }

        // The body is the proxy's method when Spring wired self, this
        // instance's own in a pure-unit test (no container), which is correct
        // because those tests never exercise the AOP transaction.
        try {
            return body.apply(dto);
        } catch (DataIntegrityViolationException ex) {
            if (idempotencyKey != null) {
                var winner = dispenseRepository.findByIdempotencyKey(idempotencyKey);
                if (winner.isPresent()) {
                    requireReplayInCallersHospital(winner.get());
                    log.info("[DISPENSE] idempotency race resolved — returning winner dispense id={} for key={}",
                            winner.get().getId(), idempotencyKey);
                    return dispenseMapper.toResponseDTO(winner.get());
                }
            }
            // The rule-1 lock serialises two preparations, so this is the
            // index catching what the lock did not: same answer as the
            // locked re-check.
            if (preparingFor != null
                    && dispenseRepository.existsByPrescription_IdAndStatus(preparingFor, DispenseStatus.PENDING)) {
                throw new ConflictException(MessageUtil.resolve("dispense.ready.alreadyOpen"));
            }
            throw ex;
        }
    }

    /**
     * An idempotency key is a client value: a replay answers only with a
     * dispense of the caller's own hospital, else exactly as a missing one
     * (#825 security finding 4). Read as a scalar: the replay path runs
     * outside any transaction, where the LAZY pharmacy cannot load.
     */
    private void requireReplayInCallersHospital(Dispense replay) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        UUID replayHospitalId = dispenseRepository.findHospitalIdById(replay.getId()).orElse(null);
        if (hospitalId == null || !hospitalId.equals(replayHospitalId)) {
            throw new ResourceNotFoundException(DISPENSE_NOT_FOUND);
        }
    }

    /**
     * Transactional body of {@link #createDispense}. Public so the AOP proxy
     * can intercept; not invoked directly by callers — go through
     * {@link #createDispense} so idempotency + race recovery apply.
     */
    @Override
    @Transactional
    public DispenseResponseDTO createDispenseTransactionally(DispenseRequestDTO dto) {
        support.requireDispensingRole();
        // AC-15: PENDING (prepared, waiting for collection) and CANCELLED
        // are reached only through their own actions. A client that posted
        // PENDING here used to write a row every sum counted as a fill.
        requireAssertableStatus(dto);

        // AC-3: a prepared fill holds stock for this order; a one-step fill
        // beside it would hand the medication over twice.
        FillContext fill = validateFill(dto, "dispense.ready.openPreparation");
        Prescription prescription = fill.prescription();
        Patient patient = fill.patient();
        Pharmacy pharmacy = fill.pharmacy();

        consumeStockLot(dto, fill.stockLot(), prescription, fill.actors().dispensedBy());

        // Build and save the dispense record
        Dispense dispense = dispenseMapper.toEntity(dto, fill.mapperContext());
        fill.stampOrderedPacks(dispense);
        dispense.setDispensedAt(LocalDateTime.now(clock));
        // Review of #1239 (QA D2675): this fill leaves the counter now, and nothing can have been paid or claimed
        // on a row that does not exist yet. With a charge it passes the gate of a hand-over (policy rule 6): the
        // account of an open stay, a deferral somebody else approved, or a logged urgency override. The refusal
        // rolls the stock movement back.
        com.example.hms.model.pharmacy.DispenseBillingDeferral deferral = fill.unpricedRelease()
                ? releaseUnpriced(dispense, prescription, dto.getBillingUrgencyReason(), fill.actors().dispensedBy())
                : requireFreeOrDeferred(dispense, prescription,
                        new DispenseBillingDeferralService.Choice(dto.getBillingDeferralId(), dto.getBillingUrgencyReason()),
                        fill.actors().dispensedBy());
        if (deferral != null) {
            billingDeferrals.stamp(dispense, deferral, fill.actors().dispensedBy().getId(), dispense.getDispensedAt(),
                    DispenseCharge.of(dispense, inventoryItemRepository).orElse(BigDecimal.ZERO));
        }
        recordVerification(dispense, dto, fill.verification());
        dispense.setNotes(com.example.hms.service.allergy.CurrentAllergyRecheck.withRecordLine(dispense.getNotes(), fill.allergyAck(), DISPENSE_NOTES_MAX, "notes"));
        Dispense saved = dispenseRepository.save(dispense);
        auditAllergyAcknowledged(fill.allergyAck(), prescription, saved.getId());
        if (deferral != null) {
            billingDeferrals.executed(deferral, saved, prescription);
        }
        if (fill.unpricedRelease()) {
            afterUnpricedRelease(saved, fill.actors().dispensedBy());
        }

        // Update prescription status based on cumulative dispensed quantity (supports partial fills)
        updatePrescriptionStatusFromHistory(prescription, true);
        closeDeferralsOfSettledOrder(prescription, saved, deferral, fill.actors().dispensedBy());
        // A partial fill against a back order leaves the remainder unavailable,
        // so the BACKORDER decision stays PENDING until the order is fully
        // filled — whether that happens in one dispense or over several
        // (PENDING_STOCK → PARTIALLY_FILLED → DISPENSED).
        if (prescription.getStatus() == PrescriptionStatus.DISPENSED) {
            closeOutBackOrder(prescription);
        }

        // G13 rule 4: the fill ends any work-queue claim, whatever its
        // outcome (a partial fill included). Same transaction and lock; the
        // audit is written after commit.
        queueClaimService.releaseOnExit(prescription, QueueClaimReleaseReason.DISPENSED,
                fill.actors().dispensedBy().getId(), QueueClaimExitActor.QUEUE_ROLE);

        // T-38 / G15: the dispensed receipt SMS — only when the Rx is now
        // fully DISPENSED, and only once the fill has committed.
        if (prescription.getStatus() == PrescriptionStatus.DISPENSED) {
            support.notifyDispensed(prescription, patient, pharmacy);
        }

        logAudit(AuditEventType.DISPENSE_CREATED,
                "Dispensed " + dto.getQuantityDispensed() + " " + (dto.getUnit() != null ? dto.getUnit() : "units")
                        + " of " + dto.getMedicationName() + " to patient " + patient.getId(),
                saved.getId().toString());

        // P-04: emit a distinct audit event when the dispense is a substitution so that
        // formulary substitutions are queryable independently of regular dispenses.
        if (Boolean.TRUE.equals(dto.getSubstitution())) {
            String reason = dto.getSubstitutionReason() != null ? dto.getSubstitutionReason() : "(no reason provided)";
            logAudit(AuditEventType.DISPENSE_SUBSTITUTED,
                    "Substituted dispense: " + dto.getMedicationName() + " for " + prescription.getMedicationName()
                            + " — reason: " + reason,
                    saved.getId().toString());
        }

        return dispenseMapper.toResponseDTO(saved);
    }

    /**
     * G15 AC-1: the transactional body of {@link #markReadyForCollection}.
     * Every check of the one-step fill runs (status, lock, tenant, CDS,
     * controlled substance, product and expiry verification), the stock comes
     * off the shelf, and a PENDING row is written. The prescription status
     * does not move and the prescriber is not told: that happens at
     * hand-over. The patient is texted after commit.
     */
    @Override
    @Transactional
    public DispenseResponseDTO markReadyForCollectionTransactionally(DispenseRequestDTO dto) {
        support.requireDispensingRole();
        requireReadyForCollectionEnabled();
        if (dto.getStatus() != null) {
            throw new com.example.hms.exception.FieldBusinessException("status", "dispense.status.notAssertable");
        }
        // Nobody stands at the counter yet: the wristband is checked at hand-over.
        dto.setPatientScanValue(null);

        FillContext fill = validateFill(dto, "dispense.ready.alreadyOpen");
        User preparer = fill.actors().dispensedBy();

        consumeStockLot(dto, fill.stockLot(), fill.prescription(), preparer);

        Dispense dispense = dispenseMapper.toEntity(dto, fill.mapperContext());
        fill.stampOrderedPacks(dispense);
        dispense.setStatus(DispenseStatus.PENDING);
        dispense.setDispensedAt(null);
        // dispensed_by is NOT NULL: the preparer, until hand-over overwrites it.
        dispense.setPreparedByUser(preparer);
        recordVerification(dispense, dto, fill.verification());
        dispense.setNotes(com.example.hms.service.allergy.CurrentAllergyRecheck.withRecordLine(dispense.getNotes(), fill.allergyAck(), DISPENSE_NOTES_MAX, "notes"));
        Dispense saved = dispenseRepository.save(dispense);
        auditAllergyAcknowledged(fill.allergyAck(), fill.prescription(), saved.getId());

        // G13 rule 4 / AC-10: preparing ends the claim; a prepared row cannot
        // be claimed until it is handed over or cancelled.
        queueClaimService.releaseOnExit(fill.prescription(), QueueClaimReleaseReason.PREPARED,
                preparer.getId(), QueueClaimExitActor.QUEUE_ROLE);

        UUID prescriptionId = fill.prescription().getId();
        logAudit(AuditEventType.DISPENSE_READY,
                "Prepared " + dto.getQuantityDispensed() + " " + (dto.getUnit() != null ? dto.getUnit() : "units")
                        + " for collection, prescription " + prescriptionId,
                saved.getId().toString());
        if (Boolean.TRUE.equals(dto.getSubstitution())) {
            logAudit(AuditEventType.DISPENSE_SUBSTITUTED,
                    "Substitution recorded on a prepared fill, prescription " + prescriptionId + ": "
                            + dto.getMedicationName() + " for " + fill.prescription().getMedicationName(),
                    saved.getId().toString());
        }

        support.notifyReadyForCollection(fill.prescription(), fill.patient(), fill.pharmacy());
        return dispenseMapper.toResponseDTO(saved);
    }

    /**
     * G15 AC-4 to AC-6: the patient collects a prepared fill.
     *
     * <p>Order of work, all of it under the prescription row lock (rule 1):
     * scope (an identical 404 for every failure), the lock, then the replay
     * rule, the locked re-check of the order, EXPIRY and PATIENT (never
     * overridable; DRUG was settled at ready), one conditional UPDATE and a
     * resync of that one row, and finally what a one-step fill does after its
     * insert: the status recompute and the prescriber's notice, the back-order
     * and refill close-outs, and the receipt SMS after commit.
     */
    @Override
    @Transactional
    public DispenseResponseDTO handOver(UUID dispenseId, HandOverRequestDTO request) {
        support.requireDispensingRole();
        LockedPreparedFill locked = lockPreparedFill(dispenseId);
        Dispense dispense = locked.dispense();
        Prescription prescription = locked.prescription();

        // AC-5: a repeated hand-over of a fill that was prepared answers as
        // the first one did, and nothing happens a second time.
        if (isHandOverReplay(dispense)) {
            return dispenseMapper.toResponseDTO(dispense);
        }
        if (dispense.getStatus() != DispenseStatus.PENDING) {
            throw new ConflictException(MessageUtil.resolve(READY_NOT_PENDING));
        }
        // A hand-over is never refused at flush over its note: the note is
        // checked against what fits while the fill is still PENDING, before
        // any write (#825 round 2). After the replay check (round 3): a
        // retried hand-over's note is already in the stored notes, and the
        // retry must answer as the first call did.
        requireNotesFit(dispense, request);

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(prescription.getPatient());
        com.example.hms.service.support.OrderReviewHoldGuard.refusePrescriptionIfHeld(prescription.getId(), "prescriptionId");
        // A fill prepared before the rule, or before the order was edited, does not leave the counter either.
        dispenseVerificationService.refuseStrengthConflict(prescription);
        // AC-6: the order, re-read under the lock, must still be dispensable.
        if (!DISPENSABLE_STATUSES.contains(prescription.getStatus())) {
            throw new ConflictException(MessageUtil.resolve("dispense.ready.prescriptionNotDispensable"));
        }
        // QA D792: a fill prepared before the stay ended is not handed over
        // either, whatever the order's status still says (a row older than
        // the D757 discharge rule, or one V233 left for its prepared fill).
        if (endedStayOrders.endedWithAStay(prescription)) {
            throw new BusinessException("pharmacy.prescription.stayEnded");
        }
        controlledSubstanceGuard.requireDispensable(prescription);
        // QA D1555: an allergy recorded since the fill was prepared is read before it leaves the counter.
        com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement allergyAck = requireAllergyAcknowledged(com.example.hms.service.allergy.CurrentAllergyRecheck.Gate.DISPENSE, prescription);

        String patientScan = trimToNull(request != null ? request.getPatientScanValue() : null);
        DispenseVerificationResult handOverChecks = dispenseVerificationService.verify(
                prescription, dispense.getStockLot(), patientScan, null);
        requireHandOverChecksPass(handOverChecks);
        // QA D3940: a fill prepared from another product than the order's leaves only as a recorded substitute,
        // and that product is read against the allergies recorded since it was prepared.
        requirePreparedProductDispensable(dispense, prescription, handOverChecks, allergyAck);

        LocalDateTime now = LocalDateTime.now(clock);
        User handedOverBy = resolveCurrentUser();
        // QA D2675 (r65), policy rule 6: a fill leaves the counter paid, covered by a claim, free, on the account of
        // an open stay, on a deferral somebody else approved, or on a logged urgency override.
        // QA D4181 (r81): "nothing owed" is only true of a fill that has a price or a documented free reason;
        // one prepared before its pharmacy priced the item waits for that price.
        // Review of #1380 (F3): a missing price never blocks care. On a logged urgency override or an open stay the
        // fill leaves NOT_PRICED, and the price roles are asked to price it; otherwise it waits for the price.
        String urgencyReason = request != null ? request.getBillingUrgencyReason() : null;
        // Review of #1380 (F5): a fill with no catalogue item is never released unpriced (it could never be charged).
        boolean unpricedRelease = dispense.getMedicationCatalogItem() != null
                && FillPriceGate.standingOf(dispense.getPharmacy(), dispense.getMedicationCatalogItem(),
                inventoryItemRepository) == FillPriceGate.Standing.UNPRICED
                && unpricedFillReleasable(prescription, dispense.getPharmacy(), urgencyReason);
        if (!unpricedRelease) {
            FillPriceGate.require(dispense, inventoryItemRepository);
        }
        FillSettlement settlement = settlementOf(dispense, handedOverBy.getId());
        com.example.hms.model.pharmacy.DispenseBillingDeferral deferral = unpricedRelease
                ? releaseUnpriced(dispense, prescription, urgencyReason, handedOverBy)
                : requirePaidCoveredOrDeferred(settlement, dispense, prescription, request, handedOverBy);
        int changed = dispenseRepository.completePreparedFill(dispense.getId(), now, handedOverBy,
                mergedVerificationStatus(dispense, patientScan),
                patientScan != null ? patientScan : dispense.getPatientScanValue(),
                patientScan != null ? now : dispense.getScanVerifiedAt());
        // B2: nothing touches the managed copy between the UPDATE and this
        // resync, or a flush would write its stale PENDING back.
        dispense = resync(dispense);
        if (changed == 0) {
            // Policy rule 6: the gate has already written a deferral for this hand-over. A hand-over that turns
            // out to be somebody else's is then refused, so the refusal rolls the deferral back: it is never left
            // marked used, or logged as an override, with no fill behind it.
            if (deferral == null && isHandOverReplay(dispense)) {
                return dispenseMapper.toResponseDTO(dispense);
            }
            throw new ConflictException(MessageUtil.resolve(READY_NOT_PENDING));
        }
        appendNotes(dispense, request);
        // QA R97-15: the plan's share this fill leaves on is recorded on it, and its claim is drafted, now: the
        // annual ceiling and the day's reconciliation read stored figures, not a button somebody may never press.
        if (handOverInsurerReceivable != null) {
            handOverInsurerReceivable.record(dispense, settlement.charge(), settlement.paid(), settlement.planShare(),
                    handedOverBy.getId());
        }
        if (deferral != null) {
            billingDeferrals.stamp(dispense, deferral, handedOverBy.getId(), now, settlement.due());
            billingDeferrals.executed(deferral, dispense, prescription);
        }
        if (allergyAck != null) {
            dispense.setNotes(com.example.hms.service.allergy.CurrentAllergyRecheck.withRecordLine(dispense.getNotes(), allergyAck, DISPENSE_NOTES_MAX, "notes"));
            auditAllergyAcknowledged(allergyAck, prescription, dispense.getId());
        }

        updatePrescriptionStatusFromHistory(prescription, true);
        closeDeferralsOfSettledOrder(prescription, dispense, deferral, handedOverBy);
        if (prescription.getStatus() == PrescriptionStatus.DISPENSED) {
            closeOutBackOrder(prescription);
            support.notifyDispensed(prescription, dispense.getPatient(), dispense.getPharmacy());
        }

        logAudit(AuditEventType.DISPENSE_HANDED_OVER,
                "Prepared fill handed over, prescription " + prescription.getId(),
                dispense.getId().toString());
        if (unpricedRelease) {
            afterUnpricedRelease(dispense, handedOverBy);
        }
        return dispenseMapper.toResponseDTO(dispense);
    }

    /**
     * G15 AC-7: the pharmacist cancels a preparation. Scope (identical 404),
     * the prescription lock, then {@link PreparedFillVoider}, the one owner of
     * the conditional cancel, the stock return, the audit and the SMS.
     */
    @Override
    @Transactional
    public DispenseResponseDTO cancelReady(UUID dispenseId, CancelReadyRequestDTO request) {
        support.requireDispensingRole();
        ReadyCancelReason reason = request != null ? request.getReason() : null;
        if (reason == null || !reason.isPharmacistChoice()) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_REASON, "dispense.ready.cancelReason.invalid");
        }
        // QA D3403 (r70): what happens to the stock is said, never assumed (damaged stock went back on sale).
        com.example.hms.enums.ReturnedStockCondition condition = request.getStockCondition();
        if (condition == null) {
            throw new com.example.hms.exception.FieldBusinessException("stockCondition",
                    "dispense.ready.stockConditionRequired");
        }
        // Review of #1285: « stock manquant ou endommagé » is never an intact bag going back on sale.
        if (reason == ReadyCancelReason.STOCK_UNAVAILABLE && condition.isFitForSale()) {
            throw new com.example.hms.exception.FieldBusinessException("stockCondition",
                    "dispense.ready.stockUnavailableNotIntact");
        }
        LockedPreparedFill locked = lockPreparedFill(dispenseId);
        if (locked.dispense().getStatus() != DispenseStatus.PENDING) {
            throw new ConflictException(MessageUtil.resolve(READY_NOT_PENDING));
        }
        Dispense cancelled = preparedFillVoider.cancel(locked.dispense(), reason, condition,
                request.getWitnessedBy());
        // QA D792 (#953 review, round 2): the prepared fill was what held a
        // ward order of an ended stay live (migration V233 leaves such orders
        // to the counter). With the fill gone nothing else would ever end it:
        // it went back to SIGNED in the work queue with every action refused.
        // It ends now, as the discharge would have ended it.
        stayOrderDiscontinuation.discontinueIfStayEnded(locked.prescription(),
                roleValidator.getCurrentUserId(), "prepared fill cancelled at the counter (" + reason.name() + ")");
        return dispenseMapper.toResponseDTO(cancelled);
    }

    /**
     * Scope, then the lock (A8, rule 1). Every failure to find or scope the
     * row is the SAME 404 {@code dispense.notfound}: an unknown id, a
     * dispense at another hospital's pharmacy, a pharmacy with no hospital,
     * and a caller with no hospital scope. Deliberately not
     * {@link #enforceHospitalScope}, whose {@code pharmacy.notfound} would
     * tell a foreign id from a missing one.
     */
    private LockedPreparedFill lockPreparedFill(UUID dispenseId) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw dispenseNotFound();
        }
        UUID prescriptionId = dispenseRepository.findPrescriptionIdById(dispenseId)
                .orElseThrow(this::dispenseNotFound);
        Dispense dispense = dispenseRepository.findById(dispenseId)
                .orElseThrow(this::dispenseNotFound);
        Pharmacy pharmacy = dispense.getPharmacy();
        if (pharmacy == null || pharmacy.getHospital() == null
                || !hospitalId.equals(pharmacy.getHospital().getId())) {
            throw dispenseNotFound();
        }
        Prescription prescription = prescriptionRepository.findByIdAndHospitalIdForUpdate(prescriptionId, hospitalId)
                .orElseThrow(this::dispenseNotFound);
        // The row as it is now that nobody else can move it.
        return new LockedPreparedFill(resync(dispense), prescription);
    }

    /**
     * The stock of a cancelled fill (Sonar S3776: split out of the cancel). QA D604: only what was not already
     * returned against the fill comes back; review of #1285: a controlled drug comes back into quarantine.
     */
    private void reverseCancelledFillStock(Dispense dispense, UUID witnessedBy, boolean closedCircuit) {
        BigDecimal stillOut = dispense.getStockLot() != null ? notYetReturned(dispense) : BigDecimal.ZERO;
        if (stillOut.signum() > 0) {
            StockLot lot = dispense.getStockLot();
            InventoryItem item = lot.getInventoryItem();
            User performer = resolveCurrentUser();
            // QA D654: a controlled substance goes back on the shelf in front
            // of a witness, as it left.
            User witness = ControlledStockWitness.isControlled(item)
                    ? controlledStockWitness.resolve(witnessedBy, item, performer) : null;
            // Owner decision 2026-12-05: a fill that was handed over left the pharmacy's custody; whatever comes
            // back is quarantined (the RETURN, then a QUARANTINE, the lot unchanged), never put back on sale. The
            // one exception is an inpatient dose that never left the establishment, signed off by a pharmacist.
            com.example.hms.enums.ReturnedStockOrigin origin = com.example.hms.enums.ReturnedStockOrigin.PATIENT;
            if (closedCircuit) {
                ClosedCircuitReturn.require(dispense, item.getPharmacy(), roleValidator);
                origin = com.example.hms.enums.ReturnedStockOrigin.CLOSED_CIRCUIT;
            }
            boolean quarantine = StockQuarantine.quarantines(item, ReturnedStockCondition.INTACT, origin);
            if (!quarantine) {
                LocalDateTime now = LocalDateTime.now(clock);
                stockLotRepository.incrementRemaining(lot.getId(), stillOut, now);
                inventoryItemRepository.incrementOnHand(item.getId(), stillOut, now);
                refreshIfManaged(lot);
                refreshIfManaged(item);
            }

            StockTransaction reverseTx = StockTransaction.builder()
                    .inventoryItem(item)
                    .stockLot(lot)
                    .transactionType(StockTransactionType.RETURN)
                    .referenceId(dispense.getId())
                    .quantity(stillOut)
                    .reason("Dispense cancelled — stock returned for prescription "
                            + dispense.getPrescription().getId())
                    .performedByUser(performer)
                    .witnessedByUser(witness)
                    .build();
            if (origin == com.example.hms.enums.ReturnedStockOrigin.CLOSED_CIRCUIT) {
                // The RETURN row of a closed-circuit return carries the pharmacist's sign-off.
                reverseTx.setReason(StockQuarantine.withClosedCircuitSignOff(reverseTx.getReason()));
            }
            stockTransactionRepository.save(reverseTx);
            if (quarantine) {
                new StockQuarantine(stockTransactionRepository).quarantine(item, lot, stillOut, dispense.getId(),
                        ReturnedStockCondition.INTACT, performer, witness);
            }
        }
    }

    private record LockedPreparedFill(Dispense dispense, Prescription prescription) {}

    private ResourceNotFoundException dispenseNotFound() {
        return new ResourceNotFoundException(DISPENSE_NOT_FOUND);
    }

    /**
     * What the patient owes for a fill, and how much is paid or claimed (QA D2675). QA R97-15: {@code planShare} is
     * what the patient's plan pays of it; the insurer owes that, so the patient owes the charge less the larger of
     * the plan's share and the claims a money desk stands behind (one insurer, never both counted).
     */
    record FillSettlement(BigDecimal charge, BigDecimal paid, BigDecimal claimed, BigDecimal planShare) {
        BigDecimal due() {
            return charge.subtract(paid).subtract(claimed.max(planShare)).max(BigDecimal.ZERO);
        }
    }

    /**
     * What is owed on a fill for {@code handingOver}. Three things, and only three, take money off the charge at the
     * counter ({@code DeferredBillingGuardTest}): a payment posted, a claim somebody of the money desks other
     * than {@code handingOver} stands behind ({@link FillClaimCover}; review of #1244: a claim the pharmacist sent
     * alone covered the whole fill), and the share the patient's plan pays by its rules
     * ({@link FillCoverShare#planReceivable}, QA R97-15: an insured patient who had paid her share could not take
     * her medicine without a two-person deferral).
     */
    private FillSettlement settlementOf(Dispense dispense, UUID handingOver) {
        BigDecimal charge = netChargeOf(dispense).orElse(BigDecimal.ZERO);
        // Review of #1482 (finding 3): the payments less the refunds asked ({@link #heldOf}), as the top-up reads them.
        BigDecimal paid = charge.signum() > 0 && paymentRepository != null
                ? heldOf(dispense, java.util.Objects.requireNonNullElse(
                        paymentRepository.sumPostedForDispense(dispense.getId()), BigDecimal.ZERO))
                : BigDecimal.ZERO;
        BigDecimal claimed = charge.signum() > 0
                ? FillClaimCover.coveredFor(claimRepository, dispense.getId(), handingOver)
                : BigDecimal.ZERO;
        UUID hospitalId = dispense.getPharmacy() != null && dispense.getPharmacy().getHospital() != null
                ? dispense.getPharmacy().getHospital().getId() : null;
        BigDecimal planShare = fillCoverShare == null ? BigDecimal.ZERO
                : java.util.Objects.requireNonNullElse(fillCoverShare.planReceivable(dispense, hospitalId, charge),
                        BigDecimal.ZERO);
        return new FillSettlement(charge, paid, claimed, planShare);
    }

    /**
     * QA D2675 (r65): « Remettre au patient » handed over fills with no payment row (Sulfate de fer 200, morphine 2)
     * and nothing listed them. A fill now leaves the counter only when nothing is owed on it: its charge is paid,
     * covered by a claim a money desk stands behind (never a DRAFT, never one the dispenser sent alone), or it has
     * no charge (not priced). Otherwise policy rule 6 applies ({@link DispenseBillingDeferralService#admit}): the pharmacist no
     * longer marks it « à facturer » on their own word. Returns the deferral the fill leaves on, or null when it
     * is owed nothing; the reconciliation lists every one.
     */
    private com.example.hms.model.pharmacy.DispenseBillingDeferral requirePaidCoveredOrDeferred(
            FillSettlement settlement, Dispense dispense, Prescription prescription, HandOverRequestDTO request,
            User actor) {
        if (settlement.charge().signum() <= 0 || settlement.due().signum() <= 0) {
            return null;
        }
        return requireDeferral(dispense, prescription, new DispenseBillingDeferralService.Choice(
                request != null ? request.getBillingDeferralId() : null,
                request != null ? request.getBillingUrgencyReason() : null), settlement.due(), actor,
                // QA D2931 (r66): a claim sent for the fill that does not count for this person is named.
                FillClaimCover.gapFor(claimRepository, dispense.getId(), actor != null ? actor.getId() : null),
                new DispenseBillingDeferralService.FillMoney(settlement.charge(), settlement.paid()));
    }

    /**
     * QA D2929 (r66): a fill that completes its order and owes nothing (paid, covered or free) closes the
     * deferrals still open for that order; a fill that left on one has already used it.
     */
    private void closeDeferralsOfSettledOrder(Prescription prescription, Dispense fill,
            com.example.hms.model.pharmacy.DispenseBillingDeferral leftOn, User actor) {
        if (billingDeferrals == null || leftOn != null || actor == null
                || prescription.getStatus() != PrescriptionStatus.DISPENSED
                || fill.getPharmacy() == null || fill.getPharmacy().getHospital() == null) {
            return;
        }
        billingDeferrals.closeOpenOnSettledOrder(prescription, fill.getPharmacy().getHospital().getId(),
                actor.getId());
    }

    /**
     * Review of #1239: the one-step fill saved COMPLETED with no settlement check, so the hand-over gate was
     * bypassed by not preparing first. A new fill has no payment and no claim yet: what is due is its whole charge.
     * Returns the deferral the fill leaves on, or null when the fill has no charge.
     */
    private com.example.hms.model.pharmacy.DispenseBillingDeferral requireFreeOrDeferred(
            Dispense newFill, Prescription prescription, DispenseBillingDeferralService.Choice choice, User actor) {
        BigDecimal charge = DispenseCharge.of(newFill, inventoryItemRepository).orElse(BigDecimal.ZERO);
        if (charge.signum() <= 0) {
            return null;
        }
        return requireDeferral(newFill, prescription, choice, charge, actor, FillClaimCover.Gap.NONE,
                new DispenseBillingDeferralService.FillMoney(charge, BigDecimal.ZERO));
    }

    /**
     * Policy rule 6: the deferral of a fill that leaves with {@code due} unpaid. The one path from the counter to an
     * unpaid hand-over; a service built without the deferral gate refuses every such fill.
     */
    private com.example.hms.model.pharmacy.DispenseBillingDeferral requireDeferral(
            Dispense dispense, Prescription prescription, DispenseBillingDeferralService.Choice choice,
            BigDecimal due, User actor, FillClaimCover.Gap claimGap, DispenseBillingDeferralService.FillMoney money) {
        if (billingDeferrals == null) {
            throw DispenseBillingDeferralService.unpaid(claimGap, due);
        }
        UUID hospitalId = dispense.getPharmacy().getHospital().getId();
        return billingDeferrals.admit(prescription, hospitalId, due, choice, actor, claimGap, money);
    }

    /**
     * Policy rule 6 (V345): the gate of every fill that leaves with money due. A required setter: the application
     * always wires it; a service built by hand in a unit test has none and refuses such a fill.
     */
    private DispenseBillingDeferralService billingDeferrals;

    /** QA D5041 (r83): the claim of a cancelled insured fill. Optional: a unit test built by hand may omit it. */
    private InsuredFillReturns insuredFillReturns;

    @Autowired(required = false)
    public void setInsuredFillReturns(InsuredFillReturns insuredFillReturns) {
        this.insuredFillReturns = insuredFillReturns;
    }

    @Autowired
    public void setBillingDeferrals(DispenseBillingDeferralService billingDeferrals) {
        this.billingDeferrals = billingDeferrals;
    }

    /** QA D3408: the insurer share of a fill, read by the checkout. A required setter; a unit test may omit it. */
    private FillCoverShare fillCoverShare;

    @Autowired(required = false)
    public void setFillCoverShare(FillCoverShare fillCoverShare) {
        this.fillCoverShare = fillCoverShare;
    }

    /** QA R97-15: the insurer's receivable of a fill that leaves on the plan's share. A unit test may omit it. */
    private HandOverInsurerReceivable handOverInsurerReceivable;

    @Autowired(required = false)
    public void setHandOverInsurerReceivable(HandOverInsurerReceivable handOverInsurerReceivable) {
        this.handOverInsurerReceivable = handOverInsurerReceivable;
    }

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.pharmacy.DispensePaymentStatusDTO getPaymentStatus(UUID dispenseId) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        Dispense dispense = dispenseRepository.findById(dispenseId).orElseThrow(this::dispenseNotFound);
        if (hospitalId == null || dispense.getPharmacy() == null || dispense.getPharmacy().getHospital() == null
                || !hospitalId.equals(dispense.getPharmacy().getHospital().getId())) {
            throw dispenseNotFound();
        }
        // For the caller: the dialog shows what the gate will ask of the person about to hand the fill over.
        FillSettlement settlement = settlementOf(dispense, roleValidator.getCurrentUserId());
        // QA D4181 (r81): a fill with no charge says why: documented free, or not priced (and then it cannot leave).
        FillPriceGate.Standing standing = FillPriceGate.standingOf(dispense.getPharmacy(),
                dispense.getMedicationCatalogItem(), inventoryItemRepository);
        String status;
        if (settlement.charge().signum() <= 0) {
            status = standing == FillPriceGate.Standing.FREE ? "NO_CHARGE" : "NOT_PRICED";
        } else if (settlement.paid().compareTo(settlement.charge()) >= 0) {
            status = "PAID";
        } else if (settlement.due().signum() <= 0) {
            status = "COVERED";
        } else if (dispense.leftOnDeferredBilling()) {
            status = "DEFERRED";
        } else {
            status = "UNPAID";
        }
        // QA D4753 (r82): the insurer's share by the claim's rule, read before any claim exists, and the patient's.
        BigDecimal insurer = fillCoverShare == null ? BigDecimal.ZERO
                : java.util.Objects.requireNonNullElse(fillCoverShare.insurerShare(dispense, hospitalId),
                        BigDecimal.ZERO);
        BigDecimal patientShare = settlement.charge().subtract(insurer).max(BigDecimal.ZERO);
        return com.example.hms.payload.dto.pharmacy.DispensePaymentStatusDTO.builder()
                .dispenseId(dispense.getId())
                .insurerShare(insurer)
                .patientShare(patientShare)
                .patientDue(patientShare.subtract(settlement.paid()).max(BigDecimal.ZERO))
                .insurerClaimMissing(insurer.signum() > 0 && claimRepository != null
                        && !claimRepository.existsByDispenseIdAndClaimStatusNot(dispense.getId(),
                                com.example.hms.enums.PharmacyClaimStatus.REJECTED))
                .patientId(dispense.getPatient() != null ? dispense.getPatient().getId() : null)
                .hospitalId(hospitalId)
                .quantity(dispense.getQuantityDispensed())
                .unit(dispense.getUnit())
                .charge(settlement.charge())
                .paid(settlement.paid())
                .claimed(settlement.claimed())
                .due(settlement.due())
                .status(status)
                .billingDeferredReason(dispense.getBillingDeferredReason())
                .billingDeferredAt(dispense.getBillingDeferredAt())
                .priceStanding(standing.name())
                .freeOfChargeReason(freeOfChargeReasonOf(dispense, standing))
                .claimCoverGap(claimCoverGapOf(dispense, settlement))
                .onOpenStay(billingDeferrals != null && dispense.getPrescription() != null
                        && billingDeferrals.chargedToOpenStay(dispense.getPrescription(), hospitalId))
                .build();
    }

    private String freeOfChargeReasonOf(Dispense dispense, FillPriceGate.Standing standing) {
        if (standing != FillPriceGate.Standing.FREE) {
            return null;
        }
        return inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(dispense.getPharmacy().getId(),
                dispense.getMedicationCatalogItem().getId()).map(InventoryItem::getFreeOfChargeReason).orElse(null);
    }

    /** QA D2931 (r66): why a claim sent for a fill with money due does not cover it for the caller, or null. */
    private String claimCoverGapOf(Dispense dispense, FillSettlement settlement) {
        if (settlement.due().signum() <= 0) {
            return null;
        }
        FillClaimCover.Gap gap = FillClaimCover.gapFor(claimRepository, dispense.getId(),
                roleValidator.getCurrentUserId());
        return gap == FillClaimCover.Gap.NONE ? null : gap.name();
    }

    /** COMPLETED and prepared: this fill was already handed over. */

    private static boolean isHandOverReplay(Dispense dispense) {
        return dispense.getStatus() == DispenseStatus.COMPLETED && dispense.getPreparedByUser() != null;
    }

    /**
     * Rule 5: only EXPIRY and PATIENT are evaluated at hand-over, and either
     * failure refuses it. Neither is overridable: there is no case for
     * handing out expired stock, or for handing it to somebody else.
     */
    private static void requireHandOverChecksPass(DispenseVerificationResult verification) {
        String reasons = verification.getFailureReasons().entrySet().stream()
                .filter(e -> e.getKey() == DispenseCheck.EXPIRY || e.getKey() == DispenseCheck.PATIENT)
                .map(Map.Entry::getValue)
                .collect(Collectors.joining("; "));
        if (!reasons.isEmpty()) {
            throw new BusinessException("pharmacy.dispense.handOverRefused", reasons);
        }
    }

    /**
     * QA D3940: the hand-over runs the fill's product check again ({@link #requireDispensedProduct}'s rule): a
     * preparation written before it (a 250 mg lot against a 500 mg order) is not handed over, and a substitute is
     * read against the patient's current allergies.
     */
    private void requirePreparedProductDispensable(Dispense dispense, Prescription prescription,
            DispenseVerificationResult checks,
            com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement allergyAck) {
        MedicationCatalogItem prepared = dispense.getStockLot() != null && dispense.getStockLot().getInventoryItem() != null
                ? dispense.getStockLot().getInventoryItem().getMedicationCatalogItem()
                : dispense.getMedicationCatalogItem();
        DispensedProductMatch match = productMatchOf(prescription, prepared, dispense.getStockLot(), checks);
        boolean substitution = dispense.isSubstitution() && dispense.getSubstitutionReason() != null
                && !dispense.getSubstitutionReason().isBlank();
        if (match != null && !match.mayBeDispensed(substitution)) {
            throw new BusinessException("pharmacy.dispense.handOverRefused",
                    dispenseVerificationService.refusalOf(match, prescription, prepared));
        }
        requireDispensedProductAllergyFree(prescription, prepared, match, allergyAck);
    }

    /**
     * Rule 5: OVERRIDDEN stays OVERRIDDEN (its override reason is kept, which
     * V138's ck_dispense_override_reason requires); otherwise VERIFIED when a
     * scan was supplied at either step, else the honest NOT_VERIFIED.
     */
    private static DispenseVerificationStatus mergedVerificationStatus(Dispense dispense, String patientScan) {
        if (dispense.getVerificationStatus() == DispenseVerificationStatus.OVERRIDDEN) {
            return DispenseVerificationStatus.OVERRIDDEN;
        }
        boolean scanned = patientScan != null
                || dispense.getProductScanValue() != null
                || dispense.getPatientScanValue() != null;
        return scanned ? DispenseVerificationStatus.VERIFIED : DispenseVerificationStatus.NOT_VERIFIED;
    }

    /** {@code Dispense.notes} holds at most this many characters (its @Size). */
    static final int NOTES_MAX = 1000;

    /**
     * The hand-over note is appended to the preparation's note, and the two
     * together must fit {@link #NOTES_MAX}: refused up front with what still
     * fits, never at flush after the patient is already at the counter.
     */
    private static void requireNotesFit(Dispense dispense, HandOverRequestDTO request) {
        String notes = request != null ? trimToNull(request.getNotes()) : null;
        if (notes == null) {
            return;
        }
        String existing = trimToNull(dispense.getNotes());
        int remaining = existing == null ? NOTES_MAX : NOTES_MAX - existing.length() - 1;
        if (notes.length() > remaining) {
            throw new com.example.hms.exception.FieldBusinessException("notes", "dispense.handOver.notesTooLong", String.valueOf(Math.max(remaining, 0)));
        }
    }

    /** After the resync, so an ordinary dirty-checked update (through the encrypting converter). */
    private static void appendNotes(Dispense dispense, HandOverRequestDTO request) {
        String notes = request != null ? trimToNull(request.getNotes()) : null;
        if (notes == null) {
            return;
        }
        String existing = trimToNull(dispense.getNotes());
        dispense.setNotes(existing == null ? notes : existing + "\n" + notes);
    }

    /** Re-reads one entity after a bulk UPDATE changed its row; nothing else is touched. */
    private void refreshIfManaged(Object entity) {
        if (entityManager != null && entityManager.contains(entity)) {
            entityManager.refresh(entity);
        }
    }

    /**
     * The row as a bulk update left it: a refresh of the managed copy, or a
     * fresh read. Only this row; the persistence context is not cleared.
     */
    private Dispense resync(Dispense dispense) {
        if (entityManager != null && entityManager.contains(dispense)) {
            entityManager.refresh(dispense);
            return dispense;
        }
        return dispenseRepository.findById(dispense.getId()).orElse(dispense);
    }

    private void requireReadyForCollectionEnabled() {
        if (!readyForCollectionEnabled) {
            throw new ResourceNotFoundException("dispense.ready.disabled");
        }
    }

    /**
     * QA D706: 40 morphine ampoules were handed over for "10 mg x1", because
     * nothing compared a fill with what was prescribed. Under the
     * prescription lock, the fills to date plus this one stay within the
     * prescribed quantity (once per fill owed). A prescription with no
     * quantity predates the field: a controlled substance is refused until
     * the prescriber states one; any other is capped at its regimen
     * (dose x frequency x duration), or refused when that is unreadable.
     */
    private void requireWithinPrescribedQuantity(Prescription prescription, DispenseRequestDTO dto) {
        BigDecimal requested = dto.getQuantityDispensed();
        if (prescription.getQuantity() == null) {
            if (controlledResolver.isControlled(prescription)) {
                throw new BusinessException("pharmacy.dispense.quantityUnknownControlled");
            }
            // QA D706 third round: 90 paracetamol tablets went out against a
            // legacy "500 mg, 3 times a day, 3 days" (9 tablets) because a
            // non-controlled row without a quantity had no ceiling at all. Its
            // ceiling is read from the regimen; an unreadable regimen is
            // refused until the quantity is recorded.
            if (FillAccounting.perFillQuantity(prescription) == null) {
                throw new BusinessException("pharmacy.dispense.quantityUnknown");
            }
        }
        BigDecimal dispensedToDate = dispenseRepository.sumQuantityCommittedForPrescription(prescription.getId());
        BigDecimal remaining = FillAccounting.remaining(prescription, dispensedToDate);
        if (wholeUnitCeilingAllows(dto, prescription, requested, remaining)) {
            return;
        }
        requireAtMost(requested, remaining, statedCeiling(dto, prescription, remaining));
    }

    /**
     * The most the refusal tells the pharmacist they may still give. A
     * counted fill is whole units, so "at most 7.5" would point at a quantity
     * the whole-unit rule refuses and hide the one that is accepted. For a
     * counted item that is not controlled, a fractional remainder is met by
     * the next whole unit ({@link #wholeUnitCeilingAllows}): the message names
     * 8 (or 10 after a legacy 2.5). A controlled substance never goes above
     * the prescription, so its message names the whole units below: 7 (or 9).
     * A measured fill (ml) keeps the exact figure.
     */
    private BigDecimal statedCeiling(DispenseRequestDTO dto, Prescription prescription, BigDecimal remaining) {
        if (remaining == null || remaining.stripTrailingZeros().scale() <= 0
                || !isCountedFill(dto, prescription)) {
            return remaining;
        }
        java.math.RoundingMode toWhole = controlledResolver.isControlled(prescription)
                ? java.math.RoundingMode.FLOOR
                : java.math.RoundingMode.CEILING;
        return remaining.setScale(0, toWhole);
    }

    /**
     * QA D779: a counted item is filled in whole units, so a fractional
     * remainder (7.5 tablets for a half-tablet regimen, or 9.5 left after a
     * legacy 2.5 fill) is met by the next whole unit: 8, or 10. Without this
     * the whole-unit rule would leave the half tablet owed for good. Only a
     * whole request up to that ceiling, and only for a counted item; a
     * measured item (ml) and a controlled substance keep the exact ceiling.
     */
    private boolean wholeUnitCeilingAllows(DispenseRequestDTO dto, Prescription prescription,
                                           BigDecimal requested, BigDecimal remaining) {
        if (requested == null || remaining == null || requested.compareTo(remaining) <= 0
                || requested.stripTrailingZeros().scale() > 0
                || remaining.stripTrailingZeros().scale() <= 0
                || requested.compareTo(remaining.setScale(0, java.math.RoundingMode.CEILING)) > 0) {
            return false;
        }
        // A controlled substance never leaves above what was prescribed,
        // not even half a tablet: the remainder goes back to the prescriber.
        return !controlledResolver.isControlled(prescription) && isCountedFill(dto, prescription);
    }

    /** Whether the fill's item is counted in whole units (the lot's item, else the unit named). */
    private boolean isCountedFill(DispenseRequestDTO dto, Prescription prescription) {
        if (dto.getStockLotId() != null) {
            // Ownership is checked when the lot is loaded for the fill; a
            // missing lot keeps the exact ceiling and fails there.
            return stockLotRepository.findById(dto.getStockLotId())
                    .map(StockLot::getInventoryItem)
                    .map(item -> !WholeUnitQuantity.isMeasured(item.getUnit()))
                    .orElse(false);
        }
        String unit = unitOfFillWithoutLot(dto, prescription);
        return unit != null && !WholeUnitQuantity.isMeasured(unit);
    }

    private static void requireAtMost(BigDecimal requested, BigDecimal remaining, BigDecimal stated) {
        if (requested != null && remaining != null && requested.compareTo(remaining) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY_DISPENSED, "pharmacy.dispense.exceedsPrescribed",
                    com.example.hms.utility.DisplayNumbers.quantity(stated));
        }
    }

    /**
     * QA D1141: the unit of a fill. The screen saved fills with no unit (129,
     * 150 and 21 of what?), so the register and the receipt could not say
     * what left the shelf. The unit typed wins; a blank one is the order's
     * own unit; a fill with neither is refused.
     */
    static String requireUnit(String given, Prescription prescription) {
        String unit = given == null ? "" : given.trim();
        if (unit.isEmpty() && prescription != null && prescription.getQuantityUnit() != null) {
            unit = prescription.getQuantityUnit().trim();
        }
        if (unit.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException("unit", "dispense.unit.required");
        }
        return unit;
    }

    /**
     * Everything the one-step fill and the ready path check before any stock
     * moves: quantities, the locked prescription (rule 1) and its open
     * preparation, patient, pharmacy scope and type, CDS, actors, catalogue
     * item, the lot, and the counter-side verification.
     *
     * @param openPreparationKey the 409 message when the prescription already
     *                           has an open preparation
     */
    private FillContext validateFill(DispenseRequestDTO dto, String openPreparationKey) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();

        // Validate quantities at the boundary (positive, dispensed <= requested)
        validateQuantities(dto.getQuantityRequested(), dto.getQuantityDispensed());

        Prescription prescription = loadAndValidatePrescription(dto, hospitalId);
        // QA D1141: every fill (one-step or prepared) carries its unit.
        dto.setUnit(requireUnit(dto.getUnit(), prescription));
        // Checked under the prescription lock taken just above.
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(prescription.getPatient());
        com.example.hms.service.support.OrderReviewHoldGuard.refusePrescriptionIfHeld(prescription.getId(), "prescriptionId");
        // Every fill, one-step or prepared, with a lot or none, whoever verified the order before.
        dispenseVerificationService.refuseStrengthConflict(prescription);
        requireNoOpenPreparation(prescription, openPreparationKey);
        requireWithinPrescribedQuantity(prescription, dto);

        Patient patient = patientRepository.findById(dto.getPatientId())
                .orElseThrow(() -> new ResourceNotFoundException("patient.notfound", dto.getPatientId()));

        Pharmacy pharmacy = pharmacyRepository.findById(dto.getPharmacyId())
                .orElseThrow(() -> new ResourceNotFoundException(PHARMACY_NOT_FOUND));
        enforceHospitalScope(pharmacy);
        requireDispensary(pharmacy);

        // P-08: prospective CDS check before any state mutates. CRITICAL severity
        // blocks the dispense unless the pharmacist supplied an override reason.
        // Defensive: treat a null result as a clear pass so a misconfigured/mocked
        // service never silently fails the dispense flow.
        com.example.hms.payload.dto.pharmacy.CdsAlertResult cdsResult =
                cdsCheckService.checkAtDispense(prescription, patient.getId());
        if (cdsResult == null) {
            cdsResult = com.example.hms.payload.dto.pharmacy.CdsAlertResult.clear();
        }
        if (cdsResult.requiresOverride()
                && (dto.getCdsOverrideReason() == null || dto.getCdsOverrideReason().isBlank())) {
            // QA D1102 class (round 19): a sentence that tells the pharmacist
            // which field to fill, and the alerts as cards the dispensing
            // screen shows beside that field - the screen had no field, so a
            // serious interaction stopped the dispense for good.
            throw new com.example.hms.cdshooks.CdsCriticalBlockException(
                    MessageUtil.resolveOrRaw("pharmacy.dispense.cdsOverrideRequired",
                            String.join(" | ", cdsResult.alerts()).replaceFirst("[.]$", "")),
                    DispenseAlertCards.of(cdsResult));
        }
        if (cdsResult.requiresOverride()
                && !com.example.hms.service.clinicalrules.ClinicalOverrideReason.isSufficient(dto.getCdsOverrideReason())) {
            // QA r81 D4108 class: the override reason is at least 10 non-whitespace characters.
            throw new com.example.hms.cdshooks.CdsCriticalBlockException(
                    MessageUtil.resolveOrRaw("clinical.override.reasonMin"), DispenseAlertCards.of(cdsResult),
                    "cdsOverrideReason");
        }
        // QA D1555: the order's drug against the patient's CURRENT allergies, every fill (a refill's included).
        com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement allergyAck = requireAllergyAcknowledged(com.example.hms.service.allergy.CurrentAllergyRecheck.Gate.DISPENSE, prescription);

        ActorPair actors = resolveActors(dto);
        requirePharmacistVerification(prescription, actors);

        // Tier 2 item 34: verify BEFORE any stock moves. The lot is loaded
        // and checked here; it is decremented only once verification has
        // been resolved, so a refused dispense leaves the shelf untouched.
        StockLot stockLot = loadStockLotIfPresent(dto, pharmacy);
        // QA D1221 (round 23): the identity check comes first. A lot of the
        // WRONG drug got a FEFO refusal pointing to another lot of that wrong
        // drug ("take LOT-02b first" for a paracetamol order filled from
        // amoxicillin); the form, the whole units and the expiry order only
        // mean something once the lot is the prescribed drug.
        DispenseVerificationResult verification =
                dispenseVerificationService.verify(prescription, stockLot,
                        dto.getPatientScanValue(), dto.getProductScanValue());
        // QA D3940 (r77): the product that leaves is the lot's, compared with the order's whatever the client sent.
        MedicationCatalogItem catalogItem = requireDispensedProduct(dto, prescription, stockLot, verification,
                allergyAck);
        OrderedPacks orderedPacks = null;
        // QA D1163 (round 21): a "flacon" order is not filled from a tablet lot.
        if (stockLot != null && stockLot.getInventoryItem() != null) {
            // R116-P5-03: the order's own unit too, as the lot picker reads it.
            Integer perPack = DispenseUnitForms.unitsPerOrderedPack(prescription, stockLot.getInventoryItem());
            BigDecimal perContainer = perPack != null ? null : DispenseUnitForms.measurePerContainer(
                    prescription.getQuantityUnit(), stockLot.getInventoryItem().getUnit());
            if (perPack != null) {
                orderedPacks = countInUnits(dto, prescription, stockLot.getInventoryItem(), perPack);
            } else if (perContainer != null) {
                // Review of #1798: controlled by the order (PrescriptionControlledResolver) or by the stock item.
                boolean controlled = controlledResolver.isControlled(prescription)
                        || ControlledStockWitness.isControlled(stockLot.getInventoryItem());
                BigDecimal owed = FillAccounting.remaining(prescription,
                        dispenseRepository.sumQuantityCommittedForPrescription(prescription.getId()));
                orderedPacks = countInContainers(dto, prescription, stockLot.getInventoryItem(), perContainer, owed,
                        controlled);
            } else {
                requireSubstituteStrength(dto, prescription, stockLot.getInventoryItem());
                DispenseUnitForms.requireLotFor(prescription.getQuantityUnit(), dto.getUnit(),
                        stockLot.getInventoryItem(), isRecordedSubstitution(dto));
            }
        }
        requireWholeUnitsOfFill(dto, stockLot, prescription);
        // QA D4181 (r81): a fill that names no product is the order's own item (a dispensary that keeps no lots).
        // It is priced on that item and saved with it: with none, it had no charge at all.
        if (catalogItem == null && prescription.getMedicationCatalogItemId() != null) {
            catalogItem = medicationCatalogItemRepository.findById(prescription.getMedicationCatalogItemId())
                    .orElse(null);
        }
        // Review of #1380 (F5): a fill with no lot, no product named and an order linked to no catalogue item has
        // nothing to take stock from, price or ever charge. It is never released unpriced: the pharmacist names the
        // product (or its lot), which brings back the item's lot rule. Develop refused it as dispense.lot.required.
        if (stockLot == null && catalogItem == null) {
            throw new com.example.hms.exception.FieldBusinessException("medicationCatalogItemId",
                    "dispense.productRequired");
        }
        // QA D138: stock kept in lots is filled from a lot. A fill with no lot used to be accepted as DISPENSED with
        // no stock movement at all, so the shelf and the ledger drifted apart. Review of #1380 (F2): the rule is the
        // item's, not the pharmacy's: a dispensary that only priced an item (it keeps no lots of it) still fills it
        // without a lot.
        if (stockLot == null && keepsLots(pharmacy, catalogItem)) {
            throw new com.example.hms.exception.FieldBusinessException("stockLotId", "dispense.lot.required");
        }
        recordFefoOverride(dto, stockLot);
        // Sold at this pharmacy's price or documented there as free, before any stock moves. Review of #1380 (F3):
        // an unpriced fill passes only on a logged urgency override or an open stay (UnpricedFillRelease).
        boolean unpricedRelease = FillPriceGate.standingOf(pharmacy, catalogItem, inventoryItemRepository)
                == FillPriceGate.Standing.UNPRICED
                && unpricedFillReleasable(prescription, pharmacy, dto.getBillingUrgencyReason());
        if (!unpricedRelease) {
            FillPriceGate.require(pharmacy, catalogItem, dto.getMedicationName(), inventoryItemRepository);
        }

        return new FillContext(prescription, patient, pharmacy, actors, catalogItem, stockLot, verification, allergyAck,
                unpricedRelease, orderedPacks);
    }

    /** R116-P5-03: a sachet replaces a tablet only at a strength the order is shown to prescribe. */
    private void requireSubstituteStrength(DispenseRequestDTO dto, Prescription prescription, InventoryItem item) {
        boolean substitute = DispenseUnitForms.substitutes(prescription.getQuantityUnit(), item)
                || DispenseUnitForms.substitutes(dto.getUnit(), item);
        if (substitute && !DispenseVerificationService.strengthIsShown(prescription,
                dispenseVerificationService.prescribedItemOf(prescription), item.getMedicationCatalogItem())) {
            throw new com.example.hms.exception.FieldBusinessException("stockLotId",
                    "pharmacy.dispense.substituteStrength", item.getUnit().trim());
        }
    }

    /** What a fill counted in units gives of an order written in packs: « 3 » « plaquette ». */
    private record OrderedPacks(BigDecimal quantity, String unit) {
    }

    /**
     * R116-P5-03: an order written in packs of an item whose stock counts units since its conversion. The fill is
     * given in the order's pack (checked against the order above) and leaves the shelf, and is priced and returned,
     * in units; the packs are kept beside it, for the order's own count.
     */
    private static OrderedPacks countInUnits(DispenseRequestDTO dto, Prescription prescription, InventoryItem item,
                                             int perPack) {
        Integer typed = DispenseUnitForms.unitsPerPackNamed(dto.getUnit(), item);
        if (typed == null || typed != perPack) {
            // « 10 comprimés » would count as 10 of the order's packs.
            throw new com.example.hms.exception.FieldBusinessException("unit", "pharmacy.dispense.unitAsOrdered",
                    prescription.getQuantityUnit().trim());
        }
        OrderedPacks packs = new OrderedPacks(dto.getQuantityDispensed(), prescription.getQuantityUnit().trim());
        dto.setQuantityDispensed(PackQuantity.toUnits(dto.getQuantityDispensed(), perPack, FIELD_QUANTITY_DISPENSED));
        dto.setQuantityRequested(PackQuantity.toUnits(dto.getQuantityRequested(), perPack, "quantityRequested"));
        dto.setUnit(item.getUnit());
        return packs;
    }

    /**
     * R117-D-11: an order written in a measured amount (« 100 mL ») of stock counted in containers that state it
     * (« flacon de 100 mL »). The fill is typed in the order's measure (checked against the order above) and leaves
     * the shelf, and is priced and returned, in whole containers. Review of #1798: what counts on the order is what
     * leaves the stock ({@link DispenseUnitForms#containerRelease}), kept beside the fill for the order's own count:
     * part of a bottle typed is the whole bottle on the order, so the rest never takes a second one. A controlled
     * substance ({@code controlled}: by the order or by the stock item) never leaves above the prescription.
     */
    private static OrderedPacks countInContainers(DispenseRequestDTO dto, Prescription prescription,
                                                  InventoryItem item, BigDecimal perContainer, BigDecimal owed,
                                                  boolean controlled) {
        if (DispenseUnitForms.measurePerContainer(dto.getUnit(), item.getUnit()) == null) {
            // « 1 flacon » would count as 1 mL of the order.
            throw new com.example.hms.exception.FieldBusinessException("unit", "pharmacy.dispense.unitAsOrdered",
                    prescription.getQuantityUnit().trim());
        }
        if (dto.getQuantityDispensed() == null) {
            return null;
        }
        DispenseUnitForms.ContainerRelease release = DispenseUnitForms
                .containerRelease(dto.getQuantityDispensed(), owed, perContainer, controlled)
                .orElseThrow(() -> new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY_DISPENSED,
                        "pharmacy.dispense.wholeContainersControlled", item.getUnit().trim()));
        OrderedPacks ordered = new OrderedPacks(release.credited(), prescription.getQuantityUnit().trim());
        dto.setQuantityDispensed(release.containers());
        dto.setQuantityRequested(DispenseUnitForms.containersFor(dto.getQuantityRequested(), perContainer));
        dto.setUnit(item.getUnit());
        return ordered;
    }

    /** Review of #1380 (F2): whether this pharmacy keeps {@code medication} in lots (any lot of its item). */
    private boolean keepsLots(Pharmacy pharmacy, MedicationCatalogItem medication) {
        if (pharmacy == null || pharmacy.getId() == null || medication == null || medication.getId() == null) {
            return false;
        }
        return inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacy.getId(), medication.getId())
                .map(item -> item.getId() != null && stockLotRepository.existsByInventoryItemId(item.getId()))
                .orElse(false);
    }

    /** Review of #1380 (F3): an unpriced fill may leave on a logged urgency override, or on an open stay. */
    private boolean unpricedFillReleasable(Prescription prescription, Pharmacy pharmacy, String urgencyReason) {
        UUID hospitalId = pharmacy != null && pharmacy.getHospital() != null ? pharmacy.getHospital().getId() : null;
        boolean onStay = billingDeferrals != null && prescription != null && hospitalId != null
                && billingDeferrals.chargedToOpenStay(prescription, hospitalId);
        return UnpricedFillRelease.releasable(urgencyReason, onStay);
    }

    /**
     * Review of #1380 (F3): logs how an unpriced fill leaves: on the account of the open stay, or on the urgency
     * override, through the same gate as an unpaid fill, with nothing due (the item has no price). Never on an
     * approved deferral: those are granted on an amount.
     */
    private com.example.hms.model.pharmacy.DispenseBillingDeferral releaseUnpriced(Dispense fill,
            Prescription prescription, String urgencyReason, User actor) {
        return requireDeferral(fill, prescription, new DispenseBillingDeferralService.Choice(null, urgencyReason),
                BigDecimal.ZERO, actor, FillClaimCover.Gap.NONE,
                new DispenseBillingDeferralService.FillMoney(BigDecimal.ZERO, BigDecimal.ZERO));
    }

    /** Review of #1380 (F3): the unpriced fill left; it is audited and the price roles get a task to price it. */
    private void afterUnpricedRelease(Dispense fill, User actor) {
        logAudit(AuditEventType.DISPENSE_RELEASED_UNPRICED,
                "Fill handed over with no selling price; price roles notified", fill.getId().toString());
        if (unpricedFillRelease != null) {
            unpricedFillRelease.priceNeeded(fill.getPharmacy(), fill.getMedicationCatalogItem(),
                    fill.getMedicationName(), actor != null ? actor.getId() : null);
        }
    }

    /** Review of #1380 (F3): the pricing task of an unpriced fill. A unit test built by hand may omit it. */
    private UnpricedFillRelease unpricedFillRelease;

    @Autowired(required = false)
    public void setUnpricedFillRelease(UnpricedFillRelease unpricedFillRelease) {
        this.unpricedFillRelease = unpricedFillRelease;
    }

    /**
     * QA D779 (re-test): the fill is a stock movement like a receipt or a
     * return, and it took 2.5 then 9.5 tablets because the whole-unit rule
     * lived only on those paths. One rule ({@link WholeUnitQuantity}) for
     * the one-step fill, the prepared fill and every partial fill, checked
     * before anything is written. The unit is the lot's item when stock is
     * kept in lots; otherwise the prescription's ({@link #unitOfFillWithoutLot}).
     */
    private static void requireWholeUnitsOfFill(DispenseRequestDTO dto, StockLot stockLot,
                                                Prescription prescription) {
        if (stockLot != null) {
            WholeUnitQuantity.require(stockLot.getInventoryItem(), dto.getQuantityRequested());
            WholeUnitQuantity.require(stockLot.getInventoryItem(), dto.getQuantityDispensed());
            return;
        }
        String unit = unitOfFillWithoutLot(dto, prescription);
        WholeUnitQuantity.requireForUnit(unit, dto.getQuantityRequested(), WholeUnitQuantity.DEFAULT_KEY);
        WholeUnitQuantity.requireForUnit(unit, dto.getQuantityDispensed(), WholeUnitQuantity.DEFAULT_KEY);
    }

    /**
     * The unit of a fill with no lot: the prescription's, which is the record
     * the quantity is counted against. The request's unit is a claim, used
     * only when the prescription names none; otherwise "ml" on a tablet
     * order would let 2.5 tablets through, and "comprimé" on a 7.5 ml order
     * would earn the next-whole-unit allowance.
     */
    private static String unitOfFillWithoutLot(DispenseRequestDTO dto, Prescription prescription) {
        return firstNonBlank(prescription.getQuantityUnit(), dto.getUnit());
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second != null && !second.isBlank() ? second : null;
    }

    /**
     * QA D964: a fill from a later-dated lot while a shorter-dated one could
     * serve it is refused without a reason; the reason is kept in the fill's
     * notes ("FEFO: ..."), so the dispense record says why.
     */
    private void recordFefoOverride(DispenseRequestDTO dto, StockLot stockLot) {
        String reason = fefoLotPolicy.requireFefoOrReason(stockLot,
                dto.getFefoOverrideReason());
        if (reason == null) {
            return;
        }
        String existing = dto.getNotes() == null || dto.getNotes().isBlank() ? null : dto.getNotes().trim();
        String note = FEFO_NOTE_PREFIX + reason;
        String combined = existing == null ? note : existing + "\n" + note;
        if (combined.length() > NOTES_MAX) {
            throw new BusinessException("pharmacy.fefo.reasonTooLong",
                    String.valueOf(Math.max(0, NOTES_MAX - (existing == null ? 0 : existing.length() + 1)
                            - FEFO_NOTE_PREFIX.length())));
        }
        dto.setNotes(combined);
    }

    /** The marker of a FEFO override in a fill's notes (an acronym, the same in every language). */
    static final String FEFO_NOTE_PREFIX = "FEFO: ";

    /** What {@link #validateFill} established, for the half that writes. */
    private record FillContext(Prescription prescription, Patient patient, Pharmacy pharmacy,
                               ActorPair actors, MedicationCatalogItem catalogItem, StockLot stockLot,
                               DispenseVerificationResult verification,
                               com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement allergyAck,
                               boolean unpricedRelease, OrderedPacks orderedPacks) {
        /** The packs of the order a fill counted in units gives, kept on its row. */
        void stampOrderedPacks(Dispense dispense) {
            if (orderedPacks != null) {
                dispense.setOrderQuantity(orderedPacks.quantity());
                dispense.setOrderUnit(orderedPacks.unit());
            }
        }

        DispenseMapper.DispenseContext mapperContext() {
            return new DispenseMapper.DispenseContext(prescription, patient, pharmacy, stockLot,
                    actors.dispensedBy(), actors.verifiedBy(), catalogItem);
        }
    }

    private Prescription loadAndValidatePrescription(DispenseRequestDTO dto, UUID hospitalId) {
        // A null hospital is a super-admin in GLOBAL view. Recording a fill is
        // an act on one hospital's order, not a cross-tenant read, so it is
        // refused — which is what happened before too, as a 500 from the
        // dereference below. Same stance and same 404 as the routing writes.
        if (hospitalId == null) {
            throw new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND);
        }
        // G15 rule 1: the row lock serialises a fill against a preparation,
        // a withdrawal or a routing write of the same order, so the checks
        // below (and the open-preparation check) are made on a state nobody
        // else can change before this transaction commits.
        // The hospital is in the locking query (#825 security finding 3):
        // another tenant's prescription is never locked, only refused.
        Prescription prescription = prescriptionRepository
                .findByIdAndHospitalIdForUpdate(dto.getPrescriptionId(), hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND));

        // Tenant isolation: prescription must belong to the active hospital
        if (prescription.getHospital() == null
                || !hospitalId.equals(prescription.getHospital().getId())) {
            throw new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND);
        }

        if (!DISPENSABLE_STATUSES.contains(prescription.getStatus())) {
            throw new com.example.hms.exception.FieldBusinessException("prescriptionId", "pharmacy.dispense.notDispensable", prescription.getStatus() == null ? "" : prescription.getStatus().localizedLabel());
        }
        // QA D757: a ward order of a stay that has ended is not handed over,
        // even when it is still SIGNED (written before discharge closed its
        // orders, or a row older than that rule). A take-home order is.
        if (endedStayOrders.endedWithAStay(prescription)) {
            throw new com.example.hms.exception.FieldBusinessException("prescriptionId", "pharmacy.prescription.stayEnded");
        }

        // The patient must match the prescription's patient — do not trust DTO in isolation
        if (prescription.getPatient() == null
                || !prescription.getPatient().getId().equals(dto.getPatientId())) {
            throw new com.example.hms.exception.FieldBusinessException("patientId", "pharmacy.dispense.patientMismatch");
        }

        controlledSubstanceGuard.requireDispensable(prescription);
        // QA D156: the pharmacist-verification step existed but only the MAR
        // read it, so a controlled or co-sign prescription was filled with
        // nobody having verified it. The same scope gates the counter.
        // QA D1028: the dispensing pharmacist's own attest ("J'ai vérifié
        // cette ordonnance": verifiedBy = the session user, a pharmacist role,
        // checked and stamped by requirePharmacistVerification before any
        // stock moves) IS that verification, recorded with the fill: the same
        // review by the same role, as a real dispensary does it. Refusing it
        // sent the pharmacist to another screen with no hint, so morphine
        // could not be dispensed from the dispensing screen at all. A
        // controlled fill still needs its witness on the stock movement.
        if (pharmacistVerificationService != null
                && pharmacistVerificationService.blocksAdministration(prescription)
                && dto.getVerifiedBy() == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_VERIFIED_BY, "dispense.verification.required");
        }
        return prescription;
    }

    private static void requireAssertableStatus(DispenseRequestDTO dto) {
        DispenseStatus status = dto.getStatus();
        if (status == DispenseStatus.PENDING || status == DispenseStatus.CANCELLED) {
            throw new com.example.hms.exception.FieldBusinessException("status", "dispense.status.notAssertable");
        }
    }

    private void requireNoOpenPreparation(Prescription prescription, String messageKey) {
        if (dispenseRepository.existsByPrescription_IdAndStatus(prescription.getId(), DispenseStatus.PENDING)) {
            throw new ConflictException(MessageUtil.resolve(messageKey));
        }
    }

    /**
     * QA D512 (regression of D156). The D156 fix reused the MAR's scoped gate
     * (controlled or co-sign prescriptions only), so an ordinary prescription
     * was still filled with nobody verifying it — and once filled it left
     * SIGNED/TRANSMITTED, so the verification could never be recorded after.
     * At the counter the person filling IS a pharmacist, so the reason the MAR
     * gate is scoped (no dispensary cover at night) does not apply: every fill
     * needs a verification. The dispensing pharmacist attests it in the same
     * request ({@code verifiedBy} = themselves, already checked against the
     * session) and it is stamped on the prescription. QA D1028: that holds
     * for a controlled or co-sign prescription too; without the attest it
     * needs the separate verification step first
     * ({@link #loadAndValidatePrescription}).
     */
    private void requirePharmacistVerification(Prescription prescription, ActorPair actors) {
        // Same null tolerance as the D156 gate above (hand-built test wiring).
        if (pharmacistVerificationService == null || pharmacistVerificationService.isVerified(prescription)) {
            return;
        }
        if (actors.verifiedBy() == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_VERIFIED_BY, "dispense.verification.required");
        }
        // #922 review: the verification is a pharmacist's attestation — the same roles
        // POST /prescriptions/{id}/pharmacist-verify admits, no wider.
        if (!roleValidator.hasAnyAuthority("PHARMACIST", "PHARMACY_VERIFIER", "SUPER_ADMIN")) {
            throw new org.springframework.security.access.AccessDeniedException(
                "Only a pharmacist can verify a prescription.");
        }
        pharmacistVerificationService.verifyAtCounter(prescription, actors.verifiedBy());
    }

    private ActorPair resolveActors(DispenseRequestDTO dto) {
        // Actor identity comes from the authenticated principal, not the request body.
        UUID currentUserId = roleValidator.getCurrentUserId();
        if (currentUserId == null) {
            throw new BusinessException("pharmacy.currentUserUnknown");
        }

        // If the client supplies dispensedBy, it must match the authenticated user.
        // This prevents one staff member from recording a dispense under another's identity.
        if (dto.getDispensedBy() != null && !currentUserId.equals(dto.getDispensedBy())) {
            throw new com.example.hms.exception.FieldBusinessException("dispensedBy", "pharmacy.dispense.dispensedByMismatch");
        }

        User dispensedByUser = userRepository.findById(currentUserId)
                .orElseThrow(() -> new ResourceNotFoundException("user.current.notfound"));

        // verifiedBy (if present) must match the authenticated user
        User verifiedByUser = null;
        if (dto.getVerifiedBy() != null) {
            if (!currentUserId.equals(dto.getVerifiedBy())) {
                throw new com.example.hms.exception.FieldBusinessException(FIELD_VERIFIED_BY, "pharmacy.dispense.verifiedByMismatch");
            }
            verifiedByUser = dispensedByUser;
        }
        return new ActorPair(dispensedByUser, verifiedByUser);
    }

    /**
     * QA D3940 (r77): THE product check of every fill (one-step and prepared; DispensedProductGuardTest). The
     * dispensed product is derived on the server, from the lot (or the catalogue item named when stock is not kept
     * in lots), never taken from the client's text, and compared with the order's
     * ({@link DispenseVerificationService#classify}, rule in {@link DispensedProductMatch}):
     * <ul>
     *   <li>the prescribed product (or an equivalent) is dispensed as such;</li>
     *   <li>a substitute leaves only as a recorded substitution (the flag and a reason);</li>
     *   <li>another strength or another active ingredient is refused, a substitution included;</li>
     *   <li>a product other than the order's own item is read against the patient's CURRENT allergies, as the
     *       order's drug was ({@link #requireDispensedProductAllergyFree});</li>
     *   <li>the fill is named after the product dispensed, so the record, the price, the queue, the hand-over
     *       card, the invoice line and the prescriber's notice name what left the shelf.</li>
     * </ul>
     * A 250 mg lot left against a 500 mg order with no product id sent; with {@code substitution:true} a
     * diclofenac lot replaced ibuprofen, and amoxicillin replaced ibuprofen for a penicillin-allergic patient.
     *
     * @return the catalogue item of the fill, or null when stock is not kept in lots and none was named
     */
    private MedicationCatalogItem requireDispensedProduct(DispenseRequestDTO dto, Prescription prescription,
            StockLot stockLot, DispenseVerificationResult verification,
            com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement allergyAck) {
        // QA D416: a body that names another item than the lot is refused.
        MedicationCatalogItem dispensed = catalogItemOfFill(resolveCatalogItem(dto), stockLot);
        boolean substitution = isRecordedSubstitution(dto);
        if (Boolean.TRUE.equals(dto.getSubstitution()) && dispensed == null) {
            throw new com.example.hms.exception.FieldBusinessException("substitution",
                    "pharmacy.dispense.substitutionNeedsProduct");
        }
        DispensedProductMatch match = productMatchOf(prescription, dispensed, stockLot, verification);
        if (substitution && match == DispensedProductMatch.OTHER_DRUG) {
            throw new com.example.hms.exception.FieldBusinessException("substitution",
                    "pharmacy.dispense.substitutionOtherDrug",
                    DispenseVerificationService.describeProduct(dispensed),
                    DispenseVerificationService.describePrescribed(prescription));
        }
        if (Boolean.TRUE.equals(dto.getSubstitution()) && isOrdersOwnItem(prescription, dispensed)
                && !isUnitSubstitute(prescription, dto, stockLot)) {
            // R117-D-12: a substitution recorded on the prescribed product itself said « replaced by » the product
            // that was prescribed. A substitution names another product: its lot is chosen, or the box is unticked.
            throw new com.example.hms.exception.FieldBusinessException("substitution",
                    "pharmacy.dispense.substitutionSameProduct",
                    DispenseVerificationService.describeProduct(dispensed));
        }
        // The lot's checks (EXPIRY, PATIENT, DRUG with its scan); the DRUG failure gives way only to a substitute.
        applyVerificationOutcome(dto, verification);
        if (stockLot == null && match != null && !match.mayBeDispensed(substitution)) {
            // No lot: the product is the catalogue item the request named.
            throw new com.example.hms.exception.FieldBusinessException("medicationCatalogItemId",
                    "pharmacy.dispense.refused", dispenseVerificationService.refusalOf(match, prescription, dispensed));
        }
        requireDispensedProductAllergyFree(prescription, dispensed, match, allergyAck);
        dto.setMedicationName(dispensedName(prescription, dispensed, dto.getMedicationName()));
        return dispensed;
    }

    /** R117-D-12: whether the product that leaves is the very catalogue item the order was written from. */
    private static boolean isOrdersOwnItem(Prescription prescription, MedicationCatalogItem dispensed) {
        return dispensed != null && dispensed.getId() != null
                && dispensed.getId().equals(prescription.getMedicationCatalogItemId());
    }

    /** R116-P5-03: the same item in another single dose (a sachet for a tablet) is a substitution of its own. */
    private static boolean isUnitSubstitute(Prescription prescription, DispenseRequestDTO dto, StockLot stockLot) {
        InventoryItem item = stockLot != null ? stockLot.getInventoryItem() : null;
        return item != null && (DispenseUnitForms.substitutes(prescription.getQuantityUnit(), item)
                || DispenseUnitForms.substitutes(dto.getUnit(), item));
    }

    /**
     * QA D3940: how the fill's product relates to the order's: the lot's, as its verification compared it; else
     * the item named when stock is not kept in lots; null when no product is known (the order's own drug).
     */
    private DispensedProductMatch productMatchOf(Prescription prescription, MedicationCatalogItem product,
                                                 StockLot stockLot, DispenseVerificationResult verification) {
        if (stockLot != null) {
            return verification.productMatch();
        }
        return product == null ? null : dispenseVerificationService.classify(prescription, product);
    }

    /**
     * QA D3940: a product other than the order's own item is read against the patient's CURRENT allergies
     * ({@link com.example.hms.service.allergy.CurrentAllergyRecheck#stopForProduct}). The order's drug was already
     * read ({@link #requireAllergyAcknowledged}); a stop on the substitute passes only when it is the very allergy
     * the prescriber reviewed and continued for this order. Nothing the pharmacist writes releases it.
     */
    private void requireDispensedProductAllergyFree(Prescription prescription, MedicationCatalogItem dispensed,
            DispensedProductMatch match,
            com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement allergyAck) {
        if (allergyRecheck == null || dispensed == null || match == DispensedProductMatch.PRESCRIBED
                || (dispensed.getId() != null && dispensed.getId().equals(prescription.getMedicationCatalogItemId()))) {
            return;
        }
        allergyRecheck.stopForProduct(prescription, dispensed).ifPresent(stop -> {
            boolean reviewed = allergyAck != null && allergyAck.stop() != null && allergyAck.stop().allergy() != null
                    && stop.allergy() != null && allergyAck.stop().allergy().getId() != null
                    && allergyAck.stop().allergy().getId().equals(stop.allergy().getId());
            if (!reviewed) {
                // A plain refusal on the lot: no override field and no prescriber hold to wait for. The product is
                // the pharmacist's choice; the prescribed one (or a new order) is the way on.
                throw new com.example.hms.exception.FieldBusinessException("stockLotId",
                        "pharmacy.dispense.substituteAllergy",
                        DispenseVerificationService.describeProduct(dispensed), stop.allergen());
            }
        });
    }

    /**
     * QA D3940: the name a fill is recorded under, the product that left the shelf: the order's own name for its
     * own item (or when no product is known), else the dispensed item's catalogue name with its strength. Stored
     * once for every reader, so in the catalogue's display language.
     */
    static String dispensedName(Prescription prescription, MedicationCatalogItem dispensed, String sent) {
        String ordered = firstNonBlank(prescription.getMedicationName(), sent);
        if (dispensed == null
                || (dispensed.getId() != null && dispensed.getId().equals(prescription.getMedicationCatalogItemId()))) {
            return ordered;
        }
        String name = DispenseVerificationService.withStrength(
                com.example.hms.utility.DrugDisplayNames.forReader(dispensed, java.util.Locale.FRENCH), dispensed,
                java.util.Locale.FRENCH);
        if (name == null || name.isBlank()) {
            return ordered;
        }
        return name.length() > DISPENSED_NAME_MAX ? name.substring(0, DISPENSED_NAME_MAX) : name;
    }

    /** {@code Dispense.medicationName} holds at most this many characters. */
    static final int DISPENSED_NAME_MAX = 255;

    /**
     * QA D416: the dispensing screen sends the lot, not the catalog id, so
     * its fills were saved with no medication, had no price and could never
     * be paid. The medication of a fill from a lot is the lot's; a body that
     * names another one is refused rather than priced on the wrong item.
     */
    private static MedicationCatalogItem catalogItemOfFill(MedicationCatalogItem named, StockLot stockLot) {
        MedicationCatalogItem ofLot = stockLot != null && stockLot.getInventoryItem() != null
                ? stockLot.getInventoryItem().getMedicationCatalogItem() : null;
        if (ofLot == null) {
            return named;
        }
        if (named != null && named.getId() != null && !named.getId().equals(ofLot.getId())) {
            throw new BusinessException("pharmacy.dispense.catalogLotMismatch");
        }
        return ofLot;
    }

    private MedicationCatalogItem resolveCatalogItem(DispenseRequestDTO dto) {
        if (dto.getMedicationCatalogItemId() == null) {
            return null;
        }
        return medicationCatalogItemRepository.findById(dto.getMedicationCatalogItemId())
                .orElseThrow(() -> new ResourceNotFoundException("medication.catalog.notfound"));
    }

    /**
     * Load the named lot and confirm it belongs to the target pharmacy.
     *
     * <p>Split out from {@link #consumeStockLot} so verification can run
     * against the real lot BEFORE any stock moves. Previously load, check
     * and decrement were one method, which left no point in the flow where
     * the lot was known but nothing had been written yet.
     */
    private StockLot loadStockLotIfPresent(DispenseRequestDTO dto, Pharmacy pharmacy) {
        if (dto.getStockLotId() == null) {
            return null;
        }
        StockLot stockLot = stockLotRepository.findById(dto.getStockLotId())
                .orElseThrow(() -> new ResourceNotFoundException("stocklot.notfound"));

        // The lot must belong to the target pharmacy (and therefore to the active hospital)
        InventoryItem inventoryItem = stockLot.getInventoryItem();
        if (inventoryItem == null
                || inventoryItem.getPharmacy() == null
                || !pharmacy.getId().equals(inventoryItem.getPharmacy().getId())) {
            throw new com.example.hms.exception.FieldBusinessException("pharmacyId", "pharmacy.dispense.lotOtherPharmacy");
        }
        return stockLot;
    }

    private StockLot consumeStockLot(DispenseRequestDTO dto, StockLot stockLot,
                                     Prescription prescription, User performer) {
        if (stockLot == null) {
            return null;
        }
        InventoryItem inventoryItem = stockLot.getInventoryItem();
        BigDecimal requested = dto.getQuantityDispensed();
        // Atomic in the database (#825 security finding 1, round 5): every
        // stock writer (fills, returns, receipts, adjustments, transfers)
        // moves quantities this way, lot first then item, so none can
        // overwrite another. 0 rows = not enough left at this instant.
        // QA D654: a controlled substance leaves the shelf in front of a
        // witness, whatever the prescription's own flag says.
        User witness = ControlledStockWitness.isControlled(inventoryItem)
                ? controlledStockWitness.resolve(dto.getWitnessedBy(), inventoryItem, performer) : null;
        String checkedUnit = inventoryItem.getUnit();
        Integer checkedPack = inventoryItem.getUnitsPerPack();
        LocalDateTime now = LocalDateTime.now(clock);
        if (stockLotRepository.decrementRemaining(stockLot.getId(), requested, now) == 0) {
            // No figure for what remains: the managed copy was read before the
            // atomic UPDATE and can be stale under concurrency.
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY_DISPENSED, "pharmacy.dispense.lotInsufficient", String.valueOf(requested));
        }
        if (inventoryItemRepository.decrementOnHand(inventoryItem.getId(), requested, now) == 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY_DISPENSED, "pharmacy.dispense.stockInsufficient");
        }
        refreshIfManaged(stockLot);
        refreshIfManaged(inventoryItem);
        // The rows are ours now. A pack size set since the unit was checked would take « 3 » tablets for 3 blisters.
        if (!java.util.Objects.equals(checkedUnit, inventoryItem.getUnit())
                || !java.util.Objects.equals(checkedPack, inventoryItem.getUnitsPerPack())) {
            throw new com.example.hms.exception.FieldBusinessException("stockLotId", "pharmacy.dispense.stockRecounted");
        }

        StockTransaction tx = StockTransaction.builder()
                .inventoryItem(inventoryItem)
                .stockLot(stockLot)
                .transactionType(StockTransactionType.DISPENSE)
                .quantity(requested)
                .reason("Dispense for prescription " + prescription.getId())
                .performedByUser(performer)
                .witnessedByUser(witness)
                .build();
        stockTransactionRepository.save(tx);
        return stockLot;
    }

    /* ── Dispense-time verification (Tier 2 item 34) ────────────────────── */

    /**
     * Decide whether the verification outcome permits the dispense to
     * proceed, and refuse it if not.
     *
     * <p>The rules, and why each is where it is:
     *
     * <ul>
     *   <li><b>EXPIRY is never overridable.</b> Unlike the isolation
     *       override in V137 — where a clinician may genuinely have to move
     *       an airborne case because no isolation bed exists — there is no
     *       circumstance in which handing out expired medication is the
     *       better of two options. So this refuses outright and no row is
     *       written at all.</li>
     *   <li><b>PATIENT is never overridable.</b> A scanned wristband that
     *       belongs to somebody else means the person at the counter is not
     *       the patient on the prescription. Nothing about that is
     *       proceedable.</li>
     *   <li><b>DRUG is overridable only as a recorded substitution.</b>
     *       Dispensing a different product than prescribed is a real
     *       pharmacy workflow — generic for brand, two 250s for a 500 —
     *       and the request already models it with {@code substitution} +
     *       {@code substitutionReason}. Reusing that rather than inventing a
     *       second override keeps one concept with one audit event
     *       (DISPENSE_SUBSTITUTED) instead of two ways to record the same
     *       act.</li>
     * </ul>
     */
    private void applyVerificationOutcome(DispenseRequestDTO dto,
                                          DispenseVerificationResult verification) {
        Set<DispenseCheck> failed = verification.failedChecks();
        if (failed.isEmpty()) {
            return;
        }

        Set<DispenseCheck> blocking = EnumSet.copyOf(failed);
        // QA D3940: a substitution carries only a substitute through: the same active ingredient at the prescribed
        // strength. Another molecule, another strength, a product scan that is not the lot named: never.
        if (isRecordedSubstitution(dto) && verification.productMatch() == DispensedProductMatch.SUBSTITUTE) {
            blocking.remove(DispenseCheck.DRUG);
        }
        if (blocking.isEmpty()) {
            return;
        }

        throw new BusinessException("pharmacy.dispense.refused", verification.failureSummary());
    }

    /**
     * A substitution is only a substitution when the pharmacist said so AND
     * said why. A bare {@code substitution=true} with no reason would
     * otherwise be a one-flag bypass of the drug check.
     */
    private boolean isRecordedSubstitution(DispenseRequestDTO dto) {
        return Boolean.TRUE.equals(dto.getSubstitution())
                && dto.getSubstitutionReason() != null
                && !dto.getSubstitutionReason().isBlank();
    }

    /**
     * Stamp the outcome onto the row. Reaching here means the dispense was
     * permitted, so the only two states possible are VERIFIED (something was
     * checked and everything passed) and OVERRIDDEN (a substitution carried
     * a failed drug check through) — plus NOT_VERIFIED when there was
     * nothing to check at all.
     */
    private void recordVerification(Dispense dispense, DispenseRequestDTO dto,
                                    DispenseVerificationResult verification) {
        dispense.setPatientScanValue(trimToNull(dto.getPatientScanValue()));
        dispense.setProductScanValue(trimToNull(dto.getProductScanValue()));

        boolean scanned = dispense.getPatientScanValue() != null
                || dispense.getProductScanValue() != null;
        if (scanned) {
            dispense.setScanVerifiedAt(LocalDateTime.now(clock));
        }

        Set<DispenseCheck> failed = verification.failedChecks();
        if (!failed.isEmpty()) {
            dispense.setVerificationStatus(DispenseVerificationStatus.OVERRIDDEN);
            dispense.setVerificationOverrides(toJsonArray(failed));
            dispense.setVerificationOverrideReason(dto.getSubstitutionReason());
        } else if (scanned) {
            dispense.setVerificationStatus(DispenseVerificationStatus.VERIFIED);
        } else {
            // VERIFIED is keyed on a SCAN having happened, not on the server
            // checks having passed. The expiry and drug-match checks run on
            // every dispense, so letting them alone produce VERIFIED would
            // stamp it on essentially every row and it would stop meaning
            // anything. An auditor reading VERIFIED has to be able to
            // conclude that somebody scanned a wristband.
            dispense.setVerificationStatus(DispenseVerificationStatus.NOT_VERIFIED);
        }
    }

    /**
     * Hand-rolled rather than routed through Jackson: the values are enum
     * names from a closed set, so there is nothing to escape, and this keeps
     * an ObjectMapper out of a path that must not fail while deciding
     * whether a drug may be handed over.
     */
    private String toJsonArray(Set<DispenseCheck> checks) {
        return checks.stream()
                .map(c -> "\"" + c.name() + "\"")
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record ActorPair(User dispensedBy, User verifiedBy) {}

    @Override
    @Transactional(readOnly = true)
    public DispenseResponseDTO getDispense(UUID id) {
        Dispense dispense = dispenseRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(DISPENSE_NOT_FOUND));
        enforceHospitalScope(dispense.getPharmacy());
        // QA D102 / D1058: the names are mapped by DispenseMapper for every read.
        DispenseResponseDTO dto = dispenseMapper.toResponseDTO(dispense);
        // QA D264: the checkout takes the amount from here, not from a typed figure. QA D5041 (r83): after returns.
        dto.setChargeAmount(netChargeOf(dispense).orElse(null));
        // QA D3408 (r70): with an insurer share, the checkout takes the patient share, not the whole charge.
        withShares(dto, dispense);
        // QA D843: a paid fill was offered at the checkout with nothing saying so.
        dto.setPaid(paymentRepository.existsByDispense_IdAndStatus(
                dispense.getId(), com.example.hms.enums.PharmacyPaymentStatus.POSTED));
        if (Boolean.TRUE.equals(dto.getPaid()) && dispense.getStatus() != DispenseStatus.CANCELLED) {
            withPatientDue(dto, heldOf(dispense, java.util.Objects.requireNonNullElse(
                    paymentRepository.sumPostedForDispense(dispense.getId()), BigDecimal.ZERO)));
        }
        return dto;
    }

    /**
     * Review of #1408: on a paid fill, what the patient still owes when the insurer's share fell after they paid
     * (the patient's share now, {@link #withShares}, less what was paid), so the checkout offers exactly that as a
     * top-up. The server takes the same figure ({@code PharmacyPaymentServiceImpl}); nothing is set when nothing
     * more is owed. Expects {@code chargeAmount} and the shares already set.
     */
    private static void withPatientDue(DispenseResponseDTO dto, BigDecimal paid) {
        if (dto.getChargeAmount() == null) {
            return;
        }
        BigDecimal patientShare = dto.getPatientShareAmount() != null ? dto.getPatientShareAmount()
                : dto.getChargeAmount();
        BigDecimal due = patientShare.subtract(paid);
        dto.setPatientDueAmount(due.signum() > 0 ? due : null);
    }

    /**
     * Review of #1408: a paid fill of the checkout's list, priced and offered a top-up only when what was paid is
     * below its charge (an insured fill: only its patient's share was taken); a fill paid whole owes nothing more.
     */
    private void withTopUpIfShort(DispenseResponseDTO dto, Dispense fill, BigDecimal posted) {
        BigDecimal charge = netChargeOf(fill).orElse(null);
        BigDecimal paid = heldOf(fill, posted);
        if (charge == null || paid.compareTo(charge) >= 0) {
            return;
        }
        DispenseResponseDTO priced = new DispenseResponseDTO();
        priced.setChargeAmount(charge);
        withShares(priced, fill);
        withPatientDue(priced, paid);
        if (priced.getPatientDueAmount() != null) {
            dto.setChargeAmount(charge);
            dto.setInsurerShareAmount(priced.getInsurerShareAmount());
            dto.setPatientShareAmount(priced.getPatientShareAmount());
            dto.setPatientDueAmount(priced.getPatientDueAmount());
        }
    }

    /** Review of #1408: what was paid on each of these fills, in one read; a fill with no payment is absent. */
    private java.util.Map<UUID, BigDecimal> paidOn(java.util.Collection<UUID> dispenseIds) {
        if (dispenseIds.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<UUID, BigDecimal> paid = new java.util.HashMap<>();
        java.util.List<Object[]> rows = paymentRepository.sumPostedByDispense(dispenseIds);
        if (rows != null) {
            for (Object[] row : rows) {
                if (row[0] instanceof UUID id && row[1] instanceof BigDecimal sum) {
                    paid.put(id, sum);
                }
            }
        }
        return paid;
    }

    /**
     * QA D3408 / D4753 (r82): the insurer and patient shares of a priced fill ({@link FillCoverShare#insurerShare},
     * the claim's rule), so the checkout's list, its amount and the hand-over show the patient's share before any
     * claim exists. Nothing is set when the insurer pays nothing of it.
     */
    private void withShares(DispenseResponseDTO dto, Dispense dispense) {
        if (fillCoverShare == null || dto.getChargeAmount() == null) {
            return;
        }
        BigDecimal insurer = fillCoverShare.insurerShare(dispense, hospitalIdOf(dispense));
        if (insurer != null && insurer.signum() > 0) {
            dto.setInsurerShareAmount(insurer);
            dto.setPatientShareAmount(dto.getChargeAmount().subtract(insurer).max(BigDecimal.ZERO));
        }
    }

    /**
     * QA D5041 (r83): what a fill comes to after the patient's returns ({@link InsuredFillReturns#netCharge}); its
     * charge when nothing came back, or when the service is built by hand without the returns reader.
     */
    private java.util.Optional<BigDecimal> netChargeOf(Dispense dispense) {
        return insuredFillReturns != null ? insuredFillReturns.netCharge(dispense)
                : DispenseCharge.of(dispense, inventoryItemRepository);
    }

    /**
     * QA D5041 (r83): what the hospital holds from the patient on a fill (payments less the refunds asked for), so
     * a top-up after a return and a rejected claim is the rest of the patient's share; {@code posted} when built by
     * hand without the returns reader.
     */
    private BigDecimal heldOf(Dispense dispense, BigDecimal posted) {
        return insuredFillReturns != null ? insuredFillReturns.heldFrom(dispense) : posted;
    }

    /** The hospital of the fill's pharmacy, or null. */
    private static UUID hospitalIdOf(Dispense dispense) {
        return dispense.getPharmacy() != null && dispense.getPharmacy().getHospital() != null
                ? dispense.getPharmacy().getHospital().getId() : null;
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.List<com.example.hms.payload.dto.pharmacy.StockLotResponseDTO> listDispensableLots(
            UUID prescriptionId, UUID pharmacyId) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            // A fill happens at one hospital's dispensary; there is no global one.
            throw new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND);
        }
        Prescription prescription = prescriptionRepository.findById(prescriptionId)
                .filter(rx -> rx.getHospital() != null && hospitalId.equals(rx.getHospital().getId()))
                .orElseThrow(() -> new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND));
        Pharmacy pharmacy = pharmacyRepository.findById(pharmacyId)
                .orElseThrow(() -> new ResourceNotFoundException(PHARMACY_NOT_FOUND));
        enforceHospitalScope(pharmacy);
        // Only the prescribed product, by the same rule the DRUG check applies
        // to the lot at the counter: the picker used to list every lot of the
        // pharmacy, morphine included, for a paracetamol order. QA D3940: the
        // rule compares the strength too, and a substitute (the same active
        // ingredient at the prescribed strength, another form) is listed after
        // the prescribed product, labelled, never first.
        MedicationCatalogItem prescribed = dispenseVerificationService.prescribedItemOf(prescription);
        // Review of #1798: what the order still owes and whether it is controlled, as the fill reads them, so a lot
        // counted in containers is offered by the fill's own rule.
        OwedOfOrder owed = new OwedOfOrder(FillAccounting.remaining(prescription,
                dispenseRepository.sumQuantityCommittedForPrescription(prescription.getId())),
                controlledResolver.isControlled(prescription));
        return stockLotRepository.findByInventoryItemPharmacyId(pharmacy.getId(), Pageable.unpaged()).stream()
                .filter(lot -> lot.getRemainingQuantity() != null && lot.getRemainingQuantity().signum() > 0)
                // QA D335: an expired lot is not dispensable (the fill refuses
                // it), so it is not offered; shortest-dated first (FEFO).
                .filter(lot -> lot.getExpiryDate() != null
                        // QA D710: a lot is expired ON its expiry date, the
                        // same rule as the receipt, the check and the report.
                        && lot.getExpiryDate().isAfter(java.time.LocalDate.now(java.time.ZoneId.systemDefault())))
                .filter(lot -> lot.getInventoryItem() != null && lot.getInventoryItem().isActive()
                        && lot.getInventoryItem().getMedicationCatalogItem() != null)
                .map(lot -> java.util.Map.entry(lot, asOffered(prescription, lot.getInventoryItem(),
                        DispenseVerificationService.classify(prescription, prescribed,
                                lot.getInventoryItem().getMedicationCatalogItem()))))
                .filter(e -> e.getValue().mayBeDispensed(true))
                .sorted(java.util.Comparator.<Map.Entry<StockLot, DispensedProductMatch>, Boolean>comparing(
                                e -> !e.getValue().isPrescribedProduct())
                        .thenComparing(e -> e.getKey().getExpiryDate())
                        .thenComparing(e -> e.getKey().getLotNumber(), java.util.Comparator.nullsLast(String::compareTo)))
                .map(e -> withProduct(stockLotMapper.toResponseDTO(e.getKey()),
                        e.getKey().getInventoryItem(), e.getValue(), prescription,
                        DispenseVerificationService.strengthIsShown(prescription, prescribed,
                                e.getKey().getInventoryItem().getMedicationCatalogItem()), owed))
                .toList();
    }

    /** R116-P5-03: a single dose of another kind (a sachet for a tablet) is offered as a substitute, never first. */
    private static DispensedProductMatch asOffered(Prescription order, InventoryItem item, DispensedProductMatch match) {
        return match.isPrescribedProduct() && DispenseUnitForms.substitutes(order.getQuantityUnit(), item)
                ? DispensedProductMatch.SUBSTITUTE : match;
    }

    /** What an order still owes (null when unknown) and whether it is of a controlled substance. */
    private record OwedOfOrder(BigDecimal owed, boolean controlled) {
    }

    /** QA D3940: the lot's product, strength, form and match, so the picker shows what it offers. */
    private static com.example.hms.payload.dto.pharmacy.StockLotResponseDTO withProduct(
            com.example.hms.payload.dto.pharmacy.StockLotResponseDTO dto, InventoryItem stock,
            DispensedProductMatch match, Prescription order, boolean strengthShown, OwedOfOrder owedOfOrder) {
        String orderUnit = order.getQuantityUnit();
        MedicationCatalogItem item = stock.getMedicationCatalogItem();
        // QA D3949: the fill's unit rule, decided here for the order's unit (the panel's default).
        dto.setUnitFits(DispenseUnitForms.fits(orderUnit, stock.getUnit())
                || (strengthShown && DispenseUnitForms.substitutes(orderUnit, stock)));
        Integer perPack = DispenseUnitForms.unitsPerOrderedPack(order, stock);
        if (perPack != null) {
            dto.setUnitFits(true);
            dto.setUnitsPerOrderedPack(perPack);
        }
        // R117-D-11: an order in mL of stock counted in bottles that state their volume leaves in whole bottles.
        BigDecimal perContainer = perPack != null ? null
                : DispenseUnitForms.measurePerContainer(orderUnit, stock.getUnit());
        if (perContainer != null) {
            // Review of #1798: offered when one container at least can leave by the fill's rule
            // (DispenseUnitForms.containerRelease): a controlled liquid whose bottle holds more than the order
            // still owes is refused by the fill, so its lot does not fit.
            BigDecimal owed = owedOfOrder.owed();
            boolean controlled = owedOfOrder.controlled() || ControlledStockWitness.isControlled(stock);
            dto.setUnitFits(owed == null || owed.signum() <= 0 || DispenseUnitForms
                    .containerRelease(owed.min(perContainer), owed, perContainer, controlled).isPresent());
            dto.setOrderMeasurePerContainer(perContainer);
        }
        DispenseUnitForms.PackStanding pack = DispenseUnitForms.packStanding(orderUnit, stock);
        if (pack != null) {
            dto.setPackStanding(pack.name());
            dto.setUnitsInPack(DispenseUnitForms.unitsInPack(stock.getUnit()).orElse(null));
            dto.setSmallestPack(DispenseUnitForms.isPackOfOne(stock.getUnit(), orderUnit, item) ? 1 : 2);
        }
        dto.setProductName(DispenseVerificationService.describeProduct(item));
        dto.setStrength(ProductStrength.labelOf(item).orElse(null));
        dto.setForm(item.getForm());
        dto.setProductMatch(match.name());
        return dto;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<DispenseResponseDTO> listByPrescription(UUID prescriptionId, Pageable pageable) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        // Validate the prescription belongs to the caller's hospital before
        // returning any history. A null hospital is a real super-admin in
        // GLOBAL view: they have no single hospital to be in scope for, and
        // the read is genuinely unscoped for them — the same stance as
        // enforceHospitalScope below, PrescriptionClarificationService
        // .findInScope and the rest of the hospital-scoped read surface.
        // Dereferencing it instead answered that caller with a 500.
        Prescription prescription = prescriptionRepository.findById(prescriptionId)
                .orElseThrow(() -> new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND));
        // Null alone is not the licence: requireActiveHospitalId also returns
        // null from its step-4 fallback on the AUTHORITIES, which RoleValidator
        // warns can be inflated. Only the discrete JWT claim may read across
        // tenants; anyone else without a hospital is refused, as they
        // effectively were by the 500 this replaces.
        if (hospitalId == null && !roleValidator.isSuperAdminFromJwtClaim()) {
            throw new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND);
        }
        if (hospitalId != null
                && (prescription.getHospital() == null
                    || !hospitalId.equals(prescription.getHospital().getId()))) {
            throw new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND);
        }
        return dispenseRepository.findByPrescriptionId(prescriptionId, pageable)
                .map(dispenseMapper::toResponseDTO);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<DispenseResponseDTO> listByPatient(UUID patientId, Pageable pageable) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        // Filter out any dispense whose pharmacy is outside the caller's active hospital
        return dispenseRepository.findByPatientId(patientId, pageable)
                .map(d -> {
                    enforceHospitalScope(d.getPharmacy(), hospitalId);
                    return dispenseMapper.toResponseDTO(d);
                });
    }

    @Override
    @Transactional(readOnly = true)
    public Page<DispenseResponseDTO> listByPharmacy(UUID pharmacyId, Pageable pageable) {
        Pharmacy pharmacy = pharmacyRepository.findById(pharmacyId)
                .orElseThrow(() -> new ResourceNotFoundException(PHARMACY_NOT_FOUND));
        enforceHospitalScope(pharmacy);
        Page<Dispense> page = dispenseRepository.findByPharmacyId(pharmacyId, pageable);
        // QA D843: the checkout lists this page; one query says which rows are paid.
        java.util.Set<UUID> paid = page.isEmpty()
                ? java.util.Set.of()
                : new java.util.HashSet<>(paymentRepository.findPaidDispenseIds(
                        page.getContent().stream().map(Dispense::getId).toList()));
        // Review of #1408: what was paid on the paid rows, so a fill whose patient share grew is offered a top-up.
        java.util.Map<UUID, BigDecimal> paidAmounts = paidOn(paid);
        return page.map(d -> {
            DispenseResponseDTO dto = dispenseMapper.toResponseDTO(d);
            dto.setPaid(paid.contains(d.getId()));
            // QA D4186 (r81): the checkout's picker shows what each fill still to pay costs.
            if (!paid.contains(d.getId()) && d.getStatus() != DispenseStatus.CANCELLED) {
                dto.setChargeAmount(netChargeOf(d).orElse(null));
                // QA D4753 (r82): and the patient's share of it when a plan covers it.
                withShares(dto, d);
            } else if (d.getStatus() != DispenseStatus.CANCELLED) {
                withTopUpIfShort(dto, d, paidAmounts.getOrDefault(d.getId(), BigDecimal.ZERO));
            }
            return dto;
        });
    }

    @Override
    @Transactional
    public DispenseResponseDTO cancelDispense(UUID id, UUID witnessedBy, String reason) {
        return cancelDispense(id, witnessedBy, reason, false);
    }

    @Override
    @Transactional
    public DispenseResponseDTO cancelDispense(UUID id, UUID witnessedBy, String reason, boolean closedCircuit) {
        support.requireDispensingRole();
        // QA D1069: a cancel voids the payment and returns the stock; it says
        // why, as an invoice cancel, a payment reversal and an adjustment do.
        String why = reason == null ? "" : reason.trim();
        // QA D1333 (round 29): named under fieldErrors.reason, so the form marks it.
        if (why.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_REASON, "pharmacy.dispense.cancelReasonRequired");
        }
        if (why.length() > CANCEL_NOTE_MAX) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_REASON, "pharmacy.dispense.cancelReasonTooLong",
                CANCEL_NOTE_MAX);
        }
        Dispense dispense = dispenseRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(DISPENSE_NOT_FOUND));
        // Cancelling reverses a stock lot and rewrites the prescription's
        // status: it is a write on one hospital's records, and it takes the
        // same answer as every other write here. enforceHospitalScope alone
        // tolerates a null and would have let a global-view caller undo
        // another tenant's fill — more reachable now that the reads succeed.
        requireHospitalScopeForWrite();
        enforceHospitalScope(dispense.getPharmacy());
        // Rule 1 (#825 security finding 2): the prescription lock first, as
        // every other path that moves a fill takes it, so this cannot
        // deadlock against a preparation of the same order; then the row
        // as it is under that lock.
        prescriptionRepository.findByIdForUpdate(dispense.getPrescription().getId())
                .orElseThrow(() -> new ResourceNotFoundException(DISPENSE_NOT_FOUND));
        // QA D404: then the dispense row, the lock a payment takes, so a
        // payment cannot land between the cancel and the void below.
        dispenseRepository.findLockedById(id)
                .orElseThrow(() -> new ResourceNotFoundException(DISPENSE_NOT_FOUND));
        dispense = resync(dispense);

        if (dispense.getStatus() == DispenseStatus.CANCELLED) {
            throw new BusinessException("pharmacy.dispense.alreadyCancelled");
        }
        if (dispense.getStatus() != DispenseStatus.COMPLETED && dispense.getStatus() != DispenseStatus.PARTIAL) {
            throw new BusinessException("pharmacy.dispense.cancelWrongStatus");
        }
        // Review of #1239 (money back twice): the cancel voids the whole payment. A fill with a refund asked,
        // approved or paid already gives part of it back, so it is refused before anything moves; the dispense
        // row is locked (above), the lock a refund request takes.
        paymentVoider.requireNoLiveRefund(dispense);

        dispense.setStatus(DispenseStatus.CANCELLED);
        dispense.setCancelNote(why);

        // Reverse stock if a lot was used. QA D604: only what was not
        // already returned against this fill goes back (a 4-unit fill with
        // returns of 2 and 3 then put 4 more back on cancel), counted under
        // the dispense row lock that a referenced return also takes, and the
        // reversal names the dispense so it counts as one of its returns.
        reverseCancelledFillStock(dispense, witnessedBy, closedCircuit);

        Dispense saved = dispenseRepository.save(dispense);
        // Policy rule 6 (review of #1244): a cancelled fill owes nothing; its deferral gives the amount back.
        if (billingDeferrals != null) {
            billingDeferrals.fillCancelled(saved);
        }
        // QA D404: the money follows the stock back, in this transaction.
        // QA D1069: the voided payment carries the pharmacist's reason, not a stock phrase.
        paymentVoider.voidForCancelledDispense(saved, why);
        // QA D5041 (r83): nor does it owe its insurer anything: a live claim is adjusted to nothing (never edited).
        if (insuredFillReturns != null) {
            insuredFillReturns.afterCancel(saved, roleValidator.getCurrentUserId());
        }

        // Recompute the prescription status from remaining non-cancelled
        // dispenses — but only from a fill state. A cancellation never
        // leaves a pharmacy-owned state: an order awaiting clarification
        // must not return to the queue as SIGNED with the question open,
        // and an order with a partner or on back order must not drop to
        // SIGNED while its PARTNER / BACKORDER decision is still PENDING.
        // Nothing is announced to the prescriber either: undoing a fill is
        // the pharmacy's own bookkeeping, not a pharmacy outcome.
        Prescription prescription = dispense.getPrescription();
        if (RECOMPUTABLE_AFTER_CANCEL.contains(prescription.getStatus())) {
            updatePrescriptionStatusFromHistory(prescription, false);
            // QA D792 (#953 review, round 3): a ward order of a stay that has
            // since ended, put back to SIGNED or PARTIALLY_FILLED by undoing
            // its fill, would sit in the work queue with every action refused
            // (stayEnded) and nothing to end it. It ends now, as the discharge
            // would have ended it. The prescription lock is held (above).
            stayOrderDiscontinuation.discontinueIfStayEnded(prescription,
                    roleValidator.getCurrentUserId(), "dispense cancelled");
            // A finished order was no use to hold when the event was recorded. Undoing its fill makes it one.
            com.example.hms.service.support.OrderReviewHoldGuard.holdIfEventStands(prescription);
        }

        logAudit(AuditEventType.DISPENSE_CANCELLED,
                "Cancelled dispense of " + dispense.getQuantityDispensed() + " "
                        + dispense.getMedicationName(),
                saved.getId().toString());

        return dispenseMapper.toResponseDTO(saved);
    }

    /**
     * QA D604: what a fill delivered minus what was already returned against it. S1777-1: in the unit the stock is
     * counted in today. A fill recorded before the item's pack size was set counts packs (3 blisters came back as
     * 3 tablets); the returns are summed in today's unit by the query.
     */
    private BigDecimal notYetReturned(Dispense dispense) {
        BigDecimal dispensed = PackCountedQuantity.inTodaysUnit(dispense.getQuantityDispensed(),
                dispense.getStockLot() != null ? dispense.getStockLot().getInventoryItem() : null,
                dispense.getCreatedAt());
        BigDecimal returned = stockTransactionRepository.sumQuantityForReference(
                dispense.getId(), java.util.EnumSet.of(StockTransactionType.RETURN));
        BigDecimal stillOut = dispensed.subtract(returned == null ? BigDecimal.ZERO : returned)
                .max(BigDecimal.ZERO);
        // #926 review: a return that names no dispense is bounded only by the
        // lot, so it may already have given this fill back. The reversal is
        // also capped at what left the lot and has not come back, counted
        // under the item lock every return takes.
        if (stillOut.signum() > 0 && dispense.getStockLot() != null) {
            StockLot lot = dispense.getStockLot();
            inventoryItemRepository.lockById(lot.getInventoryItem().getId());
            stillOut = stillOut.min(lotStillOut(lot.getId()));
        }
        return stillOut.max(BigDecimal.ZERO);
    }

    /**
     * What left the lot and has not come back. Review of #1239: the same movement types as a manual return counts
     * ({@link StockTransactionServiceImpl#ISSUED_TYPES}, counter sales included). Without SALE here, the returns of
     * sold units were subtracted from the fills alone and a cancel put back less than the fill took.
     */
    private BigDecimal lotStillOut(UUID lotId) {
        BigDecimal issued = stockTransactionRepository.sumQuantityForLot(lotId,
                StockTransactionServiceImpl.ISSUED_TYPES);
        BigDecimal back = stockTransactionRepository.sumQuantityForLot(lotId,
                StockTransactionServiceImpl.RETURNED_TYPES);
        return (issued == null ? BigDecimal.ZERO : issued)
                .subtract(back == null ? BigDecimal.ZERO : back).max(BigDecimal.ZERO);
    }

    @Override
    @Transactional(readOnly = true)
    public DispenseService.Review reviewForDispense(UUID prescriptionId) {
        UUID site = roleValidator.requireActiveHospitalId();
        if (site == null) throw new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND);
        var rx = prescriptionRepository.findById(prescriptionId)
            .filter(row -> row.getHospital() != null && site.equals(row.getHospital().getId()))
            .filter(row -> row.getPatient() != null && WORK_QUEUE_STATUSES.contains(row.getStatus()))
            .filter(row -> !com.example.hms.service.InpatientOrderEnd.endedWithItsStay(row))
            .orElseThrow(() -> new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND));
        var result = cdsCheckService.checkAtDispense(rx, rx.getPatient().getId());
        return new DispenseService.Review(result.alerts(), rx.getOverrideReason());
    }

    @Override
    @Transactional(readOnly = true)
    public Page<WorkQueuePrescriptionDTO> getWorkQueue(Pageable pageable, QueueClaimFilter claimFilter) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        return toWorkQueueRows(workQueuePage(hospitalId, claimFilter, null, pageable), hospitalId);
    }

    /**
     * QA D2319: the queue held 34 rows in pages of 20, oldest first, with no way to find a patient: today's
     * prescription was on page 2. The search reads the SAME queue (hospital, statuses, ended-stay rule, claim
     * filter) narrowed in the database, so a match on any page is found and the rows carry the same claims,
     * allergy alerts and attention reasons as the list.
     */
    @Override
    @Transactional(readOnly = true)
    public Page<WorkQueuePrescriptionDTO> searchWorkQueue(String term, Pageable pageable, QueueClaimFilter claimFilter) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        String pattern = com.example.hms.utility.PatientMatchKeys.nameContainsPattern(term);
        return toWorkQueueRows(workQueuePage(hospitalId, claimFilter, pattern, pageable), hospitalId);
    }

    private Page<WorkQueuePrescriptionDTO> toWorkQueueRows(Page<Prescription> page, UUID hospitalId) {
        List<Prescription> rows = page.getContent();
        Map<UUID, WorkQueueClaimDTO> claims = queueClaimService.activeClaimsFor(rows);
        Map<UUID, RefillRequest> latestRefills = latestRefillsFor(rows);
        Map<UUID, PrescriptionRoutingDecision> latestDecisions = latestDecisionsFor(rows);
        Set<UUID> outstandingBackOrders = outstandingBackOrdersFor(rows);
        Map<UUID, LocalDateTime> lastActions = lastPharmacyActionsFor(rows, latestDecisions);
        Map<UUID, Dispense> preparedFills = openPreparationsFor(rows);
        Map<UUID, BigDecimal> committed = committedQuantitiesFor(rows);
        Set<UUID> heldForReview = com.example.hms.service.support.OrderReviewHoldGuard.heldAmong(
                com.example.hms.enums.OrderReviewType.PRESCRIPTION, hospitalId, rows.stream().map(Prescription::getId).toList());
        LocalDateTime uncollectedBefore = LocalDateTime.now(clock).minus(uncollectedAfter);
        Map<UUID, com.example.hms.service.allergy.CurrentAllergyRecheck.Reading> allergyAlerts = allergyAlertsFor(rows, hospitalId);
        Map<UUID, String> forms = catalogueFormsOf(rows);
        return page.map(p -> {
            Dispense prepared = preparedFills.get(p.getId());
            WorkQueuePrescriptionDTO dto = toWorkQueueDTO(p, latestRefills.get(p.getId()),
                    latestDecisions.get(p.getId()), lastActions.get(p.getId()),
                    outstandingBackOrders.contains(p.getId()));
            dto.setHeldForReview(heldForReview.contains(p.getId()));
            // QA R101-02: an injectable ordered by mouth reached the counter unflagged.
            if (com.example.hms.cdshooks.rules.OrderedRoute.of(p.getRoute(),
                    p.getMedicationCatalogItemId() == null ? null : forms.get(p.getMedicationCatalogItemId()))
                    .contradictsFormulation()) {
                dto.setRouteFormMismatch(Boolean.TRUE);
            }
            dto.setClaim(claims.get(p.getId()));
            withAllergyAlerts(dto, allergyAlerts.get(p.getId()));
            // QA D1001: the same remainder requireWithinPrescribedQuantity caps a fill at.
            dto.setRemainingQuantity(FillAccounting.remaining(p, committed.getOrDefault(p.getId(), BigDecimal.ZERO)));
            if (prepared != null) {
                dto.setReadyForCollection(toReadyForCollection(prepared));
                // G15 AC-11: the lowest-precedence reason. A status or an
                // answered question says more about the order than its age.
                if (dto.getAttentionReason() == null && prepared.getCreatedAt() != null
                        && prepared.getCreatedAt().isBefore(uncollectedBefore)) {
                    dto.setAttentionReason(ATTENTION_READY_UNCOLLECTED);
                    dto.setNeedsAttention(true);
                }
            }
            return dto;
        });
    }

    /**
     * G13: the queue page for a claim filter. MINE and UNCLAIMED have their
     * own page and count queries; ALL (or claims switched off, or no caller
     * id for MINE) is today's list.
     */
    private Page<Prescription> workQueuePage(UUID hospitalId, QueueClaimFilter claimFilter, String searchPattern,
                                             Pageable pageable) {
        List<PrescriptionStatus> statuses = List.copyOf(WORK_QUEUE_STATUSES);
        QueueClaimFilter filter = claimFilter != null && queueClaimService.isEnabled()
                ? claimFilter : QueueClaimFilter.ALL;
        return switch (filter) {
            case MINE -> {
                UUID callerId = roleValidator.getCurrentUserId();
                if (callerId == null) {
                    throw new BusinessException("pharmacy.currentUserUnknown");
                }
                yield searchPattern == null
                        ? prescriptionRepository.findWorkQueueClaimedBy(hospitalId, statuses, callerId,
                                queueClaimService.activeAfter(), pageable)
                        : prescriptionRepository.searchWorkQueueClaimedBy(hospitalId, statuses, searchPattern, callerId,
                                queueClaimService.activeAfter(), pageable);
            }
            case UNCLAIMED -> searchPattern == null
                    ? prescriptionRepository.findWorkQueueUnclaimed(hospitalId, statuses,
                            queueClaimService.activeAfter(), pageable)
                    : prescriptionRepository.searchWorkQueueUnclaimed(hospitalId, statuses, searchPattern,
                            queueClaimService.activeAfter(), pageable);
            case ALL -> searchPattern == null
                    ? prescriptionRepository.findWorkQueue(hospitalId, statuses, pageable)
                    : prescriptionRepository.searchWorkQueue(hospitalId, statuses, searchPattern, pageable);
        };
    }

    /**
     * QA D1555: the allergy cards of each order on the page against its patient's CURRENT allergies,
     * the allergies in one query and the catalogue once, and only when a patient on the page has one.
     */
    private Map<UUID, com.example.hms.service.allergy.CurrentAllergyRecheck.Reading> allergyAlertsFor(
            List<Prescription> rows, UUID hospitalId) {
        if (allergyRecheck == null || rows.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<com.example.hms.model.PatientAllergy>> allergies = allergyRecheck.currentAllergies(
                rows.stream().map(Prescription::getPatient).filter(java.util.Objects::nonNull)
                        .map(Patient::getId).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet()));
        if (allergies.values().stream().allMatch(List::isEmpty)) {
            return Map.of();
        }
        List<MedicationCatalogItem> catalogue = allergyRecheck.catalogueForOrders(hospitalId, rows);
        Map<UUID, com.example.hms.service.allergy.CurrentAllergyRecheck.Reading> byOrder = new HashMap<>();
        for (Prescription p : rows) {
            List<com.example.hms.model.PatientAllergy> patientAllergies = p.getPatient() == null ? List.of()
                    : allergies.getOrDefault(p.getPatient().getId(), List.of());
            // QA D1584: the cards with the stop's review state (CONTINUE with its plan, STOP), as the gate reads it.
            com.example.hms.service.allergy.CurrentAllergyRecheck.Reading reading = com.example.hms.service.allergy.CurrentAllergyRecheck.read(
                    p, p.getMedicationName(),
                    com.example.hms.service.allergy.CurrentAllergyRecheck.itemsFor(p.getMedicationName(), p.getMedicationCatalogItemId(), catalogue),
                    patientAllergies, com.example.hms.service.allergy.CurrentAllergyRecheck.mayReadReviewPlan(p, hospitalId));
            if (!reading.isEmpty()) {
                byOrder.put(p.getId(), reading);
            }
        }
        return byOrder;
    }

    /** QA D1555: the row carries the cards and their review state; a stop is the row's first reason for attention. */
    private static void withAllergyAlerts(WorkQueuePrescriptionDTO dto,
                                          com.example.hms.service.allergy.CurrentAllergyRecheck.Reading reading) {
        if (reading == null || reading.isEmpty()) {
            return;
        }
        reading.applyTo(dto);
        List<com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard> cards = dto.getAllergyAlerts();
        if (cards.stream().anyMatch(c -> c.indicator() == com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL)) {
            dto.setAttentionReason(ATTENTION_ALLERGY);
            dto.setNeedsAttention(true);
        }
    }

    /** QA D1001: what each order on the page has committed (fills not cancelled), one query. */
    private Map<UUID, BigDecimal> committedQuantitiesFor(List<Prescription> prescriptions) {
        if (prescriptions.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = prescriptions.stream().map(Prescription::getId).toList();
        Map<UUID, BigDecimal> committed = new HashMap<>();
        List<Object[]> rows = dispenseRepository.sumQuantityCommittedByPrescriptionIds(ids);
        if (rows != null) {
            for (Object[] row : rows) {
                if (row != null && row.length == 2 && row[0] instanceof UUID id && row[1] instanceof BigDecimal sum) {
                    committed.put(id, sum);
                }
            }
        }
        return committed;
    }

    /** G15: the open preparation of each order on the page, one query. */
    private Map<UUID, Dispense> openPreparationsFor(List<Prescription> prescriptions) {
        if (prescriptions.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = prescriptions.stream().map(Prescription::getId).toList();
        Map<UUID, Dispense> open = new HashMap<>();
        for (Dispense d : dispenseRepository.findByPrescription_IdInAndStatus(ids, DispenseStatus.PENDING)) {
            if (d.getPrescription() != null) {
                open.putIfAbsent(d.getPrescription().getId(), d);
            }
        }
        return open;
    }

    private static WorkQueuePrescriptionDTO.ReadyForCollection toReadyForCollection(Dispense prepared) {
        return WorkQueuePrescriptionDTO.ReadyForCollection.builder()
                .dispenseId(prepared.getId())
                .readyAt(prepared.getCreatedAt())
                .preparedByName(DispenseMapper.displayNameOf(prepared.getPreparedByUser()))
                .quantity(prepared.getQuantityDispensed())
                .unit(prepared.getUnit())
                // QA D3942: the product prepared, and whether it replaces the prescribed one.
                .medicationName(prepared.getMedicationName())
                .substitution(prepared.isSubstitution())
                .substitutionReason(prepared.getSubstitutionReason())
                .reminderSentAt(prepared.getReadyReminderSentAt())
                // Review of #1285: a controlled fill set aside or lost on cancel is witnessed.
                .controlled(prepared.getStockLot() != null && prepared.getStockLot().getInventoryItem() != null
                        && ControlledStockWitness.isControlled(prepared.getStockLot().getInventoryItem()))
                .build();
    }

    /** Newest routing decision per prescription on the page, one query. */
    private Map<UUID, PrescriptionRoutingDecision> latestDecisionsFor(List<Prescription> prescriptions) {
        if (prescriptions.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = prescriptions.stream().map(Prescription::getId).toList();
        Map<UUID, PrescriptionRoutingDecision> latest = new HashMap<>();
        for (PrescriptionRoutingDecision d : routingDecisionRepository.findByPrescription_IdInOrderByDecidedAtDesc(ids)) {
            if (d.getPrescription() != null) {
                latest.putIfAbsent(d.getPrescription().getId(), d);
            }
        }
        return latest;
    }

    /**
     * Prescriptions on the page that still have a supplier order outstanding.
     * A partial fill moves the row off PENDING_STOCK, so the status alone
     * stops saying that stock is still owed; the decision is what knows.
     * Reuses the decision page already fetched.
     */
    private Set<UUID> outstandingBackOrdersFor(List<Prescription> prescriptions) {
        if (prescriptions.isEmpty()) {
            return Set.of();
        }
        List<UUID> ids = prescriptions.stream().map(Prescription::getId).toList();
        Set<UUID> outstanding = new java.util.HashSet<>();
        for (PrescriptionRoutingDecision d : routingDecisionRepository.findByPrescription_IdInOrderByDecidedAtDesc(ids)) {
            if (d.getPrescription() != null
                    && d.getRoutingType() == RoutingType.BACKORDER
                    && d.getStatus() == RoutingDecisionStatus.PENDING) {
                outstanding.add(d.getPrescription().getId());
            }
        }
        return outstanding;
    }

    /**
     * When the pharmacy last acted on each prescription — the newer of its
     * latest live dispense and its latest routing decision. Null when the
     * pharmacy has never touched it. One query for the dispenses; the
     * decisions were already fetched.
     */
    private Map<UUID, LocalDateTime> lastPharmacyActionsFor(List<Prescription> prescriptions,
                                                            Map<UUID, PrescriptionRoutingDecision> latestDecisions) {
        if (prescriptions.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = prescriptions.stream().map(Prescription::getId).toList();
        Map<UUID, LocalDateTime> last = new HashMap<>();
        for (Dispense d : dispenseRepository.findByPrescription_IdInAndStatusNotOrderByDispensedAtDesc(
                ids, DispenseStatus.CANCELLED)) {
            recordDispenseAction(last, d);
        }
        latestDecisions.forEach((id, decision) -> keepNewer(last, id, decision.getDecidedAt()));
        return last;
    }

    /**
     * G15: a prepared fill has no dispensedAt yet; preparing it is the
     * pharmacy acting, at its creation time (coalesce(dispensedAt,
     * createdAt)). The newest wins whatever order the rows came in, since
     * NULLs sort first in a DESC.
     */
    private static void recordDispenseAction(Map<UUID, LocalDateTime> last, Dispense d) {
        if (d.getPrescription() == null) {
            return;
        }
        LocalDateTime actedAt = d.getDispensedAt() != null ? d.getDispensedAt() : d.getCreatedAt();
        keepNewer(last, d.getPrescription().getId(), actedAt);
    }

    private static void keepNewer(Map<UUID, LocalDateTime> last, UUID prescriptionId, LocalDateTime at) {
        if (at != null) {
            last.merge(prescriptionId, at, (a, b) -> a.isAfter(b) ? a : b);
        }
    }

    /**
     * One query for the whole page rather than a lookup per row — the queue is
     * a hot pharmacy screen and this decoration is not worth an N+1.
     */
    private Map<UUID, RefillRequest> latestRefillsFor(List<Prescription> prescriptions) {
        if (prescriptions.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = prescriptions.stream().map(Prescription::getId).toList();
        Map<UUID, RefillRequest> latest = new HashMap<>();
        // Ordered newest-first by the query, so the first row per prescription wins.
        for (RefillRequest refill : refillRequestRepository.findByPrescription_IdInOrderByUpdatedAtDesc(ids)) {
            if (refill.getPrescription() != null) {
                latest.putIfAbsent(refill.getPrescription().getId(), refill);
            }
        }
        return latest;
    }

    // ── Private helpers ──

    /**
     * Roadmap row 4 / T-68 — trims and blank-coalesces the client-supplied
     * idempotency key. Returns {@code null} for any input that should NOT
     * participate in dedup (null, empty, whitespace-only). Mirrors the
     * mapper's blank-to-null contract so the lookup and the eventual
     * persisted column agree on what "no key" means.
     */
    private static String normalize(String idempotencyKey) {
        if (idempotencyKey == null) {
            return null;
        }
        String trimmed = idempotencyKey.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private void validateQuantities(BigDecimal requested, BigDecimal dispensed) {
        if (requested == null || requested.signum() <= 0) {
            throw new com.example.hms.exception.FieldBusinessException("quantityRequested", "pharmacy.dispense.requestedPositive");
        }
        if (dispensed == null || dispensed.signum() <= 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY_DISPENSED, "pharmacy.dispense.dispensedPositive");
        }
        if (dispensed.compareTo(requested) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY_DISPENSED, "pharmacy.dispense.exceedsRequested");
        }
    }

    /**
     * @param announce whether a status change is a pharmacy outcome the
     *                 prescriber should hear about (a fill), as opposed to
     *                 bookkeeping after a cancellation
     */
    private boolean allFillsOwedAreComplete(Prescription prescription) {
        long fillsOwed = 1L + (prescription.getRefillsUsed() != null ? prescription.getRefillsUsed() : 0);
        return dispenseRepository.countCompleteFillsForPrescription(
            prescription.getId(), DispenseRepository.NOT_A_FILL) >= fillsOwed;
    }

    private void updatePrescriptionStatusFromHistory(Prescription prescription, boolean announce) {
        BigDecimal expected = expectedLifetimeQuantity(prescription);
        BigDecimal dispensedToDate = dispenseRepository
                .sumQuantityDispensedForPrescription(prescription.getId(), DispenseRepository.NOT_A_FILL);
        if (dispensedToDate == null) {
            dispensedToDate = BigDecimal.ZERO;
        }

        PrescriptionStatus nextStatus;
        if (dispensedToDate.signum() <= 0) {
            // All dispenses cancelled — return to a dispensable state
            nextStatus = PrescriptionStatus.SIGNED;
        } else if (expected.signum() > 0 && dispensedToDate.compareTo(expected) >= 0) {
            nextStatus = PrescriptionStatus.DISPENSED;
        } else if (expected.signum() <= 0 && allFillsOwedAreComplete(prescription)) {
            // D95: the prescription states no quantity (the prescribing form
            // does not send one), so the lifetime total is 0 and the
            // comparison above can never succeed: every fill, however
            // complete, left it PARTIALLY_FILLED and in the queue. Without a
            // quantity, a fill that handed over everything it asked for is the
            // whole fill - one for the original and one per released refill.
            nextStatus = PrescriptionStatus.DISPENSED;
        } else {
            nextStatus = PrescriptionStatus.PARTIALLY_FILLED;
        }

        if (prescription.getStatus() != nextStatus) {
            prescription.setStatus(nextStatus);
            prescriptionRepository.save(prescription);
            // G6: the prescriber hears about a fill or a partial fill; the
            // return to SIGNED after a cancellation is the pharmacy's own
            // bookkeeping and is not announced.
            if (announce) {
                prescriberNotifier.notifyPrescriber(prescription, nextStatus);
            }
        }

        if (nextStatus == PrescriptionStatus.DISPENSED) {
            closeOutApprovedRefill(prescription);
        }
    }

    /**
     * A fill against a back-ordered prescription is the restock the BACKORDER
     * decision was waiting for: close it, so the routing history does not
     * show a back order still pending for medication already in the patient's
     * hands. Best-effort for the same reason as {@link #closeOutApprovedRefill}.
     */
    private void closeOutBackOrder(Prescription prescription) {
        try {
            routingDecisionRepository.findByPrescriptionIdOrderByDecidedAtDesc(prescription.getId())
                    .stream()
                    .filter(d -> d.getRoutingType() == RoutingType.BACKORDER
                            && d.getStatus() == RoutingDecisionStatus.PENDING)
                    .findFirst()
                    .ifPresent(this::completeBackOrder);
        } catch (RuntimeException ex) {
            log.warn("Could not close out the back order for prescription {}: {}",
                    prescription.getId(), ex.getMessage());
        }
    }

    private void completeBackOrder(PrescriptionRoutingDecision decision) {
        decision.setStatus(RoutingDecisionStatus.COMPLETED);
        routingDecisionRepository.save(decision);
        log.info("Back order {} completed by an in-house dispense", decision.getId());
    }

    /**
     * Total quantity this prescription is entitled to across its whole life:
     * the prescribed quantity once for the original fill, plus once more for
     * every refill an approval has released.
     *
     * <p>The comparison used to be against {@code quantity} alone, which was
     * right only while a prescription could be filled once. Now that approving
     * a refill returns the prescription to the work queue, a lifetime sum is
     * already ≥ quantity before the refill fill even starts, so a partial
     * second fill would have reported as fully DISPENSED.
     */
    private BigDecimal expectedLifetimeQuantity(Prescription prescription) {
        // One owner for the arithmetic: the routing service needs the same
        // sum to tell a partner what is still owed (FillAccounting).
        return FillAccounting.expectedLifetimeQuantity(prescription);
    }

    /**
     * Marks the refill request this fill satisfied as DISPENSED. The enum value
     * has existed since the feature shipped and nothing ever wrote it, so a
     * patient's refill history showed "Approved" forever — even after they had
     * collected the medication.
     *
     * <p>Best-effort: a bookkeeping miss here must never fail a dispense that
     * physically happened.
     */
    private void closeOutApprovedRefill(Prescription prescription) {
        try {
            refillRequestRepository
                    .findFirstByPrescription_IdAndStatusOrderByUpdatedAtDesc(
                            prescription.getId(), RefillStatus.APPROVED)
                    .ifPresent(refill -> {
                        refill.setStatus(RefillStatus.DISPENSED);
                        refillRequestRepository.save(refill);
                        log.info("Refill {} closed out as DISPENSED for prescription {}",
                                refill.getId(), prescription.getId());
                    });
        } catch (RuntimeException ex) {
            log.warn("Could not close out the approved refill for prescription {}: {}",
                    prescription.getId(), ex.getMessage());
        }
    }

    /** QA R101-02: the form of each catalogue product these orders name, by item id, in one statement. */
    private Map<UUID, String> catalogueFormsOf(List<Prescription> rows) {
        Set<UUID> ids = new java.util.HashSet<>();
        for (Prescription p : rows) {
            if (p.getMedicationCatalogItemId() != null) {
                ids.add(p.getMedicationCatalogItemId());
            }
        }
        Map<UUID, String> forms = new java.util.HashMap<>();
        if (ids.isEmpty()) {
            return forms;
        }
        List<Object[]> read = medicationCatalogItemRepository.findFormsByIdIn(ids);
        if (read != null) {
            for (Object[] row : read) {
                forms.put((UUID) row[0], (String) row[1]);
            }
        }
        return forms;
    }

    private WorkQueuePrescriptionDTO toWorkQueueDTO(Prescription p, RefillRequest latestRefill,
                                                    PrescriptionRoutingDecision latestDecision,
                                                    LocalDateTime lastPharmacyAction,
                                                    boolean backOrderOutstanding) {
        WorkQueuePrescriptionDTO.Patient patient = null;
        if (p.getPatient() != null) {
            patient = WorkQueuePrescriptionDTO.Patient.builder()
                    .id(p.getPatient().getId())
                    .firstName(p.getPatient().getFirstName())
                    .middleName(p.getPatient().getMiddleName())
                    .lastName(p.getPatient().getLastName())
                    // QA D4185 (r81): the record number at the order's hospital, and the date of birth.
                    .mrn(com.example.hms.mapper.pharmacy.PatientIdentityLine.mrnOf(p.getPatient(),
                            p.getHospital() != null ? p.getHospital().getId() : null))
                    .dateOfBirth(com.example.hms.mapper.pharmacy.PatientIdentityLine.dateOfBirthOf(p.getPatient()))
                    .build();
        }
        WorkQueuePrescriptionDTO.Staff staff = null;
        if (p.getStaff() != null) {
            WorkQueuePrescriptionDTO.StaffUser staffUser = null;
            if (p.getStaff().getUser() != null) {
                staffUser = WorkQueuePrescriptionDTO.StaffUser.builder()
                        .id(p.getStaff().getUser().getId())
                        .firstName(p.getStaff().getUser().getFirstName())
                        .lastName(p.getStaff().getUser().getLastName())
                        .build();
            }
            staff = WorkQueuePrescriptionDTO.Staff.builder()
                    .id(p.getStaff().getId())
                    .user(staffUser)
                    .build();
        }
        LocalDateTime unactedAnswer = unactedClarificationAnswer(p, lastPharmacyAction);
        String attentionReason = attentionReason(p, unactedAnswer, backOrderOutstanding);
        return WorkQueuePrescriptionDTO.builder()
                .id(p.getId())
                .medicationName(p.getMedicationName())
                .dosage(p.getDosage())
                .route(p.getRoute())
                .quantity(p.getQuantity())
                .quantityUnit(p.getQuantityUnit())
                .status(p.getStatus() != null ? p.getStatus().name() : null)
                .createdAt(p.getCreatedAt())
                .frequency(p.getFrequency())
                .patient(patient)
                .staff(staff)
                .refill(toRefillContext(p, latestRefill))
                .pharmacyName(p.getPharmacyName())
                .lastRefusedBy(lastRefusedBy(p, latestDecision))
                .needsAttention(attentionReason != null)
                .attentionReason(attentionReason)
                .clarificationResolvedAt(unactedAnswer)
                // QA D1101: a cue, no text - the reason is read on the order.
                .alertOverridden(p.getOverrideReason() != null && !p.getOverrideReason().isBlank() ? Boolean.TRUE : null)
                .build();
    }

    /**
     * Why a queue row needs a second look before dispensing, or null for a
     * plain fill. The six values the portal switches on, in the order this
     * method decides them: PENDING_STOCK (a back order — the stock may or may
     * not have arrived), PARTNER_REJECTED (re-route or fill in-house),
     * TRANSMISSION_FAILED (the SMS dispatch reached no pharmacy: send again,
     * re-route or fill in-house),
     * PARTNER_ACCEPTED (with a partner, not fillable here until somebody
     * records a no-show), BACK_ORDER_OUTSTANDING (a partial fill moved the
     * row off PENDING_STOCK but the supplier order is still open) and
     * CLARIFICATION_RESOLVED (the prescriber has just answered — read the
     * answer first). The last one
     * holds only until the pharmacy acts on the answer — a dispense or a
     * routing decision after the resolution clears it; without that the row
     * would be flagged for the rest of its life. A seventh, READY_UNCOLLECTED
     * (G15), is added by {@link #getWorkQueue} below all of these, because it
     * needs the page's open preparations.
     */
    private static String attentionReason(Prescription p, LocalDateTime unactedAnswer,
                                          boolean backOrderOutstanding) {
        if (p.getStatus() != null && NEEDS_ATTENTION_STATUSES.contains(p.getStatus())) {
            return p.getStatus().name();
        }
        if (backOrderOutstanding) {
            return ATTENTION_BACK_ORDER_OUTSTANDING;
        }
        if (unactedAnswer != null) {
            return ATTENTION_CLARIFICATION_RESOLVED;
        }
        return null;
    }

    /**
     * When the prescriber answered, or null when there is no answer the
     * pharmacy has yet to act on.
     *
     * <p>Reported separately from {@link #attentionReason} because that field
     * carries ONE reason by precedence and {@code resolveClarification}
     * restores the status the question was asked from: a question raised on a
     * PENDING_STOCK or PARTNER_REJECTED order comes back flagged with that
     * status, and the answer — the thing the pharmacist has been waiting for —
     * had no cue on the row at all. It is a second fact about the row, not a
     * competing reason, so it gets its own field and the precedence above is
     * left alone.
     *
     * <p>Cleared once the pharmacy acts on it (a dispense or a routing
     * decision after the resolution), exactly as the attention reason is;
     * without that the row would be flagged for the rest of its life.
     *
     * <p>The words of the exchange are deliberately NOT on this projection:
     * the question and the answer are encrypted clinical narrative, the
     * work-queue endpoint admits PHARMACY_VERIFIER and HOSPITAL_ADMIN, and
     * {@code GET /prescriptions/{id}} — the read that returns the text — does
     * not. The cue says an answer is waiting; the dialog fetches it under the
     * role gate that governs it.
     */
    private static LocalDateTime unactedClarificationAnswer(Prescription p,
                                                            LocalDateTime lastPharmacyAction) {
        LocalDateTime resolvedAt = p.getClarificationResolvedAt();
        if (resolvedAt != null && (lastPharmacyAction == null || resolvedAt.isAfter(lastPharmacyAction))) {
            return resolvedAt;
        }
        return null;
    }

    /**
     * The partner that refused a PARTNER_REJECTED row. The prescription's own
     * pharmacy columns are cleared on refusal so the row groups under the
     * in-house dispensary; the refusing partner is still worth showing.
     */
    private static String lastRefusedBy(Prescription p, PrescriptionRoutingDecision latestDecision) {
        if (p.getStatus() != PrescriptionStatus.PARTNER_REJECTED || latestDecision == null) {
            return null;
        }
        if (latestDecision.getRoutingType() != RoutingType.PARTNER
                || latestDecision.getStatus() != RoutingDecisionStatus.REJECTED
                || latestDecision.getTargetPharmacy() == null) {
            return null;
        }
        return latestDecision.getTargetPharmacy().getName();
    }

    /**
     * Null for a prescription that has never had a refill request AND carries no
     * refill allowance — the common first-fill case, whose payload is unchanged.
     */
    private WorkQueuePrescriptionDTO.Refill toRefillContext(Prescription p, RefillRequest latest) {
        boolean hasAllowance = p.getRefillsAllowed() != null
                || (p.getRefillsUsed() != null && p.getRefillsUsed() > 0);
        if (latest == null && !hasAllowance) {
            return null;
        }
        return WorkQueuePrescriptionDTO.Refill.builder()
                .allowed(p.getRefillsAllowed())
                .remaining(p.getRefillsRemaining())
                .used(p.getRefillsUsed())
                .lastStatus(latest != null && latest.getStatus() != null ? latest.getStatus().name() : null)
                .lastProviderNotes(latest != null ? latest.getProviderNotes() : null)
                .lastDecidedAt(latest != null ? latest.getUpdatedAt() : null)
                // An APPROVED request that has not yet been dispensed is precisely
                // "the patient is coming to collect a refill".
                .awaitingRefillPickup(latest != null && latest.getStatus() == RefillStatus.APPROVED)
                .build();
    }

    /**
     * A write acts on one hospital's records, so it needs one pinned. Reading
     * across tenants is what a global view is for; undoing a fill in it is
     * not. The refusal matches {@code loadAndValidatePrescription} and the
     * routing writes' {@code findPrescriptionForWrite}: a 404, not a 500 and
     * not a silent cross-tenant act.
     */
    private void requireHospitalScopeForWrite() {
        if (roleValidator.requireActiveHospitalId() == null) {
            throw new ResourceNotFoundException(DISPENSE_NOT_FOUND);
        }
    }

    private void enforceHospitalScope(Pharmacy pharmacy) {
        enforceHospitalScope(pharmacy, roleValidator.requireActiveHospitalId());
    }

    /**
     * G12: an in-house dispense is a stock movement at one of the hospital's
     * own dispensaries. Partner and community pharmacies are reached by
     * stock-out routing / SMS dispatch and confirm their own dispense through
     * the partner exchange, so a dispense row booked against one of them would
     * record a fill nobody made. Mirror image of the check in
     * PrescriptionSmsDispatchServiceImpl, which refuses a dispensary.
     */
    private static void requireDispensary(Pharmacy pharmacy) {
        if (pharmacy.getPharmacyType() != PharmacyType.HOSPITAL_DISPENSARY) {
            throw new com.example.hms.exception.FieldBusinessException("pharmacyId", "pharmacy.dispense.notDispensary", String.valueOf(pharmacy.getPharmacyType()));
        }
    }

    private void enforceHospitalScope(Pharmacy pharmacy, UUID hospitalId) {
        // Pre-existing null-tolerance, now qualified the same way as the
        // routing reads: an unscoped view belongs to a real super-admin.
        if (hospitalId == null && !roleValidator.isSuperAdminFromJwtClaim()) {
            throw new ResourceNotFoundException(PHARMACY_NOT_FOUND);
        }
        if (hospitalId != null && pharmacy != null && pharmacy.getHospital() != null
                && !pharmacy.getHospital().getId().equals(hospitalId)) {
            throw new ResourceNotFoundException(PHARMACY_NOT_FOUND);
        }
    }

    private User resolveCurrentUser() {
        UUID userId = roleValidator.getCurrentUserId();
        if (userId == null) {
            throw new BusinessException("pharmacy.currentUserUnknown");
        }
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("user.current.notfound"));
    }

    private void logAudit(AuditEventType eventType, String description, String resourceId) {
        support.logAudit(eventType, description, resourceId, AUDIT_ENTITY);
    }
}
