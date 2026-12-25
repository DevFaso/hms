package com.example.hms.service.watch;

import com.example.hms.config.WatchDataCheckProperties;
import com.example.hms.enums.WatchDataCheck;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

@DisplayName("Watch data checks: what a round reads")
class WatchDataCheckRunnerTest {

    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final MockEnvironment environment = new MockEnvironment();
    private final WatchDataCheckRunner runner = new WatchDataCheckRunner(
        new WatchDataCheckProperties(Duration.ofMinutes(5), Duration.ofDays(14), Duration.ofMinutes(15),
            Duration.ofHours(48), Duration.ofHours(48)),
        Clock.fixed(Instant.parse("2026-12-24T10:00:00Z"), ZoneOffset.UTC), environment, transactions);

    @Test
    void whereSendingPatientMessagesIsOffTheMessageCheckIsNotReadAndSaysSo() {
        environment.setProperty("app.patient-notifications.enabled", "false");

        WatchDataCheckResult result = runner.read(WatchDataCheck.MESSAGE_NOT_SENT);

        // Nothing is sent there, so every message waits: reading them would report the setting, not a wrong record.
        assertThat(result.off()).isTrue();
        assertThat(result.failed()).isFalse();
        assertThat(result.rows()).isEmpty();
        verifyNoInteractions(transactions);
    }

    @Test
    void aCheckThatCannotBeReadIsMarkedFailedAndNeverFoundNothing() {
        // No database behind the transaction manager: the read breaks, as it would on a database error.
        WatchDataCheckResult result = runner.read(WatchDataCheck.MESSAGE_NOT_SENT);

        assertThat(result.off()).isFalse();
        assertThat(result.failed()).isTrue();
    }
}
