package com.example.hms.service.scheduled;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.StaffDeactivationEffects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA r112 R112-02: staff switched off before #1732 still had work on sale and on the rota. The catch-up hands it
 * over through the same effects a deactivation uses, one row at a time, and one failure never stops the others.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("QA r112 R112-02: the deactivation catch-up")
class StaffDeactivationCatchUpSchedulerTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-21T12:00:00Z"), ZoneOffset.UTC);

    @Mock private StaffRepository staffRepository;
    @Mock private StaffDeactivationEffects effects;

    private StaffDeactivationCatchUpScheduler scheduler() {
        return new StaffDeactivationCatchUpScheduler(staffRepository, effects, CLOCK);
    }

    @Test
    @DisplayName("hands each row found over by id, in the effects' own transaction, reaching back a day")
    void handsEachRowOver() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID reactivated = UUID.randomUUID();
        when(staffRepository.findNoLongerActiveWithWorkLeft(LocalDateTime.of(2026, 12, 20, 12, 0),
            LocalDate.of(2026, 12, 20), StaffDeactivationEffects.FREE, StaffDeactivationEffects.HANDED_OVER))
            .thenReturn(List.of(first, second, reactivated));
        when(effects.catchUp(first)).thenReturn(true);
        when(effects.catchUp(second)).thenReturn(true);
        when(effects.catchUp(reactivated)).thenReturn(false);

        StaffDeactivationCatchUpScheduler.Summary summary = scheduler().pass();

        // Review of #1739: never a copy loaded here, outside the transaction that reads its account and hospital.
        verify(staffRepository, never()).findById(any());
        assertThat(summary).isEqualTo(new StaffDeactivationCatchUpScheduler.Summary(3, 2, 0));
    }

    @Test
    @DisplayName("one row that fails is counted and logged by id; the others are still handed over")
    void oneFailureNeverStopsTheOthers() {
        UUID broken = UUID.randomUUID();
        UUID fine = UUID.randomUUID();
        when(staffRepository.findNoLongerActiveWithWorkLeft(any(), any(), any(), any()))
            .thenReturn(List.of(broken, fine));
        when(effects.catchUp(broken)).thenThrow(new IllegalStateException("lock timeout"));
        when(effects.catchUp(fine)).thenReturn(true);

        StaffDeactivationCatchUpScheduler.Summary summary = scheduler().pass();

        verify(effects).catchUp(fine);
        assertThat(summary).isEqualTo(new StaffDeactivationCatchUpScheduler.Summary(2, 1, 1));
    }

    @Test
    @DisplayName("with nobody left to hand over it does nothing, and a failing sweep never escapes the schedule")
    void nothingToDoAndNeverEscapes() {
        when(staffRepository.findNoLongerActiveWithWorkLeft(any(), any(), any(), any())).thenReturn(List.of());
        assertThat(scheduler().pass()).isEqualTo(new StaffDeactivationCatchUpScheduler.Summary(0, 0, 0));
        verify(effects, never()).catchUp(any());

        when(staffRepository.findNoLongerActiveWithWorkLeft(any(), any(), any(), any()))
            .thenThrow(new IllegalStateException("database down"));
        scheduler().catchUp();
        verify(effects, never()).catchUp(any());
    }

    @Test
    @DisplayName("review of #1739 (privacy): a failure is logged by exception type and staff id, never its message")
    void failureLogNamesTheTypeAndTheStaffOnly() {
        UUID staffId = UUID.randomUUID();
        when(staffRepository.findNoLongerActiveWithWorkLeft(any(), any(), any(), any())).thenReturn(List.of(staffId));
        String detail = "duplicate key value violates unique constraint, Key (phone)=(+226 00 00 00 00)";
        when(effects.catchUp(staffId)).thenThrow(new DataIntegrityViolationException(detail));
        Logger logger = (Logger) LoggerFactory.getLogger(StaffDeactivationCatchUpScheduler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            scheduler().pass();
            when(staffRepository.findNoLongerActiveWithWorkLeft(any(), any(), any(), any()))
                .thenThrow(new DataIntegrityViolationException(detail));
            scheduler().catchUp();
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list).hasSize(2);
        assertThat(appender.list).allSatisfy(event -> {
            assertThat(event.getFormattedMessage()).doesNotContain("phone").doesNotContain("+226");
            assertThat(event.getThrowableProxy()).isNull();
        });
        assertThat(appender.list.get(0).getFormattedMessage())
            .contains(staffId.toString()).contains(DataIntegrityViolationException.class.getName());
        assertThat(appender.list.get(1).getFormattedMessage()).contains(DataIntegrityViolationException.class.getName());
    }
}
