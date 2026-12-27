package com.example.hms.service.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.hms.enums.SlotStatus;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Hospital;
import com.example.hms.model.scheduling.AppointmentSlot;
import com.example.hms.repository.scheduling.AppointmentSlotRepository;
import com.example.hms.repository.scheduling.SessionTemplateRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** QA D1429: the desk may overbook, with a reason; a published free slot asks for none. */
class AppointmentSlotPolicyOverbookTest {

    private static final UUID STAFF = UUID.randomUUID();
    private static final UUID HOSPITAL = UUID.randomUUID();
    private static final LocalDateTime START = LocalDateTime.of(2026, 11, 19, 9, 0);

    private final AppointmentSlotRepository slots = mock(AppointmentSlotRepository.class);
    private final AppointmentSlotPolicy policy = new AppointmentSlotPolicy(slots,
        mock(SessionTemplateRepository.class),
        Clock.fixed(Instant.parse("2026-11-06T08:00:00Z"), ZoneOffset.UTC));

    private void slotAtStart(SlotStatus status, UUID hospitalId) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        AppointmentSlot slot = new AppointmentSlot();
        slot.setStatus(status);
        slot.setHospital(hospital);
        when(slots.findFirstByStaff_IdAndStartAt(STAFF, START)).thenReturn(Optional.of(slot));
    }

    @Test
    @DisplayName("a published free slot needs no reason, and a reason sent for one is not kept")
    void aFreeSlotNeedsNoReason() {
        slotAtStart(SlotStatus.OPEN, HOSPITAL);
        assertThat(policy.overbookReasonOffSlot(STAFF, START, HOSPITAL, null)).isNull();
        assertThat(policy.overbookReasonOffSlot(STAFF, START, HOSPITAL, "urgent")).isNull();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("no slot at that minute (a night, a closed day): refused on the field without a reason")
    void offTheSlotsNeedsAReason(String reason) {
        when(slots.findFirstByStaff_IdAndStartAt(STAFF, START)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> policy.overbookReasonOffSlot(STAFF, START, HOSPITAL, reason))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getField()).isEqualTo("overbookReason"));
    }

    @Test
    @DisplayName("off the slots, the reason is kept, trimmed")
    void theReasonIsKept() {
        when(slots.findFirstByStaff_IdAndStartAt(STAFF, START)).thenReturn(Optional.empty());
        assertThat(policy.overbookReasonOffSlot(STAFF, START, HOSPITAL, "  urgent  ")).isEqualTo("urgent");
    }

    @ParameterizedTest
    @EnumSource(value = SlotStatus.class, names = {"BOOKED", "BLOCKED"})
    @DisplayName("a slot that is not free is off the slots")
    void aTakenSlotIsNotFree(SlotStatus status) {
        slotAtStart(status, HOSPITAL);
        assertThatThrownBy(() -> policy.overbookReasonOffSlot(STAFF, START, HOSPITAL, null))
            .isInstanceOf(FieldBusinessException.class);
    }

    @Test
    @DisplayName("another hospital's slot is off the slots")
    void anotherHospitalsSlotIsNotFree() {
        slotAtStart(SlotStatus.OPEN, UUID.randomUUID());
        assertThatThrownBy(() -> policy.overbookReasonOffSlot(STAFF, START, HOSPITAL, null))
            .isInstanceOf(FieldBusinessException.class);
    }

    // QA R115-P3-06: a slot closed by hand may still be overbooked with a reason; the desk is told it was closed.

    /** The request acts at HOSPITAL, as a desk user's does. */
    @org.junit.jupiter.api.BeforeEach
    void actingAtTheHospital() {
        actingAs(false, HOSPITAL);
    }

    @org.junit.jupiter.api.AfterEach
    void clearTheScope() {
        com.example.hms.security.context.HospitalContextHolder.clear();
    }

    /** A request's scope: a super-admin who selected {@code selected} (none: global view), or staff of it. */
    private static void actingAs(boolean superAdmin, UUID selected) {
        com.example.hms.security.context.HospitalContextHolder.clear();
        com.example.hms.security.context.HospitalContext caller = com.example.hms.security.context.HospitalContext
            .builder().principalUserId(UUID.randomUUID()).superAdmin(superAdmin).build();
        com.example.hms.security.context.HospitalContextHolder.setContext(
            selected == null ? caller : caller.actingAt(selected));
    }

    @Test
    @DisplayName("review of #1752: a super-admin who selected another hospital, or none, is not told why a slot was closed")
    void aSuperAdminActingElsewhereIsNotToldWhy() {
        closedSlot("Department meeting", HOSPITAL);

        actingAs(true, UUID.randomUUID());
        assertThat(policy.closedSlotNotice(STAFF, START, HOSPITAL)).isEmpty();
        assertThatThrownBy(() -> policy.overbookReasonOffSlot(STAFF, START, HOSPITAL, null))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getMessageKey()).isEqualTo("appointment.overbook.reasonRequired");
                assertThat(refused.getArgs()).isEmpty();
            });

        actingAs(true, null);
        assertThat(policy.closedSlotNotice(STAFF, START, HOSPITAL)).isEmpty();

        actingAs(false, UUID.randomUUID());
        assertThat(policy.closedSlotNotice(STAFF, START, HOSPITAL)).isEmpty();

        // The same super-admin, having selected this hospital, reads it as its desk does.
        actingAs(true, HOSPITAL);
        assertThat(policy.closedSlotNotice(STAFF, START, HOSPITAL)).hasValueSatisfying(notice ->
            assertThat(notice.arguments()).containsExactly("Department meeting"));
    }

    private void closedSlot(String blockedReason, UUID hospitalId) {
        slotAtStart(SlotStatus.BLOCKED, hospitalId);
        slots.findFirstByStaff_IdAndStartAt(STAFF, START).orElseThrow().setBlockedReason(blockedReason);
    }

    @Test
    @DisplayName("R115-P3-06: without a reason, a slot closed by hand is refused saying it was closed and why")
    void aClosedSlotSaysWhyItWasClosed() {
        closedSlot("  Department meeting  ", HOSPITAL);

        assertThatThrownBy(() -> policy.overbookReasonOffSlot(STAFF, START, HOSPITAL, " "))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("overbookReason");
                assertThat(refused.getMessageKey()).isEqualTo("appointment.overbook.slotClosed");
                assertThat(refused.getArgs()).containsExactly("Department meeting");
            });
        assertThat(policy.closedSlotNotice(STAFF, START, HOSPITAL)).hasValueSatisfying(notice -> {
            assertThat(notice.messageKey()).isEqualTo(AppointmentSlotPolicy.CLOSED_SLOT_KEY);
            assertThat(notice.arguments()).containsExactly("Department meeting");
        });
    }

    @Test
    @DisplayName("a slot closed for an approved leave says so in the reader's language, never the stored code")
    void aSlotClosedForLeaveSaysSo() {
        closedSlot(com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON, HOSPITAL);

        assertThat(policy.closedSlotNotice(STAFF, START, HOSPITAL)).hasValueSatisfying(notice -> {
            assertThat(notice.messageKey()).isEqualTo(AppointmentSlotPolicy.CLOSED_SLOT_BY_LEAVE_KEY);
            assertThat(notice.arguments()).isEmpty();
        });
    }

    @Test
    @DisplayName("R115-P3-06: the decision stands: with a reason, staff still overbook a slot closed by hand")
    void aClosedSlotIsStillOverbookedWithAReason() {
        closedSlot("Department meeting", HOSPITAL);

        assertThat(policy.overbookReasonOffSlot(STAFF, START, HOSPITAL, "  urgent  ")).isEqualTo("urgent");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    @DisplayName("R115-P3-06: a slot closed without a written reason says so")
    void aClosedSlotWithoutAReason(String blockedReason) {
        closedSlot(blockedReason, HOSPITAL);

        assertThat(policy.closedSlotNotice(STAFF, START, HOSPITAL)).hasValueSatisfying(notice -> {
            assertThat(notice.messageKey()).isEqualTo(AppointmentSlotPolicy.CLOSED_SLOT_NO_REASON_KEY);
            assertThat(notice.arguments()).isEmpty();
        });
        assertThatThrownBy(() -> policy.overbookReasonOffSlot(STAFF, START, HOSPITAL, null))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused ->
                assertThat(refused.getMessageKey()).isEqualTo("appointment.overbook.slotClosedNoReason"));
    }

    @Test
    @DisplayName("R115-P3-06: a slot a deactivation closed reads as such, never as the stored code")
    void aSlotClosedByADeactivation() {
        closedSlot(com.example.hms.service.StaffDeactivationEffects.BLOCKED_REASON, HOSPITAL);

        assertThat(policy.closedSlotNotice(STAFF, START, HOSPITAL)).hasValueSatisfying(notice -> {
            assertThat(notice.messageKey()).isEqualTo(AppointmentSlotPolicy.CLOSED_SLOT_BY_DEACTIVATION_KEY);
            assertThat(notice.arguments()).isEmpty();
        });
    }

    @Test
    @DisplayName("R115-P3-06: another hospital's closed slot is no slot here: its reason is never read out")
    void anotherHospitalsClosedSlotSaysNothing() {
        closedSlot("Department meeting", UUID.randomUUID());

        assertThat(policy.closedSlotNotice(STAFF, START, HOSPITAL)).isEmpty();
        assertThatThrownBy(() -> policy.overbookReasonOffSlot(STAFF, START, HOSPITAL, null))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getMessageKey()).isEqualTo("appointment.overbook.reasonRequired");
                assertThat(refused.getArgs()).isEmpty();
            });
    }

    @ParameterizedTest
    @EnumSource(value = SlotStatus.class, names = {"OPEN", "HELD", "BOOKED"})
    @DisplayName("R115-P3-06: a slot that is not closed has no closing notice")
    void onlyAClosedSlotHasANotice(SlotStatus status) {
        slotAtStart(status, HOSPITAL);

        assertThat(policy.closedSlotNotice(STAFF, START, HOSPITAL)).isEmpty();
    }

    @Test
    @DisplayName("R115-P3-06: a patient's own booking of a closed slot is told only that it is not free")
    void aPatientIsNotToldWhy() {
        closedSlot("Department meeting", HOSPITAL);

        assertThatThrownBy(() -> policy.requirePublishedFreeSlot(STAFF, START, HOSPITAL, null))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getMessageKey()).isEqualTo("portal.booking.slotNotFree");
                assertThat(refused.getArgs()).isEmpty();
            });
    }
}
