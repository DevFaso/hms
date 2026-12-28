package com.example.hms.service;

import com.example.hms.enums.StaffLeaveCancellationKind;
import com.example.hms.enums.StaffLeaveStatus;
import com.example.hms.enums.StaffShiftStatus;
import com.example.hms.enums.StaffShiftType;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.StaffSchedulingMapper;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffAvailability;
import com.example.hms.model.StaffLeaveRequest;
import com.example.hms.model.StaffShift;
import com.example.hms.model.User;
import com.example.hms.payload.dto.BulkShiftRequestDTO;
import com.example.hms.payload.dto.BulkShiftResultDTO;
import com.example.hms.payload.dto.BulkShiftSkipDTO;
import com.example.hms.payload.dto.StaffLeaveDecisionDTO;
import com.example.hms.payload.dto.StaffLeaveRequestDTO;
import com.example.hms.payload.dto.StaffLeaveResponseDTO;
import com.example.hms.payload.dto.StaffShiftRequestDTO;
import com.example.hms.payload.dto.StaffShiftResponseDTO;
import com.example.hms.payload.dto.StaffShiftStatusUpdateDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.repository.StaffLeaveRequestRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.StaffShiftRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class StaffSchedulingServiceImpl implements StaffSchedulingService {

    private static final String SHIFT_TIME_RANGE_INVALID_KEY = "schedule.shift.timeRange.invalid";

    private static final String DATE_RANGE_INVALID_KEY = "schedule.dateRange.invalid";
    private static final Set<StaffLeaveStatus> ACTIVE_LEAVE_STATUSES =
        EnumSet.of(StaffLeaveStatus.PENDING, StaffLeaveStatus.APPROVED);

    /** QA D635: the shift types that may end on the next day. */
    private static final Set<StaffShiftType> CROSS_MIDNIGHT_TYPES =
        EnumSet.of(StaffShiftType.EVENING, StaffShiftType.NIGHT, StaffShiftType.ON_CALL, StaffShiftType.FLEX);
    private static final Set<StaffShiftStatus> MUTABLE_SHIFT_STATUSES =
        EnumSet.of(StaffShiftStatus.SCHEDULED);

    private final StaffShiftRepository shiftRepository;
    private final StaffLeaveRequestRepository leaveRepository;
    private final StaffRepository staffRepository;
    private final HospitalRepository hospitalRepository;
    private final DepartmentRepository departmentRepository;
    private final StaffAvailabilityRepository staffAvailabilityRepository;
    private final StaffSchedulingMapper mapper;
    private final RoleValidator roleValidator;
    private final MessageSource messageSource;
    private final UserRepository userRepository;
    /**
     * The rota clock: "today" for the past-date guards and the default listing
     * window, and the {@code statusChangedAt}/{@code reviewedAt} stamps, which
     * only the mapper reads back.
     */
    private final Clock clock;

    /** Closes the free slots inside an approved leave. Setter-injected so constructions keep their arguments. */
    private com.example.hms.service.scheduling.SlotInventoryService slotInventoryService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSlotInventoryService(com.example.hms.service.scheduling.SlotInventoryService slotInventoryService) {
        this.slotInventoryService = slotInventoryService;
    }

    @Override
    @Transactional
    public StaffShiftResponseDTO scheduleShift(StaffShiftRequestDTO dto, Locale locale) {
        Locale effectiveLocale = safeLocale(locale);
        Staff staff = findStaff(dto.staffId(), effectiveLocale);
        Hospital hospital = findHospital(dto.hospitalId(), effectiveLocale);
        Department department = resolveDepartment(dto.departmentId(), staff, hospital, effectiveLocale);

        ensureStaffBelongsToHospital(staff, hospital, effectiveLocale);
        ensureStaffActive(staff, effectiveLocale);
        ensureSchedulerPermissions(staff, hospital.getId(), department, effectiveLocale);
        requireActiveUnderLock(staff, hospital, effectiveLocale);

        validateShiftWindow(dto, staff, effectiveLocale, null);

        User actor = getCurrentUser(effectiveLocale);
        StaffShift saved = persistShift(staff, hospital, department, dto, actor);
        log.info("[schedule] shift created staff={}, date={}, start={}, end={}",
            staff.getId(), dto.shiftDate(), dto.startTime(), dto.endTime());
        return mapper.toShiftDto(saved);
    }

    @Override
    @Transactional
    public BulkShiftResultDTO bulkScheduleShifts(BulkShiftRequestDTO dto, Locale locale) {
        Locale effectiveLocale = safeLocale(locale);

        // ── Resolve & validate shared context ────────────────────────────────
        if (dto.endDate().isBefore(dto.startDate())) {
            throw new BusinessRuleException(message(DATE_RANGE_INVALID_KEY, effectiveLocale));
        }
        if (dto.daysOfWeek() == null || dto.daysOfWeek().isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException("daysOfWeek", "schedule.bulk.daysOfWeek.required");
        }
        if (dto.endTime().equals(dto.startTime())) {
            throw new com.example.hms.exception.FieldBusinessException("endTime", SHIFT_TIME_RANGE_INVALID_KEY);
        }
        ensureCrossMidnightAllowed(dto.shiftType(), dto.startTime(), dto.endTime());

        Staff staff = findStaff(dto.staffId(), effectiveLocale);
        Hospital hospital = findHospital(dto.hospitalId(), effectiveLocale);
        Department department = resolveDepartment(dto.departmentId(), staff, hospital, effectiveLocale);

        ensureStaffBelongsToHospital(staff, hospital, effectiveLocale);
        ensureStaffActive(staff, effectiveLocale);
        ensureSchedulerPermissions(staff, hospital.getId(), department, effectiveLocale);
        // Once for the whole run, before any date: never a skipped date that reads as a conflict.
        requireActiveUnderLock(staff, hospital, effectiveLocale);

        User actor = getCurrentUser(effectiveLocale);
        Set<DayOfWeek> targetDays = dto.daysOfWeek();

        List<StaffShiftResponseDTO> scheduled = new ArrayList<>();
        List<BulkShiftSkipDTO> skipped = new ArrayList<>();

        BulkContext ctx = new BulkContext(staff, hospital, department, actor, effectiveLocale, dto);

        // ── Iterate each date in the range ───────────────────────────────────
        for (LocalDate current = dto.startDate(); !current.isAfter(dto.endDate()); current = current.plusDays(1)) {
            processBulkDate(current, targetDays, ctx, scheduled, skipped);
        }

        log.info("[bulk-schedule] done staff={} scheduled={} skipped={}",
            staff.getId(), scheduled.size(), skipped.size());
        return new BulkShiftResultDTO(scheduled, skipped, scheduled.size(), skipped.size());
    }

    /** Bundles immutable context shared across every date in a bulk operation. */
    private record BulkContext(Staff staff, Hospital hospital, Department department,
                               User actor, Locale locale, BulkShiftRequestDTO dto) { }

    /**
     * Attempt to schedule a single date as part of a bulk operation.
     * Mutates {@code scheduled} or {@code skipped} in place.
     */
    private void processBulkDate(LocalDate date,
                                  Set<DayOfWeek> targetDays,
                                  BulkContext ctx,
                                  List<StaffShiftResponseDTO> scheduled,
                                  List<BulkShiftSkipDTO> skipped) {
        if (!targetDays.contains(date.getDayOfWeek())) {
            return; // Not a target day — silently skip
        }

        BulkShiftRequestDTO dto = ctx.dto();
        StaffShiftRequestDTO perDayDto = new StaffShiftRequestDTO(
            dto.staffId(), dto.hospitalId(), dto.departmentId(),
            date, dto.startTime(), dto.endTime(), dto.shiftType(), dto.notes()
        );

        try {
            validateShiftWindow(perDayDto, ctx.staff(), ctx.locale(), null);
        } catch (BusinessRuleException | IllegalStateException ex) {
            if (Boolean.TRUE.equals(dto.skipConflicts())) {
                skipped.add(new BulkShiftSkipDTO(date, ex.getMessage()));
                log.debug("[bulk-schedule] skipped date={} reason={}", date, ex.getMessage());
                return;
            }
            throw ex;
        }

        StaffShift saved = persistShift(ctx.staff(), ctx.hospital(), ctx.department(), perDayDto, ctx.actor());
        scheduled.add(mapper.toShiftDto(saved));
        log.info("[bulk-schedule] shift created staff={} date={} start={} end={}",
            ctx.staff().getId(), date, dto.startTime(), dto.endTime());
    }

    /**
     * Persists a new {@link StaffShift} entity without any validation — validation
     * must be done by the caller ({@link #validateShiftWindow}) before invoking this.
     */
    private StaffShift persistShift(Staff staff,
                                    Hospital hospital,
                                    Department department,
                                    StaffShiftRequestDTO dto,
                                    User actor) {
        StaffShift shift = StaffShift.builder()
            .staff(staff)
            .hospital(hospital)
            .department(department)
            .shiftDate(dto.shiftDate())
            .startTime(dto.startTime())
            .endTime(dto.endTime())
            .shiftType(dto.shiftType())
            .status(StaffShiftStatus.SCHEDULED)
            .notes(dto.notes())
            .scheduledBy(actor)
            .lastModifiedBy(actor)
            .statusChangedAt(LocalDateTime.now(clock))
            .build();
        StaffShift saved = shiftRepository.save(shift);
        reconcileDayRecord(staff.getId(), hospital.getId(), dto.shiftDate());
        return saved;
    }

    /**
     * Review of #1872 (Rex): a cancelled shift recorded as worked without being put back first. Its day lost the
     * hours written for it when it was cancelled, and only the way back to SCHEDULED writes them again: the shift
     * counted on a day with no record. The day gets them here too, unless its hospital entered it meanwhile (or
     * the record has moved to another hospital: that day is no longer planned for it).
     */
    private void writeDayOfAShiftNoLongerCancelled(StaffShift shift, StaffShiftStatus newStatus, Locale locale) {
        if (shift.getStatus() == StaffShiftStatus.CANCELLED && newStatus == StaffShiftStatus.COMPLETED
            && staffRepository.belongsToHospitalNow(shift.getStaff().getId(), shift.getHospital().getId())
            && !staffAvailabilityRepository.existsByStaff_IdAndHospital_IdAndDate(shift.getStaff().getId(),
                shift.getHospital().getId(), shift.getShiftDate())) {
            provisionAvailabilityForShift(windowOf(shift), shift.getStaff(), locale);
        }
    }

    /**
     * The day record the rota wrote follows the shifts left on that day: its hours, or gone with the last one. A
     * day the hospital entered itself is never touched. Called by every write that ends or changes a shift.
     */
    private void reconcileDayRecord(UUID staffId, UUID hospitalId, LocalDate date) {
        com.example.hms.service.support.ShiftDayRecord.reconcile(shiftRepository, staffAvailabilityRepository,
            staffId, hospitalId, date);
    }

    @Override
    @Transactional
    public StaffShiftResponseDTO updateShift(UUID shiftId, StaffShiftRequestDTO dto, Locale locale) {
        Locale effectiveLocale = safeLocale(locale);
        List<UUID> locked = lockStaffBeforeShiftWrite(shiftId, dto.staffId(), effectiveLocale);
        StaffShift existing = loadShift(shiftId, effectiveLocale);
        requireOwnerLocked(existing, locked, effectiveLocale);
        // QA D602: the owner of the shift decides who may edit it, not the body.
        // A hospital B admin naming B in the body moved a hospital A shift into B.
        ensureSchedulerPermissions(existing.getStaff(), existing.getHospital().getId(),
            existing.getDepartment(), effectiveLocale);
        if (!Objects.equals(dto.hospitalId(), existing.getHospital().getId())) {
            throw new BusinessRuleException(message("schedule.shift.hospital.immutable", effectiveLocale));
        }
        ensureShiftMutable(existing, effectiveLocale);

        Staff staff = findStaff(dto.staffId(), effectiveLocale);
        Hospital hospital = findHospital(dto.hospitalId(), effectiveLocale);
        Department department = resolveDepartment(dto.departmentId(), staff, hospital, effectiveLocale);

        ensureStaffBelongsToHospital(staff, hospital, effectiveLocale);
        ensureStaffActive(staff, effectiveLocale);
        ensureSchedulerPermissions(staff, hospital.getId(), department, effectiveLocale);
        requireActiveUnderLock(staff, hospital, effectiveLocale);

        validateShiftWindow(dto, staff, effectiveLocale, existing.getId());

        // The day the shift leaves (another date, or another person) is brought in line too.
        UUID staffBefore = existing.getStaff().getId();
        LocalDate dateBefore = existing.getShiftDate();

        existing.setStaff(staff);
        existing.setHospital(hospital);
        existing.setDepartment(department);
        existing.setShiftDate(dto.shiftDate());
        existing.setStartTime(dto.startTime());
        existing.setEndTime(dto.endTime());
        existing.setShiftType(dto.shiftType());
        existing.setNotes(dto.notes());
        existing.setLastModifiedBy(getCurrentUser(effectiveLocale));
        existing.setStatusChangedAt(LocalDateTime.now(clock));

        StaffShift saved = shiftRepository.save(existing);
        reconcileDayRecord(staffBefore, hospital.getId(), dateBefore);
        reconcileDayRecord(staff.getId(), hospital.getId(), dto.shiftDate());
        log.info("[schedule] shift updated id={} staff={} date={}", shiftId, staff.getId(), dto.shiftDate());
        return mapper.toShiftDto(saved);
    }

    @Override
    @Transactional
    public StaffShiftResponseDTO updateShiftStatus(UUID shiftId, StaffShiftStatusUpdateDTO dto, Locale locale) {
        Locale effectiveLocale = safeLocale(locale);
        List<UUID> locked = lockStaffBeforeShiftWrite(shiftId, null, effectiveLocale);
        StaffShift shift = loadShift(shiftId, effectiveLocale);
        requireOwnerLocked(shift, locked, effectiveLocale);
        ensureSchedulerPermissions(shift.getStaff(), shift.getHospital().getId(), shift.getDepartment(), effectiveLocale);

        StaffShiftStatus newStatus = dto.status();
        if (newStatus == null) {
            throw new com.example.hms.exception.FieldBusinessException("status", "schedule.shift.status.required");
        }
        if (shift.getStatus() == newStatus) {
            return mapper.toShiftDto(shift);
        }
        if (newStatus == StaffShiftStatus.CANCELLED && (dto.cancellationReason() == null || dto.cancellationReason().isBlank())) {
            throw new com.example.hms.exception.FieldBusinessException("cancellationReason", "schedule.shift.cancellation.reason.required");
        }
        if (newStatus == StaffShiftStatus.SCHEDULED) {
            // Review of #1739 (Rex): back on the rota only for someone who is active now. A shift a deactivation
            // cancelled is not put back for them; COMPLETED and CANCELLED still record what happened.
            // And still working at the shift's hospital: a move elsewhere cancelled the old hospital's shifts; they
            // do not come back there. Both are read from the database under the staff lock.
            requireActiveUnderLock(shift.getStaff(), shift.getHospital(), effectiveLocale);
            // Review of #1739 (Rex): and through the same window checks as a new shift (not in the past, no overlap
            // with another live shift, within availability, not on leave), the shift itself excluded. A shift a
            // deactivation cancelled may have been replaced since; restoring it never leaves two on the same hours.
            validateShiftWindow(windowOf(shift), shift.getStaff(), effectiveLocale, shift.getId());
        }

        writeDayOfAShiftNoLongerCancelled(shift, newStatus, effectiveLocale);

        shift.setStatus(newStatus);
        shift.setCancellationReason(newStatus == StaffShiftStatus.CANCELLED ? dto.cancellationReason() : null);
        shift.setLastModifiedBy(getCurrentUser(effectiveLocale));
        shift.setStatusChangedAt(LocalDateTime.now(clock));

        StaffShift saved = shiftRepository.save(shift);
        reconcileDayRecord(shift.getStaff().getId(), shift.getHospital().getId(), shift.getShiftDate());
        log.info("[schedule] shift status change id={} status={}", shiftId, newStatus);
        return mapper.toShiftDto(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public List<StaffShiftResponseDTO> findShifts(UUID hospitalId,
                                                  UUID departmentId,
                                                  UUID staffId,
                                                  LocalDate startDate,
                                                  LocalDate endDate,
                                                  Locale locale) {
        Locale effectiveLocale = safeLocale(locale);
        DateRange range = resolveDateRange(startDate, endDate, effectiveLocale);

        // Extend the query window one day back so that cross-midnight shifts whose
        // shiftDate = (rangeStart - 1 day) but whose shiftEndDate falls inside the
        // requested range are included in the results.
        LocalDate queryStart = range.start().minusDays(1);
        LocalDate queryEnd   = range.end();

        List<StaffShift> shifts;
        if (staffId != null) {
            UUID reader = roleValidator.getCurrentUserId();
            shifts = shiftRepository.findByStaff_IdAndShiftDateBetweenOrderByShiftDateAscStartTimeAsc(
                    staffId, queryStart, queryEnd).stream()
                .filter(shift -> readableOnAPersonsPlanning(reader, shift.getStaff(), shift.getHospital()))
                .toList();
        } else if (departmentId != null) {
            shifts = shiftRepository.findByDepartment_IdAndShiftDateBetweenOrderByShiftDateAscStartTimeAsc(
                    departmentId, queryStart, queryEnd).stream()
                .filter(shift -> hospitalInScope(shift.getHospital()))
                .toList();
        } else if (hospitalId != null) {
            shifts = shiftRepository.findByHospital_IdAndShiftDateBetweenOrderByShiftDateAscStartTimeAsc(
                hospitalId, queryStart, queryEnd);
        } else if (roleValidator.isSuperAdminFromAuth()
                && ActingScopeResolver.currentScope() instanceof ActingScope.Global) {
            shifts = shiftRepository.findByShiftDateBetweenOrderByShiftDateAscStartTimeAsc(
                queryStart, queryEnd);
        } else {
            shifts = shiftRepository.findByHospital_IdAndShiftDateBetweenOrderByShiftDateAscStartTimeAsc(
                requireCurrentHospitalId(effectiveLocale), queryStart, queryEnd);
        }

        // Filter out the extra day-before shifts that are NOT cross-midnight (they
        // have shiftDate = queryStart but shiftEndDate = shiftDate, i.e. same-day,
        // so they fall outside the originally requested range).
        return shifts.stream()
            .map(mapper::toShiftDto)
            .filter(s -> !s.shiftDate().isBefore(range.start())    // normal same-day shifts
                || s.shiftEndDate().compareTo(range.start()) >= 0) // cross-midnight from prior day
            .toList();
    }

    @Override
    @Transactional
    public StaffLeaveResponseDTO requestLeave(StaffLeaveRequestDTO dto, Locale locale) {
        Locale effectiveLocale = safeLocale(locale);
        Staff staff = findStaff(dto.staffId(), effectiveLocale);
        Hospital hospital = findHospital(dto.hospitalId(), effectiveLocale);
        Department department = resolveDepartment(dto.departmentId(), staff, hospital, effectiveLocale);

        ensureStaffBelongsToHospital(staff, hospital, effectiveLocale);
        ensureLeaveRequestPermissions(staff, hospital.getId(), department, effectiveLocale);
        validateLeaveWindow(dto, staff, effectiveLocale, null);

        User actor = getCurrentUser(effectiveLocale);
        StaffLeaveRequest leave = StaffLeaveRequest.builder()
            .staff(staff)
            .hospital(hospital)
            .department(department)
            .leaveType(dto.leaveType())
            .status(StaffLeaveStatus.PENDING)
            .startDate(dto.startDate())
            .endDate(dto.endDate())
            .startTime(dto.startTime())
            .endTime(dto.endTime())
            .requiresCoverage(dto.requiresCoverage())
            .reason(dto.reason())
            .requestedBy(actor)
            .build();

        StaffLeaveRequest saved = leaveRepository.save(leave);
        log.info("[leave] request created id={} staff={} start={} end={}",
            saved.getId(), staff.getId(), dto.startDate(), dto.endDate());
        return leaveReader().read(saved);
    }

    @Override
    @Transactional
    public StaffLeaveResponseDTO decideLeave(UUID leaveId, StaffLeaveDecisionDTO dto, Locale locale) {
        Locale effectiveLocale = safeLocale(locale);
        StaffLeaveRequest leave = loadLeaveForWrite(leaveId, effectiveLocale);
        ensureLeaveDecisionPermissions(leave, effectiveLocale);

        if (leave.getStatus() != StaffLeaveStatus.PENDING) {
            throw new BusinessRuleException(message("schedule.leave.notPending", effectiveLocale));
        }
        StaffLeaveStatus newStatus = dto.status();
        if (newStatus == null) {
            throw new com.example.hms.exception.FieldBusinessException("status", "schedule.leave.status.required");
        }
        if (newStatus == StaffLeaveStatus.CANCELLED) {
            throw new BusinessRuleException(message("schedule.leave.status.invalid", effectiveLocale));
        }
        leave.setStatus(newStatus);
        leave.setManagerNote(dto.managerNote());
        leave.setReviewedBy(getCurrentUser(effectiveLocale));
        leave.setReviewedAt(LocalDateTime.now(clock));

        if (newStatus == StaffLeaveStatus.APPROVED) {
            cancelOverlappingShiftsForLeave(leave, effectiveLocale);
        }

        StaffLeaveRequest saved = leaveRepository.save(leave);
        if (newStatus == StaffLeaveStatus.APPROVED && slotInventoryService != null) {
            // The free slots already published inside the leave are no longer on sale (the query that reads the
            // leave flushes this approval first).
            leaveRepository.flush();
            slotInventoryService.closeForApprovedLeave(saved.getStaff().getId(), saved.getHospital().getId());
        }
        log.info("[leave] decision leaveId={} status={}", leaveId, newStatus);
        return leaveReader().read(saved);
    }

    @Override
    @Transactional
    public StaffLeaveResponseDTO cancelLeave(UUID leaveId, StaffLeaveStatus expectedStatus,
                                             StaffLeaveCancellationKind expectedKind, Locale locale) {
        Locale effectiveLocale = safeLocale(locale);
        StaffLeaveRequest leave = loadLeaveForWrite(leaveId, effectiveLocale);
        ensureLeaveCancellationPermissions(leave, effectiveLocale);
        // Review of #1870: the caller confirmed cancelling a request in the state they were shown. One decided
        // meanwhile is another act (an approved leave has cancelled shifts and closed slots): refused, to be re-read.
        if (expectedStatus != null && leave.getStatus() != expectedStatus) {
            throw new BusinessRuleException(message("schedule.leave.changed", effectiveLocale));
        }

        if (leave.getStatus() != StaffLeaveStatus.PENDING && leave.getStatus() != StaffLeaveStatus.APPROVED) {
            throw new BusinessRuleException(message("schedule.leave.cancel.onlyPending", effectiveLocale));
        }
        // QA r81 D4179: an approved leave can be withdrawn too. One not started yet
        // (or starting today) is cancelled; one under way ends yesterday, so the person
        // counts as present again from today (critical results stop going to the cover).
        LocalDate today = LocalDate.now(clock);
        if (leave.getStatus() == StaffLeaveStatus.APPROVED && leave.getEndDate() != null
                && leave.getEndDate().isBefore(today)) {
            throw new BusinessRuleException(message("schedule.leave.cancel.ended", effectiveLocale));
        }
        StaffLeaveCancellationKind kind = StaffLeaveCancellationKind.on(
            leave.getStatus(), leave.getStartDate(), leave.getEndDate(), today);
        // Review of #1870: the act is the one the server's date gives, and the one the caller confirmed. Ending a
        // leave early and cancelling it whole are not the same act (a cancelled leave's shifts do not come back):
        // when the day turned since the leave was shown, or the caller's PC has another date, it is refused and
        // read again. The row is locked, so the kind compared is the kind applied.
        if (expectedKind != null && expectedKind != kind) {
            throw new BusinessRuleException(message("schedule.leave.cancel.kindChanged", effectiveLocale));
        }
        boolean endEarly = kind == StaffLeaveCancellationKind.END_EARLY;
        if (endEarly) {
            leave.setEndDate(today.minusDays(1));
        } else {
            leave.setStatus(StaffLeaveStatus.CANCELLED);
            leave.setReviewedBy(getCurrentUser(effectiveLocale));
            leave.setReviewedAt(LocalDateTime.now(clock));
        }
        StaffLeaveRequest saved = leaveRepository.save(leave);
        log.info("[leave] {} leaveId={}", endEarly ? "ended early" : "cancelled", leaveId);
        return leaveReader().read(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public List<StaffLeaveResponseDTO> findLeaves(UUID hospitalId,
                                                  UUID departmentId,
                                                  UUID staffId,
                                                  LocalDate startDate,
                                                  LocalDate endDate,
                                                  Locale locale) {
        Locale effectiveLocale = safeLocale(locale);
        DateRange range = resolveLeaveRange(startDate, endDate, effectiveLocale);
        List<StaffLeaveRequest> leaves;
        if (staffId != null) {
            UUID person = roleValidator.getCurrentUserId();
            leaves = leaveRepository.findTouchingOfStaff(
                    staffId, range.start(), range.end()).stream()
                .filter(leave -> readableOnAPersonsPlanning(person, leave.getStaff(), leave.getHospital()))
                .toList();
        } else if (departmentId != null) {
            leaves = leaveRepository.findTouchingInDepartment(
                    departmentId, range.start(), range.end()).stream()
                .filter(leave -> hospitalInScope(leave.getHospital()))
                .toList();
        } else if (hospitalId != null) {
            leaves = leaveRepository.findTouchingAtHospital(
                hospitalId, range.start(), range.end());
        } else if (roleValidator.isSuperAdminFromAuth()
                && ActingScopeResolver.currentScope() instanceof ActingScope.Global) {
            leaves = leaveRepository.findTouchingAnywhere(
                range.start(), range.end());
        } else {
            leaves = leaveRepository.findTouchingAtHospital(
                requireCurrentHospitalId(effectiveLocale), range.start(), range.end());
        }
        LeaveReader reader = leaveReader();
        return leaves.stream().map(reader::read).toList();
    }

    /** The caller, as a reader of leave requests: asked once per request, however many leaves are listed. */
    private LeaveReader leaveReader() {
        UUID userId = roleValidator.getCurrentUserId();
        Staff actorStaff = userId == null ? null
            : com.example.hms.service.support.StaffRecords.acting(staffRepository, userId).orElse(null);
        org.springframework.security.core.Authentication authentication =
            org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return new LeaveReader(userId, actorStaff, new java.util.HashMap<>(),
            holdsOwnRole(authentication, LEAVE_DECISION_ROLES), holdsOwnRole(authentication, LEAVE_CANCELLATION_ROLES));
    }

    /** The answer of the endpoints' own gate ({@code ClinicalActor.actsWithOwnRole}), with no refusal recorded. */
    private static boolean holdsOwnRole(org.springframework.security.core.Authentication authentication,
                                        List<String> roles) {
        return com.example.hms.security.ClinicalActor.holdsOwnRoleQuietly(authentication, roles.toArray(String[]::new));
    }

    @Override
    public boolean canRequestLeave() {
        return roleValidator.getCurrentUserId() != null && holdsOwnRole(
            org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication(),
            LEAVE_REQUEST_ROLES);
    }

    /**
     * Finding SCH1 (owner's policy of 2026-12-10): who reads WHY a colleague is away (the leave type,
     * the reason, the manager's note). The person on leave and whoever filed the request; an administrator of the
     * leave's hospital (who keeps the personnel file) and the verified super-admin; and the head of the department
     * who approves or refuses this very request (the callers {@link #ensureLeaveDecisionPermissions} accepts: nobody
     * decides a request blind). Everyone else with planning access reads « Absence ».
     *
     * <p>The same reader says which actions the portal may offer on a request: {@link #canDecide} and
     * {@link #canCancel} repeat what {@link #decideLeave} and {@link #cancelLeave} check (the endpoint's role
     * gate, the hospital the request acts at, who the caller is to the request, and its state), so a button
     * shown is a write accepted.
     */
    private final class LeaveReader {
        private final UUID userId;
        private final Staff staff;
        private final Map<UUID, Boolean> administers;
        private final boolean holdsADecisionRole;
        private final boolean holdsACancellationRole;

        private LeaveReader(UUID userId, Staff staff, Map<UUID, Boolean> administers, boolean holdsADecisionRole,
                            boolean holdsACancellationRole) {
            this.userId = userId;
            this.staff = staff;
            this.administers = administers;
            this.holdsADecisionRole = holdsADecisionRole;
            this.holdsACancellationRole = holdsACancellationRole;
        }

        StaffLeaveResponseDTO read(StaffLeaveRequest leave) {
            return mapper.toLeaveDto(leave, knowsWhy(leave), canDecide(leave), canCancel(leave),
                StaffLeaveCancellationKind.on(leave.getStatus(), leave.getStartDate(), leave.getEndDate(),
                    LocalDate.now(clock)));
        }

        /** {@link #decideLeave} would accept this caller's approval or refusal now. */
        boolean canDecide(StaffLeaveRequest leave) {
            return holdsADecisionRole && userId != null && leave != null
                && leave.getStatus() == StaffLeaveStatus.PENDING
                && hospitalInScope(leave.getHospital()) && plans(leave);
        }

        /** {@link #cancelLeave} would accept this caller's cancellation now. */
        boolean canCancel(StaffLeaveRequest leave) {
            if (!holdsACancellationRole || userId == null || leave == null || !hospitalInScope(leave.getHospital())) {
                return false;
            }
            boolean open = leave.getStatus() == StaffLeaveStatus.PENDING
                || (leave.getStatus() == StaffLeaveStatus.APPROVED
                    && (leave.getEndDate() == null || !leave.getEndDate().isBefore(LocalDate.now(clock))));
            return open && (filed(leave) || plans(leave));
        }

        /** The caller filed this request (by account). */
        private boolean filed(StaffLeaveRequest leave) {
            return leave.getRequestedBy() != null && userId.equals(leave.getRequestedBy().getId());
        }

        /** The callers {@link #ensureSchedulerPermissions} accepts for this request. */
        private boolean plans(StaffLeaveRequest leave) {
            UUID hospitalId = leave.getHospital() != null ? leave.getHospital().getId() : null;
            if (administers.computeIfAbsent(hospitalId, id -> isSchedulingAdministrator(userId, id))) {
                return true;
            }
            Staff onLeave = leave.getStaff();
            return staff != null
                && (isDepartmentHeadOf(staff, leave.getDepartment())
                    || (onLeave != null && headsTargetStaffDepartment(staff, onLeave)));
        }

        boolean knowsWhy(StaffLeaveRequest leave) {
            if (userId == null || leave == null) {
                return false;
            }
            Staff onLeave = leave.getStaff();
            if (onLeave != null && onLeave.getUser() != null && userId.equals(onLeave.getUser().getId())) {
                return true;
            }
            if (filed(leave)) {
                return true;
            }
            // A verified super-admin, or an administrator of the leave's hospital: the scheduling
            // administrators, asked once per hospital (a null hospital asks the super-admin question only);
            // or the head of the department who decides it.
            return plans(leave);
        }
    }

    /**
     * QA D602: a shift is loaded by id AND the acting hospital. A row of another
     * hospital is a 404, exactly like a missing one, so its existence is not
     * confirmed. Global view (verified super-admin) reaches every hospital.
     */
    /**
     * Review of #1739 (Rex): a shift write takes the staff row lock a deactivation takes (and a second one, for a
     * shift moved to someone else), in the deactivation's order (by id), BEFORE it reads the shift. The shift, its
     * status and the staff member's activity are then read as they are under the lock: a deactivation that
     * cancelled the shift meanwhile is seen and the edit refused, never undone by saving a copy read before it.
     */
    /**
     * Review of #1739 (Rex): whether the staff member is active for new work, asked under the staff row lock a
     * deactivation takes, from the database as it is now (never the copy loaded before the lock). A deactivation
     * that committed while this write waited is seen here, and the shift is not saved for them.
     */
    private void requireActiveUnderLock(Staff staff, Hospital hospital, Locale locale) {
        staffRepository.findLockedById(staff.getId());
        if (!staffRepository.isActivePractitionerNow(staff.getId())) {
            throw new BusinessRuleException(message("schedule.staff.inactive", locale));
        }
        // Review of #1739 (Rex): and still this hospital's, under the same lock. A move to another hospital keeps the
        // staff row active and cancels the old hospital's shifts; a write that waited is not let in after it. The
        // check made before the lock read a copy that may be older than the move.
        if (!staffRepository.belongsToHospitalNow(staff.getId(), hospital.getId())) {
            throw new BusinessRuleException(message("schedule.staff.hospital.mismatch", locale));
        }
    }

    /**
     * Review of #1739 (tenancy): the hospital is checked before any staff row is locked. Acting at one hospital, a
     * shift of another hospital is not found and a staff member of another hospital is not found, so neither row is
     * locked for a request that is then refused; only a global view reads a shift of any hospital.
     */
    private List<UUID> lockStaffBeforeShiftWrite(UUID shiftId, UUID newStaffId, Locale locale) {
        boolean global = ActingScopeResolver.currentScope() instanceof ActingScope.Global;
        UUID actingHospitalId = ActingScopeResolver.pinnedHospitalIdOrNull();
        java.util.Optional<UUID> ownerHere = global ? shiftRepository.findStaffIdById(shiftId)
            : actingHospitalId == null ? java.util.Optional.empty()
            : shiftRepository.findStaffIdByIdAndHospitalId(shiftId, actingHospitalId);
        UUID owner = ownerHere
            .orElseThrow(() -> ResourceNotFoundException.inLocale(locale, "schedule.shift.notFound"));
        if (newStaffId != null && !global && !staffRepository.belongsToHospitalNow(newStaffId, actingHospitalId)) {
            throw ResourceNotFoundException.inLocale(locale, "schedule.staff.notFound");
        }
        List<UUID> locked = java.util.stream.Stream.of(owner, newStaffId)
            .filter(Objects::nonNull)
            .distinct()
            .sorted(java.util.Comparator.comparing(UUID::toString))
            .toList();
        locked.forEach(staffRepository::findLockedById);
        return locked;
    }

    /**
     * Review of #1739 (Rex): the owner was read before the lock. An edit that moved the shift to someone else while
     * this write waited leaves it under a staff row this write does not hold, racing that person's deactivation. The
     * shift, read after the lock, must still belong to a locked row; otherwise nothing is written.
     */
    private void requireOwnerLocked(StaffShift shift, List<UUID> locked, Locale locale) {
        if (shift.getStaff() == null || !locked.contains(shift.getStaff().getId())) {
            throw new BusinessRuleException(message("schedule.shift.changedMeanwhile", locale));
        }
    }

    private StaffShift loadShift(UUID id, Locale locale) {
        return shiftRepository.findDetailedById(id)
            .filter(shift -> hospitalInScope(shift.getHospital()))
            .orElseThrow(() -> ResourceNotFoundException.inLocale(locale, "schedule.shift.notFound"));
    }

    /**
     * Review of #1870: the request, its row locked first. A decision and a cancellation made at once are taken one
     * after the other, and the second reads the state the first left (its own check then refuses it).
     */
    private StaffLeaveRequest loadLeaveForWrite(UUID id, Locale locale) {
        leaveRepository.findLockedById(id);
        return loadLeave(id, locale);
    }

    private StaffLeaveRequest loadLeave(UUID id, Locale locale) {
        return leaveRepository.findDetailedById(id)
            .filter(leave -> hospitalInScope(leave.getHospital()))
            .orElseThrow(() -> ResourceNotFoundException.inLocale(locale, "schedule.leave.notFound"));
    }

    /**
     * Follow-up to #1752, and its review: one person's shifts and leaves carry notes that are each hospital's own.
     * Everyone reads their own at every hospital; someone else's are read at the acting hospital, or, for a caller
     * of several hospitals who selected none, at those where they work.
     */
    private static boolean readableOnAPersonsPlanning(UUID readerUserId, Staff person, Hospital owner) {
        if (readerUserId != null && person != null && person.getUser() != null
            && readerUserId.equals(person.getUser().getId())) {
            return true;
        }
        if (ActingScopeResolver.currentScope() instanceof ActingScope.Refused(ActingScope.Reason reason)
            && reason == ActingScope.Reason.AMBIGUOUS) {
            return owner != null && ActingScopeResolver.workingHospitalIds(
                com.example.hms.security.context.HospitalContextHolder.getContextOrEmpty()).contains(owner.getId());
        }
        return hospitalInScope(owner);
    }

    private static boolean hospitalInScope(Hospital owner) {
        ActingScope scope = ActingScopeResolver.currentScope();
        if (scope instanceof ActingScope.Global) {
            return true;
        }
        return scope instanceof ActingScope.Pinned pinned
            && owner != null && pinned.hospitalId().equals(owner.getId());
    }

    private void ensureShiftMutable(StaffShift shift, Locale locale) {
        if (!MUTABLE_SHIFT_STATUSES.contains(shift.getStatus())) {
            throw new BusinessRuleException(message("schedule.shift.notEditable", locale));
        }
    }

    private void ensureSchedulerPermissions(Staff targetStaff,
                                            UUID hospitalId,
                                            Department department,
                                            Locale locale) {
        UUID currentUserId = requireCurrentUserId(locale);
        if (isSchedulingAdministrator(currentUserId, hospitalId)) {
            return;
        }
        Optional<Staff> actorStaffOpt = com.example.hms.service.support.StaffRecords.acting(staffRepository, currentUserId);
        if (actorStaffOpt.isPresent()) {
            Staff actorStaff = actorStaffOpt.get();
            if (isDepartmentHeadOf(actorStaff, department) || headsTargetStaffDepartment(actorStaff, targetStaff)) {
                return;
            }
        }
        // QA D541: a permission refusal is a 403, as on every other cross-hospital write,
        // not a 400 that reads like a validation error.
        throw new com.example.hms.exception.ClientSafeAccessDeniedException(message("schedule.staff.permissionDenied", locale));
    }

    /** A verified super-admin, or a hospital administrator of the hospital (when one is known). */
    private boolean isSchedulingAdministrator(UUID userId, UUID hospitalId) {
        return roleValidator.isSuperAdminFromAuth()
            || (hospitalId != null && roleValidator.isHospitalAdmin(userId, hospitalId));
    }

    /**
     * QA D878: whether the caller may plan other people's shifts at all, so the
     * portal offers bulk planning only to someone whose writes
     * {@link #ensureSchedulerPermissions} accepts: an administrator of the
     * acting hospital, or the head of a department (who plans that department).
     */
    @Override
    @Transactional(readOnly = true)
    public boolean canManageSchedules() {
        UUID userId = roleValidator.getCurrentUserId();
        if (userId == null) {
            return false;
        }
        if (isSchedulingAdministrator(userId, com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOrNull())) {
            return true;
        }
        // The same actor row the write check reads.
        return com.example.hms.service.support.StaffRecords.acting(staffRepository, userId)
            .map(actor -> departmentRepository.existsByHeadOfDepartmentId(actor.getId()))
            .orElse(false);
    }

    private void ensureLeaveRequestPermissions(Staff staff,
                                               UUID hospitalId,
                                               Department department,
                                               Locale locale) {
        UUID currentUserId = requireCurrentUserId(locale);
        if (staff.getUser() != null && Objects.equals(staff.getUser().getId(), currentUserId)) {
            return;
        }
        ensureSchedulerPermissions(staff, hospitalId, department, locale);
    }

    private void ensureLeaveDecisionPermissions(StaffLeaveRequest leave, Locale locale) {
        ensureSchedulerPermissions(leave.getStaff(), leave.getHospital().getId(), leave.getDepartment(), locale);
    }

    private void ensureLeaveCancellationPermissions(StaffLeaveRequest leave, Locale locale) {
        UUID currentUserId = requireCurrentUserId(locale);
        if (leave.getRequestedBy() != null && Objects.equals(leave.getRequestedBy().getId(), currentUserId)) {
            return;
        }
        ensureLeaveDecisionPermissions(leave, locale);
    }

    /** A shift as stored, in the shape the window checks read. */
    private static StaffShiftRequestDTO windowOf(StaffShift shift) {
        return new StaffShiftRequestDTO(shift.getStaff().getId(), shift.getHospital().getId(),
            shift.getDepartment() != null ? shift.getDepartment().getId() : null, shift.getShiftDate(),
            shift.getStartTime(), shift.getEndTime(), shift.getShiftType(), shift.getNotes());
    }

    private void validateShiftWindow(StaffShiftRequestDTO dto,
                                     Staff staff,
                                     Locale locale,
                                     UUID excludeShiftId) {
        if (dto.shiftDate().isBefore(LocalDate.now(clock))) {
            throw new BusinessRuleException(message("schedule.shift.pastDate", locale));
        }
        // Allow cross-midnight shifts where endTime < startTime (e.g. NIGHT: 16:30 → 01:30 next day)
        if (dto.endTime().equals(dto.startTime())) {
            throw new com.example.hms.exception.FieldBusinessException("endTime", SHIFT_TIME_RANGE_INVALID_KEY);
        }
        ensureCrossMidnightAllowed(dto.shiftType(), dto.startTime(), dto.endTime());
        // QA D282: two concurrent submits both passed the check below and both
        // saved. Serialise on the staff row first; the lock lasts to commit.
        staffRepository.findLockedById(staff.getId());
        if (shiftRepository.existsOverlappingShift(staff.getId(), dto.shiftDate(), dto.startTime(), dto.endTime(), excludeShiftId)) {
            throw new BusinessRuleException(message("schedule.shift.overlap", locale));
        }
        boolean dayNotEntered = ensureAvailabilityCoversShift(dto, staff, locale);
        ensureNoLeaveConflict(dto, staff, locale);
        // Review of #1869 (Rex): the day's hours are written for the shift only once every check has passed. Written
        // before them, a bulk date refused afterwards (a day off the next morning, a leave) and skipped kept working
        // hours with no shift, which then narrowed bookings and stood in the way of the hospital's own entry.
        if (dayNotEntered) {
            provisionAvailabilityForShift(dto, staff, locale);
        }
    }

    /**
     * The shift fits the day as its hospital entered it. Returns whether that hospital has no record of the day yet:
     * the caller then writes one with the shift's hours, after its other checks.
     */
    private boolean ensureAvailabilityCoversShift(StaffShiftRequestDTO dto, Staff staff, Locale locale) {
        // The day as the shift's hospital entered it (the staff record is of that hospital on every path here): a day
        // the record keeps from a hospital it left neither refuses the shift nor stands in for this one's hours.
        Optional<StaffAvailability> entered = staffAvailabilityRepository
            .findByStaff_IdAndHospital_IdAndDate(staff.getId(), dto.hospitalId(), dto.shiftDate());
        LocalDate day = dto.shiftDate();
        LocalDateTime shiftEnd = StaffShiftRepository.shiftEnd(day, dto.startTime(), dto.endTime());
        // No record yet: the one written for the shift has exactly its hours, so there is no window to check. Nor
        // when the record is one the rota wrote for the day's shifts: it follows them (widened once this shift is
        // saved), it does not hold them to the hours of the first one. Only a day the hospital entered does.
        if (entered.isPresent() && !entered.get().isWrittenForShift()) {
            ensureWithinWindow(entered.get(), dto, shiftEnd, locale);
        }
        // Review of #1739 (Rex): a shift that runs past midnight also needs the next day not to be a day off. A shift
        // ending exactly at midnight does not touch it. Nothing is provisioned for that day.
        if (shiftEnd.isAfter(day.plusDays(1).atStartOfDay())
            && staffAvailabilityRepository
                .findByStaff_IdAndHospital_IdAndDate(staff.getId(), dto.hospitalId(), day.plusDays(1))
                .map(StaffAvailability::isDayOff).orElse(false)) {
            throw new BusinessRuleException(message("schedule.shift.availability.dayOff", locale));
        }
        return entered.isEmpty();
    }

    private void ensureWithinWindow(StaffAvailability availability, StaffShiftRequestDTO dto, LocalDateTime shiftEnd,
                                    Locale locale) {
        if (availability.isDayOff()) {
            throw new BusinessRuleException(message("schedule.shift.availability.dayOff", locale));
        }
        // Review of #1739 (Rex): the whole shift against the whole window, as date-times. A window that ends at or
        // before it starts runs into the next day. Before, an overnight window was never checked and a day window
        // compared clock times alone, so a 22:00-06:00 shift passed a 09:00-17:00 window.
        LocalDate day = dto.shiftDate();
        LocalDateTime shiftStart = day.atTime(dto.startTime());
        LocalTime from = availability.getAvailableFrom();
        LocalTime to = availability.getAvailableTo();
        if (from != null && shiftStart.isBefore(day.atTime(from))) {
            throw new BusinessRuleException(message("schedule.shift.availability.start", locale));
        }
        if (to != null) {
            LocalDateTime availableUntil = from != null ? StaffShiftRepository.shiftEnd(day, from, to) : day.atTime(to);
            if (shiftEnd.isAfter(availableUntil)) {
                throw new BusinessRuleException(message("schedule.shift.availability.end", locale));
            }
        }
    }

    private StaffAvailability provisionAvailabilityForShift(StaffShiftRequestDTO dto,
                                                            Staff staff,
                                                            Locale locale) {
        if (staff.getHospital() == null) {
            throw new BusinessRuleException(message("schedule.staff.hospital.mismatch", locale));
        }
        StaffAvailability availability = StaffAvailability.builder()
            .staff(staff)
            .hospital(staff.getHospital())
            .date(dto.shiftDate())
            .availableFrom(dto.startTime())
            .availableTo(dto.endTime())
            .dayOff(false)
            .writtenForShift(true)
            .build();
        StaffAvailability saved = staffAvailabilityRepository.save(availability);
        log.info("[schedule] auto-created availability staff={} date={} start={} end={}",
            staff.getId(), dto.shiftDate(), dto.startTime(), dto.endTime());
        return saved;
    }

    /**
     * Review of #1739 (Rex): leave is checked on every day the shift touches, as date-times. A full-day leave holds its
     * whole day; a part-day leave holds its hours on each of its days, into the next day when it crosses midnight.
     * Before, only the shift's start date was read, so a Monday 22:00-06:00 night passed a full-day leave on Tuesday.
     * The day before is read too, for a part-day leave that runs past midnight into the shift.
     */
    private void ensureNoLeaveConflict(StaffShiftRequestDTO dto, Staff staff, Locale locale) {
        LocalDateTime shiftStart = dto.shiftDate().atTime(dto.startTime());
        LocalDateTime shiftEnd = StaffShiftRepository.shiftEnd(dto.shiftDate(), dto.startTime(), dto.endTime());
        for (LocalDate day = dto.shiftDate().minusDays(1); shiftEnd.isAfter(day.atStartOfDay()); day = day.plusDays(1)) {
            for (StaffLeaveRequest leave : leaveRepository.findLeavesOverlappingDate(
                    staff.getId(), day, ACTIVE_LEAVE_STATUSES)) {
                boolean fullDay = leave.getStartTime() == null || leave.getEndTime() == null;
                LocalDateTime from = fullDay ? day.atStartOfDay() : day.atTime(leave.getStartTime());
                LocalDateTime until = fullDay ? day.plusDays(1).atStartOfDay()
                    : StaffShiftRepository.shiftEnd(day, leave.getStartTime(), leave.getEndTime());
                if (from.isBefore(shiftEnd) && shiftStart.isBefore(until)) {
                    throw new BusinessRuleException(message("schedule.shift.leaveConflict", locale));
                }
            }
        }
    }

    /**
     * QA D635: only shift types that can run past midnight may end before they
     * start. A MORNING shift from 16:00 to 08:00 is a typo, not a night shift.
     */
    private static void ensureCrossMidnightAllowed(StaffShiftType type, LocalTime start, LocalTime end) {
        if (isCrossMidnight(start, end) && type != null && !CROSS_MIDNIGHT_TYPES.contains(type)) {
            throw new com.example.hms.exception.FieldBusinessException("endTime", SHIFT_TIME_RANGE_INVALID_KEY);
        }
    }

    /** @return true when {@code end} is strictly before {@code start} (cross-midnight window). */
    private static boolean isCrossMidnight(LocalTime start, LocalTime end) {
        return end.isBefore(start);
    }

    private void validateLeaveWindow(StaffLeaveRequestDTO dto,
                                     Staff staff,
                                     Locale locale,
                                     UUID excludeLeaveId) {
        if (dto.startDate().isBefore(LocalDate.now(clock))) {
            throw new BusinessRuleException(message("schedule.leave.request.past", locale));
        }
        if (dto.endDate().isBefore(dto.startDate())) {
            throw new BusinessRuleException(message("schedule.leave.request.invalidRange", locale));
        }
        if ((dto.startTime() != null && dto.endTime() == null) || (dto.startTime() == null && dto.endTime() != null)) {
            throw new BusinessRuleException(message("schedule.leave.request.partial.invalid", locale));
        }
        if (dto.startTime() != null && !dto.endTime().isAfter(dto.startTime())) {
            throw new BusinessRuleException(message("schedule.leave.request.partial.range", locale));
        }
        if (leaveRepository.existsOverlappingLeave(staff.getId(), dto.startDate(), dto.endDate(), ACTIVE_LEAVE_STATUSES, excludeLeaveId)) {
            throw new BusinessRuleException(message("schedule.leave.overlap", locale));
        }
    }

    private boolean isDepartmentHeadOf(Staff actorStaff, Department department) {
        return department != null
            && department.getHeadOfDepartment() != null
            && Objects.equals(department.getHeadOfDepartment().getId(), actorStaff.getId());
    }

    private boolean headsTargetStaffDepartment(Staff actorStaff, Staff targetStaff) {
        Department targetDepartment = targetStaff.getDepartment();
        return isDepartmentHeadOf(actorStaff, targetDepartment);
    }

    private void cancelOverlappingShiftsForLeave(StaffLeaveRequest leave, Locale locale) {
        // Review of #1829: under the lock every shift write takes, so one completed meanwhile is read as completed.
        staffRepository.findLockedById(leave.getStaff().getId());
        // Review of #1870: only the shifts whose hours the leave holds. A part-day leave keeps the shifts of its
        // days that it does not touch; a night shift begun the day before that runs into the leave is one it holds
        // (the same reading as the shift check and the slot inventory).
        List<StaffLeaveRequest> held = List.of(leave);
        List<StaffShift> shifts = shiftRepository.findActiveShiftsBetween(
                leave.getStaff().getId(), leave.getHospital().getId(), leave.getStartDate().minusDays(1),
                leave.getEndDate())
            .stream()
            .filter(shift -> shift.getShiftDate() != null && shift.getStartTime() != null
                && shift.getEndTime() != null
                && com.example.hms.service.support.ApprovedLeave.covers(held,
                    shift.getShiftDate().atTime(shift.getStartTime()),
                    StaffShiftRepository.shiftEnd(shift.getShiftDate(), shift.getStartTime(), shift.getEndTime())))
            .toList();
        if (shifts.isEmpty()) {
            return;
        }
        User actor = getCurrentUser(locale);
        LocalDateTime now = LocalDateTime.now(clock);
        for (StaffShift shift : shifts) {
            shift.setStatus(StaffShiftStatus.CANCELLED);
            shift.setCancellationReason(message("schedule.shift.cancelled.leave", locale));
            shift.setLastModifiedBy(actor);
            shift.setStatusChangedAt(now);
        }
        shiftRepository.saveAll(shifts);
        shifts.stream().map(StaffShift::getShiftDate).distinct().forEach(date ->
            reconcileDayRecord(leave.getStaff().getId(), leave.getHospital().getId(), date));
    }

    private void ensureStaffBelongsToHospital(Staff staff, Hospital hospital, Locale locale) {
        if (staff.getHospital() == null || !Objects.equals(staff.getHospital().getId(), hospital.getId())) {
            throw new BusinessRuleException(message("schedule.staff.hospital.mismatch", locale));
        }
    }

    /**
     * Only someone who can actually work may be rostered (QA D117, D166): the
     * staff row, the account and the assignment behind it must all be live.
     * A staff row stays active while its account is switched off or its
     * invitation was never verified, and such a member was being given shifts.
     */
    private void ensureStaffActive(Staff staff, Locale locale) {
        boolean accountLive = staff.getUser() != null && staff.getUser().isActive() && !staff.getUser().isDeleted();
        boolean assignmentLive = staff.getAssignment() == null
            || Boolean.TRUE.equals(staff.getAssignment().getActive());
        if (!com.example.hms.service.support.ActivePractitionerGuard.isActive(staff) || !accountLive || !assignmentLive) {
            throw new BusinessRuleException(message("schedule.staff.inactive", locale));
        }
    }

    private Staff findStaff(UUID staffId, Locale locale) {
        return staffRepository.findById(staffId)
            .orElseThrow(() -> ResourceNotFoundException.inLocale(locale, "schedule.staff.notFound"));
    }

    private Hospital findHospital(UUID hospitalId, Locale locale) {
        return hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> ResourceNotFoundException.inLocale(locale, "schedule.hospital.notFound"));
    }

    private Department resolveDepartment(UUID departmentId,
                                         Staff staff,
                                         Hospital hospital,
                                         Locale locale) {
        if (departmentId == null) {
            return staff.getDepartment();
        }
        Department department = departmentRepository.findById(departmentId)
            .orElseThrow(() -> new ResourceNotFoundException("schedule.department.notFound"));
        if (department.getHospital() == null || !Objects.equals(department.getHospital().getId(), hospital.getId())) {
            throw new BusinessRuleException(message("schedule.department.hospital.mismatch", locale));
        }
        if (staff.getDepartment() != null && !Objects.equals(staff.getDepartment().getId(), departmentId)) {
            throw new BusinessRuleException(message("schedule.staff.department.mismatch", locale));
        }
        return department;
    }

    private User getCurrentUser(Locale locale) {
        UUID currentUserId = requireCurrentUserId(locale);
        return userRepository.findById(currentUserId)
            .orElseThrow(() -> new ResourceNotFoundException("schedule.user.notFound"));
    }

    private UUID requireCurrentUserId(Locale locale) {
        UUID currentUserId = roleValidator.getCurrentUserId();
        if (currentUserId == null) {
            throw new BusinessRuleException(message("schedule.user.unauthenticated", locale));
        }
        return currentUserId;
    }

    private UUID requireCurrentHospitalId(Locale locale) {
        UUID hospitalId = roleValidator.getCurrentHospitalId();
        if (hospitalId == null) {
            throw new BusinessRuleException(message("schedule.hospital.context.required", locale));
        }
        return hospitalId;
    }

    private Locale safeLocale(Locale locale) {
        return locale == null ? Locale.getDefault() : locale;
    }

    private String message(String code, Locale locale) {
        return messageSource.getMessage(code, null, code, locale);
    }

    private DateRange resolveDateRange(LocalDate start, LocalDate end, Locale locale) {
        LocalDate effectiveStart = start != null ? start : LocalDate.now(clock);
        LocalDate effectiveEnd = end != null ? end : effectiveStart.plusDays(14);
        if (effectiveEnd.isBefore(effectiveStart)) {
            throw new BusinessRuleException(message(DATE_RANGE_INVALID_KEY, locale));
        }
        return new DateRange(effectiveStart, effectiveEnd);
    }

    /**
     * Leave is requested weeks or months ahead: the shift window (today plus
     * 14 days) hid every request starting later, so an admin never saw it to
     * decide on it (QA D117). With no dates given, the leave list reaches
     * back a month (leave already under way) and a year ahead.
     */
    private DateRange resolveLeaveRange(LocalDate start, LocalDate end, Locale locale) {
        LocalDate today = LocalDate.now(clock);
        LocalDate effectiveStart = start != null ? start : today.minusDays(LEAVE_LOOKBACK_DAYS);
        LocalDate effectiveEnd = end != null ? end : today.plusDays(LEAVE_LOOKAHEAD_DAYS);
        if (effectiveEnd.isBefore(effectiveStart)) {
            throw new BusinessRuleException(message(DATE_RANGE_INVALID_KEY, locale));
        }
        return new DateRange(effectiveStart, effectiveEnd);
    }

    private static final long LEAVE_LOOKBACK_DAYS = 31;
    private static final long LEAVE_LOOKAHEAD_DAYS = 366;

    private record DateRange(LocalDate start, LocalDate end) { }
}
