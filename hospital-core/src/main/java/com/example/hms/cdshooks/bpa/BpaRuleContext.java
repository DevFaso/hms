package com.example.hms.cdshooks.bpa;

import com.example.hms.model.Patient;
import com.example.hms.model.PatientProblem;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Prescription;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Immutable snapshot of patient state handed to every {@link BpaRule}.
 * Carries the recent vitals, active problems, and active prescriptions
 * the rules need without forcing each rule to re-query the database.
 *
 * <p>Built by {@link BpaRuleEngine}; never assembled by a rule. Records
 * are public so Mockito spies can verify accessors in tests without
 * accessor reflection probes.
 *
 * @param patient                 the patient whose chart was opened
 * @param hospitalId              hospital scope of the chart-view session
 * @param recentVitals            vital-sign records in chronological-DESC
 *                                order (most recent first), already
 *                                filtered to the engine's lookback window
 * @param activeProblems          patient problems with non-terminal
 *                                status — used by rules to gate or
 *                                suppress advisories (e.g. don't suggest
 *                                a malaria workup if malaria is already
 *                                an active problem and being treated)
 * @param activePrescriptions     orders in force (QA D1515), used by the
 *                                malaria rule to avoid double-dispatching
 *                                an anti-malarial workup
 * @param estimatedDueDate        the due date of the patient's current
 *                                pregnancy (ultrasound date first, then the
 *                                recorded one, then LMP + 280 days), or
 *                                {@code null} when none is recorded (QA D971)
 * @param postpartumBloodPressures the blood pressures of the postpartum
 *                                observations in the engine's window, most
 *                                recent first (QA D1890); they are not vital
 *                                sets, so the other rules never see them
 * @param orderSupply             what the pharmacy did with each order of
 *                                {@code activePrescriptions} still waiting
 *                                for medicine, by order id: when it last
 *                                handed some over and when a refill was last
 *                                released on it. An order with neither has no
 *                                entry. Read once by the engine for all of
 *                                them
 */
public record BpaRuleContext(
    Patient patient,
    UUID hospitalId,
    List<PatientVitalSign> recentVitals,
    List<PatientProblem> activeProblems,
    List<Prescription> activePrescriptions,
    LocalDate estimatedDueDate,
    List<com.example.hms.service.vitals.SevereHypertension.Reading> postpartumBloodPressures,
    Map<UUID, OrderSupply> orderSupply
) {

    /**
     * What happened to an order after it was signed: the last time any of it was handed over, and the last time a
     * refill was released on it. Either is {@code null} when it never happened.
     */
    public record OrderSupply(LocalDateTime lastDispensedAt, LocalDateTime lastRefillReleasedAt) {
        public static final OrderSupply NONE = new OrderSupply(null, null);
    }

    /** A context that read no supply history: every waiting order is one nothing was handed over for. */
    public BpaRuleContext(Patient patient, UUID hospitalId, List<PatientVitalSign> recentVitals,
                          List<PatientProblem> activeProblems, List<Prescription> activePrescriptions,
                          LocalDate estimatedDueDate,
                          List<com.example.hms.service.vitals.SevereHypertension.Reading> postpartumBloodPressures) {
        this(patient, hospitalId, recentVitals, activeProblems, activePrescriptions, estimatedDueDate,
            postpartumBloodPressures, Map.of());
    }

    /** A context with no postpartum observation readings. */
    public BpaRuleContext(Patient patient, UUID hospitalId, List<PatientVitalSign> recentVitals,
                          List<PatientProblem> activeProblems, List<Prescription> activePrescriptions,
                          LocalDate estimatedDueDate) {
        this(patient, hospitalId, recentVitals, activeProblems, activePrescriptions, estimatedDueDate, List.of());
    }

    /** A context with no recorded pregnancy. */
    public BpaRuleContext(Patient patient, UUID hospitalId, List<PatientVitalSign> recentVitals,
                          List<PatientProblem> activeProblems, List<Prescription> activePrescriptions) {
        this(patient, hospitalId, recentVitals, activeProblems, activePrescriptions, null);
    }

    /** Defensive copies + null guards keep the record fully immutable. */
    public BpaRuleContext {
        recentVitals = recentVitals == null ? List.of() : List.copyOf(recentVitals);
        activeProblems = activeProblems == null ? List.of() : List.copyOf(activeProblems);
        activePrescriptions = activePrescriptions == null ? List.of() : List.copyOf(activePrescriptions);
        postpartumBloodPressures = postpartumBloodPressures == null ? List.of() : List.copyOf(postpartumBloodPressures);
        orderSupply = orderSupply == null ? Map.of() : Map.copyOf(orderSupply);
    }

    /** The supply history of one order; {@link OrderSupply#NONE} when none was read or none exists. */
    public OrderSupply supplyOf(Prescription order) {
        UUID id = order == null ? null : order.getId();
        return id == null ? OrderSupply.NONE : orderSupply.getOrDefault(id, OrderSupply.NONE);
    }

    /** True when the patient context is fully populated. */
    public boolean hasPatient() {
        return patient != null && patient.getId() != null;
    }
}
