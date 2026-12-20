package com.example.hms.service;

import com.example.hms.mapper.AppointmentMapper;
import com.example.hms.model.Appointment;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA r111 P3-01: reception's « à réaffecter » list holds the visits of a
 * deactivated practitioner, for the hospital the desk is pinned to only.
 */
@ExtendWith(MockitoExtension.class)
class AppointmentReassignListTest {

    @Mock private AppointmentRepository appointmentRepository;
    @Mock private AppointmentMapper appointmentMapper;
    /** Review of #1732, round 13: the hospital's clock decides which visits are still to come. */
    @Mock private com.example.hms.repository.HospitalRepository hospitalRepository;

    @InjectMocks
    private AppointmentServiceImpl appointmentService;

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
    }

    @Test
    void theListReadsOnlyThePinnedHospitalAndCapsThePage() {
        UUID pinnedHospital = UUID.randomUUID();
        UUID appointmentId = UUID.randomUUID();
        Appointment appointment = new Appointment();
        appointment.setId(appointmentId);
        appointment.setNeedsReassignment(true);
        when(appointmentRepository.findToReassign(
            eq(pinnedHospital), eq(Appointment.REASSIGNABLE), any(), any(), any()))
            .thenReturn(new PageImpl<>(List.of(appointment)));
        when(appointmentMapper.toAppointmentResponseDTO(appointment))
            .thenReturn(AppointmentResponseDTO.builder().id(appointmentId).build());

        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(UUID.randomUUID()).activeHospitalId(pinnedHospital).build());

        assertThat(appointmentService.appointmentsToReassign(0, 500).getContent())
            .extracting(AppointmentResponseDTO::getId).containsExactly(appointmentId);
        // Review of #1732, round 13: only visits still to come at the hospital's clock.
        verify(appointmentRepository).findToReassign(
            eq(pinnedHospital), eq(Appointment.REASSIGNABLE), org.mockito.ArgumentMatchers.notNull(),
            org.mockito.ArgumentMatchers.notNull(), argThat(p -> p.getPageSize() == 100));
    }

    @Test
    void closingAVisitByAnyPathTakesItOffTheList() {
        for (com.example.hms.enums.AppointmentStatus closed : java.util.EnumSet.complementOf(
                java.util.EnumSet.copyOf(Appointment.REASSIGNABLE))) {
            Appointment appointment = new Appointment();
            appointment.setStatus(com.example.hms.enums.AppointmentStatus.CONFIRMED);
            appointment.setNeedsReassignment(true);
            appointment.setReassignmentFlaggedAt(java.time.LocalDateTime.now());

            appointment.setStatus(closed);

            assertThat(appointment.isNeedsReassignment()).as(closed.name()).isFalse();
            assertThat(appointment.getReassignmentFlaggedAt()).as(closed.name()).isNull();
        }
        Appointment stillToCome = new Appointment();
        stillToCome.setStatus(com.example.hms.enums.AppointmentStatus.SCHEDULED);
        stillToCome.setNeedsReassignment(true);
        stillToCome.setStatus(com.example.hms.enums.AppointmentStatus.CONFIRMED);
        assertThat(stillToCome.isNeedsReassignment()).isTrue();
    }

    @Test
    void theListIsEmptyWithoutAHospital() {
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(UUID.randomUUID()).build());

        assertThat(appointmentService.appointmentsToReassign(0, 20)).isEmpty();
        verify(appointmentRepository, never())
            .findToReassign(any(), any(), any(), any(), any());
    }
}
