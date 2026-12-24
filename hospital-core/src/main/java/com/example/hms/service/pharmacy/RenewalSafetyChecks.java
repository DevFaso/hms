package com.example.hms.service.pharmacy;

import com.example.hms.cdshooks.CdsCriticalBlockException;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.cdshooks.dto.CdsHookDtos.Source;
import com.example.hms.cdshooks.rules.CdsRuleEngine;
import com.example.hms.cdshooks.rules.OtherHospitalOrders;
import com.example.hms.enums.AllergyReviewDecision;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.DispenseStatus;
import com.example.hms.exception.RenewalDoseReviewRequiredException;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.prescription.AllergyReviewStateDTO;
import com.example.hms.payload.dto.prescription.RenewalOrderContextDTO;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.PrescriptionService;
import com.example.hms.service.allergy.CrossReactivityAdvisory;
import com.example.hms.service.allergy.CurrentAllergyRecheck;
import com.example.hms.service.clinicalrules.ClinicalOverrideReason;
import com.example.hms.utility.DisplayDates;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * QA R117 RT-K: approving a renewal releases the SAME order to the pharmacy again (it writes no new order), and
 * it used to run none of the checks a prescription runs: an approval weeks later said nothing of a medicine
 * prescribed since, of another order of the same medicine, or of an allergy recorded since. The pharmacy's own
 * gates still re-read the allergies ({@link CurrentAllergyRecheck}), but the prescriber decided blind.
 *
 * <p>The approval now reads the order as its signature would, at the moment of the decision:
 * <ul>
 *   <li>the decision-support cards of the saved order ({@code PrescriptionService#decisionSupportOfSavedOrder}:
 *       the engine the signature runs: interactions, duplicates, dose and route checks). A hard stop refuses
 *       the approval as it refuses a signature;</li>
 *   <li>the allergy conflict the order meets now. An unreviewed conflict, or one the prescriber reviewed as
 *       STOP, refuses the approval: Policy 4 lets it pass only under a CONTINUE review recorded on the order
 *       ({@code PrescriptionService#reviewAllergyConflict}), and this class takes no reason in its place;</li>
 *   <li>the patient's other running orders of the same medicine at this hospital, whenever they were written
 *       (the duplicate rule looks back seven days only, which a renewal usually outlives).</li>
 * </ul>
 * Whatever is found is answered to the first press of « Approuver » with the cards and a token; the approval
 * passes only when the same findings come back with that token (so they were shown), and with a written reason
 * whenever a card is critical or is one the signature holds ({@link #needsReason}). The acknowledgement is audited.
 *
 * <p>The engine's cards are read through the signature's own gates
 * ({@code PrescriptionService#holdsAtSignatureOfSavedOrder}), so an approval never releases with one confirmation
 * what a signature holds: a hard stop is refused with the signature's message; a card held at the signature
 * needs the reason; a dose that waits for a second person's review is released only once that review is
 * recorded on the order, by somebody other than the approver. The signature's urgent exception is not offered
 * here: a renewal is asked for in advance, and the review it would defer is the one still missing.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RenewalSafetyChecks {

    /** The field the refusal that shows the findings is about. Not a request field: the token answers it. */
    public static final String FIELD = "renewalChecks";
    /** The request field of the reason a critical finding is approved with. */
    public static final String REASON_FIELD = "checksReason";
    /** The prefix of the token on each card of a refusal; the request sends the token back. */
    public static final String KEY_PREFIX = "renewal:";

    static final String MSG_CONFIRM = "patient.refill.approve.checksToConfirm";
    static final String MSG_ALLERGY_REVIEW_FIRST = "patient.refill.approve.allergyReviewFirst";
    static final String MSG_ALLERGY_STOPPED = "patient.refill.approve.allergyStopped";
    static final String MSG_ALLERGY_REVIEW_BY_PHYSICIAN = "patient.refill.approve.allergyReviewByPhysician";
    static final String MSG_DOSE_REVIEW_FIRST = "patient.refill.approve.doseReviewFirst";
    static final String MSG_DOSE_REVIEW_OWN = "patient.refill.approve.doseReviewOwn";

    /** {@code Prescription.overrideReason}'s {@code @Size}. */
    private static final int REASON_MAX = 1024;
    private static final String REASON_SEPARATOR = " | ";

    private final PrescriptionService prescriptions;
    private final PrescriptionRepository prescriptionRepository;
    private final DispenseRepository dispenseRepository;
    private final CurrentAllergyRecheck allergyRecheck;
    private final CdsRuleEngine cdsRuleEngine;
    private final AuditEventLogService audit;

    /** The order as the prescriber wrote it, with its dates and the count of its running namesakes. */
    public RenewalOrderContextDTO contextOf(Prescription order) {
        return contextOf(order, new HashMap<>());
    }

    /**
     * The same, for a list of requests: {@code patientOrders} is the caller's memo for that one list (the
     * patient's orders at a hospital, read once however many of their requests the list holds).
     */
    public RenewalOrderContextDTO contextOf(Prescription order, Map<String, List<Prescription>> patientOrders) {
        return RenewalOrderContextDTO.builder()
            .dosage(order.getDosage())
            .doseUnit(order.getDoseUnit())
            .route(order.getRoute())
            .frequency(order.getFrequency())
            .duration(order.getDuration())
            .quantity(order.getQuantity())
            .quantityUnit(order.getQuantityUnit())
            .instructions(order.getInstructions())
            .prescribedAt(order.getSignedAt() != null ? order.getSignedAt() : order.getCreatedAt())
            .lastDispensedAt(lastDispensedAt(order))
            .refillsAllowed(order.getRefillsAllowed())
            .refillsUsed(order.getRefillsUsed())
            .otherActiveOrders(otherRunningOrders(order, patientOrders).size())
            .build();
    }

    private LocalDateTime lastDispensedAt(Prescription order) {
        if (order.getId() == null) {
            return null;
        }
        // Newest first; a fill prepared and not handed over (PENDING) is not a dispensing yet.
        return dispenseRepository
            .findByPrescription_IdInAndStatusNotOrderByDispensedAtDesc(List.of(order.getId()), DispenseStatus.CANCELLED)
            .stream().filter(fill -> fill.getStatus() != DispenseStatus.PENDING)
            .map(Dispense::getDispensedAt).filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    /**
     * The patient's other orders of the same medicine at the order's own hospital that still run: in force or
     * proposed, and not a course long finished. The same medicine is the same catalogue item or code, a name
     * that contains the other, or a name the order's catalogue item answers to (a brand of its ingredient).
     */
    public List<Prescription> otherRunningOrders(Prescription order) {
        return otherRunningOrders(order, new HashMap<>());
    }

    private List<Prescription> otherRunningOrders(Prescription order, Map<String, List<Prescription>> patientOrders) {
        UUID hospitalId = order.getHospital() != null ? order.getHospital().getId() : null;
        UUID patientId = order.getPatient() != null ? order.getPatient().getId() : null;
        if (hospitalId == null || patientId == null) {
            return List.of();
        }
        MedicationCatalogItem item = cdsRuleEngine.itemOf(order, hospitalId);
        // Only the orders that still run are kept: the test on the medicine is then about a handful of rows.
        List<Prescription> running = patientOrders.computeIfAbsent(patientId + "|" + hospitalId,
            key -> prescriptionRepository.findByPatient_IdAndHospital_Id(patientId, hospitalId).stream()
                .filter(CdsRuleEngine::inForceOrProposed)
                .filter(OtherHospitalOrders::stillRunning)
                .toList());
        return running.stream()
            .filter(other -> other.getId() != null && !other.getId().equals(order.getId()))
            .filter(other -> sameMedicine(order, item, other))
            .toList();
    }

    private static boolean sameMedicine(Prescription order, MedicationCatalogItem item, Prescription other) {
        if (order.getMedicationCatalogItemId() != null
                && order.getMedicationCatalogItemId().equals(other.getMedicationCatalogItemId())) {
            return true;
        }
        if (order.getMedicationCode() != null && !order.getMedicationCode().isBlank()
                && order.getMedicationCode().equalsIgnoreCase(other.getMedicationCode())) {
            return true;
        }
        String mine = lower(order.getMedicationName());
        String theirs = lower(other.getMedicationName());
        if (!mine.isEmpty() && !theirs.isEmpty() && (mine.contains(theirs) || theirs.contains(mine))) {
            return true;
        }
        return item != null && OrderedDrugIdentity.agrees(other.getMedicationName(), item);
    }

    private static String lower(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * The gate of an approval. Nothing found: it passes. Otherwise it passes only with the token of these very
     * findings and, when one is critical or held at the signature, a sufficient reason.
     *
     * @throws CdsCriticalBlockException with the cards to show: a hard stop, an allergy conflict that waits for
     *         its review or was stopped, a dose review not recorded, findings not shown yet (or changed since),
     *         or a missing reason
     */
    public void requirePassed(Prescription order, UUID approverUserId, String givenToken, String givenReason) {
        List<CdsCard> found = findings(order, approverUserId);
        if (found.isEmpty()) {
            return;
        }
        String token = token(order, approverUserId, found);
        List<CdsCard> shown = found.stream().map(card -> card.withExceptionKey(KEY_PREFIX + token)).toList();
        if (!token.equals(stripPrefix(givenToken))) {
            throw new CdsCriticalBlockException(MessageUtil.resolveOrRaw(MSG_CONFIRM), shown, FIELD);
        }
        boolean reasoned = found.stream().anyMatch(RenewalSafetyChecks::needsReason);
        String reason = givenReason == null ? "" : ClinicalOverrideReason.trim(givenReason);
        if (reasoned && !ClinicalOverrideReason.isSufficient(reason)) {
            throw new CdsCriticalBlockException(MessageUtil.resolveOrRaw("clinical.override.reasonMin"), shown, REASON_FIELD);
        }
        if (reasoned) {
            keepReason(order, reason);
        }
        auditAfterCommit(order, approverUserId, found, token, reasoned ? reason : null);
    }

    /**
     * Whether a finding is approved only with a written reason: a critical one, and one the signature holds
     * by its flags whatever its colour (a dose check that failed, an adult paracetamol alert, a route mismatch
     * not acknowledged, a dose under review). The portal reads the same three properties of the card.
     */
    public static boolean needsReason(CdsCard card) {
        return card.indicator() == CdsCard.Indicator.CRITICAL || card.needsReasonAtSignature() || card.requiresReview();
    }

    /**
     * The reason stays on the order, where the reason of a signature stays (the caller saves the order with the
     * released fill). When both do not fit the column, the older text is cut: this approval rests on the new one.
     */
    private static void keepReason(Prescription order, String reason) {
        String held = order.getOverrideReason();
        if (held == null || held.isBlank()) {
            order.setOverrideReason(reason);
        } else if (!held.contains(reason)) {
            int room = REASON_MAX - reason.length() - REASON_SEPARATOR.length();
            order.setOverrideReason(room > 0
                ? held.substring(0, Math.min(room, held.length())) + REASON_SEPARATOR + reason : reason);
        }
    }

    /** What the approval must be shown: the engine's cards, the allergy cards, the other running orders. */
    private List<CdsCard> findings(Prescription order, UUID approverUserId) {
        // The signature's own gates: a hard stop is refused in there, with the signature's message.
        PrescriptionService.SignatureHolds holds = prescriptions.holdsAtSignatureOfSavedOrder(order, approverUserId);
        List<CdsCard> found = new ArrayList<>(allergyCards(order, approverUserId));
        requireDoseReviewRecorded(order, holds);
        found.addAll(holds.cards());
        otherOrdersCard(order).ifPresent(found::add);
        return found;
    }

    /**
     * A dose that waits for its second person's review is not released again before that review is recorded.
     *
     * <p>The requirement is written on the order with the refusal, as the signature writes it (QA D1142), and
     * the refusal does not roll it back ({@link RenewalDoseReviewRequiredException}): the reviewer is offered
     * "Record the dose review" only on an order that carries it, and an order signed before its rule asked for
     * a review carried nothing. Consequence, wanted: the pharmacy's counter holds the fills of that order too
     * until the review ({@code ControlledSubstanceGuard.requireDispensable}), as for any order under review.
     */
    private void requireDoseReviewRecorded(Prescription order, PrescriptionService.SignatureHolds holds) {
        PrescriptionService.DoseReview review = holds.doseReview();
        List<CdsCard> cards = holds.cards().stream().filter(CdsCard::requiresReview).toList();
        if (review == PrescriptionService.DoseReview.OPEN || review == PrescriptionService.DoseReview.OPEN_URGENT_ADMITTED) {
            if (!order.isPediatricDoseReviewRequired()) {
                order.setPediatricDoseReviewRequired(true);
                prescriptionRepository.save(order);
            }
            throw new RenewalDoseReviewRequiredException(MessageUtil.resolveOrRaw(MSG_DOSE_REVIEW_FIRST), cards);
        }
        if (review == PrescriptionService.DoseReview.RECORDED_BY_RELEASER) {
            // Nobody else can review it again (one review per order): the way out is said, not a second review.
            throw new CdsCriticalBlockException(MessageUtil.resolveOrRaw(MSG_DOSE_REVIEW_OWN), cards);
        }
    }

    /**
     * The allergy conflict as it stands now. Policy 4: only an authorized prescriber's CONTINUE review of this
     * very conflict, recorded on the order, lets the medicine through; nothing sent with the approval replaces it.
     */
    private List<CdsCard> allergyCards(Prescription order, UUID approverUserId) {
        List<CdsCard> cards = new ArrayList<>();
        Optional<CurrentAllergyRecheck.Conflict> conflict = allergyRecheck.currentConflict(order);
        if (conflict.isPresent()) {
            CurrentAllergyRecheck.Stop stop = conflict.get().stop();
            AllergyReviewDecision decision = conflict.get().reviewToken().equals(order.getAllergyReviewToken())
                ? order.getAllergyReviewDecision() : null;
            if (decision == AllergyReviewDecision.STOP) {
                throw new CdsCriticalBlockException(MessageUtil.resolveOrRaw(MSG_ALLERGY_STOPPED, stop.allergen()),
                    List.of(stop.card()), CurrentAllergyRecheck.HOLD_FIELD, AllergyReviewStateDTO.State.STOP.name());
            }
            if (decision != AllergyReviewDecision.CONTINUE) {
                // A nurse or a midwife who prescribed cannot record that review: the refusal names who can.
                throw new CdsCriticalBlockException(
                    MessageUtil.resolveOrRaw(prescriptions.mayReviewAllergyConflict(order, approverUserId)
                        ? MSG_ALLERGY_REVIEW_FIRST : MSG_ALLERGY_REVIEW_BY_PHYSICIAN, stop.allergen()),
                    List.of(stop.card()), CurrentAllergyRecheck.HOLD_FIELD,
                    AllergyReviewStateDTO.State.AWAITING_REVIEW.name());
            }
            cards.add(stop.card());
        }
        CrossReactivityAdvisory.card(order.getMedicationName(), allergyRecheck.currentAllergies(order))
            .ifPresent(cards::add);
        return cards;
    }

    /** One warning for the other running orders of the same medicine, naming each one. */
    private Optional<CdsCard> otherOrdersCard(Prescription order) {
        List<Prescription> others = otherRunningOrders(order);
        if (others.isEmpty()) {
            return Optional.empty();
        }
        String summary = MessageUtil.resolveOrRaw(
            others.size() == 1 ? "refill.checks.otherOrders.summary.one" : "refill.checks.otherOrders.summary.many",
            String.valueOf(order.getMedicationName()), others.size());
        List<String> named = others.stream()
            .map(other -> MessageUtil.resolveOrRaw("refill.checks.otherOrders.item",
                String.valueOf(other.getMedicationName()),
                DisplayDates.date(other.getCreatedAt() == null ? null : other.getCreatedAt().toLocalDate()),
                other.getStatus() == null ? "" : other.getStatus().localizedLabel()))
            .toList();
        String detail = MessageUtil.resolveOrRaw("refill.checks.otherOrders.detail", String.join(" ; ", named));
        return Optional.of(new CdsCard(summary, detail, CdsCard.Indicator.WARNING,
            new Source(MessageUtil.resolveOrRaw("refill.checks.source"), null, null),
            null, null, null, "renewal-other-orders-" + order.getId()));
    }

    /**
     * What the acknowledgement answers: this order, this approver and these findings as they read (the cards'
     * own identifiers are random, so their wording is what is compared). A finding added, removed or reworded
     * since the cards were shown gives another token, and the cards are shown again.
     */
    static String token(Prescription order, UUID approverUserId, List<CdsCard> found) {
        StringBuilder payload = new StringBuilder().append(order.getId()).append('|').append(approverUserId);
        found.stream()
            .map(card -> card.indicator() + "|" + card.summary() + "|" + card.detail())
            .sorted()
            .forEach(line -> payload.append('\n').append(line));
        return digest(payload.toString());
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String stripPrefix(String token) {
        if (token == null) {
            return null;
        }
        String trimmed = token.trim();
        return trimmed.startsWith(KEY_PREFIX) ? trimmed.substring(KEY_PREFIX.length()) : trimmed;
    }

    /** Ids, digests and counts only, as the prescription's own override audit (the row is not encrypted). */
    private void auditAfterCommit(Prescription order, UUID approverUserId, List<CdsCard> found, String token,
                                  String reason) {
        UUID orderId = order.getId();
        UUID patientId = order.getPatient() != null ? order.getPatient().getId() : null;
        UUID assignmentId = order.getAssignment() != null ? order.getAssignment().getId() : null;
        long critical = found.stream().filter(card -> card.indicator() == CdsCard.Indicator.CRITICAL).count();
        long held = found.stream().filter(RenewalSafetyChecks::needsReason).count();
        String details = "{\"findings\":" + found.size() + ",\"criticalAlerts\":" + critical
            + ",\"heldAlerts\":" + held
            + ",\"checksToken\":\"" + token + "\",\"reasonDigest\":"
            + (reason == null ? "null" : "\"" + digest(reason) + "\"") + "}";
        TransactionCallbacks.afterCommit(() -> {
            try {
                audit.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.PRESCRIPTION_CDS_OVERRIDDEN)
                    .status(AuditStatus.SUCCESS)
                    .userId(approverUserId)
                    .assignmentId(assignmentId)
                    .patientId(patientId)
                    .eventDescription("Decision-support findings acknowledged at the approval of a renewal")
                    .details(details)
                    .entityType("PRESCRIPTION")
                    .resourceId(orderId != null ? orderId.toString() : null)
                    .build());
            } catch (RuntimeException ex) {
                log.warn("Renewal checks audit not written for prescription {}: {}", orderId, ex.getClass().getSimpleName());
            }
        });
    }
}
