package com.example.hms.service.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.hms.enums.SlotStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.scheduling.AppointmentSlot;
import com.example.hms.model.scheduling.SessionTemplate;
import com.example.hms.repository.scheduling.AppointmentSlotRepository;
import com.example.hms.repository.scheduling.SessionTemplateRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** QA D1060 / D1063: the slot rules set the visit length and keep a held slot for its offer. */
class AppointmentSlotPolicyTest {

    private static final LocalDate FRIDAY = LocalDate.of(2026, 11, 13);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-10T08:00:00Z"), ZoneOffset.UTC);

    private final AppointmentSlotRepository slotRepository = mock(AppointmentSlotRepository.class);
    private final SessionTemplateRepository templateRepository = mock(SessionTemplateRepository.class);
    private final UUID staffId = UUID.randomUUID();
    private AppointmentSlotPolicy policy;

    @BeforeEach
    void setUp() {
        policy = new AppointmentSlotPolicy(slotRepository, templateRepository, CLOCK);
        when(slotRepository.findFirstByStaff_IdAndStartAt(any(), any())).thenReturn(Optional.empty());
        when(templateRepository.findByStaff_IdAndActiveTrue(any())).thenReturn(List.of());
        when(slotRepository.findByStaff_IdAndSlotDate(any(), any())).thenReturn(List.of());
    }

    /** QA D1139: a checkout follow-up takes the earliest free published slot, on the grid. */
    @Test
    void theFollowUpTakesTheFirstFreePublishedSlot() {
        AppointmentSlot nine = slot(FRIDAY.atTime(9, 0), FRIDAY.atTime(9, 20), SlotStatus.OPEN, null);
        AppointmentSlot nineTwenty = slot(FRIDAY.atTime(9, 20), FRIDAY.atTime(9, 40), SlotStatus.OPEN, null);
        AppointmentSlot booked = slot(FRIDAY.atTime(8, 40), FRIDAY.atTime(9, 0), SlotStatus.BOOKED, null);
        when(slotRepository.findByStaff_IdAndSlotDate(staffId, FRIDAY)).thenReturn(List.of(nineTwenty, booked, nine));

        AppointmentSlotPolicy.PublishedPick pick = policy.firstFreePublished(staffId, null, FRIDAY, s -> true);
        assertThat(pick.published()).isTrue();
        assertThat(pick.slot()).isSameAs(nine);

        // 09:00 already has a booking on its time: the next slot, never a half-hour off the grid.
        AppointmentSlotPolicy.PublishedPick next = policy.firstFreePublished(staffId, null, FRIDAY,
            s -> !s.getStartAt().equals(FRIDAY.atTime(9, 0)));
        assertThat(next.slot()).isSameAs(nineTwenty);

        AppointmentSlotPolicy.PublishedPick full = policy.firstFreePublished(staffId, null, FRIDAY, s -> false);
        assertThat(full.published()).isTrue();
        assertThat(full.slot()).isNull();
    }

    @Test
    void aDayWithNoPublishedSlotSaysSo() {
        AppointmentSlotPolicy.PublishedPick pick = policy.firstFreePublished(staffId, null, FRIDAY, s -> true);
        assertThat(pick.published()).isFalse();
        assertThat(pick.slot()).isNull();
    }

    @Test
    void aGeneratedSlotGivesTheEnd() {
        LocalDateTime start = LocalDateTime.of(FRIDAY, LocalTime.of(8, 20));
        when(slotRepository.findFirstByStaff_IdAndStartAt(staffId, start))
            .thenReturn(Optional.of(slot(start, start.plusMinutes(20), SlotStatus.OPEN, null)));

        // The portal used to book 08:20-08:50 against 20-minute slots.
        assertThat(policy.endFor(staffId, FRIDAY, LocalTime.of(8, 20))).isEqualTo(LocalTime.of(8, 40));
    }

    @Test
    void theSessionTemplateGivesTheLengthWhenNoSlotWasGenerated() {
        SessionTemplate template = SessionTemplate.builder()
            .dayOfWeek((short) FRIDAY.getDayOfWeek().getValue())
            .startTime(LocalTime.of(8, 0)).endTime(LocalTime.of(12, 0))
            .slotMinutes(20).effectiveFrom(FRIDAY.minusMonths(1)).active(true)
            .build();
        when(templateRepository.findByStaff_IdAndActiveTrue(staffId)).thenReturn(List.of(template));

        assertThat(policy.endFor(staffId, FRIDAY, LocalTime.of(10, 0))).isEqualTo(LocalTime.of(10, 20));
        // Outside the session: the default length.
        assertThat(policy.endFor(staffId, FRIDAY, LocalTime.of(14, 0))).isEqualTo(LocalTime.of(14, 30));
    }

