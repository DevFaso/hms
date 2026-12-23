package com.example.hms.service.support;

import com.example.hms.model.Hospital;
import com.example.hms.utility.HospitalCalendar;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Review of #1767: an act planned for a later day is not part of the visit that is open today. It is neither filed on
 * that visit nor billed at its checkout: it is filed and billed when it is carried out. S1767-1: an imaging order
 * planned for a later day is not billed at that checkout either.
 */
public final class PlannedActs {

    private PlannedActs() {
    }

    /** Whether {@code planned} falls on a later day of the hospital's calendar than {@code at} (both server times). */
    public static boolean onALaterDay(LocalDateTime planned, LocalDateTime at, Hospital hospital) {
        return planned != null && at != null && dayAt(planned, hospital).isAfter(dayAt(at, hospital));
    }

    /** The same for an order planned by its day alone, which is already the hospital's. */
    public static boolean onALaterDay(LocalDate planned, LocalDateTime at, Hospital hospital) {
        return planned != null && at != null && planned.isAfter(dayAt(at, hospital));
    }

    private static LocalDate dayAt(LocalDateTime serverTime, Hospital hospital) {
        return serverTime.atZone(ZoneId.systemDefault())
            .withZoneSameInstant(HospitalCalendar.zoneOf(hospital, Clock.systemDefaultZone())).toLocalDate();
    }
}
