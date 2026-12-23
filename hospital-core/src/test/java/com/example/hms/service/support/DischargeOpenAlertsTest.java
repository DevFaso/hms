package com.example.hms.service.support;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.labor.ObstetricAlertEscalation;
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

    @Test
    void openAlertsNeedTheConfirmation_andTheirNumberIsReported() {
        when(rows.findOpenOfPatient(HOSPITAL, PATIENT)).thenReturn(List.of(new ObstetricAlertEscalation()));

        for (Boolean unconfirmed : new Boolean[] {null, false}) {
            assertThatThrownBy(() -> alerts.requireConfirmed(PATIENT, HOSPITAL, unconfirmed))
                .isInstanceOfSatisfying(FieldBusinessException.class,
                    refused -> assertThat(refused.getField()).isEqualTo("confirmOpenAlerts"));
        }
        assertThat(alerts.requireConfirmed(PATIENT, HOSPITAL, true)).isEqualTo(1);
    }

    @Test
    void withNoOpenAlertNothingIsAsked() {
        assertThat(alerts.requireConfirmed(PATIENT, HOSPITAL, null)).isZero();
        assertThat(alerts.openAt(PATIENT, HOSPITAL)).isEmpty();
        assertThat(alerts.requireConfirmed(null, HOSPITAL, null)).isZero();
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
