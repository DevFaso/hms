package com.example.hms.utility;

import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * What day it is AT a hospital.
 *
 * <p>QA D842: the invoice-date check compared against the server's day plus
 * one day of grace, so an invoice could carry tomorrow's date. The grace
 * existed because the server's clock is not the hospital's: a clerk ahead of
 * UTC could be refused today's date near midnight. The right answer is the
 * hospital's own calendar day: the hospital's time zone when it names one
 * (V349), else its organisation's (an IANA id such as
 * {@code Africa/Ouagadougou}), else the server's zone.
 * An unparseable zone falls back the same way rather than failing a write.
 */
public final class HospitalCalendar {

    private HospitalCalendar() {
    }

    /** The hospital's zone, or the clock's when the hospital names none (or an invalid one). */
    public static ZoneId zoneOf(Hospital hospital, Clock clock) {
        // V349 (QA r65 D2501): the hospital's own zone first, then its organisation's.
        String own = hospital != null ? hospital.getTimeZone() : null;
        if (own != null && !own.isBlank()) {
            return zoneOf(own, clock);
        }
        Organization organization = hospital != null ? hospital.getOrganization() : null;
        return zoneOf(organization != null ? organization.getDefaultTimezone() : null, clock);
    }

    /**
     * QA D1121: the same rule for a zone id already read as a value
     * ({@code HospitalRepository.findTimezoneIdById}), for callers with no
     * persistence context: blank or unparseable falls back to the clock's.
     */
    public static ZoneId zoneOf(String id, Clock clock) {
        if (id != null && !id.isBlank()) {
            try {
                return ZoneId.of(id.trim());
            } catch (DateTimeException invalid) {
                // A free-text zone typed at onboarding: use the server's.
                return clock.getZone();
            }
        }
        return clock.getZone();
    }

    /** Today's date at this hospital. */
    public static LocalDate today(Hospital hospital, Clock clock) {
        return LocalDate.now(clock.withZone(zoneOf(hospital, clock)));
    }

    /** Today's date at this hospital, on the system clock. */
    public static LocalDate today(Hospital hospital) {
        return today(hospital, Clock.systemDefaultZone());
    }

    /** The hospital's day of a stored (server) time. */
    public static LocalDate dayOf(java.time.LocalDateTime serverTime, Hospital hospital) {
        return serverTime.atZone(ZoneId.systemDefault())
            .withZoneSameInstant(zoneOf(hospital, Clock.systemDefaultZone())).toLocalDate();
    }

    /**
     * The wall-clock time at this hospital, on the system clock: whether a
     * visit has started, or a slot is in the past, is judged on it (QA D978,
     * D946).
     */
    public static java.time.LocalDateTime now(Hospital hospital) {
        Clock clock = Clock.systemDefaultZone();
        return java.time.LocalDateTime.now(clock.withZone(zoneOf(hospital, clock)));
    }
}
