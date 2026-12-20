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

/**
 * QA r111 P3-01: deactivating a staff member left their weekly templates generating slots, their free slots on sale
 * and their future visits with nobody to see the patient. This is what a deactivation does to that work, and what
 * the admin is shown before confirming:
 * <ul>
 *   <li>free future slots (open or held) are blocked, so nobody books them;</li>
 *   <li>active weekly templates are stopped, so no new slot is generated;</li>
 *   <li>future visits are flagged "to reassign" for reception, never cancelled: the patient is still expected.</li>
 * </ul>
 * Only the staff member's own hospital is touched: the rows are read by their staff id, which belongs to one hospital.
 */
@Service
@RequiredArgsConstructor
public class StaffDeactivationEffects {

    /** Visits still to come that somebody must see: the ones handed over. */
    static final Set<AppointmentStatus> HANDED_OVER = com.example.hms.model.Appointment.REASSIGNABLE;
    static final Set<SlotStatus> FREE = EnumSet.of(SlotStatus.OPEN, SlotStatus.HELD);
    static final String BLOCKED_REASON = "Practitioner deactivated";

    private final AppointmentRepository appointmentRepository;
    private final AppointmentSlotRepository slotRepository;
    private final SessionTemplateRepository templateRepository;
    /** Review of #1732: the staff row's write lock, the one booking takes, so the two never interleave. */
    private final com.example.hms.repository.StaffRepository staffRepository;

    @Transactional(readOnly = true)
    public StaffDeactivationImpactDTO preview(Staff staff) {
        LocalDateTime now = HospitalCalendar.now(staff.getHospital());
        return describe(staff, futureAppointments(staff, now), templateRepository.findByStaff_IdAndActiveTrue(staff.getId()),
            freeSlots(staff), null);
    }

    /**
     * QA r111 P3-01 (review): the effects for each of these staff rows that is no longer active for new work,
     * whichever path switched it off: the staff record itself, the user account (disabled or deleted) or the
     * hospital assignment (retired). Rows still active are left alone. Repeating it changes nothing.
     */
    @Transactional
    public void applyToNoLongerActive(java.util.Collection<Staff> staff) {
        if (staff == null) {
            return;
        }
        staff.stream()
            .filter(Objects::nonNull)
            .filter(row -> !com.example.hms.service.support.ActivePractitionerGuard.isActive(row))
            .forEach(this::apply);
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
        staffRepository.findLockedById(staff.getId());
        LocalDateTime now = HospitalCalendar.now(staff.getHospital());
        List<Appointment> appointments = futureAppointments(staff, now);
        List<SessionTemplate> templates = templateRepository.findByStaff_IdAndActiveTrue(staff.getId());
        List<AppointmentSlot> slots = freeSlots(staff);

        slotRepository.blockFreeSlots(staff.getId(), now, FREE, SlotStatus.BLOCKED, BLOCKED_REASON);
        templateRepository.stopActiveTemplates(staff.getId());
        appointmentRepository.flagForReassignment(staff.getId(), now.toLocalDate(), now.toLocalTime(),
            HANDED_OVER, now);
        return describe(staff, appointments, templates, slots, now);
    }

    /** Review of #1732, round 13: visits still to come at the hospital's clock, the rule the flagging uses. */
    private List<Appointment> futureAppointments(Staff staff, LocalDateTime now) {
        return appointmentRepository.findUpcomingForStaff(staff.getId(), now.toLocalDate(), now.toLocalTime(),
            HANDED_OVER);
    }

    private List<AppointmentSlot> freeSlots(Staff staff) {
        return slotRepository.findByStaff_IdAndStartAtAfterAndStatusInOrderByStartAtAsc(
            staff.getId(), HospitalCalendar.now(staff.getHospital()), FREE);
    }

    private static StaffDeactivationImpactDTO describe(Staff staff, List<Appointment> appointments,
                                                       List<SessionTemplate> templates, List<AppointmentSlot> slots,
                                                       LocalDateTime appliedAt) {
        return StaffDeactivationImpactDTO.builder()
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
