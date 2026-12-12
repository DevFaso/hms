package com.example.hms.service.maternity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * QA R97-33: the lag behind the WHO alert line (1 cm/h from 4 cm at the active-phase anchor) is a time,
 * {@code elapsed hours - (dilation - 4)}, at every dilation from 4 to 9 cm (at 10 cm the first stage is over and the line no longer judges it). The expected dilation used to be
 * capped at 10 cm, so from 7 cm up the lag could not reach the four hours of the action line.
 */
class LaborAlertLineLagTest {

    private static final LocalDateTime ANCHOR = LocalDateTime.of(2026, 12, 12, 9, 0);
    /** {@code LaborServiceImpl.ACTION_LINE_LAG_HOURS}, restated: the table below is the rule, not the code. */
    private static final double ACTION_LINE_HOURS = 4.0;

    @ParameterizedTest(name = "{0} cm, {1} min after the anchor: {2} h behind")
    @CsvSource({
        // on the alert line: 1 cm/h from 4 cm
        "4, 0, 0", "5, 60, 0", "6, 120, 0", "7, 180, 0", "8, 240, 0", "9, 300, 0", "10, 360, 0",
        // ahead of it
        "6, 60, -1", "10, 240, -2",
        // between the two lines
        "4, 120, 2", "5, 240, 3", "6, 270, 2.5", "7, 360, 3", "8, 420, 3", "9, 480, 3",
        // on the action line, four hours to the right, at each dilation
        "4, 240, 4", "5, 300, 4", "6, 360, 4", "7, 420, 4", "8, 480, 4", "9, 540, 4",
        // an arrest at 7, 8 or 9 cm keeps falling behind
        "7, 720, 9", "8, 720, 8", "9, 720, 7", "8, 1140, 15",
        // at full dilation the time alone is judged
    })
    void lagIsTheTimeElapsedSinceTheAlertLinePassedTheDilation(int dilation, long minutes, double expectedLag) {
        assertThat(LaborAlertArgs.lagHours(ANCHOR, ANCHOR.plusMinutes(minutes), dilation))
            .isCloseTo(expectedLag, within(1e-9));
    }

    @ParameterizedTest(name = "an arrest at {0} cm reaches the action line")
    @CsvSource({"4", "5", "6", "7", "8", "9"})
    void everyDilationCanReachTheActionLine(int dilation) {
        LocalDateTime twelveHoursOn = ANCHOR.plusHours(12);

        assertThat(LaborAlertArgs.lagHours(ANCHOR, twelveHoursOn, dilation)).isGreaterThanOrEqualTo(ACTION_LINE_HOURS);
    }

    @Test
    void fiveCentimetresThenEightSevenHoursLaterIsThreeHoursBehind() {
        // The r97 record: 5 cm anchors the active phase, 8 cm seven hours later. The alert line passed
        // 8 cm four hours after the anchor, so she is three hours behind it (two were shown).
        assertThat(LaborAlertArgs.lagHours(ANCHOR, ANCHOR.plusHours(7), 8)).isCloseTo(3.0, within(1e-9));
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("at full dilation the first stage is over: the clock of the second stage is never a slow dilation")
    void fullDilationIsNeverBehindTheAlertLine() {
        java.time.LocalDateTime anchor = java.time.LocalDateTime.of(2026, 12, 12, 8, 0);
        // Reached ahead of the line (hour 5), on it (hour 6), and read again hours later.
        for (int hours : new int[] {5, 6, 7, 11, 20}) {
            org.assertj.core.api.Assertions.assertThat(LaborAlertArgs.lagHours(anchor, anchor.plusHours(hours), 10))
                .as("10 cm, " + hours + " h after the anchor").isLessThanOrEqualTo(0.0);
        }
    }
}
