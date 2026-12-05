package com.example.hms.cdshooks.bpa;

import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.cdshooks.CdsCardText;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsLink;
import com.example.hms.cdshooks.dto.CdsHookDtos.Source;
import com.example.hms.model.BpaProtocol;
import com.example.hms.model.PatientProblem;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Prescription;
import com.example.hms.repository.BpaProtocolRepository;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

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
    private static final double FEVER_THRESHOLD_C = 37.5d;

    /**
     * Heuristic substrings (case-insensitive) used to detect existing
     * malaria diagnoses or anti-malarial therapy on the chart. Kept here
     * rather than in V64 because they are rule logic, not catalog data.
     * ICD-10 B50–B54 covers human Plasmodium spp.
     */
    private static final List<String> MALARIA_PROBLEM_HINTS = List.of(
        "malaria", "plasmodium", "b50", "b51", "b52", "b53", "b54"
    );
    private static final List<String> ANTIMALARIAL_HINTS = List.of(
        "artemether", "lumefantrine", "artesunate", "amodiaquine",
        "quinine", "mefloquine", "chloroquine", "primaquine", "doxycycline"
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
        if (hasActiveAntimalarial(context.activePrescriptions())) return List.of();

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
            matchesAny(p.getProblemCode(), MALARIA_PROBLEM_HINTS)
                || matchesAny(p.getProblemDisplay(), MALARIA_PROBLEM_HINTS));
    }

    boolean hasActiveAntimalarial(List<Prescription> prescriptions) {
        return prescriptions.stream().anyMatch(p ->
            matchesAny(p.getMedicationName(), ANTIMALARIAL_HINTS));
    }

    private static boolean matchesAny(String value, List<String> hints) {
        if (value == null || value.isBlank()) return false;
        String lower = value.toLowerCase(Locale.ROOT);
        return hints.stream().anyMatch(lower::contains);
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
