package com.example.hms.service.watch;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DisplayName("Watch agents: the scheduled round")
class WatchAgentSchedulerTest {

    private final MainWatchAgent mainAgent = mock(MainWatchAgent.class);
    private final WatchAgentScheduler scheduler = new WatchAgentScheduler(mainAgent);

    @Test
    void aRoundThatFailsStillSavesTheDaysCounts() {
        doThrow(new IllegalStateException("a read failed")).when(mainAgent).round();

        assertThatCode(scheduler::run).doesNotThrowAnyException();
        verify(mainAgent).saveUses();
    }

    @Test
    void countsThatCannotBeSavedNeverStopTheScheduler() {
        doThrow(new IllegalStateException("the database is away")).when(mainAgent).saveUses();

        assertThatCode(scheduler::run).doesNotThrowAnyException();
        verify(mainAgent).round();
    }
}
