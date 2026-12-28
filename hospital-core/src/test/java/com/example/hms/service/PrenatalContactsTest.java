package com.example.hms.service;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.EncounterType;
import com.example.hms.model.Appointment;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** QA r125 I-02: which appointments and visits the prenatal calendar counts as antenatal contacts held. */
@DisplayName("QA r125 I-02: the antenatal contacts held, walk-in visits included")
class PrenatalContactsTest {

    private static final LocalDate LMP = LocalDate.of(2023, 10, 16);
    private static final LocalDate TODAY = LocalDate.of(2024, 4, 1);

    private static Appointment appointment(LocalDate day, AppointmentStatus status, String reason) {
        Appointment appointment = Appointment.builder().appointmentDate(day).startTime(LocalTime.of(9, 0))
            .endTime(LocalTime.of(9, 30)).status(status).reason(reason).build();
        appointment.setId(UUID.randomUUID());
        return appointment;
    }

    private static Encounter visit(LocalDateTime at, EncounterStatus status, String deskReason) {
        Encounter visit = new Encounter();
        visit.setEncounterType(EncounterType.CONSULTATION);
        visit.setStatus(status);
        visit.setEncounterDate(at);
        visit.setDeskChiefComplaint(deskReason);
        return visit;
    }

    private static int held(List<Appointment> appointments, List<Encounter> visits) {
        return PrenatalContacts.held(appointments, visits, LMP, TODAY, booking -> null);
    }

    @Test
    @DisplayName("review of #1924: a visit booked under the schedule's antenatal visit type counts, whatever its reason")
    void aVisitBookedUnderTheAntenatalVisitTypeCounts() {
        Appointment booked = appointment(LocalDate.of(2024, 1, 15), AppointmentStatus.CONFIRMED, "Consultation");
        Encounter record = visit(LocalDateTime.of(2024, 1, 15, 9, 5), EncounterStatus.COMPLETED, "Consultation");
        record.setAppointment(booked);

        assertThat(PrenatalContacts.held(List.of(booked), List.of(record), LMP, TODAY, booking -> "CS-CPN")).isEqualTo(1);
        assertThat(held(List.of(booked), List.of(record))).as("no antenatal booking kind: an ordinary visit").isZero();
    }

    @Test
    @DisplayName("review of #1924: two completed antenatal appointments of one day are one contact")
    void twoAppointmentsOfOneDayAreOneContact() {
        Appointment morning = appointment(LocalDate.of(2024, 1, 15), AppointmentStatus.COMPLETED, "CPN");
        Appointment afternoon = appointment(LocalDate.of(2024, 1, 15), AppointmentStatus.COMPLETED, "CPN");
        Encounter record = visit(LocalDateTime.of(2024, 1, 16, 0, 5), EncounterStatus.COMPLETED, "CPN");
        record.setAppointment(afternoon);

        assertThat(held(List.of(morning, afternoon), List.of(record))).isEqualTo(1);
    }

    @Test
    @DisplayName("a walk-in the desk named an antenatal visit, seen and checked out, is one contact")
    void aWalkInAntenatalVisitCounts() {
        assertThat(held(List.of(), List.of(visit(LocalDateTime.of(2024, 3, 28, 9, 15), EncounterStatus.COMPLETED, "CPN"))))
            .isEqualTo(1);
        assertThat(held(List.of(), List.of(visit(LocalDateTime.of(2024, 3, 28, 9, 15), EncounterStatus.COMPLETED, "CPN 2"))))
            .isEqualTo(1);
    }

    @Test
    @DisplayName("a walk-in at an antenatal service counts, whatever the desk wrote")
    void aVisitOfAnAntenatalServiceCounts() {
        Encounter visit = visit(LocalDateTime.of(2024, 2, 12, 10, 0), EncounterStatus.COMPLETED, "fatigue");
        visit.setDepartment(Department.builder().name("Consultation prénatale").build());

        assertThat(held(List.of(), List.of(visit))).isEqualTo(1);
    }

