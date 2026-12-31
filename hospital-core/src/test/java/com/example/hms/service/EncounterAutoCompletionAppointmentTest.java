package com.example.hms.service;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.model.Appointment;
import com.example.hms.model.Encounter;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.service.scheduling.PatientRecallService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * QA r127 A-18: a visit closed with its stay left its appointment « Arrivé(e) » on the patient's portal. The
 * appointment the patient had arrived for is completed with the visit, as the desk's checkout does.
 */
@ExtendWith(MockitoExtension.class)
class EncounterAutoCompletionAppointmentTest {

    @Mock private EncounterRepository encounters;
    @Mock private PatientTrackerEventPublisher tracker;
    @Mock private AuditEventLogService audit;
    @Mock private ApplicationEventPublisher events;
    @Mock private AppointmentRepository appointments;
    @Mock private PatientRecallService recalls;

    private EncounterAutoCompletionService service;

    @BeforeEach
    void setUp() {
        service = new EncounterAutoCompletionService(encounters, tracker, audit, events);
        service.setAppointmentRepository(appointments);
        service.setRecallService(recalls);
    }

    private static Encounter visitWith(AppointmentStatus status) {
        Appointment appointment = new Appointment();
        appointment.setId(UUID.randomUUID());
        appointment.setStatus(status);
        Encounter visit = new Encounter();
        visit.setAppointment(appointment);
        return visit;
    }

    @Test
    @DisplayName("arrived or in progress: the appointment is completed, and the recall it answered with it")
    void anAttendedAppointmentIsCompletedWithItsVisit() {
        for (AppointmentStatus arrived : new AppointmentStatus[] {AppointmentStatus.CHECKED_IN, AppointmentStatus.IN_PROGRESS}) {
            Encounter visit = visitWith(arrived);

            service.completeAppointmentOf(visit);

            assertThat(visit.getAppointment().getStatus()).as(arrived.name()).isEqualTo(AppointmentStatus.COMPLETED);
            verify(appointments).save(visit.getAppointment());
            verify(recalls).completeRecallsOf(visit.getAppointment().getId());
        }
    }

    @Test
    @DisplayName("any other status, or no appointment: nothing is rewritten")
    void anAppointmentInAnotherStatusIsLeftAlone() {
        for (AppointmentStatus other : new AppointmentStatus[] {AppointmentStatus.CANCELLED, AppointmentStatus.NO_SHOW,
                AppointmentStatus.COMPLETED, AppointmentStatus.SCHEDULED}) {
            Encounter visit = visitWith(other);
            service.completeAppointmentOf(visit);
            assertThat(visit.getAppointment().getStatus()).isEqualTo(other);
        }
        service.completeAppointmentOf(new Encounter());
        service.completeAppointmentOf(null);

        verify(appointments, never()).save(any());
    }
}
