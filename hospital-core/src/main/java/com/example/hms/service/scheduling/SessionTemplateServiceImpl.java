package com.example.hms.service.scheduling;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Department;
import com.example.hms.model.Staff;
import com.example.hms.model.scheduling.SessionTemplate;
import com.example.hms.model.scheduling.VisitType;
import com.example.hms.payload.dto.scheduling.SessionTemplateRequestDTO;
import com.example.hms.payload.dto.scheduling.SessionTemplateResponseDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.scheduling.SessionTemplateRepository;
import com.example.hms.repository.scheduling.VisitTypeRepository;
import com.example.hms.security.audit.AdminAuditDetail;
import com.example.hms.security.audit.WriteAuditDetail;
import com.example.hms.service.support.ActivePractitionerGuard;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class SessionTemplateServiceImpl implements SessionTemplateService {

    private final SessionTemplateRepository templateRepository;
    private final VisitTypeRepository visitTypeRepository;
    private final StaffRepository staffRepository;
    private final DepartmentRepository departmentRepository;
    private final RoleValidator roleValidator;

    private static final String FIELD_STAFF = "staffId";
    private static final DateTimeFormatter HOURS = DateTimeFormatter.ofPattern("HH:mm");

    @Override
    @Transactional(readOnly = true)
    public List<SessionTemplateResponseDTO> list(boolean includeInactive) {
        UUID hospitalId = requireHospital();
        List<SessionTemplate> rows = includeInactive
            ? templateRepository.findByHospital_IdOrderByDayOfWeekAscStartTimeAsc(hospitalId)
            : templateRepository.findByHospital_IdAndActiveTrue(hospitalId);
        return rows.stream().map(this::toDto).toList();
    }

    @Override
    @Transactional
    public SessionTemplateResponseDTO create(SessionTemplateRequestDTO request) {
        UUID hospitalId = requireHospital();
        validateWindow(request);

        // Review of #1732: under the staff row's lock, so a concurrent deactivation or overlapping create waits.
        Staff staff = ActivePractitionerGuard.requireUnderLock(staffRepository,
            resolveStaff(request.getStaffId(), hospitalId), hospitalId, FIELD_STAFF);
        refuseOverlap(staff.getId(), request.getDayOfWeek().shortValue(), request.getStartTime(), request.getEndTime(),
            request.getEffectiveFrom(), request.getEffectiveTo(), null);
        SessionTemplate entity = SessionTemplate.builder()
            // The staff member is verified to belong to the active hospital,
            // so their hospital reference IS the active hospital.
            .hospital(staff.getHospital())
            .department(resolveDepartment(request.getDepartmentId(), hospitalId))
            .staff(staff)
            .visitType(resolveVisitType(request.getVisitTypeId(), hospitalId))
            .dayOfWeek(request.getDayOfWeek().shortValue())
            .startTime(request.getStartTime())
            .endTime(request.getEndTime())
            .slotMinutes(request.getSlotMinutes())
            .effectiveFrom(request.getEffectiveFrom())
            .effectiveTo(request.getEffectiveTo())
            .notes(request.getNotes())
            .active(true)
            .build();
        SessionTemplate saved = templateRepository.save(entity);
        describeAudit(saved, null);
        return toDto(saved);
    }

    @Override
    @Transactional
    public SessionTemplateResponseDTO update(UUID id, SessionTemplateRequestDTO request) {
        SessionTemplate entity = loadScopedUnderStaffLock(id, request.getStaffId());
        validateWindow(request);
        UUID hospitalId = entity.getHospital().getId();

        // Review of #1732: a template handed to another practitioner is checked under that practitioner's lock.
        Staff staff = ActivePractitionerGuard.requireIfChangedUnderLock(staffRepository, entity.getStaff(),
            resolveStaff(request.getStaffId(), hospitalId), hospitalId, FIELD_STAFF);
        TemplateAuditSnapshot before = TemplateAuditSnapshot.of(entity);
        if (entity.isActive()) {
            refuseOverlap(staff.getId(), request.getDayOfWeek().shortValue(), request.getStartTime(),
                request.getEndTime(), request.getEffectiveFrom(), request.getEffectiveTo(), entity.getId());
        }
        entity.setStaff(staff);
        entity.setDepartment(resolveDepartment(request.getDepartmentId(), hospitalId));
        entity.setVisitType(resolveVisitType(request.getVisitTypeId(), hospitalId));
        entity.setDayOfWeek(request.getDayOfWeek().shortValue());
        entity.setStartTime(request.getStartTime());
        entity.setEndTime(request.getEndTime());
        entity.setSlotMinutes(request.getSlotMinutes());
        entity.setEffectiveFrom(request.getEffectiveFrom());
        entity.setEffectiveTo(request.getEffectiveTo());
        entity.setNotes(request.getNotes());
        // Editing a template only changes what future generation produces —
        // slots already materialised for past dates keep their history, and
        // already-generated future slots are left for the admin to block or
        // regenerate deliberately (the entity javadoc's editing rule).
        SessionTemplate saved = templateRepository.save(entity);
        describeAudit(saved, before.changesTo(TemplateAuditSnapshot.of(saved)));
        return toDto(saved);
    }

    @Override
    @Transactional
    public SessionTemplateResponseDTO deactivate(UUID id) {
        SessionTemplate entity = loadScopedUnderStaffLock(id);
        List<java.util.Map<String, String>> changes = AdminAuditDetail.changes();
        AdminAuditDetail.change(changes, "active", entity.isActive(), false);
        entity.setActive(false);
        SessionTemplate saved = templateRepository.save(entity);
        describeAudit(saved, changes);
        return toDto(saved);
    }

    @Override
    @Transactional
    public SessionTemplateResponseDTO reactivate(UUID id) {
        SessionTemplate entity = loadScopedUnderStaffLock(id);
        if (!entity.isActive()) {
            // Review of #1732: under the practitioner's lock, read fresh, so a deactivation that committed while
            // this waited is seen and the template stays off.
            ActivePractitionerGuard.requireUnderLock(staffRepository, entity.getStaff(),
                entity.getHospital() != null ? entity.getHospital().getId() : null, FIELD_STAFF);
            refuseOverlap(entity.getStaff().getId(), entity.getDayOfWeek(), entity.getStartTime(), entity.getEndTime(),
                entity.getEffectiveFrom(), entity.getEffectiveTo(), entity.getId());
        }
        List<java.util.Map<String, String>> changes = AdminAuditDetail.changes();
        AdminAuditDetail.change(changes, "active", entity.isActive(), true);
        entity.setActive(true);
        SessionTemplate saved = templateRepository.save(entity);
        describeAudit(saved, changes);
        return toDto(saved);
    }

    /* ---------------- helpers ---------------- */

    /**
     * QA r111 P3-06: the journal names the template written (its practitioner, day and hours) and, on an edit, each
     * field that changed, old and new. The day is a code the portal reads in the reader's language.
     */
    private static void describeAudit(SessionTemplate template, List<java.util.Map<String, String>> changes) {
        java.util.Map<String, Object> details = AdminAuditDetail.of(
            ActivePractitionerGuard.displayName(template.getStaff()) + " · "
                + template.getStartTime().format(HOURS) + "–" + template.getEndTime().format(HOURS), changes);
        details.put(AdminAuditDetail.DAY, DayOfWeek.of(template.getDayOfWeek()).name());
        WriteAuditDetail.describe(null, template.getId(), null, details);
    }

    /** QA r111 P3-06: the template fields an edit can change, as the audit row compares them. */
    private record TemplateAuditSnapshot(String staff, String department, String visitType, String day, String start,
                                         String end, Integer slotMinutes, LocalDate from, LocalDate to) {
        static TemplateAuditSnapshot of(SessionTemplate t) {
            return new TemplateAuditSnapshot(ActivePractitionerGuard.displayName(t.getStaff()),
                t.getDepartment() != null ? t.getDepartment().getName() : null,
                t.getVisitType() != null ? t.getVisitType().getName() : null,
                DayOfWeek.of(t.getDayOfWeek()).name(),
                t.getStartTime().format(HOURS), t.getEndTime().format(HOURS), t.getSlotMinutes(),
                t.getEffectiveFrom(), t.getEffectiveTo());
        }

        List<java.util.Map<String, String>> changesTo(TemplateAuditSnapshot after) {
            List<java.util.Map<String, String>> changes = AdminAuditDetail.changes();
            AdminAuditDetail.change(changes, "staff", staff, after.staff);
            AdminAuditDetail.change(changes, "department", department, after.department);
            AdminAuditDetail.change(changes, "visitType", visitType, after.visitType);
            AdminAuditDetail.change(changes, "dayOfWeek", day, after.day);
            AdminAuditDetail.change(changes, "startTime", start, after.start);
            AdminAuditDetail.change(changes, "endTime", end, after.end);
            AdminAuditDetail.change(changes, "slotMinutes", slotMinutes, after.slotMinutes);
            AdminAuditDetail.change(changes, "effectiveFrom", from, after.from);
            AdminAuditDetail.change(changes, "effectiveTo", to, after.to);
            return changes;
        }
    }

    private void validateWindow(SessionTemplateRequestDTO request) {
        if (!request.getEndTime().isAfter(request.getStartTime())) {
            // QA D854: bundle keys about the field at fault.
            throw new FieldBusinessException("endTime", "sessionTemplate.window.inverted");
        }
        if (request.getStartTime().plusMinutes(request.getSlotMinutes())
                .isAfter(request.getEndTime())) {
            // A template whose window cannot fit even one slot would generate
            // nothing, silently — the exact failure mode this feature closes.
            throw new FieldBusinessException("slotMinutes", "sessionTemplate.window.shorterThanSlot");
        }
        if (request.getEffectiveTo() != null
            && request.getEffectiveTo().isBefore(request.getEffectiveFrom())) {
            throw new FieldBusinessException("effectiveTo", "sessionTemplate.effective.inverted");
        }
    }

    /**
     * QA r111 P3-03: two active weekly templates of the same practitioner on the same day whose hours and validity
     * periods overlap would generate double slots for one person. Touching windows (09:00-10:00 then 10:00-11:00)
     * are not an overlap.
     */
    private void refuseOverlap(UUID staffId, short dayOfWeek, LocalTime start, LocalTime end,
                               LocalDate from, LocalDate to, UUID self) {
        // Review of #1732: two concurrent writes for one practitioner (create, update, reactivation) run one after
        // the other, so the second sees the first's template. The lock lasts to commit.
        staffRepository.findLockedById(staffId);
        for (SessionTemplate other : templateRepository.findByStaff_IdAndActiveTrue(staffId)) {
            if ((self != null && self.equals(other.getId())) || other.getDayOfWeek() != dayOfWeek) {
                continue;
            }
            // QA r111 P3-03 (review): only dates still to come produce slots. A template expired on the hospital's
            // current date blocks nothing, and two periods that met only in the past do not collide.
            LocalDate today = com.example.hms.utility.HospitalCalendar.today(other.getHospital());
            if (other.isExpiredOn(today) || (to != null && to.isBefore(today))) {
                continue;
            }
            boolean hoursOverlap = start.isBefore(other.getEndTime()) && other.getStartTime().isBefore(end);
            if (hoursOverlap && shareADayToCome(dayOfWeek, today, from, to, other)) {
                throw new FieldBusinessException("startTime", "sessionTemplate.overlap",
                    DayOfWeek.of(dayOfWeek).getDisplayName(TextStyle.FULL, LocaleContextHolder.getLocale()),
                    other.getStartTime().format(HOURS), other.getEndTime().format(HOURS));
            }
        }
    }

    /**
     * QA r111 P3-03 (review of #1732, round 15): do the two periods share a day this weekday still to come? The
     * first such day on or after today and both start dates must fall on or before both (inclusive) end dates,
     * the rule {@link SessionTemplate#appliesOn} applies. Periods that overlap only on other weekdays (a Monday
     * template ending on a Friday, its replacement starting the next Tuesday), or only on a day already past,
     * generate no shared slot and do not collide.
     */
    static boolean shareADayToCome(short dayOfWeek, LocalDate today, LocalDate from, LocalDate to,
                                   SessionTemplate other) {
        LocalDate earliest = today;
        if (from != null && from.isAfter(earliest)) {
            earliest = from;
        }
        if (other.getEffectiveFrom() != null && other.getEffectiveFrom().isAfter(earliest)) {
            earliest = other.getEffectiveFrom();
        }
        LocalDate firstShared = earliest.with(java.time.temporal.TemporalAdjusters.nextOrSame(DayOfWeek.of(dayOfWeek)));
        return (to == null || !firstShared.isAfter(to))
            && (other.getEffectiveTo() == null || !firstShared.isAfter(other.getEffectiveTo()));
    }

    private Staff resolveStaff(UUID staffId, UUID hospitalId) {
        Staff staff = staffRepository.findById(staffId)
            .orElseThrow(() -> new ResourceNotFoundException("staff.notFound", staffId));
        if (staff.getHospital() == null || !hospitalId.equals(staff.getHospital().getId())) {
            // Foreign staff read as absent — the module's 404 idiom.
            throw new ResourceNotFoundException("staff.notFound", staffId);
        }
        return staff;
    }

    private Department resolveDepartment(UUID departmentId, UUID hospitalId) {
        Department department = departmentRepository.findById(departmentId)
            // Same key as the foreign-tenant branch below, deliberately: if the
            // two rendered differently a caller could tell "exists at another
            // hospital" from "does not exist" by reading the 404 body.
            .orElseThrow(() -> new ResourceNotFoundException("department.notFound", departmentId));
        if (department.getHospital() == null
            || !hospitalId.equals(department.getHospital().getId())) {
            throw new ResourceNotFoundException("department.notFound", departmentId);
        }
        return department;
    }

    private VisitType resolveVisitType(UUID visitTypeId, UUID hospitalId) {
        if (visitTypeId == null) {
            return null;
        }
        VisitType visitType = visitTypeRepository.findById(visitTypeId)
            .orElseThrow(() -> new ResourceNotFoundException("visitType.notFound", visitTypeId));
        if (!hospitalId.equals(visitType.getHospital().getId())) {
            throw new ResourceNotFoundException("visitType.notFound", visitTypeId);
        }
        if (!visitType.isActive()) {
            throw new FieldBusinessException("visitTypeId", "sessionTemplate.visitType.retired");
        }
        return visitType;
    }

    private UUID requireHospital() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException("sessionTemplate.hospitalRequired");
        }
        return hospitalId;
    }

    /**
     * Review of #1732: the template's practitioner is locked BEFORE the template is read, so an edit that waited
     * for a deactivation reads the template as the deactivation left it (stopped) and never saves an older
     * "active" copy back. The lock is the one the deactivation and booking take; it lasts to commit.
     */
    private SessionTemplate loadScopedUnderStaffLock(UUID id) {
        return loadScopedUnderStaffLock(id, null);
    }

    /**
     * {@link #loadScopedUnderStaffLock(UUID)} for an edit that may hand the template to {@code requestedStaffId}:
     * both practitioners are locked in one go, always in the same (id) order, so two opposite transfers (A to B,
     * B to A) never hold the lock the other needs (review of #1732, round 10). The owner is then read again: if the
     * template changed hands before the lock was taken, the edit stops with 409 and the caller reloads. It never
     * takes a further lock while holding one out of order (review of #1732, round 11: a retry that locked the new
     * owner after the old one could wait opposite a concurrent transfer). Only staff of the acting hospital are
     * locked (round 12): another hospital's template is not found without any lock (its owner reads as none), and
     * another hospital's staff named as the new practitioner is refused before anything is locked.
     */
    private SessionTemplate loadScopedUnderStaffLock(UUID id, UUID requestedStaffId) {
        UUID hospitalId = requireHospital();
        if (requestedStaffId != null && !staffRepository.existsByIdAndHospital_Id(requestedStaffId, hospitalId)) {
            throw new ResourceNotFoundException("staff.notFound", requestedStaffId);
        }
        UUID owner = templateRepository.findStaffIdByIdAndHospitalId(id, hospitalId).orElse(null);
        List<UUID> practitioners = java.util.stream.Stream.of(owner, requestedStaffId)
            .filter(java.util.Objects::nonNull).distinct().toList();
        if (!practitioners.isEmpty()) {
            // Every record of theirs, as a booking at another hospital takes them (review of #1788).
            staffRepository.lockAllOfSamePeople(practitioners);
        }
        if (!java.util.Objects.equals(templateRepository.findStaffIdByIdAndHospitalId(id, hospitalId).orElse(null), owner)) {
            // Moved to another practitioner while this edit waited: the edit is rolled back (409 concurrent
            // modification) and the caller reloads, in a fresh transaction that locks the new owner first.
            throw new org.springframework.dao.OptimisticLockingFailureException("concurrent.modification");
        }
        return loadScoped(id);
    }

    private SessionTemplate loadScoped(UUID id) {
        SessionTemplate entity = templateRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("sessionTemplate.notFound", id));
        UUID hospitalId = requireHospital();
        if (!hospitalId.equals(entity.getHospital().getId())) {
            throw new ResourceNotFoundException("sessionTemplate.notFound", id);
        }
        return entity;
    }

    private SessionTemplateResponseDTO toDto(SessionTemplate entity) {
        VisitType visitType = entity.getVisitType();
        return SessionTemplateResponseDTO.builder()
            .id(entity.getId())
            .staffId(entity.getStaff().getId())
            .staffName(entity.getStaff().getName())
            .departmentId(entity.getDepartment().getId())
            .departmentName(entity.getDepartment().getName())
            .visitTypeId(visitType != null ? visitType.getId() : null)
            .visitTypeName(visitType != null ? visitType.getName() : null)
            .dayOfWeek(entity.getDayOfWeek())
            .startTime(entity.getStartTime())
            .endTime(entity.getEndTime())
            .slotMinutes(entity.getSlotMinutes())
            .effectiveFrom(entity.getEffectiveFrom())
            .effectiveTo(entity.getEffectiveTo())
            .active(entity.isActive())
            // QA D6305 (r94): on the hospital's own calendar day, as the slot generator and the checklist judge it.
            .expired(entity.isExpiredOn(com.example.hms.utility.HospitalCalendar.today(entity.getHospital())))
            .notes(entity.getNotes())
            .build();
    }
}
