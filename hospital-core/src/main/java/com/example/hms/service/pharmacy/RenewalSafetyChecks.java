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
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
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
 * passes only when the same findings come back with that token (so they were shown), and, when one is critical,
 * with a written reason, as a prescription's critical alert needs. The acknowledgement is audited.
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
            .otherActiveOrders(otherRunningOrders(order).size())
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
        UUID hospitalId = order.getHospital() != null ? order.getHospital().getId() : null;
        UUID patientId = order.getPatient() != null ? order.getPatient().getId() : null;
        if (hospitalId == null || patientId == null) {
            return List.of();
        }
        MedicationCatalogItem item = cdsRuleEngine.itemOf(order, hospitalId);
        return prescriptionRepository.findByPatient_IdAndHospital_Id(patientId, hospitalId).stream()
            .filter(other -> other.getId() != null && !other.getId().equals(order.getId()))
            .filter(CdsRuleEngine::inForceOrProposed)
            .filter(OtherHospitalOrders::stillRunning)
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
     * findings and, when one is critical, a sufficient reason.
     *
     * @throws CdsCriticalBlockException with the cards to show: a hard stop, an allergy conflict that waits for
     *         its review or was stopped, findings not shown yet (or changed since), or a missing reason
     */
    public void requirePassed(Prescription order, UUID approverUserId, String givenToken, String givenReason) {
        List<CdsCard> found = findings(order);
        if (found.isEmpty()) {
            return;
        }
        String token = token(order, approverUserId, found);
        List<CdsCard> shown = found.stream().map(card -> card.withExceptionKey(KEY_PREFIX + token)).toList();
        if (!token.equals(stripPrefix(givenToken))) {
            throw new CdsCriticalBlockException(MessageUtil.resolveOrRaw(MSG_CONFIRM), shown, FIELD);
        }
        boolean critical = found.stream().anyMatch(card -> card.indicator() == CdsCard.Indicator.CRITICAL);
        String reason = givenReason == null ? "" : ClinicalOverrideReason.trim(givenReason);
        if (critical && !ClinicalOverrideReason.isSufficient(reason)) {
            throw new CdsCriticalBlockException(MessageUtil.resolveOrRaw("clinical.override.reasonMin"), shown, REASON_FIELD);
        }
        if (critical) {
            keepReason(order, reason);
        }
        auditAfterCommit(order, approverUserId, found, token, critical ? reason : null);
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
    private List<CdsCard> findings(Prescription order) {
        List<CdsCard> engine = prescriptions.decisionSupportOfSavedOrder(order);
        for (CdsCard card : engine) {
            if (card.blocksOverride()) {
                throw new CdsCriticalBlockException(
                    MessageUtil.resolveOrRaw("prescription.cds.hardStop", card.summary()), engine);
            }
        }
        List<CdsCard> found = new ArrayList<>(allergyCards(order));
        found.addAll(engine);
        otherOrdersCard(order).ifPresent(found::add);
        return found;
    }

    /**
     * The allergy conflict as it stands now. Policy 4: only an authorized prescriber's CONTINUE review of this
     * very conflict, recorded on the order, lets the medicine through; nothing sent with the approval replaces it.
     */
    private List<CdsCard> allergyCards(Prescription order) {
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
                throw new CdsCriticalBlockException(
                    MessageUtil.resolveOrRaw(MSG_ALLERGY_REVIEW_FIRST, stop.allergen()),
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
        String details = "{\"findings\":" + found.size() + ",\"criticalAlerts\":" + critical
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
