package com.example.hms.service.support;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.labor.ObstetricAlertEscalation;
import com.example.hms.payload.dto.discharge.DischargeOpenAlertDTO;
import com.example.hms.repository.ObstetricAlertEscalationRepository;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.service.maternity.ObstetricAlertEscalationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** QA R117: the urgent alerts a discharge lists and asks to confirm. It warns; with the confirmation it goes through. */
class DischargeOpenAlertsTest {

    private static final UUID HOSPITAL = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();

    private final ObstetricAlertEscalationRepository rows = mock(ObstetricAlertEscalationRepository.class);
    private final DischargeOpenAlerts alerts =
        new DischargeOpenAlerts(rows, new NotificationLocalizer(TestMessageSources.bundles()));

    @AfterEach
    void locale() {
        LocaleContextHolder.resetLocaleContext();
    }

    private static ObstetricAlertEscalation row() {
        ObstetricAlertEscalation row = ObstetricAlertEscalation.builder().hospitalId(HOSPITAL).patientId(PATIENT)
            .sourceId(UUID.randomUUID()).alertMessage("NEWS2 7").build();
        row.setId(UUID.randomUUID());
        return row;
    }

    private List<String> shown() {
        return alerts.openAt(PATIENT, HOSPITAL).stream().map(DischargeOpenAlertDTO::key).toList();
    }

