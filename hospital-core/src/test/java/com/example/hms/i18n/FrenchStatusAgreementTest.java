package com.example.hms.i18n;

import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class FrenchStatusAgreementTest {
    private final MessageSource messages = TestMessageSources.bundles();

    @Test
    void consultationAndAppointmentStatesAgreeWithTheirOwnNoun() {
        assertThat(fr("encounter.statusLabel.SCHEDULED")).isEqualTo("Planifiée");
        assertThat(fr("encounter.statusLabel.COMPLETED")).isEqualTo("Terminée");
        assertThat(fr("encounter.statusLabel.CANCELLED")).isEqualTo("Annulée");
        assertThat(fr("encounter.statusLabel.READY_FOR_DISCHARGE")).isEqualTo("Prête pour la sortie");
        assertThat(fr("appointment.statusLabel.SCHEDULED")).isEqualTo("Planifié");
        assertThat(fr("appointment.statusLabel.COMPLETED")).isEqualTo("Terminé");
        assertThat(fr("appointment.statusLabel.CANCELLED")).isEqualTo("Annulé");
    }

    @Test
    void arrivalAndUnseenDepartureDescribeThePatientWithTheEstablishedInclusiveStyle() {
        assertThat(fr("encounter.statusLabel.ARRIVED")).isEqualTo("Arrivé(e)");
        assertThat(fr("appointment.statusLabel.CHECKED_IN")).isEqualTo("Arrivé(e)");
        assertThat(fr("encounter.statusLabel.LEFT_WITHOUT_BEING_SEEN")).isEqualTo("Parti(e) sans être vu(e)");
    }

    private String fr(String key) {
        return messages.getMessage(key, null, Locale.FRENCH);
    }
}
