package com.example.hms.service.maternity;

import com.example.hms.model.labor.DeliveryRecord;
import com.example.hms.model.labor.LaborPartographEntry;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.utility.ElapsedTime;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * QA D1427: the arguments of each labour alert's sentence, read back from the
 * row that raised it. Partograph entries and delivery records are never edited,
 * so these are the values the sentence was written with, for a row stored
 * before this class as well. {@code LaborServiceImplTest} compares the rendering
 * with the text the service stores; {@code StoredAlertReaderLanguageGuardTest} holds
 * every code of the bundle to having its arguments here.
 */
public final class LaborAlertArgs {

    public static final int FHR_BRADYCARDIA_BPM = 110;
    public static final int FHR_TACHYCARDIA_BPM = 160;
    public static final int ACTIVE_PHASE_DILATION_CM = 4;
    public static final int FULL_DILATION_CM = 10;
    /**
     * QA R101-03: the longest second stage (from full dilatation, birth not yet occurred) before the alert.
     * Source: WHO Labour Care Guide, user's manual (2020), second stage: alert when it has lasted 3 h in a
     * nulliparous woman, 2 h in a multiparous woman (https://www.who.int/publications/i/item/9789240017566);
     * WHO recommendations on intrapartum care for a positive childbirth experience (2018), recommendation 33:
     * birth is usually completed within 3 h in first labours and 2 h in subsequent labours. Parity not
     * recorded: the stricter 2 h.
     */
    public static final double SECOND_STAGE_LIMIT_HOURS_NULLIPARA = 3.0;
    public static final double SECOND_STAGE_LIMIT_HOURS_MULTIPARA = 2.0;
    /** What every second-stage code starts with: one alert of the family is enough on an observation. */
    public static final String SECOND_STAGE_CODE_PREFIX = "labor-second-stage-";
    public static final String SECOND_STAGE_NULLIPARA = "labor-second-stage-nullipara";
    public static final String SECOND_STAGE_MULTIPARA = "labor-second-stage-multipara";
    public static final String SECOND_STAGE_PARITY_UNKNOWN = "labor-second-stage-parity-unknown";
    private static final double MINUTES_PER_HOUR = 60.0;
    /** Shown for a pressure of the pair that was not measured. */
    private static final String NOT_MEASURED = "—";

    private LaborAlertArgs() {
    }

    /**
     * WHO alert line: hours behind 1 cm/h from the active-phase anchor at 4 cm. The alert line reaches
     * this dilation {@code dilation - 4} hours after the anchor, so the lag is the time elapsed past that
     * point. QA R97-33: it is measured in time and never capped at full dilation; capping the expected
     * dilation at 10 cm kept a labour stalled at 7 to 9 cm under the action line however long it lasted.
     *
     * <p>At full dilation the cervix has nothing left to gain: the first stage is over and the alert line no
     * longer judges it, so the clock of the second stage never raises a slow-dilation alert (the lag is then
     * never positive, as before).
     */
    public static double lagHours(LocalDateTime anchor, LocalDateTime observationTime, int dilation) {
        double hours = ElapsedTime.minutesBetween(anchor, observationTime) / MINUTES_PER_HOUR;
        double lag = hours - (Math.min(dilation, FULL_DILATION_CM) - ACTIVE_PHASE_DILATION_CM);
        return dilation >= FULL_DILATION_CM ? Math.min(0.0, lag) : lag;
    }

    /**
     * QA R101-03: the code of the second-stage alert for this parity (births before this labour, the episode's
     * {@code para}). The code carries the parity the limit was read for, so the sentence is re-read the same
     * way if the count is corrected later.
     */
    public static String secondStageCode(Integer para) {
        if (para == null) {
            return SECOND_STAGE_PARITY_UNKNOWN;
        }
        return para <= 0 ? SECOND_STAGE_NULLIPARA : SECOND_STAGE_MULTIPARA;
    }

    /** The WHO limit, in hours, a second-stage alert code was raised against. */
    public static double secondStageLimitHours(String code) {
        return SECOND_STAGE_NULLIPARA.equals(code)
            ? SECOND_STAGE_LIMIT_HOURS_NULLIPARA : SECOND_STAGE_LIMIT_HOURS_MULTIPARA;
    }

    /** Hours from the first observation of full dilatation to this observation; negative when it precedes it. */
    public static double secondStageHours(LocalDateTime fullDilationAt, LocalDateTime observationTime) {
        return ElapsedTime.minutesBetween(fullDilationAt, observationTime) / MINUTES_PER_HOUR;
    }

