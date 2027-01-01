package com.example.hms.service.scheduling;

import com.example.hms.enums.SlotStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.scheduling.AppointmentSlot;
import com.example.hms.service.AppointmentSlotRules;
import com.example.hms.model.scheduling.SessionTemplate;
import com.example.hms.repository.scheduling.AppointmentSlotRepository;
import com.example.hms.repository.scheduling.SessionTemplateRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * The clinic's slot rules, read by every path that gives a clinician's time
 * to a patient: the desk booking and edit, the patient's own booking and
 * reschedule, the referral appointment and the check-out follow-up. (The slot
 * inventory's own {@code book} takes the slot row itself, whose end this
 * class would return anyway.)
 *
 * <p>QA D1060: the slot rules decide how long a visit lasts, never the person
 * booking it. A patient could send any end time: the portal booked 30 minutes
 * against 20-minute slots, and an API call took a clinician's whole day
 * (07:00-19:00) for one self-booking. QA D1063: a slot held for a waitlist
 * offer is not given to anyone else while the hold lasts; the desk booked over
 * it, and the offered patient's accept then failed.
 *
 * <p>{@code AppointmentSlotRulesGuardTest} fails the build when a booking path
 * sets an end time or books a clinician without going through here.
 */
@Component
@RequiredArgsConstructor
public class AppointmentSlotPolicy {

    /**
     * The visit length when no session template covers the time (an ad-hoc
     * clinic): the length every booking path already defaulted to.
     */
    public static final int DEFAULT_VISIT_MINUTES = 30;

    /** QA D1429: the request field a missing overbooking reason is refused on. */
    public static final String OVERBOOK_REASON_FIELD = "overbookReason";

    private final AppointmentSlotRepository slotRepository;
    private final SessionTemplateRepository templateRepository;
    private final Clock clock;

    /** Approved leave, read for a patient's own booking. Setter-injected so constructions keep their arguments. */
    private com.example.hms.repository.StaffLeaveRequestRepository leaveRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLeaveRepository(com.example.hms.repository.StaffLeaveRequestRepository leaveRepository) {
        this.leaveRepository = leaveRepository;
    }

    /**
     * Review of #1864, round 2: a slot whose practitioner is on approved leave over it is not free for a patient,
     * whatever its state says (a hold that ran out after the leave closed the others).
     */
    private boolean onApprovedLeave(UUID staffId, AppointmentSlot slot) {
        return slot.getHospital() != null
            && onApprovedLeave(staffId, slot.getHospital().getId(), slot.getStartAt(), slot.getEndAt());
    }

    /**
     * Whether the clinician is on approved leave at {@code hospitalId} over part of {@code start}..{@code end}:
     * the one question every path that proposes a time for them asks (a published slot, or a checkout
     * follow-up's placeholder time on a day with none).
     */
    public boolean onApprovedLeave(UUID staffId, UUID hospitalId, LocalDateTime start, LocalDateTime end) {
        return leaveRepository != null && staffId != null && hospitalId != null && start != null && end != null
            && com.example.hms.service.support.ApprovedLeave.covers(
                com.example.hms.service.support.ApprovedLeave.touching(leaveRepository, staffId,
                    hospitalId, start.toLocalDate(), end.toLocalDate()),
                start, end);
    }

    /**
     * Whether a patient may take this slot for themselves, online: its visit type is one the hospital lets
     * patients book online ("Online booking" on the visit type), or it has no visit type. Read by every patient
     * path (the slot lists of a booking and of a move, "any clinician", the booking and the move themselves, and
     * the departments with something to book); never by the desk or the waitlist, which book any type.
     */
    public static boolean patientMayBook(AppointmentSlot slot) {
        return slot != null && (slot.getVisitType() == null || slot.getVisitType().isPatientBookable());
    }

    /** The refusal of a staff booking or move into the clinician's approved leave; {0} is the clinician. */
    public static final String ON_APPROVED_LEAVE_KEY = "appointment.staff.onApprovedLeave";

