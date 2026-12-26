package com.example.hms.cdshooks.bpa;

import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.cdshooks.CdsCardText;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsLink;
import com.example.hms.cdshooks.dto.CdsHookDtos.Source;
import com.example.hms.cdshooks.bpa.BpaRuleContext.OrderSupply;
import com.example.hms.cdshooks.rules.DrugDrugInteractionRule;
import com.example.hms.model.BpaProtocol;
import com.example.hms.model.PatientProblem;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Prescription;
import com.example.hms.repository.BpaProtocolRepository;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Best-Practice Advisory: febrile patient without an active malaria
 * workup. Fires when the most recent recorded temperature in the last
 * 24h is ≥ 37.5°C AND the patient has no active malaria problem AND no
 * active anti-malarial prescription.
 *
 * <p>Why ≥ 37.5°C: WHO, Guidelines for the treatment of malaria (3rd ed.,
 * 2015): in an endemic area malaria is suspected in any patient with "a
 * history of fever or temperature ≥ 37.5 °C and no other obvious cause",
 * and every suspected case is tested. The rule reads recorded
 * temperatures only: a fever the patient reports without a reading does
 * not reach it.
 *
 * <p>This rule is the first BPA shipped under {@code hms-bpa-protocols}.
 * It is advisory-only — never blocks the chart load.
 */
@Service
@ProvisionalRule(ClinicalRuleSetKey.MALARIA_FEVER_WORKUP)
public class MalariaFeverProtocolRule implements BpaRule {

    public static final String PROTOCOL_CODE = "MALARIA_FEVER";
    private static final Duration LOOKBACK = Duration.ofHours(24);
    /** An antimalarial ordered and not yet handed over counts as treatment for this long: the day it was written. */
    static final Duration AWAITING_SUPPLY_COUNTS_FOR = Duration.ofHours(24);
    /** An antimalarial course that states no duration counts as running for this long. */
    static final Duration UNSTATED_COURSE = Duration.ofDays(7);
    private static final double FEVER_THRESHOLD_C = 37.5d;

    /**
     * Heuristic substrings (case-insensitive) used to detect existing
     * malaria diagnoses or anti-malarial therapy on the chart. Kept here
     * rather than in V64 because they are rule logic, not catalog data.
     * ICD-10 B50–B54 covers human Plasmodium spp.
     */
    private static final List<String> MALARIA_PROBLEM_HINTS = List.of(
        "malaria", "palud", "plasmodium", "b50", "b51", "b52", "b53", "b54"
    );
    private static final List<String> ANTIMALARIAL_HINTS = List.of(
        "artemether", "lumefantrine", "artesunate", "amodiaquine",
        "quinine", "mefloquine", "chloroquine", "primaquine", "doxycycline",
        "artemisinin", "piperaquine", "pyronaridine", "coartem"
    );

    private final BpaProtocolRepository protocolRepository;
    private final CdsCardText text;

    /** English-only, for rules built outside Spring. */
    public MalariaFeverProtocolRule(BpaProtocolRepository protocolRepository) {
        this(protocolRepository, CdsCardText.ENGLISH);
    }

    /** QA D217: the card is written in the caller's language, like the D61 rules. */
    @org.springframework.beans.factory.annotation.Autowired
    public MalariaFeverProtocolRule(BpaProtocolRepository protocolRepository, CdsCardText text) {
        this.protocolRepository = protocolRepository;
        this.text = text;
    }

    @Override
    public String id() {
        return PROTOCOL_CODE;
    }

    @Override
    public List<CdsCard> evaluate(BpaRuleContext context) {
        if (context == null || !context.hasPatient()) return List.of();

        Optional<PatientVitalSign> feverEvent = findFeverInWindow(context.recentVitals());
        if (feverEvent.isEmpty()) return List.of();

        if (hasActiveMalariaProblem(context.activeProblems())) return List.of();
        if (hasActiveAntimalarial(context.activePrescriptions(), context.orderSupply())) return List.of();

        Optional<BpaProtocol> protocol = protocolRepository.findByProtocolCodeAndActiveTrue(PROTOCOL_CODE);
        if (protocol.isEmpty()) return List.of();

        PatientVitalSign latest = latestTemperature(context.recentVitals()).orElse(null);
        return List.of(buildCard(protocol.get(), feverEvent.get(), latest, text.zoneOf(context.hospitalId())));
    }

    /**
     * QA D1231 (round 24): the newest temperature on record, febrile or not.
     * The card used to call the febrile reading the "most recent temperature"
     * while a later, lower reading stood in the history. A reading with no
     * time cannot be placed and is skipped.
     */
    static Optional<PatientVitalSign> latestTemperature(List<PatientVitalSign> vitals) {
        return vitals.stream()
            .filter(v -> v.getTemperatureCelsius() != null && v.getRecordedAt() != null)
            .max(java.util.Comparator.comparing(PatientVitalSign::getRecordedAt));
    }

    Optional<PatientVitalSign> findFeverInWindow(List<PatientVitalSign> vitals) {
        LocalDateTime cutoff = LocalDateTime.now().minus(LOOKBACK);
        return vitals.stream()
            .filter(v -> v.getTemperatureCelsius() != null)
            .filter(v -> v.getRecordedAt() != null && !v.getRecordedAt().isBefore(cutoff))
            .filter(v -> v.getTemperatureCelsius() >= FEVER_THRESHOLD_C)
            .findFirst();
    }

