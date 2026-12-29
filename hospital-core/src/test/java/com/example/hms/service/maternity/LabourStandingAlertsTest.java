package com.example.hms.service.maternity;

import com.example.hms.enums.LaborAlertSeverity;
import com.example.hms.enums.LaborAlertType;
import com.example.hms.model.labor.LaborPartographEntry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The labour board's alerts: the stored partograph alerts, standing by the rule the reminders use (D605, D658). */
class LabourStandingAlertsTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 1, 8, 0);

    private static LaborPartographEntry entry(int minutes) {
        return LaborPartographEntry.builder().observationTime(T0.plusMinutes(minutes)).build();
    }

    private static List<String> codes(LaborPartographEntry... entries) {
        return LabourStandingAlerts.of(List.of(entries)).stream().map(s -> s.alert().getCode()).toList();
    }

    @Test
    @DisplayName("an alert stands while nothing later measured its value again")
    void standsUntilRemeasured() {
        LaborPartographEntry slow = entry(0);
        slow.setFetalHeartRateBpm(95);
        slow.addAlert(LaborAlertType.FETAL_HEART_RATE, LaborAlertSeverity.URGENT, "labor-fetal-bradycardia", "x", "f");
        LaborPartographEntry pressureOnly = entry(30);
        pressureOnly.setSystolicBpMmHg(120);
        pressureOnly.setDiastolicBpMmHg(80);

        assertThat(codes(slow, pressureOnly)).containsExactly("labor-fetal-bradycardia");
    }

    @Test
    @DisplayName("a later entry that measured the value again and raised nothing ends it")
    void aNormalRemeasureEndsIt() {
        LaborPartographEntry slow = entry(0);
        slow.setFetalHeartRateBpm(95);
        slow.addAlert(LaborAlertType.FETAL_HEART_RATE, LaborAlertSeverity.URGENT, "labor-fetal-bradycardia", "x", "f");
        LaborPartographEntry normal = entry(30);
        normal.setFetalHeartRateBpm(140);

        assertThat(codes(slow, normal)).isEmpty();
    }

    @Test
    @DisplayName("a later entry that measured it again speaks for the type with its own alert")
    void theNewerAlertReplacesTheOlder() {
        LaborPartographEntry slow = entry(0);
        slow.setFetalHeartRateBpm(95);
        slow.addAlert(LaborAlertType.FETAL_HEART_RATE, LaborAlertSeverity.URGENT, "labor-fetal-bradycardia", "x", "f");
        LaborPartographEntry fast = entry(30);
        fast.setFetalHeartRateBpm(175);
        fast.addAlert(LaborAlertType.FETAL_HEART_RATE, LaborAlertSeverity.URGENT, "labor-fetal-tachycardia", "y", "f");

        assertThat(LabourStandingAlerts.of(List.of(slow, fast))).singleElement().satisfies(standing -> {
            assertThat(standing.alert().getCode()).isEqualTo("labor-fetal-tachycardia");
            assertThat(standing.entry()).isSameAs(fast);
        });
    }

    @Test
    @DisplayName("QA D658: a later entry that left one of the measured values blank says nothing")
    void aPartialRemeasureSaysNothing() {
        LaborPartographEntry severe = entry(0);
        severe.setSystolicBpMmHg(170);
        severe.setDiastolicBpMmHg(115);
        severe.setPulseBpm(90);
        severe.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.URGENT, "labor-severe-hypertension", "x", "bp");
        LaborPartographEntry pulseOnly = entry(30);
        pulseOnly.setPulseBpm(88);

        assertThat(codes(severe, pulseOnly)).containsExactly("labor-severe-hypertension");
    }

    @Test
    @DisplayName("a type with no measurable value never closes on its own, and one alert per code is kept, the newest")
    void unmeasurableTypesStandOncePerCode() {
        LaborPartographEntry first = entry(0);
        first.addAlert(LaborAlertType.LIQUOR, LaborAlertSeverity.CAUTION, "labor-liquor", "first", "liquorColour");
        LaborPartographEntry second = entry(30);
        second.addAlert(LaborAlertType.LIQUOR, LaborAlertSeverity.CAUTION, "labor-liquor", "second", "liquorColour");
        LaborPartographEntry third = entry(60);
        third.setFetalHeartRateBpm(140);

        assertThat(LabourStandingAlerts.of(List.of(first, second, third))).singleElement()
            .satisfies(standing -> assertThat(standing.alert().getMessage()).isEqualTo("second"));
    }

    @Test
    @DisplayName("the most severe first, then the newest observation")
    void mostSevereFirst() {
        LaborPartographEntry caution = entry(60);
        caution.setTemperatureCelsius(38.4);
        caution.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION, "labor-maternal-fever", "x", "t");
        LaborPartographEntry urgent = entry(0);
        urgent.setFetalHeartRateBpm(95);
        urgent.addAlert(LaborAlertType.FETAL_HEART_RATE, LaborAlertSeverity.URGENT, "labor-fetal-bradycardia", "x", "f");
        LaborPartographEntry liquor = entry(30);
        liquor.addAlert(LaborAlertType.LIQUOR, LaborAlertSeverity.CAUTION, "labor-liquor", "x", "liquorColour");

        assertThat(codes(urgent, liquor, caution))
            .containsExactly("labor-fetal-bradycardia", "labor-maternal-fever", "labor-liquor");
    }

    @Test
    @DisplayName("no entry, no alert")
    void nothingCharted() {
        assertThat(LabourStandingAlerts.of(List.of())).isEmpty();
    }
}