    /**
     * Approved leave blocks every new booking, the desk's included: a booking or a move of a visit to a time
     * inside the clinician's approved leave at {@code hospitalId} is refused on {@code field}, and no
     * overbooking reason lifts it (the desk could overbook into a leave, off the slots or onto a closed one).
     * Part of {@code start}..{@code end} inside the leave is enough. A visit already booked there is not asked
     * about: only the paths that give the clinician new work call this.
     */
    public void requireNotOnApprovedLeave(com.example.hms.model.Staff staff, UUID hospitalId, LocalDateTime start,
                                          LocalDateTime end, String field) {
        if (staff != null && onApprovedLeave(staff.getId(), hospitalId, start, end)) {
            throw new com.example.hms.exception.FieldBusinessException(field, ON_APPROVED_LEAVE_KEY,
                com.example.hms.service.support.ActivePractitionerGuard.displayName(staff));
        }
    }

    /** A slot offered to nobody: its clinician is on approved leave over it (asked once per clinician and day). */
    private java.util.function.Predicate<AppointmentSlot> notOnApprovedLeave() {
        java.util.Map<String, Boolean> asked = new java.util.HashMap<>();
        return slot -> {
            if (leaveRepository == null || slot.getStaff() == null || slot.getStaff().getId() == null
                    || slot.getHospital() == null || slot.getStartAt() == null || slot.getEndAt() == null) {
                return true;
            }
            UUID staffId = slot.getStaff().getId();
            // Whether any approved leave touches the day at all; only then is each slot asked about.
            boolean leaveThatDay = asked.computeIfAbsent(staffId + "|" + slot.getHospital().getId() + "|"
                + slot.getStartAt().toLocalDate(), k -> !com.example.hms.service.support.ApprovedLeave.touching(
                    leaveRepository, staffId, slot.getHospital().getId(), slot.getStartAt().toLocalDate(),
                    slot.getEndAt().toLocalDate()).isEmpty());
            return !leaveThatDay || !onApprovedLeave(staffId, slot);
        };
    }

    /**
     * When a visit with {@code staffId} starting at {@code start} on {@code date}
     * ends, by the slot rules: the generated slot that starts then, else the
     * active session template that covers that time (its slot length), else
     * {@link #DEFAULT_VISIT_MINUTES}. Never past midnight: a visit that would
     * run into the next day ends at 23:59.
     */
    public LocalTime endFor(UUID staffId, LocalDate date, LocalTime start) {
        if (start == null) {
            throw new com.example.hms.exception.FieldBusinessException(com.example.hms.service.AppointmentSlotRules.BOOKED_TIME_FIELD, "appointment.timeRange.invalid");
        }
        int minutes = minutesFor(staffId, date, start);
        LocalTime end = start.plusMinutes(minutes);
        LocalTime capped = end.isAfter(start) ? end : LocalTime.of(23, 59);
        if (!capped.isAfter(start)) {
            // A visit starting at 23:59 would last no time at all.
            throw new com.example.hms.exception.FieldBusinessException(com.example.hms.service.AppointmentSlotRules.BOOKED_TIME_FIELD, "appointment.timeRange.invalid");
        }
        return capped;
    }

    private int minutesFor(UUID staffId, LocalDate date, LocalTime start) {
        if (staffId == null || date == null) {
            return DEFAULT_VISIT_MINUTES;
        }
        LocalDateTime startAt = LocalDateTime.of(date, start);
        AppointmentSlot slot = slotRepository.findFirstByStaff_IdAndStartAt(staffId, startAt).orElse(null);
        if (slot != null && slot.getEndAt() != null && slot.getEndAt().isAfter(startAt)) {
            return (int) com.example.hms.utility.ElapsedTime.between(startAt, slot.getEndAt()).toMinutes();
        }
        return templateRepository.findByStaff_IdAndActiveTrue(staffId).stream()
            .filter(t -> t.appliesOn(date) && covers(t, start))
            .min(Comparator.comparing(SessionTemplate::getStartTime))
            .map(SessionTemplate::getSlotMinutes)
            .filter(m -> m > 0)
            .orElse(DEFAULT_VISIT_MINUTES);
    }

