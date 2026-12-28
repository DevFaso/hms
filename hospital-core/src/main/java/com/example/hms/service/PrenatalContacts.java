package com.example.hms.service;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.PriceListSystemKey;
import com.example.hms.model.Appointment;
import com.example.hms.model.Encounter;
import com.example.hms.service.billing.ConsultationTariffContext;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * The antenatal contacts already held in a pregnancy, as the prenatal calendar counts them
 * (« contacts held: n, next: n + 1 »). The one place that counts them
 * ({@code PrenatalContactCountGuardTest}).
 *
 * <p>QA r125 I-02: a woman who came without an appointment, was seen by the midwife and checked out, her visit
 * billed as an antenatal consultation, still read « 0 contact, next: 1 »: only completed APPOINTMENTS were counted.
 * A contact is now either:
 * <ul>
 *   <li>a completed appointment the calendar recognises as antenatal
 *       ({@link PrenatalSchedulingServiceImpl#countsAsPrenatalVisit}), as before (QA D1031); or</li>
 *   <li>a visit held and closed ({@link EncounterStatus#COMPLETED}: cancelled and left-without-being-seen are not)
 *       that is an antenatal consultation: its booking is one the calendar recognises, or the consultation fee rule
 *       reads it as one ({@link ConsultationTariffContext}: what the desk named it, or an antenatal service). A
 *       walk-in has no appointment, so the visit is all there is to count.</li>
 * </ul>
 * A visit never counts a second time beside its own appointment, and one day holds one contact: a booked visit and
 * its record, two records or two appointments of the same day, are the same contact. Counting too many would skip
 * a visit.
 *
 * <p>Review of #1924: a visit booked under the schedule's antenatal visit type is billed as one whatever its reason
 * or service, so the fee rule is asked with that booking kind, exactly as billing asks it.
 */
final class PrenatalContacts {

    private PrenatalContacts() {
    }

    /** The contacts held from {@code lmp} to {@code today}, both included. */
    static int held(List<Appointment> appointments, List<Encounter> visits, LocalDate lmp, LocalDate today,
                    Function<Appointment, String> bookingKind) {
        Set<UUID> countedAppointments = new HashSet<>();
        Set<LocalDate> days = new HashSet<>();
        int contacts = 0;
        for (Appointment appointment : appointments) {
            if (PrenatalSchedulingServiceImpl.countsAsPrenatalVisit(appointment)
                    && appointment.getStatus() == AppointmentStatus.COMPLETED
                    && within(appointment.getAppointmentDate(), lmp, today)) {
                if (days.add(appointment.getAppointmentDate())) {
                    contacts++;
                }
                if (appointment.getId() != null) {
                    countedAppointments.add(appointment.getId());
                }
            }
        }
        for (Encounter visit : visits) {
            LocalDate day = visit.getEncounterDate() == null ? null : visit.getEncounterDate().toLocalDate();
            Appointment booking = visit.getAppointment();
            boolean ownAppointmentCounted = booking != null && countedAppointments.contains(booking.getId());
            if (visit.getStatus() == EncounterStatus.COMPLETED && visit.getAdmissionId() == null
                    && within(day, lmp, today) && !ownAppointmentCounted && isAntenatal(visit, bookingKind)
                    && days.add(day)) {
                contacts++;
            }
        }
        return contacts;
    }

    private static boolean within(LocalDate day, LocalDate lmp, LocalDate today) {
        return day != null && day.compareTo(lmp) >= 0 && day.compareTo(today) <= 0;
    }

    private static boolean isAntenatal(Encounter visit, Function<Appointment, String> bookingKind) {
        Appointment booking = visit.getAppointment();
        if (booking != null && PrenatalSchedulingServiceImpl.countsAsPrenatalVisit(booking)) {
            return true;
        }
        String kind = booking == null ? null : bookingKind.apply(booking);
        return ConsultationTariffContext.keysFor(visit, null, kind).contains(PriceListSystemKey.CONSULTATION_PRENATAL);
    }
}
