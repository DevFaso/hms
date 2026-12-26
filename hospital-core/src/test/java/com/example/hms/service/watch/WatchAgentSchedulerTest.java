package com.example.hms.service.watch;

import jakarta.annotation.PreDestroy;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@DisplayName("Watch agents: the scheduled round")
class WatchAgentSchedulerTest {

    private final MainWatchAgent mainAgent = mock(MainWatchAgent.class);
    private final WatchAgentScheduler scheduler = new WatchAgentScheduler(mainAgent);

    @Test
    void aRoundThatFailsNeverStopsTheScheduler() {
        doThrow(new IllegalStateException("a read failed")).when(mainAgent).round();

        assertThatCode(scheduler::run).doesNotThrowAnyException();
    }

    @Test
    void whatThisInstanceHoldsIsSavedApartFromTheRoundThatOnlyOneInstanceRuns() {
        scheduler.saveMemory();

        verify(mainAgent).saveFailures();
        verify(mainAgent).saveUses();
        verify(mainAgent, never()).round();
    }

    @Test
    void theRoundLeavesTheCountsToTheirOwnSchedule() {
        scheduler.run();

        verify(mainAgent).round();
        verify(mainAgent, never()).saveUses();
    }

    @Test
    void whatCannotBeSavedNeverStopsTheSchedulerNorTheOtherSave() {
        doThrow(new IllegalStateException("the database is away")).when(mainAgent).saveFailures();
        doThrow(new IllegalStateException("the database is away")).when(mainAgent).saveUses();

        assertThatCode(scheduler::saveMemory).doesNotThrowAnyException();
        verify(mainAgent).saveUses();
    }

    @Test
    void theMemoryIsSavedOnEveryInstanceAndOnceMoreWhenTheServerStops() throws NoSuchMethodException {
        Method save = WatchAgentScheduler.class.getMethod("saveMemory");

        assertThat(save.isAnnotationPresent(Scheduled.class)).isTrue();
        assertThat(save.isAnnotationPresent(PreDestroy.class)).isTrue();
        assertThat(save.isAnnotationPresent(SchedulerLock.class)).isFalse();
    }
}