    private static boolean covers(SessionTemplate template, LocalTime start) {
        return template.getStartTime() != null && template.getEndTime() != null
            && start.compareTo(template.getStartTime()) >= 0 && start.compareTo(template.getEndTime()) < 0;
    }

    /**
     * QA D1093: the published slot a patient takes when booking or moving a
     * visit for themselves. A patient's own booking lands exactly on one
     * generated slot of the clinician ({@code staffId}) that starts at
     * {@code start} and is still offerable now (OPEN, or HELD with the hold
     * run out); any other minute, a day with no session, or a slot already
     * BOOKED or BLOCKED is refused. The time input used to accept any minute
     * between 07:00 and 19:00, so a 10:10 booking took two 20-minute slots
     * and a Saturday or a 15:00 with no afternoon session was booked.
     *
     * <p>The slot must be of {@code hospitalId} and, when given, of
     * {@code departmentId}: a slot of another clinic is answered as no
     * published slot at all.
     *
     * <p>Only a patient's own paths call this: staff may overbook, with a
     * reason ({@link #overbookReasonOffSlot}).
     */
    public AppointmentSlot requirePublishedFreeSlot(UUID staffId, LocalDateTime start, UUID hospitalId,
                                                    UUID departmentId) {
        AppointmentSlot slot = staffId == null || start == null ? null
            : slotRepository.findFirstByStaff_IdAndStartAt(staffId, start).orElse(null);
        // A slot of a visit type patients do not book online is not published to them: the same answer.
        if (slot == null || !isOf(slot, hospitalId, departmentId) || !patientMayBook(slot)) {
            throw new com.example.hms.exception.FieldBusinessException(com.example.hms.service.AppointmentSlotRules.BOOKED_TIME_FIELD, "portal.booking.notAPublishedSlot");
        }
        if (!slot.isOfferable(LocalDateTime.now(clock)) || onApprovedLeave(staffId, slot)) {
            throw new com.example.hms.exception.FieldBusinessException(com.example.hms.service.AppointmentSlotRules.BOOKED_TIME_FIELD, "portal.booking.slotNotFree");
        }
        return slot;
    }

    /**
     * QA D1429, coordinator's decision, as in real hospitals: the desk may overbook,
     * with a reason. A staff booking or move onto a published free slot of the
     * clinician needs nothing and returns null. Anywhere else (no slot starts at that
     * minute, a night, a closed day, a slot already taken or blocked) it needs a
     * recorded reason, refused on the field when missing, and returns it trimmed.
     * A slot held for an offer is refused by {@link #requireNoLiveHold} first.
     */
    public String overbookReasonOffSlot(UUID staffId, LocalDateTime start, UUID hospitalId, String reason) {
        if (isPublishedFreeSlot(staffId, start, hospitalId)) {
            return null;
        }
        if (reason == null || reason.isBlank()) {
            // QA R115-P3-06: a slot closed by hand may still be overbooked, but the desk is told it was
            // closed, and why, before it writes a reason and confirms.
            ClosedSlotNotice closed = closedSlotNotice(staffId, start, hospitalId).orElse(null);
            if (closed != null) {
                throw new com.example.hms.exception.FieldBusinessException(OVERBOOK_REASON_FIELD,
                    closed.messageKey(), closed.arguments());
            }
            throw new com.example.hms.exception.FieldBusinessException(OVERBOOK_REASON_FIELD, "appointment.overbook.reasonRequired");
        }
        return reason.trim();
    }

    /** QA R115-P3-06: a closed slot's notice, with the reason it was closed for. */
    public static final String CLOSED_SLOT_KEY = "appointment.overbook.slotClosed";
    /** Closed without a written reason. */
    public static final String CLOSED_SLOT_NO_REASON_KEY = "appointment.overbook.slotClosedNoReason";
    /** Closed by a deactivation and not reopened since: the stored reason is a code, never shown as text. */
    public static final String CLOSED_SLOT_BY_DEACTIVATION_KEY = "appointment.overbook.slotClosedByDeactivation";
    /** Closed because the practitioner is on approved leave: the stored reason is a code, never shown as text. */
    public static final String CLOSED_SLOT_BY_LEAVE_KEY = "appointment.overbook.slotClosedByLeave";