    @Test
    @DisplayName("a visit not held, still open, or of another kind is no contact")
    void whatWasNotAnAntenatalVisitHeldDoesNotCount() {
        LocalDateTime at = LocalDateTime.of(2024, 3, 28, 9, 15);
        Encounter postnatal = visit(at.minusDays(9), EncounterStatus.COMPLETED, "CPON");
        Encounter stay = visit(at.minusDays(12), EncounterStatus.COMPLETED, "CPN");
        stay.setAdmissionId(UUID.randomUUID());
        Encounter emergency = visit(at.minusDays(15), EncounterStatus.COMPLETED, "CPN");
        emergency.setEncounterType(EncounterType.EMERGENCY);

        assertThat(held(List.of(), List.of(
            visit(at, EncounterStatus.CANCELLED, "CPN"),
            visit(at.minusDays(1), EncounterStatus.LEFT_WITHOUT_BEING_SEEN, "CPN"),
            visit(at.minusDays(2), EncounterStatus.IN_PROGRESS, "CPN"),
            visit(at.minusDays(3), EncounterStatus.COMPLETED, "Paludisme"),
            visit(at.minusDays(4), EncounterStatus.COMPLETED, "CPN annulée"),
            visit(at.minusDays(5), EncounterStatus.COMPLETED, null),
            postnatal, stay, emergency))).isZero();
    }

    @Test
    @DisplayName("a visit of an earlier pregnancy, or dated after today, is no contact of this one")
    void onlyThisPregnancy() {
        assertThat(held(List.of(), List.of(
            visit(LMP.minusDays(1).atTime(9, 0), EncounterStatus.COMPLETED, "CPN"),
            visit(TODAY.plusDays(1).atTime(9, 0), EncounterStatus.COMPLETED, "CPN")))).isZero();
        assertThat(held(List.of(), List.of(
            visit(LMP.atTime(9, 0), EncounterStatus.COMPLETED, "CPN"),
            visit(TODAY.atTime(9, 0), EncounterStatus.COMPLETED, "CPN")))).isEqualTo(2);
    }

    @Test
    @DisplayName("a completed appointment and the visit that records it are one contact, not two")
    void aBookedVisitIsCountedOnce() {
        Appointment booked = appointment(LocalDate.of(2024, 1, 15), AppointmentStatus.COMPLETED, "CPN");
        Encounter record = visit(LocalDateTime.of(2024, 1, 15, 9, 5), EncounterStatus.COMPLETED, "CPN");
        record.setAppointment(booked);
        // The record of a booked visit closed after midnight is still that appointment's.
        Encounter late = visit(LocalDateTime.of(2024, 1, 16, 0, 10), EncounterStatus.COMPLETED, "CPN");
        late.setAppointment(booked);

        assertThat(held(List.of(booked), List.of(record, late))).isEqualTo(1);
    }

    @Test
    @DisplayName("a booked antenatal visit held while its appointment was never marked completed is a contact")
    void aHeldVisitWhoseAppointmentStayedOpenCounts() {
        Appointment booked = appointment(LocalDate.of(2024, 1, 15), AppointmentStatus.CONFIRMED, "CPN");
        Encounter record = visit(LocalDateTime.of(2024, 1, 15, 9, 5), EncounterStatus.COMPLETED, null);
        record.setAppointment(booked);

        assertThat(held(List.of(booked), List.of(record))).isEqualTo(1);
    }

    @Test
    @DisplayName("one day holds one contact: a walk-in beside a completed appointment, or two records of a day")
    void oneContactADay() {
        Appointment booked = appointment(LocalDate.of(2024, 1, 15), AppointmentStatus.COMPLETED, "CPN");
        Encounter sameDay = visit(LocalDateTime.of(2024, 1, 15, 15, 0), EncounterStatus.COMPLETED, "CPN");
        Encounter twiceA = visit(LocalDateTime.of(2024, 2, 20, 8, 0), EncounterStatus.COMPLETED, "CPN");
        Encounter twiceB = visit(LocalDateTime.of(2024, 2, 20, 11, 0), EncounterStatus.COMPLETED, "CPN");

        assertThat(held(List.of(booked), List.of(sameDay, twiceA, twiceB))).isEqualTo(2);
    }

    @Test
    @DisplayName("appointments count as before: completed antenatal ones of this pregnancy only (QA D1031)")
    void appointmentsCountAsBefore() {
        assertThat(held(List.of(
            appointment(LocalDate.of(2023, 11, 20), AppointmentStatus.COMPLETED, "CPN"),
            appointment(LocalDate.of(2024, 1, 15), AppointmentStatus.COMPLETED, "CPN"),
            appointment(LocalDate.of(2024, 2, 5), AppointmentStatus.COMPLETED, "Consultation"),
            appointment(LocalDate.of(2024, 3, 5), AppointmentStatus.CANCELLED, "CPN"),
            appointment(LocalDate.of(2024, 4, 22), AppointmentStatus.SCHEDULED, "CPN"),
            appointment(LocalDate.of(2023, 9, 1), AppointmentStatus.COMPLETED, "CPN")), List.of())).isEqualTo(2);
    }
}
