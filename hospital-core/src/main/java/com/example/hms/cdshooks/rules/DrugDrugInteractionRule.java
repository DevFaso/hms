package com.example.hms.cdshooks.rules;

import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.cdshooks.dto.CdsHookDtos.Source;
import com.example.hms.enums.InteractionSeverity;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.DrugInteraction;
import com.example.hms.repository.DrugInteractionRepository;
import com.example.hms.service.pharmacy.InteractingDrug;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pairs the proposed prescription with each other order on the
 * patient (in force, or a proposal the patient may soon be on, written in
 * the duplicate check's look-back, QA D1523, whose status the card then
 * names), reads
 * {@code clinical.drug_interactions}, and emits one card per interaction.
 *
 * <p>QA R117-D-01: a drug is matched by its code or by its name
 * ({@link InteractingDrug}). The RxNorm alone was the key, and no medicine
 * registered on the catalogue screen has one, so the rule was silent for all.
 *
 * <p>Severity → CDS Hooks Indicator:
 * <ul>
 *   <li>{@code CONTRAINDICATED} → {@code critical}</li>
 *   <li>{@code MAJOR}           → {@code critical}</li>
 *   <li>{@code MODERATE}        → {@code warning}</li>
 *   <li>{@code MINOR / UNKNOWN} → {@code info}</li>
 * </ul>
 */
@Component
@ProvisionalRule(ClinicalRuleSetKey.DRUG_INTERACTIONS)
public class DrugDrugInteractionRule implements CdsRule {

    private static final String ID = "drug-drug-interaction";
    private static final String SOURCE_LABEL = "HMS Drug-Drug Interaction Check";

    /** A month past the stated end, for a medicine taken late or whose effect lasts. */
    private static final Period AFTER_THE_END = Period.ofDays(30);

    /** Card wording in the caller's language (D61); English when built outside Spring. */
    private com.example.hms.cdshooks.CdsCardText text = com.example.hms.cdshooks.CdsCardText.ENGLISH;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCardText(com.example.hms.cdshooks.CdsCardText text) {
        this.text = text;
    }

    private final DrugInteractionRepository repository;

