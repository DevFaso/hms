package com.example.hms.service;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.model.Hospital;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.utility.HospitalCalendar;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;

/** Shared definition of a future, not-yet-arrived booking for portal clients. */
public final class PortalAppointmentTiming {
    private static final Set<AppointmentStatus> UPCOMING = EnumSet.of(
        AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED,
        AppointmentStatus.PENDING, AppointmentStatus.RESCHEDULED);

    private PortalAppointmentTiming() {
    }

    public static boolean isUpcoming(AppointmentResponseDTO appointment, Hospital hospital, Clock clock) {
        if (appointment == null || appointment.getStatus() == null || !UPCOMING.contains(appointment.getStatus())
                || appointment.getCheckedInAt() != null
                || appointment.getAppointmentDate() == null || appointment.getStartTime() == null) {
            return false;
        }
        LocalDateTime start = LocalDateTime.of(appointment.getAppointmentDate(), appointment.getStartTime());
        LocalDateTime now = LocalDateTime.now(clock.withZone(HospitalCalendar.zoneOf(hospital, clock)));
        return start.isAfter(now);
    }
}
