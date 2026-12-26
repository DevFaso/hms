package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchFunction;
import com.example.hms.payload.dto.watch.WatchOverviewDTO;
import com.example.hms.repository.watch.WatchFindingRepository;
import com.example.hms.repository.watch.WatchFindingRepository.UseRow;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Watch agents: the counts the page shows")
class WatchConsoleServiceTest {

    private static final WatchFunction FUNCTION = WatchFunction.values()[0];

    private final Clock clock = Clock.fixed(Instant.parse("2026-03-02T10:00:00Z"), ZoneOffset.UTC);
    private final WatchFindingRepository repository = mock(WatchFindingRepository.class);
    private final WatchActivityLog activityLog = new WatchActivityLog(clock);
    private final MainWatchAgent mainAgent = new MainWatchAgent(List.of(), repository, activityLog,
        new WatchAgentsProperties(true, Duration.ofSeconds(30), Duration.ofSeconds(8), Duration.ofMinutes(30)), clock,
        mock(PlatformTransactionManager.class));

    @Test
    @SuppressWarnings("unchecked")
    void aSaveThatComesWhileThePageReadsWaitsSoNoUseIsCountedTwice() throws InterruptedException {
        ObjectProvider<WatchActivityLog> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(activityLog);
        WatchConsoleService console = new WatchConsoleService(repository, provider, mock(ObjectProvider.class), clock);
        activityLog.note(FUNCTION, "GET", true, "/any", 200, 5);

        List<UseRow> stored = new CopyOnWriteArrayList<>();
        when(repository.addUses(any(), any(), anyInt())).thenAnswer(call -> {
            stored.add(row(call.getArgument(1), call.getArgument(2)));
            return 1;
        });
        AtomicReference<Thread> saver = new AtomicReference<>();
        // The page has read the unsaved count; a save arrives before it reads the saved one.
        when(repository.usesOn(any())).thenAnswer(call -> {
            saver.set(new Thread(mainAgent::saveUses));
            saver.get().start();
            saver.get().join(400);
            return List.copyOf(stored);
        });

        WatchOverviewDTO overview = console.overview();

        assertThat(overview.functions()).filteredOn(state -> state.function() == FUNCTION)
            .singleElement().satisfies(state -> assertThat(state.usesToday()).isEqualTo(1));
        saver.get().join(5000);
        verify(repository, times(1)).addUses(any(), any(), anyInt());
        assertThat(activityLog.unsavedUses()).isEmpty();
    }

    private static UseRow row(String function, int uses) {
        return new UseRow() {
            @Override
            public String getFunctionCode() {
                return function;
            }

            @Override
            public long getUses() {
                return uses;
            }
        };
    }
}
