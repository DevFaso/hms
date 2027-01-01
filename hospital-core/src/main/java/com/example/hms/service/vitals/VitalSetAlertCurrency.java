package com.example.hms.service.vitals;

import com.example.hms.enums.NewbornAlertSeverity;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.service.maternity.NewbornAlertRules;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * QA D4103 (r81): whether an urgent alert raised from a vital set still stands, read from the patient's later vital
 * sets at the same hospital. Before, only an adult's HIGH NEWS2 had such a rule: a newborn's danger sign recorded on
 * a vital set, an adult's urgent hypertension and a maternal early warning were escalated to « non résolue » after a
 * later normal reading was on the chart.
 *
 * <p>No number lives here. Each rule asks the rule that raised the alert to judge the later reading:
 * {@link NewbornAlertRules}, {@link SevereHypertension#isAdultSevere} and {@link MaternalEarlyWarning}.
 *
 * <p>The decision is the one an adult's NEWS2 has (QA D3862, review of #1339): it reads recorded times only, never
 * the order rows arrived in, and fails safe.
 * <ul>
 *   <li>Only a later reading that re-measured every value the alert rests on, and that the rule no longer judges
 *       urgent, can close the alert (QA D658: a reading that left a value out says nothing).</li>
 *   <li>It closes the alert only when it is strictly later than the alert and than every urgent reading since,
 *       complete or not. A tie goes to the urgent reading.</li>
 *   <li>A source that cannot be read keeps the alert standing.</li>
 * </ul>
 *
 * <p>PROVISIONAL, part of the rule set URGENT_ALERT_ESCALATION (version 2026-11-28.1): pending the médecin-chef's
 * sign-off like the ladder itself.
 */
@Component
@RequiredArgsConstructor
@ProvisionalRule(ClinicalRuleSetKey.URGENT_ALERT_ESCALATION)
public class VitalSetAlertCurrency {

    /** The newborn finding types a vital set measures ({@code NewbornAlertType} names). */
    private static final String THERMOREGULATION = "THERMOREGULATION";
    private static final String CARDIOVASCULAR = "CARDIOVASCULAR";
    private static final String RESPIRATORY = "RESPIRATORY";
    private static final String OXYGENATION = "OXYGENATION";
    private static final String GLUCOSE = "GLUCOSE";

    /** The later sets read for one alert: far more than a day of quarter-hourly rounds. */
    private static final int LATER_SETS = 200;

    private final PatientVitalSignRepository vitalSignRepository;

    /** The maternal score's rules (setter-injected; absent or switched off, a maternal warning stands). */
    private MaternalEarlyWarningRules maternalRules;

    @Autowired(required = false)
    void setMaternalRules(MaternalEarlyWarningRules maternalRules) {
        this.maternalRules = maternalRules;
    }

    /**
     * A newborn's URGENT finding of {@code alertType} (a {@code NewbornAlertType} name) on the vital set
     * {@code sourceId}: closed by a later set of the baby that re-measured the value of that type and on which the
     * newborn rules raise no URGENT finding of the type. A set recorded once the baby is past the neonatal period
     * is not judged by those rules and says nothing.
     */
    public boolean newbornFindingResolved(UUID sourceId, UUID patientId, UUID hospitalId, String alertType) {
        Optional<PatientVitalSign> source = source(sourceId);
        if (source.isEmpty() || alertType == null || source.get().getPatient() == null) {
            return false;
        }
        LocalDate dateOfBirth = source.get().getPatient().getDateOfBirth();
        if (newbornValues(alertType, source.get()).stream().allMatch(Objects::isNull)) {
            return false;
        }
        return closedBy(source.get().getRecordedAt(), since(source.get(), patientId, hospitalId),
            reading -> urgentNewbornFinding(reading, dateOfBirth, alertType),
            reading -> VitalSignJudgement.isNewborn(dateOfBirth, reading.getRecordedAt())
                && newbornValues(alertType, reading).stream().noneMatch(Objects::isNull));
    }

    /** The newborn finding types a vital set measures (an Apgar or a danger sign it does not). */
    private static final java.util.Set<String> VITAL_SET_NEWBORN_TYPES =
        java.util.Set.of(THERMOREGULATION, CARDIOVASCULAR, RESPIRATORY, OXYGENATION, GLUCOSE);

    /**
     * QA D4910 (r82): a newborn ASSESSMENT's URGENT finding of {@code alertType}, assessed at {@code assessedAt} on
     * the baby's own chart, closed by a later complete vital set of the baby, as the same finding on a vital set is:
     * a set that re-measured the value of that type, on which the newborn rules raise no URGENT finding of the type,
     * strictly later than the assessment and than every urgent set since. A 35,6 °C assessment then a 36,8 °C set
     * went to « non résolue » while the vital-set alerts of the same minute closed.
     *
     * <p>Only the baby's own chart counts: a set is read only while its patient is a newborn, so an assessment
     * recorded on the mother's chart is never closed by her own readings. A type a vital set does not measure (an
     * Apgar, a danger sign) never closes here.
     */
    public boolean newbornAssessmentFindingResolved(com.example.hms.model.Patient baby, UUID hospitalId,
                                                    LocalDateTime assessedAt, String alertType) {
        if (baby == null || baby.getId() == null || hospitalId == null || assessedAt == null
                || !VITAL_SET_NEWBORN_TYPES.contains(alertType)) {
            return false;
        }
        LocalDate dateOfBirth = baby.getDateOfBirth();
        if (!VitalSignJudgement.isNewborn(dateOfBirth, assessedAt)) {
            return false;
        }
        List<PatientVitalSign> since = vitalSignRepository.findWithinRange(baby.getId(), hospitalId, assessedAt, null,
                PageRequest.of(0, LATER_SETS))
            .stream()
            .filter(later -> later.getRecordedAt() != null && !later.getRecordedAt().isBefore(assessedAt))
            .toList();
        return closedBy(assessedAt, since,
            reading -> urgentNewbornFinding(reading, dateOfBirth, alertType),
            reading -> VitalSignJudgement.isNewborn(dateOfBirth, reading.getRecordedAt())
                && newbornValues(alertType, reading).stream().noneMatch(Objects::isNull));
    }

    /**
     * An adult's urgent hypertension on the vital set {@code sourceId}: closed by a later set that measured both
     * pressures below the adult severe range. A later pressure still in that range keeps it, with or without a
     * ticked sign: the sign is a checkbox, and an unticked box cannot be told from a sign nobody looked for.
     */
    public boolean urgentHypertensionResolved(UUID sourceId, UUID patientId, UUID hospitalId) {
        Optional<PatientVitalSign> source = source(sourceId);
        if (source.isEmpty()) {
            return false;
        }
        return closedBy(source.get().getRecordedAt(), since(source.get(), patientId, hospitalId),
            reading -> SevereHypertension.isAdultSevere(reading.getSystolicBpMmHg(), reading.getDiastolicBpMmHg()),
            reading -> reading.getSystolicBpMmHg() != null && reading.getDiastolicBpMmHg() != null);
    }

    /**
     * A maternal early warning (medium, high or a RED add-on alert) on the vital set {@code sourceId}: closed by a
     * later set with a complete score that asks for no urgent alert. The pulse is scored on both of the score's
     * tables (before and after 48 h from the birth), and the stricter answer is kept, so nothing here depends on
     * reading the obstetric record again. A warning a ticked concern raised stands until somebody acknowledges it:
     * an unticked concern on a later set cannot be told from a concern nobody asked about.
     */
    public boolean maternalWarningResolved(UUID sourceId, UUID patientId, UUID hospitalId) {
        Optional<PatientVitalSign> source = source(sourceId);
        if (source.isEmpty() || maternalRules == null || !maternalRules.isEnabled()
                || !MaternalEarlyWarning.concernsOf(source.get()).isEmpty()) {
            return false;
        }
        return closedBy(source.get().getRecordedAt(), since(source.get(), patientId, hospitalId),
            this::maternalUrgent, this::maternalComplete);
    }

    /**
     * QA D4900 (r82): whether the vital set {@code laterId} is worse than the set {@code earlierId} an open alert of
     * {@code sourceType} rests on. Such a reading files no second alert (one alert per patient and type while it is
     * open): the open one must then show the new value and tell the people who hold it.
     * <ul>
     *   <li>An adult NEWS2: a higher total.</li>
     *   <li>An adult urgent hypertension: a pressure further above the adult severe range (the larger of the
     *       systolic and diastolic excesses).</li>
     *   <li>A newborn finding of {@code alertType}: a value further outside the newborn rules' range for that type,
     *       or on its other side (a cold baby now hot). A lower SpO₂ or glucose is always worse.</li>
     * </ul>
     * Only a set recorded at or after the earlier one, and that measured the value, can be worse. A set that cannot
     * be read is never worse: nothing is changed on missing data.
     */
    public boolean worse(String sourceType, String alertType, UUID earlierId, UUID laterId) {
        if (sourceType == null || Objects.equals(earlierId, laterId)) {
            return false;
        }
        Optional<PatientVitalSign> earlier = source(earlierId);
        Optional<PatientVitalSign> later = source(laterId);
        if (earlier.isEmpty() || later.isEmpty()
                || later.get().getRecordedAt().isBefore(earlier.get().getRecordedAt())) {
            return false;
        }
        return switch (sourceType) {
            case com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_NEWS2 ->
                com.example.hms.utility.NewsScoreCalculator.score(later.get()).total()
                    > com.example.hms.utility.NewsScoreCalculator.score(earlier.get()).total();
            case com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_URGENT_HYPERTENSION ->
                pressureExcess(later.get()) > pressureExcess(earlier.get());
            case com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_NEWBORN_VITAL_SIGN ->
                newbornWorse(alertType, earlier.get(), later.get());
            default -> false;
        };
    }

    /** How far a pressure is above the adult severe range; {@code Integer.MIN_VALUE} when one is not measured. */
    static int pressureExcess(PatientVitalSign reading) {
        if (reading.getSystolicBpMmHg() == null || reading.getDiastolicBpMmHg() == null) {
            return Integer.MIN_VALUE;
        }
        return Math.max(reading.getSystolicBpMmHg() - SevereHypertension.ADULT_SYSTOLIC,
            reading.getDiastolicBpMmHg() - SevereHypertension.ADULT_DIASTOLIC);
    }

    /**
     * A newborn value of {@code alertType} as its distance outside the rules' urgent range, signed by its side (below
     * negative, above positive); null when not measured or for a type with no value.
     */
    static Double newbornDeviation(String alertType, PatientVitalSign reading) {
        if (alertType == null) {
            return null;
        }
        return switch (alertType) {
            case THERMOREGULATION -> outside(reading.getTemperatureCelsius(),
                NewbornAlertRules.NICE_INFECTION_TEMPERATURE_LOW, NewbornAlertRules.WHO_DANGER_TEMPERATURE_ABOVE);
            case CARDIOVASCULAR -> outside(asDouble(reading.getHeartRateBpm()),
                NewbornAlertRules.CONCERN_HEART_RATE_LOW, NewbornAlertRules.CONCERN_HEART_RATE_HIGH);
            case RESPIRATORY -> outside(asDouble(reading.getRespiratoryRateBpm()),
                NewbornAlertRules.RESPIRATORY_LOW, NewbornAlertRules.CONCERN_RESPIRATORY_HIGH);
            case OXYGENATION -> below(reading.getSpo2Percent(), NewbornAlertRules.CONCERN_SPO2);
            case GLUCOSE -> below(reading.getBloodGlucoseMgDl(), NewbornAlertRules.GLUCOSE_FIRST_PERIOD_MG_DL);
            default -> null;
        };
    }

    private static Double asDouble(Integer value) {
        return value == null ? null : value.doubleValue();
    }

    private static Double below(Integer value, int floor) {
        return value == null ? null : (double) Math.min(0, value - floor);
    }

    private static Double outside(Double value, double low, double high) {
        if (value == null) {
            return null;
        }
        if (value < low) {
            return value - low;
        }
        return value > high ? value - high : 0.0;
    }

    static boolean newbornWorse(String alertType, PatientVitalSign earlier, PatientVitalSign later) {
        Double before = newbornDeviation(alertType, earlier);
        Double after = newbornDeviation(alertType, later);
        if (before == null || after == null || Double.compare(after, 0.0) == 0) {
            return false;
        }
        boolean otherSide = Double.compare(before, 0.0) != 0 && (before < 0) != (after < 0);
        return otherSide || Math.abs(after) > Math.abs(before);
    }

    private boolean maternalUrgent(PatientVitalSign reading) {
        return MaternalEarlyWarningService.alertTypeOf(MaternalEarlyWarning.score(maternalRules, reading, false)) != null
            || MaternalEarlyWarningService.alertTypeOf(MaternalEarlyWarning.score(maternalRules, reading, true)) != null;
    }

    private boolean maternalComplete(PatientVitalSign reading) {
        return MaternalEarlyWarning.score(maternalRules, reading, false).complete()
            && MaternalEarlyWarning.score(maternalRules, reading, true).complete();
    }

    /**
     * Offline capture: the set an open alert rests on was received late (or with an uncertain time) and the
     * set of this reading was not. Read from the two sets themselves ({@link News2EscalationService#receivedLate}),
     * never from the wording an alert stores: each kind of alert has its own. A set that cannot be read gives
     * false: nothing is changed on missing data.
     */
    public boolean currentAfterLate(UUID openAlertSetId, UUID readingSetId) {
        if (Objects.equals(openAlertSetId, readingSetId)) {
            return false;
        }
        Optional<PatientVitalSign> earlier = source(openAlertSetId);
        Optional<PatientVitalSign> reading = source(readingSetId);
        return earlier.isPresent() && reading.isPresent()
            && News2EscalationService.receivedLate(earlier.get())
            && !News2EscalationService.receivedLate(reading.get());
    }

    private Optional<PatientVitalSign> source(UUID sourceId) {
        return sourceId == null ? Optional.empty()
            : vitalSignRepository.findById(sourceId).filter(vital -> vital.getRecordedAt() != null);
    }

    /** The patient's sets at the hospital recorded at or after the source, the source itself left out. */
    private List<PatientVitalSign> since(PatientVitalSign source, UUID patientId, UUID hospitalId) {
        return vitalSignRepository.findWithinRange(patientId, hospitalId, source.getRecordedAt(), null,
                PageRequest.of(0, LATER_SETS))
            .stream()
            .filter(later -> !Objects.equals(later.getId(), source.getId()))
            .filter(later -> later.getRecordedAt() != null && !later.getRecordedAt().isBefore(source.getRecordedAt()))
            .toList();
    }

    /**
     * Whether a reading that {@code remeasured} the alert's values and is not {@code urgent} is strictly later than
     * the alert and than every urgent reading in {@code since}. Order-free: only recorded times are compared.
     */
    static boolean closedBy(LocalDateTime alertAt, List<PatientVitalSign> since, Predicate<PatientVitalSign> urgent,
                            Predicate<PatientVitalSign> remeasured) {
        LocalDateTime latestUrgent = alertAt;
        LocalDateTime latestClear = null;
        for (PatientVitalSign reading : since) {
            LocalDateTime at = reading.getRecordedAt();
            if (urgent.test(reading)) {
                latestUrgent = at.isAfter(latestUrgent) ? at : latestUrgent;
            } else if (!reading.isTimeUncertain() && remeasured.test(reading)
                && (latestClear == null || at.isAfter(latestClear))) {
                // A set whose time is uncertain never closes an alert: it may be older than it says.
                latestClear = at;
            }
        }
        return latestClear != null && latestClear.isAfter(latestUrgent);
    }

    /** Whether the newborn rules raise an URGENT finding of {@code alertType} on the reading. */
    static boolean urgentNewbornFinding(PatientVitalSign reading, LocalDate dateOfBirth, String alertType) {
        NewbornAlertRules.Reading judged = new NewbornAlertRules.Reading(reading.getTemperatureCelsius(),
            reading.getHeartRateBpm(), reading.getRespiratoryRateBpm(), reading.getSpo2Percent(),
            reading.getBloodGlucoseMgDl(), null, reading.getSystolicBpMmHg(), reading.getDiastolicBpMmHg(),
            NewbornAlertRules.hoursSinceBirth(null, dateOfBirth, reading.getRecordedAt()), false, false);
        return NewbornAlertRules.evaluate(judged).stream()
            .anyMatch(finding -> finding.severity() == NewbornAlertSeverity.URGENT
                && finding.type() != null && finding.type().name().equals(alertType));
    }

    /** The value the newborn rules read for each URGENT finding type of a vital set; none for any other type. */
    static List<Object> newbornValues(String alertType, PatientVitalSign reading) {
        return switch (alertType) {
            case THERMOREGULATION -> Arrays.asList(reading.getTemperatureCelsius());
            case CARDIOVASCULAR -> Arrays.asList(reading.getHeartRateBpm());
            case RESPIRATORY -> Arrays.asList(reading.getRespiratoryRateBpm());
            case OXYGENATION -> Arrays.asList(reading.getSpo2Percent());
            case GLUCOSE -> Arrays.asList(reading.getBloodGlucoseMgDl());
            default -> Arrays.asList((Object) null);
        };
    }
}