    /** The message a staff reader gets about a closed slot: its key and arguments. */
    public record ClosedSlotNotice(String messageKey, String reason) {
        public Object[] arguments() {
            return reason == null ? new Object[0] : new Object[] {reason};
        }
    }

    /**
     * QA R115-P3-06, decided: staff may still overbook onto a slot an administrator closed by hand, with a
     * reason ({@link #overbookReasonOffSlot}); this is what tells them it was closed and why. Present when the
     * clinician's slot starting at {@code start}, at {@code hospitalId}, is BLOCKED.
     *
     * <p>For staff readers only (the booking refusal on the reason field and the desk's time check): a patient's
     * own booking goes through {@link #requirePublishedFreeSlot}, which says the time is not free and nothing
     * about why. A slot of another hospital answers as no slot at all.
     *
     * <p>Review of #1752: the reason is a hospital's own free text, so it is given only to a request acting at
     * that hospital ({@link #actsAt}). A super-admin who selected another hospital, or none, is not told; nor
     * is a caller of several hospitals acting at another one.
     */
    public java.util.Optional<ClosedSlotNotice> closedSlotNotice(UUID staffId, LocalDateTime start, UUID hospitalId) {
        if (!actsAt(hospitalId)) {
            return java.util.Optional.empty();
        }
        AppointmentSlot slot = staffId == null || start == null ? null
            : slotRepository.findFirstByStaff_IdAndStartAt(staffId, start).orElse(null);
        if (slot == null || slot.getStatus() != SlotStatus.BLOCKED || !isOf(slot, hospitalId, null)) {
            return java.util.Optional.empty();
        }
        String reason = slot.getBlockedReason();
        if (reason == null || reason.isBlank()) {
            return java.util.Optional.of(new ClosedSlotNotice(CLOSED_SLOT_NO_REASON_KEY, null));
        }
        if (com.example.hms.service.StaffDeactivationEffects.BLOCKED_REASON.equalsIgnoreCase(reason.trim())) {
            return java.util.Optional.of(new ClosedSlotNotice(CLOSED_SLOT_BY_DEACTIVATION_KEY, null));
        }
        if (com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON.equalsIgnoreCase(reason.trim())) {
            return java.util.Optional.of(new ClosedSlotNotice(CLOSED_SLOT_BY_LEAVE_KEY, null));
        }
        return java.util.Optional.of(new ClosedSlotNotice(CLOSED_SLOT_KEY, reason.trim()));
    }

    /**
     * The request acts at this hospital: its pinned hospital, for every caller. A super-admin in global view
     * acts at none, and one who selected a hospital acts at that one only. Read without sealing the scope: a
     * booking may still narrow it.
     */
    public static boolean actsAt(UUID hospitalId) {
        return hospitalId != null && hospitalId.equals(com.example.hms.security.tenant.ActingScopeResolver
            .pinnedHospitalIdOf(com.example.hms.security.context.HospitalContextHolder.getContextOrEmpty()));
    }

    private boolean isPublishedFreeSlot(UUID staffId, LocalDateTime start, UUID hospitalId) {
        AppointmentSlot slot = staffId == null || start == null ? null
            : slotRepository.findFirstByStaff_IdAndStartAt(staffId, start).orElse(null);
        // Review of #1864: a slot inside the clinician's approved leave is not a free one, whatever its state says
        // (a hold that ran out after the leave closed the others): the desk needs its overbooking reason.
        return slot != null && isOf(slot, hospitalId, null) && slot.isOfferable(LocalDateTime.now(clock))
            && !onApprovedLeave(staffId, slot);
    }

    private static boolean isOf(AppointmentSlot slot, UUID hospitalId, UUID departmentId) {
        boolean hospitalMatches = hospitalId != null && slot.getHospital() != null
            && hospitalId.equals(slot.getHospital().getId());
        boolean departmentMatches = departmentId == null
            || (slot.getDepartment() != null && departmentId.equals(slot.getDepartment().getId()));
        return hospitalMatches && departmentMatches;
    }