    @Test
    void withNoRuleTheDefaultLengthNeverAWholeDay() {
        assertThat(policy.endFor(staffId, FRIDAY, LocalTime.of(7, 0))).isEqualTo(LocalTime.of(7, 30));
        assertThat(policy.endFor(null, FRIDAY, LocalTime.of(9, 0))).isEqualTo(LocalTime.of(9, 30));
        // Never past midnight.
        assertThat(policy.endFor(staffId, FRIDAY, LocalTime.of(23, 50))).isEqualTo(LocalTime.of(23, 59));
        // ... and a visit that would last no time at all is refused.
        LocalTime lastMinute = LocalTime.of(23, 59);
        assertThatThrownBy(() -> policy.endFor(staffId, FRIDAY, lastMinute))
            .isInstanceOf(BusinessException.class).hasMessageContaining("appointment.timeRange.invalid");
    }

    @Test
    void aLiveHoldRefusesAnOverlappingBooking() {
        LocalDateTime held = LocalDateTime.of(FRIDAY, LocalTime.of(8, 0));
        when(slotRepository.findByStaff_IdAndSlotDate(staffId, FRIDAY)).thenReturn(List.of(
            slot(held, held.plusMinutes(20), SlotStatus.HELD, LocalDateTime.now(CLOCK).plusHours(2))));

        LocalDateTime heldEnd = held.plusMinutes(20);
        assertThatThrownBy(() -> policy.requireNoLiveHold(staffId, held, heldEnd))
            .isInstanceOf(BusinessException.class).hasMessageContaining("slot.heldForOffer");
        LocalDateTime overlapStart = held.plusMinutes(10);
        LocalDateTime overlapEnd = held.plusMinutes(30);
        assertThatThrownBy(() -> policy.requireNoLiveHold(staffId, overlapStart, overlapEnd))
            .isInstanceOf(BusinessException.class);
        // Next to it, not over it.
        assertThatCode(() -> policy.requireNoLiveHold(staffId, held.plusMinutes(20), held.plusMinutes(40)))
            .doesNotThrowAnyException();
    }

    @Test
    void anExpiredHoldOrAnOpenSlotDoesNotRefuse() {
        LocalDateTime start = LocalDateTime.of(FRIDAY, LocalTime.of(9, 0));
        when(slotRepository.findByStaff_IdAndSlotDate(staffId, FRIDAY)).thenReturn(List.of(
            slot(start, start.plusMinutes(20), SlotStatus.HELD, LocalDateTime.now(CLOCK).minusMinutes(1)),
            slot(start, start.plusMinutes(20), SlotStatus.OPEN, null)));

        assertThatCode(() -> policy.requireNoLiveHold(staffId, start, start.plusMinutes(20)))
            .doesNotThrowAnyException();
    }

    // ── QA D1093: a patient's own booking takes exactly one published, free slot ──

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID departmentId = UUID.randomUUID();

    private AppointmentSlot publishedSlot(LocalDateTime start, SlotStatus status, LocalDateTime heldUntil) {
        AppointmentSlot s = slot(start, start.plusMinutes(20), status, heldUntil);
        com.example.hms.model.Hospital h = new com.example.hms.model.Hospital();
        h.setId(hospitalId);
        com.example.hms.model.Department d = new com.example.hms.model.Department();
        d.setId(departmentId);
        s.setHospital(h);
        s.setDepartment(d);
        return s;
    }

