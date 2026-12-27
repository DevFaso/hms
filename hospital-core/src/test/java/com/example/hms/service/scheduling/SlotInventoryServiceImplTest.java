package com.example.hms.service.scheduling;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.SlotStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.Appointment;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.scheduling.AppointmentSlot;
import com.example.hms.model.scheduling.SessionTemplate;
import com.example.hms.payload.dto.scheduling.AppointmentSlotDTO;
import com.example.hms.payload.dto.scheduling.SlotGenerationResultDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.scheduling.AppointmentSlotRepository;
import com.example.hms.repository.scheduling.SessionTemplateRepository;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;

/**
 * Slot inventory (P2 #11) — foundation pass.
 *
 * <p>Scheduling could already book an Appointment against an arbitrary
 * (staff, date, time). What nothing could do was answer "when is this clinician
 * next free for a 30-minute follow-up?" — the question that blocks patient
 * self-scheduling, waitlist auto-offer and utilisation reporting alike.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SlotInventoryServiceImplTest {

    @Mock private SessionTemplateRepository templateRepository;
    @Mock private AppointmentSlotRepository slotRepository;
    @Mock private AppointmentRepository appointmentRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private RoleValidator roleValidator;
    @Mock private com.example.hms.repository.UserRepository userRepository;

    /** Fixed instant: holds, the reclaim sweep and the search all read the injected clock. */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 3, 2, 9, 0);
    private static final Clock FIXED =
        Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());

    private SlotInventoryServiceImpl service;

    private UUID hospitalId;
    private Hospital hospital;
    private Staff staff;
    private SessionTemplate template;

    @BeforeEach
    void setUp() {
        service = new SlotInventoryServiceImpl(templateRepository, slotRepository,
            appointmentRepository, patientRepository, assignmentRepository, roleValidator, FIXED, userRepository);

        hospitalId = UUID.randomUUID();
        hospital = Hospital.builder().name("CHU").code("CHU").build();
        hospital.setId(hospitalId);

        staff = Staff.builder().hospital(hospital).name("Dr Kabore").build();
        staff.setId(UUID.randomUUID());

        Department department = new Department();
        department.setId(UUID.randomUUID());

        // Monday clinic, 09:00-12:00, 30-minute slots => 6 slots per Monday.
        template = SessionTemplate.builder()
            .hospital(hospital)
            .department(department)
            .staff(staff)
            .startTime(LocalTime.of(9, 0))
            .endTime(LocalTime.of(12, 0))
            .slotMinutes(30)
            .effectiveFrom(LocalDate.of(2026, 1, 1))
            .active(true)
            .build();
        template.setId(UUID.randomUUID());
        template.setDayOfWeekEnum(DayOfWeek.MONDAY);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(templateRepository.findByHospital_IdAndActiveTrue(hospitalId)).thenReturn(List.of(template));
        when(slotRepository.save(any(AppointmentSlot.class))).thenAnswer(i -> i.getArgument(0));
        when(slotRepository.findFirstByStaff_IdAndStartAt(any(), any())).thenReturn(Optional.empty());
    }

    /** 2026-08-24 is a Monday. */
    private static final LocalDate MONDAY = LocalDate.of(2026, 8, 24);

    @Test
    void generateSlicesTheSessionIntoSlots() {
        SlotGenerationResultDTO result = service.generate(MONDAY, MONDAY);

        // 09:00-12:00 at 30 minutes = 6, and the last one ENDS at 12:00 rather
        // than starting there — a session that runs to noon does not offer a
        // 12:00 appointment.
        assertThat(result.getSlotsCreated()).isEqualTo(6);
        assertThat(result.getTemplatesApplied()).isEqualTo(1);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732: a deactivation that committed after the templates were listed stops generation")
    void generateRechecksThePractitionerAndTemplateUnderTheLock() {
        com.example.hms.repository.StaffRepository staffRepository =
            org.mockito.Mockito.mock(com.example.hms.repository.StaffRepository.class);
        service.setStaffRepository(staffRepository);
        org.mockito.Mockito.lenient().when(staffRepository.belongsToHospitalNow(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        // The listed copies still say active; the database, read under the lock, says the template was stopped.
        when(staffRepository.isActivePractitionerNow(staff.getId())).thenReturn(true);
        when(templateRepository.isActiveForStaffNow(template.getId(), staff.getId())).thenReturn(false);

        assertThat(service.generate(MONDAY, MONDAY).getSlotsCreated()).isZero();
        org.mockito.Mockito.verify(slotRepository, org.mockito.Mockito.never()).save(any());

        when(templateRepository.isActiveForStaffNow(template.getId(), staff.getId())).thenReturn(true);
        when(staffRepository.isActivePractitionerNow(staff.getId())).thenReturn(false);
        assertThat(service.generate(MONDAY, MONDAY).getSlotsCreated()).as("practitioner deactivated meanwhile").isZero();

        when(staffRepository.isActivePractitionerNow(staff.getId())).thenReturn(true);
        assertThat(service.generate(MONDAY, MONDAY).getSlotsCreated()).isEqualTo(6);
        org.mockito.Mockito.verify(staffRepository, org.mockito.Mockito.times(3)).findLockedById(staff.getId());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1739: a practitioner moved to another hospital after the templates were listed gets no slots at the old one")
    void generateRechecksTheHospitalUnderTheLock() {
        com.example.hms.repository.StaffRepository staffRepository =
            org.mockito.Mockito.mock(com.example.hms.repository.StaffRepository.class);
        service.setStaffRepository(staffRepository);
        when(staffRepository.isActivePractitionerNow(staff.getId())).thenReturn(true);
        org.mockito.Mockito.lenient().when(templateRepository.isActiveForStaffNow(template.getId(), staff.getId()))
            .thenReturn(true);
        when(staffRepository.belongsToHospitalNow(staff.getId(), template.getHospital().getId())).thenReturn(false);

        assertThat(service.generate(MONDAY, MONDAY).getSlotsCreated()).isZero();
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository);
        order.verify(staffRepository).findLockedById(staff.getId());
        order.verify(staffRepository).belongsToHospitalNow(staff.getId(), template.getHospital().getId());
        org.mockito.Mockito.verify(slotRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732, round 11: generation slices the hours an edit committed before the lock, not the listed copy")
    void generateReadsTheTemplateAgainUnderTheLock() {
        com.example.hms.repository.StaffRepository staffRepository =
            org.mockito.Mockito.mock(com.example.hms.repository.StaffRepository.class);
        jakarta.persistence.EntityManager entityManager = org.mockito.Mockito.mock(jakarta.persistence.EntityManager.class);
        service.setStaffRepository(staffRepository);
        org.mockito.Mockito.lenient().when(staffRepository.belongsToHospitalNow(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        service.setEntityManager(entityManager);
        when(staffRepository.isActivePractitionerNow(staff.getId())).thenReturn(true);
        when(templateRepository.isActiveForStaffNow(template.getId(), staff.getId())).thenReturn(true);
        when(entityManager.contains(template)).thenReturn(true);
        // The listed copy says 09:00-12:00; the edit that committed first moved it to 14:00-15:00.
        org.mockito.Mockito.doAnswer(i -> {
            template.setStartTime(LocalTime.of(14, 0));
            template.setEndTime(LocalTime.of(15, 0));
            return null;
        }).when(entityManager).refresh(template);
        org.mockito.ArgumentCaptor<AppointmentSlot> saved = org.mockito.ArgumentCaptor.forClass(AppointmentSlot.class);

        assertThat(service.generate(MONDAY, MONDAY).getSlotsCreated()).isEqualTo(2);

        verify(slotRepository, org.mockito.Mockito.times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(slot -> slot.getStartAt().toLocalTime())
            .containsExactly(LocalTime.of(14, 0), LocalTime.of(14, 30));
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository, entityManager);
        order.verify(staffRepository).findLockedById(staff.getId());
        order.verify(entityManager).refresh(template);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("nightly generation: the hospital is the argument, never the caller's context, and the window starts on the hospital's own day")
    void rollingHorizonTakesTheHospitalGivenOnItsOwnCalendarDay() {
        com.example.hms.repository.HospitalRepository hospitalRepository =
            mock(com.example.hms.repository.HospitalRepository.class);
        service.setHospitalRepository(hospitalRepository);
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        // NOW is Monday 09:00 on the server; ten hours behind it is still Sunday 23:00 at the hospital.
        java.time.ZoneOffset server = ZoneId.systemDefault().getRules()
            .getOffset(NOW.atZone(ZoneId.systemDefault()).toInstant());
        hospital.setTimeZone(java.time.ZoneOffset.ofTotalSeconds(server.getTotalSeconds() - 10 * 3600).getId());

        SlotGenerationResultDTO result = service.generateRollingHorizon(hospitalId, 1).orElseThrow();

        assertThat(result.getFrom()).isEqualTo(NOW.toLocalDate().minusDays(1));
        assertThat(result.getTo()).isEqualTo(NOW.toLocalDate());
        assertThat(result.getSlotsCreated()).isEqualTo(6);
        verify(templateRepository).findByHospital_IdAndActiveTrue(hospitalId);
        verify(roleValidator, never()).requireActiveHospitalId();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("nightly generation: a suspended or switched-off hospital, or an unknown one, generates nothing")
    void rollingHorizonGeneratesNothingForAHospitalThatDoesNotOperate() {
        com.example.hms.repository.HospitalRepository hospitalRepository =
            mock(com.example.hms.repository.HospitalRepository.class);
        service.setHospitalRepository(hospitalRepository);
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));

        hospital.setLifecycleState(com.example.hms.enums.HospitalLifecycleState.SUSPENDED);
        assertThat(service.generateRollingHorizon(hospitalId, 28)).isEmpty();

        hospital.setLifecycleState(com.example.hms.enums.HospitalLifecycleState.ACTIVE);
        hospital.setActive(false);
        assertThat(service.generateRollingHorizon(hospitalId, 28)).isEmpty();

        hospital.setActive(true);
        com.example.hms.model.Organization organization = new com.example.hms.model.Organization();
        organization.setLifecycleState(com.example.hms.enums.OrganizationLifecycleState.SUSPENDED);
        hospital.setOrganization(organization);
        assertThat(service.generateRollingHorizon(hospitalId, 28)).isEmpty();

        assertThat(service.generateRollingHorizon(UUID.randomUUID(), 28)).isEmpty();
        assertThat(service.generateRollingHorizon(null, 28)).isEmpty();
        verify(templateRepository, never()).findByHospital_IdAndActiveTrue(any());
        verify(slotRepository, never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("nightly generation: a slot closed by hand, booked or held is left exactly as it is")
    void rollingHorizonLeavesExistingSlotsAlone() {
        com.example.hms.repository.HospitalRepository hospitalRepository =
            mock(com.example.hms.repository.HospitalRepository.class);
        service.setHospitalRepository(hospitalRepository);
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        java.util.List<AppointmentSlot> seen = new java.util.ArrayList<>();
        SlotStatus[] states = {SlotStatus.BLOCKED, SlotStatus.BOOKED, SlotStatus.HELD};
        when(slotRepository.findFirstByStaff_IdAndStartAt(any(), any())).thenAnswer(i -> {
            SlotStatus status = states[seen.size() % states.length];
            AppointmentSlot slot = existingSlot(i.getArgument(1), status,
                status == SlotStatus.BLOCKED ? "Congé" : null);
            seen.add(slot);
            return Optional.of(slot);
        });

        // NOW is a Monday: seven days on covers two Monday sessions of six slots.
        SlotGenerationResultDTO result = service.generateRollingHorizon(hospitalId, 7).orElseThrow();

        assertThat(result.getSlotsCreated()).isZero();
        assertThat(result.getSlotsReopened()).isZero();
        assertThat(result.getSkippedExisting()).isEqualTo(12);
        assertThat(seen).hasSize(12).noneMatch(slot -> slot.getStatus() == SlotStatus.OPEN);
        verify(slotRepository, never()).save(any());
    }

    @Test
    void generateSkipsDaysTheTemplateDoesNotCover() {
        // Tuesday: a Monday template must produce nothing.
        SlotGenerationResultDTO result = service.generate(MONDAY.plusDays(1), MONDAY.plusDays(1));

        assertThat(result.getSlotsCreated()).isZero();
        assertThat(result.getTemplatesApplied()).isZero();
        verify(slotRepository, never()).save(any());
    }

    @Test
    void generateIsIdempotent() {
        // Re-running over an overlapping window is the NORMAL case — the natural
        // way to operate this is a rolling horizon that always re-covers days it
        // already covered.
        when(slotRepository.findFirstByStaff_IdAndStartAt(any(), any())).thenAnswer(i -> Optional.of(
            existingSlot(i.getArgument(1), SlotStatus.OPEN, null)));

        SlotGenerationResultDTO result = service.generate(MONDAY, MONDAY);

        assertThat(result.getSlotsCreated()).isZero();
        assertThat(result.getSkippedExisting()).isEqualTo(6);
        assertThat(result.getSlotsReopened()).isZero();
        verify(slotRepository, never()).save(any());
    }

    private AppointmentSlot existingSlot(LocalDateTime startAt, SlotStatus status, String blockedReason) {
        AppointmentSlot slot = AppointmentSlot.builder()
            .hospital(hospital).staff(staff)
            .slotDate(startAt.toLocalDate()).startAt(startAt).endAt(startAt.plusMinutes(30))
            .status(status).blockedReason(blockedReason)
            .build();
        slot.setId(UUID.randomUUID());
        return slot;
    }

    @Test
    @org.junit.jupiter.api.DisplayName("R113S-N1: a template reopens the future, never-booked slots a deactivation closed")
    void r113sN1_generationReopensSlotsTheDeactivationClosed() {
        java.util.Map<LocalDateTime, AppointmentSlot> closed = new java.util.HashMap<>();
        when(slotRepository.findFirstByStaff_IdAndStartAt(any(), any())).thenAnswer(i -> {
            LocalDateTime at = i.getArgument(1);
            return Optional.of(closed.computeIfAbsent(at, k -> existingSlot(k, SlotStatus.BLOCKED,
                com.example.hms.service.StaffDeactivationEffects.BLOCKED_REASON)));
        });

        SlotGenerationResultDTO result = service.generate(MONDAY, MONDAY);

        assertThat(result.getSlotsReopened()).isEqualTo(6);
        assertThat(result.getSkippedExisting()).isZero();
        assertThat(result.getSlotsCreated()).isZero();
        assertThat(closed.values()).hasSize(6).allSatisfy(slot -> {
            assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN);
            assertThat(slot.getBlockedReason()).isNull();
            assertThat(slot.getSessionTemplate()).isSameAs(template);
        });
        verify(slotRepository, org.mockito.Mockito.times(6)).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("R113S-N1: hand-closed, booked, past and other-hospital slots stay as they are")
    void r113sN1_generationLeavesEveryOtherClosedSlotAlone() {
        String deactivated = com.example.hms.service.StaffDeactivationEffects.BLOCKED_REASON;
        Hospital other = Hospital.builder().name("Other").code("OTH").build();
        other.setId(UUID.randomUUID());
        java.util.List<AppointmentSlot> seen = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
        when(slotRepository.findFirstByStaff_IdAndStartAt(any(), any())).thenAnswer(i -> {
            LocalDateTime at = i.getArgument(1);
            AppointmentSlot slot = switch (n.getAndIncrement()) {
                case 0 -> existingSlot(at, SlotStatus.BLOCKED, "Congé");              // closed by hand
                case 1 -> existingSlot(at, SlotStatus.BLOCKED, null);                 // closed by hand, no reason
                case 2 -> { AppointmentSlot s = existingSlot(at, SlotStatus.BLOCKED, deactivated);
                            s.setAppointment(new com.example.hms.model.Appointment()); yield s; } // booked
                case 3 -> { AppointmentSlot s = existingSlot(NOW.minusDays(1), SlotStatus.BLOCKED, deactivated);
                            yield s; }                                                 // in the past
                case 4 -> { AppointmentSlot s = existingSlot(at, SlotStatus.BLOCKED, deactivated);
                            s.setHospital(other); yield s; }                           // another hospital
                default -> existingSlot(at, SlotStatus.BOOKED, null);
            };
            seen.add(slot);
            return Optional.of(slot);
        });

        SlotGenerationResultDTO result = service.generate(MONDAY, MONDAY);

        assertThat(result.getSlotsReopened()).isZero();
        assertThat(result.getSkippedExisting()).isEqualTo(6);
        assertThat(seen).hasSize(6).noneMatch(slot -> slot.getStatus() == SlotStatus.OPEN);
        assertThat(seen.get(0).getBlockedReason()).isEqualTo("Congé");
        verify(slotRepository, never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1749: « still ahead » is read at the hospital's wall clock, not the server's")
    void review1749_aSlotPastAtTheHospitalsClockIsNotReopened() {
        // NOW (a Monday, 09:00 server time) is 12:00 at a hospital three hours ahead: the whole 09:00-12:00 session
        // is over there, though the server's clock still sees 09:30-11:30 ahead.
        java.time.ZoneOffset server = ZoneId.systemDefault().getRules()
            .getOffset(NOW.atZone(ZoneId.systemDefault()).toInstant());
        hospital.setTimeZone(java.time.ZoneOffset.ofTotalSeconds(server.getTotalSeconds() + 3 * 3600).getId());
        when(slotRepository.findFirstByStaff_IdAndStartAt(any(), any())).thenAnswer(i -> Optional.of(existingSlot(
            i.getArgument(1), SlotStatus.BLOCKED, com.example.hms.service.StaffDeactivationEffects.BLOCKED_REASON)));

        SlotGenerationResultDTO result = service.generate(NOW.toLocalDate(), NOW.toLocalDate());

        assertThat(result.getSlotsReopened()).isZero();
        assertThat(result.getSkippedExisting()).isEqualTo(6);
        verify(slotRepository, never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1749: a closed slot of another length than the template stays closed, its times unchanged")
    void review1749_aSlotOfAnotherLengthIsNotReopenedOrStretched() {
        // The new template makes hourly slots; the closed ones are 30 minutes. Stretching 09:00-09:30 to 10:00 would
        // run into 09:30-10:00, which an administrator may have closed by hand.
        template.setSlotMinutes(60);
        java.util.List<AppointmentSlot> seen = new java.util.ArrayList<>();
        when(slotRepository.findFirstByStaff_IdAndStartAt(any(), any())).thenAnswer(i -> {
            AppointmentSlot slot = existingSlot(i.getArgument(1), SlotStatus.BLOCKED,
                com.example.hms.service.StaffDeactivationEffects.BLOCKED_REASON);
            seen.add(slot);
            return Optional.of(slot);
        });

        SlotGenerationResultDTO result = service.generate(MONDAY, MONDAY);

        assertThat(result.getSlotsReopened()).isZero();
        assertThat(result.getSkippedExisting()).isEqualTo(3);
        assertThat(seen).hasSize(3).allSatisfy(slot -> {
            assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
            assertThat(slot.getEndAt()).isEqualTo(slot.getStartAt().plusMinutes(30));
        });
        verify(slotRepository, never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("R113S-N1: a slot closed by hand may not carry the deactivation's reason")
    void r113sN1_aManualBlockMayNotUseTheDeactivationReason() {
        AppointmentSlot slot = openSlot();
        UUID id = slot.getId();

        assertThatThrownBy(() -> service.block(id, "  practitioner DEACTIVATED "))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.block.reasonReserved");
        assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN);
        verify(slotRepository, never()).save(any());

        service.block(id, "Congé");
        assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
        assertThat(slot.getBlockedReason()).isEqualTo("Congé");
    }

    @Test
    void generateRefusesAnUnboundedWindow() {
        // An unbounded range would let one request materialise years of rows and
        // lock the table doing it.
        assertThatThrownBy(() -> service.generate(MONDAY, MONDAY.plusYears(2)))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.generation.tooLong");
    }

    @Test
    void generateRefusesABackwardsWindow() {
        assertThatThrownBy(() -> service.generate(MONDAY, MONDAY.minusDays(1)))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.generation.windowInverted");
    }

    @Test
    void generateRespectsTheTemplateEffectiveRange() {
        template.setEffectiveTo(MONDAY.minusDays(1));

        assertThat(service.generate(MONDAY, MONDAY).getSlotsCreated()).isZero();
    }

    /* ── holds ── */

    private AppointmentSlot openSlot() {
        AppointmentSlot slot = AppointmentSlot.builder()
            .hospital(hospital)
            .staff(staff)
            .slotDate(NOW.toLocalDate().plusDays(1))
            .startAt(NOW.plusDays(1))
            .endAt(NOW.plusDays(1).plusMinutes(30))
            .status(SlotStatus.OPEN)
            .build();
        slot.setId(UUID.randomUUID());
        when(slotRepository.findById(slot.getId())).thenReturn(Optional.of(slot));
        return slot;
    }

    @Test
    void holdReservesTheSlotWithADeadline() {
        // Booking is not instantaneous; without a hold two people can be offered
        // the same moment and only one can have it.
        AppointmentSlot slot = openSlot();

        service.hold(slot.getId(), 10);

        assertThat(slot.getStatus()).isEqualTo(SlotStatus.HELD);
        assertThat(slot.getHeldUntil()).isAfter(NOW);
    }

    @Test
    void anExpiredHoldCanBeTakenBySomebodyElse() {
        // A patient who abandoned a booking twenty minutes ago must not keep the
        // slot out of circulation until the reclaim sweep happens to run.
        AppointmentSlot slot = openSlot();
        slot.setStatus(SlotStatus.HELD);
        slot.setHeldUntil(NOW.minusMinutes(20));

        service.hold(slot.getId(), 10);

        assertThat(slot.getStatus()).isEqualTo(SlotStatus.HELD);
    }

    @Test
    void aLiveHoldCannotBeStolen() {
        AppointmentSlot slot = openSlot();
        slot.setStatus(SlotStatus.HELD);
        slot.setHeldUntil(NOW.plusMinutes(5));

        UUID id = slot.getId();
        assertThatThrownBy(() -> service.hold(id, 10))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.unavailable");
    }

    @Test
    void aSlotInThePastCannotBeHeld() {
        AppointmentSlot slot = openSlot();
        slot.setStartAt(NOW.minusHours(1));

        UUID id = slot.getId();
        assertThatThrownBy(() -> service.hold(id, 10))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.inPast");
    }

    @Test
    void releasingABookedSlotIsRefused() {
        // It would silently strand the appointment pointing at it.
        AppointmentSlot slot = openSlot();
        slot.setStatus(SlotStatus.BOOKED);

        UUID id = slot.getId();
        assertThatThrownBy(() -> service.release(id))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.booked.release");
    }

    @Test
    void blockingABookedSlotIsRefused() {
        AppointmentSlot slot = openSlot();
        slot.setStatus(SlotStatus.BOOKED);

        UUID id = slot.getId();
        assertThatThrownBy(() -> service.block(id, "Leave"))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.booked.block");
    }

    @Test
    void holdDeadlineAndReclaimCutoffComeFromTheInjectedClock() {
        AppointmentSlot slot = openSlot();

        service.hold(slot.getId(), 10);
        assertThat(slot.getHeldUntil()).isEqualTo(NOW.plusMinutes(10));

        when(slotRepository.findByStatusAndHeldUntilBefore(SlotStatus.HELD, NOW)).thenReturn(List.of());
        service.reclaimExpiredHolds();
        verify(slotRepository).findByStatusAndHeldUntilBefore(SlotStatus.HELD, NOW);
    }

    @Test
    void aHoldEndingExactlyNowIsStillLiveAndOneNanosecondEarlierIsNot() {
        AppointmentSlot slot = openSlot();
        slot.setStatus(SlotStatus.HELD);
        slot.setHeldUntil(NOW);

        UUID id = slot.getId();
        assertThatThrownBy(() -> service.hold(id, 10))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.unavailable");

        slot.setHeldUntil(NOW.minusNanos(1));
        service.hold(id, 10);
        assertThat(slot.getHeldUntil()).isEqualTo(NOW.plusMinutes(10));
    }

    @Test
    void reclaimReturnsExpiredHoldsToOpen() {
        AppointmentSlot slot = openSlot();
        slot.setStatus(SlotStatus.HELD);
        slot.setHeldUntil(NOW.minusMinutes(1));
        slot.setHeldByUserId(UUID.randomUUID());
        when(slotRepository.findByStatusAndHeldUntilBefore(any(), any())).thenReturn(List.of(slot));

        assertThat(service.reclaimExpiredHolds()).isEqualTo(1);
        assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN);
        assertThat(slot.getHeldUntil()).isNull();
        assertThat(slot.getHeldByUserId()).isNull();
    }

    @Test
    void slotWorkRequiresAnActiveHospital() {
        // Slot inventory is inherently per-hospital: a super-admin has no rota of
        // their own, so there is nothing sensible to answer.
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);

        assertThatThrownBy(() -> service.generate(MONDAY, MONDAY))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.hospitalRequired");
    }

    /* ── booking (P3 #22): the appointment owns the time ── */

    private UUID patientId;
    private Patient patient;

    /** Wires everything a successful booking needs around an open slot. */
    private AppointmentSlot bookableSlot() {
        AppointmentSlot slot = openSlot();

        patientId = UUID.randomUUID();
        patient = mock(Patient.class);
        when(patient.isRegisteredInHospital(hospitalId)).thenReturn(true);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));

        User clinicianUser = new User();
        UUID clinicianUserId = UUID.randomUUID();
        clinicianUser.setId(clinicianUserId);
        staff.setUser(clinicianUser);
        when(assignmentRepository.findActiveStaffAssignment(clinicianUserId, hospitalId))
            .thenReturn(Optional.of(new UserRoleHospitalAssignment()));

        when(appointmentRepository.save(any(Appointment.class))).thenAnswer(i -> {
            Appointment a = i.getArgument(0);
            a.setId(UUID.randomUUID());
            return a;
        });
        when(slotRepository.saveAndFlush(any(AppointmentSlot.class)))
            .thenAnswer(i -> i.getArgument(0));
        return slot;
    }

    @Test
    void bookCreatesTheAppointmentAndStampsTheSlot() {
        AppointmentSlot slot = bookableSlot();

        AppointmentSlotDTO dto = service.book(slot.getId(), patientId, "Knee follow-up");

        assertThat(slot.getStatus()).isEqualTo(SlotStatus.BOOKED);
        Appointment appointment = slot.getAppointment();
        assertThat(appointment).isNotNull();
        // The appointment carries the slot's coordinates — from here on it,
        // not the slot, owns the time.
        assertThat(appointment.getAppointmentDate()).isEqualTo(slot.getSlotDate());
        assertThat(appointment.getStartTime()).isEqualTo(slot.getStartAt().toLocalTime());
        assertThat(appointment.getEndTime()).isEqualTo(slot.getEndAt().toLocalTime());
        assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.SCHEDULED);
        assertThat(appointment.getReason()).isEqualTo("Knee follow-up");
        assertThat(dto.getAppointmentId()).isEqualTo(appointment.getId());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1739: a slot is neither held nor booked with a practitioner moved to another hospital meanwhile")
    void holdAndBookRecheckTheHospitalUnderTheLock() {
        AppointmentSlot slot = bookableSlot();
        com.example.hms.repository.StaffRepository staffRepository =
            org.mockito.Mockito.mock(com.example.hms.repository.StaffRepository.class);
        service.setStaffRepository(staffRepository);
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(any())).thenReturn(true);
        when(staffRepository.belongsToHospitalNow(slot.getStaff().getId(), slot.getHospital().getId())).thenReturn(false);

        assertThatThrownBy(() -> service.hold(slot.getId(), 10))
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        assertThatThrownBy(() -> service.book(slot.getId(), patientId, null))
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        org.mockito.Mockito.verify(staffRepository, org.mockito.Mockito.times(2)).findLockedById(slot.getStaff().getId());
        assertThat(slot.getStatus()).isNotIn(SlotStatus.HELD, SlotStatus.BOOKED);
        org.mockito.Mockito.verify(appointmentRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void qaD1073_aSlotBookingNamesWhoBookedIt() {
        // The desk, or the receptionist accepting a waitlist offer: both book here.
        AppointmentSlot slot = bookableSlot();
        com.example.hms.model.User receptionist = new com.example.hms.model.User();
        receptionist.setId(UUID.randomUUID());
        when(roleValidator.getCurrentUserId()).thenReturn(receptionist.getId());
        when(userRepository.findById(receptionist.getId())).thenReturn(java.util.Optional.of(receptionist));

        service.book(slot.getId(), patientId, null);

        assertThat(slot.getAppointment().getCreatedBy()).isSameAs(receptionist);
    }

    @Test
    void bookCompletesTheCallersOwnHold() {
        // A live hold placed by the caller is exactly the state booking is
        // meant to complete from.
        AppointmentSlot slot = bookableSlot();
        UUID callerId = UUID.randomUUID();
        slot.setStatus(SlotStatus.HELD);
        slot.setHeldUntil(NOW.plusMinutes(5));
        slot.setHeldByUserId(callerId);
        when(roleValidator.getCurrentUserId()).thenReturn(callerId);

        service.book(slot.getId(), patientId, null);

        assertThat(slot.getStatus()).isEqualTo(SlotStatus.BOOKED);
        assertThat(slot.getHeldUntil()).isNull();
        assertThat(slot.getHeldByUserId()).isNull();
    }

    private com.example.hms.repository.StaffLeaveRequestRepository leaveOver(AppointmentSlot slot) {
        com.example.hms.repository.StaffLeaveRequestRepository leaves =
            mock(com.example.hms.repository.StaffLeaveRequestRepository.class);
        com.example.hms.model.StaffLeaveRequest leave = com.example.hms.model.StaffLeaveRequest.builder()
            .status(com.example.hms.enums.StaffLeaveStatus.APPROVED)
            .hospital(hospital)
            .startDate(slot.getStartAt().toLocalDate()).endDate(slot.getStartAt().toLocalDate()).build();
        when(leaves.findOverlapping(any(), any(), any(), any())).thenReturn(List.of(leave));
        service.setLeaveRepository(leaves);
        return leaves;
    }

    @Test
    @org.junit.jupiter.api.DisplayName("approved leave: a slot held before the approval can no longer be booked, nor a free one held")
    void holdAndBookRefuseASlotInsideAnApprovedLeave() {
        AppointmentSlot held = bookableSlot();
        UUID callerId = UUID.randomUUID();
        held.setStatus(SlotStatus.HELD);
        held.setHeldUntil(NOW.plusMinutes(5));
        held.setHeldByUserId(callerId);
        when(roleValidator.getCurrentUserId()).thenReturn(callerId);
        leaveOver(held);

        assertThatThrownBy(() -> service.book(held.getId(), patientId, null))
            .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("messageKey", "slot.unavailable");
        assertThat(held.getStatus()).isEqualTo(SlotStatus.HELD);
        verify(appointmentRepository, never()).save(any());

        AppointmentSlot open = openSlot();
        assertThatThrownBy(() -> service.hold(open.getId(), 10))
            .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("messageKey", "slot.unavailable");
        assertThat(open.getStatus()).isEqualTo(SlotStatus.OPEN);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1864: a leave approved at another hospital closes and withholds nothing here")
    void aLeaveOfAnotherHospitalTouchesNothingHere() {
        Hospital other = Hospital.builder().name("Other").code("OTH").build();
        other.setId(UUID.randomUUID());
        com.example.hms.repository.StaffLeaveRequestRepository leaves =
            mock(com.example.hms.repository.StaffLeaveRequestRepository.class);
        when(leaves.findOverlapping(any(), any(), any(), any())).thenReturn(List.of(
            com.example.hms.model.StaffLeaveRequest.builder().hospital(other)
                .status(com.example.hms.enums.StaffLeaveStatus.APPROVED)
                .startDate(MONDAY.minusDays(30)).endDate(MONDAY.plusDays(30)).build()));
        service.setLeaveRepository(leaves);
        AppointmentSlot open = openSlot();
        when(slotRepository.findByStaff_IdAndStartAtAfterAndStatusInOrderByStartAtAsc(any(), any(), any()))
            .thenReturn(List.of(open));

        assertThat(service.generate(MONDAY, MONDAY).getSlotsCreated()).isEqualTo(6);
        assertThat(service.closeForApprovedLeave(staff.getId(), hospitalId)).isZero();
        assertThat(service.coveredByApprovedLeave(open)).isFalse();
        assertThat(open.getStatus()).isEqualTo(SlotStatus.OPEN);
        // And a slot of another hospital is never closed from here, even by a leave of this one.
        open.setHospital(other);
        assertThat(service.closeForApprovedLeave(staff.getId(), hospitalId)).isZero();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1864: generation here never closes or reopens the practitioner's slot at another hospital")
    void generationNeverChangesAnotherHospitalsSlot() {
        Hospital other = Hospital.builder().name("Other").code("OTH").build();
        other.setId(UUID.randomUUID());
        com.example.hms.repository.StaffLeaveRequestRepository leaves =
            mock(com.example.hms.repository.StaffLeaveRequestRepository.class);
        when(leaves.findOverlapping(any(), any(), any(), any())).thenReturn(List.of(
            com.example.hms.model.StaffLeaveRequest.builder().hospital(hospital)
                .status(com.example.hms.enums.StaffLeaveStatus.APPROVED).startDate(MONDAY).endDate(MONDAY).build()));
        service.setLeaveRepository(leaves);
        java.util.List<AppointmentSlot> elsewhere = new java.util.ArrayList<>();
        when(slotRepository.findFirstByStaff_IdAndStartAt(any(), any())).thenAnswer(i -> {
            // Free slots the record left at its former hospital, and one a leave closed there.
            AppointmentSlot slot = existingSlot(i.getArgument(1),
                elsewhere.isEmpty() ? SlotStatus.BLOCKED : SlotStatus.OPEN,
                elsewhere.isEmpty() ? com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON : null);
            slot.setHospital(other);
            elsewhere.add(slot);
            return Optional.of(slot);
        });

        SlotGenerationResultDTO onLeave = service.generate(MONDAY, MONDAY);

        assertThat(onLeave.getClosedForLeave()).isZero();
        assertThat(elsewhere).hasSize(6);
        assertThat(elsewhere.subList(1, 6)).allSatisfy(slot -> assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN));

        // With the leave over, the slot closed at the other hospital is not reopened from here either.
        when(leaves.findOverlapping(any(), any(), any(), any())).thenReturn(List.of());
        assertThat(service.generate(MONDAY, MONDAY).getSlotsReopened()).isZero();
        verify(slotRepository, never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1864, round 2: a hold released or run out inside an approved leave closes the slot, never reopens it")
    void aHoldEndingInsideAnApprovedLeaveClosesTheSlot() {
        AppointmentSlot released = openSlot();
        released.setStatus(SlotStatus.HELD);
        released.setHeldUntil(NOW.plusMinutes(5));
        AppointmentSlot expired = openSlot();
        expired.setStatus(SlotStatus.HELD);
        expired.setHeldUntil(NOW.minusMinutes(5));
        when(slotRepository.findByStatusAndHeldUntilBefore(SlotStatus.HELD, NOW)).thenReturn(List.of(expired));
        leaveOver(released);

        service.release(released.getId());
        service.reclaimExpiredHolds();

        assertThat(List.of(released, expired)).allSatisfy(slot -> {
            assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
            assertThat(slot.getBlockedReason()).isEqualTo(com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON);
            assertThat(slot.getHeldUntil()).isNull();
        });

        // With no leave, both ways still free the slot.
        service.setLeaveRepository(null);
        AppointmentSlot free = openSlot();
        free.setStatus(SlotStatus.HELD);
        free.setHeldUntil(NOW.plusMinutes(5));
        service.release(free.getId());
        assertThat(free.getStatus()).isEqualTo(SlotStatus.OPEN);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1864, round 2: an existing slot is judged on its own times, not the template's new length")
    void anExistingSlotOutsideTheLeaveIsNotClosedByALongerTemplate() {
        // The template now makes 30-minute slots; 09:00-09:15 was published when it made 15-minute ones.
        // The leave starts at 09:15: it touches 09:00-09:30, not the slot that exists.
        com.example.hms.repository.StaffLeaveRequestRepository leaves =
            mock(com.example.hms.repository.StaffLeaveRequestRepository.class);
        when(leaves.findOverlapping(any(), any(), any(), any())).thenReturn(List.of(
            com.example.hms.model.StaffLeaveRequest.builder()
                .hospital(hospital)
                .status(com.example.hms.enums.StaffLeaveStatus.APPROVED).startDate(MONDAY).endDate(MONDAY)
                .startTime(LocalTime.of(9, 15)).endTime(LocalTime.of(12, 0)).build()));
        service.setLeaveRepository(leaves);
        AppointmentSlot quarter = existingSlot(LocalDateTime.of(MONDAY, LocalTime.of(9, 0)), SlotStatus.OPEN, null);
        quarter.setEndAt(quarter.getStartAt().plusMinutes(15));
        when(slotRepository.findFirstByStaff_IdAndStartAt(staff.getId(), quarter.getStartAt()))
            .thenReturn(Optional.of(quarter));

        SlotGenerationResultDTO result = service.generate(MONDAY, MONDAY);

        assertThat(quarter.getStatus()).isEqualTo(SlotStatus.OPEN);
        assertThat(result.getClosedForLeave()).isZero();
        assertThat(result.getSlotsCreated()).isZero();
        // 09:30 to 12:00, five positions, all inside the leave.
        assertThat(result.getWithheldForLeave()).isEqualTo(5);
    }

    @Test
    void bookRefusesASlotHeldBySomeoneElse() {
        AppointmentSlot slot = bookableSlot();
        slot.setStatus(SlotStatus.HELD);
        slot.setHeldUntil(NOW.plusMinutes(5));
        slot.setHeldByUserId(UUID.randomUUID());
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        UUID slotId = slot.getId();
        UUID bookFor = patientId;
        assertThatThrownBy(() -> service.book(slotId, bookFor, null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.unavailable");
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void bookRefusesAPastSlot() {
        AppointmentSlot slot = bookableSlot();
        slot.setStartAt(NOW.minusHours(1));

        UUID slotId = slot.getId();
        UUID bookFor = patientId;
        assertThatThrownBy(() -> service.book(slotId, bookFor, null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.inPast");
    }

    @Test
    void bookRefusesAPatientNotRegisteredHere() {
        AppointmentSlot slot = bookableSlot();
        when(patient.isRegisteredInHospital(hospitalId)).thenReturn(false);

        UUID slotId = slot.getId();
        UUID bookFor = patientId;
        assertThatThrownBy(() -> service.book(slotId, bookFor, null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.patient.notRegistered");
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void bookRefusesWhenTheClinicianHasNoAssignmentHere() {
        // Same contract as AppointmentServiceImpl: a missing assignment is a
        // refusal, not a degraded appointment.
        AppointmentSlot slot = bookableSlot();
        UUID clinicianUserId = staff.getUser().getId();
        when(assignmentRepository.findActiveStaffAssignment(clinicianUserId, hospitalId))
            .thenReturn(Optional.empty());

        UUID slotId = slot.getId();
        UUID bookFor = patientId;
        assertThatThrownBy(() -> service.book(slotId, bookFor, null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.clinician.noAssignment");
    }

    @Test
    void aDoubleBookRaceLosesGracefully() {
        // Two receptionists, one slot: the version column turns the second
        // flush into a refusal instead of a double-booking.
        AppointmentSlot slot = bookableSlot();
        when(slotRepository.saveAndFlush(any(AppointmentSlot.class)))
            .thenThrow(new org.springframework.dao.OptimisticLockingFailureException("stale"));

        UUID slotId = slot.getId();
        UUID bookFor = patientId;
        assertThatThrownBy(() -> service.book(slotId, bookFor, null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.justTaken");
    }

    @Test
    void bookDefaultsTheReasonToTheVisitTypeName() {
        AppointmentSlot slot = bookableSlot();
        com.example.hms.model.scheduling.VisitType visitType =
            com.example.hms.model.scheduling.VisitType.builder().name("Consultation").build();
        slot.setVisitType(visitType);

        service.book(slot.getId(), patientId, "  ");

        assertThat(slot.getAppointment().getReason()).isEqualTo("Consultation");
    }

    /* ── free-on-cancel: cancelling the appointment releases the slot ── */

    @Test
    void cancellingTheAppointmentFreesTheSlot() {
        AppointmentSlot slot = openSlot();
        Appointment appointment = new Appointment();
        UUID appointmentId = UUID.randomUUID();
        appointment.setId(appointmentId);
        slot.setStatus(SlotStatus.BOOKED);
        slot.setAppointment(appointment);
        when(slotRepository.findByAppointment_Id(appointmentId)).thenReturn(Optional.of(slot));

        assertThat(service.releaseForAppointment(appointmentId)).isEqualTo(1);
        assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN);
        assertThat(slot.getAppointment()).isNull();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1864: a visit cancelled inside an approved leave closes its slot, never reopens it")
    void aSlotFreedInsideAnApprovedLeaveIsClosed() {
        AppointmentSlot slot = openSlot();
        Appointment appointment = new Appointment();
        UUID appointmentId = UUID.randomUUID();
        appointment.setId(appointmentId);
        slot.setStatus(SlotStatus.BOOKED);
        slot.setAppointment(appointment);
        when(slotRepository.findByAppointment_Id(appointmentId)).thenReturn(Optional.of(slot));
        leaveOver(slot);

        assertThat(service.releaseForAppointment(appointmentId)).isEqualTo(1);

        assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
        assertThat(slot.getBlockedReason()).isEqualTo(com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON);
        assertThat(slot.getAppointment()).isNull();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1864: the open-slot search never offers a slot inside its practitioner's approved leave")
    void theSearchLeavesOutASlotInsideAnApprovedLeave() {
        // A hold that ran out after the leave closed the other slots: the repository still answers it.
        AppointmentSlot inside = openSlot();
        inside.setStatus(SlotStatus.HELD);
        inside.setHeldUntil(NOW.minusMinutes(5));
        when(slotRepository.searchOpen(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(List.of(inside));
        assertThat(service.searchOpen(null, null, null, inside.getSlotDate(), inside.getSlotDate(), 50)).hasSize(1);

        leaveOver(inside);

        assertThat(service.searchOpen(null, null, null, inside.getSlotDate(), inside.getSlotDate(), 50)).isEmpty();
    }

    @Test
    void aFreedSlotWhoseTimePassedIsBlockedNotReopened() {
        // OPEN would misstate it: searchOpen never returns past slots, but the
        // rota must read honestly to anyone looking at it directly.
        AppointmentSlot slot = openSlot();
        slot.setStartAt(NOW.minusHours(2));
        Appointment appointment = new Appointment();
        UUID appointmentId = UUID.randomUUID();
        appointment.setId(appointmentId);
        slot.setStatus(SlotStatus.BOOKED);
        slot.setAppointment(appointment);
        when(slotRepository.findByAppointment_Id(appointmentId)).thenReturn(Optional.of(slot));

        assertThat(service.releaseForAppointment(appointmentId)).isEqualTo(1);
        assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
        assertThat(slot.getBlockedReason()).contains("cancelled");
    }

    @Test
    void releaseForAppointmentIgnoresAppointmentsWithoutASlot() {
        when(slotRepository.findByAppointment_Id(any())).thenReturn(Optional.empty());

        assertThat(service.releaseForAppointment(UUID.randomUUID())).isZero();
        verify(slotRepository, never()).save(any());
    }

    /* ── QA D1013: a clinician booked by another path is never sold twice ── */

    /** An appointment the desk booked for the slot's clinician over the slot's time. */
    private Appointment deskBookingOver(AppointmentSlot slot, AppointmentStatus status) {
        Appointment desk = Appointment.builder()
            .staff(staff)
            .appointmentDate(slot.getSlotDate())
            .startTime(slot.getStartAt().toLocalTime())
            .endTime(slot.getEndAt().toLocalTime())
            .status(status)
            .build();
        desk.setId(UUID.randomUUID());
        when(appointmentRepository.findByStaff_IdAndAppointmentDate(staff.getId(), slot.getSlotDate()))
            .thenReturn(List.of(desk));
        return desk;
    }

    @Test
    void aSlotTheClinicianIsAlreadyBookedOverCannotBeHeld_D1013() {
        AppointmentSlot slot = openSlot();
        deskBookingOver(slot, AppointmentStatus.SCHEDULED);

        UUID slotId = slot.getId();
        assertThatThrownBy(() -> service.hold(slotId, 10))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "slotId")
            .hasFieldOrPropertyWithValue("messageKey", "appointment.staff.unavailable");
        assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN);
    }

    @Test
    void aSlotTheClinicianIsAlreadyBookedOverCannotBeBooked_D1013() {
        AppointmentSlot slot = bookableSlot();
        deskBookingOver(slot, AppointmentStatus.SCHEDULED);

        UUID bookableId = slot.getId();
        assertThatThrownBy(() -> service.book(bookableId, patientId, null))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "slotId")
            .hasFieldOrPropertyWithValue("messageKey", "appointment.staff.unavailable");
        verify(appointmentRepository, never()).save(any(Appointment.class));
    }

    @Test
    void aCancelledDeskBookingFreesTheSlotAgain_D1013() {
        AppointmentSlot slot = bookableSlot();
        deskBookingOver(slot, AppointmentStatus.CANCELLED);

        service.book(slot.getId(), patientId, null);

        assertThat(slot.getStatus()).isEqualTo(SlotStatus.BOOKED);
    }

    @Test
    void theSearchDoesNotOfferASlotTheClinicianIsBookedOver_D1013() {
        AppointmentSlot taken = openSlot();
        AppointmentSlot free = AppointmentSlot.builder()
            .hospital(hospital).staff(staff)
            .slotDate(taken.getSlotDate())
            .startAt(taken.getEndAt()).endAt(taken.getEndAt().plusMinutes(30))
            .status(SlotStatus.OPEN).build();
        free.setId(UUID.randomUUID());
        deskBookingOver(taken, AppointmentStatus.SCHEDULED);
        when(slotRepository.searchOpen(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(List.of(taken, free));

        List<AppointmentSlotDTO> offered = service.searchOpen(null, null, null, null, null, 50);

        assertThat(offered).extracting(AppointmentSlotDTO::getId).containsExactly(free.getId());
        // One read for the clinician's day, not one per slot.
        verify(appointmentRepository, times(1))
            .findByStaff_IdAndAppointmentDate(staff.getId(), taken.getSlotDate());
    }

    /* ── QA D1390 (D1347 class): the search is cut AFTER the booked-over filter, and paged with a total ── */

    private List<AppointmentSlot> slotsInARow(int count) {
        List<AppointmentSlot> out = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++) {
            java.time.LocalDateTime start = NOW.plusDays(1).plusMinutes(15L * i);
            AppointmentSlot slot = AppointmentSlot.builder()
                .hospital(hospital).staff(staff)
                .slotDate(start.toLocalDate()).startAt(start).endAt(start.plusMinutes(15))
                .status(SlotStatus.OPEN).build();
            slot.setId(UUID.randomUUID());
            out.add(slot);
        }
        return out;
    }

    @Test
    void everyOpenSlotOfTheWindowIsReachedPageByPage_D1390() {
        List<AppointmentSlot> window = slotsInARow(23);
        deskBookingOver(window.get(0), AppointmentStatus.SCHEDULED);
        org.mockito.ArgumentCaptor<org.springframework.data.domain.Pageable> read =
            org.mockito.ArgumentCaptor.forClass(org.springframework.data.domain.Pageable.class);
        when(slotRepository.searchOpen(any(), any(), any(), any(), any(), any(), any(), any(), read.capture()))
            .thenReturn(window);

        List<UUID> seen = new java.util.ArrayList<>();
        long total = -1;
        for (int page = 0; page < 3; page++) {
            org.springframework.data.domain.Page<AppointmentSlotDTO> slots =
                service.searchOpenPage(null, null, null, null, null, page, 10);
            total = slots.getTotalElements();
            slots.getContent().forEach(dto -> seen.add(dto.getId()));
        }

        assertThat(read.getValue().isUnpaged()).as("never cut at the database before the filter").isTrue();
        assertThat(total).as("the booked-over slot is not counted").isEqualTo(22);
        assertThat(seen).doesNotHaveDuplicates().hasSize(22).doesNotContain(window.get(0).getId());
    }

    @Test
    void aLimitedSearchAnswersTheLimitInOpenSlotsWhenThatManyExist_D1390() {
        List<AppointmentSlot> window = slotsInARow(12);
        deskBookingOver(window.get(0), AppointmentStatus.SCHEDULED);
        when(slotRepository.searchOpen(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(window);

        assertThat(service.searchOpen(null, null, null, null, null, 10)).hasSize(10)
            .extracting(AppointmentSlotDTO::getId).doesNotContain(window.get(0).getId());
    }

    @Test
    void aPagedSearchLongerThanTheHorizonIsRefusedNotCut_D1390() {
        java.time.LocalDate from = NOW.toLocalDate();
        java.time.LocalDate to = from.plusDays(SlotInventoryService.MAX_SEARCH_DAYS + 1L);
        assertThatThrownBy(() -> service.searchOpenPage(null, null, null, from, to, 0, 50))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "to")
            .hasFieldOrPropertyWithValue("messageKey", "slot.search.tooLong");
    }

    @Test
    void theLimitedSearchBoundsItsWholeWindowTheSameWay_D1390() {
        java.time.LocalDate from = NOW.toLocalDate();
        java.time.LocalDate to = from.plusDays(SlotInventoryService.MAX_SEARCH_DAYS + 1L);
        assertThatThrownBy(() -> service.searchOpen(null, null, null, from, to, 50))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "slot.search.tooLong");
        verify(slotRepository, never()).searchOpen(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    /* ── QA r111 P3-01: a deactivated practitioner gets no new slot and no new booking ── */

    @Test
    void p3_01_generationSkipsTheTemplateOfADeactivatedPractitioner() {
        staff.setActive(false);

        SlotGenerationResultDTO result = service.generate(MONDAY, MONDAY);

        assertThat(result.getSlotsCreated()).isZero();
        verify(slotRepository, never()).save(any());
    }

    @Test
    void p3_01_aSlotOfADeactivatedPractitionerCannotBeHeld() {
        AppointmentSlot slot = openSlot();
        staff.setActive(false);
        UUID id = slot.getId();

        assertThatThrownBy(() -> service.hold(id, 10))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN);
    }

    @Test
    void p3_01_aSlotOfADeactivatedPractitionerCannotBeBooked() {
        AppointmentSlot slot = bookableSlot();
        staff.setActive(false);
        UUID id = slot.getId();

        assertThatThrownBy(() -> service.book(id, patientId, null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void p3_01_aPractitionerWhoseAccessWasRetiredIsNotBookableEither() {
        AppointmentSlot slot = bookableSlot();
        UserRoleHospitalAssignment retired = new UserRoleHospitalAssignment();
        retired.setActive(false);
        staff.setAssignment(retired);
        UUID id = slot.getId();

        assertThatThrownBy(() -> service.book(id, patientId, null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
    }
    /* ── Review of #1734: a practitioner moved to another hospital keeps their id and stays active there; what
       they left behind at this one takes no new slot, no hold, no booking, and a released booking does not
       reopen it ── */

    private void moveThePractitionerElsewhere() {
        Hospital elsewhere = Hospital.builder().name("Clinique B FICTIF").code("CBF").build();
        elsewhere.setId(UUID.randomUUID());
        staff.setHospital(elsewhere);
    }

    @Test
    void review1734_generationSkipsATemplateLeftAtTheOldHospital() {
        moveThePractitionerElsewhere();

        assertThat(service.generate(MONDAY, MONDAY).getSlotsCreated()).isZero();
        verify(slotRepository, never()).save(any());
    }

    @Test
    void review1734_aSlotLeftAtTheOldHospitalCannotBeHeld() {
        AppointmentSlot slot = openSlot();
        moveThePractitionerElsewhere();
        UUID id = slot.getId();

        assertThatThrownBy(() -> service.hold(id, 10))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN);
    }

    @Test
    void review1734_aSlotLeftAtTheOldHospitalCannotBeBooked() {
        AppointmentSlot slot = bookableSlot();
        moveThePractitionerElsewhere();
        UUID id = slot.getId();

        assertThatThrownBy(() -> service.book(id, patientId, null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void review1734_theSearchDoesNotOfferASlotLeftAtTheOldHospital() {
        AppointmentSlot left = openSlot();
        moveThePractitionerElsewhere();
        when(slotRepository.searchOpen(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(List.of(left));

        assertThat(service.searchOpen(null, null, null, null, null, 50)).isEmpty();
    }

    @Test
    void review1734_aReleasedBookingOfAMovedPractitionerKeepsTheSlotBlocked() {
        AppointmentSlot slot = openSlot();
        Appointment appointment = new Appointment();
        UUID appointmentId = UUID.randomUUID();
        appointment.setId(appointmentId);
        slot.setStatus(SlotStatus.BOOKED);
        slot.setAppointment(appointment);
        when(slotRepository.findByAppointment_Id(appointmentId)).thenReturn(Optional.of(slot));
        moveThePractitionerElsewhere();

        assertThat(service.releaseForAppointment(appointmentId)).isEqualTo(1);

        assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
        assertThat(slot.getBlockedReason()).isEqualTo(com.example.hms.service.StaffDeactivationEffects.BLOCKED_REASON);
        assertThat(slot.getAppointment()).isNull();
    }

    @Test
    void review1734_aReleasedBookingOfADeactivatedPractitionerKeepsTheSlotBlocked() {
        AppointmentSlot slot = openSlot();
        Appointment appointment = new Appointment();
        UUID appointmentId = UUID.randomUUID();
        appointment.setId(appointmentId);
        slot.setStatus(SlotStatus.BOOKED);
        slot.setAppointment(appointment);
        when(slotRepository.findByAppointment_Id(appointmentId)).thenReturn(Optional.of(slot));
        staff.setActive(false);

        service.releaseForAppointment(appointmentId);

        assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
    }

    @Test
    void review1734_theOpenSlotQueriesOfferOnlyAPractitionerServingTheSlotsHospital() throws Exception {
        // The database side of the same rule: the search and the department list both carry the clause.
        for (String name : List.of("searchOpen", "findDepartmentIdsWithOpenSlots")) {
            java.lang.reflect.Method method = java.util.Arrays.stream(AppointmentSlotRepository.class.getMethods())
                .filter(m -> m.getName().equals(name)).findFirst().orElseThrow();
            String jpql = method.getAnnotation(org.springframework.data.jpa.repository.Query.class).value();
            assertThat(jpql).as(name).contains(AppointmentSlotRepository.SERVED_HERE);
        }
        assertThat(AppointmentSlotRepository.SERVED_HERE)
            .contains("s.staff.active = true").contains("s.staff.hospital.id = s.hospital.id");
    }
}