    public DrugDrugInteractionRule(DrugInteractionRepository repository) {
        this.repository = repository;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public List<CdsCard> evaluate(CdsRuleContext context) {
        List<CdsCard> cards = new ArrayList<>();
        for (Found found : interactions(context)) {
            cards.add(buildCard(found.interaction(), found.other(), context));
        }
        return cards;
    }

    @Override
    public List<Prescription> ordersNamed(CdsRuleContext context) {
        return interactions(context).stream().map(Found::other).filter(Objects::nonNull).toList();
    }

    /** An interaction of the proposed drug, and the order it is with ({@code null} at a position with none). */
    private record Found(DrugInteraction interaction, Prescription other) {

        /** The same interaction met again: an order in force is named before a proposal, the first one found otherwise. */
        private static Found merge(Found first, Found second) {
            return new Found(InteractingDrug.moreSevere(first.interaction(), second.interaction()),
                isProposal(first.other()) && !isProposal(second.other()) ? second.other() : first.other());
        }
    }

    /**
     * Each interaction once, with one order: an order in force before a proposal (a draft, an order waiting for its
     * signature), whose card says it is not signed yet (QA D1523), and this hospital's before another's, which come
     * last in the context.
     */
    private Collection<Found> interactions(CdsRuleContext context) {
        int others = Math.max(context.activePrescriptions().size(), context.activePrescriptionRxnorms().size());
        if (others == 0) {
            return List.of();
        }
        List<DrugInteraction> list = repository.findByActiveTrue();
        InteractingDrug proposed = context.proposedDrug();
        Map<Set<Set<String>>, Found> found = new LinkedHashMap<>();
        for (int i = 0; i < others; i++) {
            Prescription order = i < context.activePrescriptions().size() ? context.activePrescriptions().get(i) : null;
            if (isLeftOut(order)) {
                continue;
            }
            for (DrugInteraction row : proposed.interactionsWith(context.activeDrug(i), list)) {
                found.merge(InteractingDrug.pairOf(row), new Found(row, order), Found::merge);
            }
        }
        return found.values();
    }

    /**
     * A proposal older than the duplicate check's look-back is left out: an abandoned draft is not an order the
     * patient may soon be on, and must not hold every later order on a critical interaction. So is a course that
     * is long over. A position with no order beside it counts as in force, as before.
     */
    private static boolean isLeftOut(Prescription order) {
        if (!isProposal(order)) {
            return isLongOver(order);
        }
        LocalDateTime started = lastStarted(order);
        return started != null && started
            .isBefore(LocalDateTime.now(ZoneId.systemDefault()).minus(DuplicateMedicationOrderRule.LOOKBACK));
    }

    /**
     * QA R117-D-01: a course whose stated end is more than {@link #AFTER_THE_END} behind, with no refill left. Its
     * status stays "dispensed" for ever; now that the list reads every medicine by name, five days of ibuprofen last
     * year would hold each new warfarin order. A course that states no duration is never over here, nor one waiting
     * at the pharmacy; the course is counted from the last time the order changed, so a refill released or dispensed
     * since it was written starts it again.
     */
    public static boolean isLongOver(Prescription order) {
        LocalDateTime started = lastStarted(order);
        if (started == null || (order.getRefillsRemaining() != null && order.getRefillsRemaining() > 0)
                || (order.getStatus() != null && order.getStatus().isAwaitingSupply())) {
            return false;
        }
        LocalDate end = courseEnd(order);
        return end != null && end.plus(AFTER_THE_END).isBefore(LocalDate.now(ZoneId.systemDefault()));
    }

    /** The stated end of the course counted from {@link #lastStarted}; {@code null} when it states none. */
    public static LocalDate courseEnd(Prescription order) {
        return courseEndFrom(order, lastStarted(order));
    }

    /**
     * The stated end of the course when it began at {@code started}: the same duration, counted from there. For a
     * reader that knows a better start than the row's dates, such as the last time the pharmacy handed medicine over.
     */
    public static LocalDate courseEndFrom(Prescription order, LocalDateTime started) {
        LocalDateTime written = order == null ? null : order.getCreatedAt();
        if (order == null || started == null) {
            return null;
        }
        LocalDate from = written == null ? started.toLocalDate() : written.toLocalDate();
        LocalDate end = ParacetamolFactsReader.endDate(order, from);
        return end == null ? null : end.plusDays(ChronoUnit.DAYS.between(from, started.toLocalDate()));
    }

    /** When the order was written, or last changed if that is later: a refill is released on the same order. */
    public static LocalDateTime lastStarted(Prescription order) {
        if (order == null) {
            return null;
        }
        LocalDateTime written = order.getCreatedAt();
        LocalDateTime changed = order.getUpdatedAt();
        return written == null || (changed != null && changed.isAfter(written)) ? changed : written;
    }

    private static boolean isProposal(Prescription order) {
        return order != null && order.getStatus() != null && order.getStatus().isProposal();
    }

    private CdsCard buildCard(DrugInteraction di, Prescription other, CdsRuleContext context) {
        String summary = text.get("cds.ddi.summary", "Drug-drug interaction: {0} ↔ {1} ({2})",
            // QA D1134: the severity agrees with "interaction" (feminine in French and Spanish).
            di.getDrug1Name(), di.getDrug2Name(), text.severityWord(di.getSeverity()));
        String detail = composeDetail(di);
        if (isProposal(other)) {
            String proposal = text.get("cds.ddi.proposal",
                "The other order is not signed yet (status: {0}).", text.enumWord(other.getStatus()));
            detail = detail == null ? proposal : detail + " " + proposal;
        }
        String elsewhere = context.otherHospitalOf(other);
        if (elsewhere != null) {
            String where = text.get("cds.otherHospital", "The other order was written at another hospital: {0}.", elsewhere);
            detail = detail == null ? where : detail + " " + where;
        }
        return new CdsCard(
            summary,
            detail,
            mapIndicator(di.getSeverity()),
            new Source(text.get("cds.source.drugInteraction", SOURCE_LABEL), null, null),
            null, null, null, UUID.randomUUID().toString()
        );
    }

    private String composeDetail(DrugInteraction di) {
        StringBuilder detail = new StringBuilder();
        // QA D887: the seeded texts in the reader's language.
        String description = com.example.hms.service.support.DrugInteractionText.description(di);
        String recommendation = com.example.hms.service.support.DrugInteractionText.recommendation(di);
        if (description != null) detail.append(description);
        if (recommendation != null) {
            if (!detail.isEmpty()) detail.append(' ');
            detail.append(text.get("cds.ddi.recommendation", "Recommendation: {0}", recommendation));
        }
        return detail.isEmpty() ? null : detail.toString();
    }

    private static CdsCard.Indicator mapIndicator(InteractionSeverity severity) {
        if (severity == null) return CdsCard.Indicator.INFO;
        return switch (severity) {
            case CONTRAINDICATED, MAJOR -> CdsCard.Indicator.CRITICAL;
            case MODERATE -> CdsCard.Indicator.WARNING;
            case MINOR, UNKNOWN -> CdsCard.Indicator.INFO;
        };
    }
}
