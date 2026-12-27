package com.example.hms.service.support;

import com.example.hms.model.StaffAvailability;
import com.example.hms.model.StaffShift;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.repository.StaffShiftRepository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The day record (working hours) the rota writes when a shift is planned on a day its hospital has not entered.
 * It belongs to the shifts of that hospital, staff record and date, and follows them: it holds the hours from the
 * first start to the last end of the shifts still on the rota, and goes with the last of them. Before, it kept
 * the hours of the shift that created it for ever: a cancelled 22:00-06:00 night still refused daytime bookings,
 * and nothing could remove it.
 *
 * <p>A day the hospital entered itself (a day off, or its own hours) is never touched: only a record marked
 * {@link StaffAvailability#isWrittenForShift()} is. Every write that ends or changes a shift calls
 * {@link #reconcile} for the days it touched ({@code ShiftDayRecordGuardTest}).
 */
public final class ShiftDayRecord {

    private ShiftDayRecord() {
    }

    /**
     * Whether a shift of {@code date} that is not cancelled runs into the next day up to {@code at} or later. The
     * record's two clock times describe less than 24 hours, so when the day's shifts reach further its end is
     * shortened; the shifts say where the night really ends.
     */
    public static boolean nightReaches(StaffShiftRepository shifts, UUID staffId, UUID hospitalId, LocalDate date,
                                       LocalDateTime at) {
        List<StaffShift> live = shifts.findLiveShiftsOfDay(staffId, hospitalId, date);
        return live != null && live.stream().anyMatch(shift ->
            !StaffShiftRepository.shiftEnd(date, shift.getStartTime(), shift.getEndTime()).isBefore(at));
    }

    /**
     * Brings the day record the rota wrote for {@code date} in line with the shifts of that hospital, staff
     * record and date that are not cancelled. Called after the shift write, in its transaction and under the
     * staff row lock it holds.
     */
    public static void reconcile(StaffShiftRepository shifts, StaffAvailabilityRepository days, UUID staffId,
                                 UUID hospitalId, LocalDate date) {
        if (staffId == null || hospitalId == null || date == null) {
            return;
        }
        Optional<StaffAvailability> entered = days.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, date);
        if (entered.isEmpty() || !entered.get().isWrittenForShift()) {
            return;
        }
        StaffAvailability day = entered.get();
        List<StaffShift> live = shifts.findLiveShiftsOfDay(staffId, hospitalId, date);
        if (live == null || live.isEmpty()) {
            days.delete(day);
            // Removed now: a shift planned on the same day later in this transaction writes a new record.
            days.flush();
            return;
        }
        LocalTime from = null;
        LocalDateTime until = null;
        for (StaffShift shift : live) {
            if (from == null || shift.getStartTime().isBefore(from)) {
                from = shift.getStartTime();
            }
            LocalDateTime end = StaffShiftRepository.shiftEnd(date, shift.getStartTime(), shift.getEndTime());
            if (until == null || end.isAfter(until)) {
                until = end;
            }
        }
        // Hours are two clock times, the end read as the next day when it is not after the start: they describe
        // less than 24 hours. Shifts that together reach further (06:00-14:00 and 20:00-10:00) hold the day
        // from its first start for a minute less than 24 hours; the morning after is answered from the shifts
        // themselves ({@link #nightReaches}), up to the night's real end.
        LocalTime to = until.isBefore(date.atTime(from).plusDays(1)) ? until.toLocalTime() : from.minusMinutes(1);
        if (!from.equals(day.getAvailableFrom()) || !to.equals(day.getAvailableTo())) {
            day.setAvailableFrom(from);
            day.setAvailableTo(to);
            days.save(day);
        }
    }
}
