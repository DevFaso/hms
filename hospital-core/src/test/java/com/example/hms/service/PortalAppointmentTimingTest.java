package com.example.hms.service;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.model.Hospital;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PortalAppointmentTimingTest {
    @Test
    void futureMeansAfterTheStartAtTheHospitalAndNotArrivedOrClosed() {
        var hospital = new Hospital();
        hospital.setTimeZone("Africa/Ouagadougou");
        var clock = Clock.fixed(Instant.parse("2026-12-15T10:00:00Z"), ZoneOffset.UTC);
        var appointment = AppointmentResponseDTO.builder()
            .appointmentDate(LocalDate.of(2026, 12, 15)).startTime(LocalTime.of(11, 0))
            .status(AppointmentStatus.SCHEDULED).build();
        assertThat(PortalAppointmentTiming.isUpcoming(appointment, hospital, clock)).isTrue();
        appointment.setCheckedInAt(java.time.LocalDateTime.of(2026, 12, 15, 9, 30));
        assertThat(PortalAppointmentTiming.isUpcoming(appointment, hospital, clock)).isFalse();
        appointment.setCheckedInAt(null);
        for (var status : new AppointmentStatus[]{AppointmentStatus.CHECKED_IN, AppointmentStatus.IN_PROGRESS,
                AppointmentStatus.COMPLETED, AppointmentStatus.CANCELLED, AppointmentStatus.NO_SHOW}) {
            appointment.setStatus(status);
            assertThat(PortalAppointmentTiming.isUpcoming(appointment, hospital, clock)).isFalse();
        }
        appointment.setStatus(AppointmentStatus.CONFIRMED);
        appointment.setStartTime(LocalTime.of(10, 0));
        assertThat(PortalAppointmentTiming.isUpcoming(appointment, hospital, clock)).isFalse();
        appointment.setStartTime(LocalTime.of(9, 0));
        assertThat(PortalAppointmentTiming.isUpcoming(appointment, hospital, clock)).isFalse();
        hospital.setTimeZone("Africa/Nairobi");
        appointment.setStartTime(LocalTime.of(12, 0));
        assertThat(PortalAppointmentTiming.isUpcoming(appointment, hospital, clock)).isFalse();
    }
}
