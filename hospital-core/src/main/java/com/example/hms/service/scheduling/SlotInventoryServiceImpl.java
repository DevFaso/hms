package com.example.hms.service.scheduling;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.SlotStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Appointment;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.scheduling.AppointmentSlot;
import com.example.hms.model.scheduling.SessionTemplate;
import com.example.hms.model.scheduling.VisitType;
import com.example.hms.payload.dto.scheduling.AppointmentSlotDTO;
import com.example.hms.payload.dto.scheduling.SlotGenerationResultDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.scheduling.AppointmentSlotRepository;
import com.example.hms.repository.scheduling.SessionTemplateRepository;
import com.example.hms.service.AppointmentSlotRules;
import com.example.hms.utility.RoleValidator;
import com.example.hms.utility.DisplayDates;
import com.example.hms.service.support.ActivePractitionerGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class SlotInventoryServiceImpl implements SlotInventoryService {

    private static final String FIELD_SLOT = "slotId";
    /** QA r111 P3-06: the slot time in an audit target, "2026-12-19 09:00" (data for the journal, not a notice). */
    private static final java.time.format.DateTimeFormatter AUDIT_SLOT_TIME =
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT);

    /**
     * V312: the booking confirmation SMS, queued in the patient notification
     * ledger once the booking commits. Setter-injected so unit tests that
     * build this service by constructor keep compiling; null there.
     */
    private com.example.hms.service.notification.PatientNotificationLedger notificationLedger;

    @org.springframework.beans.factory.annotation.Autowired
    void setNotificationLedger(com.example.hms.service.notification.PatientNotificationLedger notificationLedger) {
        this.notificationLedger = notificationLedger;
    }

    private com.example.hms.service.AuditEventLogService bookingAudit;

    @org.springframework.beans.factory.annotation.Autowired
    void setBookingAudit(com.example.hms.service.AuditEventLogService bookingAudit) {
        this.bookingAudit = bookingAudit;
    }


    /*
     * MAX_GENERATION_DAYS (the interface's): how far ahead one call may materialise. A rolling horizon is the
     * intended operating mode; an unbounded range would let one request generate years of rows and lock the
     * table doing it.
     */

    /** The nightly generation reads the hospital it is given. Setter-injected so constructions keep their arguments. */
    private com.example.hms.repository.HospitalRepository hospitalRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setHospitalRepository(com.example.hms.repository.HospitalRepository hospitalRepository) {
        this.hospitalRepository = hospitalRepository;
    }

    /** Approved leave: no slot is generated inside it. Setter-injected so constructions keep their arguments. */
    private com.example.hms.repository.StaffLeaveRequestRepository leaveRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLeaveRepository(com.example.hms.repository.StaffLeaveRequestRepository leaveRepository) {
        this.leaveRepository = leaveRepository;
    }

    private static final int MAX_SEARCH_RESULTS = 200;

    private static final String SLOT_UNAVAILABLE = "slot.unavailable";
    private static final String SLOT_IN_PAST = "slot.inPast";

    private final SessionTemplateRepository templateRepository;
    private final AppointmentSlotRepository slotRepository;
    private final AppointmentRepository appointmentRepository;
    private final PatientRepository patientRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final RoleValidator roleValidator;
    /**
     * The slot clock: it writes {@code heldUntil} and every availability check,
     * the hold-reclaim sweep and the open-slot search read it back.
     * {@code SlotFhirMapper} already reads {@code heldUntil} with the same bean.
     */
    private final Clock clock;
    /** QA D1073: the person who booked from a slot (the desk, or the waitlist accept) is its creator. */
    private final com.example.hms.repository.UserRepository userRepository;

    /** Review of #1732: the staff row lock a deactivation holds. Setter-injected so constructions keep their arguments. */
    private com.example.hms.repository.StaffRepository staffRepository;

    /** Review of #1732, round 11: re-reads a template under the practitioner's lock. Null in plain unit tests. */
    private jakarta.persistence.EntityManager entityManager;

    @jakarta.persistence.PersistenceContext
    void setEntityManager(jakarta.persistence.EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStaffRepository(com.example.hms.repository.StaffRepository staffRepository) {
        this.staffRepository = staffRepository;
    }

    /**
     * Review of #1732: may this template still generate? Under the practitioner's lock, read from the database
     * now: a deactivation that committed after the templates were listed stopped the template and blocked the
     * slots, and generation must not add new open ones behind it. A template handed to another practitioner
     * meanwhile generates nothing for the old one either. A template that may still generate is then read again
     * from the database, so an edit of its hours that committed first is what generation slices (review of #1732,
     * round 11: the copy listed before the lock still had the old hours).
     */
    private boolean stillGenerates(SessionTemplate template) {
        if (staffRepository == null) {
            return true;
        }
        UUID staffId = template.getStaff().getId();
        staffRepository.findLockedById(staffId);
        // Review of #1739: and the practitioner still belongs to the template's hospital, as the database has the
        // row once the lock is held (a move that committed while this waited generates nothing at the old one).
        if (!staffRepository.isActivePractitionerNow(staffId)
            || !staffRepository.belongsToHospitalNow(staffId, template.getHospital().getId())
            || !templateRepository.isActiveForStaffNow(template.getId(), staffId)) {
            return false;
        }
        if (entityManager != null && entityManager.contains(template)) {
            entityManager.refresh(template);
        }
        return true;
    }

    @Override
    @Transactional
    public SlotGenerationResultDTO generate(LocalDate from, LocalDate to) {
        UUID hospitalId = requireHospital();
        LocalDate start = from != null ? from : LocalDate.now(clock);
        LocalDate end = to != null ? to : start.plusWeeks(4);

        if (end.isBefore(start)) {
            // QA D854: bundle keys, in the admin's language.
            throw new FieldBusinessException("to", "slot.generation.windowInverted");
        }
        if (start.plusDays(MAX_GENERATION_DAYS).isBefore(end)) {
            throw new FieldBusinessException("to", "slot.generation.tooLong", MAX_GENERATION_DAYS);
        }

        SlotGenerationResultDTO result = materialise(hospitalId, start, end);

        // QA r111 P3-06: the journal says how many slots were made and how many already existed, over which days;
        // a run that made none reads as such, not as « Création : Créneau ».
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("slotsCreated", result.getSlotsCreated());
        details.put("skippedExisting", result.getSkippedExisting());
        details.put("slotsReopened", result.getSlotsReopened());
        details.put("templatesApplied", result.getTemplatesApplied());
        details.put("from", start.toString());
        details.put("to", end.toString());
        com.example.hms.security.audit.WriteAuditDetail.describe(null, (UUID) null, null, details);
        return result;
    }

    @Override
    @Transactional
    public java.util.Optional<SlotGenerationResultDTO> generateRollingHorizon(UUID hospitalId, int horizonDays) {
        if (hospitalId == null || hospitalRepository == null) {
            return java.util.Optional.empty();
        }
        com.example.hms.model.Hospital hospital = hospitalRepository.findById(hospitalId).orElse(null);
        // Read again here, in the transaction that generates: a hospital suspended since the job listed it
        // gets nothing.
        if (!operating(hospital)) {
            return java.util.Optional.empty();
        }
        // Today at the hospital, not on the server: a clinic ahead of UTC is already in its next day.
        LocalDate start = com.example.hms.utility.HospitalCalendar.today(hospital, clock);
        LocalDate end = start.plusDays(Math.clamp(horizonDays, 1, MAX_GENERATION_DAYS));
        return java.util.Optional.of(materialise(hospitalId, start, end));
    }

    /** Switched on, in the ACTIVE lifecycle state, and so is its organisation when it has one. */
    private static boolean operating(com.example.hms.model.Hospital hospital) {
        if (hospital == null || !hospital.isActive()
            || hospital.getLifecycleState() != com.example.hms.enums.HospitalLifecycleState.ACTIVE) {
            return false;
        }
        com.example.hms.model.Organization organization = hospital.getOrganization();
        return organization == null || (organization.isActive()
            && organization.getLifecycleState() == com.example.hms.enums.OrganizationLifecycleState.ACTIVE);
    }

    /**
     * The one generation, for the hospital and window its caller has settled: the signed-in admin's own hospital
     * ({@link #generate}) or the one the nightly job was given ({@link #generateRollingHorizon}).
     */
    private SlotGenerationResultDTO materialise(UUID hospitalId, LocalDate start, LocalDate end) {
        // Locked one practitioner at a time, always in the same order, so two runs never wait on each other.
        List<SessionTemplate> templates = templateRepository.findByHospital_IdAndActiveTrue(hospitalId).stream()
            .sorted(java.util.Comparator.comparing((SessionTemplate t) -> String.valueOf(t.getStaff().getId()))
                .thenComparing(t -> String.valueOf(t.getId())))
            .toList();
        int created = 0;
        int skipped = 0;
        int reopened = 0;
        int applied = 0;
        int withheld = 0;
        int closed = 0;

        for (SessionTemplate template : templates) {
            // QA r111 P3-01: a practitioner who has left gets no new slots, even from a template still on file,
            // nor one deactivated while this run was going (review of #1732).
            // Review of #1734: nor one left at a hospital the practitioner no longer belongs to.
            if (!ActivePractitionerGuard.servesAt(template.getStaff(), template.getHospital())
                || !stillGenerates(template)) {
                continue;
            }
            UUID staffId = template.getStaff().getId();
            // Review of #1864: in seconds of the day, never a LocalTime that wraps past midnight (a session ending
            // at 23:30 went round the clock for ever); a session's last slot ends by its end, on its own day.
            int stepSeconds = template.getSlotMinutes() * 60;
            int sessionEnd = template.getEndTime().toSecondOfDay();
            if (stepSeconds <= 0) {
                continue;
            }
            // An approved leave of this practitioner: nothing is put on sale inside it.
            List<com.example.hms.model.StaffLeaveRequest> leaves =
                com.example.hms.service.support.ApprovedLeave.touching(leaveRepository, staffId, hospitalId, start, end);
            boolean used = false;
            for (LocalDate date = start; !date.isAfter(end); date = date.plusDays(1)) {
                if (!template.appliesOn(date)) {
                    continue;
                }
                used = true;
                // Review of #1864: what the practitioner already has that day, whatever its length. A slot is
                // never added over one of them (a slot closed 09:00-09:30, then a template cut to 15 minutes,
                // put 09:15-09:30 on sale inside the closed half hour).
                List<AppointmentSlot> sameDay = new java.util.ArrayList<>(
                    Objects.requireNonNullElse(slotRepository.findByStaff_IdAndSlotDate(staffId, date), List.of()));
                for (int second = template.getStartTime().toSecondOfDay();
                     second + stepSeconds <= sessionEnd; second += stepSeconds) {

                    LocalDateTime startAt = date.atStartOfDay().plusSeconds(second);
                    LocalDateTime endAt = startAt.plusMinutes(template.getSlotMinutes());
                    // Idempotent, and the same check the unique index enforces:
                    // one clinician cannot be in two places at one moment.
                    java.util.Optional<AppointmentSlot> existing =
                        slotRepository.findFirstByStaff_IdAndStartAt(staffId, startAt);
                    if (existing.isPresent()) {
                        AppointmentSlot slot = existing.get();
                        // Review of #1864, round 2: a slot that exists is judged on its own times, never on the
                        // template's (after a change of length they differ: a leave from 09:15 closed 09:00-09:15).
                        boolean onLeave = com.example.hms.service.support.ApprovedLeave.covers(
                            leaves, slot.getStartAt(), slot.getEndAt());
                        // Review of #1864: the practitioner's slot at that minute may be another hospital's (a
                        // record moved here keeps its id): this hospital's generation never changes it.
                        boolean here = slot.getHospital() != null && hospitalId.equals(slot.getHospital().getId());
                        if (here && onLeave && closesForLeave(slot)) {
                            // Published before the leave was approved: no longer on sale.
                            closeForLeave(slot);
                            closed++;
                        } else if (!onLeave && (reopensAfter(slot, template,
                                com.example.hms.service.StaffDeactivationEffects.BLOCKED_REASON)
                            || reopensAfter(slot, template,
                                com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON))) {
                            // R113S-N1: a slot the deactivation closed comes back for the practitioner who serves
                            // again, and one a leave closed once the leave no longer covers it; anything else
                            // already there (hand-closed, booked, held, past) stays as it is.
                            reopen(slot, template);
                            reopened++;
                        } else {
                            skipped++;
                        }
                        continue;
                    }
                    if (com.example.hms.service.support.ApprovedLeave.covers(leaves, startAt, endAt)) {
                        withheld++;
                        continue;
                    }
                    if (overlapsAny(sameDay, startAt, endAt)) {
                        skipped++;
                        continue;
                    }
                    AppointmentSlot made = buildSlot(template, date, startAt);
                    slotRepository.save(made);
                    sameDay.add(made);
                    created++;
                }
            }
            if (used) {
                applied++;
            }
        }

        log.info("Slot generation for hospital {}: {} template(s), {} created, {} reopened, {} already present, "
                + "{} withheld for leave, {} closed for leave",
            hospitalId, applied, created, reopened, skipped, withheld, closed);

        return SlotGenerationResultDTO.builder()
            .from(start).to(end)
            .templatesApplied(applied)
            .slotsCreated(created)
            .skippedExisting(skipped)
            .slotsReopened(reopened)
            .withheldForLeave(withheld)
            .closedForLeave(closed)
            .build();
    }

    /**
     * R113S-N1: true only for a slot closed for {@code reason} (the reserved one a deactivation or an approved
     * leave writes, which a manual block may not use), never booked, still ahead, and at the template's hospital.
     */
    private boolean reopensAfter(AppointmentSlot slot, SessionTemplate template, String reason) {
        return slot.getStatus() == SlotStatus.BLOCKED
            && reason.equals(slot.getBlockedReason())
            && slot.getAppointment() == null
            // Review of #1749: slot times are the hospital's wall clock, as the deactivation that closed them read it.
            && slot.getStartAt() != null && slot.getStartAt().isAfter(hospitalNow(slot))
            && slot.getHospital() != null && template.getHospital() != null
            && java.util.Objects.equals(slot.getHospital().getId(), template.getHospital().getId())
            // Review of #1749: only a slot of the template's own length; a longer one would run into the next
            // slot, which may have been closed by hand. A slot of another length stays as it is.
            // Wall-clock times, compared the way buildSlot sets the end: start plus the template's minutes.
            && slot.getStartAt().plusMinutes(template.getSlotMinutes()).equals(slot.getEndAt());
    }

    /**
     * A free, never-booked slot still ahead: the only kind an approved leave closes. A hold that has run out is
     * free (review of #1864, round 2: it is offered again without waiting for the reclaim sweep).
     */
    private boolean closesForLeave(AppointmentSlot slot) {
        return slot.isOfferable(LocalDateTime.now(clock)) && slot.getAppointment() == null
            && slot.getStartAt() != null && slot.getStartAt().isAfter(hospitalNow(slot));
    }

    private void closeForLeave(AppointmentSlot slot) {
        clearHold(slot);
        slot.setStatus(SlotStatus.BLOCKED);
        slot.setBlockedReason(com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON);
        slotRepository.save(slot);
    }

    /** Whether the slot's practitioner is on approved leave over the slot's own time. */
    private boolean onApprovedLeave(AppointmentSlot slot) {
        Staff staff = slot.getStaff();
        return staff != null && staff.getId() != null && leaveRepository != null && slot.getHospital() != null
            && slot.getStartAt() != null && slot.getEndAt() != null
            && com.example.hms.service.support.ApprovedLeave.covers(
                com.example.hms.service.support.ApprovedLeave.touching(leaveRepository, staff.getId(),
                    slot.getHospital().getId(), slot.getStartAt().toLocalDate(), slot.getEndAt().toLocalDate()),
                slot.getStartAt(), slot.getEndAt());
    }

    @Override
    @Transactional(readOnly = true)
    public boolean coveredByApprovedLeave(AppointmentSlot slot) {
        return slot != null && onApprovedLeave(slot);
    }

    /**
     * A hold given up or run out: the slot is free again, unless its practitioner is on approved leave over it
     * (review of #1864, round 2), in which case it is closed as the leave's other free slots were.
     */
    private void freeAfterHold(AppointmentSlot slot) {
        clearHold(slot);
        if (onApprovedLeave(slot)) {
            slot.setStatus(SlotStatus.BLOCKED);
            slot.setBlockedReason(com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON);
        } else {
            slot.setStatus(SlotStatus.OPEN);
        }
    }

    private LocalDateTime hospitalNow(AppointmentSlot slot) {
        return LocalDateTime.now(
            clock.withZone(com.example.hms.utility.HospitalCalendar.zoneOf(slot.getHospital(), clock)));
    }

    /** Whether the practitioner already has a slot, of any state, over part of this time. */
    private static boolean overlapsAny(List<AppointmentSlot> sameDay, LocalDateTime startAt, LocalDateTime endAt) {
        return sameDay.stream().anyMatch(slot -> slot.getStartAt() != null && slot.getEndAt() != null
            && AppointmentSlotRules.overlaps(slot.getStartAt(), slot.getEndAt(), startAt, endAt));
    }

    @Override
    @Transactional
    public int closeForApprovedLeave(UUID staffId, UUID hospitalId) {
        if (staffId == null || hospitalId == null || leaveRepository == null) {
            return 0;
        }
        // The server's day less one: every slot that may still be ahead at the practitioner's hospital.
        LocalDateTime since = LocalDateTime.now(clock).minusDays(1);
        // Review of #1864: this hospital's slots only (a record moved elsewhere keeps its id).
        List<AppointmentSlot> free = Objects.requireNonNullElse(
                slotRepository.findByStaff_IdAndStartAtAfterAndStatusInOrderByStartAtAsc(
                    staffId, since, java.util.Set.of(SlotStatus.OPEN, SlotStatus.HELD)), List.<AppointmentSlot>of())
            .stream()
            .filter(slot -> slot.getHospital() != null && hospitalId.equals(slot.getHospital().getId()))
            .toList();
        if (free.isEmpty()) {
            return 0;
        }
        List<com.example.hms.model.StaffLeaveRequest> leaves = com.example.hms.service.support.ApprovedLeave.touching(
            leaveRepository, staffId, hospitalId, since.toLocalDate(),
            free.get(free.size() - 1).getStartAt().toLocalDate());
        int closed = 0;
        for (AppointmentSlot slot : free) {
            if (closesForLeave(slot)
                && com.example.hms.service.support.ApprovedLeave.covers(leaves, slot.getStartAt(), slot.getEndAt())) {
                closeForLeave(slot);
                closed++;
            }
        }
        if (closed > 0) {
            log.info("Closed {} free slot(s) of staff {} inside an approved leave", closed, staffId);
        }
        return closed;
    }

    /** Refuses a slot whose practitioner is on approved leave over its time (held just before the approval). */
    private void requireNotOnLeave(AppointmentSlot slot) {
        if (onApprovedLeave(slot)) {
            throw new BusinessException(SLOT_UNAVAILABLE);
        }
    }

    /** Opens the slot for the template; its times are unchanged (the same length, checked above). */
    private void reopen(AppointmentSlot slot, SessionTemplate template) {
        slot.setStatus(SlotStatus.OPEN);
        slot.setBlockedReason(null);
        slot.setSessionTemplate(template);
        slot.setDepartment(template.getDepartment());
        slot.setVisitType(template.getVisitType());
        slotRepository.save(slot);
    }

    private AppointmentSlot buildSlot(SessionTemplate template, LocalDate date, LocalDateTime startAt) {
        return AppointmentSlot.builder()
            .sessionTemplate(template)
            .hospital(template.getHospital())
            .department(template.getDepartment())
            .staff(template.getStaff())
            .visitType(template.getVisitType())
            .slotDate(date)
            .startAt(startAt)
            .endAt(startAt.plusMinutes(template.getSlotMinutes()))
            .status(SlotStatus.OPEN)
            .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AppointmentSlotDTO> searchOpen(UUID departmentId, UUID staffId, UUID visitTypeId,
                                               LocalDate from, LocalDate to, int limit) {
        LocalDate start = from != null ? from : LocalDate.now(clock);
        LocalDate end = to != null ? to : start.plusWeeks(2);
        int capped = limit <= 0 ? 50 : Math.min(limit, MAX_SEARCH_RESULTS);
        // The window is now read whole before the cut, so it is bounded the
        // same way as the paged search (refused, never cut).
        requireSearchWindow(start, end);
        // QA D1390: the limit is applied AFTER the booked-over filter, so a
        // search for 200 answers 200 open slots when that many exist (it cut
        // 200 rows first and filtered 18 of them away).
        return openSlots(departmentId, staffId, visitTypeId, start, end).stream()
            .limit(capped)
            .map(this::toDto)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Page<AppointmentSlotDTO> searchOpenPage(UUID departmentId, UUID staffId, UUID visitTypeId,
                                                   LocalDate from, LocalDate to, int page, int size) {
        LocalDate start = from != null ? from : LocalDate.now(clock);
        LocalDate end = to != null ? to : start.plusWeeks(2);
        requireSearchWindow(start, end);
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, SEARCH_PAGE_MAX));
        List<AppointmentSlot> open = openSlots(departmentId, staffId, visitTypeId, start, end);
        List<AppointmentSlotDTO> rows = open.stream()
            .skip(pageable.getOffset())
            .limit(pageable.getPageSize())
            .map(this::toDto)
            .toList();
        return new PageImpl<>(rows, pageable, open.size());
    }

    /** QA D1390: a search reads its whole window, so the window is bounded; refused, never cut. */
    private static void requireSearchWindow(LocalDate start, LocalDate end) {
        if (start.plusDays(MAX_SEARCH_DAYS).isBefore(end)) {
            throw new FieldBusinessException("to", "slot.search.tooLong", MAX_SEARCH_DAYS);
        }
    }

    /**
     * Every slot of the window that can be offered now, earliest first (id
     * breaks ties, so a page boundary is the same on every read). QA D1013:
     * a desk, portal or referral booking takes the clinician's time without
     * touching the slot rows, so a slot the clinician is already booked over
     * is not offered (one read per clinician and day). QA D1390: read whole
     * and filtered BEFORE any cut, so a count or a page covers every row.
     */
    private List<AppointmentSlot> openSlots(UUID departmentId, UUID staffId, UUID visitTypeId,
                                            LocalDate start, LocalDate end) {
        UUID hospitalId = requireHospital();
        LocalDateTime now = LocalDateTime.now(clock);
        Map<String, List<Appointment>> booked = new HashMap<>();
        Map<String, Boolean> onLeaveThatDay = new HashMap<>();
        return slotRepository.searchOpen(
                hospitalId, departmentId, staffId, visitTypeId, start, end,
                // Never offer a slot in the past, even on today's date.
                now, now, Pageable.unpaged())
            .stream()
            // QA r111 P3-01: never offer a slot of a practitioner who has left, nor (review of #1734) one left at a
            // hospital they have moved from.
            .filter(slot -> ActivePractitionerGuard.servesAt(slot.getStaff(), slot.getHospital()))
            // Review of #1864: nor one inside its practitioner's approved leave (a hold that ran out after the
            // leave closed the others). Asked only for a practitioner with a leave touching that day.
            .filter(slot -> !onLeaveThatDay.computeIfAbsent(slot.getStaff().getId() + "|" + slot.getSlotDate(),
                    k -> leaveRepository != null && slot.getStartAt() != null && slot.getEndAt() != null
                        && !com.example.hms.service.support.ApprovedLeave.touching(leaveRepository,
                            slot.getStaff().getId(), hospitalId, slot.getStartAt().toLocalDate(),
                            slot.getEndAt().toLocalDate()).isEmpty())
                || !onApprovedLeave(slot))
            .filter(slot -> !clinicianBookedOver(slot, booked))
            .sorted(Comparator.comparing(AppointmentSlot::getStartAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(AppointmentSlot::getId, Comparator.nullsLast(Comparator.naturalOrder())))
            .toList();
    }

    /**
     * QA D1013: whether the slot's clinician already holds an appointment over
     * the slot's time, made by any path (the desk, the patient portal, a
     * referral, the check-out follow-up), other than the slot's own. The
     * inventory used to know only about bookings made through it, so a
     * waitlist offer sold a time the desk had already given away, and the
     * clinician had two patients at 09:20.
     */
    private boolean clinicianBookedOver(AppointmentSlot slot, Map<String, List<Appointment>> cache) {
        Staff staff = slot.getStaff();
        if (staff == null || staff.getId() == null) {
            return false;
        }
        List<Appointment> sameDay = cache.computeIfAbsent(staff.getId() + "|" + slot.getSlotDate(),
            k -> com.example.hms.service.support.ClinicianBookings.onDay(appointmentRepository, staff.getId(), slot.getSlotDate(), null));
        return bookedOver(slot, sameDay);
    }

    private static boolean bookedOver(AppointmentSlot slot, List<Appointment> sameDay) {
        UUID own = slot.getAppointment() != null ? slot.getAppointment().getId() : null;
        return AppointmentSlotRules.overlapsHeldSlot(sameDay, own, slot.getStartAt(), slot.getEndAt());
    }

    /** QA D1013: refuses a slot whose clinician is already booked over its time, in the desk's words. */
    private void requireClinicianFree(AppointmentSlot slot) {
        Staff staff = slot.getStaff();
        if (staff != null && staff.getId() != null && bookedOver(slot, com.example.hms.service.support.ClinicianBookings
                .toBook(staffRepository, appointmentRepository, staff.getId(), slot.getSlotDate(), null))) {
            // QA D1367 class (round 31): the slot is named, as every other slot refusal is about it.
            throw new com.example.hms.exception.FieldBusinessException("slotId", "appointment.staff.unavailable",
                slot.getStaff().getId(),
                DisplayDates.date(slot.getSlotDate()), DisplayDates.time(slot.getStartAt().toLocalTime()),
                DisplayDates.time(slot.getEndAt().toLocalTime()));
        }
    }

    @Override
    @Transactional
    public AppointmentSlotDTO hold(UUID slotId, int holdMinutes) {
        AppointmentSlot slot = loadScoped(slotId);
        LocalDateTime now = LocalDateTime.now(clock);

        if (!slot.isOfferable(now)) {
            throw new BusinessException(SLOT_UNAVAILABLE);
        }
        if (slot.getStartAt().isBefore(now)) {
            throw new BusinessException(SLOT_IN_PAST);
        }
        // QA D1013: a waitlist offer holds the slot first; never hold a time
        // the clinician is already booked over.
        requireClinicianFree(slot);
        requireNotOnLeave(slot);
        Staff staff = ActivePractitionerGuard.requireAt(slot.getStaff(), slot.getHospital(), FIELD_SLOT);
        // Review of #1739: under the staff row's lock, read fresh, at the slot's hospital, as every booking path is.
        // Without the repository (plain unit tests) the loaded copy above is what is checked.
        if (staffRepository != null) {
            ActivePractitionerGuard.requireUnderLock(staffRepository, staff, slot.getHospital().getId(), FIELD_SLOT);
        }

        int minutes = holdMinutes > 0 ? holdMinutes : 10;
        slot.setStatus(SlotStatus.HELD);
        slot.setHeldUntil(now.plusMinutes(minutes));
        slot.setHeldByUserId(roleValidator.getCurrentUserId());
        return toDto(slotRepository.save(slot));
    }

    @Override
    @Transactional
    public AppointmentSlotDTO release(UUID slotId) {
        AppointmentSlot slot = loadScoped(slotId);
        if (slot.getStatus() == SlotStatus.BOOKED) {
            // Releasing a booked slot would silently strand the appointment
            // pointing at it. Cancelling the appointment is the way back.
            throw new BusinessException("slot.booked.release");
        }
        freeAfterHold(slot);
        return toDto(slotRepository.save(slot));
    }

    @Override
    @Transactional
    public AppointmentSlotDTO block(UUID slotId, String reason) {
        AppointmentSlot slot = loadScoped(slotId);
        if (slot.getStatus() == SlotStatus.BOOKED) {
            throw new BusinessException("slot.booked.block");
        }
        // R113S-N1: the deactivation's reason marks the slots a template may reopen; a hand-closed slot never carries it.
        if (reason != null && (com.example.hms.service.StaffDeactivationEffects.BLOCKED_REASON
                .equalsIgnoreCase(reason.trim())
            || com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON.equalsIgnoreCase(reason.trim()))) {
            throw new FieldBusinessException("reason", "slot.block.reasonReserved");
        }
        clearHold(slot);
        List<java.util.Map<String, String>> changes = com.example.hms.security.audit.AdminAuditDetail.changes();
        com.example.hms.security.audit.AdminAuditDetail.change(changes, "status", slot.getStatus(), SlotStatus.BLOCKED);
        slot.setStatus(SlotStatus.BLOCKED);
        slot.setBlockedReason(reason);
        AppointmentSlot saved = slotRepository.save(slot);
        // QA r111 P3-06: the journal names the slot blocked (its practitioner and time), with its status change.
        com.example.hms.security.audit.WriteAuditDetail.describe(null, saved.getId(), null,
            com.example.hms.security.audit.AdminAuditDetail.of(
                ActivePractitionerGuard.displayName(saved.getStaff()) + " · "
                    + AUDIT_SLOT_TIME.format(saved.getStartAt()), changes));
        return toDto(saved);
    }

    @Override
    @Transactional
    public int reclaimExpiredHolds() {
        List<AppointmentSlot> expired =
            slotRepository.findByStatusAndHeldUntilBefore(SlotStatus.HELD, LocalDateTime.now(clock));
        for (AppointmentSlot slot : expired) {
            freeAfterHold(slot);
            slotRepository.save(slot);
        }
        if (!expired.isEmpty()) {
            log.info("Reclaimed {} expired slot hold(s)", expired.size());
        }
        return expired.size();
    }

    @Override
    @Transactional
    public AppointmentSlotDTO book(UUID slotId, UUID patientId, String reason) {
        AppointmentSlot slot = loadScoped(slotId);
        LocalDateTime now = LocalDateTime.now(clock);
        UUID currentUserId = roleValidator.getCurrentUserId();

        // A live hold placed by the caller is exactly the state booking is
        // meant to complete from, so it counts as available to them alone.
        boolean heldByCaller = slot.getStatus() == SlotStatus.HELD
            && slot.getHeldUntil() != null
            && slot.getHeldUntil().isAfter(now)
            && Objects.equals(slot.getHeldByUserId(), currentUserId);
        if (!slot.isOfferable(now) && !heldByCaller) {
            throw new BusinessException(SLOT_UNAVAILABLE);
        }
        if (slot.getStartAt().isBefore(now)) {
            throw new BusinessException(SLOT_IN_PAST);
        }
        // QA D1013: the same overlap rule as every other booking path, checked
        // again at booking (an accepted waitlist offer books here), since the
        // desk may have booked the clinician while the slot was held.
        requireClinicianFree(slot);
        requireNotOnLeave(slot);

        Patient patient = patientRepository.findById(patientId)
            .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", patientId));
        UUID hospitalId = slot.getHospital().getId();
        if (!patient.isRegisteredInHospital(hospitalId)) {
            throw new BusinessException("slot.patient.notRegistered");
        }
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);

        Staff staff = ActivePractitionerGuard.requireAt(slot.getStaff(), slot.getHospital(), FIELD_SLOT);
        // Review of #1739: under the staff row's lock, read fresh, at the slot's hospital, as every booking path is.
        if (staffRepository != null) {
            ActivePractitionerGuard.requireUnderLock(staffRepository, staff, hospitalId, FIELD_SLOT);
        }
        if (staff.getUser() == null) {
            throw new BusinessException("slot.clinician.noUser");
        }
        // Same contract as AppointmentServiceImpl: the assignment is mandatory,
        // and a missing one is a refusal, not a degraded appointment.
        UserRoleHospitalAssignment assignment = assignmentRepository
            .findActiveStaffAssignment(staff.getUser().getId(), hospitalId)
            .orElseThrow(() -> new BusinessException("slot.clinician.noAssignment"));

        Appointment appointment = appointmentRepository.save(Appointment.builder()
            .patient(patient)
            .staff(staff)
            .assignment(assignment)
            .hospital(slot.getHospital())
            .department(slot.getDepartment())
            .appointmentDate(slot.getSlotDate())
            .startTime(slot.getStartAt().toLocalTime())
            .endTime(slot.getEndAt().toLocalTime())
            .status(AppointmentStatus.SCHEDULED)
            .reason(reason == null || reason.isBlank() ? defaultReason(slot) : reason)
            // QA D1073: a slot or waitlist booking names who made it, as a desk booking does.
            .createdBy(currentUserId != null ? userRepository.findById(currentUserId).orElse(null) : null)
            .build());

        clearHold(slot);
        slot.setStatus(SlotStatus.BOOKED);
        slot.setAppointment(appointment);
        com.example.hms.service.CommittedActivityAudit.booked(bookingAudit, appointment);
        // V312: the booking confirmation SMS (sent by the ledger, after commit).
        if (notificationLedger != null) {
            notificationLedger.confirmBooking(appointment);
        }
        try {
            // Flush inside the try: the version check happens at flush time,
            // and surfacing it here (not at commit, outside this method) is
            // what turns a double-book race into a friendly refusal. The
            // rollback takes the appointment insert with it.
            return toDto(slotRepository.saveAndFlush(slot));
        } catch (OptimisticLockingFailureException e) {
            throw new BusinessException("slot.justTaken");
        }
    }

    @Override
    @Transactional
    public int releaseForAppointment(UUID appointmentId) {
        return slotRepository.findByAppointment_Id(appointmentId)
            .filter(slot -> slot.getStatus() == SlotStatus.BOOKED)
            .map(slot -> {
                slot.setAppointment(null);
                clearHold(slot);
                // A slot whose time has passed must not re-enter circulation:
                // searchOpen would never return it, but OPEN would misstate it.
                boolean passed = slot.getStartAt().isBefore(LocalDateTime.now(clock));
                // Review of #1734: nor one whose practitioner has left, or moved to another hospital: reception
                // reassigning their visit must not put the old slot back on sale.
                boolean practitionerGone = !ActivePractitionerGuard.servesAt(slot.getStaff(), slot.getHospital());
                // Review of #1864: nor one inside the practitioner's approved leave (a visit booked before the
                // approval, then cancelled or moved): closed as the leave's other free slots were.
                boolean onLeave = !passed && !practitionerGone && onApprovedLeave(slot);
                slot.setStatus(passed || practitionerGone || onLeave ? SlotStatus.BLOCKED : SlotStatus.OPEN);
                if (passed) {
                    slot.setBlockedReason("Appointment cancelled after the slot time passed");
                } else if (practitionerGone) {
                    slot.setBlockedReason(com.example.hms.service.StaffDeactivationEffects.BLOCKED_REASON);
                } else if (onLeave) {
                    slot.setBlockedReason(com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON);
                }
                slotRepository.save(slot);
                log.info("Freed slot {} after appointment {} was cancelled or moved",
                    slot.getId(), appointmentId);
                return 1;
            })
            .orElse(0);
    }

    private String defaultReason(AppointmentSlot slot) {
        VisitType visitType = slot.getVisitType();
        return visitType != null && visitType.getName() != null
            ? visitType.getName() : "Booked from slot";
    }

    /* ---------------- helpers ---------------- */

    private void clearHold(AppointmentSlot slot) {
        slot.setHeldUntil(null);
        slot.setHeldByUserId(null);
    }

    private UUID requireHospital() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            // Slot inventory is inherently per-hospital: a super-admin has no
            // rota of their own, so there is nothing sensible to answer.
            throw new BusinessException("slot.hospitalRequired");
        }
        return hospitalId;
    }

    private AppointmentSlot loadScoped(UUID slotId) {
        AppointmentSlot slot = slotRepository.findById(slotId)
            .orElseThrow(() -> new ResourceNotFoundException("slot.notFound", slotId));
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId != null && (slot.getHospital() == null
            || !hospitalId.equals(slot.getHospital().getId()))) {
            throw new ResourceNotFoundException("slot.notFound", slotId);
        }
        return slot;
    }

    private AppointmentSlotDTO toDto(AppointmentSlot slot) {
        VisitType visitType = slot.getVisitType();
        return AppointmentSlotDTO.builder()
            .id(slot.getId())
            .staffId(slot.getStaff() != null ? slot.getStaff().getId() : null)
            .staffName(slot.getStaff() != null ? slot.getStaff().getName() : null)
            .departmentId(slot.getDepartment() != null ? slot.getDepartment().getId() : null)
            .departmentName(slot.getDepartment() != null ? slot.getDepartment().getName() : null)
            .visitTypeId(visitType != null ? visitType.getId() : null)
            .visitTypeName(visitType != null ? visitType.getName() : null)
            .durationMinutes(visitType != null ? visitType.getDurationMinutes() : null)
            .slotDate(slot.getSlotDate())
            .startAt(slot.getStartAt())
            .endAt(slot.getEndAt())
            .status(slot.getStatus())
            .appointmentId(slot.getAppointment() != null ? slot.getAppointment().getId() : null)
            .build();
    }
}
