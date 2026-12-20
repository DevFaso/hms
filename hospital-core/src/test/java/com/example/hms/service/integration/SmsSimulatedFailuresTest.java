package com.example.hms.service.integration;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("SMS simulated provider failures (dev QA switch)")
class SmsSimulatedFailuresTest {

    private static final String SIMULATED = "+22600000001";
    private static final String[] DEV = {"dev"};

    private final SmsRecipientAllowlist allowlist = SmsRecipientAllowlist.parse(SIMULATED + ",+22600000002", "T");
    private ListAppender<ILoggingEvent> logs;
    private Logger logger;

    @BeforeEach
    void attach() {
        logger = (Logger) LoggerFactory.getLogger(SmsSimulatedFailures.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(logs);
    }

    @Test
    @DisplayName("unset or blank: off, whatever the profile or allowlist")
    void blankIsOff() {
        for (String blank : new String[] {null, "", "  "}) {
            SmsSimulatedFailures none = SmsSimulatedFailures.parse(blank, SmsRecipientAllowlist.unrestricted(),
                new String[] {"prod"}, "T");
            assertThat(none.size()).isZero();
            assertThat(none.simulates(SIMULATED)).isFalse();
        }
    }

    @Test
    @DisplayName("set with an empty (unrestricted) allowlist: startup is refused")
    void refusedWithoutAllowlist() {
        SmsRecipientAllowlist unrestricted = SmsRecipientAllowlist.unrestricted();
        SmsRecipientAllowlist blank = SmsRecipientAllowlist.parse(" ", "T");
        assertThatThrownBy(() -> SmsSimulatedFailures.parse(SIMULATED, unrestricted, DEV, "T"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("SMS_RECIPIENT_ALLOWLIST")
            .hasMessageNotContaining(SIMULATED);
        assertThatThrownBy(() -> SmsSimulatedFailures.parse(SIMULATED, blank, DEV, "T"))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("set with a production profile: startup is refused, even with an allowlist")
    void refusedInProduction() {
        for (String[] profiles : new String[][] {{"prod"}, {"dev", "prod"}, {"production"}}) {
            assertThatThrownBy(() -> SmsSimulatedFailures.parse(SIMULATED, allowlist, profiles, "T"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("production")
                .hasMessageNotContaining(SIMULATED);
        }
    }

    @Test
    @DisplayName("set on dev with an allowlist: listed numbers in any spelling, one WARN with the count only")
    void parsesLikeTheAllowlist() {
        SmsSimulatedFailures simulated = SmsSimulatedFailures.parse(" +226 00 00 00 01 , not-a-number", allowlist,
            DEV, "T");

        assertThat(simulated.simulates(SIMULATED)).isTrue();
        assertThat(simulated.simulates("+22600000002")).as("allowlisted, not simulated").isFalse();
        assertThat(simulated.simulates(null)).isFalse();
        assertThat(simulated.size()).isEqualTo(1);
        assertThat(logs.list).filteredOn(e -> e.getLevel() == ch.qos.logback.classic.Level.WARN).hasSize(1);
        // No number in any log line: neither the simulated one nor the invalid entry.
        assertThat(logs.list).allSatisfy(e -> assertThat(e.getFormattedMessage())
            .doesNotContainPattern("\\+226\\s?00").doesNotContain("not-a-number"));
    }

    @Test
    @DisplayName("the simulated failure is the provider-unreachable one and quotes no number")
    void failureIsUnreachable() {
        IllegalStateException failure = SmsSimulatedFailures.parse(SIMULATED, allowlist, DEV, "T").failure("T");

        assertThat(failure).hasMessage(SmsFailureKeys.UNREACHABLE);
        assertThat(com.example.hms.service.notification.PatientNotificationErrorCode
            .of(failure, com.example.hms.enums.NotificationChannel.SMS))
            .isEqualTo(com.example.hms.service.notification.PatientNotificationErrorCode.PROVIDER_UNREACHABLE);
    }
}
