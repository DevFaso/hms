package com.example.hms.service.watch;

import com.example.hms.enums.WatchDataCheck;
import com.example.hms.payload.dto.watch.WatchDataCheckDTO;
import com.example.hms.payload.dto.watch.WatchDataCheckDTO.State;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Watch data checks: what the page is told")
class WatchDataCheckStatesTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 24, 10, 0);
    private static final WatchDataCheck CHECK = WatchDataCheck.TRANSFUSED_ABOVE_THE_BAG;

    private final WatchDataCheckRunner runner = mock(WatchDataCheckRunner.class);

    @Test
    void whereNoRoundRunsEveryCheckIsListedAsNotRun() {
        assertThat(WatchDataCheckStates.of(null)).extracting(WatchDataCheckDTO::check)
            .containsExactly(WatchDataCheck.values());
        assertThat(WatchDataCheckStates.of(null)).allSatisfy(state -> {
            assertThat(state.state()).isEqualTo(State.NOT_RUN);
            assertThat(state.ranAt()).isNull();
            assertThat(state.agent()).isEqualTo(state.check().agent());
        });
    }

    @Test
    void aCheckReadWithNothingFoundIsCleanAndOneNotReadYetIsNotRun() {
        ran(new WatchDataCheckResult(CHECK, NOW, false, false, List.of(), false));

        assertThat(state(CHECK).state()).isEqualTo(State.CLEAN);
        assertThat(state(WatchDataCheck.STOCK_BELOW_ZERO).state()).isEqualTo(State.NOT_RUN);
    }

    @Test
    void whatAnInformationCheckListsIsNotedAndNeverFound() {
        UUID medicine = UUID.randomUUID();
        ran(new WatchDataCheckResult(WatchDataCheck.MEDICINE_WITHOUT_STRENGTH, NOW, false, false,
            List.of(new WatchDataCheckRow(medicine, null)), false));

        WatchDataCheckDTO state = state(WatchDataCheck.MEDICINE_WITHOUT_STRENGTH);

        assertThat(state.state()).isEqualTo(State.NOTED);
        assertThat(state.hospitals()).containsExactly(new WatchDataCheckDTO.HospitalRecords(null, 1, List.of(medicine)));
    }

    @Test
    void anInformationCheckThatCouldNotBeReadIsFailedLikeAnyOther() {
        ran(new WatchDataCheckResult(WatchDataCheck.MEDICINE_WITHOUT_STRENGTH, NOW, true, false, List.of(), false));

        assertThat(state(WatchDataCheck.MEDICINE_WITHOUT_STRENGTH).state()).isEqualTo(State.FAILED);
    }

    @Test
    void theRecordsFoundAreCountedByHospital() {
        UUID here = UUID.randomUUID();
        UUID there = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        ran(new WatchDataCheckResult(CHECK, NOW, false, false, List.of(new WatchDataCheckRow(first, here),
            new WatchDataCheckRow(second, there), new WatchDataCheckRow(third, here)), true));

        WatchDataCheckDTO state = state(CHECK);

        assertThat(state.state()).isEqualTo(State.FOUND);
        assertThat(state.found()).isEqualTo(3);
        assertThat(state.more()).isTrue();
        assertThat(state.hospitals()).containsExactly(
            new WatchDataCheckDTO.HospitalRecords(here, 2, List.of(first, third)),
            new WatchDataCheckDTO.HospitalRecords(there, 1, List.of(second)));
    }

    @Test
    void aCheckThatCouldNotBeReadIsNeverShownAsClean() {
        ran(new WatchDataCheckResult(CHECK, NOW, true, false, List.of(), false));

        assertThat(state(CHECK).state()).isEqualTo(State.FAILED);
    }

    @Test
    void aCheckOfSomethingSwitchedOffHereSaysSoAndIsNeverShownAsClean() {
        ran(new WatchDataCheckResult(CHECK, NOW, false, true, List.of(), false));

        assertThat(state(CHECK).state()).isEqualTo(State.OFF);
    }

    @Test
    void whatWasReadTooLongAgoIsNotRunWhateverItFoundThen() {
        ran(new WatchDataCheckResult(CHECK, NOW.minusHours(1), false, false, List.of(), false));

        WatchDataCheckDTO state = state(CHECK);

        assertThat(state.state()).isEqualTo(State.NOT_RUN);
        assertThat(state.ranAt()).isEqualTo(NOW.minusHours(1));
    }

    private void ran(WatchDataCheckResult result) {
        when(runner.results()).thenReturn(List.of(result));
        when(runner.staleBefore()).thenReturn(NOW.minusMinutes(15));
    }

    private WatchDataCheckDTO state(WatchDataCheck check) {
        return WatchDataCheckStates.of(runner).stream().filter(state -> state.check() == check).findFirst().orElseThrow();
    }
}
