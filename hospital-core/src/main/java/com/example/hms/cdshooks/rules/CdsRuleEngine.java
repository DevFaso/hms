package com.example.hms.cdshooks.rules;

import com.example.hms.cdshooks.CdsCardText;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.service.pharmacy.InteractingDrug;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.terminology.TerminologyCodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds a {@link CdsRuleContext} for a proposed prescription and runs
 * every registered {@link CdsRule} against it. The result is the
 * concatenated list of {@link CdsCard cards} returned by the rules.
 *
 * <p>This service is the only place that talks to the persistence layer
 * for rule evaluation — rules are pure functions of the context. That
 * keeps the rules trivially unit-testable with a hand-built context and
 * avoids hidden N+1 lookups inside individual rules.
 *
 * <p>Active-prescription scope (QA D1515, D1523): the context's other orders
 * are the orders in force ({@link PrescriptionStatus#isInForce()}) and the
 * proposals ({@link PrescriptionStatus#isProposal()}: drafts and orders
 * waiting for a signature), withdrawn and rejected ones left out. Only the
 * duplicate and interaction rules read that list, and they warn about a
 * proposal as another order the patient may soon be on, naming its status.
 * Exposure totals and dose limits never read it: the paracetamol facts keep
 * only orders in force ({@link #inForce}).
 */
@Service
public class CdsRuleEngine {

    private static final Logger logger = LoggerFactory.getLogger(CdsRuleEngine.class);

    /**
     * Numeric prefix in a freetext dosage string: "500", "12.5", "0,25".
     * Anchored to the start so we accept "500 mg PO BID" but ignore
     * stray numbers in the middle of the string.
     */
    private static final Pattern DOSE_NUMBER = Pattern.compile(
        "^\\s*(\\d+[\\.,]?\\d*)\\s*(mg|g)?",
        Pattern.CASE_INSENSITIVE
    );

    /** The rules whose silence reads as a dose within its limits. */
    private static final Set<String> DOSE_RULES = Set.of("adult-paracetamol", "pediatric-dose");

    private final List<CdsRule> rules;
    private final PrescriptionRepository prescriptionRepository;
    private final MedicationCatalogItemRepository catalogRepository;
    private final PatientVitalSignRepository vitalSignRepository;
    private final ParacetamolFactsReader paracetamolFacts;

    /**
     * QA D1121 (round 20): a rule that throws is a defect, not a quiet log
     * line. In production the chart must still load, so the failure is logged
     * at ERROR with its stack trace and the other rules still run; with
     * {@code hms.cds.rules.fail-fast=true} (the test profile) it is rethrown,
     * so any test that reaches the engine fails on it. The D1114 time-zone fix
     * threw LazyInitializationException in every time-stamped rule and no test
     * noticed, because the engine only logged a WARN.
     */
    private boolean failFast;

    /** The wording of a dose check that could not run, in the caller's language; English when built outside Spring. */
    private CdsCardText cardText = CdsCardText.ENGLISH;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCardText(CdsCardText cardText) {
        this.cardText = cardText;
    }

    /** QA R117-J-09: absent when built outside Spring, and only this hospital's orders are then read. */
    private OtherHospitalOrders otherHospitalOrders;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOtherHospitalOrders(OtherHospitalOrders otherHospitalOrders) {
        this.otherHospitalOrders = otherHospitalOrders;
    }

    /** Who is told of a check that broke; nobody when built outside Spring or where nobody listens. */
    private CdsCheckFailureListener failureListener;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFailureListener(CdsCheckFailureListener failureListener) {
        this.failureListener = failureListener;
    }

    /** Telling never costs the order: a listener that throws is logged and the checks go on. */
    private void tellCheckFailed(String check) {
        if (failureListener == null) {
            return;
        }
        try {
            failureListener.checkFailed(check);
        } catch (RuntimeException ex) {
            logger.warn("CDS failure listener threw {}", ex.getClass().getSimpleName());
        }
    }

    @org.springframework.beans.factory.annotation.Value("${hms.cds.rules.fail-fast:false}")
    public void setFailFast(boolean failFast) {
        this.failFast = failFast;
    }

    public CdsRuleEngine(
        List<CdsRule> rules,
        PrescriptionRepository prescriptionRepository,
        MedicationCatalogItemRepository catalogRepository,
        PatientVitalSignRepository vitalSignRepository
    ) {
        this(rules, prescriptionRepository, catalogRepository, vitalSignRepository, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public CdsRuleEngine(
        List<CdsRule> rules,
        PrescriptionRepository prescriptionRepository,
        MedicationCatalogItemRepository catalogRepository,
        PatientVitalSignRepository vitalSignRepository,
        ParacetamolFactsReader paracetamolFacts
    ) {
        this.rules = List.copyOf(rules);
        this.prescriptionRepository = prescriptionRepository;
        this.catalogRepository = catalogRepository;
        this.vitalSignRepository = vitalSignRepository;
        this.paracetamolFacts = paracetamolFacts;
    }

    /** The catalogue item a saved order carries: its link, else its code; {@code null} when neither resolves here. */
    public MedicationCatalogItem itemOf(Prescription order, UUID hospitalId) {
        if (order.getMedicationCatalogItemId() != null && hospitalId != null) {
            return catalogRepository.findByIdAndHospital_Id(order.getMedicationCatalogItemId(), hospitalId).orElse(null);
        }
        return resolveCatalogItem(hospitalId, order.getMedicationCode());
    }

    /**
     * QA D1515: whether a saved order is one the patient is on, for every rule: in force by its status
     * ({@link PrescriptionStatus#isInForce()}). A draft or an unsigned order is not, so one abandoned
     * after a refused signature never adds to a later total.
     */
    public static boolean inForce(Prescription order) {
        return order != null && order.getStatus() != null && order.getStatus().isInForce();
    }

    /**
     * QA D1523: whether a saved order is one the duplicate and interaction warnings name: in force, or a
     * proposal the patient may soon be on. Never read by an exposure total or a dose limit.
     */
    public static boolean inForceOrProposed(Prescription order) {
        return inForce(order) || (order != null && order.getStatus() != null && order.getStatus().isProposal());
    }

    /**
     * Build a context for the given proposed order; never null. CR-01: the route the order states
     * ({@code null} when it states none) is part of the order, so no entry point exists without it
     * (OrderRouteEntryPointGuardTest).
     */
    public CdsRuleContext buildContext(Patient patient, UUID hospitalId,
                                       String proposedMedicationName,
                                       String proposedMedicationCode,
                                       String proposedDosage,
                                       String proposedRoute) {
        return buildContext(patient, hospitalId, new ProposedOrder(proposedMedicationName, proposedMedicationCode,
            proposedDosage, null, null, null, null, proposedRoute, null, false, false));
    }

    /**
     * QA D922/D935/D970: the context for an order whose catalogue item the
     * caller already resolved (by id, or by name at the hospital), and which
     * may be an edit of an existing prescription.
     *
     * @param proposedCatalogItem the item the order was written from; when
     *        {@code null} the item is resolved from the code, as before
     * @param excludedPrescriptionId the prescription being edited, which is
     *        not "another active order" of itself (D970); {@code null} on create
     * @param proposedRoute the route the order states; {@code null} when it states none
     */
    public CdsRuleContext buildContext(Patient patient, UUID hospitalId,
                                       String proposedMedicationName,
                                       String proposedMedicationCode,
                                       String proposedDosage,
                                       MedicationCatalogItem proposedCatalogItem,
                                       UUID excludedPrescriptionId,
                                       String proposedRoute) {
        return buildContext(patient, hospitalId, new ProposedOrder(proposedMedicationName, proposedMedicationCode,
            proposedDosage, null, proposedCatalogItem, excludedPrescriptionId, null, proposedRoute, null, false, false));
    }

    /**
     * The order being written, as the rules read it: its name and code, the
     * dose and frequency as typed, the catalogue item picked or resolved (may
     * be null), and the order being edited, left out of the duplicate check
     * (null on a create). CR-01: the route is the one this order states, null when
     * it states none, and never the catalogue item's; the formulation is the
     * ordered product's, the catalogue item's form when none is given.
     * QA D3303: {@code takeHome} is whether the order is marked for home; such an
     * order is not added to the ward orders the discharge stops (and the reverse).
     * QA R101-02: {@code productAmbiguous} is true when {@code catalogItem} stands for several products the
     * typed name matches (the strictest, for the dose limits) and the order links none of them: its form is
     * then not the ordered product's, and the route check leaves it alone.
     */
    public record ProposedOrder(String medicationName, String medicationCode, String dosage, String frequency,
                                MedicationCatalogItem catalogItem, UUID excludedPrescriptionId,
                                Double prnDosesPerDay, String route, String formulation, boolean takeHome,
                                boolean productAmbiguous) {
    }

    /**
     * Round 18 (QA D935): the context with the order's frequency, so the
     * paediatric rule can check the daily total, and the date of the weight
     * it uses, so an old weight is flagged.
     */
    public CdsRuleContext buildContext(Patient patient, UUID hospitalId, ProposedOrder order) {
        return buildContext(patient, hospitalId, order, null);
    }

    /** {@code factsRead}: the facts when the caller has read them already; {@code null} reads them here. */
    private CdsRuleContext buildContext(Patient patient, UUID hospitalId, ProposedOrder order, ParacetamolFacts factsRead) {
        String proposedMedicationName = order.medicationName();
        String proposedMedicationCode = order.medicationCode();
        String proposedDosage = order.dosage();
        String proposedFrequency = order.frequency();
        UUID excludedPrescriptionId = order.excludedPrescriptionId();
        MedicationCatalogItem catalogItem = order.catalogItem() != null
            ? order.catalogItem()
            : resolveCatalogItem(hospitalId, proposedMedicationCode);
        String rxnorm = catalogItem == null ? null : catalogItem.getRxnormCode();

        List<Prescription> active = patient == null
            ? List.of()
            : loadActivePrescriptions(patient.getId(), hospitalId);
        if (excludedPrescriptionId != null) {
            active = active.stream()
                .filter(p -> !excludedPrescriptionId.equals(p.getId()))
                .toList();
        }
        List<MedicationCatalogItem> activeItems = InteractingDrug.itemsOf(active, hospitalId, catalogRepository);
        List<Prescription> elsewhere = patient == null ? List.of() : ordersOfOtherHospitals(patient.getId(), hospitalId);
        if (!elsewhere.isEmpty()) {
            // This hospital's first; a code is read in the catalogue of the hospital that wrote it.
            active = new ArrayList<>(active);
            activeItems = new ArrayList<>(activeItems);
            for (Map.Entry<UUID, List<Prescription>> hospital : elsewhere.stream()
                    .collect(java.util.stream.Collectors.groupingBy(p -> p.getHospital().getId(),
                        java.util.LinkedHashMap::new, java.util.stream.Collectors.toList())).entrySet()) {
                active.addAll(hospital.getValue());
                activeItems.addAll(InteractingDrug.itemsOf(hospital.getValue(), hospital.getKey(), catalogRepository));
            }
        }

        Optional<PatientVitalSign> weighed = patient == null
            ? Optional.empty() : loadLatestWeighing(patient.getId(), hospitalId);
        Double weight = weighed.map(PatientVitalSign::getWeightKg).orElse(null);
        java.time.LocalDateTime weighedAt = weighed.map(PatientVitalSign::getRecordedAt).orElse(null);
        // QA D1462: a cited paracetamol brand on an item says the INN is the item's, not the strength.
        boolean strengthUnknown = ParacetamolIdentity.nameIsParacetamolAlone(proposedMedicationName)
            && com.example.hms.service.pharmacy.OrderedDrugIdentity.namesOnlyThroughCitedBrand(proposedMedicationName, catalogItem);
        // Review of R117-D-16: an item that stands for several products the name matches was picked for its dose
        // limits. Its strength is not the ordered product's: a count or a volume is then read from the name's own
        // strength, or not at all.
        MedicationCatalogItem strengthItem = strengthUnknown || order.productAmbiguous() ? null : catalogItem;
        Double doseMg = parseDoseMg(proposedDosage, weight, strengthItem, proposedMedicationName);

        return new CdsRuleContext(
            patient,
            hospitalId,
            proposedMedicationName,
            proposedMedicationCode,
            rxnorm,
            doseMg,
            catalogItem,
            weight,
            active,
            rxnormsOf(activeItems),
            proposedFrequency,
            parseDoseUnits(proposedDosage),
            weighedAt,
            order.prnDosesPerDay(),
            factsRead != null ? factsRead
                : readParacetamolFacts(patient, hospitalId, proposedMedicationName, catalogItem, excludedPrescriptionId, order.takeHome()),
            orderedRoute(order, catalogItem),
            activeItems
        );
    }

    private static OrderedRoute orderedRoute(ProposedOrder order, MedicationCatalogItem catalogItem) {
        OrderedRoute route = OrderedRoute.of(order.route(),
            order.formulation() != null || catalogItem == null ? order.formulation() : catalogItem.getForm());
        return order.productAmbiguous() ? route.withFormOfAnUnidentifiedProduct() : route;
    }

    /** QA R117-J-09: the orders other hospitals wrote; a failed read costs its cards, never the order (QA D1121). */
    private List<Prescription> ordersOfOtherHospitals(UUID patientId, UUID hospitalId) {
        if (otherHospitalOrders == null) {
            return List.of();
        }
        try {
            return otherHospitalOrders.read(patientId, hospitalId);
        } catch (RuntimeException ex) {
            if (failFast) {
                throw ex;
            }
            logger.error("CDS read of the other hospitals' orders threw {}: {}",
                ex.getClass().getSimpleName(), ex.getMessage(), ex);
            tellCheckFailed("other-hospital-orders");
            return List.of();
        }
    }

    /** Accounts for the other hospitals' orders the rule's {@code cards} name. */
    public void recordOtherHospitalOrdersNamed(CdsRule rule, CdsRuleContext context, List<CdsCard> cards) {
        if (cards.isEmpty() || otherHospitalOrders == null || !context.holdsAnotherHospitalsOrder()) {
            return;
        }
        List<Prescription> named = rule.ordersNamed(context).stream()
            .filter(order -> context.otherHospitalOf(order) != null).toList();
        if (!named.isEmpty()) {
            otherHospitalOrders.recordShown(context.patient().getId(), context.hospitalId(), named);
        }
    }

    /** QA D1121: as a rule that throws, a failed read costs its cards, never the order. */
    private ParacetamolFacts readParacetamolFacts(Patient patient, UUID hospitalId, String name,
                                                  MedicationCatalogItem item, UUID editedOrderId, boolean takeHome) {
        if (paracetamolFacts == null) {
            return ParacetamolFacts.NONE;
        }
        try {
            return paracetamolFacts.read(patient, hospitalId, name, item, editedOrderId, takeHome);
        } catch (RuntimeException ex) {
            if (failFast) {
                throw ex;
            }
            logger.error("CDS paracetamol facts threw {}: {}", ex.getClass().getSimpleName(), ex.getMessage(), ex);
            tellCheckFailed("paracetamol-facts");
            return ParacetamolFacts.READ_FAILED;
        }
    }

    /** Run every registered rule against the context. */
    public List<CdsCard> evaluate(CdsRuleContext context) {
        if (context == null) return List.of();
        List<CdsCard> cards = new ArrayList<>();
        for (CdsRule rule : rules) {
            try {
                List<CdsCard> ruleCards = rule.evaluate(context);
                if (ruleCards != null) {
                    cards.addAll(ruleCards);
                    recordOtherHospitalOrdersNamed(rule, context, ruleCards);
                }
            } catch (RuntimeException ex) {
                // Defensive: a buggy rule must not block a clinician from
                // signing. Log and continue with the rest. QA D1121: ERROR
                // with the stack trace, and rethrown under fail-fast.
                if (failFast) {
                    throw ex;
                }
                logger.error("CDS rule {} threw {}: {}", rule.id(),
                    ex.getClass().getSimpleName(), ex.getMessage(), ex);
                tellCheckFailed(rule.id());
                // CR-02: a dose check that did not run is no clean check: the signature stays held.
                if (DOSE_RULES.contains(rule.id())) {
                    cards.add(doseCheckFailed(cardText, context.proposedMedicationName(), rule.id()));
                }
            }
        }
        return cards;
    }

    /** The card of a dose check that could not run: held as a finding is, with its own key. */
    static CdsCard doseCheckFailed(CdsCardText text, String medicationName, String ruleId) {
        return new CdsCard(
            text.get("cds.doseCheck.failed.summary",
                "{0}: the dose check could not run: cannot assess, review required",
                medicationName == null ? "" : medicationName),
            text.get("cds.doseCheck.failed.detail",
                "Nothing was judged, which is not a clean check. The order is signed only with the prescriber's explicit exception."),
            CdsCard.Indicator.WARNING,
            new com.example.hms.cdshooks.dto.CdsHookDtos.Source(text.get("cds.source.doseCheck", "e-Keneya Dose Check"), null, null),
            null, null, null, UUID.randomUUID().toString(), null, null, Boolean.TRUE, "checkFailed:" + ruleId);
    }

    /** Convenience: build context + evaluate. */
    public List<CdsCard> evaluateProposedPrescription(Patient patient, UUID hospitalId,
                                                       String proposedMedicationName,
                                                       String proposedMedicationCode,
                                                       String proposedDosage,
                                                       String proposedRoute) {
        return evaluate(buildContext(patient, hospitalId,
            proposedMedicationName, proposedMedicationCode, proposedDosage, proposedRoute));
    }

    /** Round 18: build context (with the frequency, a resolved item and an edited order) + evaluate. */
    public List<CdsCard> evaluateProposedPrescription(Patient patient, UUID hospitalId, ProposedOrder order) {
        return evaluate(buildContext(patient, hospitalId, order));
    }

    /** Convenience: build context (with a resolved item and an edited order) + evaluate. */
    public List<CdsCard> evaluateProposedPrescription(Patient patient, UUID hospitalId,
                                                       String proposedMedicationName,
                                                       String proposedMedicationCode,
                                                       String proposedDosage,
                                                       MedicationCatalogItem proposedCatalogItem,
                                                       UUID excludedPrescriptionId,
                                                       String proposedRoute) {
        return evaluate(buildContext(patient, hospitalId, proposedMedicationName, proposedMedicationCode,
            proposedDosage, proposedCatalogItem, excludedPrescriptionId, proposedRoute));
    }

    /**
     * CR-03: the adult paracetamol exposure at the moment of a dose, as warnings that refuse nothing.
     * Empty for any other drug. A failed read throws, so the caller can say the exposure is unknown:
     * it is never an empty answer, which reads as nothing to say.
     */
    public List<CdsCard> paracetamolAtAdministration(Patient patient, UUID hospitalId, ProposedOrder order,
                                                     boolean doseJustRecorded) {
        AdultParacetamolRule rule = rules.stream().filter(AdultParacetamolRule.class::isInstance)
            .map(AdultParacetamolRule.class::cast).findFirst().orElse(null);
        if (rule == null || patient == null) {
            return List.of();
        }
        MedicationCatalogItem item = order.catalogItem() != null
            ? order.catalogItem() : resolveCatalogItem(hospitalId, order.medicationCode());
        ParacetamolFacts facts = readParacetamolFacts(patient, hospitalId, order.medicationName(), item,
            order.excludedPrescriptionId(), order.takeHome());
        if (facts == ParacetamolFacts.READ_FAILED) {
            throw new IllegalStateException();
        }
        return facts.applies() ? rule.atAdministration(buildContext(patient, hospitalId, order, facts), doseJustRecorded) : List.of();
    }

    /* =====================================================================
       Helpers — kept package-private so tests can verify in isolation.
       ===================================================================== */

    /**
     * Resolves a catalog row by the proposed medication code. Callers may
     * pass either the formulary {@code code} column value (the historical
     * behaviour used by {@code order-sign}) or — since V93 — an RxNorm
     * RxCUI. We try the formulary code first because that is the cheapest,
     * most-selective lookup; if it misses and the supplied value parses as
     * a well-formed RxCUI, we fall back to {@code rxnorm_code} so the
     * {@code order-select} / {@code medication-prescribe} hooks resolve
     * cleanly when the FHIR payload only carries the canonical RxNorm
     * coding. The fallback is bounded by the partial index
     * {@code idx_med_catalog_rxnorm_active} added in V93.
     */
    MedicationCatalogItem resolveCatalogItem(UUID hospitalId, String code) {
        if (hospitalId == null || code == null || code.isBlank()) return null;
        Optional<MedicationCatalogItem> byCode =
            catalogRepository.findByHospitalIdAndCode(hospitalId, code);
        if (byCode.isPresent()) return byCode.get();
        String trimmed = code.trim();
        if (!TerminologyCodes.isValidRxNorm(trimmed)) return null;
        List<MedicationCatalogItem> byRxnorm =
            catalogRepository.findActiveByHospitalIdAndRxnormCode(hospitalId, trimmed);
        return byRxnorm.isEmpty() ? null : byRxnorm.get(0);
    }

    List<Prescription> loadActivePrescriptions(UUID patientId, UUID hospitalId) {
        if (patientId == null) return List.of();
        List<Prescription> all = hospitalId != null
            ? prescriptionRepository.findByPatient_IdAndHospital_Id(patientId, hospitalId)
            : prescriptionRepository.findByPatient_Id(patientId, Pageable.unpaged()).getContent();
        // QA D1523: the duplicate and interaction rules, the only readers of this list, warn about a proposal too.
        return all.stream()
            .filter(CdsRuleEngine::inForceOrProposed)
            .toList();
    }

    /** The RxNorm of each item, in their order; null where there is no item or it states none. */
    private static List<String> rxnormsOf(List<MedicationCatalogItem> items) {
        List<String> rxnorms = new ArrayList<>(items.size());
        for (MedicationCatalogItem item : items) {
            rxnorms.add(item == null ? null : item.getRxnormCode());
        }
        return rxnorms;
    }

    Double loadLatestWeight(UUID patientId, UUID hospitalId) {
        return loadLatestWeighing(patientId, hospitalId).map(PatientVitalSign::getWeightKg).orElse(null);
    }

    /**
     * Round 18 (QA D935): the latest vital-signs row that RECORDS a weight.
     * The latest row of any kind was read before, so a temperature taken
     * after the weighing made the child's weight "not on file".
     */
    Optional<PatientVitalSign> loadLatestWeighing(UUID patientId, UUID hospitalId) {
        return hospitalId != null
            ? vitalSignRepository.findFirstByPatient_IdAndHospital_IdAndWeightKgIsNotNullOrderByRecordedAtDesc(
                patientId, hospitalId)
            : vitalSignRepository.findFirstByPatient_IdAndWeightKgIsNotNullOrderByRecordedAtDesc(patientId);
    }

    /**
     * QA D935: {@link #parseDoseMg(String)}, except that a weight-based dose
     * ("15 mg/kg") is the number times the patient's weight, and is unknown
     * (null) when no weight is on file. Read as plain milligrams it made a
     * 15 mg/kg order look like 15 mg.
     */
    static Double parseDoseMg(String dosage, Double weightKg) {
        return parseDoseMg(dosage, weightKg, null, null);
    }

    /**
     * Round 18 (QA D935): as {@link #parseDoseMg(String, Double)}, and a dose
     * written as a count of tablets or capsules ("2 cp") is that count times
     * the catalogue item's strength when the strength is one number in mg or g
     * (paracetamol 500 mg: "2 cp" is 1000 mg). Any other unit (mL, IU, or a
     * count of a combined strength such as 20/120) is unknown (null), never
     * read as mg: "2 cp" and "5 ml" were read as 2 mg and 5 mg before, so no
     * limit could fire. Micrograms are converted.
     *
     * <p>QA R117-D-16: a dose in mL of a liquid is the volume times the concentration its catalogue item or the
     * name it was written with states ("10 ml" of « 120 mg/5 ml » is 240 mg). It was unknown, so no dose limit
     * judged a syrup. With no concentration read it stays unknown. Every caller gives the name: there is no entry
     * point without it.
     *
     * @param medicationName the name the order was written with (may be null)
     */
    static Double parseDoseMg(String dosage, Double weightKg, MedicationCatalogItem item, String medicationName) {
        String read = DoseRange.highEnd(dosage);
        Matcher perKg = read == null ? null : PER_KG.matcher(read);
        if (perKg != null && perKg.find()) {
            // The amount per kilogram, in whatever unit it is written, then the weight.
            String unit = perKg.group(1) == null ? null : perKg.group(1).toLowerCase(Locale.ROOT);
            String afterPerKg = read.substring(perKg.end());
            // Review: an amount per kilogram per minute or per hour ("5 mcg/kg/min") is a rate, never one dose,
            // whatever its unit. Per day and per dose stay read as the dose, as they always were.
            if (statesARate(afterPerKg)) {
                return null;
            }
            Double each = unit == null ? parseDoseMg(read)
                : doseMgInUnit(read, unit, item, medicationName, withoutWeightConditions(afterPerKg));
            return each == null || weightKg == null || weightKg <= 0d ? null : each * weightKg;
        }
        if (read == null) {
            return null;
        }
        String unit = leadingUnit(read);
        String rest = afterLeadingQuantity(read);
        // Review: an amount to multiply by the weight ("15 mg x poids", "60 mg × poids (20 kg)") is a dose per
        // kilogram written in words, with or without a kilogram after it. Read as the amount alone it is as many
        // times too small as the patient weighs: the dose is not read.
        if (multipliesByTheWeight(rest)) {
            return null;
        }
        if (!KILOGRAM_QUALIFIER.matcher(rest).find()) {
            return unit == null ? parseDoseMg(read) : doseMgInUnit(read, unit, item, medicationName, rest);
        }
        // Review of R117-D-16: a kilogram written after the amount, for a mass, a count or a volume alike, is
        // one of three things.
        // 1. The weight the dose is for ("2 cp si > 50 kg", "1 g x 4/j (adulte > 50 kg)"): a condition, and the
        //    amount is the fixed one it always was.
        String unconditional = withoutWeightConditions(rest);
        Matcher kilogram = KILOGRAM_QUALIFIER.matcher(unconditional);
        if (!kilogram.find()) {
            return unit == null ? parseDoseMg(read) : doseMgInUnit(read, unit, item, medicationName, unconditional);
        }
        // 2. A qualifier of the amount ("1 mL (par kg)", "3 mL kg", "15 mg (par kg)", "5 mL de sirop/kg"): the
        //    dose is per kilogram, when everything else it says is a word that leaves an amount whole.
        // 3. Anything else ("20 mg (per kg) every 6 hours", "1 g (poids en kg)", "15 mg kg par kg"): nothing says
        //    what the kilogram is, and a dose per kilogram read as fixed is as many times too small as the
        //    patient weighs. The dose is not read.
        String without = unconditional.substring(0, kilogram.start()) + " " + unconditional.substring(kilogram.end());
        if (!isAllOfTheVolume(without)) {
            return null;
        }
        Double each = unit == null ? parseDoseMg(read) : doseMgInUnit(read, unit, item, medicationName, without);
        return each == null || weightKg == null || weightKg <= 0d ? null : each * weightKg;
    }

    /**
     * What introduces the weight a dose is for, as the words are once lower-cased and without their accents: a
     * comparison or a word for the weight or for who is weighed. A closed list.
     */
    static final Set<String> WEIGHT_CONDITION_WORDS = Set.of(
        "si", "if", ">", "<", "\u2265", "\u2264", "=", "plus de", "moins de", "au dessus de", "en dessous de",
        "au-dessus de", "en-dessous de",
        "a partir de", "superieur a", "inferieur a", "poids", "pesant", "adulte", "adultes", "enfant", "enfants",
        "adulte de", "enfant de", "adultes de", "enfants de", "de plus de", "de moins de",
        "over", "under", "above", "below", "more than", "less than", "weight", "weighing", "from", "adult",
        "adults", "child", "children",
        "mas de", "menos de", "peso", "desde", "mayor de", "menor de", "adulto", "adultos", "nino", "ninos");

    private static final int LONGEST_CONDITION_WORDS = 3;
    private static final Set<String> KILOGRAM_WORDS = Set.of(
        "kg", "kilo", "kilos", "kilogramme", "kilogrammes", "kilogram", "kilograms", "kilogramo", "kilogramos");
    private static final Pattern A_NUMBER = Pattern.compile("\\d++(?:[.,]\\d++)?+");
    private static final Pattern COMPARISON = Pattern.compile("[<>=\u2264\u2265]");
    private static final Pattern NUMBER_THEN_LETTER = Pattern.compile("(\\d)(\\p{L})");

    /**
     * The text less each weight condition: one or more words of {@link #WEIGHT_CONDITION_WORDS}, then a number,
     * then a kilogram ("si > 50 kg", "poids > 35 kg", "enfant de 20 kg", "weighing over 50 kg"). A kilogram with
     * no number before it, or a number no condition word introduces ("max 20 kg", "pour 10 kg"), stays in the
     * text. The words come back plain, as {@link #isAllOfTheVolume} reads them.
     */
    static String withoutWeightConditions(String rest) {
        List<String> words = plainWords(NUMBER_THEN_LETTER.matcher(COMPARISON.matcher(rest).replaceAll(" $0 "))
            .replaceAll("$1 $2"));
        boolean[] dropped = new boolean[words.size()];
        for (int kilogram = 2; kilogram < words.size(); kilogram++) {
            if (!KILOGRAM_WORDS.contains(words.get(kilogram)) || !A_NUMBER.matcher(words.get(kilogram - 1)).matches()) {
                continue;
            }
            int from = startOfConditionEndingAt(words, kilogram - 1, dropped);
            if (from < kilogram - 1) {
                java.util.Arrays.fill(dropped, from, kilogram + 1, true);
            }
        }
        StringBuilder kept = new StringBuilder();
        for (int i = 0; i < words.size(); i++) {
            if (!dropped[i]) {
                kept.append(' ').append(words.get(i));
            }
        }
        return kept.toString();
    }

    /** Where the run of condition words that ends just before {@code end} starts; {@code end} when there is none. */
    private static int startOfConditionEndingAt(List<String> words, int end, boolean[] dropped) {
        int from = end;
        boolean found = true;
        while (found) {
            found = false;
            for (int length = Math.min(LONGEST_CONDITION_WORDS, from); length > 0 && !found; length--) {
                if (!dropped[from - length]
                        && WEIGHT_CONDITION_WORDS.contains(String.join(" ", words.subList(from - length, from)))) {
                    from -= length;
                    found = true;
                }
            }
        }
        return from;
    }

    /** A multiplication as it is written: a sign, or a word of the three languages. A closed list. */
    static final Set<String> MULTIPLICATION_WORDS = Set.of(
        "x", "fois", "times", "por", "multiplie par", "multiplier par", "multiplied by", "multiply by",
        "multiplicado por", "multiplicar por");
    /** The weight, as a multiplication names it, and the small words that may stand before it. */
    static final Set<String> WEIGHT_NOUNS = Set.of("poids", "weight", "peso");
    private static final Set<String> BEFORE_A_WEIGHT_NOUN = Set.of(
        "le", "du", "de", "son", "the", "his", "her", "body", "el", "del", "su", "corporal", "corporel");
    private static final Pattern MULTIPLICATION_SIGN = Pattern.compile("[\u00d7*\u2715\u2a2f]");

    /** Whether the text multiplies by the weight: a multiplication, then the weight, with at most small words between. */
    static boolean multipliesByTheWeight(String rest) {
        List<String> words = plainWords(NUMBER_THEN_LETTER.matcher(MULTIPLICATION_SIGN.matcher(rest).replaceAll(" x "))
            .replaceAll("$1 $2"));
        for (int i = 0; i < words.size(); i++) {
            boolean multiplies = MULTIPLICATION_WORDS.contains(words.get(i))
                || (i > 0 && MULTIPLICATION_WORDS.contains(words.get(i - 1) + " " + words.get(i)));
            int next = i + 1;
            while (multiplies && next < words.size() && BEFORE_A_WEIGHT_NOUN.contains(words.get(next))) {
                next++;
            }
            if (multiplies && next < words.size() && WEIGHT_NOUNS.contains(words.get(next))) {
                return true;
            }
        }
        return false;
    }

    private static final Set<String> PER_WORDS = Set.of("/", "par", "per", "por");
    /** What a rate is per: an hour, a minute, a second, a square metre, in the three languages. */
    private static final Set<String> RATE_DENOMINATORS = Set.of(
        "h", "hr", "hrs", "heure", "heures", "hour", "hours", "hora", "horas",
        "min", "mn", "minute", "minutes", "minuto", "minutos",
        "s", "sec", "secs", "seconde", "secondes", "second", "seconds", "segundo", "segundos", "m2", "m\u00b2");

    /** Whether the text states an amount per hour, per minute, per second or per square metre. */
    static boolean statesARate(String rest) {
        List<String> words = plainWords(rest);
        for (int i = 0; i + 1 < words.size(); i++) {
            if (PER_WORDS.contains(words.get(i)) && RATE_DENOMINATORS.contains(words.get(i + 1))) {
                return true;
            }
        }
        return false;
    }

    /** The words of a text, lower-cased, without their accents, a slash on its own, a decimal number whole. */
    private static List<String> plainWords(String text) {
        String plain = COMBINING_MARKS.matcher(java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD))
            .replaceAll("").toLowerCase(Locale.ROOT).replace("/", " / ");
        List<String> words = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        for (int i = 0; i < plain.length(); i++) {
            if (standsBetweenWords(plain, i)) {
                if (word.length() > 0) {
                    words.add(word.toString());
                    word.setLength(0);
                }
            } else {
                word.append(plain.charAt(i));
            }
        }
        if (word.length() > 0) {
            words.add(word.toString());
        }
        return words;
    }

    /**
     * Whether the character at {@code at} separates two words: a space, a bracket, a semicolon or a colon; a
     * point or a comma too, unless it stands alone between two digits, where it is a decimal mark. One look at
     * each character and its two neighbours: linear in the length of the text.
     */
    private static boolean standsBetweenWords(String text, int at) {
        char c = text.charAt(at);
        if (c == '.' || c == ',') {
            boolean afterADigit = at > 0 && isAsciiDigit(text.charAt(at - 1));
            boolean beforeADigit = at + 1 < text.length() && isAsciiDigit(text.charAt(at + 1));
            return !(afterADigit && beforeADigit);
        }
        return WORD_BREAKS.indexOf(c) >= 0;
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * The dose in mg when it is written with a unit word: a volume of a liquid, a count, micrograms, mg or g; null
     * otherwise.
     *
     * @param rest what the dose says after its amount and unit (and after "per kg")
     */
    private static Double doseMgInUnit(String dosage, String unit, MedicationCatalogItem item, String medicationName,
                                       String rest) {
        if (VOLUME_UNITS.contains(unit)) {
            Double millilitres = leadingNumber(dosage);
            // Review of R117-D-16: a volume read below what was written passes every limit, which is worse than
            // a volume not read. Only a volume that is all of the dose is converted.
            if (millilitres == null || !isAllOfTheVolume(rest)) {
                return null;
            }
            return com.example.hms.service.pharmacy.ProductStrength.milligramsPerMillilitre(item, medicationName)
                .map(perMillilitre -> millilitres * perMillilitre.doubleValue())
                .orElse(null);
        }
        if (COUNT_UNITS.contains(unit)) {
            Double count = leadingNumber(dosage);
            // A count is so many times the product's strength. When the name states another strength than the
            // item, nothing says which tablet is meant: the dose is not read (OrderedStrengthAgreementRule).
            // With no item to read (none, or one that only stands for several products), the strength the name
            // itself states is the order's own, as the concentration is for a volume; a name that states none
            // leaves the dose unread.
            Double strengthMg;
            if (item == null) {
                strengthMg = com.example.hms.service.pharmacy.ProductStrength.milligramsInName(medicationName)
                    .map(java.math.BigDecimal::doubleValue).orElse(null);
            } else {
                // A name that states another strength than the item, or one that is not read ("1 g" beside a
                // number nothing explains), says nothing of the tablet meant: the item's strength is not used.
                strengthMg = com.example.hms.service.pharmacy.ProductStrength.nameContradictsItem(medicationName, item)
                    || com.example.hms.service.pharmacy.ProductStrength.statesAStrengthNotRead(medicationName)
                    ? null : strengthMgOf(item);
            }
            return count == null || strengthMg == null ? null : count * strengthMg;
        }
        if (MICROGRAM_UNITS.contains(unit)) {
            Double micrograms = leadingNumber(dosage);
            return micrograms == null ? null : micrograms / 1000d;
        }
        if (!unit.equals("mg") && !unit.equals("g")) {
            return null;
        }
        return parseDoseMg(dosage);
    }

    /**
     * Round 18 (QA D935): the dose as a count of units, for a drug dosed by
     * weight band: "2 cp", "2 comprimés", "2 tablets", or a bare "2". Null for
     * a dose in mg, mL or any other measured unit.
     */
    static Double parseDoseUnits(String dosage) {
        String read = DoseRange.highEnd(dosage);
        String unit = leadingUnit(read);
        if (unit == null || COUNT_UNITS.contains(unit)) {
            return leadingNumber(read);
        }
        return null;
    }

    /** Tablet, capsule and sachet words in English, French and Spanish, lower-cased. */
    static final Set<String> COUNT_UNITS = Set.of(
        "cp", "cps", "comp", "comps", "cpr", "comprimé", "comprimés", "comprime", "comprimes",
        "tab", "tabs", "tablet", "tablets", "comprimido", "comprimidos",
        "gélule", "gélules", "gelule", "gelules", "caps", "capsule", "capsules", "cápsula", "cápsulas",
        "sachet", "sachets", "sobre", "sobres", "unit", "units", "unité", "unités", "unidad", "unidades");

    /** Millilitre words in English, French and Spanish, lower-cased. A spoonful is not a measured volume. */
    static final Set<String> VOLUME_UNITS = Set.of(
        "ml", "cc", "millilitre", "millilitres", "milliliter", "milliliters", "mililitro", "mililitros");

    private static final Set<String> MICROGRAM_UNITS = Set.of("mcg", "ug", "\u00b5g", "\u03bcg");

    /**
     * The dose in mg when it is written with its unit, for a limit that must not read a bare
     * number as mg: "2" is more likely two tablets. Null for a bare number, as for any unknown.
     */
    static Double parseLabelledDoseMg(String dosage, Double weightKg, MedicationCatalogItem item,
                                      String medicationName) {
        return leadingUnit(DoseRange.highEnd(dosage)) == null ? null
            : parseDoseMg(dosage, weightKg, item, medicationName);
    }

    /** Number, then the unit word right after it. Possessive quantifiers: no backtracking (CodeQL ReDoS). */
    private static final Pattern LEADING_QUANTITY = Pattern.compile(
        "^\\s*+(\\d++(?:[.,]\\d++)?+)\\s*+([\\p{L}\\u00b5\\u03bc]++)?+");

    private static Double leadingNumber(String dosage) {
        if (dosage == null) {
            return null;
        }
        Matcher m = LEADING_QUANTITY.matcher(dosage);
        if (!m.find()) {
            return null;
        }
        try {
            return Double.parseDouble(m.group(1).replace(',', '.'));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String leadingUnit(String dosage) {
        if (dosage == null) {
            return null;
        }
        Matcher m = LEADING_QUANTITY.matcher(dosage);
        if (!m.find() || m.group(2) == null) {
            return null;
        }
        return m.group(2).toLowerCase(Locale.ROOT);
    }

    private static final Pattern PLAIN_NUMBER = Pattern.compile("\\d++(?:\\.\\d++)?+");

    /** The item's strength in mg when it is one number in mg or g ("500" mg); else null ("20/120"). */
    static Double strengthMgOf(MedicationCatalogItem item) {
        if (item == null || item.getStrength() == null) {
            return null;
        }
        String strength = item.getStrength().trim().replace(',', '.');
        if (!PLAIN_NUMBER.matcher(strength).matches()) {
            return null;
        }
        String unit = item.getStrengthUnit() == null ? "" : item.getStrengthUnit().trim().toLowerCase(Locale.ROOT);
        double value = Double.parseDouble(strength);
        return switch (unit) {
            case "mg" -> value;
            case "g" -> value * 1000d;
            default -> null;
        };
    }

    private static final String KILOGRAM =
        "(?:kg|kilo|kilos|kilogramme|kilogrammes|kilogram|kilograms|kilogramo|kilogramos)(?!\\p{L})";
    private static final String PER_WORD = "(?:/|(?:par|per|por)(?!\\p{L}))";

    /**
     * An amount per kilogram, right after the leading number: "15 mg/kg", "mg / kg", "g/kg", "15 /kg", and (review
     * of R117-D-16) "5 mcg/kg", "1 mL/kg", "15 mg par kg", "1 ml per kg". Group 1 is the unit, when one is written.
     * A unit per kilogram this did not see was read as a fixed amount: "1 mL/kg" as 1 mL for a child of 20 kg.
     * Possessive throughout: no two quantifiers can share a typed run (CodeQL ReDoS).
     */
    private static final Pattern PER_KG = Pattern.compile(
        "^\\s*+\\d++(?:[.,]\\d*+)?+\\s*+(?:(?!" + PER_WORD + ")([\\p{L}\\u00b5\\u03bc]++)\\s*+)?+"
            + PER_WORD + "\\s*+" + KILOGRAM,
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    /**
     * A kilogram qualifier after the amount and its unit, with the "per" and the brackets written around it:
     * "/kg", "(par kg)", "per kg", a bare "kg".
     */
    private static final Pattern KILOGRAM_QUALIFIER = Pattern.compile(
        "\\(?+\\s*+(?:/\\s*+|(?<!\\p{L})(?:par|per|por)\\s++)?+(?<!\\p{L})" + KILOGRAM + "\\s*+\\)?+",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** What follows the leading amount and its unit. */
    private static String afterLeadingQuantity(String dosage) {
        Matcher m = LEADING_QUANTITY.matcher(dosage);
        return m.find() ? dosage.substring(m.end()) : "";
    }

    /**
     * Review of R117-D-16: everything that may follow a volume and leave it one fixed dose, as the words are once
     * lower-cased, without their accents, and separated by one space. A closed list: a route, the form of the
     * liquid, "per dose" and "per day" (read as the dose, the larger reading for a limit), when in the day and
     * "if needed". Anything else leaves the dose unknown, so a wording nobody thought of fails closed: a rate
     * however it is spelt ("/h", "/s", "horaire", "hourly"), another number, a part, a spoonful, any other word.
     */
    static final Set<String> AFTER_A_WHOLE_VOLUME = Set.of(
        // Routes.
        "po", "per os", "par voie orale", "voie orale", "par la bouche", "by mouth", "oral", "orale", "orally",
        "vo", "por via oral", "via oral", "iv", "im", "sc", "ivl", "ivd",
        // The form of the liquid.
        "de sirop", "sirop", "syrup", "of syrup", "jarabe", "de jarabe", "de solution", "solution", "solution buvable",
        "buvable", "suspension", "de suspension",
        // Per dose and per day.
        "par prise", "par dose", "per dose", "por toma", "por dosis", "/ prise", "/ dose", "/ toma", "/ dosis",
        "par jour", "par j", "per day", "por dia", "al dia", "/ j", "/ jr", "/ jour", "/ jours", "/ day", "/ d",
        "/ dia",
        // When in the day, and if needed.
        "matin", "midi", "soir", "et", "au coucher", "le matin", "le soir", "morning", "evening", "at night",
        "manana", "noche", "si besoin", "au besoin", "en cas de fievre", "en cas de douleur", "prn", "as needed",
        "if needed", "si necesario");

    /** The longest entry of {@link #AFTER_A_WHOLE_VOLUME}, in words. */
    private static final int LONGEST_ALLOWED_WORDS = 4;
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    /** With the spaces, what separates two words; a point or a comma does too, see {@link #standsBetweenWords}. */
    private static final String WORD_BREAKS = " \t\n\u000B\f\r;:()[]";

    /**
     * Review of R117-D-16: whether the volume read is all the dose says: nothing follows it, or only words of
     * {@link #AFTER_A_WHOLE_VOLUME}. The card says a dose that is not read was not read.
     */
    static boolean isAllOfTheVolume(String rest) {
        if (rest == null || rest.isBlank()) {
            return true;
        }
        List<String> words = plainWords(rest);
        int at = 0;
        while (at < words.size()) {
            int taken = allowedWordsAt(words, at);
            if (taken == 0) {
                return false;
            }
            at += taken;
        }
        return true;
    }

    /** How many words from {@code at} make the longest allowed entry; 0 when none does. */
    private static int allowedWordsAt(List<String> words, int at) {
        for (int length = Math.min(LONGEST_ALLOWED_WORDS, words.size() - at); length > 0; length--) {
            if (AFTER_A_WHOLE_VOLUME.contains(String.join(" ", words.subList(at, at + length)))) {
                return length;
            }
        }
        return 0;
    }

    /**
     * Parse leading number from a dosage string into mg. Accepts "500 mg",
     * "0,25 g" (returns 250), "12.5 mg", a range at its high end ("2-4 mg"
     * returns 4). Returns null when the string
     * cannot be parsed — rules then degrade gracefully.
     */
    static Double parseDoseMg(String dosage) {
        // DoseRange.highEnd makes every space a plain one before anything is read.
        if (dosage == null || dosage.isBlank()) return null;
        Matcher m = DOSE_NUMBER.matcher(DoseRange.highEnd(dosage));
        if (!m.find()) return null;
        try {
            String numeric = m.group(1).replace(',', '.');
            double value = Double.parseDouble(numeric);
            String unit = m.group(2);
            if (unit != null && unit.toLowerCase(Locale.ROOT).equals("g")) {
                value *= 1000d;
            }
            return value;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
