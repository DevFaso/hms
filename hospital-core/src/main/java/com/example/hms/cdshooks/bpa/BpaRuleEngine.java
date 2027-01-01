package com.example.hms.cdshooks.bpa;

import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.enums.ProblemStatus;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProblem;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Prescription;
import com.example.hms.model.MaternalHistory;
import com.example.hms.repository.MaternalHistoryRepository;
import com.example.hms.repository.PatientProblemRepository;
import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.repository.PrescriptionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Builds a {@link BpaRuleContext} for a given patient and runs every
 * registered {@link BpaRule} against it. The result is the concatenated
 * list of {@link CdsCard cards} returned by the rules.
 *
 * <p>Loads recent vitals once (24h lookback covers all three v0 rules:
 * malaria fever 24h, sepsis qSOFA 6h, OB hemorrhage 6h), active problems
 * once, and active prescriptions once — rules are then pure functions of
 * the assembled context. This avoids hidden N+1 lookups inside individual
 * rules and keeps the chart-view load to three queries regardless of how
 * many rules are registered.
 */
@Service
public class BpaRuleEngine {

    private static final Logger logger = LoggerFactory.getLogger(BpaRuleEngine.class);

    /**
     * Vitals lookback for context assembly. The widest rule window in v0
     * is 24h (malaria); narrower windows (qSOFA / OB hemorrhage) filter
     * down inside the rule. Increase here if a future rule needs longer
     * history.
     */
    static final Duration VITALS_LOOKBACK = Duration.ofHours(24);

    /**
     * Page size for the vitals query. We page until either the 24h
     * window is exhausted or {@link #VITALS_MAX_PAGES} pages are loaded —
     * whichever comes first. q15min vitals over 24h yield 96 records, q5min
     * (ICU) yield 288, continuous (q1min) yield 1440, so a single page would
     * silently drop older-but-still-in-window readings on heavily monitored
     * patients.
     */
    private static final int VITALS_PAGE_SIZE = 100;

    /**
     * Hard cap on pages loaded per chart-view to bound the query cost on a
     * pathological patient (e.g. broken capture device producing thousands
     * of records / hour). 20 pages × 100 records = 2000 vitals — covers
     * continuous q1min monitoring for 24h with comfortable headroom.
     */
    private static final int VITALS_MAX_PAGES = 20;

    /** Problem statuses that count as "active" for BPA gating. */
    private static final Set<ProblemStatus> ACTIVE_PROBLEM_STATUSES = EnumSet.of(
        ProblemStatus.ACTIVE,
        ProblemStatus.RECURRENCE
    );

    private final List<BpaRule> rules;
    private final PatientVitalSignRepository vitalSignRepository;
    private final PatientProblemRepository problemRepository;
    private final PrescriptionRepository prescriptionRepository;
    /** QA D971: the current pregnancy's due date; null outside Spring (no pregnancy is assumed). */
    private final MaternalHistoryRepository maternalHistoryRepository;
    /** A delivery recorded during the pregnancy ends it (review of #971). */
    private final com.example.hms.repository.DeliveryRecordRepository deliveryRecordRepository;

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

    @org.springframework.beans.factory.annotation.Value("${hms.cds.rules.fail-fast:false}")
    public void setFailFast(boolean failFast) {
        this.failFast = failFast;
    }

    /**
     * QA D1890: the postpartum observations' blood pressures, for the postpartum severe-hypertension
     * advisory; null outside Spring (no postpartum reading is loaded).
     */
    private com.example.hms.repository.PostpartumObservationRepository postpartumObservationRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPostpartumObservationRepository(
        com.example.hms.repository.PostpartumObservationRepository postpartumObservationRepository) {
        this.postpartumObservationRepository = postpartumObservationRepository;
    }

    /** QA R117-J-10: absent when built outside Spring, and only this hospital's orders are then read. */
    private com.example.hms.cdshooks.rules.OtherHospitalOrders otherHospitalOrders;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOtherHospitalOrders(com.example.hms.cdshooks.rules.OtherHospitalOrders otherHospitalOrders) {
        this.otherHospitalOrders = otherHospitalOrders;
    }

