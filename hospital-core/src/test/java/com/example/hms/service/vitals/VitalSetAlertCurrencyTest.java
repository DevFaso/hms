package com.example.hms.service.vitals;

import com.example.hms.model.Patient;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.repository.PatientVitalSignRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA D4103 (r81): when an urgent alert raised from a vital set stops being escalated. A later reading that
 * re-measured the alert's values and that the raising rule no longer judges urgent closes it; a reading that left
 * a value out says nothing; a later urgent reading keeps it. The thresholds are the raising rules' own.
 */
class VitalSetAlertCurrencyTest {

    private static final UUID HOSPITAL = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 27, 5, 31);

    private final PatientVitalSignRepository vitals = mock(PatientVitalSignRepository.class);
    private final List<PatientVitalSign> later = new ArrayList<>();
    private final Patient baby = new Patient();
    private VitalSetAlertCurrency currency;

    @BeforeEach
    void setUp() {
        currency = new VitalSetAlertCurrency(vitals);
        currency.setMaternalRules(new MaternalEarlyWarningRules());
        baby.setDateOfBirth(T0.toLocalDate());
    }

    private PatientVitalSign source(PatientVitalSign.PatientVitalSignBuilder builder) {
        PatientVitalSign source = set(T0, builder);
        when(vitals.findById(source.getId())).thenReturn(Optional.of(source));
        // The repository answers newest first, the source included (from = its own time).
        when(vitals.findWithinRange(eq(PATIENT), eq(HOSPITAL), eq(T0), any(), any())).thenAnswer(call -> {
            List<PatientVitalSign> all = new ArrayList<>(later);
            all.add(source);
            all.sort(Comparator.comparing(PatientVitalSign::getRecordedAt).reversed());
            return all;
        });
        return source;
    }

    private PatientVitalSign set(LocalDateTime at, PatientVitalSign.PatientVitalSignBuilder builder) {
        PatientVitalSign vital = builder.recordedAt(at).patient(baby).build();
        vital.setId(UUID.randomUUID());
        return vital;
    }

    /** The r81 newborn set: 35,4 °C, 185 bpm, 70/min, 89 %: four URGENT findings. */
    private static PatientVitalSign.PatientVitalSignBuilder newbornDanger() {
        return PatientVitalSign.builder().temperatureCelsius(35.4).heartRateBpm(185).respiratoryRateBpm(70)
            .spo2Percent(89);
    }

    /** The r81 normal set: 36,8 °C, 140 bpm, 44/min, 97 %. */
    private static PatientVitalSign.PatientVitalSignBuilder newbornNormal() {
        return PatientVitalSign.builder().temperatureCelsius(36.8).heartRateBpm(140).respiratoryRateBpm(44)
            .spo2Percent(97);
    }

    @Test
    void aLaterNormalNewbornSetClosesEachOfTheFourFindings() {
        PatientVitalSign source = source(newbornDanger());
        later.add(set(T0.plusMinutes(2), newbornNormal()));

        for (String type : List.of("THERMOREGULATION", "CARDIOVASCULAR", "RESPIRATORY", "OXYGENATION")) {
            assertThat(currency.newbornFindingResolved(source.getId(), PATIENT, HOSPITAL, type)).as(type).isTrue();
        }
    }

    @Test
    void aLaterNormalSetWhoseTimeIsUncertainClosesNothing() {
        PatientVitalSign source = source(newbornDanger());
        PatientVitalSign uncertain = set(T0.plusMinutes(2), newbornNormal());
        uncertain.setTimeUncertain(true);
        later.add(uncertain);

        for (String type : List.of("THERMOREGULATION", "CARDIOVASCULAR", "RESPIRATORY", "OXYGENATION")) {
            assertThat(currency.newbornFindingResolved(source.getId(), PATIENT, HOSPITAL, type)).as(type).isFalse();
        }
    }

    @Test
    void aNewbornFindingStandsWithNoLaterSet() {
        PatientVitalSign source = source(newbornDanger());

        assertThat(currency.newbornFindingResolved(source.getId(), PATIENT, HOSPITAL, "OXYGENATION")).isFalse();
    }

    @Test
    void aLaterSetThatDidNotMeasureTheValueSaysNothing() {
        PatientVitalSign source = source(newbornDanger());
        // A temperature alone: the saturation was not measured again.
        later.add(set(T0.plusMinutes(2), PatientVitalSign.builder().temperatureCelsius(36.8)));

        assertThat(currency.newbornFindingResolved(source.getId(), PATIENT, HOSPITAL, "OXYGENATION")).isFalse();
        assertThat(currency.newbornFindingResolved(source.getId(), PATIENT, HOSPITAL, "THERMOREGULATION")).isTrue();
    }

    @Test
    void aNewbornFindingStandsWhenANewerSetIsUrgentAgain() {
        PatientVitalSign source = source(newbornDanger());
        later.add(set(T0.plusMinutes(2), newbornNormal()));
        later.add(set(T0.plusMinutes(10), PatientVitalSign.builder().spo2Percent(86)));

        assertThat(currency.newbornFindingResolved(source.getId(), PATIENT, HOSPITAL, "OXYGENATION")).isFalse();
    }

    @Test
    void aNormalSetAtTheSameRecordedTimeAsAnUrgentOneDoesNotClose() {
        PatientVitalSign source = source(newbornDanger());
        later.add(set(T0.plusMinutes(5), newbornNormal()));
        later.add(set(T0.plusMinutes(5), PatientVitalSign.builder().spo2Percent(86)));

        assertThat(currency.newbornFindingResolved(source.getId(), PATIENT, HOSPITAL, "OXYGENATION")).isFalse();
    }

    @Test
    void aSourceThatCannotBeReadKeepsTheAlert() {
        assertThat(currency.newbornFindingResolved(UUID.randomUUID(), PATIENT, HOSPITAL, "OXYGENATION")).isFalse();
        assertThat(currency.urgentHypertensionResolved(UUID.randomUUID(), PATIENT, HOSPITAL)).isFalse();
        assertThat(currency.maternalWarningResolved(UUID.randomUUID(), PATIENT, HOSPITAL)).isFalse();
    }

    @Test
    void aLaterPressureBelowTheAdultSevereRangeClosesUrgentHypertension() {
        // r81: 192/124 with a sign of organ damage, then 132/84.
        PatientVitalSign source = source(PatientVitalSign.builder().systolicBpMmHg(192).diastolicBpMmHg(124));
        later.add(set(T0.plusMinutes(49), PatientVitalSign.builder().systolicBpMmHg(132).diastolicBpMmHg(84)));

        assertThat(currency.urgentHypertensionResolved(source.getId(), PATIENT, HOSPITAL)).isTrue();
    }

    @Test
    void urgentHypertensionStandsAtTheThresholdAndWithoutBothPressures() {
        PatientVitalSign source = source(PatientVitalSign.builder().systolicBpMmHg(192).diastolicBpMmHg(124));
        // The systolic alone, however low, did not re-measure the diastolic.
        later.add(set(T0.plusMinutes(10), PatientVitalSign.builder().systolicBpMmHg(130)));
        assertThat(currency.urgentHypertensionResolved(source.getId(), PATIENT, HOSPITAL)).isFalse();

        // 180 systolic is still in the adult severe range (the rule is inclusive).
        later.add(set(T0.plusMinutes(20), PatientVitalSign.builder()
            .systolicBpMmHg(SevereHypertension.ADULT_SYSTOLIC).diastolicBpMmHg(90)));
        assertThat(currency.urgentHypertensionResolved(source.getId(), PATIENT, HOSPITAL)).isFalse();

        later.add(set(T0.plusMinutes(30), PatientVitalSign.builder()
            .systolicBpMmHg(SevereHypertension.ADULT_SYSTOLIC - 1).diastolicBpMmHg(SevereHypertension.ADULT_DIASTOLIC - 1)));
        assertThat(currency.urgentHypertensionResolved(source.getId(), PATIENT, HOSPITAL)).isTrue();
    }

    /** A maternal score of 6 (medium): respiratory rate 25, SpO2 92 %, 39,0 °C. */
    private static PatientVitalSign.PatientVitalSignBuilder maternalMedium() {
        return PatientVitalSign.builder().respiratoryRateBpm(25).spo2Percent(92).temperatureCelsius(39.0)
            .heartRateBpm(80).systolicBpMmHg(118).diastolicBpMmHg(74);
    }

    private static PatientVitalSign.PatientVitalSignBuilder maternalNormal() {
        return PatientVitalSign.builder().respiratoryRateBpm(16).spo2Percent(98).temperatureCelsius(36.8)
            .heartRateBpm(80).systolicBpMmHg(118).diastolicBpMmHg(74);
    }

    @Test
    void aLaterCompleteLowMaternalScoreClosesTheWarning() {
        PatientVitalSign source = source(maternalMedium());
        assertThat(MaternalEarlyWarningService.alertTypeOf(
            MaternalEarlyWarning.score(new MaternalEarlyWarningRules(), source, false))).isNotNull();
        later.add(set(T0.plusMinutes(20), maternalNormal()));

        assertThat(currency.maternalWarningResolved(source.getId(), PATIENT, HOSPITAL)).isTrue();
    }

    @Test
    void anIncompleteMaternalSetSaysNothingAndALaterWarningKeepsIt() {
        PatientVitalSign source = source(maternalMedium());
        later.add(set(T0.plusMinutes(10), PatientVitalSign.builder().heartRateBpm(80)));
        assertThat(currency.maternalWarningResolved(source.getId(), PATIENT, HOSPITAL)).isFalse();

        later.add(set(T0.plusMinutes(20), maternalNormal()));
        later.add(set(T0.plusMinutes(30), maternalMedium()));
        assertThat(currency.maternalWarningResolved(source.getId(), PATIENT, HOSPITAL)).isFalse();
    }

    @Test
    void aMaternalWarningStandsWhenTheScoreIsSwitchedOff() {
        PatientVitalSign source = source(maternalMedium());
        later.add(set(T0.plusMinutes(20), maternalNormal()));
        currency.setMaternalRules(null);

        assertThat(currency.maternalWarningResolved(source.getId(), PATIENT, HOSPITAL)).isFalse();
    }

    @Test
    void d4910_aLaterNormalNewbornSetClosesTheAssessmentsFindingsOfTheSameVitals() {
        // QA D4910 (r82): the assessment (35,6 °C, 190, 72, 88 %) went to « non résolue » after a normal set.
        baby.setId(PATIENT);
        when(vitals.findWithinRange(eq(PATIENT), eq(HOSPITAL), eq(T0), any(), any())).thenAnswer(call -> later);
        for (String type : List.of("THERMOREGULATION", "CARDIOVASCULAR", "RESPIRATORY", "OXYGENATION")) {
            assertThat(currency.newbornAssessmentFindingResolved(baby, HOSPITAL, T0, type)).as("no set yet").isFalse();
        }
        later.add(set(T0.plusMinutes(5), newbornNormal()));
        for (String type : List.of("THERMOREGULATION", "CARDIOVASCULAR", "RESPIRATORY", "OXYGENATION")) {
            assertThat(currency.newbornAssessmentFindingResolved(baby, HOSPITAL, T0, type)).as(type).isTrue();
        }
        // A type a vital set does not measure never closes this way; nor does a set of the same minute.
        assertThat(currency.newbornAssessmentFindingResolved(baby, HOSPITAL, T0, "APGAR")).isFalse();
        assertThat(currency.newbornAssessmentFindingResolved(baby, HOSPITAL, T0.plusMinutes(5), "OXYGENATION")).isFalse();
        // A later urgent set keeps it.
        later.add(set(T0.plusMinutes(6), PatientVitalSign.builder().spo2Percent(86)));
        assertThat(currency.newbornAssessmentFindingResolved(baby, HOSPITAL, T0, "OXYGENATION")).isFalse();
    }

    @Test
    void d4910_anAssessmentOnTheMothersChartIsNeverClosedByHerOwnReadings() {
        Patient mother = new Patient();
        mother.setId(PATIENT);
        mother.setDateOfBirth(T0.toLocalDate().minusYears(27));
        when(vitals.findWithinRange(eq(PATIENT), eq(HOSPITAL), eq(T0), any(), any())).thenAnswer(call -> later);
        later.add(set(T0.plusMinutes(5), newbornNormal()));

        assertThat(currency.newbornAssessmentFindingResolved(mother, HOSPITAL, T0, "THERMOREGULATION")).isFalse();
    }

    // ── Offline capture: a current reading after a late one ──

    private UUID stored(LocalDateTime measured, LocalDateTime storedAt, boolean uncertain) {
        PatientVitalSign vital = PatientVitalSign.builder().recordedAt(measured).clientRequestId(UUID.randomUUID())
            .timeUncertain(uncertain).heartRateBpm(131).build();
        vital.setId(UUID.randomUUID());
        vital.setCreatedAt(storedAt);
        when(vitals.findById(vital.getId())).thenReturn(Optional.of(vital));
        return vital.getId();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("offline capture: a set stored long after its measure, or of uncertain time, is late; a current one after it is not")
    void aCurrentSetAfterALateOne() {
        UUID late = stored(T0.minusHours(3), T0, false);
        UUID uncertain = stored(T0, T0, true);
        UUID current = stored(T0.plusMinutes(5), T0.plusMinutes(5), false);

        assertThat(currency.currentAfterLate(late, current)).isTrue();
        assertThat(currency.currentAfterLate(uncertain, current)).isTrue();
        // A late reading never takes over, and a current alert is not taken over.
        assertThat(currency.currentAfterLate(late, uncertain)).isFalse();
        assertThat(currency.currentAfterLate(current, stored(T0.plusMinutes(20), T0.plusMinutes(20), false)))
            .isFalse();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("offline capture: a set stored on time stays on time however long ago; an unreadable set changes nothing")
    void latenessIsReadFromTheStoringNotFromToday() {
        // Stored at its measure, days before today: not late, though far older than ten minutes by now.
        UUID onTime = stored(T0, T0.plusSeconds(20), false);
        UUID next = stored(T0.plusMinutes(15), T0.plusMinutes(15), false);

        assertThat(currency.currentAfterLate(onTime, next)).isFalse();
        assertThat(currency.currentAfterLate(UUID.randomUUID(), next)).isFalse();
        assertThat(currency.currentAfterLate(onTime, onTime)).isFalse();
    }
}
