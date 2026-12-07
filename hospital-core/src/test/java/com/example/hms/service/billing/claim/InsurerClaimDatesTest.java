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
            .hasMessage("Un bordereau ne peut être envoyé qu’une fois sa période terminée : ses soins courent "
                + "jusqu’au 27 nov. 2026 inclus.");
        // QA D6206, D6311 (r94): the last day of the period is still in it, so the bordereau waits for the next day.
        assertThatThrownBy(() -> InsurerClaimDates.requireSendDate(PERIOD_END, TODAY, PERIOD_END, CARE,
                "submittedOn"))
            .isInstanceOf(FieldBusinessException.class)
            .hasMessageContaining("27 nov. 2026 inclus");
        assertThatThrownBy(() -> InsurerClaimDates.requireSendDate(TODAY, TODAY, PERIOD_END,
                LocalDate.of(2026, 11, 29), "submittedOn"))
            .hasMessage("Un bordereau ne peut pas être envoyé avant les soins qu’il réclame (derniers soins le "
                + "29 nov. 2026).");
        assertThatThrownBy(() -> InsurerClaimDates.requireSendDate(TODAY.plusDays(1), TODAY, PERIOD_END, CARE,
                "submittedOn"))
            .hasMessage("Cette date est dans le futur.");
        assertThatCode(() -> InsurerClaimDates.requireSendDate(PERIOD_END.plusDays(1), TODAY, PERIOD_END, CARE,
                "submittedOn"))
            .doesNotThrowAnyException();
        assertThatCode(() -> InsurerClaimDates.requireSendDate(TODAY, TODAY, PERIOD_END, null, "submittedOn"))
            .doesNotThrowAnyException();

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        assertThatThrownBy(() -> InsurerClaimDates.requireSendDate(LocalDate.of(2026, 11, 1), TODAY, PERIOD_END,
                CARE, "submittedOn"))
            .hasMessage("A claim sheet can only be sent once its period is over: its care runs to Nov 27, 2026 "
                + "included.");
    }

    @Test
    @DisplayName("r94 D6206, D6311: an act is in the period by its care day, both ends included")
    void anActIsInThePeriodByItsCareDay() {
        LocalDate from = LocalDate.of(2026, 11, 1);
        LocalDate to = LocalDate.of(2026, 11, 30);
        org.assertj.core.api.Assertions.assertThat(InsurerClaimDates.inPeriod(from, from, to)).isTrue();
        org.assertj.core.api.Assertions.assertThat(InsurerClaimDates.inPeriod(to, from, to)).isTrue();
        org.assertj.core.api.Assertions.assertThat(InsurerClaimDates.inPeriod(from.minusDays(1), from, to)).isFalse();
        org.assertj.core.api.Assertions.assertThat(InsurerClaimDates.inPeriod(to.plusDays(1), from, to)).isFalse();
        org.assertj.core.api.Assertions.assertThat(InsurerClaimDates.inPeriod(null, from, to)).isFalse();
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
