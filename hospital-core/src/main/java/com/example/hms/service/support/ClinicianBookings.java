package com.example.hms.service.support;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.model.Appointment;
import com.example.hms.model.Hospital;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.utility.HospitalTime;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Review of #1788: when a clinician is already booked. A person has one staff record per hospital, and is in one
 * place at a time: a booking under any of their records takes the time, wherever it was made.
 *
 * <p>A booking at another hospital comes back as its time alone, on this hospital's clock: no patient, no place, no
 * id. The time is refused like any other time already taken. Every overlap check reads its bookings here
 * ({@code StaffRecordPerHospitalGuardTest}); a check that a write follows takes the lock of all the person's records
 * ({@link #toBook}).
 */
public final class ClinicianBookings {

    private ClinicianBookings() {
    }

    /**
     * {@link #onDay} for a write that gives the clinician's time: every record of the person is locked first, to the
     * end of the transaction, so two hospitals booking them at once see each other's booking. A check that goes on to
     * write and reads {@link #onDay} fails {@code StaffRecordPerHospitalGuardTest}.
     *
     * @param moved the visit being moved, which never takes its own time, whichever hospital it is moved from; null
     *              for a new booking
     */
    public static List<Appointment> toBook(StaffRepository records, AppointmentRepository appointments, UUID staffId,
                                           LocalDate day, UUID moved) {
        if (records != null && staffId != null) {
            records.lockAllOfSamePerson(staffId);
        }
        return onDay(appointments, staffId, day, moved);
    }

    /**
     * For a display. The bookings of the clinician of {@code staffId} on {@code day}, by the clock of that record's
     * hospital, without the visit {@code moved} when it is at another hospital (one of this hospital keeps its id, and
     * the overlap rule leaves it out).
     */
    public static List<Appointment> onDay(AppointmentRepository appointments, UUID staffId, LocalDate day, UUID moved) {
        List<Appointment> here = appointments.findByStaff_IdAndAppointmentDate(staffId, day);
        // Two days either side: clocks can be 26 hours apart, so a visit of this day can be dated two days away.
        List<Object[]> elsewhere = staffId == null || day == null ? List.of()
            : appointments.findOfSamePersonElsewhere(staffId, day.minusDays(2), day.plusDays(2));
        if (elsewhere == null || elsewhere.isEmpty()) {
            return here;
        }
        List<Appointment> all = new ArrayList<>(here);
        for (Object[] row : elsewhere) {
            if (moved == null || !moved.equals(row[0])) {
                addTimeOnly(all, row, day);
            }
        }
        return all;
    }

    /** One row of {@code findOfSamePersonElsewhere}, as the time it takes on this day here. */
    private static void addTimeOnly(List<Appointment> all, Object[] row, LocalDate day) {
        LocalDate date = (LocalDate) row[1];
        LocalTime from = (LocalTime) row[2];
        if (from == null || date == null) {
            return;
        }
        LocalTime until = row[3] != null ? (LocalTime) row[3] : from.plusMinutes(1);
        ZoneId theirs = HospitalTime.zoneOf((Hospital) row[5]);
        ZoneRules here = HospitalTime.zoneOf((Hospital) row[6]).getRules();
        // An hour their clock shows twice is taken both times: which one was meant is not recorded.
        Instant began = LocalDateTime.of(date, from).atZone(theirs).toInstant();
        Instant ended = endOf(LocalDateTime.of(date, until), theirs);
        LocalDateTime start = LocalDateTime.ofInstant(began, here.getOffset(began));
        // The end is not part of the visit: read on the clock of the moment before it, so one that ends as this clock
        // goes back ends at 03:00, not at the 02:00 it becomes.
        LocalDateTime end = LocalDateTime.ofInstant(ended, here.getOffset(ended.minusNanos(1)));
        ZoneOffsetTransition change = here.nextTransition(began);
        if (change != null && change.isOverlap() && change.getInstant().isBefore(ended)) {
            // This clock goes back meanwhile: the visit takes both passes of the hour, not the reverse of it.
            start = start.isBefore(change.getDateTimeAfter()) ? start : change.getDateTimeAfter();
            end = end.isAfter(change.getDateTimeBefore()) ? end : change.getDateTimeBefore();
        }
        if (!end.isAfter(day.atStartOfDay()) || !start.isBefore(day.plusDays(1).atStartOfDay())) {
            return;
        }
        all.add(Appointment.timeTaken(day,
            start.toLocalDate().isBefore(day) ? LocalTime.MIN : start.toLocalTime(),
            end.toLocalDate().isAfter(day) ? LocalTime.MAX : end.toLocalTime(), (AppointmentStatus) row[4]));
    }

    /**
     * The instant a visit ends on its own clock. In the hour shown twice, the later one, read from the moment before
     * the end: a visit that ends as that hour begins is over before it, not an hour later.
     */
    private static Instant endOf(LocalDateTime until, ZoneId zone) {
        return zone.getRules().getValidOffsets(until).size() < 2 ? until.atZone(zone).toInstant()
            : until.minusNanos(1).atZone(zone).withLaterOffsetAtOverlap().toInstant().plusNanos(1);
    }
}