    /**
     * QA D1093: the slots of {@code departmentId} that start at {@code start}
     * and are offerable now, one per clinician at most (the unique index on
     * staff and start): the candidates for "any clinician" at that time, when a patient books. Only slots a
     * patient may take ({@link #patientMayBook}).
     */
    public java.util.List<AppointmentSlot> offerableAt(UUID departmentId, LocalDateTime start) {
        if (departmentId == null || start == null) {
            return java.util.List.of();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        return slotRepository.findByDepartment_IdAndStartAt(departmentId, start).stream()
            .filter(s -> s.getStaff() != null && s.isOfferable(now))
            .filter(AppointmentSlotPolicy::patientMayBook)
            .filter(notOnApprovedLeave())
            .toList();
    }

    /**
     * QA D1093: the slots offerable now on {@code date} at the hospital,
     * narrowed to a department and/or a clinician when given, starting after
     * {@code notBefore} (the hospital's wall clock), earliest first: what a patient is offered, so only slots a
     * patient may take ({@link #patientMayBook}). The shared search is not narrowed (the desk and the waitlist
     * read it too); the narrowing is here.
     */
    public java.util.List<AppointmentSlot> openOn(UUID hospitalId, UUID departmentId, UUID staffId,
                                                  LocalDate date, LocalDateTime notBefore) {
        // QA D1390 (D1347 class): the whole day. A cut at 200 BEFORE the
        // caller's filters (clinician booked over, patient booking window)
        // could hide bookable slots behind unbookable ones.
        // Review of #1864: never a slot inside its clinician's approved leave.
        return slotRepository.searchOpen(hospitalId, departmentId, staffId, null, date, date,
                notBefore, LocalDateTime.now(clock), org.springframework.data.domain.Pageable.unpaged())
            .stream().filter(AppointmentSlotPolicy::patientMayBook).filter(notOnApprovedLeave()).toList();
    }

    /**
     * QA r65 D2731: the departments of one hospital where a patient can still take a slot (published, starting
     * after {@code notBefore} on the hospital's wall clock, open or held past its hold). An empty set is the
     * "nothing to book here yet" of the patient form and of the onboarding checklist.
     *
     * <p>By the rules of the slot list itself ({@link #openOn}): a slot of a visit type patients do not book
     * online does not count, nor one inside its clinician's approved leave. Otherwise the form would name a
     * department as having slots and then offer none on any date.
     */
    public java.util.Set<UUID> departmentsWithOpenSlots(UUID hospitalId, LocalDateTime notBefore) {
        LocalDateTime now = LocalDateTime.now(clock);
        java.util.Set<UUID> departments = new java.util.HashSet<>();
        java.util.List<Object[]> spans = slotRepository.findPatientOpenSlotSpans(hospitalId, notBefore, now);
        if (spans == null) {
            return departments;
        }
        for (Object[] span : spans) {
            UUID departmentId = (UUID) span[0];
            if (departmentId != null && !departments.contains(departmentId) && hasSlotOutsideLeave(
                    hospitalId, departmentId, (UUID) span[1], (LocalDateTime) span[2], (LocalDateTime) span[3],
                    notBefore, now)) {
                departments.add(departmentId);
            }
        }
        return departments;
    }

    /**
     * Whether the clinician still has, in this department, a slot a patient may take between {@code first} and
     * {@code last} that is not inside their approved leave. No approved leave touches the span in the usual
     * case, and the slots are then not read at all.
     */
    private boolean hasSlotOutsideLeave(UUID hospitalId, UUID departmentId, UUID staffId, LocalDateTime first,
                                        LocalDateTime last, LocalDateTime notBefore, LocalDateTime now) {
        if (leaveRepository == null || first == null || last == null) {
            return true;
        }
        java.util.List<com.example.hms.model.StaffLeaveRequest> leaves = com.example.hms.service.support.ApprovedLeave
            .touching(leaveRepository, staffId, hospitalId, first.toLocalDate(), last.toLocalDate());
        if (leaves.isEmpty()) {
            return true;
        }
        return slotRepository.searchOpen(hospitalId, departmentId, staffId, null, first.toLocalDate(),
                last.toLocalDate(), notBefore, now, org.springframework.data.domain.Pageable.unpaged()).stream()
            .filter(AppointmentSlotPolicy::patientMayBook)
            .anyMatch(s -> !com.example.hms.service.support.ApprovedLeave.covers(leaves, s.getStartAt(), s.getEndAt()));
    }

    /**
     * QA D1093: marks the published slot BOOKED by {@code appointment}, so the
     * slot inventory, the waitlist offers and the next patient see it taken.
     * The version column turns a concurrent taker into a friendly refusal,
     * surfaced here (flushed inside the try) rather than at commit.
     */
    public void takeSlot(AppointmentSlot slot, com.example.hms.model.Appointment appointment) {
        slot.setHeldUntil(null);
        slot.setHeldByUserId(null);
        slot.setStatus(SlotStatus.BOOKED);
        slot.setAppointment(appointment);
        try {
            slotRepository.saveAndFlush(slot);
        } catch (org.springframework.dao.OptimisticLockingFailureException e) {
            throw new BusinessException("slot.justTaken");
        }
    }

    /**
     * QA D1139 (round 20): the published slot a checkout follow-up takes: the
     * earliest slot of the clinician ({@code staffId}) on {@code date}, at
     * {@code hospitalId}, that is offerable now, starts later than now, and
     * that {@code free} accepts (no booking already on its time). The pick is
     * empty with {@code published = true} when the clinician publishes slots
     * that day and none is free, and with {@code published = false} when the
     * day has no published slot at all (an ad-hoc clinic, where the caller
     * keeps its own grid).
     */
    public PublishedPick firstFreePublished(UUID staffId, UUID hospitalId, LocalDate date,
                                            java.util.function.Predicate<AppointmentSlot> free) {
        if (staffId == null || date == null) {
            return new PublishedPick(false, null);
        }
        java.util.List<AppointmentSlot> published = slotRepository.findByStaff_IdAndSlotDate(staffId, date).stream()
            .filter(s -> s.getStartAt() != null && s.getEndAt() != null)
            .filter(s -> hospitalId == null || s.getHospital() == null || hospitalId.equals(s.getHospital().getId()))
            .sorted(Comparator.comparing(AppointmentSlot::getStartAt))
            .toList();
        LocalDateTime now = LocalDateTime.now(clock);
        AppointmentSlot pick = published.stream()
            // Review of #1864: nor a slot inside the clinician's approved leave, whatever its state says.
            .filter(s -> s.isOfferable(now) && s.getStartAt().isAfter(now) && free.test(s)
                && !onApprovedLeave(staffId, s))
            .findFirst()
            .orElse(null);
        return new PublishedPick(!published.isEmpty(), pick);
    }

    /** QA D1139: whether the day publishes slots, and the free one picked (null when none). */
    public record PublishedPick(boolean published, AppointmentSlot slot) {
    }

    /**
     * QA D1063: refuses {@code [start, end)} when it overlaps a slot of the
     * clinician that is HELD by a live hold (a waitlist offer waiting for the
     * patient's answer). The slot inventory refused to book such a slot; the
     * other booking paths ignored the hold.
     */
    public void requireNoLiveHold(UUID staffId, LocalDateTime start, LocalDateTime end) {
        if (staffId == null || start == null || end == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        boolean held = slotRepository.findByStaff_IdAndSlotDate(staffId, start.toLocalDate()).stream()
            .filter(s -> s.getStatus() == SlotStatus.HELD)
            .filter(s -> s.getHeldUntil() != null && s.getHeldUntil().isAfter(now))
            .anyMatch(s -> AppointmentSlotRules.overlaps(start, end, s.getStartAt(), s.getEndAt()));
        if (held) {
            throw new BusinessException("slot.heldForOffer");
        }
    }
}