    boolean hasActiveMalariaProblem(List<PatientProblem> problems) {
        return problems.stream().anyMatch(p ->
            ChartWords.anyIn(p.getProblemCode(), MALARIA_PROBLEM_HINTS)
                || ChartWords.anyIn(p.getProblemDisplay(), MALARIA_PROBLEM_HINTS));
    }

    /** With no supply history read: every waiting order is one nothing was handed over for. */
    boolean hasActiveAntimalarial(List<Prescription> prescriptions) {
        return hasActiveAntimalarial(prescriptions, Map.of());
    }

    boolean hasActiveAntimalarial(List<Prescription> prescriptions, Map<UUID, OrderSupply> supply) {
        Map<UUID, OrderSupply> read = supply == null ? Map.of() : supply;
        return prescriptions.stream().anyMatch(p ->
            ChartWords.anyIn(p.getMedicationName(), ANTIMALARIAL_HINTS)
                && isTreatmentNow(p, p.getId() == null ? OrderSupply.NONE
                    : read.getOrDefault(p.getId(), OrderSupply.NONE)));
    }

    /**
     * QA R117-J-10 (review): an antimalarial order is treatment while its course runs. Its status says "dispensed"
     * for ever, so a course finished last month hid the advisory for a new fever; and an order still waiting for
     * its medicine (out of stock, at a partner) treats nobody, so it counts only while it is fresh: the doctor who
     * has just prescribed is not asked again. An order with no date on record counts, as before.
     *
     * <p>Follow-up: "waiting" is also the status of an order partly supplied whose remainder is out of stock, and of
     * an older order a refill sent back to the pharmacy. The first is being taken: its course runs from the last
     * time medicine was handed over. The second was released now, whatever its signing date says: it is fresh from
     * the release.
     */
    static boolean isTreatmentNow(Prescription order, OrderSupply supplyRead) {
        // No supply history read is the history of an order nothing was handed over for.
        OrderSupply supply = supplyRead == null ? OrderSupply.NONE : supplyRead;
        LocalDateTime started = DrugDrugInteractionRule.lastStarted(order);
        if (started == null) {
            return true;
        }
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        if (order.getStatus() != null && order.getStatus().isAwaitingSupply()) {
            // From when it was ordered: a pharmacist marking it out of stock later changes the row, not the patient.
            LocalDateTime ordered = order.getSignedAt() != null ? order.getSignedAt() : order.getCreatedAt();
            LocalDateTime released = latest(ordered != null ? ordered : started, supply.lastRefillReleasedAt());
            if (!released.isBefore(now.minus(AWAITING_SUPPLY_COUNTS_FOR))) {
                return true;
            }
            return courseRuns(order, supply.lastDispensedAt(), now);
        }
        LocalDate end = DrugDrugInteractionRule.courseEnd(order);
        return end != null ? !end.isBefore(now.toLocalDate()) : !started.isBefore(now.minus(UNSTATED_COURSE));
    }

    /**
     * The course counted from {@code from}: to its stated end, or for {@link #UNSTATED_COURSE} when it states none.
     * No hand-over on record ({@code from} is null) is no course running.
     */
    private static boolean courseRuns(Prescription order, LocalDateTime from, LocalDateTime now) {
        if (from == null) {
            return false;
        }
        LocalDate end = DrugDrugInteractionRule.courseEndFrom(order, from);
        return end != null ? !end.isBefore(now.toLocalDate()) : !from.isBefore(now.minus(UNSTATED_COURSE));
    }

    private static LocalDateTime latest(LocalDateTime first, LocalDateTime second) {
        return second != null && second.isAfter(first) ? second : first;
    }

    private CdsCard buildCard(BpaProtocol protocol, PatientVitalSign feverEvent,
                              PatientVitalSign latest, java.time.ZoneId zone) {
        // QA D1231: the reading that fired the rule is labelled for what it is,
        // the febrile one; when a later temperature exists it is shown too, as
        // the latest, so the card never calls an older reading the last one.
        String fever = text.get("cds.bpa.malaria.feverReading", "Fever recorded: {0} °C at {1}.",
            text.decimal(feverEvent.getTemperatureCelsius(), 1),
            BpaCardText.when(text, feverEvent.getRecordedAt(), zone));
        String later = latest == null || !latest.getRecordedAt().isAfter(feverEvent.getRecordedAt()) ? ""
            : " " + text.get("cds.bpa.malaria.latestTemperature", "Latest temperature: {0} °C at {1}.",
                text.decimal(latest.getTemperatureCelsius(), 1),
                BpaCardText.when(text, latest.getRecordedAt(), zone));
        String detail = BpaCardText.summary(text, protocol) + "\n\n" + fever + later;
        List<CdsLink> links = protocol.getProtocolUrl() == null
            ? null
            : List.of(new CdsLink(
                text.get("cds.bpa.malaria.link", "WHO malaria guideline"),
                protocol.getProtocolUrl(),
                "absolute",
                null));
        return new CdsCard(
            BpaCardText.name(text, protocol),
            detail,
            CdsCard.Indicator.WARNING,
            new Source(text.get("cds.bpa.source", "HMS Best-Practice Advisory"), null, null),
            links,
            null,
            null,
            null // QA D1194: BpaRuleEngine gives the card its stable id (rule + level)
        );
    }
}
