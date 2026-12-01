package com.example.hms.service.billing.claim;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.InsurerClaimBatch;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.time.LocalDate;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** QA D4850, D4851 (r82): the dates of a claim against the care they cover, in French and English. */
@DisplayName("Insurer claim dates")
class InsurerClaimDatesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 28);
    private static final LocalDate PERIOD_END = LocalDate.of(2026, 11, 27);
    private static final LocalDate CARE = LocalDate.of(2026, 11, 27);

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
    }

    @AfterEach
    void reset() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    @DisplayName("r82 (a)/(b): a send date before the period ends, before the care or in the future is refused")
    void aSendDateFollowsThePeriodAndTheCare() {
        assertThatThrownBy(() -> InsurerClaimDates.requireSendDate(LocalDate.of(2026, 8, 15), TODAY, PERIOD_END,
                CARE, "submittedOn"))
            .isInstanceOf(FieldBusinessException.class)
            .hasMessage("Un bordereau ne peut pas être envoyé avant la fin de sa période (27 nov. 2026).");
        assertThatThrownBy(() -> InsurerClaimDates.requireSendDate(LocalDate.of(2026, 11, 27), TODAY, PERIOD_END,
                LocalDate.of(2026, 11, 28), "submittedOn"))
            .hasMessage("Un bordereau ne peut pas être envoyé avant les soins qu’il réclame (derniers soins le "
                + "28 nov. 2026).");
        assertThatThrownBy(() -> InsurerClaimDates.requireSendDate(TODAY.plusDays(1), TODAY, PERIOD_END, CARE,
                "submittedOn"))
            .hasMessage("Cette date est dans le futur.");
        assertThatCode(() -> InsurerClaimDates.requireSendDate(PERIOD_END, TODAY, PERIOD_END, CARE, "submittedOn"))
            .doesNotThrowAnyException();
        assertThatCode(() -> InsurerClaimDates.requireSendDate(TODAY, TODAY, PERIOD_END, null, "submittedOn"))
            .doesNotThrowAnyException();

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        assertThatThrownBy(() -> InsurerClaimDates.requireSendDate(LocalDate.of(2026, 11, 1), TODAY, PERIOD_END,
                CARE, "submittedOn"))
            .hasMessage("A claim sheet cannot be sent before its period ends (Nov 27, 2026).");
    }

    @Test
    @DisplayName("r82 (c): the payer pays, receives and decides on or after the send day, never in the future")
    void thePayerActsAfterTheSending() {
        InsurerClaimBatch batch = InsurerClaimBatch.builder().number("BORD-2026-0001")
            .submittedOn(LocalDate.of(2026, 11, 28)).build();
        assertThatThrownBy(() -> InsurerClaimDates.requirePayerDay(LocalDate.of(2026, 1, 5), TODAY, batch,
                "receivedDate", "billing.insurerPayment.receivedBeforeSent"))
            .isInstanceOf(FieldBusinessException.class)
            .hasMessage("Ce règlement ne peut pas avoir été reçu avant l’envoi du bordereau BORD-2026-0001 "
                + "(28 nov. 2026).");
        assertThatThrownBy(() -> InsurerClaimDates.requirePayerDay(LocalDate.of(2026, 11, 27), TODAY, batch,
                "decidedOn", "billing.claim.refusal.decidedBeforeSent"))
            .hasMessage("L’organisme ne peut pas avoir décidé avant l’envoi du bordereau BORD-2026-0001 "
                + "(28 nov. 2026).");
        assertThatThrownBy(() -> InsurerClaimDates.requirePayerDay(TODAY.plusDays(1), TODAY, batch, "decidedOn",
                "billing.claim.refusal.decidedBeforeSent"))
            .hasMessage("Cette date est dans le futur.");
        assertThatCode(() -> InsurerClaimDates.requirePayerDay(TODAY, TODAY, batch, "decidedOn",
                "billing.claim.refusal.decidedBeforeSent")).doesNotThrowAnyException();
    }
}
