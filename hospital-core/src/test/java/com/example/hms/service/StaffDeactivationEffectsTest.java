package com.example.hms.service;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.SlotStatus;
import com.example.hms.model.Appointment;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.scheduling.AppointmentSlot;
import com.example.hms.model.scheduling.SessionTemplate;
import com.example.hms.payload.dto.staff.StaffDeactivationImpactDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.scheduling.AppointmentSlotRepository;
import com.example.hms.repository.scheduling.SessionTemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA r111 P3-01: deactivating a practitioner closes their free slots, stops their weekly templates and hands their
 * future visits to reception « à réaffecter », without cancelling any. The preview shows the same and changes nothing.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("QA r111 P3-01: what a deactivation does to the practitioner's future work")
class StaffDeactivationEffectsTest {

    @Mock private AppointmentRepository appointmentRepository;
    @Mock private AppointmentSlotRepository slotRepository;
    @Mock private SessionTemplateRepository templateRepository;

    private StaffDeactivationEffects effects;
    private Staff staff;
    private Appointment visit;
    private SessionTemplate template;
    private AppointmentSlot open;
    private AppointmentSlot held;

    @BeforeEach
    void setUp() {
        effects = new StaffDeactivationEffects(appointmentRepository, slotRepository, templateRepository);
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        staff = Staff.builder().hospital(hospital).build();
        staff.setId(UUID.randomUUID());

        visit = Appointment.builder().staff(staff).hospital(hospital).status(AppointmentStatus.SCHEDULED)
            .appointmentDate(LocalDate.now().plusDays(1)).startTime(LocalTime.of(9, 0)).build();
        visit.setId(UUID.randomUUID());
        template = SessionTemplate.builder().staff(staff).hospital(hospital).dayOfWeek((short) 7)
            .startTime(LocalTime.of(8, 0)).endTime(LocalTime.of(11, 0)).slotMinutes(30)
            .effectiveFrom(LocalDate.now()).active(true).build();
        template.setId(UUID.randomUUID());
        open = slot(SlotStatus.OPEN);
        held = slot(SlotStatus.HELD);
        held.setHeldUntil(LocalDateTime.now().plusMinutes(5));
        held.setHeldByUserId(UUID.randomUUID());

        when(appointmentRepository
            .findByStaff_IdAndAppointmentDateGreaterThanEqualAndStatusInOrderByAppointmentDateAscStartTimeAsc(
                eq(staff.getId()), any(LocalDate.class), anyCollection()))
            .thenReturn(List.of(visit));
        when(templateRepository.findByStaff_IdAndActiveTrue(staff.getId())).thenReturn(List.of(template));
        when(slotRepository.findByStaff_IdAndStartAtAfterAndStatusInOrderByStartAtAsc(
            eq(staff.getId()), any(LocalDateTime.class), anyCollection()))
            .thenReturn(List.of(open, held));
    }

    private AppointmentSlot slot(SlotStatus status) {
        AppointmentSlot slot = AppointmentSlot.builder().staff(staff).status(status)
            .slotDate(LocalDate.now().plusDays(2)).startAt(LocalDateTime.now().plusDays(2)).build();
        slot.setId(UUID.randomUUID());
        return slot;
    }

    @Test
    void applyClosesFreeSlotsStopsTemplatesAndFlagsVisitsWithoutCancellingThem() {
        StaffDeactivationImpactDTO impact = effects.apply(staff);

        assertThat(open.getStatus()).isEqualTo(SlotStatus.BLOCKED);
        assertThat(held.getStatus()).isEqualTo(SlotStatus.BLOCKED);
        assertThat(held.getHeldUntil()).isNull();
        assertThat(held.getHeldByUserId()).isNull();
        assertThat(template.isActive()).isFalse();
        assertThat(visit.isNeedsReassignment()).isTrue();
        assertThat(visit.getReassignmentFlaggedAt()).isNotNull();
        // The patient is still expected: the visit keeps its status.
        assertThat(visit.getStatus()).isEqualTo(AppointmentStatus.SCHEDULED);
        verify(slotRepository).saveAll(List.of(open, held));
        verify(templateRepository).saveAll(List.of(template));
        verify(appointmentRepository).saveAll(List.of(visit));
        assertThat(impact.getFutureAppointments()).isEqualTo(1);
        assertThat(impact.getActiveTemplates()).isEqualTo(1);
        assertThat(impact.getOpenSlots()).isEqualTo(2);
        assertThat(impact.getAppliedAt()).isNotNull();
    }