    @Test
    void d1093_aMinuteBetweenTwoSlotsIsRefused() {
        // QA D1093 step 1: 10:10 against 20-minute slots at 10:00 and 10:20.
        LocalDateTime offGrid = LocalDateTime.of(FRIDAY, LocalTime.of(10, 10));
        assertThatThrownBy(() -> policy.requirePublishedFreeSlot(staffId, offGrid, hospitalId, departmentId))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "portal.booking.notAPublishedSlot");
    }

    @Test
    void d1093_aDayOrAnHourWithNoSessionIsRefused() {
        // QA D1093 steps 3-4: 15:00 with no afternoon session, a Saturday with no template.
        for (LocalDateTime t : List.of(LocalDateTime.of(FRIDAY, LocalTime.of(15, 0)),
                LocalDateTime.of(FRIDAY.plusDays(1), LocalTime.of(9, 0)))) {
            assertThatThrownBy(() -> policy.requirePublishedFreeSlot(staffId, t, hospitalId, departmentId))
                .hasFieldOrPropertyWithValue("messageKey", "portal.booking.notAPublishedSlot");
        }
    }

    @Test
    void d1093_aBookedOrBlockedSlotIsNotFree() {
        LocalDateTime start = LocalDateTime.of(FRIDAY, LocalTime.of(10, 20));
        for (SlotStatus taken : List.of(SlotStatus.BOOKED, SlotStatus.BLOCKED)) {
            when(slotRepository.findFirstByStaff_IdAndStartAt(staffId, start))
                .thenReturn(Optional.of(publishedSlot(start, taken, null)));
            assertThatThrownBy(() -> policy.requirePublishedFreeSlot(staffId, start, hospitalId, departmentId))
                .hasFieldOrPropertyWithValue("messageKey", "portal.booking.slotNotFree");
        }
        when(slotRepository.findFirstByStaff_IdAndStartAt(staffId, start))
            .thenReturn(Optional.of(publishedSlot(start, SlotStatus.HELD, LocalDateTime.now(CLOCK).plusMinutes(5))));
        assertThatThrownBy(() -> policy.requirePublishedFreeSlot(staffId, start, hospitalId, departmentId))
            .hasFieldOrPropertyWithValue("messageKey", "portal.booking.slotNotFree");
    }

    @Test
    void aFreeSlotInsideAnApprovedLeaveIsNotFreeForAPatient() {
        // Review of #1864, round 2: a hold that ran out after the leave closed the other slots.
        LocalDateTime start = LocalDateTime.of(FRIDAY, LocalTime.of(10, 20));
        com.example.hms.repository.StaffLeaveRequestRepository leaves =
            org.mockito.Mockito.mock(com.example.hms.repository.StaffLeaveRequestRepository.class);
        when(leaves.findOverlapping(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(
                com.example.hms.model.StaffLeaveRequest.builder().hospital(publishedSlot(start, SlotStatus.OPEN, null).getHospital())
                    .status(com.example.hms.enums.StaffLeaveStatus.APPROVED).startDate(FRIDAY).endDate(FRIDAY).build()));
        policy.setLeaveRepository(leaves);
        for (AppointmentSlot slot : List.of(publishedSlot(start, SlotStatus.OPEN, null),
                publishedSlot(start, SlotStatus.HELD, LocalDateTime.now(CLOCK).minusMinutes(5)))) {
            when(slotRepository.findFirstByStaff_IdAndStartAt(staffId, start)).thenReturn(Optional.of(slot));
            assertThatThrownBy(() -> policy.requirePublishedFreeSlot(staffId, start, hospitalId, departmentId))
                .hasFieldOrPropertyWithValue("messageKey", "portal.booking.slotNotFree");
            // Nor is it the slot a checkout follow-up picks.
            when(slotRepository.findByStaff_IdAndSlotDate(staffId, FRIDAY)).thenReturn(List.of(slot));
            assertThat(policy.firstFreePublished(staffId, hospitalId, FRIDAY, s -> true).slot()).isNull();
            // Nor a free slot for the desk: booking it needs the overbooking reason.
            assertThatThrownBy(() -> policy.overbookReasonOffSlot(staffId, start, hospitalId, null))
                .hasFieldOrPropertyWithValue("messageKey", "appointment.overbook.reasonRequired");
            assertThat(policy.overbookReasonOffSlot(staffId, start, hospitalId, " urgent ")).isEqualTo("urgent");
            // Nor offered in the patient's lists.
            com.example.hms.model.Staff clinician = new com.example.hms.model.Staff();
            clinician.setId(staffId);
            slot.setStaff(clinician);
            when(slotRepository.findByDepartment_IdAndStartAt(departmentId, start)).thenReturn(List.of(slot));
            assertThat(policy.offerableAt(departmentId, start)).isEmpty();
            when(slotRepository.searchOpen(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(slot));
            assertThat(policy.openOn(hospitalId, departmentId, staffId, FRIDAY, start.minusHours(1))).isEmpty();
        }
    }

    @Test
    void d1093_anOpenSlotOrARunOutHoldIsTaken() {
        LocalDateTime start = LocalDateTime.of(FRIDAY, LocalTime.of(10, 20));
        AppointmentSlot open = publishedSlot(start, SlotStatus.OPEN, null);
        when(slotRepository.findFirstByStaff_IdAndStartAt(staffId, start)).thenReturn(Optional.of(open));
        assertThat(policy.requirePublishedFreeSlot(staffId, start, hospitalId, departmentId)).isSameAs(open);
        assertThat(policy.requirePublishedFreeSlot(staffId, start, hospitalId, null)).isSameAs(open);

        AppointmentSlot lapsed = publishedSlot(start, SlotStatus.HELD, LocalDateTime.now(CLOCK).minusMinutes(1));
        when(slotRepository.findFirstByStaff_IdAndStartAt(staffId, start)).thenReturn(Optional.of(lapsed));
        assertThat(policy.requirePublishedFreeSlot(staffId, start, hospitalId, departmentId)).isSameAs(lapsed);
    }

    @Test
    void d1093_aSlotOfAnotherClinicIsNoPublishedSlot() {
        LocalDateTime start = LocalDateTime.of(FRIDAY, LocalTime.of(10, 20));
        when(slotRepository.findFirstByStaff_IdAndStartAt(staffId, start))
            .thenReturn(Optional.of(publishedSlot(start, SlotStatus.OPEN, null)));
        assertThatThrownBy(() -> policy.requirePublishedFreeSlot(staffId, start, UUID.randomUUID(), departmentId))
            .hasFieldOrPropertyWithValue("messageKey", "portal.booking.notAPublishedSlot");
        assertThatThrownBy(() -> policy.requirePublishedFreeSlot(staffId, start, hospitalId, UUID.randomUUID()))
            .hasFieldOrPropertyWithValue("messageKey", "portal.booking.notAPublishedSlot");
        assertThatThrownBy(() -> policy.requirePublishedFreeSlot(null, start, hospitalId, departmentId))
            .hasFieldOrPropertyWithValue("messageKey", "portal.booking.notAPublishedSlot");
    }

    @Test
    void d1093_takingASlotBooksItForTheAppointment() {
        LocalDateTime start = LocalDateTime.of(FRIDAY, LocalTime.of(10, 20));
        AppointmentSlot lapsed = publishedSlot(start, SlotStatus.HELD, LocalDateTime.now(CLOCK).minusMinutes(1));
        lapsed.setHeldByUserId(UUID.randomUUID());
        com.example.hms.model.Appointment appointment = new com.example.hms.model.Appointment();

        policy.takeSlot(lapsed, appointment);

        assertThat(lapsed.getStatus()).isEqualTo(SlotStatus.BOOKED);
        assertThat(lapsed.getAppointment()).isSameAs(appointment);
        assertThat(lapsed.getHeldUntil()).isNull();
        assertThat(lapsed.getHeldByUserId()).isNull();
        verify(slotRepository).saveAndFlush(lapsed);
    }

    @Test
    void d1093_aConcurrentTakerIsAFriendlyRefusal() {
        AppointmentSlot open = publishedSlot(LocalDateTime.of(FRIDAY, LocalTime.of(10, 20)), SlotStatus.OPEN, null);
        when(slotRepository.saveAndFlush(open))
            .thenThrow(new org.springframework.dao.OptimisticLockingFailureException("raced"));
        assertThatThrownBy(() -> policy.takeSlot(open, new com.example.hms.model.Appointment()))
            .hasFieldOrPropertyWithValue("messageKey", "slot.justTaken");
    }

    @Test
    void d1093_anyClinicianMeansOnlyOfferableSlotsAtThatTime() {
        LocalDateTime start = LocalDateTime.of(FRIDAY, LocalTime.of(10, 20));
        AppointmentSlot open = publishedSlot(start, SlotStatus.OPEN, null);
        open.setStaff(new com.example.hms.model.Staff());
        AppointmentSlot booked = publishedSlot(start, SlotStatus.BOOKED, null);
        booked.setStaff(new com.example.hms.model.Staff());
        when(slotRepository.findByDepartment_IdAndStartAt(departmentId, start)).thenReturn(List.of(open, booked));
        assertThat(policy.offerableAt(departmentId, start)).containsExactly(open);
        assertThat(policy.offerableAt(null, start)).isEmpty();
    }

    private static AppointmentSlot slot(LocalDateTime start, LocalDateTime end, SlotStatus status,
                                        LocalDateTime heldUntil) {
        return AppointmentSlot.builder().slotDate(start.toLocalDate()).startAt(start).endAt(end)
            .status(status).heldUntil(heldUntil).build();
    }

    // ── "Online booking" on the visit type ────────────────────────────────────────────────────────────────

    private static com.example.hms.model.scheduling.VisitType visitType(boolean patientBookable) {
        return com.example.hms.model.scheduling.VisitType.builder().code("VT").name("Visit")
            .durationMinutes(20).patientBookable(patientBookable).build();
    }

    private void stubSearchOpen(List<AppointmentSlot> slots) {
        when(slotRepository.searchOpen(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(slots);
    }

    @Test
    void aPatientMayBookASlotOfNoVisitTypeOrOfOneBookedOnline() {
        LocalDateTime start = LocalDateTime.of(FRIDAY, LocalTime.of(10, 20));
        AppointmentSlot untyped = publishedSlot(start, SlotStatus.OPEN, null);
        AppointmentSlot online = publishedSlot(start, SlotStatus.OPEN, null);
        online.setVisitType(visitType(true));
        AppointmentSlot deskOnly = publishedSlot(start, SlotStatus.OPEN, null);
        deskOnly.setVisitType(visitType(false));

        assertThat(AppointmentSlotPolicy.patientMayBook(untyped)).isTrue();
        assertThat(AppointmentSlotPolicy.patientMayBook(online)).isTrue();
        assertThat(AppointmentSlotPolicy.patientMayBook(deskOnly)).isFalse();
        assertThat(AppointmentSlotPolicy.patientMayBook(null)).isFalse();
    }

    @Test
    void aSlotOfAVisitTypeNotBookedOnlineIsRefusedToAPatientAndLeftOutOfTheirLists() {
        LocalDateTime start = LocalDateTime.of(FRIDAY, LocalTime.of(10, 20));
        com.example.hms.model.Staff clinician = new com.example.hms.model.Staff();
        clinician.setId(staffId);
        AppointmentSlot deskOnly = publishedSlot(start, SlotStatus.OPEN, null);
        deskOnly.setStaff(clinician);
        deskOnly.setVisitType(visitType(false));
        when(slotRepository.findFirstByStaff_IdAndStartAt(staffId, start)).thenReturn(Optional.of(deskOnly));
        when(slotRepository.findByDepartment_IdAndStartAt(departmentId, start)).thenReturn(List.of(deskOnly));
        stubSearchOpen(List.of(deskOnly));

        // The booking and the move: answered as a time the clinic does not publish, with no word about why.
        assertThatThrownBy(() -> policy.requirePublishedFreeSlot(staffId, start, hospitalId, departmentId))
            .hasFieldOrPropertyWithValue("messageKey", "portal.booking.notAPublishedSlot");
        assertThatThrownBy(() -> policy.requirePublishedFreeSlot(staffId, start, hospitalId, null))
            .hasFieldOrPropertyWithValue("messageKey", "portal.booking.notAPublishedSlot");
        // "Any clinician", and the slot list of a booking or of a move.
        assertThat(policy.offerableAt(departmentId, start)).isEmpty();
        assertThat(policy.openOn(hospitalId, departmentId, staffId, FRIDAY, start.minusHours(1))).isEmpty();
        // The desk is not concerned: on a free slot it needs no reason, whatever the type.
        assertThat(policy.overbookReasonOffSlot(staffId, start, hospitalId, null)).isNull();

        // Switched on, the same slot is the patient's to take, and listed.
        deskOnly.getVisitType().setPatientBookable(true);
        assertThat(policy.requirePublishedFreeSlot(staffId, start, hospitalId, departmentId)).isSameAs(deskOnly);
        assertThat(policy.offerableAt(departmentId, start)).containsExactly(deskOnly);
        assertThat(policy.openOn(hospitalId, departmentId, staffId, FRIDAY, start.minusHours(1)))
            .containsExactly(deskOnly);
    }

    @Test
    void aDepartmentHasSomethingToBookOnlyOutsideItsCliniciansApprovedLeave() {
        LocalDateTime nine = FRIDAY.atTime(9, 0);
        LocalDateTime fourteen = FRIDAY.atTime(14, 0);
        AppointmentSlot morning = publishedSlot(nine, SlotStatus.OPEN, null);
        AppointmentSlot afternoon = publishedSlot(fourteen, SlotStatus.OPEN, null);
        List<Object[]> spans = new java.util.ArrayList<>();
        spans.add(new Object[] {departmentId, staffId, nine, afternoon.getEndAt()});
        when(slotRepository.findPatientOpenSlotSpans(any(), any(), any())).thenReturn(spans);
        stubSearchOpen(List.of(morning, afternoon));
        LocalDateTime now = LocalDateTime.now(CLOCK);

        // No leave repository, or no leave: the span stands.
        assertThat(policy.departmentsWithOpenSlots(hospitalId, now)).containsExactly(departmentId);

        com.example.hms.repository.StaffLeaveRequestRepository leaves =
            mock(com.example.hms.repository.StaffLeaveRequestRepository.class);
        policy.setLeaveRepository(leaves);
        assertThat(policy.departmentsWithOpenSlots(hospitalId, now)).containsExactly(departmentId);

        // A morning leave: the afternoon slot is still there to book.
        com.example.hms.model.StaffLeaveRequest leave = com.example.hms.model.StaffLeaveRequest.builder()
            .hospital(morning.getHospital()).status(com.example.hms.enums.StaffLeaveStatus.APPROVED)
            .startDate(FRIDAY).endDate(FRIDAY).startTime(LocalTime.of(8, 0)).endTime(LocalTime.of(12, 0)).build();
        when(leaves.findOverlapping(any(), any(), any(), any())).thenReturn(List.of(leave));
        assertThat(policy.departmentsWithOpenSlots(hospitalId, now)).containsExactly(departmentId);

        // The whole day: nothing to book, so the department says so.
        leave.setStartTime(null);
        leave.setEndTime(null);
        assertThat(policy.departmentsWithOpenSlots(hospitalId, now)).isEmpty();

        // The same leave asked at another hospital closes nothing here.
        com.example.hms.model.Hospital elsewhere = new com.example.hms.model.Hospital();
        elsewhere.setId(UUID.randomUUID());
        leave.setHospital(elsewhere);
        assertThat(policy.departmentsWithOpenSlots(hospitalId, now)).containsExactly(departmentId);
    }

    @Test
    void approvedLeaveRefusesAStaffBookingWhateverTheReason() {
        com.example.hms.model.Staff clinician = new com.example.hms.model.Staff();
        clinician.setId(staffId);
        com.example.hms.model.Hospital hospital = new com.example.hms.model.Hospital();
        hospital.setId(hospitalId);
        com.example.hms.repository.StaffLeaveRequestRepository leaves =
            mock(com.example.hms.repository.StaffLeaveRequestRepository.class);
        // A part-day leave, 13:00-17:00.
        when(leaves.findOverlapping(any(), any(), any(), any())).thenReturn(List.of(
            com.example.hms.model.StaffLeaveRequest.builder().hospital(hospital)
                .status(com.example.hms.enums.StaffLeaveStatus.APPROVED).startDate(FRIDAY).endDate(FRIDAY)
                .startTime(LocalTime.of(13, 0)).endTime(LocalTime.of(17, 0)).build()));
        policy.setLeaveRepository(leaves);

        // Inside it, and straddling its start: refused on the field given.
        for (LocalDateTime start : List.of(FRIDAY.atTime(14, 0), FRIDAY.atTime(12, 45))) {
            assertThatThrownBy(() -> policy.requireNotOnApprovedLeave(clinician, hospitalId, start,
                    start.plusMinutes(30), "appointmentDate"))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .hasFieldOrPropertyWithValue("messageKey", AppointmentSlotPolicy.ON_APPROVED_LEAVE_KEY);
        }
        // The morning of the same day, and the visit ending as the leave starts, are theirs to work.
        assertThatCode(() -> policy.requireNotOnApprovedLeave(clinician, hospitalId, FRIDAY.atTime(9, 0),
            FRIDAY.atTime(9, 30), "appointmentDate")).doesNotThrowAnyException();
        assertThatCode(() -> policy.requireNotOnApprovedLeave(clinician, hospitalId, FRIDAY.atTime(12, 30),
            FRIDAY.atTime(13, 0), "appointmentDate")).doesNotThrowAnyException();
        // At another hospital the leave does not act.
        assertThatCode(() -> policy.requireNotOnApprovedLeave(clinician, UUID.randomUUID(), FRIDAY.atTime(14, 0),
            FRIDAY.atTime(14, 30), "appointmentDate")).doesNotThrowAnyException();
        // Only APPROVED leaves are asked for.
        verify(leaves, atLeastOnce()).findOverlapping(any(), any(), any(),
            org.mockito.ArgumentMatchers.eq(java.util.Set.of(com.example.hms.enums.StaffLeaveStatus.APPROVED)));
        verify(leaves, never()).findOverlapping(any(), any(), any(),
            org.mockito.ArgumentMatchers.argThat(statuses -> statuses.size() != 1));
    }
}