    public BpaRuleEngine(
        List<BpaRule> rules,
        PatientVitalSignRepository vitalSignRepository,
        PatientProblemRepository problemRepository,
        PrescriptionRepository prescriptionRepository
    ) {
        this(rules, vitalSignRepository, problemRepository, prescriptionRepository, null, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public BpaRuleEngine(
        List<BpaRule> rules,
        PatientVitalSignRepository vitalSignRepository,
        PatientProblemRepository problemRepository,
        PrescriptionRepository prescriptionRepository,
        MaternalHistoryRepository maternalHistoryRepository,
        com.example.hms.repository.DeliveryRecordRepository deliveryRecordRepository
    ) {
        this.rules = List.copyOf(rules);
        this.vitalSignRepository = vitalSignRepository;
        this.problemRepository = problemRepository;
        this.prescriptionRepository = prescriptionRepository;
        this.maternalHistoryRepository = maternalHistoryRepository;
        this.deliveryRecordRepository = deliveryRecordRepository;
    }

    /** Build a context for the given patient; never null. */
    public BpaRuleContext buildContext(Patient patient, UUID hospitalId) {
        if (patient == null || patient.getId() == null) {
            return new BpaRuleContext(null, hospitalId, List.of(), List.of(), List.of());
        }
        UUID patientId = patient.getId();
        List<Prescription> prescriptions = loadActivePrescriptions(patientId, hospitalId);
        return new BpaRuleContext(
            patient,
            hospitalId,
            loadRecentVitals(patientId, hospitalId),
            loadActiveProblems(patientId, hospitalId),
            prescriptions,
            com.example.hms.utility.ObstetricEligibility.isRecordedMale(patient) ? null
                : loadEstimatedDueDate(patientId, hospitalId),
            com.example.hms.utility.ObstetricEligibility.isRecordedMale(patient) ? List.of()
                : loadPostpartumBloodPressures(patientId, hospitalId),
            loadOrderSupply(prescriptions)
        );
    }

    /** Run every registered rule against the context. */
    public List<CdsCard> evaluate(BpaRuleContext context) {
        if (context == null || !context.hasPatient()) return List.of();
        List<CdsCard> cards = new ArrayList<>();
        for (BpaRule rule : rules) {
            try {
                List<CdsCard> ruleCards = rule.evaluate(context);
                if (ruleCards != null) {
                    for (CdsCard card : ruleCards) {
                        cards.add(card.withUuid(stableCardUuid(rule.id(), card)));
                    }
                }
            } catch (RuntimeException ex) {
                // Defensive: a buggy rule must not crash the chart load.
                // Log with the throwable so the stack trace lands in
                // production logs and `ex.getMessage()` being null
                // doesn't strip diagnostic context. QA D1121: ERROR, and
                // rethrown under fail-fast so a test cannot miss it.
                if (failFast) {
                    throw ex;
                }
                logger.error("BPA rule {} threw {}: {}", rule.id(),
                    ex.getClass().getSimpleName(), ex.getMessage(), ex);
            }
        }
        return cards;
    }

    /**
     * QA D1194 (round 22): the card's id is the rule and its level, never a
     * random value or the card's text. Cards were given a random uuid on every
     * evaluation, so the 24-hour acknowledgement fell back to the summary
     * TEXT - written in the language of whoever acknowledged it - and the
     * same patient state was hidden in French and shown again in Spanish and
     * English. The same rule at the same level is the same advisory in every
     * language; a WARNING acknowledged does not hide the CRITICAL it becomes.
     */
    static String stableCardUuid(String ruleId, CdsCard card) {
        return stableCardUuid(ruleId, card.indicator());
    }

    static String stableCardUuid(String ruleId, CdsCard.Indicator indicator) {
        String level = indicator == null ? "" : indicator.wire();
        return java.util.UUID.nameUUIDFromBytes(("hms-bpa:" + ruleId + ":" + level)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    /**
     * QA D1238 (round 25): an acknowledgement covers the readings its author
     * saw, nothing recorded after it. A midwife acknowledged the pregnancy
     * hypertension card at 18:38; the 162/112 measured at 04:37 raised the
     * same card (same rule, same level, so the same id) and the
     * acknowledgement hid it for 24 hours.
     *
     * <p>True when the readings ENTERED after {@code acknowledgedAt} raise,
     * on their own, the acknowledged card or a more severe card of the same
     * rule. The rules run on the same context with only those readings, so
     * a rule that needs older readings to fire stays covered by the
     * acknowledgement (as before), and one new triggering reading brings the
     * card back.
     */
    public boolean raisedAgainSince(BpaRuleContext context, String cardUuid, LocalDateTime acknowledgedAt) {
        if (context == null || !context.hasPatient() || cardUuid == null || acknowledgedAt == null) {
            return false;
        }
        List<PatientVitalSign> newer = context.recentVitals().stream()
            .filter(v -> enteredAfter(v, acknowledgedAt))
            .toList();
        // QA D1890: a postpartum observation's pressure is a reading too, judged by its entry time.
        List<com.example.hms.service.vitals.SevereHypertension.Reading> newerPostpartum =
            context.postpartumBloodPressures().stream()
                .filter(r -> {
                    LocalDateTime entered = r.enteredAt() != null ? r.enteredAt() : r.takenAt();
                    return entered != null && entered.isAfter(acknowledgedAt);
                })
                .toList();
        if (newer.isEmpty() && newerPostpartum.isEmpty()) {
            return false;
        }
        Set<String> sameOrWorse = sameRuleSameOrWorse(cardUuid);
        BpaRuleContext sinceAcknowledgement = new BpaRuleContext(context.patient(), context.hospitalId(), newer,
            context.activeProblems(), context.activePrescriptions(), context.estimatedDueDate(), newerPostpartum,
            context.orderSupply());
        return evaluate(sinceAcknowledgement).stream().anyMatch(c -> sameOrWorse.contains(c.uuid()));
    }

    /** When the reading reached the chart: its entry time, else its clinical time. */
    private static boolean enteredAfter(PatientVitalSign v, LocalDateTime instant) {
        LocalDateTime entered = v.getCreatedAt() != null ? v.getCreatedAt() : v.getRecordedAt();
        return entered != null && entered.isAfter(instant);
    }

    /** The card's id and the ids of the same rule at a more severe level. */
    private Set<String> sameRuleSameOrWorse(String cardUuid) {
        Set<String> ids = new java.util.HashSet<>();
        ids.add(cardUuid);
        for (BpaRule rule : rules) {
            CdsCard.Indicator[] levels = CdsCard.Indicator.values();
            for (int i = 0; i < levels.length; i++) {
                if (stableCardUuid(rule.id(), levels[i]).equals(cardUuid)) {
                    for (int worse = i + 1; worse < levels.length; worse++) {
                        ids.add(stableCardUuid(rule.id(), levels[worse]));
                    }
                }
            }
        }
        return ids;
    }

    /** Convenience: build context + evaluate. */
    public List<CdsCard> evaluateForPatient(Patient patient, UUID hospitalId) {
        return evaluate(buildContext(patient, hospitalId));
    }

    /* =====================================================================
       Helpers — package-private so tests can verify in isolation.
       ===================================================================== */

    List<PatientVitalSign> loadRecentVitals(UUID patientId, UUID hospitalId) {
        LocalDateTime from = LocalDateTime.now().minus(VITALS_LOOKBACK);
        List<PatientVitalSign> all = new ArrayList<>();
        // Page until either the window is exhausted (last page returned a
        // partial batch) or VITALS_MAX_PAGES is reached. Single exit to
        // satisfy Sonar S135; an empty batch is a partial batch (size 0 <
        // VITALS_PAGE_SIZE) so it terminates the loop after a no-op addAll.
        int pageNumber = 0;
        boolean moreToFetch = true;
        while (moreToFetch && pageNumber < VITALS_MAX_PAGES) {
            Pageable page = PageRequest.of(pageNumber, VITALS_PAGE_SIZE);
            // Offline capture: a rule decides on sets whose time is known, never on an uncertain one.
            List<PatientVitalSign> batch = vitalSignRepository.findTimeKnownWithinRange(
                patientId, hospitalId, from, null, page);
            all.addAll(batch);
            moreToFetch = batch.size() == VITALS_PAGE_SIZE;
            pageNumber++;
        }
        return all;
    }

    List<PatientProblem> loadActiveProblems(UUID patientId, UUID hospitalId) {
        List<PatientProblem> all = hospitalId != null
            ? problemRepository.findByPatient_IdAndHospital_Id(patientId, hospitalId)
            : problemRepository.findByPatient_Id(patientId);
        return all.stream()
            .filter(p -> p.getStatus() == null || ACTIVE_PROBLEM_STATUSES.contains(p.getStatus()))
            .toList();
    }

    /**
     * QA D971: the due date of the current maternal history (latest version),
     * ultrasound-dated first, then the recorded date, then LMP + 280 days.
     */
    LocalDate loadEstimatedDueDate(UUID patientId, UUID hospitalId) {
        if (maternalHistoryRepository == null) return null;
        java.util.Optional<MaternalHistory> current = hospitalId != null
            ? maternalHistoryRepository.findFirstByPatient_IdAndHospital_IdInOrderByVersionNumberDescRecordedDateDesc(
                patientId, List.of(hospitalId))
            : maternalHistoryRepository.findCurrentByPatientId(patientId);
        LocalDate dueDate = current.map(BpaRuleEngine::dueDateOf).orElse(null);
        // A birth recorded since the pregnancy began ends it: a postpartum
        // reading is not "at N weeks of pregnancy" (review of #971).
        if (dueDate != null && deliveryRecordRepository != null && deliveryRecordRepository
                .existsByPatient_IdAndBirthDateTimeGreaterThanEqual(patientId,
                    dueDate.minusDays(PregnancyHypertensionProtocolRule.PREGNANCY_DAYS).atStartOfDay())) {
            return null;
        }
        return dueDate;
    }

    static LocalDate dueDateOf(MaternalHistory history) {
        return com.example.hms.service.vitals.SevereHypertension.dueDateOf(history);
    }

    /**
     * QA D1890: the blood pressures of this patient's postpartum observations in the vitals window,
     * at this hospital, most recent first. Only observations that recorded a pressure are read
     * (filtered in the query, so newer pressure-less ones cannot hide a severe one), and an
     * observation another one corrected is left out: the correction is the reading.
     */
    List<com.example.hms.service.vitals.SevereHypertension.Reading> loadPostpartumBloodPressures(
        UUID patientId, UUID hospitalId) {
        if (postpartumObservationRepository == null) return List.of();
        LocalDateTime from = LocalDateTime.now().minus(VITALS_LOOKBACK);
        return postpartumObservationRepository
            .findBloodPressuresSince(patientId, hospitalId, from, PageRequest.of(0, VITALS_PAGE_SIZE))
            .stream()
            .map(o -> new com.example.hms.service.vitals.SevereHypertension.Reading(
                o.getSystolicBpMmHg(), o.getDiastolicBpMmHg(), o.getObservationTime(),
                o.getDocumentedAt() != null ? o.getDocumentedAt() : o.getCreatedAt()))
            .toList();
    }

    List<Prescription> loadActivePrescriptions(UUID patientId, UUID hospitalId) {
        List<Prescription> all = hospitalId != null
            ? prescriptionRepository.findByPatient_IdAndHospital_Id(patientId, hospitalId)
            : prescriptionRepository.findByPatient_Id(patientId, Pageable.unpaged()).getContent();
        // QA R117-J-10: a treatment another hospital gave is treatment, where its record is shared.
        return java.util.stream.Stream.concat(all.stream(), ordersOfOtherHospitals(patientId, hospitalId).stream())
            // QA D1515: the one definition of an order in force; a draft antimalarial is not treatment.
            .filter(com.example.hms.cdshooks.rules.CdsRuleEngine::inForce)
            .toList();
    }

    /** The fills that put medicine in the patient's hands: a prepared fill not collected and a cancelled one did not. */
    private static final Set<com.example.hms.enums.DispenseStatus> HANDED_OVER = EnumSet.of(
        com.example.hms.enums.DispenseStatus.COMPLETED, com.example.hms.enums.DispenseStatus.PARTIAL);
    /** A refill request that released a fill: approved, and approved then dispensed. */
    private static final Set<com.example.hms.enums.RefillStatus> RELEASED = EnumSet.of(
        com.example.hms.enums.RefillStatus.APPROVED, com.example.hms.enums.RefillStatus.DISPENSED);

    /**
     * QA R117-J-10 (follow-up): what the pharmacy did with the orders still waiting for medicine, in one query for
     * all of them. Their status says "waiting" both for an order nothing was handed over for and for one partly
     * supplied or sent back by a refill; the rules tell them apart by this. An order that is not waiting has its
     * own dates and is not read.
     */
    java.util.Map<UUID, BpaRuleContext.OrderSupply> loadOrderSupply(List<Prescription> prescriptions) {
        List<UUID> waiting = prescriptions.stream()
            .filter(p -> p.getId() != null && p.getStatus() != null && p.getStatus().isAwaitingSupply())
            .map(Prescription::getId)
            .distinct()
            .toList();
        if (waiting.isEmpty()) {
            return java.util.Map.of();
        }
        List<Object[]> rows;
        try {
            rows = prescriptionRepository.findSupplyHistory(waiting, HANDED_OVER, RELEASED);
        } catch (RuntimeException ex) {
            if (failFast) {
                throw ex;
            }
            // Review: one failed read must not silence every other advisory of the chart. With no supply history
            // an order still waiting reads as not supplied, so the malaria advisory leans to firing. Nothing of
            // the patient or of the orders is logged: the exception's type only.
            logger.error("BPA read of the supply history threw {}", ex.getClass().getSimpleName());
            return java.util.Map.of();
        }
        java.util.Map<UUID, BpaRuleContext.OrderSupply> supply = new java.util.HashMap<>();
        if (rows != null) {
            for (Object[] row : rows) {
                LocalDateTime dispensed = (LocalDateTime) row[1];
                LocalDateTime released = (LocalDateTime) row[2];
                if (dispensed != null || released != null) {
                    supply.put((UUID) row[0], new BpaRuleContext.OrderSupply(dispensed, released));
                }
            }
        }
        return supply;
    }

    /** A failed read leaves the advisory standing: the chart still loads (QA D1121). */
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
            logger.error("BPA read of the other hospitals' orders threw {}: {}",
                ex.getClass().getSimpleName(), ex.getMessage(), ex);
            return List.of();
        }
    }
}
