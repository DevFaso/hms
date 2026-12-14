package com.example.hms.enums;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static com.example.hms.enums.RoiDueStatus.DUE_SOON;
import static com.example.hms.enums.RoiDueStatus.ON_TRACK;
import static com.example.hms.enums.RoiDueStatus.OVERDUE;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("RoiDueStatus: where an open request stands against its internal target")
class RoiDueStatusTest {

    private static final LocalDate DUE = LocalDate.of(2026, 12, 30);

    private static RoiDueStatus on(LocalDate today) {
        return RoiDueStatus.of(RoiRequestStatus.PENDING, DUE, today);
    }

    @Test
    @DisplayName("J-8 is on track, J-7 is due soon, the due day is due soon, J+1 is overdue")
    void boundaries() {
        assertThat(on(DUE.minusDays(8))).isEqualTo(ON_TRACK);
        assertThat(on(DUE.minusDays(7))).isEqualTo(DUE_SOON);
        assertThat(on(DUE.minusDays(1))).isEqualTo(DUE_SOON);
        assertThat(on(DUE)).isEqualTo(DUE_SOON);
        assertThat(on(DUE.plusDays(1))).isEqualTo(OVERDUE);
        assertThat(on(DUE.plusDays(90))).isEqualTo(OVERDUE);
    }

    @Test
    @DisplayName("a closed request is never overdue, however old its target")
    void closedRequestsHaveNoStatus() {
        for (RoiRequestStatus closed : new RoiRequestStatus[] {
                RoiRequestStatus.FULFILLED, RoiRequestStatus.DENIED, RoiRequestStatus.CANCELLED}) {
            assertThat(RoiDueStatus.of(closed, DUE, DUE.plusDays(60))).isNull();
        }
    }

    @Test
    @DisplayName("a legacy row without a target has no status")
    void noTargetNoStatus() {
        assertThat(RoiDueStatus.of(RoiRequestStatus.PENDING, null, DUE)).isNull();
    }
}
