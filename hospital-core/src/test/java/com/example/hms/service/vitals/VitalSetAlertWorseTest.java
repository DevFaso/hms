package com.example.hms.service.vitals;

import com.example.hms.enums.ConsciousnessLevel;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.service.maternity.ObstetricAlertEscalationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA D4900 (r82): when a later vital set is worse than the one an open alert rests on, for each of the sources filed
 * once per patient and type while open ({@code VITAL_SET_EARLY_WARNING_SOURCES}). The thresholds are the raising
 * rules' own; a value that was not measured, or a set recorded before the alert's, is never worse.
 */
@DisplayName("A worse reading of an open vital-set alert (D4900)")
class VitalSetAlertWorseTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 28, 17, 11, 30);

    private final PatientVitalSignRepository vitals = mock(PatientVitalSignRepository.class);
    private final VitalSetAlertCurrency currency = new VitalSetAlertCurrency(vitals);

    private UUID set(LocalDateTime at, PatientVitalSign.PatientVitalSignBuilder builder) {
        PatientVitalSign vital = builder.recordedAt(at).build();
        vital.setId(UUID.randomUUID());
        when(vitals.findById(vital.getId())).thenReturn(Optional.of(vital));
        return vital.getId();
    }

    private static PatientVitalSign.PatientVitalSignBuilder spo2(int value) {
        return PatientVitalSign.builder().spo2Percent(value);
    }

    private boolean newborn(String type, UUID earlier, UUID later) {
        return currency.worse(ObstetricAlertEscalationService.SOURCE_NEWBORN_VITAL_SIGN, type, earlier, later);
    }

    @Test
    @DisplayName("newborn SpO2 88 % then 76 % is worse; 88 % then 89 % is not")
    void newbornOxygenation() {
        UUID first = set(T0, spo2(88));
        assertThat(newborn("OXYGENATION", first, set(T0.plusSeconds(32), spo2(76)))).isTrue();
        assertThat(newborn("OXYGENATION", first, set(T0.plusSeconds(40), spo2(89)))).isFalse();
        assertThat(newborn("OXYGENATION", first, set(T0.plusSeconds(50), spo2(88)))).isFalse();
    }

    @Test
    @DisplayName("newborn temperature, heart rate, breathing: further outside the range, or on its other side")
    void newbornOtherFindings() {
        UUID cold = set(T0, PatientVitalSign.builder().temperatureCelsius(35.4).heartRateBpm(185).respiratoryRateBpm(70));
        UUID colder = set(T0.plusMinutes(1), PatientVitalSign.builder().temperatureCelsius(34.9).heartRateBpm(195)
            .respiratoryRateBpm(80));
        UUID better = set(T0.plusMinutes(2), PatientVitalSign.builder().temperatureCelsius(35.8).heartRateBpm(170)
            .respiratoryRateBpm(64));
        UUID hot = set(T0.plusMinutes(3), PatientVitalSign.builder().temperatureCelsius(38.2));
        for (String type : new String[]{"THERMOREGULATION", "CARDIOVASCULAR", "RESPIRATORY"}) {
            assertThat(newborn(type, cold, colder)).as(type).isTrue();
            assertThat(newborn(type, cold, better)).as(type).isFalse();
        }
        assertThat(newborn("THERMOREGULATION", cold, hot)).as("a cold baby now hot").isTrue();
        assertThat(newborn("CARDIOVASCULAR", cold, hot)).as("not measured").isFalse();
    }

    @Test
    @DisplayName("NEWS2 16 then 19 is worse; the same score or a lower one is not")
    void news2() {
        UUID sixteen = set(T0, news2(16));
        assertThat(currency.worse(ObstetricAlertEscalationService.SOURCE_NEWS2, "NEWS2_HIGH", sixteen,
            set(T0.plusMinutes(1), news2(19)))).isTrue();
        assertThat(currency.worse(ObstetricAlertEscalationService.SOURCE_NEWS2, "NEWS2_HIGH", sixteen,
            set(T0.plusMinutes(2), news2(16)))).isFalse();
    }

    @Test
    @DisplayName("adult pressure further above the severe range is worse; lower is not")
    void urgentHypertension() {
        UUID first = set(T0, PatientVitalSign.builder().systolicBpMmHg(194).diastolicBpMmHg(126));
        String source = ObstetricAlertEscalationService.SOURCE_URGENT_HYPERTENSION;
        assertThat(currency.worse(source, "URGENT", first,
            set(T0.plusMinutes(1), PatientVitalSign.builder().systolicBpMmHg(210).diastolicBpMmHg(118)))).isTrue();
        assertThat(currency.worse(source, "URGENT", first,
            set(T0.plusMinutes(2), PatientVitalSign.builder().systolicBpMmHg(188).diastolicBpMmHg(124)))).isFalse();
        assertThat(currency.worse(source, "URGENT", first,
            set(T0.plusMinutes(3), PatientVitalSign.builder().systolicBpMmHg(230)))).as("one pressure only").isFalse();
    }

    @Test
    @DisplayName("a set recorded before the alert's, or one that cannot be read, is never worse")
    void neverOnMissingData() {
        UUID first = set(T0, spo2(88));
        assertThat(newborn("OXYGENATION", first, set(T0.minusMinutes(5), spo2(70)))).isFalse();
        assertThat(newborn("OXYGENATION", first, UUID.randomUUID())).isFalse();
        assertThat(newborn("OXYGENATION", first, first)).isFalse();
    }

    /** A complete NEWS2 set at {@code target} (16 or 19; ACVPU and oxygen add the rest). */
    private static PatientVitalSign.PatientVitalSignBuilder news2(int target) {
        // RR 25 (3), SpO2 91 (3), on oxygen (2), 38.1 °C (1), systolic 90 (3), pulse 131 (3), new confusion (3) = 18
        PatientVitalSign.PatientVitalSignBuilder builder = PatientVitalSign.builder().respiratoryRateBpm(25)
            .spo2Percent(91).onOxygen(true).heartRateBpm(131).consciousnessLevel(ConsciousnessLevel.NEW_CONFUSION);
        return target >= 19
            ? builder.temperatureCelsius(39.5).systolicBpMmHg(90)
            : builder.temperatureCelsius(37.0).systolicBpMmHg(105);
    }
}
