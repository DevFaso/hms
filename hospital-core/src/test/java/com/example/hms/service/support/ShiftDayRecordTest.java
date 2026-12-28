package com.example.hms.service.support;

import com.example.hms.model.StaffAvailability;
import com.example.hms.model.StaffShift;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.repository.StaffShiftRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The day record the rota wrote for a shift follows the shifts left on its day; a day the hospital entered is
 * never touched.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("The day record the rota wrote follows the day's shifts")
class ShiftDayRecordTest {

    private static final LocalDate DAY = LocalDate.of(2099, 3, 4);
    private static final UUID STAFF = UUID.randomUUID();
    private static final UUID HOSPITAL = UUID.randomUUID();

    @Mock private StaffShiftRepository shifts;
    @Mock private StaffAvailabilityRepository days;

    private StaffAvailability entered(LocalTime from, LocalTime to, boolean byTheRota) {
        StaffAvailability day = StaffAvailability.builder().date(DAY).availableFrom(from).availableTo(to)
            .dayOff(from == null).writtenForShift(byTheRota).build();
        when(days.findByStaff_IdAndHospital_IdAndDate(STAFF, HOSPITAL, DAY)).thenReturn(Optional.of(day));
        return day;
    }

    private void left(StaffShift... live) {
        when(shifts.findLiveShiftsOfDay(STAFF, HOSPITAL, DAY)).thenReturn(List.of(live));
    }

    private static StaffShift shift(int fromHour, int toHour) {
        return StaffShift.builder().shiftDate(DAY).startTime(LocalTime.of(fromHour, 0))
            .endTime(LocalTime.of(toHour, 0)).build();
    }

    private void reconcile() {
        ShiftDayRecord.reconcile(shifts, days, STAFF, HOSPITAL, DAY);
    }

    @Test
    @DisplayName("the last shift cancelled: the hours written for it go with it (a cancelled night held the day)")
    void theRecordGoesWithTheLastShift() {
        StaffAvailability night = entered(LocalTime.of(22, 0), LocalTime.of(6, 0), true);
        left();

        reconcile();

        verify(days).delete(night);
    }

    @Test
    @DisplayName("hours or a day off the hospital entered are never removed or changed")
    void aDayTheHospitalEnteredIsNeverTouched() {
        entered(LocalTime.of(9, 0), LocalTime.of(17, 0), false);
        reconcile();
        entered(null, null, false);
        reconcile();

        verify(shifts, never()).findLiveShiftsOfDay(any(), any(), any());
        verify(days, never()).delete(any());
        verify(days, never()).save(any());
    }

    @Test
    @DisplayName("no record for the day: nothing is written")
    void noRecordNothingWritten() {
        when(days.findByStaff_IdAndHospital_IdAndDate(STAFF, HOSPITAL, DAY)).thenReturn(Optional.empty());

        reconcile();

        verify(days, never()).save(any());
        verify(days, never()).delete(any());
    }

    @Test
    @DisplayName("one of two shifts cancelled: the day keeps the hours of the one left")
    void theHoursNarrowToTheShiftLeft() {
        StaffAvailability day = entered(LocalTime.of(8, 0), LocalTime.of(18, 0), true);
        left(shift(14, 18));

        reconcile();

        assertThat(day.getAvailableFrom()).isEqualTo(LocalTime.of(14, 0));
        assertThat(day.getAvailableTo()).isEqualTo(LocalTime.of(18, 0));
        verify(days).save(day);
    }

    @Test
    @DisplayName("several shifts: from the first start to the last end, into the next day for a night")
    void theHoursSpanTheShiftsOfTheDay() {
        StaffAvailability day = entered(LocalTime.of(8, 0), LocalTime.of(12, 0), true);
        left(shift(8, 12), shift(14, 18));
        reconcile();
        assertThat(day.getAvailableFrom()).isEqualTo(LocalTime.of(8, 0));
        assertThat(day.getAvailableTo()).isEqualTo(LocalTime.of(18, 0));

        // A morning and the night that ends the next day at 06:00: 08:00 until 06:00, read as the next day.
        left(shift(8, 12), shift(22, 6));
        reconcile();
        assertThat(day.getAvailableFrom()).isEqualTo(LocalTime.of(8, 0));
        assertThat(day.getAvailableTo()).isEqualTo(LocalTime.of(6, 0));
    }

    @Test
    @DisplayName("shifts that reach 24 hours or more from the first start hold a minute less than 24 hours")
    void aSpanOfADayOrMoreStaysStorable() {
        StaffAvailability day = entered(LocalTime.of(6, 0), LocalTime.of(14, 0), true);
        // 06:00-14:00 and 20:00-10:00: two clock times cannot say "until 10:00 the next day" from 06:00.
        left(shift(6, 14), shift(20, 10));
        reconcile();
        assertThat(day.getAvailableFrom()).isEqualTo(LocalTime.of(6, 0));
        assertThat(day.getAvailableTo()).isEqualTo(LocalTime.of(5, 59));

        // Exactly 24 hours (08:00-20:00 and 20:00-08:00): equal times are refused by the record itself.
        left(shift(8, 20), shift(20, 8));
        reconcile();
        assertThat(day.getAvailableFrom()).isEqualTo(LocalTime.of(8, 0));
        assertThat(day.getAvailableTo()).isEqualTo(LocalTime.of(7, 59));
    }

    @Test
    @DisplayName("review of #1872: the morning after is inside the night up to the shift's real end, not the shortened one")
    void theNightReachesItsRealEnd() {
        left(shift(6, 14), shift(20, 10));

        assertThat(ShiftDayRecord.nightReaches(shifts, STAFF, HOSPITAL, DAY, DAY.plusDays(1).atTime(8, 0))).isTrue();
        assertThat(ShiftDayRecord.nightReaches(shifts, STAFF, HOSPITAL, DAY, DAY.plusDays(1).atTime(10, 0))).isTrue();
        assertThat(ShiftDayRecord.nightReaches(shifts, STAFF, HOSPITAL, DAY, DAY.plusDays(1).atTime(10, 1))).isFalse();

        // Day shifts only: nothing reaches the next day.
        left(shift(8, 12), shift(14, 18));
        assertThat(ShiftDayRecord.nightReaches(shifts, STAFF, HOSPITAL, DAY, DAY.plusDays(1).atTime(0, 30))).isFalse();
    }

    @Test
    @DisplayName("hours already those of the shifts: nothing is written")
    void unchangedHoursAreNotSaved() {
        entered(LocalTime.of(8, 0), LocalTime.of(16, 0), true);
        left(shift(8, 16));

        reconcile();

        verify(days, never()).save(any());
        verify(days, never()).delete(any());
    }
}
