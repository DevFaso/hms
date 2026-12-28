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
    @Mock private com.example.hms.repository.StaffRepository staffRepository;
    @Mock private com.example.hms.repository.StaffShiftRepository shiftRepository;
    @Mock private com.example.hms.repository.HospitalRepository hospitalRepository;
    @Mock private com.example.hms.repository.StaffAvailabilityRepository dayRepository;

    private StaffDeactivationEffects effects;
    private Staff staff;
    private Appointment visit;
    private SessionTemplate template;
    private AppointmentSlot open;
    private AppointmentSlot held;
    private Hospital hospital;

    @BeforeEach
    void setUp() {
        effects = new StaffDeactivationEffects(appointmentRepository, slotRepository, templateRepository,
            staffRepository, shiftRepository, hospitalRepository, dayRepository);
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        staff = Staff.builder().hospital(hospital).build();
        staff.setId(UUID.randomUUID());
        when(staffRepository.findHospitalIdNow(any())).thenReturn(java.util.Optional.of(hospital.getId()));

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
            .findUpcomingForStaff(eq(staff.getId()), eq(hospital.getId()), any(LocalDate.class), any(LocalTime.class),
                anyCollection()))
            .thenReturn(List.of(visit));
        when(templateRepository.findByStaff_IdAndHospital_IdAndActiveTrue(staff.getId(), hospital.getId()))
            .thenReturn(List.of(template));
        when(slotRepository.findByStaff_IdAndHospital_IdAndStartAtAfterAndStatusInOrderByStartAtAsc(
            eq(staff.getId()), eq(hospital.getId()), any(LocalDateTime.class), anyCollection()))
            .thenReturn(List.of(open, held));
        shift = com.example.hms.model.StaffShift.builder().staff(staff).hospital(hospital)
            .shiftDate(LocalDate.now().plusDays(3)).startTime(LocalTime.of(7, 0)).endTime(LocalTime.of(15, 0)).build();
        shift.setId(UUID.randomUUID());
        when(shiftRepository.findUpcomingScheduled(eq(staff.getId()), eq(hospital.getId()), any(LocalDate.class),
            any(LocalTime.class))).thenReturn(List.of(shift));
    }

    private com.example.hms.model.StaffShift shift;

    @Test
    @DisplayName("QA r112 R112-03: a deactivation cancels the shifts still to come, and the preview counts them first")
    void applyCancelsUpcomingShifts() {
        StaffDeactivationImpactDTO preview = effects.preview(staff);
        assertThat(preview.getFutureShifts()).isEqualTo(1);
        assertThat(preview.getShifts()).extracting(StaffDeactivationImpactDTO.ShiftItem::getDate)
            .containsExactly(shift.getShiftDate());
        verify(shiftRepository, never()).cancelUpcomingScheduled(any(), any(), any(), any(), any(), any());

        StaffDeactivationImpactDTO impact = effects.apply(staff);

        verify(shiftRepository).cancelUpcomingScheduled(eq(staff.getId()), eq(hospital.getId()), any(LocalDate.class),
            any(LocalTime.class), eq(StaffDeactivationEffects.SHIFT_CANCELLED_REASON), any(LocalDateTime.class));
        verify(shiftRepository, never()).saveAll(any());
        assertThat(impact.getFutureShifts()).isEqualTo(1);
    }

    @Test
    @DisplayName("the hours the rota wrote for a shift a deactivation cancels go with it; the hospital's own stay")
    void applyReconcilesTheDaysOfTheShiftsItCancels() {
        com.example.hms.model.StaffAvailability written = com.example.hms.model.StaffAvailability.builder()
            .date(shift.getShiftDate()).availableFrom(LocalTime.of(7, 0)).availableTo(LocalTime.of(15, 0))
            .writtenForShift(true).build();
        written.setId(UUID.randomUUID());
        when(dayRepository.findByStaff_IdAndHospital_IdAndDate(staff.getId(), hospital.getId(), shift.getShiftDate()))
            .thenReturn(java.util.Optional.of(written));
        // After the cancellation, no shift is left on that day.
        when(shiftRepository.findLiveShiftsOfDay(staff.getId(), hospital.getId(), shift.getShiftDate()))
            .thenReturn(List.of());

        effects.apply(staff);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(shiftRepository, dayRepository);
        order.verify(shiftRepository).cancelUpcomingScheduled(any(), any(), any(), any(), any(), any());
        order.verify(dayRepository).delete(written);

        // A day the hospital entered itself: left as it is.
        com.example.hms.model.StaffAvailability own = com.example.hms.model.StaffAvailability.builder()
            .date(shift.getShiftDate()).availableFrom(LocalTime.of(7, 0)).availableTo(LocalTime.of(15, 0)).build();
        own.setId(UUID.randomUUID());
        org.mockito.Mockito.clearInvocations(dayRepository);
        when(dayRepository.findByStaff_IdAndHospital_IdAndDate(staff.getId(), hospital.getId(), shift.getShiftDate()))
            .thenReturn(java.util.Optional.of(own));
        effects.apply(staff);
        verify(dayRepository, never()).delete(any(com.example.hms.model.StaffAvailability.class));
        verify(dayRepository, never()).save(any());
    }

    @Test
    @DisplayName("review of #1739: the catch-up loads and locks the row in its own transaction, and spares one reactivated")
    void catchUpWorksOnTheRowItLocked() {
        when(staffRepository.findLockedById(staff.getId())).thenReturn(java.util.Optional.of(staff));
        when(staffRepository.isActivePractitionerNow(staff.getId())).thenReturn(false);

        assertThat(effects.catchUp(staff.getId())).isTrue();
        verify(shiftRepository).cancelUpcomingScheduled(eq(staff.getId()), eq(hospital.getId()), any(LocalDate.class),
            any(LocalTime.class), eq(StaffDeactivationEffects.SHIFT_CANCELLED_REASON), any(LocalDateTime.class));
        verify(staffRepository, never()).findById(any());

        // Reactivated while the sweep waited for the lock: nothing is handed over.
        org.mockito.Mockito.clearInvocations(shiftRepository, slotRepository, templateRepository,
            appointmentRepository);
        when(staffRepository.isActivePractitionerNow(staff.getId())).thenReturn(true);
        assertThat(effects.catchUp(staff.getId())).isFalse();
        verify(shiftRepository, never()).cancelUpcomingScheduled(any(), any(), any(), any(), any(), any());
        verify(slotRepository, never()).blockFreeSlots(any(), any(), any(), any(), any(), any());

        // A row gone meanwhile: nothing.
        UUID gone = UUID.randomUUID();
        when(staffRepository.findLockedById(gone)).thenReturn(java.util.Optional.empty());
        assertThat(effects.catchUp(gone)).isFalse();
    }

    @Test
    @DisplayName("QA r112 R112-03: the shift cancellation is conditional, narrow and held to one hospital")
    void theShiftCancellationIsConditionalAndNarrow() {
        String cancel = queryOf(com.example.hms.repository.StaffShiftRepository.class, "cancelUpcomingScheduled");
        assertThat(cancel).contains("s.hospital.id = :hospitalId")
            .contains("s.status = com.example.hms.enums.StaffShiftStatus.SCHEDULED")
            .contains("s.shiftDate > :today").contains("s.shiftDate = :today AND s.startTime > :time")
            .contains("SET s.status = com.example.hms.enums.StaffShiftStatus.CANCELLED");
        assertThat(queryOf(com.example.hms.repository.StaffShiftRepository.class, "findUpcomingScheduled"))
            .contains("s.hospital.id = :hospitalId").contains("StaffShiftStatus.SCHEDULED")
            .contains("s.shiftDate > :today");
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

        verify(slotRepository).blockFreeSlots(eq(staff.getId()), eq(hospital.getId()), any(LocalDateTime.class),
            eq(StaffDeactivationEffects.FREE), eq(SlotStatus.BLOCKED), eq(StaffDeactivationEffects.BLOCKED_REASON));
        verify(templateRepository).stopActiveTemplates(staff.getId(), hospital.getId());
        verify(appointmentRepository).flagForReassignment(eq(staff.getId()), eq(hospital.getId()), any(LocalDate.class),
            any(LocalTime.class), eq(StaffDeactivationEffects.HANDED_OVER), any(LocalDateTime.class));
        // Review of #1732: nothing is saved back whole from the copies read for the summary.
        verify(slotRepository, never()).saveAll(any());
        verify(templateRepository, never()).saveAll(any());
        verify(appointmentRepository, never()).saveAll(any());
        assertThat(visit.getStatus()).as("the patient is still expected").isEqualTo(AppointmentStatus.SCHEDULED);
        assertThat(impact.getFutureAppointments()).isEqualTo(1);
        assertThat(impact.getActiveTemplates()).isEqualTo(1);
        assertThat(impact.getOpenSlots()).isEqualTo(2);
        assertThat(impact.getAppliedAt()).isNotNull();
    }

    @Test
    @DisplayName("review of #1732: the staff row is locked before anything is read or written")
    void theStaffRowIsLockedFirst() {
        effects.apply(staff);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository, appointmentRepository, slotRepository);
        order.verify(staffRepository).findLockedById(staff.getId());
        order.verify(appointmentRepository)
            .findUpcomingForStaff(eq(staff.getId()), any(), any(LocalDate.class), any(LocalTime.class), anyCollection());
        order.verify(slotRepository).blockFreeSlots(any(), any(), any(), any(), any(), any());
    }

    @Test
    void onlyHandedOverVisitsAndFreeSlotsAreRead() {
        effects.apply(staff);

        verify(appointmentRepository)
            .findUpcomingForStaff(eq(staff.getId()), eq(hospital.getId()), any(LocalDate.class), any(LocalTime.class),
                eq(StaffDeactivationEffects.HANDED_OVER));
        verify(slotRepository).findByStaff_IdAndHospital_IdAndStartAtAfterAndStatusInOrderByStartAtAsc(
            eq(staff.getId()), eq(hospital.getId()), any(LocalDateTime.class), eq(StaffDeactivationEffects.FREE));
        assertThat(StaffDeactivationEffects.HANDED_OVER)
            .doesNotContain(AppointmentStatus.CANCELLED, AppointmentStatus.COMPLETED, AppointmentStatus.NO_SHOW);
        assertThat(StaffDeactivationEffects.FREE).containsExactlyInAnyOrder(SlotStatus.OPEN, SlotStatus.HELD);
    }

    private static String queryOf(Class<?> repository, String method) {
        return java.util.Arrays.stream(repository.getMethods()).filter(m -> m.getName().equals(method)).findFirst()
            .map(m -> m.getAnnotation(org.springframework.data.jpa.repository.Query.class).value()).orElseThrow();
    }

    @Test
    @DisplayName("review of #1732: the writes touch only their own columns, on rows still open or free when they run")
    void theWritesAreConditionalAndNarrow() {
        String flag = queryOf(AppointmentRepository.class, "flagForReassignment");
        assertThat(flag).contains("a.status IN :statuses").contains("a.needsReassignment = false")
            .doesNotContain("a.status =").doesNotContain("a.status=");
        // Review of #1732, round 13: a visit whose time has already passed today is not handed over.
        assertThat(flag).contains(AppointmentRepository.UPCOMING);
        assertThat(AppointmentRepository.UPCOMING).contains("a.appointmentDate > :today")
            .contains("a.appointmentDate = :today").contains("a.startTime >= :nowTime");
        assertThat(queryOf(AppointmentRepository.class, "findUpcomingForStaff")).contains(AppointmentRepository.UPCOMING);
        assertThat(queryOf(AppointmentRepository.class, "findToReassign")).contains(AppointmentRepository.UPCOMING)
            .contains("a.id ASC");
        String block = queryOf(AppointmentSlotRepository.class, "blockFreeSlots");
        assertThat(block).contains("s.status IN :free").contains("s.version = s.version + 1");
        assertThat(queryOf(SessionTemplateRepository.class, "stopActiveTemplates"))
            .contains("SET t.active = false").contains("t.active = true");
    }

    @Test
    @DisplayName("review of #1732: every read and write of the hand-over is held to one hospital")
    void theHandOverIsHeldToOneHospital() {
        assertThat(queryOf(AppointmentRepository.class, "flagForReassignment")).contains("a.hospital.id = :hospitalId");
        assertThat(queryOf(AppointmentRepository.class, "findUpcomingForStaff")).contains("a.hospital.id = :hospitalId");
        assertThat(queryOf(AppointmentSlotRepository.class, "blockFreeSlots")).contains("s.hospital.id = :hospitalId");
        assertThat(queryOf(SessionTemplateRepository.class, "stopActiveTemplates"))
            .contains("t.hospital.id = :hospitalId");
        // Review of #1732: a visit of a practitioner switched off before the hand-over existed is listed too.
        assertThat(queryOf(AppointmentRepository.class, "findToReassign")).contains(AppointmentRepository.PRACTITIONER_GONE)
            .contains("a.hospital.id = :hospitalId");
        assertThat(AppointmentRepository.PRACTITIONER_GONE).contains("s.active = false").contains("u.isActive = false")
            .contains("u.isDeleted = true").contains("asg.active = false").contains("s.hospital.id <> a.hospital.id");
    }

    @Test
    @DisplayName("review of #1732: a staff record moved to another hospital hands over the work it left behind there")
    void aMoveHandsOverTheWorkAtTheHospitalLeft() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        staff.setHospital(other);

        // The preview at the new hospital shows none of the old hospital's work.
        StaffDeactivationImpactDTO preview = effects.preview(staff);
        assertThat(preview.getFutureAppointments()).isZero();
        assertThat(preview.getActiveTemplates()).isZero();
        assertThat(preview.getOpenSlots()).isZero();

        StaffDeactivationImpactDTO handedOver = effects.handOverAt(staff, hospital);
        assertThat(handedOver.getFutureAppointments()).isEqualTo(1);
        verify(slotRepository).blockFreeSlots(eq(staff.getId()), eq(hospital.getId()), any(), any(), any(), any());
        verify(templateRepository).stopActiveTemplates(staff.getId(), hospital.getId());
        verify(appointmentRepository).flagForReassignment(eq(staff.getId()), eq(hospital.getId()), any(), any(), any(),
            any());
        verify(slotRepository, never()).blockFreeSlots(any(), eq(other.getId()), any(), any(), any(), any());
        verify(templateRepository, never()).stopActiveTemplates(any(), eq(other.getId()));
    }

    @Test
    @DisplayName("review of #1732: a batch locks its rows in id order, whatever order it was collected in")
    void aBatchLocksInIdOrder() {
        Staff second = Staff.builder().hospital(hospital).active(false).build();
        second.setId(UUID.randomUUID());
        staff.setActive(false);
        List<Staff> batch = staff.getId().toString().compareTo(second.getId().toString()) < 0
            ? List.of(second, staff, second) : List.of(staff, second, staff);
        Staff first = batch.get(1);
        Staff last = batch.get(0);

        effects.applyToNoLongerActive(batch);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository);
        order.verify(staffRepository).findLockedById(first.getId());
        order.verify(staffRepository).findLockedById(last.getId());
        verify(staffRepository, org.mockito.Mockito.times(1)).findLockedById(last.getId());
    }

    @Test
    @DisplayName("review of #1734: a move committed while the deactivation waited for the lock: the hospital it works at now")
    void theHospitalIsReadUnderTheLock() {
        Hospital moved = new Hospital();
        moved.setId(UUID.randomUUID());
        when(staffRepository.findHospitalIdNow(staff.getId())).thenReturn(java.util.Optional.of(moved.getId()));
        when(hospitalRepository.findById(moved.getId())).thenReturn(java.util.Optional.of(moved));

        effects.apply(staff); // the copy still names the hospital it was loaded with

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository, slotRepository);
        order.verify(staffRepository).findLockedById(staff.getId());
        order.verify(staffRepository).findHospitalIdNow(staff.getId());
        order.verify(slotRepository).blockFreeSlots(eq(staff.getId()), eq(moved.getId()), any(), any(), any(), any());
        verify(slotRepository, never()).blockFreeSlots(any(), eq(hospital.getId()), any(), any(), any(), any());
        verify(templateRepository, never()).stopActiveTemplates(any(), eq(hospital.getId()));
        verify(appointmentRepository, never())
            .flagForReassignment(any(), eq(hospital.getId()), any(), any(), any(), any());
        verify(shiftRepository, never()).cancelUpcomingScheduled(any(), eq(hospital.getId()), any(), any(), any(), any());
    }

    @Test
    @DisplayName("review of #1734: a batch row reactivated while it waited for the lock keeps its work")
    void aBatchRowReactivatedMeanwhileIsLeftAlone() {
        staff.setActive(false);
        when(staffRepository.isActivePractitionerNow(staff.getId())).thenReturn(true);

        effects.applyToNoLongerActive(List.of(staff));

        verify(staffRepository).findLockedById(staff.getId());
        verify(slotRepository, never()).blockFreeSlots(any(), any(), any(), any(), any(), any());
        verify(appointmentRepository, never()).flagForReassignment(any(), any(), any(), any(), any(), any());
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
        verify(appointmentRepository, never()).flagForReassignment(any(), any(), any(), any(), any(), any());
        verify(staffRepository, never()).findLockedById(any());

        user.setActive(false);
        effects.applyToNoLongerActive(List.of(staff));
        verify(appointmentRepository).flagForReassignment(eq(staff.getId()), eq(hospital.getId()), any(LocalDate.class),
            any(LocalTime.class), eq(StaffDeactivationEffects.HANDED_OVER), any(LocalDateTime.class));
        verify(slotRepository).blockFreeSlots(eq(staff.getId()), eq(hospital.getId()), any(), any(), any(), any());
        verify(templateRepository).stopActiveTemplates(staff.getId(), hospital.getId());

        user.setActive(true);
        assignment.setActive(false);
        effects.applyToNoLongerActive(List.of(staff));
        verify(templateRepository, org.mockito.Mockito.times(2)).stopActiveTemplates(staff.getId(), hospital.getId());
    }
}
