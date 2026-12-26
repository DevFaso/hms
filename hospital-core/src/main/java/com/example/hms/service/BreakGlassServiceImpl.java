package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.exception.UnauthorizedAccessException;
import com.example.hms.model.BreakGlassSession;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.BreakGlassDeclareRequestDTO;
import com.example.hms.payload.dto.BreakGlassReviewRequestDTO;
import com.example.hms.payload.dto.BreakGlassRevokeRequestDTO;
import com.example.hms.payload.dto.BreakGlassSessionResponseDTO;
import com.example.hms.repository.BreakGlassSessionRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.SecurityUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Implementation of {@link BreakGlassService}. Holds the time-bound override
 * lifecycle and its audit trail.
 *
 * <p>Role enforcement is double-layered: the controller pre-filters with
 * {@code @PreAuthorize}, but {@link #ensurePrivilegedAtHospital} re-checks the
 * (user, hospital, role) tuple inside the transaction to defeat any controller
 * misconfiguration. SUPER_ADMIN holds an active assignment with hospital=null
 * so it is checked separately via the global-role lookup.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class BreakGlassServiceImpl implements BreakGlassService {

    /** Default TTL when the request omits {@code ttlMinutes}. */
    static final int DEFAULT_TTL_MINUTES = 240;

    /** Hard upper bound on caller-supplied TTL — keeps emergency access genuinely short. */
    static final int MAX_TTL_MINUTES = 240;

    /** Persisted role code for the global super-admin. */
    static final String SUPER_ADMIN_CODE = "ROLE_SUPER_ADMIN";

    /** Persisted role code for a hospital administrator. */
    static final String HOSPITAL_ADMIN_CODE = "ROLE_HOSPITAL_ADMIN";

    /**
     * Roles allowed to declare a break-the-glass session. Codes match what
     * V2__seed_roles.sql persists in {@code security.roles.code} (all prefixed
     * with {@code ROLE_}); the controller's @PreAuthorize uses the same form
     * via Spring's authority convention.
     */
    static final Set<String> DECLARE_ROLES = Set.of(
        "ROLE_DOCTOR", "ROLE_NURSE", "ROLE_MIDWIFE", HOSPITAL_ADMIN_CODE, SUPER_ADMIN_CODE
    );

    /** Roles allowed to revoke any session at the hospital (declaring user can always revoke their own). */
    static final Set<String> ADMIN_REVOKE_ROLES = Set.of(HOSPITAL_ADMIN_CODE, SUPER_ADMIN_CODE);

    /** One refusal for an unknown id and an out-of-scope one (D624). */
    static final String PATIENT_OUT_OF_SCOPE_KEY = "breakGlass.patient.outOfScope";

    private final BreakGlassSessionRepository sessionRepository;
    private final UserRepository userRepository;
    private final PatientRepository patientRepository;
    private final HospitalRepository hospitalRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final AuditEventLogService auditService;
    /**
     * The session clock. It writes {@code startedAt}/{@code expiresAt} and every
     * live-session lookup reads them back; {@code BreakGlassGate} already reads
     * with the same injected bean, so writer and readers share one time source.
     */
    private final Clock clock;
    /** D410: a patient who opted out of sharing is told their opt-out was overridden. */
    private final BreakGlassPatientNotifier patientNotifier;

    // ---------------------------------------------------------------------
    // Declare
    // ---------------------------------------------------------------------

    @Override
    @Transactional
    public BreakGlassSessionResponseDTO declare(BreakGlassDeclareRequestDTO request) {
        User caller = currentUserOrThrow();
        // A provider facility (pharmacy, laboratory) is no place to break the
        // glass: it reads no chart (provider plan §3.3, AC-10), and it answers
        // exactly as an unknown hospital.
        Hospital hospital = hospitalRepository.findClinicalById(request.getHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", request.getHospitalId()));
        // D409: unscoped. Break-the-glass exists for a patient the reader's
        // hospital does not know; the tenant-scoped finder answered 404 for
        // exactly that patient. The caller is still checked as privileged at
        // the hospital, and the declaration is audited.
        // The privilege check comes BEFORE the unscoped load: otherwise an
        // unprivileged caller could tell an existing patient id (403) from an
        // unknown one (404) at any hospital.
        ensurePrivilegedAtHospital(caller, hospital.getId(), DECLARE_ROLES);
        if (!com.example.hms.service.clinicalrules.ClinicalOverrideReason.isSufficient(request.getReason())) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "clinical.override.reasonMin");
        }
        // D624 (user decision): break-the-glass reaches only a patient the
        // caller's patient search already finds (same tenant scope). An id
        // outside that scope and an unknown id get the SAME 403, same key, no
        // id echoed, so the declaration reveals nothing search does not show.
        // D409 is kept inside that scope: the declaring hospital need not hold
        // the registration itself.
        if (!patientRepository.isFindableByPatientSearch(request.getPatientId())) {
            throw new UnauthorizedAccessException(PATIENT_OUT_OF_SCOPE_KEY);
        }
        Patient patient = patientRepository.findByIdUnscoped(request.getPatientId())
            .orElseThrow(() -> new UnauthorizedAccessException(PATIENT_OUT_OF_SCOPE_KEY));

        int ttl = validTtl(request.getTtlMinutes());
        LocalDateTime now = LocalDateTime.now(clock);
        BreakGlassSession session = BreakGlassSession.builder()
            .user(caller)
            .patient(patient)
            .hospital(hospital)
            .reason(com.example.hms.service.clinicalrules.ClinicalOverrideReason.trim(request.getReason()))
            .startedAt(now)
            .expiresAt(now.plusMinutes(ttl))
            .auditCount(0)
            .build();
        BreakGlassSession saved = sessionRepository.save(session);

        emitAudit(AuditEventType.BREAK_GLASS_ACCESS, caller, hospital, patient,
            "Break-the-glass session declared (TTL " + ttl + " min): " + request.getReason(),
            saved.getId(), AuditStatus.SUCCESS);

        if (patientNotifier != null) {
            patientNotifier.notifyIfOptedOut(patient, hospital);
        }

        log.warn("[BREAK_GLASS] Declared session={} user={} patient={} hospital={} ttl={}min (reason in the audit row, not the log: free text can carry PHI)",
            saved.getId(), caller.getId(), patient.getId(), hospital.getId(), ttl);

        return toDto(saved);
    }

    // ---------------------------------------------------------------------
    // Revoke
    // ---------------------------------------------------------------------

    @Override
    @Transactional
    public BreakGlassSessionResponseDTO revoke(UUID sessionId, BreakGlassRevokeRequestDTO request) {
        User caller = currentUserOrThrow();
        BreakGlassSession session = sessionRepository.findById(sessionId)
            .orElseThrow(() -> new ResourceNotFoundException("breakGlass.session.notFound", sessionId));

        boolean isOwner = session.getUser().getId().equals(caller.getId());
        boolean isAdmin = hasAnyRoleAtHospital(caller, session.getHospital().getId(), ADMIN_REVOKE_ROLES)
            || isSuperAdmin(caller);

        if (!isOwner && !isAdmin) {
            throw new UnauthorizedAccessException(
                "Only the declaring user or a HOSPITAL_ADMIN/SUPER_ADMIN may revoke this session.");
        }

        if (session.getRevokedAt() == null && session.getExpiresAt().isAfter(LocalDateTime.now(clock))) {
            session.setRevokedAt(LocalDateTime.now(clock));
            session.setRevokedBy(caller);
            session.setRevokeReason(request != null ? request.getReason() : null);
            sessionRepository.save(session);

            emitAudit(AuditEventType.BREAK_GLASS_ACCESS, caller, session.getHospital(), session.getPatient(),
                "Break-the-glass session revoked early: "
                    + (request != null && request.getReason() != null ? request.getReason() : "no reason given"),
                session.getId(), AuditStatus.SUCCESS);

            // The reason is free text (it can carry PHI): it lives in the audit row only.
            log.warn("[BREAK_GLASS] Revoked session={} by user={}", session.getId(), caller.getId());
        }
        return toDto(session);
    }

    @Override
    @Transactional
    public BreakGlassSessionResponseDTO review(UUID sessionId, BreakGlassReviewRequestDTO request) {
        User caller = currentUserOrThrow();
        BreakGlassSession session = sessionRepository.findById(sessionId)
            .orElseThrow(() -> new ResourceNotFoundException("breakGlass.session.notFound", sessionId));
        boolean isAdmin = hasAnyRoleAtHospital(caller, session.getHospital().getId(), ADMIN_REVOKE_ROLES)
            || isSuperAdmin(caller);
        if (!isAdmin) {
            throw new UnauthorizedAccessException(
                "Only a HOSPITAL_ADMIN of the session's hospital or a SUPER_ADMIN may review it.");
        }
        session.setReviewedAt(LocalDateTime.now(clock));
        session.setReviewedByUserId(caller.getId());
        session.setReviewOutcome(request.getOutcome());
        session.setReviewNote(request.getNote());
        sessionRepository.save(session);
        emitAudit(AuditEventType.BREAK_GLASS_ACCESS, caller, session.getHospital(), session.getPatient(),
            "Break-the-glass session reviewed: " + request.getOutcome()
                + (request.getNote() != null ? " — " + request.getNote() : ""),
            session.getId(), AuditStatus.SUCCESS);
        log.warn("[BREAK_GLASS] Reviewed session={} by user={} outcome={}",
            session.getId(), caller.getId(), request.getOutcome());
        return toDto(session);
    }

    // ---------------------------------------------------------------------
    // Read paths
    // ---------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public List<BreakGlassSessionResponseDTO> listLiveForPatient(UUID patientId) {
        // Service-side authz: the controller's @PreAuthorize accepts any privileged
        // role globally, but we still need the caller to actually be staff at one
        // of the hospitals where this session was declared (or super admin).
        // Filter the row set to those hospitals before returning.
        User caller = currentUserOrThrow();
        boolean superAdmin = isSuperAdmin(caller);
        return sessionRepository.findLiveForPatient(patientId, LocalDateTime.now(clock))
            .stream()
            .filter(s -> superAdmin
                || hasAnyRoleAtHospital(caller, s.getHospital().getId(), DECLARE_ROLES))
            .map(this::toDto)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Page<BreakGlassSessionResponseDTO> listForHospital(UUID hospitalId, Pageable pageable) {
        return registerFor(hospitalId, null, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<BreakGlassSessionResponseDTO> listForHospital(UUID hospitalId, Boolean reviewed, Pageable pageable) {
        return registerFor(hospitalId, reviewed, pageable);
    }

    /** Both listings share one hospital-scope check; private, so neither public method calls the other through this. */
    private Page<BreakGlassSessionResponseDTO> registerFor(UUID hospitalId, Boolean reviewed, Pageable pageable) {
        // The controller-level @PreAuthorize only checks that the caller has the
        // ROLE_HOSPITAL_ADMIN authority — it does NOT verify the call is for the
        // caller's own hospital. Without this service-side check a hospital admin
        // at hospital A could enumerate emergency-access activity at hospital B.
        User caller = currentUserOrThrow();
        boolean isAdminForHospital = isSuperAdmin(caller)
            || hasAnyRoleAtHospital(caller, hospitalId, ADMIN_REVOKE_ROLES);
        if (!isAdminForHospital) {
            throw new UnauthorizedAccessException(
                "Caller is not an administrator at hospital " + hospitalId
                    + "; cannot view its break-glass audit trail.");
        }
        return pageFor(hospitalId, reviewed, pageable).map(this::toDto);
    }

    private Page<BreakGlassSession> pageFor(UUID hospitalId, Boolean reviewed, Pageable pageable) {
        if (reviewed == null) {
            return sessionRepository.findByHospitalIdOrderByStartedAtDesc(hospitalId, pageable);
        }
        if (reviewed) {
            return sessionRepository.findByHospitalIdAndReviewedAtIsNotNullOrderByStartedAtDesc(hospitalId, pageable);
        }
        return sessionRepository.findByHospitalIdAndReviewedAtIsNullOrderByStartedAtDesc(hospitalId, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BreakGlassSessionResponseDTO> findLiveForCurrentUserAndPatient(UUID patientId) {
        User caller = currentUserOrNull();
        if (caller == null) {
            return Optional.empty();
        }
        return sessionRepository.findLiveForUserAndPatient(caller.getId(), patientId, LocalDateTime.now(clock))
            .stream()
            .findFirst()
            .map(this::toDto);
    }

    @Override
    @Transactional
    public Optional<BreakGlassSessionResponseDTO> consumeIfLive(UUID patientId, UUID sessionUserId, String purpose) {
        if (patientId == null) {
            return Optional.empty();
        }
        UUID userId = sessionUserId;
        if (userId == null) {
            User caller = currentUserOrNull();
            if (caller == null) {
                return Optional.empty();
            }
            userId = caller.getId();
        }
        return consumeLive(patientId, userId, null, purpose);
    }

    /**
     * QA D840: a read made under a live session counts on that session. The
     * banner promised "every read is logged", but nothing on the read path
     * called {@link #consumeIfLive}, so auditCount stayed 0 and the reads were
     * filed only as ordinary PATIENT_ACCESS. The patient-read interceptor now
     * calls this for every successful patient-scoped GET. A session declared
     * at another hospital does not count for a read made here (the
     * {@link com.example.hms.service.recordaccess.BreakGlassGate} rule).
     */
    @Override
    @Transactional
    public Optional<BreakGlassSessionResponseDTO> consumeReadIfLive(UUID patientId, UUID userId,
                                                                    UUID actingHospitalId, String purpose) {
        if (patientId == null || userId == null) {
            return Optional.empty();
        }
        return consumeLive(patientId, userId, actingHospitalId, purpose);
    }

    private Optional<BreakGlassSessionResponseDTO> consumeLive(UUID patientId, UUID userId,
                                                               UUID actingHospitalId, String purpose) {
        Optional<BreakGlassSession> maybe = sessionRepository
            .findLiveForUserAndPatient(userId, patientId, LocalDateTime.now(clock))
            .stream()
            .filter(s -> actingHospitalId == null
                || (s.getHospital() != null && actingHospitalId.equals(s.getHospital().getId())))
            .findFirst();
        if (maybe.isEmpty()) {
            return Optional.empty();
        }
        BreakGlassSession session = maybe.get();
        // The count moves in one UPDATE and nowhere else. The loaded row is
        // left as it was read: setting the new value on it marked the entity
        // dirty, and its flush at commit then wrote "the count this request
        // read, plus one" over whatever other reads had added meanwhile.
        sessionRepository.incrementAuditCount(session.getId());

        emitAudit(AuditEventType.BREAK_GLASS_ACCESS, session.getUser(),
            session.getHospital(), session.getPatient(),
            "BREAK_GLASS read: " + (purpose == null ? "(no purpose given)" : purpose),
            session.getId(), AuditStatus.SUCCESS);

        // The answer shows this read counted, without touching the entity.
        BreakGlassSessionResponseDTO dto = toDto(session);
        dto.setAuditCount(session.getAuditCount() + 1);
        return Optional.of(dto);
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private int validTtl(Integer requested) {
        if (requested == null) {
            return DEFAULT_TTL_MINUTES;
        }
        if (requested < 15) {
            throw new com.example.hms.exception.FieldBusinessException("ttlMinutes", "breakGlass.ttl.tooShort", 15);
        }
        // QA D186: an out-of-range value is the caller's mistake, said as a 400,
        // never silently capped (the session would end earlier than they were told).
        if (requested > MAX_TTL_MINUTES) {
            throw new com.example.hms.exception.FieldBusinessException("ttlMinutes", "breakGlass.ttl.tooLong", MAX_TTL_MINUTES);
        }
        return requested;
    }

    private User currentUserOrThrow() {
        User u = currentUserOrNull();
        if (u == null) {
            throw new UnauthorizedAccessException("No authenticated user in security context.");
        }
        return u;
    }

    private User currentUserOrNull() {
        String username = SecurityUtils.getCurrentUsername();
        if (username == null || username.isBlank()) {
            return null;
        }
        return userRepository.findByUsernameIgnoreCase(username).orElse(null);
    }

    private void ensurePrivilegedAtHospital(User caller, UUID hospitalId, Set<String> roleCodes) {
        if (isSuperAdmin(caller)) {
            return;
        }
        if (!hasAnyRoleAtHospital(caller, hospitalId, roleCodes)) {
            throw new UnauthorizedAccessException(
                "User lacks the required role at hospital " + hospitalId
                    + " to declare break-the-glass access.");
        }
    }

    private boolean hasAnyRoleAtHospital(User caller, UUID hospitalId, Set<String> roleCodes) {
        // The role is held at the session's hospital AND the request acts there.
        if (com.example.hms.security.tenant.TenantOwnership.actsAtAnotherHospitalThan(hospitalId)) {
            return false;
        }
        return assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
            caller.getId(), hospitalId, roleCodes);
    }

    private boolean isSuperAdmin(User caller) {
        return assignmentRepository
            .findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(caller.getId(), SUPER_ADMIN_CODE)
            .isPresent();
    }

    private void emitAudit(AuditEventType type, User user, Hospital hospital, Patient patient,
                           String description, UUID sessionId, AuditStatus status) {
        // The actor's ACTIVE assignment at the session's hospital: without it
        // the audit service took the first user_roles link, and a nurse role
        // from an inactive assignment at another hospital was filed against
        // a doctor's break-glass (QA D110, D165). Of those, the one of the role
        // the token acts under (QA D1632).
        UUID actingAssignmentId = user != null && user.getId() != null && hospital != null && hospital.getId() != null
            ? com.example.hms.security.audit.ActingAssignments.resolve(assignmentRepository, user.getId(),
                    hospital.getId(), org.springframework.security.core.context.SecurityContextHolder.getContext()
                        .getAuthentication())
                .map(com.example.hms.model.UserRoleHospitalAssignment::getId)
                .orElse(null)
            : null;
        AuditEventRequestDTO dto = AuditEventRequestDTO.builder()
            .eventType(type)
            .eventDescription(description)
            .assignmentId(actingAssignmentId)
            .userId(user != null ? user.getId() : null)
            .userName(user != null ? user.getUsername() : null)
            .hospitalName(hospital != null ? hospital.getName() : null)
            .resourceId(sessionId != null ? sessionId.toString() : null)
            .entityType("BREAK_GLASS_SESSION")
            .resourceName(patient != null ? "Patient " + patient.getId() : null)
            // The row keys on the SESSION, which is right for a session
            // audit — but it meant emergency access to a chart never
            // reached the patient's own "who viewed my records" list, the
            // one category that list exists for. V141 / Tier 2 item 39.
            .patientId(patient != null ? patient.getId() : null)
            .status(status)
            .build();
        try {
            auditService.logEvent(dto);
        } catch (RuntimeException ex) {
            // logEvent is documented as best-effort but defend in depth.
            log.error("[BREAK_GLASS] Audit emission failed for session={}: {}",
                sessionId, ex.getMessage(), ex);
        }
    }

    /** QA D839: "First Last", or null when the account carries neither. */
    private static String displayName(User user) {
        if (user == null) {
            return null;
        }
        String first = user.getFirstName() == null ? "" : user.getFirstName().trim();
        String last = user.getLastName() == null ? "" : user.getLastName().trim();
        String full = (first + " " + last).trim();
        return full.isEmpty() ? null : full;
    }

    private BreakGlassSessionResponseDTO toDto(BreakGlassSession s) {
        // QA r111 P3-11: the reviewer is named like the declarant, by their name; the username stays for the record.
        User reviewer = s.getReviewedByUserId() == null ? null
            : userRepository.findById(s.getReviewedByUserId()).orElse(null);
        return BreakGlassSessionResponseDTO.builder()
            .id(s.getId())
            .userId(s.getUser() != null ? s.getUser().getId() : null)
            .userName(s.getUser() != null ? s.getUser().getUsername() : null)
            .userDisplayName(displayName(s.getUser()))
            .patientId(s.getPatient() != null ? s.getPatient().getId() : null)
            .patientName(s.getPatient() != null ? s.getPatient().getFullName() : null)
            .patientMrn(s.getPatient() != null && s.getHospital() != null
                ? s.getPatient().getMrnForHospital(s.getHospital().getId()) : null)
            .hospitalId(s.getHospital() != null ? s.getHospital().getId() : null)
            .hospitalName(s.getHospital() != null ? s.getHospital().getName() : null)
            .reason(s.getReason())
            .startedAt(withServerOffset(s.getStartedAt()))
            .expiresAt(withServerOffset(s.getExpiresAt()))
            .revokedAt(withServerOffset(s.getRevokedAt()))
            .revokedByUserId(s.getRevokedBy() != null ? s.getRevokedBy().getId() : null)
            .revokeReason(s.getRevokeReason())
            .auditCount(s.getAuditCount())
            .live(s.isLiveAt(LocalDateTime.now(clock)))
            .reviewedAt(withServerOffset(s.getReviewedAt()))
            .reviewedByUserId(s.getReviewedByUserId())
            .reviewedByUserName(reviewer != null ? reviewer.getUsername() : null)
            .reviewedByDisplayName(displayName(reviewer))
            .reviewOutcome(s.getReviewOutcome())
            .reviewNote(s.getReviewNote())
            .reviewed(s.isReviewed())
            .build();
    }

    /**
     * D532: the session stamps are wall-clock {@code LocalDateTime}s in the
     * clock's zone. Sent zone-less, a browser in another zone parsed them as
     * its own local time and the expiry countdown was off by the UTC offset.
     */
    private java.time.OffsetDateTime withServerOffset(LocalDateTime value) {
        return value == null ? null : value.atZone(clock.getZone()).toOffsetDateTime();
    }
}
