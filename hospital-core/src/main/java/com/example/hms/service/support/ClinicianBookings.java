package com.example.hms.service.support;

import com.example.hms.model.Appointment;
import com.example.hms.model.Hospital;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.utility.HospitalTime;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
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
     */
    public static List<Appointment> toBook(StaffRepository records, AppointmentRepository appointments, UUID staffId,
                                           LocalDate day) {
        if (records != null && staffId != null) {
            records.lockAllOfSamePerson(staffId);
        }
        return onDay(appointments, staffId, day);
    }

    /** For a display. The bookings of the clinician of {@code staffId} on {@code day}, by the clock of that record's hospital. */
    public static List<Appointment> onDay(AppointmentRepository appointments, UUID staffId, LocalDate day) {
        List<Appointment> here = appointments.findByStaff_IdAndAppointmentDate(staffId, day);
        List<Object[]> elsewhere = staffId == null || day == null ? List.of()
            : appointments.findOfSamePersonElsewhere(staffId, day.minusDays(1), day.plusDays(1));
        if (elsewhere == null || elsewhere.isEmpty()) {
            return here;
        }
        List<Appointment> all = new ArrayList<>(here);
        for (Object[] row : elsewhere) {
            addTimeOnly(all, (Appointment) row[0], HospitalTime.zoneOf((Hospital) row[1]), day);
        }
        return all;
    }

    private static void addTimeOnly(List<Appointment> all, Appointment booked, ZoneId zone, LocalDate day) {
        if (booked.getStartTime() == null || booked.getAppointmentDate() == null) {
            return;
        }
        ZoneId theirs = HospitalTime.zoneOf(booked.getHospital());
        LocalTime until = booked.getEndTime() != null ? booked.getEndTime() : booked.getStartTime().plusMinutes(1);
        LocalDateTime start = on(booked.getAppointmentDate(), booked.getStartTime(), theirs, zone);
        LocalDateTime end = on(booked.getAppointmentDate(), until, theirs, zone);
        if (!end.isAfter(day.atStartOfDay()) || !start.isBefore(day.plusDays(1).atStartOfDay())) {
            return;
        }
        all.add(Appointment.timeTaken(day,
            start.toLocalDate().isBefore(day) ? LocalTime.MIN : start.toLocalTime(),
            end.toLocalDate().isAfter(day) ? LocalTime.MAX : end.toLocalTime(), booked.getStatus()));
    }

    private static LocalDateTime on(LocalDate day, LocalTime time, ZoneId from, ZoneId to) {
        return LocalDateTime.of(day, time).atZone(from).withZoneSameInstant(to).toLocalDateTime();
    }
}
