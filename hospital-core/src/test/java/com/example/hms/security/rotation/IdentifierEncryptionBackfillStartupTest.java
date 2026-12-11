package com.example.hms.security.rotation;

import com.example.hms.security.rotation.IdentifierEncryptionBackfill.Outcome;
import com.example.hms.security.rotation.IdentifierEncryptionBackfill.Report;
import com.example.hms.service.AuditEventLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The startup conversion does not end for good when it starts before the identifier indexes are complete:
 * it waits and checks again, a bounded number of times, and runs once it can.
 */
class IdentifierEncryptionBackfillStartupTest {

    private IdentifierEncryptionBackfill backfill;
    private final List<Duration> pauses = new ArrayList<>();

    @BeforeEach
    void setUp() {
        backfill = spy(new IdentifierEncryptionBackfill(mock(EncryptedColumnRegistry.class), mock(JdbcTemplate.class),
            mock(IdentifierIndexUsageScanner.class), mock(AuditEventLogService.class),
            mock(PlatformTransactionManager.class)));
    }

    private boolean pause(Duration delay) {
        pauses.add(delay);
        return true;
    }

    private static Report report(Outcome outcome, int converted) {
        return new Report(outcome, converted, converted, 0, 0, 0);
    }

    @Test
    @DisplayName("not ready at startup: waits, checks again, and converts once the indexes are complete")
    void waitsUntilReadyThenConverts() {
        doReturn(false, false, false, true).when(backfill).ready(false);
        doReturn(report(Outcome.INCOMPLETE, 200), report(Outcome.COMPLETE, 15))
            .when(backfill).run(anyBoolean(), anyInt(), any());

        assertThat(backfill.convertAtStartup(this::pause)).isEqualTo(Outcome.COMPLETE);

        assertThat(pauses).hasSize(3).allMatch(IdentifierEncryptionBackfill.RETRY_DELAY::equals);
        verify(backfill, times(2)).run(false, KeyRingReEncryptionService.DEFAULT_MAX_ROWS, null);
    }

    @Test
    @DisplayName("a waiting check is not a run: no audit event while the indexes are incomplete")
    void waitingDoesNotRun() {
        doReturn(false).when(backfill).ready(false);

        assertThat(backfill.convertAtStartup(this::pause)).isEqualTo(Outcome.NOT_READY);

        verify(backfill, never()).run(anyBoolean(), anyInt(), any());
        assertThat(pauses).as("bounded").hasSize(IdentifierEncryptionBackfill.MAX_WAITS);
    }

    @Test
    @DisplayName("a run that finds the preconditions gone, or another conversion running, is retried after a wait")
    void notReadyOrBusyRunIsRetried() {
        doReturn(true).when(backfill).ready(false);
        doReturn(report(Outcome.NOT_READY, 0), report(Outcome.ALREADY_RUNNING, 0), report(Outcome.COMPLETE, 3))
            .when(backfill).run(anyBoolean(), anyInt(), any());

        assertThat(backfill.convertAtStartup(this::pause)).isEqualTo(Outcome.COMPLETE);

        assertThat(pauses).hasSize(2);
    }

    @Test
    @DisplayName("a failed readiness check (database not reachable yet) is a wait, not the end of the worker")
    void failedCheckIsAWait() {
        doThrow(new DataAccessResourceFailureException("down")).doReturn(true).when(backfill).ready(false);
        doReturn(report(Outcome.COMPLETE, 1)).when(backfill).run(anyBoolean(), anyInt(), any());

        assertThat(backfill.convertAtStartup(this::pause)).isEqualTo(Outcome.COMPLETE);

        assertThat(pauses).hasSize(1);
    }

    @Test
    @DisplayName("an interrupted wait stops the worker")
    void interruptedWaitStops() {
        doReturn(false).when(backfill).ready(false);

        assertThat(backfill.convertAtStartup(delay -> false)).isEqualTo(Outcome.NOT_READY);

        verify(backfill, never()).run(anyBoolean(), anyInt(), any());
    }

    @Test
    @DisplayName("a run that converts nothing more ends the worker, as before")
    void stalledRunEnds() {
        doReturn(true).when(backfill).ready(false);
        doReturn(report(Outcome.INCOMPLETE, 0)).when(backfill).run(anyBoolean(), anyInt(), any());

        assertThat(backfill.convertAtStartup(this::pause)).isEqualTo(Outcome.INCOMPLETE);

        assertThat(pauses).isEmpty();
        verify(backfill, times(1)).run(anyBoolean(), anyInt(), any());
    }
}