    @Test
    void onlyHandedOverVisitsAndFreeSlotsAreRead() {
        effects.apply(staff);

        verify(appointmentRepository)
            .findByStaff_IdAndAppointmentDateGreaterThanEqualAndStatusInOrderByAppointmentDateAscStartTimeAsc(
                eq(staff.getId()), any(LocalDate.class), eq(StaffDeactivationEffects.HANDED_OVER));
        verify(slotRepository).findByStaff_IdAndStartAtAfterAndStatusInOrderByStartAtAsc(
            eq(staff.getId()), any(LocalDateTime.class), eq(StaffDeactivationEffects.FREE));
        assertThat(StaffDeactivationEffects.HANDED_OVER)
            .doesNotContain(AppointmentStatus.CANCELLED, AppointmentStatus.COMPLETED, AppointmentStatus.NO_SHOW);
        assertThat(StaffDeactivationEffects.FREE).containsExactlyInAnyOrder(SlotStatus.OPEN, SlotStatus.HELD);
    }

    @Test
    void aSecondDeactivationKeepsTheFirstFlagTime() {
        LocalDateTime first = LocalDateTime.of(2026, 12, 19, 18, 0);
        visit.setNeedsReassignment(true);
        visit.setReassignmentFlaggedAt(first);

        effects.apply(staff);

        assertThat(visit.getReassignmentFlaggedAt()).isEqualTo(first);
    }

    @Test
    void thePreviewDescribesTheSameWorkAndChangesNothing() {
        StaffDeactivationImpactDTO impact = effects.preview(staff);

        assertThat(impact.getFutureAppointments()).isEqualTo(1);
        assertThat(impact.getActiveTemplates()).isEqualTo(1);
        assertThat(impact.getOpenSlots()).isEqualTo(2);
        assertThat(impact.getAppliedAt()).isNull();
        assertThat(impact.getTemplates().get(0).getDayOfWeek()).isEqualTo(7);
        assertThat(open.getStatus()).isEqualTo(SlotStatus.OPEN);
        assertThat(template.isActive()).isTrue();
        assertThat(visit.isNeedsReassignment()).isFalse();
        verify(slotRepository, never()).saveAll(any());
        verify(templateRepository, never()).saveAll(any());
        verify(appointmentRepository, never()).saveAll(any());
    }

    @Test
    void privacyThePreviewNamesNoPatient() {
        StaffDeactivationImpactDTO impact = effects.preview(staff);

        assertThat(java.util.Arrays.stream(StaffDeactivationImpactDTO.AppointmentItem.class.getDeclaredFields())
            .map(java.lang.reflect.Field::getName))
            .noneMatch(name -> name.toLowerCase().contains("patient"));
        assertThat(impact.getAppointments()).hasSize(1);
    }

    @Test
    @DisplayName("review of #1732: a disabled account or retired assignment hands the work over; an active one keeps it")
    void accountOrAssignmentSwitchedOffHandsTheWorkOver() {
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setActive(true);
        staff.setUser(user);
        com.example.hms.model.UserRoleHospitalAssignment assignment = new com.example.hms.model.UserRoleHospitalAssignment();
        assignment.setActive(true);
        staff.setAssignment(assignment);

        effects.applyToNoLongerActive(List.of(staff));

        assertThat(open.getStatus()).as("still active for new work: nothing changes").isEqualTo(SlotStatus.OPEN);
        assertThat(template.isActive()).isTrue();
        assertThat(visit.isNeedsReassignment()).isFalse();
        verify(slotRepository, never()).saveAll(any());

        user.setActive(false);
        effects.applyToNoLongerActive(List.of(staff));

        assertThat(open.getStatus()).isEqualTo(SlotStatus.BLOCKED);
        assertThat(held.getStatus()).isEqualTo(SlotStatus.BLOCKED);
        assertThat(template.isActive()).isFalse();
        assertThat(visit.isNeedsReassignment()).isTrue();
        assertThat(visit.getStatus()).as("handed over, never cancelled").isEqualTo(AppointmentStatus.SCHEDULED);
        LocalDateTime flaggedAt = visit.getReassignmentFlaggedAt();

        user.setActive(true);
        assignment.setActive(false);
        effects.applyToNoLongerActive(List.of(staff));
        assertThat(visit.getReassignmentFlaggedAt()).as("repeating it changes nothing").isEqualTo(flaggedAt);
    }
}
