package com.example.hms.cdshooks.rules;

import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.cdshooks.dto.CdsHookDtos.Source;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.service.impl.MarDoseSchedule;
import com.example.hms.service.impl.PrnMinInterval;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Adult paracetamol limits (user-supplied and user-verified 2026-11-07, proposed alert logic
 * for clinician sign-off; PediatricDoseRule keeps every patient under its age threshold).
 *
 * <p>Sources:
 * <ul>
 *   <li>US FDA guidance on acetaminophen, "Acetaminophen Is in Many Products": 4,000 mg in 24
 *       hours is the adult maximum, from all medicines combined;</li>
 *   <li>EFFERALGANSTIX 1000 mg, RCP 4.2 and 4.3 (Base de données publique des médicaments,
 *       France): 3 g/day usual dose from 50 kg; up to 4 g/day only on medical advice, without
 *       additional hepatotoxicity risk factors; 1 g per administration; at least 4 hours apart;
 *       under 50 kg, chronic malnutrition or dehydration 60 mg/kg/day or 3,000 mg/day, whichever
 *       is lower; mild to moderate hepatocellular insufficiency, Gilbert syndrome or chronic
 *       alcoholism 2,000 mg/day, with at least 8 hours between doses in chronic alcoholism;
 *       contraindicated in severe hepatocellular insufficiency.</li>
 * </ul>
 *
 * <p>Every card is an alert, {@code warning} or {@code info}: the draft is always saved and the
 * prescriber reads the card on the form ({@link #ALERT} is the one place to change that). The
 * contraindication is {@code critical}: the existing override, so the order saves only with a reason,
 * recorded and audited, at creation, edit and signature.
 *
 * <p>CR-02 (proposed policy, provisional, awaiting the named clinical approver; this replaces the
 * earlier statement that nothing here holds an order): a single dose, a daily total or an interval
 * outside these limits, and an order whose route these oral limits do not apply to, stays a
 * {@code warning} on the draft and holds the routine signature. It is signed only with the prescriber's
 * explicit exception, tied to those findings and that version of the order
 * ({@code PrescriptionServiceImpl.requireReasonAtSigning}). A dose or a frequency that could not be
 * read on an oral order is said on a card and does not hold it (tasklist.md). Nothing here is a hard
 * stop, and nothing adds a refusal at administration.
 *
 * <p>CR-01: the numeric limits below are oral. They judge an order stated as oral and no other: a
 * missing, unknown or other route gives "cannot assess, review required", never an oral verdict, and no
 * IV or rectal number is invented here. A dose that cannot be read in mg is never read as mg, and
 * that includes a bare number ("2" is more likely two tablets), and it is said; the checks of the
 * interval and of the contraindication do not need a dose.
 *
 * <p>CR-03: two figures, never added together. The estimated scheduled exposure is what the current
 * orders would give in 24 hours; the documented administered exposure is what the MAR records as
 * given in the last 24 hours at this hospital. What neither can know is called unknown, never zero.
 *
 * <p>What the check does not know is said, never read as an absence (user, 2026-11-07). Every card
 * carries the calculated total, the limit and the rule that set it, what is missing, and a request
 * to reconcile. A missing code is not an absent risk, so a total above the lowest ceiling names the
 * lower-limit groups even with nothing coded. The total counts prescribed orders at this hospital,
 * not actual use. The contraindication is not limited by age; a child gets only that card, and the
 * paediatric rule, a separate rule of the engine, keeps every limit it has.
 */
@Component
@ProvisionalRule(ClinicalRuleSetKey.PARACETAMOL_LIMITS)
public class AdultParacetamolRule implements CdsRule {

    static final double MAX_MG_PER_ADMINISTRATION = 1000d;
    static final double MAX_MG_PER_DAY = 4000d;
    static final double USUAL_MG_PER_DAY = 3000d;
    static final int MIN_MINUTES_BETWEEN_DOSES = 240;
    static final double LOW_WEIGHT_UNDER_KG = 50d;
    static final double LOW_RESERVE_MG_PER_KG_PER_DAY = 60d;
    static final double LOW_RESERVE_MG_PER_DAY = 3000d;
    static final double TWO_GRAM_GROUP_MG_PER_DAY = 2000d;
    static final int ALCOHOLISM_MIN_MINUTES_BETWEEN_DOSES = 480;

    private static final String ID = "adult-paracetamol";
    private static final String SOURCE_LABEL = "e-Keneya Adult Paracetamol Check";
    private static final CdsCard.Indicator ALERT = CdsCard.Indicator.WARNING;
    private static final double MINUTES_PER_DAY = 1440d;
    private static final double MINUTES_PER_HOUR = 60d;
    private static final String NAME_SEPARATOR = ", ";
    private static final String COMBINATIONS_KEY = "cds.adultParacetamol.detail.combinations";
    private static final String COMBINATIONS_TEXT =
        "Combination products are not counted: their paracetamol content cannot be read{0}.";

    /** Card wording in the caller's language (D61); English when built outside Spring. */
    private com.example.hms.cdshooks.CdsCardText text = com.example.hms.cdshooks.CdsCardText.ENGLISH;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCardText(com.example.hms.cdshooks.CdsCardText text) {
        this.text = text;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public List<CdsCard> evaluate(CdsRuleContext context) {
        // A child's failed read is said by the paediatric rule, beside its cap and its review by age.
        if (context.paracetamolFacts() == ParacetamolFacts.READ_FAILED
                && (context.patient() == null || context.patient().getDateOfBirth() == null
                    || PediatricDoseRule.isAdult(context.patient()))) {
            return List.of(CdsRuleEngine.doseCheckFailed(text, context.proposedMedicationName(), id()));
        }
        if (context.patient() != null && context.paracetamolFacts().nameNotRecognised()) {
            return List.of(notRecognised(context.proposedMedicationName()));
        }
        if (context.patient() == null || !context.paracetamolFacts().applies()) {
            return List.of();
        }
        Check check = new Check(context);
        List<CdsCard> cards = new ArrayList<>();
        boolean noBirthDate = context.patient().getDateOfBirth() == null;
        if (!noBirthDate && !PediatricDoseRule.isAdult(context.patient())) {
            check.childContraindication(cards);
            return cards;
        }
        check.contraindication(cards);
        if (noBirthDate) {
            cards.add(check.ageUnknown());
            return cards;
        }
        Optional<RouteProblem> routeProblem = check.routeProblem();
        if (routeProblem.isPresent()) {
            cards.add(check.cannotAssess(routeProblem.get()));
            return cards;
        }
        check.singleDose(cards);
        check.dailyTotal(cards);
        check.documentedTotal(cards);
        check.interval(cards);
        check.leftOutOfTheTotal(cards);
        return cards;
    }

    /**
     * CR-03: the documented exposure when a dose is given or about to be: warnings with the same
     * honesty as the order's, for the nurse. They hold nothing and refuse nothing (D1210 stays the
     * only refusal at administration).
     */
    public List<CdsCard> atAdministration(CdsRuleContext context, boolean doseJustRecorded) {
        if (context.patient() == null || !context.paracetamolFacts().applies()
            || (context.patient().getDateOfBirth() != null && !PediatricDoseRule.isAdult(context.patient()))) {
            return List.of();
        }
        return new Check(context).administration(doseJustRecorded);
    }

    /** QA D1462: what the check does not know is said. A name it cannot read may be a brand of this drug. */
    private CdsCard notRecognised(String medicationName) {
        String name = medicationName == null ? "" : medicationName.trim();
        return new CdsCard(
            text.get("cds.adultParacetamol.notRecognised.summary",
                "{0} is not in the catalogue and is not a brand on file. If it holds paracetamol, no paracetamol limit was judged and it is left out of the daily total",
                name),
            text.get("cds.adultParacetamol.notRecognised.detail",
                "Choose the drug from the catalogue, or have the pharmacy add this brand to its catalogue item, so the limits and the total apply. This notice does not block the order.",
                name),
            CdsCard.Indicator.INFO, new Source(text.get("cds.source.adultParacetamol", SOURCE_LABEL), null, null),
            null, null, null, UUID.randomUUID().toString());
    }

    /** One evaluation's facts, so each check reads them the same way. */
    private final class Check {
        private final CdsRuleContext context;
        private final ParacetamolFacts facts;
        private final Set<ParacetamolRisk> risks;
        private final String medication;
        private final Double doseMg;
        private final Double dosesPerDay;
        /**
         * QA D1455: a frequency the reader does not read has no known daily total, whatever
         * {@link #dosesPerDay} holds: the count the sentence states, a minimum, or nothing, then
         * counted as one dose. A ticked interval is known: it is the most the order allows.
         */
        private final boolean totalUnknown;
        private final Limit limit;
        private final Totals others;
        private final Double total;
        private final OrderedRoute route;
        private final Exposure given;

        Check(CdsRuleContext context) {
            this.context = context;
            this.facts = context.paracetamolFacts();
            this.risks = facts.risks();
            this.medication = context.proposedMedicationName() == null ? "" : context.proposedMedicationName().trim();
            // parseDoseUnits reads a count or a bare number; when it equals the mg reading no
            // unit made it mg, whatever the number (CdsRuleEngine.parseLabelledDoseMg, for other orders).
            boolean noUnit = context.proposedDoseMg() != null && context.proposedDoseMg().equals(context.proposedDoseUnits());
            // A combination's own paracetamol content cannot be read: never read as mg.
            this.doseMg = noUnit || facts.proposedCombination() ? null : context.proposedDoseMg();
            this.dosesPerDay = PediatricDoseRule.dosesOnADosingDay(
                context.proposedFrequency(), context.proposedPrnDosesPerDay());
            this.totalUnknown = context.proposedPrnDosesPerDay() == null
                && MarDoseSchedule.writtenWithNoCount(context.proposedFrequency());
            this.limit = dailyLimit();
            this.others = otherOrders();
            double doses = dosesPerDay == null ? 1d : dosesPerDay;
            this.total = doseMg == null ? null : doseMg * doses + others.mg;
            this.route = context.proposedRoute();
            this.given = documentedExposure();
        }

        /** CR-01: why these oral limits do not judge this order, if they do not. */
        Optional<RouteProblem> routeProblem() {
            if (!route.stated()) {
                return Optional.of(RouteProblem.NOT_STATED);
            }
            if (route.code() == null) {
                return Optional.of(RouteProblem.UNKNOWN);
            }
            if (!OrderedRoute.ORAL.equals(route.code())) {
                return Optional.of(RouteProblem.NO_LIMIT);
            }
            String productRoute = context.proposedCatalogItem() == null ? null
                : com.example.hms.service.emar.MedicationRoutes.canonical(context.proposedCatalogItem().getRoute());
            return (productRoute != null && !productRoute.equals(route.code())) || route.contradictsFormulation()
                ? Optional.of(RouteProblem.PRODUCT) : Optional.empty();
        }

        private String routeProblemSentence(RouteProblem problem) {
            return switch (problem) {
                case NOT_STATED -> text.get("cds.adultParacetamol.route.notStated", "this order states no route");
                case UNKNOWN -> text.get("cds.adultParacetamol.route.unknown",
                    "the route \"{0}\" is not one this check can read", route.written());
                case NO_LIMIT -> text.get("cds.adultParacetamol.route.noLimit",
                    "no limit on file applies to the route {0}; the limits on file are oral",
                    com.example.hms.service.emar.MedicationRoutes.label(route.code()));
                case PRODUCT -> text.get("cds.adultParacetamol.route.product",
                    "the ordered route and the product do not agree: route {0}, product {1}",
                    com.example.hms.service.emar.MedicationRoutes.label(route.code()), productWritten());
            };
        }

        private String productWritten() {
            MedicationCatalogItem item = context.proposedCatalogItem();
            if (item == null) {
                return "";
            }
            return item.getForm() != null && !item.getForm().isBlank() ? item.getForm() : String.valueOf(item.getRoute());
        }

        /** "Cannot assess, review required": no oral verdict, and the figures are shown with none. */
        CdsCard cannotAssess(RouteProblem problem) {
            String detail = String.join(" ", totalSentence(),
                text.get("cds.adultParacetamol.route.detail",
                    "No limit was judged. The oral limits were not applied, and no limit for another route is on file."),
                sentences(), heldFooter());
            return held(text.get("cds.adultParacetamol.route.summary",
                "{0}: cannot assess, review required: {1}", medication, routeProblemSentence(problem)),
                detail, "route:" + problem + ":" + route.code());
        }

        /** No date of birth: neither the adult nor the paediatric limits can be judged, and it says so. */
        CdsCard ageUnknown() {
            String detail = String.join(" ", totalSentence(),
                text.get("cds.adultParacetamol.age.detail",
                    "No limit was judged: without a date of birth the patient cannot be told from a child. Adult maximum: {0} mg per 24 h.",
                    number(MAX_MG_PER_DAY)),
                sentences(), footer());
            return build(text.get("cds.adultParacetamol.age.summary",
                "{0}: no date of birth on file, so neither the adult nor the paediatric paracetamol limits could be judged",
                medication), detail, CdsCard.Indicator.INFO);
        }

        void contraindication(List<CdsCard> cards) {
            if (risks.contains(ParacetamolRisk.SEVERE_HEPATIC)) {
                cards.add(contraindicationCard(String.join(" ", totalSentence(), contraindicationJudged(), sentences(),
                    contraindicationFooter())));
            }
        }

        /** A child: this card alone, with no adult limit in its text. */
        void childContraindication(List<CdsCard> cards) {
            if (risks.contains(ParacetamolRisk.SEVERE_HEPATIC)) {
                cards.add(contraindicationCard(String.join(" ", contraindicationJudged(), scopeSentence(),
                    reconcileSentence(), contraindicationFooter())));
            }
        }

        private String contraindicationJudged() {
            return text.get("cds.adultParacetamol.contraindication.judged",
                "Judged against the contraindication in severe hepatocellular insufficiency (RCP 4.3), read from a coded problem and its recorded severity.");
        }

        private String contraindicationFooter() {
            return text.get("cds.adultParacetamol.contraindication.detail",
                "The order saves only with a reason, which is recorded on the order and audited. Sources: FDA acetaminophen guidance; EFFERALGANSTIX 1000 mg RCP 4.2, 4.3; proposed logic, pending clinician sign-off.");
        }

        private CdsCard contraindicationCard(String detail) {
            return new CdsCard(text.get("cds.adultParacetamol.contraindication.summary",
                "{0}: paracetamol is contraindicated in severe hepatocellular insufficiency, recorded on the problem list",
                medication), detail, CdsCard.Indicator.CRITICAL,
                new Source(text.get("cds.source.adultParacetamol", SOURCE_LABEL), null, null),
                null, null, null, UUID.randomUUID().toString(), null, null, Boolean.TRUE);
        }

        void singleDose(List<CdsCard> cards) {
            if (doseMg != null && doseMg > MAX_MG_PER_ADMINISTRATION) {
                cards.add(finding(text.get("cds.adultParacetamol.single.summary",
                    "{0}: {1} mg per dose is above the adult maximum of {2} mg per administration",
                    medication, number(doseMg), number(MAX_MG_PER_ADMINISTRATION)),
                    text.get("cds.adultParacetamol.single.judged",
                        "Judged against {0} mg per administration, set by RCP 4.2.", number(MAX_MG_PER_ADMINISTRATION)),
                    "single:" + doseMg + ":" + MAX_MG_PER_ADMINISTRATION));
            }
        }

        void dailyTotal(List<CdsCard> cards) {
            double ceiling = limit.mg;
            if (total == null) {
                fromOtherOrders(cards, ceiling);
                return;
            }
            if (total > ceiling) {
                cards.add(finding(totalUnknown
                    ? text.get("cds.adultParacetamol.dailyAtLeast.summary",
                        "{0}: at least {1} mg per day of paracetamol from active orders at this hospital is above the adult maximum of {2} mg per day; the daily total could not be read from the frequency \"{3}\"",
                        medication, number(total), number(ceiling), context.proposedFrequency())
                    : text.get("cds.adultParacetamol.daily.summary",
                        "{0}: {1} mg per day of paracetamol from active orders at this hospital is above the adult maximum of {2} mg per day",
                        medication, number(total), number(ceiling)), null, "daily:" + total + ":" + ceiling));
            } else if (totalUnknown) {
                cards.add(alert(text.get("cds.adultParacetamol.unread.summary",
                    "{0}: the daily total could not be read from the frequency \"{1}\" - check paracetamol from active orders at this hospital against the maximum of {2} mg per day",
                    medication, context.proposedFrequency(), number(ceiling)), null));
            } else if (others.unreadFrequency > 0) {
                cards.add(alert(text.get("cds.adultParacetamol.unreadOther.summary",
                    "{0}: {1} other active order(s) have a frequency that could not be read, counted as one dose - check paracetamol from active orders at this hospital against the maximum of {2} mg per day",
                    medication, String.valueOf(others.unreadFrequency), number(ceiling)), null));
            } else if (others.statedCountOnly > 0) {
                cards.add(alert(text.get("cds.adultParacetamol.statedCountOther.summary",
                    "{0}: {1} other active order(s) are counted at what their frequency states, which could not be read in full - check paracetamol from active orders at this hospital against the maximum of {2} mg per day",
                    medication, String.valueOf(others.statedCountOnly), number(ceiling)), null));
            } else if (!risks.contains(ParacetamolRisk.SEVERE_HEPATIC)) {
                information(cards, ceiling);
            }
        }

        /** This order's dose is unread: the other orders are still judged, and their total is a floor. */
        private void fromOtherOrders(List<CdsCard> cards, double ceiling) {
            if (others.mg > 0d) {
                String summary = text.get("cds.adultParacetamol.dailyOthers.summary",
                    "{0}: at least {1} mg per 24 h from other active orders at this hospital, against a maximum of {2} mg per 24 h; the dose of this order could not be read",
                    medication, number(others.mg), number(ceiling));
                cards.add(others.mg > ceiling
                    ? finding(summary, null, "dailyOthers:" + others.mg + ":" + ceiling)
                    : build(summary, detail(null), CdsCard.Indicator.INFO));
            }
        }

        /**
         * CR-03: the doses on record plus this order's next one, against the same ceiling. It stands
         * apart from the orders' estimate: a dose given under an order that has ended is in this figure
         * and in no order, and a dose on record of a running order is in both, so they are never added.
         */
        void documentedTotal(List<CdsCard> cards) {
            double next = doseMg == null ? 0d : doseMg;
            if (given.mg > 0d && given.mg + next > limit.mg) {
                cards.add(finding(text.get("cds.adultParacetamol.documented.summary",
                    "{0}: {1} of paracetamol recorded as given in the last 24 hours at this hospital; with one dose of this order that is {2} mg, above the maximum of {3} mg per 24 h",
                    medication, recordedAmount(), number(given.mg + next), number(limit.mg)), null,
                    "documented:" + given.mg + ":" + next + ":" + limit.mg));
            }
        }

        /** What the nurse reads at a dose. See {@link AdultParacetamolRule#atAdministration}. */
        List<CdsCard> administration(boolean doseJustRecorded) {
            List<CdsCard> cards = new ArrayList<>();
            String figures = String.join(" ", documentedSentence(), scopeSentence(), reconcileSentence(),
                text.get("cds.adultParacetamol.administration.footer",
                    "This warning does not refuse the dose. Proposed logic, pending clinician sign-off."));
            Optional<RouteProblem> problem = routeProblem();
            if (context.patient().getDateOfBirth() == null || problem.isPresent()) {
                cards.add(build(text.get("cds.adultParacetamol.administration.noVerdict.summary",
                    "{0}: no paracetamol limit judged for this dose; {1} recorded as given in the last 24 hours at this hospital",
                    medication, recordedAmount()), figures, ALERT));
                return cards;
            }
            if (doseMg == null) {
                cards.add(build(text.get("cds.adultParacetamol.administration.doseUnread.summary",
                    "{0}: {1} recorded as given in the last 24 hours at this hospital; the dose of this order could not be read in mg, so the total after it is unknown",
                    medication, recordedAmount()), figures, ALERT));
            }
            double next = doseMg == null ? 0d : doseMg;
            if (given.mg + next > limit.mg) {
                cards.add(build(text.get("cds.adultParacetamol.administration.total.summary",
                    "{0}: {1} recorded as given in the last 24 hours at this hospital; one more dose makes {2} mg, above the maximum of {3} mg per 24 h",
                    medication, recordedAmount(), number(given.mg + next), number(limit.mg)), figures, ALERT));
            }
            interval(doseJustRecorded, figures).ifPresent(cards::add);
            if (cards.isEmpty() && (given.mg > 0d || !given.unknownNames.isEmpty() || !given.read)) {
                cards.add(build(text.get("cds.adultParacetamol.administration.figure.summary",
                    "{0}: {1} of paracetamol recorded as given in the last 24 hours at this hospital",
                    medication, recordedAmount()), figures, CdsCard.Indicator.INFO));
            }
            return cards;
        }

        /**
         * The time to the last dose on record, or with a dose just recorded (it is on record itself,
         * zero hours ago) the time between that dose and the one before it, from any order.
         */
        private Optional<CdsCard> interval(boolean doseJustRecorded, String figures) {
            int least = risks.contains(ParacetamolRisk.CHRONIC_ALCOHOLISM)
                ? ALCOHOLISM_MIN_MINUTES_BETWEEN_DOSES : MIN_MINUTES_BETWEEN_DOSES;
            Long gap = doseJustRecorded ? given.minutesBetweenLastTwo : given.minutesSinceLast;
            if (gap == null || gap >= least) {
                return Optional.empty();
            }
            if (gap >= 0 && gap < 60) {
                String key = doseJustRecorded ? "cds.adultParacetamol.administration.recordedMinutes"
                    : "cds.adultParacetamol.administration.elapsedMinutes";
                return Optional.of(build(text.get(key, "{0}: {1} min between doses; minimum {2} h",
                    medication, gap, hours(least)), figures, ALERT));
            }
            return Optional.of(build(doseJustRecorded
                ? text.get("cds.adultParacetamol.administration.intervalRecorded.summary",
                    "{0}: this dose was recorded {1} h after the previous dose of paracetamol on record, from any order; the minimum between doses is {2} h",
                    medication, hours(gap.intValue()), hours(least))
                : text.get("cds.adultParacetamol.administration.interval.summary",
                    "{0}: the last dose of paracetamol on record, from any order, was {1} h ago; the minimum between doses is {2} h",
                    medication, hours(gap.intValue()), hours(least)), figures, ALERT));
        }

        /** CR-03: the amount a summary states: never a bare zero, or a total, for what could not be read. */
        private String recordedAmount() {
            if (!given.read) {
                return text.get("cds.adultParacetamol.documented.amount.unknown", "an unknown amount");
            }
            return given.unknownNames.isEmpty()
                ? text.get("cds.adultParacetamol.documented.amount", "{0} mg", number(given.mg))
                : text.get("cds.adultParacetamol.documented.amount.atLeast", "at least {0} mg", number(given.mg));
        }

        /** The MAR's doses in mg, as this order's are read: a bare number or an unread unit is unknown. */
        private Exposure documentedExposure() {
            Exposure exposure = new Exposure();
            ParacetamolFacts.Documented documented = facts.documented();
            exposure.read = documented.read();
            exposure.unknownNames.addAll(documented.unreadable());
            LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
            List<LocalDateTime> times = documented.doses().stream().map(ParacetamolFacts.Dose::givenAt)
                .sorted(java.util.Comparator.reverseOrder()).toList();
            if (times.size() > 1) {
                // Sonar: wall-clock times on one clock, counted at a stated fixed offset (UTC): the same minutes.
                exposure.minutesBetweenLastTwo = ChronoUnit.MINUTES.between(times.get(1).atOffset(ZoneOffset.UTC),
                    times.get(0).atOffset(ZoneOffset.UTC));
            }
            for (ParacetamolFacts.Dose dose : documented.doses()) {
                Double mg = CdsRuleEngine.parseLabelledDoseMg(dose.dose(), weightKg(), dose.item(), dose.name());
                if (mg == null) {
                    exposure.unknownNames.add(dose.name());
                } else {
                    exposure.mg += mg;
                    exposure.counted++;
                }
                long minutes = ChronoUnit.MINUTES.between(dose.givenAt().atOffset(ZoneOffset.UTC), now.atOffset(ZoneOffset.UTC));
                if (exposure.minutesSinceLast == null || minutes < exposure.minutesSinceLast) {
                    exposure.minutesSinceLast = minutes;
                }
            }
            return exposure;
        }

        private String documentedSentence() {
            String unknown = text.get("cds.adultParacetamol.documented.unknown",
                "Unknown, not zero: doses before a transfer, at another facility or taken outside the hospital.");
            if (!given.read) {
                return String.join(" ", text.get("cds.adultParacetamol.documented.notRead",
                    "Documented administered exposure could not be read."), unknown);
            }
            List<String> parts = new ArrayList<>();
            parts.add(text.get("cds.adultParacetamol.documented",
                "Documented administered exposure: {0} recorded as given in the last 24 hours at this hospital ({1} dose(s), from any order and any route, including orders that have ended).",
                recordedAmount(), String.valueOf(given.counted)));
            if (!given.unknownNames.isEmpty()) {
                parts.add(text.get("cds.adultParacetamol.documented.unreadable",
                    "Given, with a paracetamol content that cannot be read, so not counted: {0}.",
                    String.join(NAME_SEPARATOR, new java.util.LinkedHashSet<>(given.unknownNames))));
            }
            parts.add(unknown);
            return String.join(" ", parts);
        }

        /** Under the ceiling: what the prescriber should still weigh. Never blocks. */
        private void information(List<CdsCard> cards, double ceiling) {
            if (ceiling >= MAX_MG_PER_DAY && total > USUAL_MG_PER_DAY) {
                cards.add(build(text.get("cds.adultParacetamol.info.summary",
                    "{0}: {1} mg per day of paracetamol from active orders at this hospital. The usual adult dose is {2} mg per day; up to {3} mg per day only on medical advice, without additional hepatotoxicity risk factors",
                    medication, number(total), number(USUAL_MG_PER_DAY), number(MAX_MG_PER_DAY)),
                    detail(null), CdsCard.Indicator.INFO));
            } else if (ceiling > TWO_GRAM_GROUP_MG_PER_DAY && total > TWO_GRAM_GROUP_MG_PER_DAY) {
                cards.add(build(text.get("cds.adultParacetamol.lowerGroups.summary",
                    "{0}: {1} mg per 24 h of paracetamol from active orders at this hospital. A lower limit, down to {2} mg per 24 h, may apply: a condition that is not coded may still be present",
                    medication, number(total), number(TWO_GRAM_GROUP_MG_PER_DAY)),
                    detail(null), CdsCard.Indicator.INFO));
            }
        }

        void interval(List<CdsCard> cards) {
            Integer minutes = shortestMinutesBetweenDoses();
            if (minutes == null) {
                return;
            }
            boolean alcoholism = risks.contains(ParacetamolRisk.CHRONIC_ALCOHOLISM);
            int least = alcoholism ? ALCOHOLISM_MIN_MINUTES_BETWEEN_DOSES : MIN_MINUTES_BETWEEN_DOSES;
            if (minutes >= least) {
                return;
            }
            String key = "interval:" + minutes + ":" + least;
            String summary = alcoholism
                ? text.get("cds.adultParacetamol.interval.alcoholism.summary",
                    "{0}: {1} h between doses is shorter than the minimum of {2} h required in chronic alcoholism, recorded on the problem list",
                    medication, hours(minutes), hours(least))
                : text.get("cds.adultParacetamol.interval.summary",
                    "{0}: {1} h between doses is shorter than the adult minimum of {2} h",
                    medication, hours(minutes), hours(least));
            cards.add(finding(summary, text.get("cds.adultParacetamol.interval.judged",
                "Judged against at least {0} h between doses, set by RCP 4.2.", hours(least)), key));
        }

        /** With no other card, what the check could not judge is still never passed in silence. */
        void leftOutOfTheTotal(List<CdsCard> cards) {
            if (!cards.isEmpty()) {
                return;
            }
            if (risks.contains(ParacetamolRisk.HEPATIC_DEGREE_UNRECORDED)) {
                cards.add(build(text.get("cds.adultParacetamol.degree.summary",
                    "{0}: hepatocellular insufficiency on the problem list with no degree recorded: paracetamol is contraindicated if it is severe",
                    medication), detail(null), CdsCard.Indicator.INFO));
                return;
            }
            List<String> names = new ArrayList<>(facts.mayStillBeInUse());
            names.addAll(facts.combinations());
            names.addAll(others.uncountedNames);
            names.addAll(facts.notRecognised());
            // CR-03: given, with a content that cannot be read: unknown, never a silent zero.
            given.unknownNames.stream().filter(name -> !names.contains(name)).forEach(names::add);
            // QA D1462: "4 cp" of a cited brand: its strength is on no item, and its name is all there is.
            boolean countUnread = context.proposedDoseMg() == null && context.proposedDoseUnits() != null
                && com.example.hms.service.allergy.DrugClassAllergy.carriesBrand(medication);
            if (facts.proposedCombination() || countUnread) {
                names.add(medication);
            }
            if (!names.isEmpty()) {
                cards.add(build(text.get("cds.adultParacetamol.leftOut.summary",
                    "{0}: not counted in the paracetamol total: {1}",
                    medication, String.join(NAME_SEPARATOR, names)), detail(null), CdsCard.Indicator.INFO));
            } else if (doseMg == null) {
                // CR-01: "10 ml" of a syrup is no mg, and nothing was judged on it: said, never a silent pass.
                cards.add(build(text.get("cds.adultParacetamol.doseUnread.summary",
                    "{0}: the dose could not be read in mg, so no dose limit was judged",
                    medication), detail(null), CdsCard.Indicator.INFO));
            }
        }

        /** The lowest ceiling of every group that applies, and the rule that set it. */
        private Limit dailyLimit() {
            Limit lowest = new Limit(MAX_MG_PER_DAY, text.get("cds.adultParacetamol.rule.general",
                "the general adult ceiling, from all medicines combined (FDA)"));
            Double weight = weightKg();
            if (weight != null && weight < LOW_WEIGHT_UNDER_KG) {
                lowest = lowest.orLower(lowReserveCeiling(weight), text.get("cds.adultParacetamol.rule.lowWeight",
                    "the weight on file, under {0} kg (RCP 4.2)", number(LOW_WEIGHT_UNDER_KG)));
            }
            if (risks.contains(ParacetamolRisk.MALNUTRITION_OR_DEHYDRATION)) {
                lowest = lowest.orLower(lowReserveCeiling(weight), text.get("cds.adultParacetamol.rule.lowReserve",
                    "coded malnutrition or dehydration (RCP 4.2)"));
            }
            if (risks.contains(ParacetamolRisk.SEVERE_HEPATIC)) {
                lowest = lowest.orLower(TWO_GRAM_GROUP_MG_PER_DAY, text.get("cds.adultParacetamol.rule.severe",
                    "the contraindication in severe hepatocellular insufficiency (RCP 4.3): the lowest ceiling is shown, and no dose is endorsed"));
            }
            if (risks.contains(ParacetamolRisk.TWO_GRAM_GROUP)) {
                lowest = lowest.orLower(TWO_GRAM_GROUP_MG_PER_DAY, text.get("cds.adultParacetamol.rule.twoGram",
                    "coded hepatocellular insufficiency, Gilbert syndrome or chronic alcoholism (RCP 4.2)"));
            }
            return lowest;
        }

        private double lowReserveCeiling(Double weight) {
            return weight == null ? LOW_RESERVE_MG_PER_DAY
                : Math.min(LOW_RESERVE_MG_PER_KG_PER_DAY * weight, LOW_RESERVE_MG_PER_DAY);
        }

        private Double weightKg() {
            Double weight = context.patientWeightKg();
            return weight == null || weight <= 0d ? null : weight;
        }

        /** Paracetamol from the patient's other running orders; one whose dose is unknown is left out and told. */
        private Totals otherOrders() {
            Totals totals = new Totals();
            for (ParacetamolFacts.OtherOrder other : facts.otherOrders()) {
                Prescription rx = other.order();
                Double mg = CdsRuleEngine.parseLabelledDoseMg(rx.getDosage(), weightKg(), other.item(), rx.getMedicationName());
                if (!other.durationRead()) {
                    totals.noDuration++;
                }
                if (mg == null) {
                    totals.uncounted++;
                    totals.uncountedNames.add(rx.getMedicationName());
                    continue;
                }
                Double perDay = PediatricDoseRule.dosesOnADosingDay(rx.getFrequency(),
                    PrnMinInterval.highestDosesPerDay(PrnMinInterval.isAsNeeded(rx), rx.getPrnMinIntervalHours()));
                totals.mg += mg * (perDay == null ? 1d : perDay);
                totals.counted++;
                // QA D1491: an older order with no frequency is read as unread, so it is no known one dose either.
                if (perDay == null && (MarDoseSchedule.writtenWithNoCount(rx.getFrequency())
                    || MarDoseSchedule.read(rx).kind() == MarDoseSchedule.Kind.UNREAD)) {
                    totals.unreadFrequency++;
                } else if (!PrnMinInterval.isAsNeeded(rx) && MarDoseSchedule.writtenWithNoCount(rx.getFrequency())) {
                    totals.statedCountOnly++;
                }
            }
            return totals;
        }

        /** The shortest time between two doses the order allows, or {@code null} when none is written. */
        private Integer shortestMinutesBetweenDoses() {
            Integer shortest = null;
            Double prnPerDay = context.proposedPrnDosesPerDay();
            if (prnPerDay != null && prnPerDay > 0d) {
                shortest = (int) Math.round(MINUTES_PER_DAY / prnPerDay);
            }
            Integer read = MarDoseSchedule.shortestMinutesBetweenDoses(context.proposedFrequency());
            if (read != null && (shortest == null || read < shortest)) {
                shortest = read;
            }
            return shortest;
        }

        /** Every card: the total, this card's limit, the daily limit and its rule, what is missing, the request. */
        private String detail(String judged) {
            List<String> parts = new ArrayList<>();
            parts.add(totalSentence());
            if (judged != null) {
                parts.add(judged);
            }
            parts.add(text.get("cds.adultParacetamol.limit",
                "Daily limit: {0} mg per 24 h, set by {1}.", number(limit.mg), limit.rule));
            parts.add(sentences());
            parts.add(footer());
            return String.join(" ", parts);
        }

        private String totalSentence() {
            if (total == null) {
                return others.mg > 0d
                    ? text.get("cds.adultParacetamol.total.atLeast",
                        "Estimated scheduled exposure: at least {0} mg per 24 h from other orders; the dose of this order could not be read in mg. It counts current orders, not doses given.",
                        number(others.mg))
                    : text.get("cds.adultParacetamol.total.unknown",
                        "Estimated scheduled exposure could not be calculated: the dose of this order could not be read in mg.");
            }
            if (totalUnknown) {
                return text.get("cds.adultParacetamol.total.frequencyUnread",
                    "Estimated scheduled exposure could not be calculated from this frequency: at least {0} mg per 24 h. It counts current orders, not doses given.",
                    number(total));
            }
            boolean noFrequency = context.proposedPrnDosesPerDay() == null
                && (context.proposedFrequency() == null || context.proposedFrequency().isBlank());
            return noFrequency
                ? text.get("cds.adultParacetamol.total.noFrequency",
                    "Estimated scheduled exposure with one dose of this order, as no frequency was sent: {0} mg per 24 h. It counts current orders, not doses given.",
                    number(total))
                : text.get("cds.adultParacetamol.total",
                    "Estimated scheduled exposure: {0} mg per 24 h. It counts current orders, not doses given.", number(total));
        }

        private String scopeSentence() {
            return text.get("cds.adultParacetamol.scope",
                "Orders and problems are read at this hospital only: check other facilities.");
        }

        private String reconcileSentence() {
            return text.get("cds.adultParacetamol.reconcile",
                "Please reconcile: check combination products, nonprescription medicines, actual use and risk factors.");
        }

        /** What applied, what is missing, what was left out, and the request to reconcile. */
        private String sentences() {
            List<String> parts = new ArrayList<>(List.of(documentedSentence()));
            parts.addAll(basis());
            parts.addAll(orderSentences());
            String named = facts.combinations().isEmpty() ? ""
                : " (" + String.join(NAME_SEPARATOR, facts.combinations()) + ")";
            parts.add(text.get(COMBINATIONS_KEY, COMBINATIONS_TEXT, named));
            if (!facts.notRecognised().isEmpty()) {
                parts.add(text.get("cds.adultParacetamol.detail.notRecognised",
                    "Not in the catalogue and not a known brand, so not counted if they hold paracetamol: {0}.",
                    String.join(NAME_SEPARATOR, facts.notRecognised())));
            }
            parts.add(scopeSentence());
            parts.add(reconcileSentence());
            return String.join(" ", parts);
        }

        private List<String> orderSentences() {
            List<String> parts = new ArrayList<>();
            if (total != null && dosesPerDay == null && MarDoseSchedule.writtenWithNoCount(context.proposedFrequency())) {
                parts.add(text.get("cds.adultParacetamol.detail.proposedOneDose",
                    "This order is counted as one dose: its frequency \"{0}\" could not be read.",
                    context.proposedFrequency()));
            }
            if (facts.noHospital()) {
                parts.add(text.get("cds.adultParacetamol.detail.noHospital",
                    "No hospital is active: no other order and no problem could be read, so a lower limit may apply."));
            }
            if (facts.noActingHospital() && !facts.noHospital()) {
                parts.add(text.get("cds.adultParacetamol.detail.withheld",
                    "No hospital is acting: problems tagged sensitive are not read, so a lower limit may apply."));
            }
            if (others.counted > 0) {
                parts.add(text.get("cds.adultParacetamol.detail.counted",
                    "The total counts {0} other active order(s).", String.valueOf(others.counted)));
            }
            if (others.unreadFrequency > 0) {
                parts.add(text.get("cds.adultParacetamol.detail.oneDose",
                    "{0} of them counted as one dose: the frequency could not be read.",
                    String.valueOf(others.unreadFrequency)));
            }
            if (others.statedCountOnly > 0) {
                parts.add(text.get("cds.adultParacetamol.detail.statedCountOnly",
                    "{0} of them counted at the number of doses a day their frequency states, which could not be read in full: it may be more.",
                    String.valueOf(others.statedCountOnly)));
            }
            if (others.noDuration > 0) {
                parts.add(text.get("cds.adultParacetamol.detail.noDuration",
                    "{0} other active order(s) state no readable duration.", String.valueOf(others.noDuration)));
            }
            if (others.uncounted > 0) {
                parts.add(text.get("cds.adultParacetamol.detail.uncounted",
                    "{0} other active order(s) could not be counted: the dose could not be read in mg.",
                    String.valueOf(others.uncounted)));
            }
            if (!facts.mayStillBeInUse().isEmpty()) {
                parts.add(text.get("cds.adultParacetamol.detail.mayStillBeInUse",
                    "May still be in use, not counted: {0}.", String.join(NAME_SEPARATOR, facts.mayStillBeInUse())));
            }
            return parts;
        }

        /** Every lower limit that applies, what is missing about them, and the groups not coded. */
        private List<String> basis() {
            List<String> basis = new ArrayList<>();
            Double weight = weightKg();
            if (weight == null) {
                basis.add(text.get("cds.adultParacetamol.basis.noWeight",
                    "No weight on file: a lower limit applies under {0} kg.", number(LOW_WEIGHT_UNDER_KG)));
            } else if (weight < LOW_WEIGHT_UNDER_KG) {
                basis.add(text.get("cds.adultParacetamol.basis.lowWeight",
                    "Lower limit: the weight on file is {0} kg, under {1} kg: {2} mg/kg per day or {3} mg per day, whichever is lower.",
                    number(weight), number(LOW_WEIGHT_UNDER_KG), number(LOW_RESERVE_MG_PER_KG_PER_DAY),
                    number(LOW_RESERVE_MG_PER_DAY)));
            }
            if (weight != null) {
                staleWeight().ifPresent(basis::add);
            }
            if (risks.contains(ParacetamolRisk.MALNUTRITION_OR_DEHYDRATION)) {
                basis.add(text.get("cds.adultParacetamol.basis.lowReserve",
                    "Lower limit: malnutrition or dehydration on the problem list: {0} mg/kg per day or {1} mg per day, whichever is lower.",
                    number(LOW_RESERVE_MG_PER_KG_PER_DAY), number(LOW_RESERVE_MG_PER_DAY)));
            }
            if (risks.contains(ParacetamolRisk.TWO_GRAM_GROUP)) {
                basis.add(text.get("cds.adultParacetamol.basis.twoGram",
                    "Lower limit: hepatocellular insufficiency, Gilbert syndrome or chronic alcoholism on the problem list: {0} mg per day.",
                    number(TWO_GRAM_GROUP_MG_PER_DAY)));
            }
            if (risks.contains(ParacetamolRisk.HEPATIC_DEGREE_UNRECORDED)) {
                basis.add(text.get("cds.adultParacetamol.basis.degreeUnrecorded",
                    "The degree of the hepatocellular insufficiency is not recorded: {0} mg per day assumes mild to moderate, and paracetamol is contraindicated if it is severe.",
                    number(TWO_GRAM_GROUP_MG_PER_DAY)));
            }
            basis.add(lowerLimits());
            return basis;
        }

        /** The groups: a missing code is not an absent risk. */
        private String lowerLimits() {
            return text.get("cds.adultParacetamol.detail.groups",
                "A condition not coded may still be present. Lower limits to check: under {0} kg, chronic malnutrition or dehydration: {1} mg/kg per day or {2} mg per day, whichever is lower; mild to moderate hepatocellular insufficiency, Gilbert syndrome or chronic alcoholism: {3} mg per day, with at least {4} h between doses in chronic alcoholism; contraindicated in severe hepatocellular insufficiency.",
                number(LOW_WEIGHT_UNDER_KG), number(LOW_RESERVE_MG_PER_KG_PER_DAY), number(LOW_RESERVE_MG_PER_DAY),
                number(TWO_GRAM_GROUP_MG_PER_DAY), hours(ALCOHOLISM_MIN_MINUTES_BETWEEN_DOSES));
        }

        private Optional<String> staleWeight() {
            LocalDateTime weighedAt = context.patientWeightRecordedAt();
            if (weighedAt == null) {
                return Optional.empty();
            }
            long days = ChronoUnit.DAYS.between(weighedAt.toLocalDate(), LocalDate.now(ZoneId.systemDefault()));
            return days <= PediatricDoseRule.WEIGHT_MAX_AGE_DAYS ? Optional.empty()
                : Optional.of(text.get("cds.adultParacetamol.basis.staleWeight",
                    "The weight on file was recorded {0} days ago.", String.valueOf(days)));
        }

        private String footer() {
            return text.get("cds.adultParacetamol.footer",
                "This alert does not block the order. Sources: FDA acetaminophen guidance; EFFERALGANSTIX 1000 mg RCP 4.2, 4.3; proposed logic, pending clinician sign-off.");
        }

        private String heldFooter() {
            return text.get("cds.adultParacetamol.exception.footer",
                "The draft is saved. It is signed only with the prescriber's explicit exception, tied to this alert and this version of the order: the reason, the prescriber and the time are recorded and audited. A pharmacist's review does not grant it. Sources: FDA acetaminophen guidance; EFFERALGANSTIX 1000 mg RCP 4.2, 4.3; provisional policy, pending clinician sign-off.");
        }

        private String number(double value) {
            return text.measure(value, 2);
        }

        private String hours(int minutes) {
            return text.measure(minutes / MINUTES_PER_HOUR, 2);
        }

        private CdsCard alert(String summary, String judged) {
            return build(summary, detail(judged), ALERT);
        }

        /** CR-02: outside the limits: the draft saves, and the routine signature is held. */
        private CdsCard finding(String summary, String judged, String key) {
            List<String> parts = new ArrayList<>(List.of(totalSentence()));
            if (judged != null) {
                parts.add(judged);
            }
            parts.add(text.get("cds.adultParacetamol.limit",
                "Daily limit: {0} mg per 24 h, set by {1}.", number(limit.mg), limit.rule));
            parts.add(sentences());
            parts.add(heldFooter());
            return held(summary, String.join(" ", parts), key);
        }

        private CdsCard held(String summary, String detail, String key) {
            return new CdsCard(summary, detail, ALERT,
                new Source(text.get("cds.source.adultParacetamol", SOURCE_LABEL), null, null),
                null, null, null, UUID.randomUUID().toString(), null, null, Boolean.TRUE, key);
        }

        private CdsCard build(String summary, String detail, CdsCard.Indicator indicator) {
            return new CdsCard(summary, detail, indicator,
                new Source(text.get("cds.source.adultParacetamol", SOURCE_LABEL), null, null),
                null, null, null, UUID.randomUUID().toString());
        }
    }

    /** CR-01: why the oral limits do not judge an order. */
    private enum RouteProblem { NOT_STATED, UNKNOWN, NO_LIMIT, PRODUCT }

    /** CR-03: the doses on record, in mg, and what they leave unknown. */
    private static final class Exposure {
        private boolean read;
        private double mg;
        private int counted;
        private Long minutesSinceLast;
        private Long minutesBetweenLastTwo;
        private final List<String> unknownNames = new ArrayList<>();
    }

    /** A daily ceiling and the rule that set it. */
    private record Limit(double mg, String rule) {
        Limit orLower(double otherMg, String otherRule) {
            return otherMg < mg ? new Limit(otherMg, otherRule) : this;
        }
    }

    /** The other orders' share of the daily total. */
    private static final class Totals {
        private double mg;
        private int counted;
        private int uncounted;
        private int unreadFrequency;
        private int statedCountOnly;
        private int noDuration;
        private final List<String> uncountedNames = new ArrayList<>();
    }
}
