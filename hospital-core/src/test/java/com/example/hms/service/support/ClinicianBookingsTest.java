package com.example.hms.service.support;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.model.Appointment;
import com.example.hms.model.Hospital;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.service.AppointmentSlotRules;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Review of #1788: a booking at another hospital, as the time it takes on this hospital's clock. */
@DisplayName("A clinician's time taken at another hospital")
class ClinicianBookingsTest {

    private final AppointmentRepository appointments = mock(AppointmentRepository.class);
    private final UUID clinician = UUID.randomUUID();
    private final UUID visit = UUID.randomUUID();

    private static Hospital in(String zone) {
        Hospital hospital = new Hospital();
        hospital.setTimeZone(zone);
        return hospital;
    }

    private void booked(LocalDateTime start, LocalDateTime end, String there, String here) {
        when(appointments.findOfSamePersonElsewhere(eq(clinician), any(), any())).thenAnswer(asked -> {
            LocalDate from = asked.getArgument(1);
            LocalDate to = asked.getArgument(2);
            LocalDate on = start.toLocalDate();
            return on.isBefore(from) || on.isAfter(to) ? List.of() : List.<Object[]>of(new Object[]{visit, on,
                start.toLocalTime(), end.toLocalTime(), AppointmentStatus.CONFIRMED, in(there), in(here)});
        });
    }

    private boolean refused(LocalDateTime start, UUID moved) {
        List<Appointment> taken = ClinicianBookings.onDay(appointments, clinician, start.toLocalDate(), moved);
        return AppointmentSlotRules.overlapsHeldSlot(taken, moved, start, start.plusMinutes(15));
    }

    /** Paris goes back from 03:00 to 02:00 on 25 October 2026: 00:45-01:15 UTC is 02:45 to 02:15 there. */
    @ParameterizedTest(name = "{0} refused: {1}")
    @CsvSource({"01:45, false", "02:00, true", "02:45, true", "03:00, false"})
    @DisplayName("the night this clock goes back, both passes of the hour are taken")
    void whenThisClockGoesBack(LocalTime asked, boolean refused) {
        booked(LocalDateTime.of(2026, 10, 25, 0, 45), LocalDateTime.of(2026, 10, 25, 1, 15), "UTC", "Europe/Paris");
        assertThat(refused(LocalDateTime.of(LocalDate.of(2026, 10, 25), asked), null)).isEqualTo(refused);
    }

    /** The change is at 01:00 UTC: a visit that ends then, one that begins then, one on each side of it. */
    @ParameterizedTest(name = "{0}-{1} UTC takes {2}: {3}")
    @CsvSource({
        "00:45, 01:00, 02:30, false", "00:45, 01:00, 02:45, true", "00:45, 01:00, 03:00, false",
        "01:00, 01:15, 01:45, false", "01:00, 01:15, 02:00, true", "01:00, 01:15, 02:15, false",
        "00:30, 00:45, 02:30, true", "00:30, 00:45, 02:45, false",
        "01:15, 01:30, 02:15, true", "01:15, 01:30, 02:30, false"})
    @DisplayName("a visit that only touches the change takes its own time and no more")
    void atTheVeryChange(LocalTime from, LocalTime to, LocalTime asked, boolean refused) {
        LocalDate night = LocalDate.of(2026, 10, 25);
        booked(LocalDateTime.of(night, from), LocalDateTime.of(night, to), "UTC", "Europe/Paris");
        assertThat(refused(LocalDateTime.of(night, asked), null)).isEqualTo(refused);
    }

    /** Paris goes forward from 02:00 to 03:00 on 29 March 2026, at 01:00 UTC. */
    @ParameterizedTest(name = "{0}-{1} UTC takes {2}: {3}")
    @CsvSource({"00:45, 01:00, 01:45, true", "00:45, 01:00, 03:00, false", "01:00, 01:15, 03:00, true",
        "00:45, 01:15, 01:45, true", "00:45, 01:15, 03:00, true", "00:45, 01:15, 03:15, false"})
    @DisplayName("the night this clock goes forward")
    void whenThisClockGoesForward(LocalTime from, LocalTime to, LocalTime asked, boolean refused) {
        LocalDate night = LocalDate.of(2026, 3, 29);
        booked(LocalDateTime.of(night, from), LocalDateTime.of(night, to), "UTC", "Europe/Paris");
        assertThat(refused(LocalDateTime.of(night, asked), null)).isEqualTo(refused);
    }

    /** 02:15-02:45 in Paris that night is 00:15-00:45 or 01:15-01:45 UTC. */
    @ParameterizedTest(name = "{0} refused: {1}")
    @CsvSource({"00:00, false", "00:15, true", "01:30, true", "01:45, false"})
    @DisplayName("the night their clock goes back, either pass may be meant")
    void whenTheirClockGoesBack(LocalTime asked, boolean refused) {
        booked(LocalDateTime.of(2026, 10, 25, 2, 15), LocalDateTime.of(2026, 10, 25, 2, 45), "Europe/Paris", "UTC");
        assertThat(refused(LocalDateTime.of(LocalDate.of(2026, 10, 25), asked), null)).isEqualTo(refused);
    }

    /** 01:30-02:00 in Paris that night is 23:30-00:00 UTC; the hour shown twice starts at 00:00 UTC. */
    @ParameterizedTest(name = "{0} refused: {1}")
    @CsvSource({"00:00, false", "00:45, false"})
    @DisplayName("a visit that ends as their hour shown twice begins is over before it")
    void whenItEndsAsTheirClockShowsTheHourTwice(LocalTime asked, boolean refused) {
        booked(LocalDateTime.of(2026, 10, 25, 1, 30), LocalDateTime.of(2026, 10, 25, 2, 0), "Europe/Paris", "UTC");
        assertThat(refused(LocalDateTime.of(LocalDate.of(2026, 10, 25), asked), null)).isEqualTo(refused);
        assertThat(refused(LocalDateTime.of(2026, 10, 24, 23, 30), null)).isTrue();
    }

    @Test
    @DisplayName("a visit dated two days later there is on this day here")
    void twoDatesAway() {
        // Wednesday 00:30 in Kiritimati (+14) is Monday 23:30 in Pago Pago (-11).
        booked(LocalDateTime.of(2026, 7, 15, 0, 30), LocalDateTime.of(2026, 7, 15, 1, 0), "Pacific/Kiritimati", "Pacific/Pago_Pago");
        assertThat(refused(LocalDateTime.of(2026, 7, 13, 23, 30), null)).isTrue();
        assertThat(refused(LocalDateTime.of(2026, 7, 13, 23, 0), null)).isFalse();
    }

    @Test
    @DisplayName("a visit moved from the other hospital does not take its own time")
    void theVisitBeingMoved() {
        booked(LocalDateTime.of(2026, 7, 15, 9, 0), LocalDateTime.of(2026, 7, 15, 9, 30), "UTC", "UTC");
        assertThat(refused(LocalDateTime.of(2026, 7, 15, 9, 15), null)).isTrue();
        assertThat(refused(LocalDateTime.of(2026, 7, 15, 9, 15), UUID.randomUUID())).isTrue();
        assertThat(refused(LocalDateTime.of(2026, 7, 15, 9, 15), visit)).isFalse();
    }
}