    private void refused(List<String> confirmed, String messageKey) {
        assertThatThrownBy(() -> alerts.requireConfirmed(PATIENT, HOSPITAL, confirmed))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("confirmedOpenAlerts");
                assertThat(refused.getMessageKey()).isEqualTo(messageKey);
            });
    }

    @Test
    void openAlertsNeedTheConfirmation_andTheConfirmedOnesAreReported() {
        when(rows.findOpenOfPatient(HOSPITAL, PATIENT)).thenReturn(List.of(row(), row()));

        refused(null, DischargeOpenAlerts.CONFIRM_KEY);
        refused(List.of(), DischargeOpenAlerts.CONFIRM_KEY);
        assertThat(alerts.requireConfirmed(PATIENT, HOSPITAL, shown())).hasSize(2).isEqualTo(shown());
    }

    /** Re-test of R117 (F4): the newest alert is the first one read; at the same time, the furthest up the ladder. */
    @Test
    void theNewestAlertComesFirst() {
        LocalDateTime now = LocalDateTime.now();
        ObstetricAlertEscalation oldest = row();
        oldest.setFirstNoticeFiledAt(now.minusHours(5));
        ObstetricAlertEscalation newest = row();
        newest.setFirstNoticeFiledAt(now.minusMinutes(2));
        ObstetricAlertEscalation middle = row();
        middle.setFirstNoticeFiledAt(now.minusHours(1));
        ObstetricAlertEscalation middleEscalated = row();
        middleEscalated.setFirstNoticeFiledAt(middle.getFirstNoticeFiledAt());
        middleEscalated.setEscalationLevel((short) 2);
        when(rows.findOpenOfPatient(HOSPITAL, PATIENT)).thenReturn(List.of(oldest, middle, middleEscalated, newest));

        assertThat(alerts.openAt(PATIENT, HOSPITAL)).extracting(DischargeOpenAlertDTO::raisedAt)
            .containsExactly(now.minusMinutes(2), now.minusHours(1), now.minusHours(1), now.minusHours(5));
        assertThat(shown()).containsExactly(key(newest), key(middleEscalated), key(middle), key(oldest));
    }

    private static String key(ObstetricAlertEscalation row) {
        return row.getId() + ":" + row.getSourceId();
    }

    /** Alert A is read and confirmed; B arrives before the discharge is sent: B is asked for, never taken as read. */
    @Test
    void anAlertRaisedAfterTheListWasReadIsAskedAgain() {
        ObstetricAlertEscalation a = row();
        when(rows.findOpenOfPatient(HOSPITAL, PATIENT)).thenReturn(List.of(a));
        List<String> read = shown();
        when(rows.findOpenOfPatient(HOSPITAL, PATIENT)).thenReturn(List.of(a, row()));

        refused(read, DischargeOpenAlerts.CHANGED_KEY);
        assertThat(alerts.requireConfirmed(PATIENT, HOSPITAL, shown())).hasSize(2);
    }

    /** A worse reading is written on the open row: the value confirmed is not the one that now stands. */
    @Test
    void anAlertThatGotWorseAfterTheListWasReadIsAskedAgain() {
        ObstetricAlertEscalation a = row();
        when(rows.findOpenOfPatient(HOSPITAL, PATIENT)).thenReturn(List.of(a));
        List<String> read = shown();
        a.setSourceId(UUID.randomUUID());
        a.setAlertMessage("NEWS2 12");

        refused(read, DischargeOpenAlerts.CHANGED_KEY);
        assertThat(alerts.requireConfirmed(PATIENT, HOSPITAL, shown())).hasSize(1);
    }

    /** Acknowledged by a colleague meanwhile: it no longer waits, so the discharge neither asks nor reports it. */
    @Test
    void anAlertAcknowledgedSinceIsNotReported() {
        ObstetricAlertEscalation a = row();
        ObstetricAlertEscalation b = row();
        when(rows.findOpenOfPatient(HOSPITAL, PATIENT)).thenReturn(List.of(a, b));
        List<String> read = shown();
        when(rows.findOpenOfPatient(HOSPITAL, PATIENT)).thenReturn(List.of(b));

        assertThat(alerts.requireConfirmed(PATIENT, HOSPITAL, read)).containsExactly(read.get(1));
    }

    @Test
    void withNoOpenAlertNothingIsAsked() {
        assertThat(alerts.requireConfirmed(PATIENT, HOSPITAL, null)).isEmpty();
        assertThat(alerts.openAt(PATIENT, HOSPITAL)).isEmpty();
        assertThat(alerts.requireConfirmed(null, HOSPITAL, null)).isEmpty();
    }

    @Test
    void rtF03_anAlertTypeStandingAloneStartsWithACapital() {
        ObstetricAlertEscalation labour = ObstetricAlertEscalation.builder().hospitalId(HOSPITAL).patientId(PATIENT)
            .sourceType(ObstetricAlertEscalationService.SOURCE_PARTOGRAPH).alertType("FETAL_HEART_RATE")
            .alertMessage("FHR 90").build();
        ObstetricAlertEscalation stored = ObstetricAlertEscalation.builder().hospitalId(HOSPITAL).patientId(PATIENT)
            .typeLabel("départ sans transmission").alertMessage("…").build();
        when(rows.findOpenOfPatient(HOSPITAL, PATIENT)).thenReturn(List.of(labour, stored));

        LocaleContextHolder.setLocale(Locale.FRENCH);
        assertThat(alerts.openAt(PATIENT, HOSPITAL)).extracting(DischargeOpenAlertDTO::label)
            .containsExactlyInAnyOrder("Rythme cardiaque fœtal", "Départ sans transmission");
    }

    @Test
    void rtF03_oneUnreadAlertIsSaidInTheSingular() {
        when(rows.findOpenOfPatient(HOSPITAL, PATIENT)).thenReturn(List.of(row()));
        org.springframework.context.MessageSource messages = TestMessageSources.bundles();
        for (String key : List.of(DischargeOpenAlerts.CONFIRM_KEY, DischargeOpenAlerts.CHANGED_KEY)) {
            for (Locale locale : List.of(Locale.FRENCH, Locale.ENGLISH, Locale.of("es"))) {
                String one = messages.getMessage(key, new Object[] {1L}, locale);
                String three = messages.getMessage(key, new Object[] {3L}, locale);
                // One alert is not counted (« : 1 ») under a plural; several keep their count.
                assertThat(one).as(key + " " + locale).doesNotContain(": ").doesNotContain("{").isNotEqualTo(three);
                assertThat(three).as(key + " " + locale).contains(": 3").doesNotContain("{");
            }
        }
        assertThat(messages.getMessage(DischargeOpenAlerts.CONFIRM_KEY, new Object[] {1L}, Locale.FRENCH))
            .startsWith("Une alerte urgente").contains("Lisez-la,");
        assertThat(messages.getMessage(DischargeOpenAlerts.CHANGED_KEY, new Object[] {2L}, Locale.FRENCH))
            .startsWith("Alertes urgentes ajoutées").contains(": 2.");
    }

    @Test
    void eachAlertIsNamedInTheReadersLanguage() {
        LocalDateTime raised = LocalDateTime.of(2026, 12, 1, 8, 0);
        ObstetricAlertEscalation row = ObstetricAlertEscalation.builder().hospitalId(HOSPITAL).patientId(PATIENT)
            .sourceType(ObstetricAlertEscalationService.SOURCE_NEWS2).alertType("NEWS2_HIGH").alertMessage("NEWS2 7")
            .firstNoticeFiledAt(raised).build();
        when(rows.findOpenOfPatient(HOSPITAL, PATIENT)).thenReturn(List.of(row));

        LocaleContextHolder.setLocale(Locale.FRENCH);
        String french = alerts.openAt(PATIENT, HOSPITAL).get(0).label();
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        var english = alerts.openAt(PATIENT, HOSPITAL).get(0);

        assertThat(french).isNotBlank().isNotEqualTo(english.label());
        assertThat(english.message()).isEqualTo("NEWS2 7");
        assertThat(english.raisedAt()).isEqualTo(raised);
    }
}
