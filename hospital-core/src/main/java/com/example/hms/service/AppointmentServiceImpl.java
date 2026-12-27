package com.example.hms.service;


import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.PatientNotificationEvent;
import com.example.hms.enums.platform.WebhookEventType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.AppointmentMapper;
import com.example.hms.model.Appointment;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.EffectiveRoles;
import com.example.hms.security.index.RegistrationMrnIndex;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AppointmentFilterDTO;
import com.example.hms.payload.dto.AppointmentRequestDTO;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.AppointmentSummaryDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.support.ActivePractitionerGuard;
import com.example.hms.service.support.HospitalScopeUtils;
import com.example.hms.specification.AppointmentSpecification;
import com.example.hms.utility.DisplayDates;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AppointmentServiceImpl implements AppointmentService {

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


    /** QA D1488: a status that keeps a visit going, refused for a patient who has died. */
    private static final Set<AppointmentStatus> STATUSES_THAT_KEEP_A_VISIT_LIVE = Set.of(
        AppointmentStatus.CONFIRMED, AppointmentStatus.SCHEDULED, AppointmentStatus.PENDING,
        AppointmentStatus.RESCHEDULED, AppointmentStatus.IN_PROGRESS);
    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_STAFF_ID = "staffId";
    private static final String FIELD_START_TIME = "startTime";

    private static final String USER_NOT_FOUND_BY_USERNAME_KEY = "user.notFoundByUsername";
    private static final String PATIENT_NOT_FOUND_FOR_USER_KEY = "patient.notFoundForUser";
    private static final String APPOINTMENT_NOT_FOUND_KEY = "appointment.notFound";
    private static final String STAFF_ASSIGNMENT_MISSING_KEY = "appointment.staffAssignment.missing";
    private static final String INVALID_TRANSITION_KEY = "appointment.status.invalidTransition";

    @Override
    @Transactional(readOnly = true)
    public List<AppointmentResponseDTO> getAppointmentsByPatientUsername(String patientUsername, Locale locale, String username) {
        User currentUser = getUserOrThrow(username);
        User patientUser = userRepository.findByUsername(patientUsername)
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_BY_USERNAME_KEY, patientUsername));
        // A patient caller may name only themselves: another account answers
        // as an unknown username does, before the patient lookup below, which
        // would otherwise tell an account with a patient row from one without.
        // Compared as user ids, not strings -- usernames resolve
        // case-insensitively (lower(u.username) = lower(:username)).
        if (subjectReadGuard.isPatientOnly(PatientSubjectReaderRoles.APPOINTMENT_READS)
                && !patientUser.getId().equals(currentUser.getId())) {
            throw new ResourceNotFoundException(USER_NOT_FOUND_BY_USERNAME_KEY, patientUsername);
        }
        Patient patient = patientRepository.findByUserId(patientUser.getId())
            .orElseThrow(() -> new ResourceNotFoundException(PATIENT_NOT_FOUND_FOR_USER_KEY, patientUsername));

        return getAppointmentsByPatientScoped(patient.getId(), currentUser);
    }
    /** QA D2201: every appointment e-mail goes through the patient's channel choice. */
    private final com.example.hms.service.notification.PatientMessageGate patientMessageGate;
    private boolean isSuperAdmin(User user) {
        return hasRole(user, ROLE_SUPER_ADMIN_CODE);
    }

    /**
     * Follow-up to #1752: a super-admin reaches every hospital only in global view. Having selected one they reach
     * that one, like its own staff: a visit's reason and notes are the hospital's text. A request whose scope was
     * refused is not global view, though it has no hospital either.
     */
    private boolean readsEveryHospital(User user) {
        return isSuperAdmin(user) && ActingScopeResolver.currentScope() instanceof ActingScope.Global;
    }

    /** A caller bounded by their own patient record; a super-admin's selected hospital comes first. */
    private boolean readsOwnVisitsOnly(User user) {
        return hasRole(user, ROLE_PATIENT_CODE) && !isSuperAdmin(user);
    }

    private final AppointmentRepository appointmentRepository;
    private final PatientRepository patientRepository;
    private final com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;
    private final StaffRepository staffRepository;
    private final HospitalRepository hospitalRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final AppointmentMapper appointmentMapper;
    private final MessageSource messageSource;
    private final UserRepository userRepository;
    private final StaffAvailabilityService staffAvailabilityService;
    private final DepartmentRepository departmentRepository;
    private final com.example.hms.service.scheduling.SlotInventoryService slotInventoryService;
    private final com.example.hms.service.webhook.WebhookPublisher webhookPublisher;

    /** MessageSource varargs: an empty array, never null (Sonar S4449). */
    private static final Object[] NO_ARGS = new Object[0];

    /** The resourceType every appointment webhook payload names (item 45). */
    private static final String WEBHOOK_RESOURCE_APPOINTMENT = "Appointment";
    private final com.example.hms.config.AppointmentLinkProperties appointmentLinks;
    /**
     * The language the patient asked to be written to in. A mail is read by
     * the patient, so the request's {@code locale} parameter (the registrar's
     * browser) is never the one used for it.
     */
    private final com.example.hms.service.i18n.PatientLocaleResolver patientLocaleResolver;
    /**
     * The three reads by id, patient id and patient username admit
     * ROLE_PATIENT. Owning the record was one road in and hospital scope the
     * other, and a patient holds a ROLE_PATIENT assignment at the hospitals
     * that registered them — so hospital scope handed a patient every other
     * patient's appointments there. A patient-only caller now reads their own.
     */
    private final PatientSubjectReadGuard subjectReadGuard;
    /** QA D788: an appointment is COMPLETED by its visit's check-out, never ahead of it. */
    private final com.example.hms.repository.EncounterRepository encounterRepository;
    /** QA D1060 / D1063: the slot rules set the visit length and refuse a slot held for an offer. */
    private final com.example.hms.service.scheduling.AppointmentSlotPolicy slotPolicy;
    /** QA D1429: an overbooking is on the audit trail. */
    private final AuditEventLogService auditEventLogService;
    /** QA D2730: what a proxy may read of the grantor's appointments. */
    private final com.example.hms.service.recordaccess.ProxyRecordFilter proxyRecordFilter;

    @org.springframework.beans.factory.annotation.Value("${app.frontend.base-url}")
    private String frontendBaseUrl;

    @PersistenceContext
    private EntityManager entityManager;

    /**
     * QA D985: booking or cancelling the visit a recall asks for moves the
     * recall. Setter-injected so the many unit tests that build this service
     * by constructor keep compiling; null there, and then nothing is linked.
     */
    private com.example.hms.service.scheduling.PatientRecallService recallService;

    @org.springframework.beans.factory.annotation.Autowired
    void setRecallService(com.example.hms.service.scheduling.PatientRecallService recallService) {
        this.recallService = recallService;
    }

    private static final Logger log = LoggerFactory.getLogger(AppointmentServiceImpl.class);
    private static final String USER_NOT_FOUND_PREFIX = "User not found: ";
    // Sonar S1192 (Pattern 5 of docs/SonarQubeInstructions.md): this
    // error-message prefix appears 3x in this file. Naming follows the
    // existing USER_NOT_FOUND_PREFIX sibling above.
    /** What an unknown patient id answers on the by-patient read, and so what a refused one answers too. */
    private static final String ROLE_SUPER_ADMIN_CODE = "ROLE_SUPER_ADMIN";
    private static final String ROLE_ADMIN_CODE = "ROLE_ADMIN";
    private static final String ROLE_PATIENT_CODE = "ROLE_PATIENT";
    private static final String ROLE_DOCTOR_CODE = "ROLE_DOCTOR";
    private static final String ROLE_NURSE_CODE = "ROLE_NURSE";
    private static final String ROLE_RECEPTIONIST_CODE = "ROLE_RECEPTIONIST";

    /**
     * QA D823: every role that books FOR a patient, i.e. every role
     * {@code AppointmentController.APPOINTMENT_BOOK_ROLES} admits except
     * PATIENT. This list used to name only admin, doctor, nurse and
     * receptionist, so a midwife (or a STAFF account) the controller let in was
     * treated as a patient booking for herself, and her booking for a patient
     * she can read answered 404 "patient not found". Guarded by
     * {@code AppointmentBookingRolesGuardTest}: a role added to the controller
     * without being added here fails the build.
     */
    static final List<String> STAFF_BOOKING_ROLES = List.of(
        ROLE_SUPER_ADMIN_CODE, "ROLE_HOSPITAL_ADMIN", ROLE_ADMIN_CODE, "ROLE_STAFF",
        ROLE_RECEPTIONIST_CODE, ROLE_DOCTOR_CODE, ROLE_NURSE_CODE, "ROLE_MIDWIFE");

    /** Allowed status transitions: current → set of valid next statuses. */
    static final Map<AppointmentStatus, Set<AppointmentStatus>> VALID_TRANSITIONS;
    static {
        Map<AppointmentStatus, Set<AppointmentStatus>> m = new EnumMap<>(AppointmentStatus.class);
        m.put(AppointmentStatus.PENDING,     EnumSet.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED, AppointmentStatus.CANCELLED));
        // SCHEDULED is reachable from CONFIRMED because moving a confirmed
        // appointment to a new time invalidates the confirmation — the patient
        // agreed to a DIFFERENT slot, and being asked again is the point.
        // QA D946: a SCHEDULED appointment whose time has passed is marked
        // NO_SHOW directly (the temporal guard still applies); the desk used to
        // record a confirmation the patient never gave just to reach it.
        m.put(AppointmentStatus.SCHEDULED,   EnumSet.of(AppointmentStatus.CONFIRMED, AppointmentStatus.CHECKED_IN, AppointmentStatus.CANCELLED, AppointmentStatus.RESCHEDULED, AppointmentStatus.NO_SHOW));
        m.put(AppointmentStatus.CONFIRMED,   EnumSet.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CHECKED_IN, AppointmentStatus.IN_PROGRESS, AppointmentStatus.CANCELLED, AppointmentStatus.RESCHEDULED, AppointmentStatus.COMPLETED, AppointmentStatus.NO_SHOW));
        // CHECKED_IN had NO entry at all. ReceptionServiceImpl.checkInPatient
        // sets it directly on the entity, bypassing this map, so check-in
        // worked — but getOrDefault then returned an empty set for every
        // subsequent action, and a checked-in appointment could never be
        // completed, marked no-show or cancelled. It sat CHECKED_IN forever
        // while the encounter carried the clinical workflow on alone.
        //
        // QA D1126 (round 20): no NO_SHOW and no CANCELLED from CHECKED_IN. A
        // checked-in patient came (so not a no-show), has an open visit and
        // may have paid a copay at the desk: cancelling the appointment alone
        // dropped the patient from triage with the visit still open and the
        // copay still PAID. A checked-in visit is closed from the reception
        // queue ("close without a consultation", EncounterServiceImpl.closeUnseen),
        // which needs a reason, cancels this appointment with it, and refuses
        // while a paid copay stands. See requireNotCheckedInForCancel.
        m.put(AppointmentStatus.CHECKED_IN,  EnumSet.of(AppointmentStatus.IN_PROGRESS, AppointmentStatus.COMPLETED));
        m.put(AppointmentStatus.IN_PROGRESS, EnumSet.of(AppointmentStatus.COMPLETED, AppointmentStatus.FAILED, AppointmentStatus.NO_SHOW));
        m.put(AppointmentStatus.RESCHEDULED, EnumSet.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED, AppointmentStatus.CANCELLED));
        m.put(AppointmentStatus.COMPLETED,   EnumSet.noneOf(AppointmentStatus.class));
        m.put(AppointmentStatus.CANCELLED,   EnumSet.noneOf(AppointmentStatus.class));
        m.put(AppointmentStatus.NO_SHOW,     EnumSet.of(AppointmentStatus.RESCHEDULED));
        m.put(AppointmentStatus.FAILED,      EnumSet.of(AppointmentStatus.RESCHEDULED));
        m.put(AppointmentStatus.UNKNOWN,     EnumSet.noneOf(AppointmentStatus.class));
        VALID_TRANSITIONS = Collections.unmodifiableMap(m);
    }

    /**
     * QA D4220: the statuses of a visit that is over. Guarded by
     * {@code AppointmentStatusTransitionTest}: every status the state machine
     * lets nothing, or only a rebooking, out of is here.
     */
    static final Set<AppointmentStatus> CLOSED_TO_MOVES = Collections.unmodifiableSet(EnumSet.of(
        AppointmentStatus.CANCELLED, AppointmentStatus.COMPLETED, AppointmentStatus.NO_SHOW,
        AppointmentStatus.FAILED, AppointmentStatus.UNKNOWN));

    /** QA D1126 / D1132: the moves that drop a booked visit, and so need a reason. */
    private static final Set<AppointmentStatus> NEEDS_STATUS_REASON =
        EnumSet.of(AppointmentStatus.CANCELLED, AppointmentStatus.NO_SHOW);

    /** QA D1126: the longest reason kept (status_reason, V255). */
    static final int STATUS_REASON_MAX = 500;

    /**
     * QA D1126 / D1132 (round 20): the reason a move to CANCELLED or NO_SHOW
     * must carry, trimmed, on every staff write path (the status action and
     * the edit form). PUT /appointments/{id}/status?action=CANCEL with no body
     * answered 200 and nothing recorded why the visit was dropped. Null for
     * any other status (a reason describes the drop, not the next status).
     */
    public static String requireStatusReason(AppointmentStatus status, String reason) {
        return requireStatusReason(status, reason, "statusReason");
    }

    /**
     * QA D1299 (round 28): the refusal names the request field that carries
     * the reason ({@code reason} on the status action, {@code statusReason} on
     * the booking and edit forms), so the form can mark it; it answered a
     * message with no field before.
     */
    public static String requireStatusReason(AppointmentStatus status, String reason, String field) {
        if (!NEEDS_STATUS_REASON.contains(status)) {
            return null;
        }
        String trimmed = reason == null ? "" : reason.trim();
        if (trimmed.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException(field, "appointment.status.reasonRequired",
                AppointmentStatus.labelOf(status));
        }
        if (trimmed.length() > STATUS_REASON_MAX) {
            throw new com.example.hms.exception.FieldBusinessException(field, "appointment.status.reasonTooLong",
                STATUS_REASON_MAX);
        }
        return trimmed;
    }

    /**
     * QA D1126 (round 20): a checked-in appointment is not cancelled or marked
     * a no-show from the appointment; the desk closes the visit from the
     * reception queue, where the copay is checked. A clear refusal rather than
     * the generic "transition not allowed".
     */
    private static void requireNotCheckedInForCancel(AppointmentStatus current, AppointmentStatus requested) {
        if (current == AppointmentStatus.CHECKED_IN && NEEDS_STATUS_REASON.contains(requested)) {
            throw new BusinessException("appointment.status.checkedInCloseFromQueue",
                AppointmentStatus.labelOf(requested));
        }
    }

    /** Statuses that require the appointment time window to have started. */
    private static final Set<AppointmentStatus> REQUIRES_APPOINTMENT_STARTED =
        EnumSet.of(AppointmentStatus.COMPLETED, AppointmentStatus.NO_SHOW);

    /**
     * COMPLETED and NO_SHOW only once the visit has started, on every write
     * path (status action and PUT alike; review round 8: the PUT skipped it),
     * judged on the hospital's clock as the portal booking is (review round 15).
     */
    private static void requireStartedFor(AppointmentStatus status, LocalDateTime appointmentStart,
                                          Hospital hospital) {
        if (REQUIRES_APPOINTMENT_STARTED.contains(status)
                && com.example.hms.utility.HospitalCalendar.now(hospital).isBefore(appointmentStart)) {
            throw new com.example.hms.exception.FieldBusinessException("status", "appointment.status.notStartedYet",
                AppointmentStatus.labelOf(status),
                DisplayDates.dateTime(appointmentStart));
        }
    }

    /** A cancelled, missed or being-moved visit gives its inventory slot back (P3 #22, QA D937). */
    private static boolean releasesSlotInventory(AppointmentStatus status) {
        return status == AppointmentStatus.CANCELLED || status == AppointmentStatus.RESCHEDULED
            || status == AppointmentStatus.NO_SHOW;
    }

    /** The ids, date and times a staff edit must carry. */
    private static void requireCompleteEdit(AppointmentRequestDTO request) {
        // QA D1355 class (round 30): every missing field named in one refusal,
        // not the patient first and the clinician one press later.
        // QA D1060: the end time is the slot rules', never the caller's, so only the start is required.
        com.example.hms.exception.RequiredFields.check()
            .requireValue(request.getPatientId(), "patientId", "appointment.patient.required")
            .requireValue(request.getStaffId(), FIELD_STAFF_ID, "appointment.staff.required")
            .requireValue(request.getHospitalId(), "hospitalId", "appointment.hospital.required")
            .requireValue(request.getAppointmentDate(), "appointmentDate", "appointment.date.required")
            .requireValue(request.getStartTime(), FIELD_START_TIME, "appointment.timeRange.invalid")
            .orThrow();
    }

    /**
     * QA D937 (review round 8): a freed booking (NO_SHOW) that a status action
     * puts back into a slot-holding status (RESCHEDULED) holds its own time
     * again. That time may have been rebooked since the slot was freed:
     * refused then, so the clinician is never double-booked; the desk moves
     * the visit to a new time instead (the PUT checks that time).
     */
    private void requireFreedSlotStillFree(Appointment appointment, AppointmentStatus currentStatus,
                                           AppointmentStatus newStatus) {
        if (AppointmentStatus.holdsSlot(currentStatus) || !newStatus.holdsSlot() || appointment.getStaff() == null) {
            return;
        }
        LocalDate day = appointment.getAppointmentDate();
        boolean taken = AppointmentSlotRules.overlapsHeldSlot(
            com.example.hms.service.support.ClinicianBookings.toBook(staffRepository, appointmentRepository, appointment.getStaff().getId(), day,
                appointment.getId()),
            appointment.getId(),
            LocalDateTime.of(day, appointment.getStartTime()),
            LocalDateTime.of(day, appointment.getEndTime()));
        if (taken) {
            throw new BusinessException("appointment.status.slotRebooked");
        }
        requireNoLeaveToTakeTheTimeBack(appointment, newStatus);
    }

    /**
     * A cancelled or missed visit that takes its time back (a status that holds the slot again) is new work for
     * the clinician: refused when that time is still ahead and inside their approved leave. A time already gone
     * is not asked about, so a missed visit can still be marked for rebooking.
     */
    private void requireNoLeaveToTakeTheTimeBack(Appointment appointment, AppointmentStatus newStatus) {
        if (newStatus == null || AppointmentStatus.holdsSlot(appointment.getStatus()) || !newStatus.holdsSlot()
                || appointment.getStaff() == null || appointment.getHospital() == null
                || appointment.getAppointmentDate() == null || appointment.getStartTime() == null
                || appointment.getEndTime() == null) {
            return;
        }
        LocalDateTime start = LocalDateTime.of(appointment.getAppointmentDate(), appointment.getStartTime());
        if (isAlreadyPast(start, appointment.getHospital())) {
            return;
        }
        slotPolicy.requireNotOnApprovedLeave(appointment.getStaff(), appointment.getHospital().getId(), start,
            LocalDateTime.of(appointment.getAppointmentDate(), appointment.getEndTime()), "status");
    }

    /**
     * What an edit (PUT) that changed the status sets off, as the status
     * action does: a cancelled, missed or parked visit frees its inventory slot
     * (review round 8), and the recall it answered is reopened or closed (QA
     * D985). Only a status change: a note on a completed visit must not
     * re-close its recall (review round 15).
     */
    private void afterEditMovedStatus(Appointment saved) {
        if (releasesSlotInventory(saved.getStatus())) {
            slotInventoryService.releaseForAppointment(saved.getId());
        }
        followUpRecalls(saved.getId(), saved.getStatus());
    }

    /**
     * QA D985: a visit that will not happen reopens the recall it answered
     * (cancelled, missed, or started and FAILED: review round 15); one that
     * took place fulfils it. The same rule on the status action and the edit form.
     */
    private void followUpRecalls(UUID appointmentId, AppointmentStatus status) {
        if (recallService == null) {
            return;
        }
        if (!AppointmentStatus.holdsSlot(status) || status == AppointmentStatus.FAILED) {
            recallService.reopenRecallsOf(appointmentId);
        } else if (status == AppointmentStatus.COMPLETED) {
            recallService.completeRecallsOf(appointmentId);
        } else if (status == AppointmentStatus.RESCHEDULED) {
            // The only road out of NO_SHOW/FAILED: the visit is back, and so
            // are the recalls it answered (review round 18).
            recallService.rescheduleRecallsOf(appointmentId);
        }
    }

    /**
     * Reject a status change on the update path that the state machine would
     * not allow.
     *
     * <p>Permissive in two places on purpose. A null requested status means
     * the caller is editing something else and not touching status; an
     * unchanged status is a no-op, not a self-transition. Only an actual move
     * is checked, so ordinary edits — reason, notes, the date and time of a
     * reschedule — pass through untouched.
     */
    private void requireValidStatusChange(AppointmentStatus current, AppointmentStatus requested) {
        if (requested == null || requested == current) {
            return;
        }
        requireNotCheckedInForCancel(current, requested);
        Set<AppointmentStatus> allowed = VALID_TRANSITIONS.getOrDefault(current, Set.of());
        if (!allowed.contains(requested)) {
            throw new com.example.hms.exception.FieldBusinessException("status", INVALID_TRANSITION_KEY,
                AppointmentStatus.labelOf(current), AppointmentStatus.labelOf(requested));
        }
    }

    /**
     * QA D788: an appointment whose patient was checked in is COMPLETED by the
     * check-out of that visit ({@code EncounterServiceImpl.checkOut}), never by
     * hand ahead of it. The desk marked the appointment of a never-seen visit
     * COMPLETED from CHECKED_IN, so the day's figures counted a consultation
     * that did not happen. Refused while no visit linked to the appointment is
     * COMPLETED; an appointment with no visit at all (never checked in) keeps
     * the manual completion the state machine allows.
     */
    private void requireVisitCompletedBeforeAppointment(Appointment appointment, AppointmentStatus requested) {
        if (requested != AppointmentStatus.COMPLETED
                || appointment.getStatus() == AppointmentStatus.COMPLETED
                || appointment.getId() == null) {
            return;
        }
        List<com.example.hms.model.Encounter> visits =
            encounterRepository.findByAppointmentIdIn(List.of(appointment.getId()));
        if (visits.isEmpty()) {
            return;
        }
        boolean seen = visits.stream()
            .anyMatch(v -> v.getStatus() == com.example.hms.enums.EncounterStatus.COMPLETED);
        if (!seen) {
            com.example.hms.enums.EncounterStatus open = visits.get(0).getStatus();
            throw new BusinessException("appointment.complete.visitNotCompleted", com.example.hms.enums.EncounterStatus.labelOf(open));
        }
    }

    /* =======================
       Helpers
       ======================= */

    private User getUserOrThrow(String username) {
        return userRepository.findByUsername(username)
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_BY_USERNAME_KEY, username));
    }

    /**
     * Active hospital IDs the user is assigned to (global roles return empty set and are handled by bypass checks).
     */
    private Set<UUID> getUserHospitalIds(User user) {
        Set<UUID> hospitals = assignmentRepository.findAllByUserId(user.getId()).stream()
            .filter(a -> Boolean.TRUE.equals(a.getActive()))
            .map(UserRoleHospitalAssignment::getHospital)
            .filter(Objects::nonNull)
            .map(Hospital::getId)
            .collect(Collectors.toSet());

        if (log.isDebugEnabled()) {
            log.debug("resolveScope → active hospital assignments for {}: {}", user.getUsername(), hospitals);
        }

        return hospitals;
    }

    /** Holds any of {@link #STAFF_BOOKING_ROLES}, by the same active-assignment rule as {@link #hasRole}. */
    private boolean isStaffBooker(User user) {
        if (user == null) {
            return false;
        }
        List<UserRoleHospitalAssignment> assignments = assignmentRepository.findAllByUserId(user.getId());
        return STAFF_BOOKING_ROLES.stream().anyMatch(code -> EffectiveRoles.holds(user, assignments, code));
    }

    private boolean hasRole(User user, String roleCode) {
        if (user == null) {
            log.warn("hasRole() check failed: user is null");
            return false;
        }

        // Same rule as sign-in (EffectiveRoles): only an ACTIVE assignment
        // grants a governed role, and a leftover user-level ROLE_PATIENT on a
        // staff account never narrows a receptionist's search to their own
        // patient appointments (QA D74, D132).
        return EffectiveRoles.holds(user, assignmentRepository.findAllByUserId(user.getId()), roleCode);
    }

    /**
     * QA D351: the booked reason and notes. The reason was never stored on a
     * staff booking, so the reception queue and the doctor's worklist fell
     * back to the chief complaint triage recorded.
     */
    static void applyBookingText(Appointment appointment, AppointmentRequestDTO request) {
        appointment.setNotes(request.getNotes());
        appointment.setReason(request.getReason());
    }

    /* =======================
       CREATE
       ======================= */

    @Override
    @Transactional
    public AppointmentSummaryDTO createAppointment(AppointmentRequestDTO request, Locale locale, String username) {
        User currentUser = getUserOrThrow(username);

        // Authorization: staff book for any patient registered at the booking
        // hospital; a pure patient books only for themselves (QA D823: one list
        // for every staff booking role, so a midwife is not taken for a patient).
        boolean isStaffOrAdmin = isStaffBooker(currentUser);

        // --- Patient resolution (falls back to authenticated user) ---
        // A pure patient books only for themselves. Naming anyone else answers
        // exactly as naming an unknown patient does — the same 404 and message
        // for that identifier — where it used to be a 403 for a real patient
        // beside a 404 for a made-up one, which told a patient which ids,
        // usernames and emails exist.
        // QA D824: a staff booking names its patient by id. It used to fall
        // back to the CALLER's own patient record when patientId was absent,
        // so a receptionist whose account was (wrongly) linked to a patient
        // row booked that patient without choosing anyone.
        final Patient patient = isStaffOrAdmin
            ? resolvePatientForStaffBooking(request)
            : resolveOwnPatientForBooking(request, currentUser);

        // --- Hospital resolution (single block) ---
        final Hospital hospital = resolveHospital(request);

        // auth scope
        requireHospitalScope(currentUser, hospital.getId(), locale);

        // QA D401: staff book into the hospital's own schedule, so the patient
        // must be registered there; otherwise the same 404 as an unknown id
        // (the booking response used to hand back the patient's name and phone).
        if (isStaffOrAdmin) {
            patientRegistrationGuard.requireRegisteredAt(patient.getId(), hospital.getId());
        }
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        patientRegistrationGuard.refuseDeactivatedRegistration(patient.getId(), hospital.getId());

        var bookingIdentity = com.example.hms.service.support.AppointmentBookingIdentity.staff(
            currentUser.getId(), patient.getId(), hospital.getId(), request);
        var replay = bookingIdentity.replay(appointmentRepository);
        if (replay.isPresent()) {
            return bookingSummary(replay.get());
        }

        // --- Staff resolution ---
        final Staff staff = resolveStaff(request, hospital.getId());

        // staff must belong to hospital
        if (!staff.getHospital().getId().equals(hospital.getId())) {
            throw new AccessDeniedException("Staff does not belong to selected hospital");
        }
        // QA r111 P3-01: a practitioner who has left is not booked.
        ActivePractitionerGuard.require(staff, FIELD_STAFF_ID);

        // --- Department resolution ---
        final Department department = resolveDepartment(request, hospital, staff);

        // --- Staff role assignment in this hospital ---
        final UserRoleHospitalAssignment assignment = assignmentRepository
            .findActiveStaffAssignment(staff.getUser().getId(), hospital.getId())
            .stream().findFirst()
            .orElseThrow(() -> new BusinessException(STAFF_ASSIGNMENT_MISSING_KEY));

        // --- Time validations ---
        // QA D1060: the slot rules decide how long the visit lasts (the generated
        // slot, else the session template's slot length, else 30 minutes). An
        // end time in the request is ignored: a patient booked a clinician's
        // whole day through this endpoint.
        requireBookingStart(request);
        LocalTime endTime = slotPolicy.endFor(staff.getId(), request.getAppointmentDate(), request.getStartTime());
        LocalDateTime requestedStart = LocalDateTime.of(request.getAppointmentDate(), request.getStartTime());
        LocalDateTime requestedEnd = LocalDateTime.of(request.getAppointmentDate(), endTime);
        // QA D1473: an overbook reason does not make a time already gone a booking.
        requireNotAlreadyPast(requestedStart, hospital);
        // QA D1063: a slot held for a waitlist offer is not given to anyone else.
        slotPolicy.requireNoLiveHold(staff.getId(), requestedStart, requestedEnd);

        // Serialize the existing overlap check with other bookings for this clinician, and with a deactivation:
        // under the lock, the practitioner is checked again as the database has them now (review of #1732).
        ActivePractitionerGuard.requireUnderLock(staffRepository, staff, hospital.getId(), FIELD_STAFF_ID);
        requireClinicianFreeForBooking(staff, request, requestedStart, requestedEnd, locale);

        // QA D1429: staff may book outside a published free slot, with a reason; a
        // patient reaching this endpoint books a published free slot, like on the portal.
        com.example.hms.model.scheduling.AppointmentSlot patientSlot = null;
        if (!isStaffOrAdmin) {
            patientSlot = slotPolicy.requirePublishedFreeSlot(staff.getId(), requestedStart, hospital.getId(), null);
            AppointmentSlotRules.requirePatientBookable(requestedStart, requestedEnd, nowAt(hospital));
        }
        String overbookReason = isStaffOrAdmin
            ? slotPolicy.overbookReasonOffSlot(staff.getId(), requestedStart, hospital.getId(), request.getOverbookReason())
            : null;

        // --- Create only scheduling data ---
        Appointment appointment = new Appointment();
        appointment.setPatient(patient);
        appointment.setStaff(staff);
        appointment.setHospital(hospital);
        appointment.setDepartment(department);
        appointment.setAppointmentDate(request.getAppointmentDate());
        appointment.setStartTime(request.getStartTime());
        appointment.setEndTime(endTime);
        applyBookingText(appointment, request);
    // QA D1429: a patient books a live visit, as on the portal: a dead one must not take a slot nobody frees.
    AppointmentStatus status = isStaffOrAdmin
        ? Optional.ofNullable(request.getStatus()).orElse(AppointmentStatus.SCHEDULED)
        : AppointmentStatus.SCHEDULED;
    appointment.setStatus(status);
        // QA D1126: a booking written straight as CANCELLED or NO_SHOW needs its reason too.
        appointment.setStatusReason(requireStatusReason(status, request.getStatusReason()));
        appointment.setCreatedBy(currentUser);
        appointment.setAssignment(assignment);
        appointment.setOverbookReason(overbookReason);

        bookingIdentity.stamp(appointment);
        Appointment saved = appointmentRepository.save(appointment);
        appointmentRepository.flush();
        if (patientSlot != null) {
            slotPolicy.takeSlot(patientSlot, saved);
        }
        CommittedActivityAudit.booked(auditEventLogService, saved);
        // V312: the booking confirmation SMS (sent by the ledger, after commit).
        if (notificationLedger != null) {
            notificationLedger.confirmBooking(saved);
        }
        // QA D985: the recall this visit answers is now scheduled.
        if (recallService != null && AppointmentStatus.holdsSlot(saved.getStatus())) {
            recallService.scheduleOpenRecallFor(saved, request.getRecallId());
        }

        // Outbound webhooks (Tier 2 item 45): thin id-reference only. The
        // publisher defers to AFTER COMMIT and enqueues in its own
        // transaction - it can never fail or roll back this booking, and
        // never emits for a booking that rolled back.
        webhookPublisher.publish(hospital.getId(), WebhookEventType.APPOINTMENT_BOOKED,
            WEBHOOK_RESOURCE_APPOINTMENT, saved.getId());

        // Send confirmation email to patient (QA D2201: unless they turned appointment e-mails off).
        // Phone-first patients have no email, and a notification failure must never roll back the
        // booking itself.
        emailPatientAboutAppointment(saved, PatientNotificationEvent.APPOINTMENT_CONFIRMATION);

        return bookingSummary(saved);
    }

    private static void requireBookingStart(AppointmentRequestDTO request) {
        if (request.getStartTime() == null || request.getAppointmentDate() == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_START_TIME, "appointment.timeRange.invalid");
        }
    }

    private AppointmentSummaryDTO bookingSummary(Appointment saved) {
        // Return the same shape for a creation and a replay.
        Patient p = saved.getPatient();
        Staff s = saved.getStaff();
        Department d = saved.getDepartment();
        Hospital h = saved.getHospital();
        return AppointmentSummaryDTO.builder()
            .id(saved.getId())
            .status(saved.getStatus())
            .appointmentDate(saved.getAppointmentDate())
            .startTime(saved.getStartTime())
            .endTime(saved.getEndTime())
            .patientId(p.getId())
            .patientName(p.getFullName())
            .patientEmail(p.getEmail())
            .patientPhone(p.getPhoneNumberPrimary())
            .staffId(s.getId())
            .staffName(s.getUser().getFirstName() + " " + s.getUser().getLastName())
            .staffEmail(s.getUser().getEmail())
            .departmentId(d.getId())
            .departmentName(d.getName())
            .departmentPhone(d.getPhoneNumber())
            .departmentEmail(d.getEmail())
            .hospitalId(h.getId())
            .hospitalName(h.getName())
            .hospitalAddress(h.getAddress())
            .hospitalPhone(h.getPhoneNumber())
            .hospitalEmail(h.getEmail())
            .notes(saved.getNotes())
            .build();
    }

    /* ------- small private helpers to keep createAppointment tidy ------- */

    /**
     * The patient a staff member books for: the one named by {@code patientId},
     * and nobody else. Never the caller's own patient record (QA D824), and
     * never a username or an e-mail fragment, whose "contains" match picked
     * whichever patient came first.
     */
    private Patient resolvePatientForStaffBooking(AppointmentRequestDTO request) {
        if (request.getPatientId() == null) {
            throw new FieldBusinessException("patientId", "appointment.patient.required");
        }
        return resolvePatient(request.getPatientId());
    }

    /**
     * Unscoped on purpose: multi-hospital patients have Patient.hospitalId set
     * to the FIRST hospital, so the tenant-scoped findById misses them when
     * accessed from a different hospital context. The registration guard then
     * scopes a staff booking to the booking hospital.
     */
    private Patient resolvePatient(UUID patientId) {
        return patientRepository.findByIdUnscoped(patientId)
            .orElseThrow(() -> new ResourceNotFoundException("patient.notfound", patientId));
    }

    /**
     * The patient a pure patient books for: themselves. Each way of naming a
     * patient answers a foreign one exactly as {@link #resolvePatient} answers
     * one that does not exist, and asks ownership before loading anything a
     * made-up identifier would not also reach.
     */
    private Patient resolveOwnPatientForBooking(AppointmentRequestDTO request, User currentUser) {
        if (request.getPatientId() != null) {
            if (!patientRepository.existsByIdAndUserId(request.getPatientId(), currentUser.getId())) {
                throw new ResourceNotFoundException("patient.notfound", request.getPatientId());
            }
            return resolvePatient(request.getPatientId());
        }
        if (request.getPatientUsername() != null) {
            if (!request.getPatientUsername().equalsIgnoreCase(currentUser.getUsername())) {
                throw new ResourceNotFoundException(USER_NOT_FOUND_BY_USERNAME_KEY, request.getPatientUsername());
            }
            return ownPatientRecord(currentUser, request.getPatientUsername());
        }
        if (request.getPatientEmail() != null) {
            // QA round 16 residual #13 (class): a family can share an email, so the
            // first match may be a relative's record; only the caller's own counts.
            Patient named = patientRepository.findByEmailContainingIgnoreCase(request.getPatientEmail())
                .stream()
                .filter(p -> p.getUser() != null && currentUser.getId().equals(p.getUser().getId()))
                .findFirst().orElse(null);
            if (named == null) {
                throw new ResourceNotFoundException("patient.notFoundByIdentifier", request.getPatientEmail());
            }
            return named;
        }
        // No patient named (the mobile and patient-portal clients): the
        // caller's own record -- for a patient only. Any other caller that
        // reaches here (a role outside the staff list) names its patient.
        if (!hasRole(currentUser, ROLE_PATIENT_CODE)) {
            throw new FieldBusinessException("patientId", "appointment.patient.required");
        }
        return ownPatientRecord(currentUser, currentUser.getUsername());
    }

    /** The patient row linked to the caller's own account. */
    private Patient ownPatientRecord(User currentUser, String named) {
        return patientRepository.findByUserId(currentUser.getId())
            .orElseThrow(() -> new ResourceNotFoundException(PATIENT_NOT_FOUND_FOR_USER_KEY, named));
    }

    /**
     * The booking hospital, by id, code or name. A provider facility answers
     * exactly as an unknown one: nobody books an appointment at a pharmacy or
     * laboratory (provider plan AC-11).
     */
    private Hospital resolveHospital(AppointmentRequestDTO request) {
        if (request.getHospitalId() != null) {
            return hospitalRepository.findClinicalById(request.getHospitalId())
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notfound", request.getHospitalId()));
        } else if (request.getHospitalCode() != null) {
            return hospitalRepository.findClinicalByCodeIgnoreCase(request.getHospitalCode())
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFoundByIdentifier", request.getHospitalCode()));
        } else if (request.getHospitalName() != null) {
            return hospitalRepository.findClinicalByNameIgnoreCase(request.getHospitalName())
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFoundByIdentifier", request.getHospitalName()));
        }
        throw new FieldBusinessException("hospitalId", "appointment.hospital.required");
    }

    private Staff resolveStaff(AppointmentRequestDTO request, UUID hospitalId) {
        if (request.getStaffId() != null) {
            return staffRepository.findById(request.getStaffId())
                .orElseThrow(() -> new ResourceNotFoundException("staff.notfound", request.getStaffId()));
        } else if (request.getStaffEmail() != null) {
            UUID userId = userRepository.findByEmail(request.getStaffEmail())
                .orElseThrow(() -> new ResourceNotFoundException("user.notFoundByEmail", request.getStaffEmail()))
                .getId();
            return com.example.hms.service.support.StaffRecords.at(staffRepository, userId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("staff.notFoundByIdentifier", request.getStaffEmail()));
        } else if (request.getStaffUsername() != null) {
            UUID userId = userRepository.findByUsername(request.getStaffUsername())
                .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_BY_USERNAME_KEY, request.getStaffUsername()))
                .getId();
            return com.example.hms.service.support.StaffRecords.at(staffRepository, userId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("staff.notFoundByIdentifier", request.getStaffUsername()));
        }
        throw new FieldBusinessException(FIELD_STAFF_ID, "appointment.staff.required");
    }

    private Department resolveDepartment(AppointmentRequestDTO request, Hospital hospital, Staff staff) {
        // 1. Explicit departmentId in the request
        if (request.getDepartmentId() != null) {
            // Only a department of the appointment's hospital: a caller-supplied
            // id from another hospital is "not found", not a cross-tenant link.
            return departmentRepository.findById(request.getDepartmentId())
                .filter(d -> d.getHospital() != null && hospital.getId().equals(d.getHospital().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("department.notFound", request.getDepartmentId()));
        }
        // 2. departmentCode in the request
        if (request.getDepartmentCode() != null) {
            return departmentRepository.findByHospitalIdAndCodeIgnoreCase(hospital.getId(), request.getDepartmentCode())
                .orElseThrow(() -> new ResourceNotFoundException("department.notFoundByIdentifier", request.getDepartmentCode()));
        }
        // 3. departmentName in the request
        if (request.getDepartmentName() != null) {
            return departmentRepository.findByHospitalIdAndNameIgnoreCase(hospital.getId(), request.getDepartmentName())
                .orElseThrow(() -> new ResourceNotFoundException("department.notFoundByIdentifier", request.getDepartmentName()));
        }
        // 4. Staff's own department (doctors/nurses usually have one)
        if (staff.getDepartment() != null) {
            return staff.getDepartment();
        }
        // 5. No department named and the clinician has none: refuse (QA D99).
        //    This used to file the booking under the hospital's FIRST
        //    department (alphabetically, e.g. the laboratory), a silent and
        //    wrong placement the patient's chart then carried.
        throw new com.example.hms.exception.FieldBusinessException("departmentId", "appointment.department.required");
    }


    /**
     * QA D1018: the department an edit files the visit under. A department the
     * request names wins (same lookup as a booking, scoped to the hospital);
     * a visit moved to another hospital is filed as a new booking would be; a
     * visit moved to another clinician who has a department follows them;
     * otherwise it stays where it was.
     */
    private Department resolveDepartmentForEdit(AppointmentRequestDTO request, Hospital hospital, Staff staff,
                                                Appointment existing) {
        boolean named = request.getDepartmentId() != null || request.getDepartmentCode() != null
            || request.getDepartmentName() != null;
        UUID oldStaffId = existing.getStaff() != null ? existing.getStaff().getId() : null;
        UUID oldHospitalId = existing.getHospital() != null ? existing.getHospital().getId() : null;
        boolean staffChanged = oldStaffId != null && !oldStaffId.equals(staff.getId());
        boolean hospitalChanged = oldHospitalId != null && !oldHospitalId.equals(hospital.getId());
        // A visit moved to another hospital never keeps the old hospital's department.
        if (named || hospitalChanged) {
            return resolveDepartment(request, hospital, staff);
        }
        if (staffChanged && staff.getDepartment() != null) {
            return staff.getDepartment();
        }
        return existing.getDepartment();
    }

    /* =======================
       UPDATE
       ======================= */

    @Override
    @Transactional
    public AppointmentResponseDTO updateAppointment(UUID id, AppointmentRequestDTO request, Locale locale, String username) {
        User currentUser = getUserOrThrow(username);

        Appointment existing = appointmentRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, id));

        requireCompleteEdit(request);

        requireAppointmentVisible(currentUser, existing);
        // QA D788: the edit form is the other road to COMPLETED; refused as the
        // status action refuses it, before anything else is looked up.
        requireVisitCompletedBeforeAppointment(existing, request.getStatus());

        Patient patient = patientRepository.findById(request.getPatientId())
            .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", request.getPatientId()));

        Staff staff = staffRepository.findById(request.getStaffId())
            .orElseThrow(() -> new ResourceNotFoundException("staff.notFound", request.getStaffId()));

        Hospital hospital = hospitalRepository.findClinicalById(request.getHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", request.getHospitalId()));

        if (!staff.getHospital().getId().equals(hospital.getId())) {
            throw new AccessDeniedException("Staff does not belong to selected hospital");
        }
        boolean moved = movesTheVisit(request, existing, staff);
        // QA D4220: a visit that is over is not moved; refused before any slot is looked at.
        requireOpenToBeMoved(existing, request, moved,
            request.getStatus() != null && request.getStatus() != existing.getStatus());
        // QA r111 P3-01: a visit is scheduled with a practitioner who has left neither by handing it to them nor by
        // moving it to another date or time with them (review of #1732, round 14: a visit kept with a disabled
        // practitioner could be re-dated into the future, outside reception's « à réaffecter » list). An edit that
        // keeps the date, time and practitioner stays open (notes, status, cancelling: how the desk handles it).
        // Under the practitioner's lock, read fresh: a deactivation finishing meanwhile is seen (review of #1732).
        // Review of #1734: another patient is new work for the practitioner too, even at the same date and time.
        boolean samePatient = existing.getPatient() != null && patient.getId() != null
            && patient.getId().equals(existing.getPatient().getId());
        boolean newWork = moved || !samePatient;
        if (newWork) {
            ActivePractitionerGuard.requireUnderLock(staffRepository, staff, hospital.getId(), FIELD_STAFF_ID);
        }
        // QA D401: an update may move the appointment to another hospital or
        // patient; the patient must be registered where it lands.
        patientRegistrationGuard.requireRegisteredAt(patient.getId(), hospital.getId());

        // Review of #1732: a visit kept at its date, time, practitioner, patient and hospital keeps the assignment it
        // was booked under. A deactivation retires that assignment, and the desk must still note or cancel the visit.
        boolean keptInPlace = !newWork && existing.getAssignment() != null && existing.getHospital() != null
            && hospital.getId().equals(existing.getHospital().getId());
        UserRoleHospitalAssignment assignment = keptInPlace
            ? existing.getAssignment()
            : assignmentRepository
                .findActiveStaffAssignment(staff.getUser().getId(), hospital.getId())
                .stream()
                .findFirst()
                .orElseThrow(() -> new BusinessException(STAFF_ASSIGNMENT_MISSING_KEY));

        // QA D1060: the slot rules set the length. A visit kept at its date,
        // start and clinician keeps its own end (an edit of the notes or the
        // status never re-times it); a moved one takes the slot length where
        // it lands. The end time in the request is ignored.
        request.setEndTime(moved || existing.getEndTime() == null
            ? slotPolicy.endFor(staff.getId(), request.getAppointmentDate(), request.getStartTime())
            : existing.getEndTime());
        LocalDateTime requestedStart = LocalDateTime.of(request.getAppointmentDate(), request.getStartTime());
        LocalDateTime requestedEnd = LocalDateTime.of(request.getAppointmentDate(), request.getEndTime());
        if (moved) {
            // QA D1063: nor is it moved onto a slot held for a waitlist offer.
            slotPolicy.requireNoLiveHold(staff.getId(), requestedStart, requestedEnd);
        }

        // Review of #1732: the schedule is checked where the visit lands; one kept at its time was checked when booked
        // (and a practitioner who left is never "available", which made their visits uneditable).
        if (!keptInPlace) {
            // Nor is a visit moved into the clinician's approved leave (one already inside it stays as it is).
            slotPolicy.requireNotOnApprovedLeave(staff, hospital.getId(), requestedStart, requestedEnd, FIELD_STAFF_ID);
            requireStaffScheduledForEdit(staff, request, requestedStart, locale);
        } else {
            requireNoLeaveToTakeTheTimeBack(existing, request.getStatus());
        }
        requireNoConflictForEdit(id, existing, staff, request, requestedStart, requestedEnd, locale);
        // QA D1429: a move outside a published free slot needs its reason, and a move
        // onto one drops the old reason; an edit that keeps the time keeps what is there.
        String overbookReason = moved
            ? slotPolicy.overbookReasonOffSlot(staff.getId(), requestedStart, hospital.getId(), request.getOverbookReason())
            : existing.getOverbookReason();

        // Capture old schedule before mapper overwrites fields
        LocalDate   oldDate  = existing.getAppointmentDate();
        LocalTime   oldStart = existing.getStartTime();
        LocalTime   oldEnd   = existing.getEndTime();
        UUID        oldStaffId = existing.getStaff() != null ? existing.getStaff().getId() : null;

        // The update path used to write request.getStatus() straight onto the
        // entity with no transition check at all, while
        // confirmOrCancelAppointment validated every move. That asymmetry is
        // how the reschedule modal parked appointments in RESCHEDULED — a
        // status the state machine says must be passed through, reached by a
        // route that never consulted the state machine. A rule enforced on one
        // of two write paths is not a rule.
        AppointmentStatus statusBefore = existing.getStatus();
        requireValidStatusChange(statusBefore, request.getStatus());
        boolean statusMoved = request.getStatus() != null && request.getStatus() != statusBefore;
        if (statusMoved && STATUSES_THAT_KEEP_A_VISIT_LIVE.contains(request.getStatus())) {
            com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        }
        if (statusMoved) {
            // The same temporal guard as the status action (review round 8).
            // Both the visit's own time and the time it is moved to must have
            // started: one PUT cannot move a future visit into the past and mark
            // it a no-show in the same breath (review round 15).
            requireStartedFor(request.getStatus(),
                LocalDateTime.of(existing.getAppointmentDate(), existing.getStartTime()), hospital);
            requireStartedFor(request.getStatus(), requestedStart, hospital);
        }
        if (!request.getAppointmentDate().equals(existing.getAppointmentDate())
                || !request.getStartTime().equals(existing.getStartTime())) {
            // QA D1473: nor is a visit moved to a time already gone (after the status judgement
            // above, which names the worse fault first). Giving a visit under way to another
            // clinician keeps its time, and stays possible.
            requireNotAlreadyPast(requestedStart, hospital);
            com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
            // QA D1476: nor moved on for a registration the desk deactivated; keeping its time,
            // it can still take a note, another clinician or a cancellation.
            patientRegistrationGuard.refuseDeactivatedRegistration(patient.getId(), hospital.getId());
        }
        // QA D1126: the edit form drops a visit only with a reason, like the status action.
        String statusReason = statusMoved ? requireStatusReason(request.getStatus(), request.getStatusReason()) : null;

        // QA D1018 / D923: the department is part of the edit. The PUT used to
        // answer 200 and keep the old one, so a visit moved to a paediatrician
        // stayed filed under general medicine. Resolved after the status
        // checks, so their refusals come first as before.
        Department department = resolveDepartmentForEdit(request, hospital, staff, existing);
        boolean handedOver = existing.getStaff() == null || !existing.getStaff().getId().equals(staff.getId());
        appointmentMapper.updateAppointmentFromDto(request, existing, patient, staff, hospital);
        // QA r111 P3-01: a visit flagged "to reassign" leaves the list once it has another practitioner or is dropped.
        if (handedOver || !AppointmentStatus.holdsSlot(existing.getStatus())) {
            clearReassignment(existing);
        }
        existing.setDepartment(department);
        existing.setAssignment(assignment);
        existing.setOverbookReason(overbookReason);
        existing.setUpdatedAt(LocalDateTime.now());
        if (statusMoved) {
            existing.setStatusReason(statusReason);
        }

        // QA D923: flush BEFORE the refresh. refresh() reloads the row from the
        // database, so refreshing an entity whose edits were still only in the
        // persistence context threw every edit away: the PUT answered 200 with
        // the old date, time and notes, and nothing was written.
        Appointment saved = appointmentRepository.saveAndFlush(existing);
        entityManager.refresh(saved);
        if (statusMoved) {
            afterEditMovedStatus(saved);
        }
        if (moved) {
            CommittedActivityAudit.edited(auditEventLogService, saved, currentUser);
        }

        // QA D1013 (sibling): a visit moved off the inventory slot it was
        // booked from, or to another clinician, frees that slot; it used to
        // stay BOOKED for an appointment that was no longer there.
        boolean leftItsSlot = !saved.getAppointmentDate().equals(oldDate)
            || !saved.getStartTime().equals(oldStart)
            || !saved.getEndTime().equals(oldEnd)
            || !Objects.equals(oldStaffId, staff.getId());
        if (leftItsSlot) {
            slotInventoryService.releaseForAppointment(saved.getId());
        }

        // Outbound webhooks (Tier 2 item 45): a moved visit is a reschedule
        // regardless of which write path moved it.
        publishRescheduleIfMoved(saved, oldDate, oldStart, oldEnd);

        sendRescheduleEmailIfMoved(saved, oldDate, oldStart, oldEnd);

        return appointmentMapper.toAppointmentResponseDTO(saved);
    }

    /** The clinician's schedule covers the start, and no visit holding its slot overlaps it. */
    private void requireClinicianFreeForBooking(Staff staff, AppointmentRequestDTO request, LocalDateTime requestedStart,
                                                LocalDateTime requestedEnd, Locale locale) {
        // Approved leave blocks every new booking, on or off the slots, with or without an overbooking reason.
        slotPolicy.requireNotOnApprovedLeave(staff, staff.getHospital().getId(), requestedStart, requestedEnd,
            "appointmentDate");
        // schedule check
        if (!staffAvailabilityService.isStaffAvailable(staff.getId(), requestedStart)) {
            throw new com.example.hms.exception.FieldBusinessException("appointmentDate", "appointment.staff.unavailable.schedule",
                staff.getId(), DisplayDates.date(request.getAppointmentDate(), LocaleContextHolder.getLocale()), DisplayDates.time(request.getStartTime(), LocaleContextHolder.getLocale()));
        }

        // overlap check
        // QA D937: a cancelled booking or a no-show frees its slot.
        boolean hasConflict = AppointmentSlotRules.overlapsHeldSlot(
            com.example.hms.service.support.ClinicianBookings.toBook(staffRepository, appointmentRepository, staff.getId(), request.getAppointmentDate(), null),
            null, requestedStart, requestedEnd);
        if (hasConflict) {
            // QA D1367 (round 31): the time the slot is held at is named, so the form marks it.
            throw new com.example.hms.exception.FieldBusinessException(FIELD_START_TIME, "appointment.staff.unavailable",
                staff.getId(), DisplayDates.date(request.getAppointmentDate(), LocaleContextHolder.getLocale()), DisplayDates.time(request.getStartTime(), LocaleContextHolder.getLocale()), DisplayDates.time(requestedEnd.toLocalTime(), LocaleContextHolder.getLocale()));
        }
    }

    /**
     * QA D1473: the desk may overbook, not book the past: today 02:30 at 06:05 was accepted
     * with a reason, and could be marked a no-show at once. Judged to the minute on the
     * hospital's clock, so the minute the desk reads on the wall is still bookable.
     */
    private static void requireNotAlreadyPast(LocalDateTime start, Hospital hospital) {
        if (isAlreadyPast(start, hospital)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_START_TIME, "portal.booking.pastTime");
        }
    }

    private static boolean isAlreadyPast(LocalDateTime start, Hospital hospital) {
        return start.isBefore(nowAt(hospital).truncatedTo(java.time.temporal.ChronoUnit.MINUTES));
    }

    /** The visit being moved keeps its time: only another clinician is asked about, not the past. */
    private boolean keepsItsTime(UUID movedAppointmentId, java.time.LocalDate date, java.time.LocalTime time,
                                 Hospital hospital) {
        return movedAppointmentId != null && appointmentRepository.findById(movedAppointmentId)
            // The id comes from the request: another hospital's visit answers as no visit.
            .filter(moved -> moved.getHospital() != null && hospital.getId().equals(moved.getHospital().getId()))
            .filter(moved -> date.equals(moved.getAppointmentDate()) && time.equals(moved.getStartTime()))
            .isPresent();
    }

    /** The visit being edited stays at its date and time with the clinician it already has. */
    private boolean keepsItsPlace(UUID movedAppointmentId, UUID staffId, java.time.LocalDate date,
                                  java.time.LocalTime time, Hospital hospital) {
        return movedAppointmentId != null && appointmentRepository.findById(movedAppointmentId)
            .filter(moved -> moved.getHospital() != null && hospital.getId().equals(moved.getHospital().getId()))
            .filter(moved -> moved.getStaff() != null && staffId.equals(moved.getStaff().getId()))
            .filter(moved -> date.equals(moved.getAppointmentDate()) && time.equals(moved.getStartTime()))
            .isPresent();
    }

    /**
     * QA D1474: what the booking would say about this time, asked while the desk types, so it
     * is told at once rather than after writing an overbook reason: the same past, schedule and
     * overlap rules as {@link #createAppointment}. Null when the time can be booked (with or
     * without a reason, which {@code isOffSlot} on the form asks about).
     */
    @Override
    @Transactional(readOnly = true)
    public String bookingTimeRefusal(UUID staffId, java.time.LocalDate date, java.time.LocalTime time,
                                     UUID movedAppointmentId, Locale locale, String username) {
        Staff staff = timeCheckStaff(staffId, username);
        Hospital hospital = staff.getHospital();
        if (!ActivePractitionerGuard.isActive(staff)) {
            return messageSource.getMessage(ActivePractitionerGuard.INACTIVE_KEY,
                new Object[] {ActivePractitionerGuard.displayName(staff)}, locale);
        }
        LocalTime endTime = slotPolicy.endFor(staffId, date, time);
        LocalDateTime start = LocalDateTime.of(date, time);
        LocalDateTime end = LocalDateTime.of(date, endTime);
        if (isAlreadyPast(start, hospital) && !keepsItsTime(movedAppointmentId, date, time, hospital)) {
            return messageSource.getMessage("portal.booking.pastTime", null, locale);
        }
        Object[] args = {staffId, DisplayDates.date(date, locale), DisplayDates.time(time, locale),
            DisplayDates.time(endTime, locale)};
        // A visit left where it is, with its clinician, is not new work: the edit does not ask the schedule or
        // the leave again (a leave approved after it was booked leaves it as it is), as the save does not.
        if (!keepsItsPlace(movedAppointmentId, staffId, date, time, hospital)) {
            if (slotPolicy.onApprovedLeave(staffId, hospital.getId(), start, end)) {
                return messageSource.getMessage(
                    com.example.hms.service.scheduling.AppointmentSlotPolicy.ON_APPROVED_LEAVE_KEY,
                    new Object[] {ActivePractitionerGuard.displayName(staff)}, locale);
            }
            if (!staffAvailabilityService.isStaffAvailable(staffId, start)) {
                return messageSource.getMessage("appointment.staff.unavailable.schedule", args, locale);
            }
        }
        boolean taken = AppointmentSlotRules.overlapsHeldSlot(
            com.example.hms.service.support.ClinicianBookings.onDay(appointmentRepository, staffId, date, movedAppointmentId), movedAppointmentId, start, end);
        return taken ? messageSource.getMessage("appointment.staff.unavailable", args, locale) : null;
    }

    /** The clinician a time check is about, when the request acts at their hospital. */
    private Staff timeCheckStaff(UUID staffId, String username) {
        User currentUser = getUserOrThrow(username);
        Staff staff = staffRepository.findById(staffId)
            .orElseThrow(() -> new ResourceNotFoundException("staff.notfound", staffId));
        // A clinician of another hospital answers as an unknown one: this read names no one's existence.
        // Follow-up to #1752: the hospital the request acts at, for every caller. The reasons a time is refused are
        // that hospital's own, so a super-admin who selected another one, or none, is not told them.
        if (!hasHospitalAccess(currentUser, staff.getHospital().getId())
            || !com.example.hms.service.scheduling.AppointmentSlotPolicy.actsAt(staff.getHospital().getId())) {
            throw new ResourceNotFoundException("staff.notfound", staffId);
        }
        return staff;
    }

    /**
     * QA R115-P3-06: the slot at this time was closed by hand, and why, in the reader's language; null when it
     * was not. Asked with {@link #bookingTimeRefusal} while the desk types: such a slot can still be overbooked
     * with a reason, and the desk reads that it was closed before it confirms. Staff only (the controller's
     * roles), within the caller's hospital: the closing reason is never part of a patient's answer.
     */
    @Override
    @Transactional(readOnly = true)
    public String closedSlotNotice(UUID staffId, java.time.LocalDate date, java.time.LocalTime time, Locale locale,
                                   String username) {
        Staff staff = timeCheckStaff(staffId, username);
        if (!ActivePractitionerGuard.isActive(staff)) {
            return null; // refused outright by bookingTimeRefusal: there is nothing to overbook
        }
        LocalDateTime start = LocalDateTime.of(date, time);
        if (slotPolicy.onApprovedLeave(staffId, staff.getHospital().getId(), start,
                LocalDateTime.of(date, slotPolicy.endFor(staffId, date, time)))) {
            return null; // refused outright too: a leave is not overbooked
        }
        return slotPolicy.closedSlotNotice(staffId, start, staff.getHospital().getId())
            .map(notice -> messageSource.getMessage(notice.messageKey(), notice.arguments(), locale))
            .orElse(null);
    }

    private static void clearReassignment(Appointment appointment) {
        appointment.setNeedsReassignment(false);
        appointment.setReassignmentFlaggedAt(null);
    }

    private static LocalDateTime nowAt(Hospital hospital) {
        return com.example.hms.utility.HospitalCalendar.now(hospital);
    }

    /**
     * QA D1060: whether an edit moves the visit (another date, start or
     * clinician); a moved visit takes the slot length where it lands.
     */
    private static boolean movesTheVisit(AppointmentRequestDTO request, Appointment existing, Staff staff) {
        return !request.getAppointmentDate().equals(existing.getAppointmentDate())
            || !request.getStartTime().equals(existing.getStartTime())
            || existing.getStaff() == null || !staff.getId().equals(existing.getStaff().getId());
    }

    /**
     * QA D4220 (round 81): a visit that is over (cancelled, completed, missed,
     * failed) is history. An edit that leaves its status alone may still add a
     * note, but it no longer moves the visit to another date, time, clinician
     * or patient: the PUT used to answer 200 and re-date a cancelled or a
     * finished visit, which stayed cancelled or finished. The one road back is
     * a status move the state machine allows (a missed visit rebooked through
     * RESCHEDULED), judged by {@link #requireValidStatusChange}.
     */
    private static void requireOpenToBeMoved(Appointment existing, AppointmentRequestDTO request,
                                             boolean moved, boolean statusMoved) {
        AppointmentStatus current = existing.getStatus();
        if (statusMoved || current == null || !CLOSED_TO_MOVES.contains(current)) {
            return;
        }
        boolean otherPatient = existing.getPatient() != null
            && !existing.getPatient().getId().equals(request.getPatientId());
        boolean otherHospital = existing.getHospital() != null
            && !existing.getHospital().getId().equals(request.getHospitalId());
        if (moved || otherPatient || otherHospital) {
            throw new com.example.hms.exception.FieldBusinessException("appointmentDate",
                "appointment.edit.closedCannotMove", AppointmentStatus.labelOf(current));
        }
    }

    /** The clinician's schedule must cover the edited start. */
    private void requireStaffScheduledForEdit(Staff staff, AppointmentRequestDTO request,
                                              LocalDateTime requestedStart, Locale locale) {
        if (!staffAvailabilityService.isStaffAvailable(staff.getId(), requestedStart)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_STAFF_ID, "appointment.staff.unavailable.schedule",
                staff.getId(), DisplayDates.date(request.getAppointmentDate(), LocaleContextHolder.getLocale()), DisplayDates.time(request.getStartTime(), LocaleContextHolder.getLocale()));
        }
    }

    /**
     * QA D937: the appointment being moved, a cancelled booking and a
     * no-show never conflict. Nor does the edit itself when the visit
     * ends up not holding its slot (review round 9): a missed or cancelled
     * visit whose freed time was rebooked can still take a note or a cancel.
     */
    private void requireNoConflictForEdit(UUID id, Appointment existing, Staff staff, AppointmentRequestDTO request,
                                          LocalDateTime requestedStart, LocalDateTime requestedEnd, Locale locale) {
        AppointmentStatus resultingStatus = request.getStatus() != null ? request.getStatus() : existing.getStatus();
        boolean hasConflict = AppointmentStatus.holdsSlot(resultingStatus)
            && AppointmentSlotRules.overlapsHeldSlot(
                com.example.hms.service.support.ClinicianBookings.toBook(staffRepository, appointmentRepository, staff.getId(), request.getAppointmentDate(), id),
                id, requestedStart, requestedEnd);
        if (hasConflict) {
            // QA D1367 (round 31): the time the slot is held at is named, so the form marks it.
            throw new com.example.hms.exception.FieldBusinessException(FIELD_START_TIME, "appointment.staff.unavailable",
                staff.getId(), DisplayDates.date(request.getAppointmentDate(), LocaleContextHolder.getLocale()), DisplayDates.time(request.getStartTime(), LocaleContextHolder.getLocale()), DisplayDates.time(request.getEndTime(), LocaleContextHolder.getLocale()));
        }
    }

    /** Notify the patient when the date or time changed (treated as a reschedule). */
    private void sendRescheduleEmailIfMoved(Appointment saved, LocalDate oldDate,
                                            LocalTime oldStart, LocalTime oldEnd) {
        boolean dateChanged  = !saved.getAppointmentDate().equals(oldDate);
        boolean startChanged = !saved.getStartTime().equals(oldStart);
        boolean endChanged   = !saved.getEndTime().equals(oldEnd);
        if (dateChanged || startChanged || endChanged) {
            emailPatientAboutAppointment(saved, PatientNotificationEvent.APPOINTMENT_RESCHEDULED);
        }
    }

    /**
     * The appointment e-mail of {@code event} to the patient, through {@link
     * com.example.hms.service.notification.PatientMessageGate} (QA D2201): not sent, and traced,
     * when the patient turned appointment e-mails off. Never throws: a mail failure must not roll
     * back the booking or status change that asked for it.
     */
    private void emailPatientAboutAppointment(Appointment appointment, PatientNotificationEvent event) {
        Patient patient = appointment.getPatient();
        if (patient == null || patient.getEmail() == null || patient.getEmail().isBlank()) {
            return;
        }
        try {
            Staff staff = appointment.getStaff();
            Hospital hospital = appointment.getHospital();
            Locale mailLocale = patientLocaleResolver.resolve(patient, EmailService.DEFAULT_RECIPIENT_LOCALE);
            // QA D1710 class: the day in the patient's own way of writing it, never the ISO text.
            var mail = new com.example.hms.service.notification.PatientMessageGate.AppointmentMail(
                patient.getFullName(),
                hospital.getName(),
                staff.getUser().getFirstName() + " " + staff.getUser().getLastName(),
                DisplayDates.date(appointment.getAppointmentDate(), mailLocale),
                appointment.getStartTime().toString() + " - " + appointment.getEndTime().toString(),
                hospital.getEmail(),
                hospital.getPhoneNumber(),
                frontendBaseUrl + appointmentLinks.getReschedulePath() + appointment.getId(),
                frontendBaseUrl + appointmentLinks.getCancelPath() + appointment.getId(),
                mailLocale);
            patientMessageGate.appointmentEmail(patient,
                new com.example.hms.service.notification.PatientMessageGate.Notice(event, hospital.getId(),
                    appointment.getId()),
                mail);
        } catch (RuntimeException ex) {
            log.warn("Failed to send appointment {} email for {}: {}", event, appointment.getId(), ex.getMessage());
        }
    }

    /** Emits the item-45 reschedule event iff the schedule actually moved. */
    private void publishRescheduleIfMoved(Appointment saved, LocalDate oldDate,
                                          LocalTime oldStart, LocalTime oldEnd) {
        boolean moved = !saved.getAppointmentDate().equals(oldDate)
            || !saved.getStartTime().equals(oldStart)
            || !saved.getEndTime().equals(oldEnd);
        if (moved) {
            webhookPublisher.publish(saved.getHospital().getId(),
                WebhookEventType.APPOINTMENT_RESCHEDULED, WEBHOOK_RESOURCE_APPOINTMENT,
                saved.getId());
        }
    }

    /* =======================
       STATUS CHANGE
       ======================= */

    @Override
    @Transactional
    public AppointmentResponseDTO confirmOrCancelAppointment(UUID appointmentId, String action, String reason,
                                                             Locale locale, String username) {
        User currentUser = getUserOrThrow(username);
        Appointment appointment = appointmentRepository.findById(appointmentId)
            .orElseThrow(() -> new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, appointmentId));

        requireAppointmentVisible(currentUser, appointment);

        AppointmentStatus newStatus;
        switch (action.toLowerCase()) {
            case "confirm"    -> newStatus = AppointmentStatus.CONFIRMED;
            // Puts a RESCHEDULED appointment back into play. Reschedule now
            // lands on SCHEDULED directly, so this is for rows written before
            // that fix — without it they have a date, a time, and no action
            // anywhere in the product that can move them on.
            case "schedule"   -> newStatus = AppointmentStatus.SCHEDULED;
            case "cancel"     -> newStatus = AppointmentStatus.CANCELLED;
            case "complete"   -> newStatus = AppointmentStatus.COMPLETED;
            case "no_show"    -> newStatus = AppointmentStatus.NO_SHOW;
            case "pending"    -> newStatus = AppointmentStatus.PENDING;
            case "reschedule" -> newStatus = AppointmentStatus.RESCHEDULED;
            case "in_progress"-> newStatus = AppointmentStatus.IN_PROGRESS;
            case "fail"       -> newStatus = AppointmentStatus.FAILED;
            // QA D1374 (round 31): the query parameter is named.
            default -> throw new com.example.hms.exception.FieldBusinessException("action", "appointment.invalidAction", action);
        }

        // QA D1488: closing a dead patient's visit stays open; putting it back into play does not.
        if (STATUSES_THAT_KEEP_A_VISIT_LIVE.contains(newStatus)) {
            com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(appointment.getPatient());
        }

        // ── Validate status transition ──
        AppointmentStatus currentStatus = appointment.getStatus();
        requireNotCheckedInForCancel(currentStatus, newStatus);
        Set<AppointmentStatus> allowed = VALID_TRANSITIONS.getOrDefault(currentStatus, Set.of());
        if (!allowed.contains(newStatus)) {
            throw new BusinessException(INVALID_TRANSITION_KEY,
                AppointmentStatus.labelOf(currentStatus), AppointmentStatus.labelOf(newStatus));
        }
        requireVisitCompletedBeforeAppointment(appointment, newStatus);

        // ── Temporal guard: COMPLETED / NO_SHOW only after appointment start time ──
        requireStartedFor(newStatus, LocalDateTime.of(appointment.getAppointmentDate(), appointment.getStartTime()),
            appointment.getHospital());

        requireFreedSlotStillFree(appointment, currentStatus, newStatus);
        // QA D1126 / D1132: a cancel or a no-show needs the reason, and keeps it.
        String statusReason = requireStatusReason(newStatus, reason, "reason");

        appointment.setStatus(newStatus);
        appointment.setStatusReason(statusReason);
        // QA r111 P3-01: a cancelled or missed visit has nobody left to reassign.
        if (!newStatus.holdsSlot()) {
            clearReassignment(appointment);
        }
        appointmentRepository.save(appointment);

        // The appointment owns its slot (P3 #22): once the visit is cancelled
        // or moved, the slot goes back into circulation.
        // QA D937: a no-show frees its time like a cancel, in the inventory too.
        if (releasesSlotInventory(newStatus)) {
            slotInventoryService.releaseForAppointment(appointment.getId());
        }
        // QA D985: a recall scheduled with a visit that will not happen is open
        // again; one whose visit took place is fulfilled.
        followUpRecalls(appointment.getId(), newStatus);

        // Outbound webhooks (Tier 2 item 45).
        if (newStatus == AppointmentStatus.CANCELLED) {
            webhookPublisher.publish(appointment.getHospital().getId(),
                WebhookEventType.APPOINTMENT_CANCELLED, WEBHOOK_RESOURCE_APPOINTMENT, appointment.getId());
        } else if (newStatus == AppointmentStatus.RESCHEDULED) {
            webhookPublisher.publish(appointment.getHospital().getId(),
                WebhookEventType.APPOINTMENT_RESCHEDULED, WEBHOOK_RESOURCE_APPOINTMENT, appointment.getId());
        }

        // Email notification triggers (QA D2201: through the patient's channel choice). Phone-first
        // patients have no email, and a notification failure must never roll back the status change.
        PatientNotificationEvent statusMail = switch (newStatus) {
            case CONFIRMED -> PatientNotificationEvent.APPOINTMENT_CONFIRMATION;
            case RESCHEDULED -> PatientNotificationEvent.APPOINTMENT_RESCHEDULED;
            case CANCELLED -> PatientNotificationEvent.APPOINTMENT_CANCELLED;
            case COMPLETED -> PatientNotificationEvent.APPOINTMENT_COMPLETED;
            case NO_SHOW -> PatientNotificationEvent.APPOINTMENT_NO_SHOW;
            // No notification for remaining statuses (PENDING, IN_PROGRESS, FAILED)
            default -> null;
        };
        if (statusMail != null) {
            emailPatientAboutAppointment(appointment, statusMail);
        }

        return appointmentMapper.toAppointmentResponseDTO(appointment);
    }

    /* =======================
       GET BY ID
       ======================= */

    @Override
    @Transactional(readOnly = true)
    public AppointmentResponseDTO getAppointmentById(UUID id, Locale locale, String username) {
        User currentUser = getUserOrThrow(username);
        Appointment appointment = appointmentRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, id));

        // A patient caller reads only their own: another patient's appointment
        // answers exactly as a missing id does. Without this, the hospital
        // scope below admitted any appointment at a hospital where the patient
        // is registered.
        if (!subjectReadGuard.mayRead(PatientSubjectReaderRoles.APPOINTMENT_READS, appointment.getPatient())) {
            throw new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, appointment.getId());
        }

        if (!readsEveryHospital(currentUser)) {
            User patientAccount = appointment.getPatient().getUser();
            boolean isPatient = patientAccount != null && patientAccount.getId().equals(currentUser.getId());
            if (!isPatient && !hasHospitalAccess(currentUser, appointment.getHospital().getId())) {
                throw new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, appointment.getId());
            }
        }
    // On GET, return full details (existing mapping)
    return appointmentMapper.toAppointmentResponseDTO(appointment);
    }

    /* =======================
       LIST: scoped to user
       ======================= */

    @Override
    @Transactional(readOnly = true)
    public List<AppointmentResponseDTO> getAppointmentsForUser(String username, Locale locale) {
        User user = getUserOrThrow(username);

        if (readsEveryHospital(user)) {
            return appointmentRepository.findAllDistinct().stream()
                .map(appointmentMapper::toAppointmentResponseDTO)
                .toList();
        }

        if (readsOwnVisitsOnly(user)) {
            return patientRepository.findByUserId(user.getId())
                .map(patient -> appointmentRepository.findByPatient_Id(patient.getId()).stream()
                    .map(appointmentMapper::toAppointmentResponseDTO)
                    .toList())
                .orElse(List.of());
        }

        Set<UUID> hospitalScope = resolveHospitalScope(user);
        if (hospitalScope.isEmpty()) {
            return List.of();
        }

        return appointmentRepository.findAllByHospitalIdIn(hospitalScope).stream()
            .map(appointmentMapper::toAppointmentResponseDTO)
            .toList();
    }

    /* =======================
       DELETE
       ======================= */

    @Override
    @Transactional
    public void deleteAppointment(UUID id, Locale locale, String username) {
        User user = getUserOrThrow(username);
        Appointment appointment = appointmentRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, id));

        requireAppointmentVisible(user, appointment);

        appointmentRepository.delete(appointment);
        log.info("Deleted appointment with ID: {}", id);
    }

    /* =======================
       QUERIES
       ======================= */

    @Override
    @Transactional(readOnly = true)
    public List<AppointmentResponseDTO> getAppointmentsByPatientId(UUID patientId, Locale locale, String username) {
        User user = getUserOrThrow(username);
        // A patient caller reads only their own. Another patient's id answers
        // exactly as an unknown one does, before the patient lookup.
        if (!subjectReadGuard.mayRead(PatientSubjectReaderRoles.APPOINTMENT_READS, patientId)) {
            throw new ResourceNotFoundException("patient.notFound", patientId);
        }
        return getAppointmentsByPatientScoped(patientId, user);
    }

    /**
     * No authorization here on purpose — see the interface javadoc. The one
     * caller is the proxy-access path, which has already verified a live,
     * unexpired grant covering VIEW_APPOINTMENTS for exactly this patient.
     */
    @Override
    @Transactional(readOnly = true)
    public List<AppointmentResponseDTO> getAppointmentsForProxy(UUID patientId) {
        List<com.example.hms.model.Appointment> appointments = appointmentRepository.findByPatient_Id(patientId);
        // QA D2730 (r65): an appointment names its department and reason, so
        // one in a sensitive department, or one whose visit was tagged
        // sensitive, is not a proxy's to read (ProxyRecordFilter).
        java.util.Set<UUID> sensitiveVisits = appointments.isEmpty() ? java.util.Set.of()
            : encounterRepository.findByAppointmentIdIn(
                    appointments.stream().map(com.example.hms.model.Appointment::getId).toList()).stream()
                .filter(e -> e.getAppointment() != null && !proxyRecordFilter.admits(e))
                .map(e -> e.getAppointment().getId())
                .collect(java.util.stream.Collectors.toSet());
        return appointments.stream()
            .filter(proxyRecordFilter::admits)
            .filter(a -> !sensitiveVisits.contains(a.getId()))
            .map(appointmentMapper::toAppointmentResponseDTO)
            .toList();
    }

    private List<AppointmentResponseDTO> getAppointmentsByPatientScoped(UUID patientId, User user) {
        // Both callers resolve the user via getUserOrThrow, so this never trips
        // today. It is stated because isSuperAdmin -> hasRole handles a null
        // user by returning false, which declares the parameter nullable — and
        // the self-access check below then dereferences it. Rather than leave
        // the two halves disagreeing, pin the contract the callers already
        // honour: no user, no scoped read.
        Objects.requireNonNull(user, "user");
        if (readsEveryHospital(user)) {
            return appointmentRepository.findByPatient_Id(patientId).stream()
                .map(appointmentMapper::toAppointmentResponseDTO)
                .toList();
        }

        Patient patient = patientRepository.findById(patientId)
            .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", patientId));

        // patient.getUser() is nullable in practice — the same dangling-FK class
        // that produced the registrations 500 (a patient row whose user was
        // deleted). A self-access check must fail closed on a broken link, not
        // throw a 500 at a caller who may well be entitled by hospital scope
        // below.
        boolean isOwnRecord = patient.getUser() != null
            && user.getId().equals(patient.getUser().getId());
        if (isOwnRecord) {
            return appointmentRepository.findByPatient_Id(patientId).stream()
                .map(appointmentMapper::toAppointmentResponseDTO)
                .toList();
        }

        Set<UUID> hospitalScope = resolveHospitalScope(user);
        if (hospitalScope.isEmpty()) {
            return List.of();
        }

        List<Appointment> scoped = appointmentRepository.findByPatient_Id(patientId).stream()
            .filter(a -> hospitalScope.contains(a.getHospital().getId()))
            .toList();

        return scoped.stream()
            .map(appointmentMapper::toAppointmentResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AppointmentResponseDTO> getAppointmentsByStaffId(UUID staffId, Locale locale, String username) {
        User user = getUserOrThrow(username);
        return getAppointmentsByStaffScoped(staffId, user);
    }

    private List<AppointmentResponseDTO> getAppointmentsByStaffScoped(UUID staffId, User user) {
        Staff staff = staffRepository.findById(staffId)
            .orElseThrow(() -> new ResourceNotFoundException("staff.notFound", staffId));

        if (readsEveryHospital(user)) {
            return appointmentRepository.findByStaff_Id(staffId).stream()
                .map(appointmentMapper::toAppointmentResponseDTO)
                .toList();
        }

        requireHospitalScope(user, staff.getHospital().getId());
        // Review of #1759: a clinician who changed hospital keeps the visits made at the former one, which are not
        // the new one's to read. The visits at this record's hospital, under any of the person's records.
        return appointmentRepository.findByHospital_IdAndStaff_Id(staff.getHospital().getId(), staffId).stream()
            .map(appointmentMapper::toAppointmentResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<com.example.hms.payload.dto.AppointmentToReassignDTO> appointmentsToReassign(int page, int size) {
        // One hospital's desk at a time: a super-admin names the hospital, as on every other desk list.
        ActingScope scope = ActingScopeResolver.currentScope();
        org.springframework.data.domain.PageRequest pageable = org.springframework.data.domain.PageRequest.of(
            Math.max(page, 0), Math.clamp(size, 1, 100));
        if (!(scope instanceof ActingScope.Pinned pinned)) {
            return org.springframework.data.domain.Page.empty(pageable);
        }
        // Review of #1732, round 13: only visits still to come at the hospital's clock; one whose time has passed
        // leaves the list (the rule the deactivation used to flag it).
        java.time.Clock clock = java.time.Clock.systemDefaultZone();
        java.time.LocalDateTime now = java.time.LocalDateTime.now(clock.withZone(com.example.hms.utility.HospitalCalendar
            .zoneOf(hospitalRepository.findTimezoneIdById(pinned.hospitalId()).orElse(null), clock)));
        return appointmentRepository
            .findToReassign(pinned.hospitalId(), Appointment.REASSIGNABLE, now.toLocalDate(), now.toLocalTime(),
                pageable)
            .map(appointmentMapper::toReassignRow);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AppointmentResponseDTO> getAppointmentsByDoctorId(UUID staffId, Locale locale) {
        // ── Hospital scope enforcement: filter results to the caller's hospital scope ──
        // Global view only for a verified super-admin who named no hospital; a
        // super-admin who named one reads it like anyone else.
        ActingScope scope = ActingScopeResolver.currentScope();
        if (scope instanceof ActingScope.Global) {
            return appointmentRepository.findByStaff_Id(staffId).stream()
                .map(appointmentMapper::toAppointmentResponseDTO)
                .toList();
        }
        UUID activeHospitalId = scope instanceof ActingScope.Pinned pinned ? pinned.hospitalId() : null;
        if (activeHospitalId == null) {
            log.warn("getAppointmentsByDoctorId: no active hospital context, returning empty");
            return List.of();
        }
        return appointmentRepository.findByHospital_IdAndStaff_Id(activeHospitalId, staffId).stream()
            .map(appointmentMapper::toAppointmentResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AppointmentResponseDTO> getAppointmentsByDoctorId(UUID staffId, Locale locale, String username) {
        User user = getUserOrThrow(username);
        if (!hasRole(user, ROLE_DOCTOR_CODE) && !isSuperAdmin(user)) {
            throw new AccessDeniedException("Only doctors or super administrators can access doctor appointment details");
        }
        return getAppointmentsByStaffScoped(staffId, user);
    }

    /**
     * The filter as a specification. With an index key and a search text, the text is also read as a
     * record number through its blind-index entries: at the hospital asked for, or at every hospital
     * (the specification holds each to the appointment's own hospital).
     */
    private Specification<Appointment> searchSpecification(AppointmentFilterDTO filter) {
        String search = filter.getSearch();
        if (!BlindIndex.isConfigured() || search == null || search.isBlank()) {
            return AppointmentSpecification.withFilter(filter);
        }
        List<String> mrnEntries = filter.getHospitalId() != null
            ? RegistrationMrnIndex.candidates(filter.getHospitalId(), search)
            : appointmentRepository.mrnEntriesAtEveryHospital(search);
        return AppointmentSpecification.withFilter(filter, mrnEntries);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<AppointmentResponseDTO> searchAppointments(AppointmentFilterDTO filter, Pageable pageable, Locale locale, String username) {
        User currentUser = getUserOrThrow(username);
        AppointmentFilterDTO effectiveFilter = filter != null ? filter : AppointmentFilterDTO.builder().build();

        Specification<Appointment> specification = Specification.where(searchSpecification(effectiveFilter));

        if (readsEveryHospital(currentUser)) {
            Page<Appointment> result = appointmentRepository.findAll(specification, pageable);
            return result.map(appointmentMapper::toAppointmentResponseDTO);
        }

        if (readsOwnVisitsOnly(currentUser)) {
            specification = specification.and(AppointmentSpecification.forPatientUser(currentUser.getId()));
        } else {
            Set<UUID> hospitalScope = resolveHospitalScope(currentUser);
            logScopeDecision(currentUser, hospitalScope, effectiveFilter);
            if (hospitalScope.isEmpty()) {
                return Page.empty(pageable);
            }
            specification = specification.and(AppointmentSpecification.inHospitals(hospitalScope));
        }

        Page<Appointment> result = appointmentRepository.findAll(specification, pageable);
        return result.map(appointmentMapper::toAppointmentResponseDTO);
    }

    private Set<UUID> resolveHospitalScope(User user) {
        HospitalContext context = HospitalContextHolder.getContextOrEmpty();
        UUID pinnedHospitalId = ActingScopeResolver.pinnedHospitalIdOrNull();
        if (context.isSuperAdmin() && pinnedHospitalId != null) {
            // A super-admin who named a hospital reads that one (D1).
            return Set.of(pinnedHospitalId);
        }
        if (context.isGlobalView()) {
            LinkedHashSet<UUID> superAdminScope = hospitalRepository.findAllHospitals().stream()
                .map(Hospital::getId)
                .collect(Collectors.toCollection(LinkedHashSet::new));

            if (log.isDebugEnabled()) {
                log.debug("resolveScope → super admin access, hospitals={}", superAdminScope);
            }
            return superAdminScope;
        }

        Set<UUID> actualHospitalIds = getUserHospitalIds(user);

        if (log.isDebugEnabled()) {
            log.debug("resolveScope → context snapshot for {}: activeHospital={} permitted={} actual={}", user.getUsername(),
                pinnedHospitalId, context.getPermittedHospitalIds(), actualHospitalIds);
            logHospitalLookup("assignments", actualHospitalIds);
        }
        UUID activeCandidate = resolveActiveHospitalCandidate(actualHospitalIds);
        if (activeCandidate != null) {
            return Set.of(activeCandidate);
        }
        if (pinnedHospitalId != null) {
            // Acting at a hospital the caller holds no assignment at: nothing of another hospital instead.
            return Collections.emptySet();
        }
        if (ActingScopeResolver.currentScope() instanceof ActingScope.Refused(ActingScope.Reason reason)
            && reason == ActingScope.Reason.AMBIGUOUS) {
            // Several hospitals and none selected: refused as everywhere else, never every hospital at once.
            throw new com.example.hms.exception.HospitalScopeRefusedException(reason,
                ActingScopeResolver.refusalMessage(reason));
        }

        LinkedHashSet<UUID> permitted = filterPermittedHospitals(context, actualHospitalIds);
        if (!permitted.isEmpty()) {
            return permitted;
        }

        // r81: the fallback never reads a hospital where a staff caller is only a patient.
        Set<UUID> working = actualHospitalIds.stream()
            .filter(id -> !com.example.hms.security.context.HospitalContextRequestOverrides.actsOnlyAsPatientAt(context, id))
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!working.isEmpty()) {
            if (log.isDebugEnabled()) {
                log.debug("resolveScope → falling back to assignment hospitals {}", working);
                logHospitalLookup("fallback", working);
            }
            return working;
        }

        if (log.isDebugEnabled()) {
            log.debug("resolveScope → no hospitals resolved for {}", user.getUsername());
        }

        return Collections.emptySet();
    }

    private void logScopeDecision(User user, Set<UUID> hospitalScope, AppointmentFilterDTO filter) {
        if (!log.isDebugEnabled()) {
            return;
        }

        log.debug("searchAppointments → user={} scope={} filterHospitalId={} filterHospitalName={}",
            user.getUsername(), hospitalScope, filter.getHospitalId(), filter.getHospitalName());
        logHospitalLookup("scope", hospitalScope);
    }

    private UUID resolveActiveHospitalCandidate(Set<UUID> actualHospitalIds) {
        UUID activeHospitalId = ActingScopeResolver.pinnedHospitalIdOrNull();
        if (activeHospitalId == null) {
            return null;
        }

        if (actualHospitalIds.contains(activeHospitalId)) {
            if (log.isDebugEnabled()) {
                log.debug("resolveScope → using active hospital {}", activeHospitalId);
            }
            return activeHospitalId;
        }

        if (log.isDebugEnabled()) {
            log.debug("resolveScope → active hospital {} not in assignments {}", activeHospitalId, actualHospitalIds);
        }
        return null;
    }

    private LinkedHashSet<UUID> filterPermittedHospitals(HospitalContext context, Set<UUID> actualHospitalIds) {
        Set<UUID> permitted = HospitalScopeUtils.resolveScope(context);
        if (permitted.isEmpty()) {
            return new LinkedHashSet<>();
        }

        LinkedHashSet<UUID> filtered = permitted.stream()
            .filter(actualHospitalIds::contains)
            .collect(Collectors.toCollection(LinkedHashSet::new));

        if (log.isDebugEnabled()) {
            log.debug("resolveScope → permitted hospitals {} filtered to {}", context.getPermittedHospitalIds(), filtered);
            logHospitalLookup("permitted", filtered);
        }

        return filtered;
    }

    private void logHospitalLookup(String label, Set<UUID> ids) {
        if (!log.isDebugEnabled() || ids == null || ids.isEmpty()) {
            return;
        }

        Map<UUID, String> names = hospitalRepository.findAllById(ids).stream()
            .collect(Collectors.toMap(Hospital::getId, Hospital::getName));

        log.debug("resolveScope → hospital lookup [{}]: {}", label, names);
    }

    private boolean hasHospitalAccess(User user, UUID hospitalId) {
        if (hospitalId == null || readsEveryHospital(user)) {
            return true;
        }
        return resolveHospitalScope(user).contains(hospitalId);
    }

    /**
     * QA D259: an appointment at a hospital outside the caller's scope answers exactly
     * as a missing id does (404), like every other tenant-scoped resource — a 403 told
     * a prober the id exists.
     */
    private void requireAppointmentVisible(User user, Appointment appointment) {
        if (!hasHospitalAccess(user, appointment.getHospital().getId())) {
            throw new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, appointment.getId());
        }
    }

    private void requireHospitalScope(User user, UUID hospitalId, Locale locale) {
        if (!hasHospitalAccess(user, hospitalId)) {
            throw new AccessDeniedException(messageSource.getMessage("access.denied", NO_ARGS, locale));
        }
    }

    private void requireHospitalScope(User user, UUID hospitalId) {
    requireHospitalScope(user, hospitalId, LocaleContextHolder.getLocale());
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public java.util.List<com.example.hms.payload.dto.appointment.AppointmentCalendarEventDTO> getCalendarEvents(
        java.util.UUID hospitalId, java.time.LocalDate from, java.time.LocalDate to,
        java.util.UUID staffId, String username, java.util.Locale locale) {
        if (hospitalId == null || from == null || to == null || from.isAfter(to)) {
            return java.util.List.of();
        }
        // Authorisation: the calendar must not let an authenticated staff role
        // enumerate appointments for arbitrary hospitalIds. Reuse the same
        // hospital-scope gate as the rest of AppointmentServiceImpl so global
        // roles (SUPER_ADMIN, etc.) still pass through.
        java.util.Locale loc = locale != null ? locale
            : org.springframework.context.i18n.LocaleContextHolder.getLocale();
        if (username != null) {
            User currentUser = getUserOrThrow(username);
            requireHospitalScope(currentUser, hospitalId, loc);
        }
        java.util.List<com.example.hms.model.Appointment> rows = staffId == null
            ? appointmentRepository.findByHospital_IdAndAppointmentDateBetween(hospitalId, from, to)
            : appointmentRepository.findByHospital_IdAndStaff_IdAndAppointmentDateBetween(
                hospitalId, staffId, from, to);
        return rows.stream().map(AppointmentServiceImpl::toCalendarEvent).toList();
    }

    private static com.example.hms.payload.dto.appointment.AppointmentCalendarEventDTO toCalendarEvent(com.example.hms.model.Appointment a) {
        // Sonar S3358 (Pattern 8 of docs/SonarQubeInstructions.md):
        // the original implementation packed three nested ternaries
        // across L1002/1005/1007. Extracted into named helpers so each
        // null-fallback step is independently readable.
        java.util.UUID providerId = a.getStaff() != null ? a.getStaff().getId() : null;
        String providerName = resolveProviderName(a.getStaff());
        java.util.UUID patientId = a.getPatient() != null ? a.getPatient().getId() : null;
        String patientName = resolvePatientName(a.getPatient());
        java.time.LocalDateTime start = a.getAppointmentDate() == null || a.getStartTime() == null
            ? null : a.getAppointmentDate().atTime(a.getStartTime());
        java.time.LocalDateTime end = a.getAppointmentDate() == null || a.getEndTime() == null
            ? null : a.getAppointmentDate().atTime(a.getEndTime());
        String title = (patientName == null || patientName.isBlank() ? "Appointment" : patientName);
        return new com.example.hms.payload.dto.appointment.AppointmentCalendarEventDTO(
            a.getId(),
            patientId,
            patientName,
            providerId,
            providerName,
            title,
            start,
            end,
            a.getStatus() == null ? null : a.getStatus().name(),
            a.getReason()
        );
    }

    /**
     * Prefer the staff's full name; fall back to plain name; null if no
     * staff at all. Extracted from {@link #toCalendarEvent} to satisfy
     * Sonar S3358 (Pattern 8). Behaviour equivalent to the original
     * nested ternary.
     */
    private static String resolveProviderName(com.example.hms.model.Staff staff) {
        if (staff == null) {
            return null;
        }
        if (staff.getFullName() != null) {
            return staff.getFullName();
        }
        return staff.getName();
    }

    /**
     * Compose a patient's display name from first + last with explicit
     * empty-string fallbacks. Returns null when there is no patient.
     * Extracted from {@link #toCalendarEvent} to satisfy Sonar S3358
     * (Pattern 8). Behaviour equivalent to the original nested
     * ternaries.
     */
    private static String resolvePatientName(com.example.hms.model.Patient patient) {
        if (patient == null) {
            return null;
        }
        String fullName = patient.getFullName();
        return fullName != null ? fullName : "";
    }
}
