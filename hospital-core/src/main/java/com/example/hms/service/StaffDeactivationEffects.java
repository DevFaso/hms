package com.example.hms.service;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.SlotStatus;
import com.example.hms.model.Appointment;
import com.example.hms.model.Staff;
import com.example.hms.model.scheduling.AppointmentSlot;
import com.example.hms.model.scheduling.SessionTemplate;
import com.example.hms.payload.dto.staff.StaffDeactivationImpactDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.scheduling.AppointmentSlotRepository;
import com.example.hms.repository.scheduling.SessionTemplateRepository;
import com.example.hms.utility.HospitalCalendar;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * QA r111 P3-01: deactivating a staff member left their weekly templates generating slots, their free slots on sale
 * and their future visits with nobody to see the patient. This is what a deactivation does to that work, and what
 * the admin is shown before confirming:
 * <ul>
 *   <li>free future slots (open or held) are blocked, so nobody books them;</li>
 *   <li>active weekly templates are stopped, so no new slot is generated;</li>
 *   <li>future visits are flagged "to reassign" for reception, never cancelled: the patient is still expected;</li>
 *   <li>scheduled shifts still to come are cancelled (QA r112 R112-03): the rota no longer counts on them.</li>
 * </ul>
 * Only one hospital's work is read or touched, the staff member's own (review of #1732): a staff record moved to
 * another hospital keeps its id, and the visits, slots and templates it left behind belong to the old one. Those are
 * handed over there when the record moves ({@link #handOverAt}).
 */
@Service
@RequiredArgsConstructor
public class StaffDeactivationEffects {

    /** Visits still to come that somebody must see: the ones handed over. */
    public static final Set<AppointmentStatus> HANDED_OVER = com.example.hms.model.Appointment.REASSIGNABLE;
    public static final Set<SlotStatus> FREE = EnumSet.of(SlotStatus.OPEN, SlotStatus.HELD);
    public static final String BLOCKED_REASON = "Practitioner deactivated";
    /** QA r112 R112-03: the reason stored on a shift cancelled by a deactivation (a code, like the slots'). */
    public static final String SHIFT_CANCELLED_REASON = BLOCKED_REASON;

    private final AppointmentRepository appointmentRepository;
    private final AppointmentSlotRepository slotRepository;
    private final SessionTemplateRepository templateRepository;
    /** Review of #1732: the staff row's write lock, the one booking takes, so the two never interleave. */
    private final com.example.hms.repository.StaffRepository staffRepository;
    /** QA r112 R112-03: the shifts a deactivation cancels. */
    private final com.example.hms.repository.StaffShiftRepository shiftRepository;
    private final com.example.hms.repository.HospitalRepository hospitalRepository;
    /** The day records the rota wrote for the shifts cancelled here: brought in line with what is left. */
    private final com.example.hms.repository.StaffAvailabilityRepository dayRepository;

    @Transactional(readOnly = true)
    public StaffDeactivationImpactDTO preview(Staff staff) {
        UUID hospitalId = hospitalIdOf(staff);
        if (hospitalId == null) {
            return describe(List.of(), List.of(), List.of(), List.of(), null);
        }
        LocalDateTime now = HospitalCalendar.now(staff.getHospital());
        return describe(futureAppointments(staff.getId(), hospitalId, now),
            templateRepository.findByStaff_IdAndHospital_IdAndActiveTrue(staff.getId(), hospitalId),
            freeSlots(staff.getId(), hospitalId, now), upcomingShifts(staff.getId(), hospitalId, now), null);
    }

    /**
     * QA r111 P3-01 (review): the effects for each of these staff rows that is no longer active for new work,
     * whichever path switched it off: the staff record itself, the user account (disabled or deleted) or the
     * hospital assignment (retired). Rows still active are left alone. Repeating it changes nothing.
     *
     * <p>Review of #1732: the rows are locked in one order, by id (the order slot generation and template transfers
     * use), whatever order the caller collected them in: a batch that locked B then A could wait opposite a run
     * holding A and wanting B. Callers pass every row of one batch in a single call.
     */
    @Transactional
    public void applyToNoLongerActive(java.util.Collection<Staff> staff) {
        if (staff == null) {
            return;
        }
        staff.stream()
            .filter(Objects::nonNull)
            .filter(row -> row.getId() != null)
            .filter(row -> !com.example.hms.service.support.ActivePractitionerGuard.isActive(row))
            .collect(java.util.stream.Collectors.toMap(Staff::getId, row -> row, (first, again) -> first,
                java.util.LinkedHashMap::new))
            .values().stream()
            .sorted(Comparator.comparing(row -> row.getId().toString()))
            // Review of #1734: whether each is still inactive, and where it works, is read again under its lock.
            .forEach(row -> handOverAtCurrentHospital(row, true));
    }

    /**
     * QA r112 R112-02 (review of #1739): one row of the catch-up, by id, in one transaction. The row is locked and
     * read here, so its account, assignment and hospital are read in this session (a copy loaded before the
     * transaction began cannot read them), and whether it is still inactive is asked under the lock: a row
     * reactivated meanwhile is left alone.
     *
     * @return whether its work was handed over
     */
    @Transactional
    public boolean catchUp(UUID staffId) {
        Staff locked = staffId == null ? null : staffRepository.findLockedById(staffId).orElse(null);
        if (locked == null || staffRepository.isActivePractitionerNow(staffId)) {
            return false;
        }
        handOverLocked(locked, locked.getHospital());
        return true;
    }

    /**
     * Review of #1732 (concurrency): the staff row is locked first, the lock booking and template writes take, so
     * a booking either committed before (its visit is flagged below) or waits and is refused. The changes are
     * then written by conditional statements on the rows as they are now, writing only the columns this owns:
     * never a whole appointment, slot or template saved back from the copy read here, which would undo a
     * cancellation or booking made meanwhile.
     */
    @Transactional
    public StaffDeactivationImpactDTO apply(Staff staff) {
        return handOverAtCurrentHospital(staff, false);
    }

    /**
     * Review of #1734 (concurrency): the hospital is read from the database once the staff row is locked, never
     * taken from the copy the caller loaded before waiting. A move to another hospital that committed meanwhile has
     * already handed the old hospital's work over; this hands over what the row has where it works now.
     *
     * @param onlyIfStillInactive a batch collected before the lock: a row reactivated meanwhile is left alone
     */
    private StaffDeactivationImpactDTO handOverAtCurrentHospital(Staff staff, boolean onlyIfStillInactive) {
        staffRepository.findLockedById(staff.getId());
        if (onlyIfStillInactive && staffRepository.isActivePractitionerNow(staff.getId())) {
            return describe(List.of(), List.of(), List.of(), List.of(), null);
        }
        UUID hospitalIdNow = staffRepository.findHospitalIdNow(staff.getId()).orElse(null);
        com.example.hms.model.Hospital hospital = staff.getHospital();
        if (hospitalIdNow == null) {
            hospital = null;
        } else if (hospital == null || !hospitalIdNow.equals(hospital.getId())) {
            hospital = hospitalRepository.findById(hospitalIdNow).orElse(null);
        }
        return handOverLocked(staff, hospital);
    }

    /**
     * The staff member's work at {@code hospital} is handed over: their free slots there closed, their templates
     * there stopped, their visits there still to come flagged for that hospital's reception. Used by a
     * deactivation (their own hospital) and by a move to another hospital (the one they leave; review of #1732).
     */
    @Transactional
    public StaffDeactivationImpactDTO handOverAt(Staff staff, com.example.hms.model.Hospital hospital) {
        staffRepository.findLockedById(staff.getId());
        return handOverLocked(staff, hospital);
    }

    /** {@link #handOverAt} once the staff row is locked. */
    private StaffDeactivationImpactDTO handOverLocked(Staff staff, com.example.hms.model.Hospital hospital) {
        UUID hospitalId = hospital != null ? hospital.getId() : null;
        if (hospitalId == null) {
            return describe(List.of(), List.of(), List.of(), List.of(), null);
        }
        LocalDateTime now = HospitalCalendar.now(hospital);
        List<Appointment> appointments = futureAppointments(staff.getId(), hospitalId, now);
        List<SessionTemplate> templates = templateRepository.findByStaff_IdAndHospital_IdAndActiveTrue(staff.getId(),
            hospitalId);
        List<AppointmentSlot> slots = freeSlots(staff.getId(), hospitalId, now);
        List<com.example.hms.model.StaffShift> shifts = upcomingShifts(staff.getId(), hospitalId, now);

        slotRepository.blockFreeSlots(staff.getId(), hospitalId, now, FREE, SlotStatus.BLOCKED, BLOCKED_REASON);
        templateRepository.stopActiveTemplates(staff.getId(), hospitalId);
        appointmentRepository.flagForReassignment(staff.getId(), hospitalId, now.toLocalDate(), now.toLocalTime(),
            HANDED_OVER, now);
        shiftRepository.cancelUpcomingScheduled(staff.getId(), hospitalId, now.toLocalDate(), now.toLocalTime(),
            SHIFT_CANCELLED_REASON, now);
        shifts.stream().map(com.example.hms.model.StaffShift::getShiftDate).distinct().forEach(date ->
            com.example.hms.service.support.ShiftDayRecord.reconcile(shiftRepository, dayRepository, staff.getId(),
                hospitalId, date));
        return describe(appointments, templates, slots, shifts, now);
    }

    private static UUID hospitalIdOf(Staff staff) {
        return staff != null && staff.getHospital() != null ? staff.getHospital().getId() : null;
    }

    /** Review of #1732, round 13: visits still to come at the hospital's clock, the rule the flagging uses. */
    private List<Appointment> futureAppointments(UUID staffId, UUID hospitalId, LocalDateTime now) {
        return appointmentRepository.findUpcomingForStaff(staffId, hospitalId, now.toLocalDate(), now.toLocalTime(),
            HANDED_OVER);
    }

    private List<AppointmentSlot> freeSlots(UUID staffId, UUID hospitalId, LocalDateTime now) {
        return slotRepository.findByStaff_IdAndHospital_IdAndStartAtAfterAndStatusInOrderByStartAtAsc(
            staffId, hospitalId, now, FREE);
    }

    private List<com.example.hms.model.StaffShift> upcomingShifts(UUID staffId, UUID hospitalId, LocalDateTime now) {
        return shiftRepository.findUpcomingScheduled(staffId, hospitalId, now.toLocalDate(), now.toLocalTime());
    }

    private static StaffDeactivationImpactDTO describe(List<Appointment> appointments,
                                                       List<SessionTemplate> templates, List<AppointmentSlot> slots,
                                                       List<com.example.hms.model.StaffShift> shifts,
                                                       LocalDateTime appliedAt) {
        return StaffDeactivationImpactDTO.builder()
            .futureShifts(shifts.size())
            .shifts(shifts.stream().map(s -> StaffDeactivationImpactDTO.ShiftItem.builder()
                .id(String.valueOf(s.getId()))
                .date(s.getShiftDate())
                .startTime(s.getStartTime())
                .endTime(s.getEndTime())
                .departmentName(s.getDepartment() != null ? s.getDepartment().getName() : null)
                .build()).toList())
            .futureAppointments(appointments.size())
            .activeTemplates(templates.size())
            .openSlots(slots.size())
            .appointments(appointments.stream().map(a -> StaffDeactivationImpactDTO.AppointmentItem.builder()
                .id(String.valueOf(a.getId()))
                .date(a.getAppointmentDate())
                .startTime(a.getStartTime())
                .status(a.getStatus() != null ? a.getStatus().name() : null)
                .departmentName(a.getDepartment() != null ? a.getDepartment().getName() : null)
                .build()).toList())
            .templates(templates.stream()
                .sorted(Comparator.comparing(SessionTemplate::getDayOfWeek).thenComparing(SessionTemplate::getStartTime))
                .map(t -> StaffDeactivationImpactDTO.TemplateItem.builder()
                    .id(String.valueOf(t.getId()))
                    .dayOfWeek(t.getDayOfWeek())
                    .startTime(t.getStartTime())
                    .endTime(t.getEndTime())
                    .visitTypeName(t.getVisitType() != null ? t.getVisitType().getName() : null)
                    .effectiveFrom(t.getEffectiveFrom())
                    .effectiveTo(t.getEffectiveTo())
                    .build()).toList())
            .firstOpenSlot(slots.stream().map(AppointmentSlot::getSlotDate).filter(Objects::nonNull)
                .min(Comparator.naturalOrder()).orElse(null))
            .lastOpenSlot(slots.stream().map(AppointmentSlot::getSlotDate).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null))
            .appliedAt(appliedAt)
            .build();
    }
}