    /**
     * QA R101-03: the second-stage alert this observation raises, or empty. {@code fullDilationAt} is the
     * first observation of 10 cm in the labour; the limit is reached at exactly 2 h (3 h for a first birth).
     * Review of #1671: once 10 cm is charted the clock runs for every later observation, whatever dilatation
     * it records: a later lower reading (an oedematous lip, a different examiner) neither resets nor
     * silences it. A 10 cm charted in error is not corrected by charting a lower value after it.
     */
    public static Optional<String> prolongedSecondStage(Integer para, LocalDateTime fullDilationAt,
                                                        LocalDateTime observationTime) {
        if (fullDilationAt == null || observationTime == null) {
            return Optional.empty();
        }
        String code = secondStageCode(para);
        return secondStageHours(fullDilationAt, observationTime) >= secondStageLimitHours(code)
            ? Optional.of(code) : Optional.empty();
    }

    /** A systolic or a diastolic alone is a real reading: the other one reads as a dash, never "null". */
    public static Object[] bloodPressure(Integer systolic, Integer diastolic) {
        return new Object[]{systolic == null ? NOT_MEASURED : systolic, diastolic == null ? NOT_MEASURED : diastolic};
    }

    /** The arguments of a partograph alert, or empty when the code or a value is unknown. */
    public static Optional<List<Object>> ofEntry(String code, LaborPartographEntry entry, LocalDateTime activePhaseStartAt) {
        return ofEntry(code, entry, activePhaseStartAt, null);
    }

    /**
     * {@link #ofEntry(String, LaborPartographEntry, LocalDateTime)} with the first observation of full
     * dilatation in the episode, which a second-stage alert counts its hours from (QA R101-03).
     */
    public static Optional<List<Object>> ofEntry(String code, LaborPartographEntry entry, LocalDateTime activePhaseStartAt,
                                                 LocalDateTime fullDilationAt) {
        if (code == null) {
            return Optional.empty();
        }
        return switch (code) {
            case SECOND_STAGE_NULLIPARA, SECOND_STAGE_MULTIPARA, SECOND_STAGE_PARITY_UNKNOWN ->
                fullDilationAt == null || entry.getObservationTime() == null ? Optional.empty()
                    : known(secondStageHours(fullDilationAt, entry.getObservationTime()), secondStageLimitHours(code));
            case "labor-fetal-bradycardia" -> known(entry.getFetalHeartRateBpm(), FHR_BRADYCARDIA_BPM);
            case "labor-fetal-tachycardia" -> known(entry.getFetalHeartRateBpm(), FHR_TACHYCARDIA_BPM);
            case "labor-liquor" -> entry.getLiquorColour() == null ? Optional.empty()
                : known(NotificationLocalizer.key("labor.liquor." + entry.getLiquorColour().name()));
            case "labor-check-dilation" -> known(entry.getCervicalDilationCm());
            case "labor-action-line", "labor-alert-line" -> progress(entry, activePhaseStartAt);
            case "labor-maternal-fever", "labor-maternal-hypothermia" -> known(entry.getTemperatureCelsius());
            case "labor-maternal-tachycardia", "labor-maternal-bradycardia" -> known(entry.getPulseBpm());
            case "labor-maternal-hypotension" -> known(entry.getSystolicBpMmHg());
            case "labor-maternal-shock", "labor-maternal-severe-shock" ->
                known(entry.getPulseBpm(), entry.getSystolicBpMmHg());
            case "labor-severe-hypertension", "labor-hypertension" ->
                known(bloodPressure(entry.getSystolicBpMmHg(), entry.getDiastolicBpMmHg()));
            default -> Optional.empty();
        };
    }

    /** The arguments of a delivery alert, or empty when the code or a value is unknown. */
    public static Optional<List<Object>> ofDelivery(String code, DeliveryRecord delivery) {
        if (code == null) {
            return Optional.empty();
        }
        return switch (code) {
            case "labor-preterm" -> known(delivery.getGestationalAgeWeeksAtBirth());
            case "labor-weight-implausible" ->
                known(delivery.getBirthWeightGrams(), delivery.getGestationalAgeWeeksAtBirth());
            case "labor-pph" -> known(delivery.getEstimatedBloodLossMl());
            case "labor-apgar-critical", "labor-apgar-low" -> known(delivery.getApgarFiveMinute());
            case "labor-retained-placenta", "labor-stillbirth", "labor-outcome-conflict" -> Optional.of(List.of());
            default -> Optional.empty();
        };
    }

    private static Optional<List<Object>> progress(LaborPartographEntry entry, LocalDateTime anchor) {
        Integer dilation = entry.getCervicalDilationCm();
        if (dilation == null || anchor == null || entry.getObservationTime() == null) {
            return Optional.empty();
        }
        return Optional.of(List.of(dilation, lagHours(anchor, entry.getObservationTime(), dilation)));
    }

    private static Optional<List<Object>> known(Object... values) {
        return Arrays.stream(values).anyMatch(Objects::isNull) ? Optional.empty() : Optional.of(Arrays.asList(values));
    }
}
