package com.example.hms.service;

import com.example.hms.enums.ActorType;
import com.example.hms.enums.AuditEventType;
import com.example.hms.mapper.AuditEventLogMapper;
import com.example.hms.model.AuditEventLog;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventLogResponseDTO;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.AuditEventLogRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.security.EffectiveRoles;
import com.example.hms.security.audit.AuditSubjectRef;
import com.example.hms.security.context.ImpersonationContext;
import com.example.hms.security.context.ImpersonationContextHolder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import com.example.hms.enums.AuditStatus;
import com.example.hms.utility.RoleNames;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuditEventLogServiceImpl implements AuditEventLogService, RequiredAuditEventLogPort {

    private final UserRepository userRepository;
    private final AuditEventLogRepository auditRepository;
    private final AuditEventLogMapper auditMapper;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final ObjectMapper objectMapper;
    private final PatientRepository patientRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final HospitalRepository hospitalRepository;
    private final StaffRepository staffRepository;
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;

    /**
     * Consecutive replay failures that mean "the database is down", not "one
     * row is bad". Three is enough to tell them apart without abandoning a
     * page for a single unlucky row.
     */
    private static final int REPLAY_FAILURE_LIMIT = 3;

    /** Existing fail-open callers are unchanged; explicit IU operations require atomic auditing. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public AuditEventLogResponseDTO logRequiredEvent(AuditEventRequestDTO request) {
        User actor = resolveUser(request);
        if (actor == null) throw new org.springframework.security.access.AccessDeniedException("Access denied");
        return doLogEvent(request, actor);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<AuditEventLogResponseDTO> getAuditLogsByUser(UUID userId, Pageable pageable) {
        return auditMapper.toPage(auditRepository.findByUserId(userId, pageable));

    }

    /** Session housekeeping: left out of a person's own activity. */
    private static final java.util.Set<com.example.hms.enums.AuditEventType> NOT_OWN_ACTIVITY = java.util.EnumSet.of(
        com.example.hms.enums.AuditEventType.TOKEN_REFRESH,
        com.example.hms.enums.AuditEventType.TOKEN_REVOKED,
        com.example.hms.enums.AuditEventType.MFA_CHALLENGE);

    @Override
    @Transactional(readOnly = true)
    public Page<AuditEventLogResponseDTO> getOwnActivity(UUID userId, Pageable pageable) {
        return auditMapper.toPage(auditRepository.findOwnActivity(userId, NOT_OWN_ACTIVITY, pageable));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<AuditEventLogResponseDTO> getAuditLogsByEventTypeAndStatus(AuditEventType type, AuditStatus status, Pageable pageable) {
        Page<AuditEventLog> logs;

        if (status == null) {
            logs = auditRepository.findByEventType(type, pageable);
        } else {
            logs = auditRepository.findByEventTypeAndStatus(type, status, pageable);
        }

        return auditMapper.toPage(logs);

    }


    @Override
    @Transactional(readOnly = true)
    public Page<AuditEventLogResponseDTO> getAuditLogsByTarget(String entityType, String resourceId, Pageable pageable) {
        return auditMapper.toPage(auditRepository
            .findByEntityTypeIgnoreCaseAndResourceId(entityType.trim(), resourceId.trim(), pageable));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<AuditEventLogResponseDTO> getAuditLogsByDateRange(LocalDateTime fromDate, LocalDateTime toDate, Pageable pageable) {
        return auditMapper.toPage(auditRepository.findByDateRange(fromDate, toDate, pageable));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<AuditEventLogResponseDTO> getAuditLogsByHospital(UUID hospitalId, Pageable pageable) {
        return auditMapper.toPage(auditRepository
            .findAnchoredAtHospital(hospitalId, pageable));
    }


    /**
     * Best-effort audit logging. Returns the persisted DTO on success, or {@code null}
     * if the audit event could not be recorded. Audit failures are logged but
     * <b>never propagated</b> — callers are guaranteed this method will not throw.
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AuditEventLogResponseDTO logEvent(AuditEventRequestDTO requestDTO) {
        try {
            return doLogEvent(requestDTO);
        } catch (Exception e) {
            log.error("[AUDIT] Failed to persist audit event (eventType={}, entityType={}, resourceId={}, userId={}, userName={}): {}",
                    requestDTO.getEventType(),
                    requestDTO.getEntityType(),
                    requestDTO.getResourceId(),
                    requestDTO.getUserId(),
                    requestDTO.getUserName(),
                    e.getMessage(), e);
            return null;
        }
    }

    /**
     * One transaction for the batch, and a per-event replay when it fails.
     *
     * <p>The rows flush together at commit, so catching per row inside the
     * transaction would only look like independence — the failure surfaces at
     * commit, after the body has returned. (That is also why this method is
     * not annotated: a {@code REQUIRES_NEW} annotation put the commit outside
     * the catch, so "never throws" was false and held only because the single
     * caller wrapped it. The template puts the boundary where the catch can
     * see it.)
     *
     * <p>Losing the page because one row is unpersistable is too high a price
     * for a compliance record, so a failed batch is replayed one event at a
     * time, each in its own transaction. The happy path still costs one
     * commit; the unhappy one costs N and loses only the row that deserved
     * it.
     */
    @Override
    public void logEvents(java.util.List<AuditEventRequestDTO> requestDTOs) {
        if (requestDTOs == null || requestDTOs.isEmpty()) {
            return;
        }
        TransactionTemplate ownTransaction = new TransactionTemplate(transactionManager);
        ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        try {
            ownTransaction.executeWithoutResult(status -> {
                for (AuditEventRequestDTO requestDTO : requestDTOs) {
                    doLogEvent(requestDTO);
                }
            });
        } catch (RuntimeException e) {
            log.warn("[AUDIT] Batch of {} audit event(s) failed ({}); replaying one at a time so a bad row "
                    + "costs one row rather than the page", requestDTOs.size(), e.getMessage());
            replayIndividually(requestDTOs, ownTransaction);
        }
    }

    /**
     * Replay the batch one event at a time, and give up once it stops looking
     * like a bad row.
     *
     * <p>A replay cannot tell one unpersistable row from a database that is
     * down. Without a stop, an outage on a large page turns into hundreds of
     * further failed transactions and stack traces, synchronously inside the
     * request being audited — the cure costing more than the disease. A short
     * run of consecutive failures is taken as the latter: the replay stops and
     * says so once, rather than per row.
     */
    private void replayIndividually(java.util.List<AuditEventRequestDTO> requestDTOs,
                                    TransactionTemplate ownTransaction) {
        int consecutiveFailures = 0;
        int recorded = 0;
        for (int i = 0; i < requestDTOs.size(); i++) {
            AuditEventRequestDTO requestDTO = requestDTOs.get(i);
            try {
                ownTransaction.executeWithoutResult(status -> doLogEvent(requestDTO));
                consecutiveFailures = 0;
                recorded++;
            } catch (RuntimeException e) {
                consecutiveFailures++;
                if (consecutiveFailures >= REPLAY_FAILURE_LIMIT) {
                    log.error("[AUDIT] Replay abandoned after {} consecutive failures; {} of {} event(s) "
                            + "recorded, {} not attempted. Last error: {}",
                            consecutiveFailures, recorded, requestDTOs.size(),
                            requestDTOs.size() - i - 1, e.getMessage(), e);
                    return;
                }
                log.error("[AUDIT] Failed to persist audit event on replay (eventType={}, resourceId={}, userId={}): {}",
                        requestDTO.getEventType(), requestDTO.getResourceId(), requestDTO.getUserId(),
                        e.getMessage(), e);
            }
        }
    }

    /**
     * Internal implementation that does the actual audit persistence.
     * Separated from {@link #logEvent} so the outer method can swallow exceptions.
     */
    private AuditEventLogResponseDTO doLogEvent(AuditEventRequestDTO requestDTO) {
        return doLogEvent(requestDTO, resolveUser(requestDTO));
    }

    private AuditEventLogResponseDTO doLogEvent(AuditEventRequestDTO requestDTO, User user) {
        // QA D4808: a sign-in, sign-out, refusal or lockout is about the account.
        // A writer that named no entity left the row reading "Unknown Resource".
        if ((requestDTO.getEntityType() == null || requestDTO.getEntityType().isBlank())
                && SIGN_IN_EVENTS.contains(requestDTO.getEventType()) && user != null && user.getId() != null) {
            requestDTO.setEntityType("USER");
            if (requestDTO.getResourceId() == null || requestDTO.getResourceId().isBlank()) {
                requestDTO.setResourceId(user.getId().toString());
            }
        }
        UserRoleHospitalAssignment assignment = resolveAssignment(requestDTO, user);
        ActorContext actor = resolveActorContext(requestDTO, user);
        String hospitalName = resolveHospitalName(requestDTO, assignment);
        String roleName = resolveRoleName(requestDTO, assignment, user, hospitalName);
        String detailsStr = com.example.hms.security.audit.LabAuditDetails.safe(
            requestDTO.getEventType(), convertDetailsToString(requestDTO.getDetails()));

        String resourceId = requestDTO.getResourceId();
        String resourceName = requestDTO.getResourceName();
        UUID patientResource = null;
        if ("PATIENT".equalsIgnoreCase(requestDTO.getEntityType())) {
            resourceId = resolvePatientResourceId(requestDTO, resourceId, resourceName, assignment);
            // Data minimisation: a PATIENT row keeps a reference to the patient,
            // never the name (nor the e-mail, phone or MRN a caller named the
            // patient by). The reader's screen looks the name up (AuditSubjectNames).
            patientResource = parseUuidOrNull(resourceId);
            resourceName = null;
        }
        UUID patientKey = resolvePatientKey(requestDTO, resourceId);
        // The account a USER row is about is its resource, unless the emitter named another.
        UUID subjectUserId = requestDTO.getSubjectUserId() != null || !"USER".equalsIgnoreCase(requestDTO.getEntityType())
            ? requestDTO.getSubjectUserId()
            : parseUuidOrNull(resourceId);
        // QA D309/D429: rows written by the generic write audit (consents,
        // organisations, ...) carry no name, and every one of them read
        // "Unknown Resource". The entity type is what the row is about.
        if ((resourceName == null || resourceName.isBlank())
                && requestDTO.getEntityType() != null && !requestDTO.getEntityType().isBlank()) {
            resourceName = requestDTO.getEntityType();
        }

        ImpersonatorIdentity impersonator = resolveImpersonatorIdentity(requestDTO);

        ActorType actorType = actor.actorType();
        String userName = actor.userName();
        UUID impersonatorUserId = impersonator.userId();
        String impersonatorUsername = impersonator.username();

        AuditEventLog event = AuditEventLog.builder()
                .user(user)          // nullable — SYSTEM / bootstrap flows have no actor user
                .assignment(assignment)
                .actorType(actorType)
                .actorLabel(userName)
                .eventType(requestDTO.getEventType())
                .eventDescription(AuditSubjectRef.stored(requestDTO.getEventDescription(), patientKey, subjectUserId))
                .resourceId(resourceId != null && !resourceId.isBlank() ? resourceId : "Unknown Resource")
                .entityType(requestDTO.getEntityType())
                .status(requestDTO.getStatus())
                .details(AuditSubjectRef.stored(detailsStr, patientKey, subjectUserId))
                .ipAddress(requestDTO.getIpAddress())
                .userName(userName)
                .hospitalName(hospitalName)
                .roleName(roleName)
                .resourceName(storedResourceName(resourceName, patientResource, patientKey, subjectUserId))
                .eventTimestamp(java.time.LocalDateTime.now())
                .impersonatorUserId(impersonatorUserId)
                .impersonatorUsername(impersonatorUsername)
                .patientId(patientKey)
                // An assignment's hospital is stamped by the entity itself.
                .hospitalId(anchoredHospital(requestDTO, user, assignment))
                .build();

        AuditEventLog saved = auditRepository.save(event);
        return auditMapper.toDto(saved);
    }

    /**
     * The resource name as the row keeps it. A PATIENT row about a known
     * patient keeps the reference to that patient; any other row keeps the
     * caller's label, with its placeholders turned into references.
     */
    private static String storedResourceName(String resourceName, UUID patientResource, UUID patientKey,
                                             UUID subjectUserId) {
        if (patientResource != null) {
            return AuditSubjectRef.stored(AuditSubjectRef.PATIENT, patientResource, null);
        }
        if (resourceName == null || resourceName.isBlank()) {
            return "Unknown Resource";
        }
        return AuditSubjectRef.stored(resourceName, patientKey, subjectUserId);
    }

    /**
     * The patient this event concerns (V141 / Tier 2 item 39).
     *
     * <p>An explicit {@code patientId} always wins. Absent one, fall back to
     * the pre-V141 convention — {@code entityType = "PATIENT"} means the
     * resource id <i>is</i> the patient — so the emitters that already
     * followed it keep working untouched. The emitters that did not follow
     * it (break-the-glass keys on the session, eligibility on the check)
     * are the ones that now pass the id explicitly; they are why the
     * column exists.
     *
     * <p>The parse is guarded because {@code resourceId} is free text and
     * {@link #doLogEvent} substitutes the literal {@code "Unknown Resource"}
     * when it is blank.
     */
    private UUID resolvePatientKey(AuditEventRequestDTO requestDTO, String resolvedResourceId) {
        if (requestDTO.getPatientId() != null) {
            return requestDTO.getPatientId();
        }
        if (!"PATIENT".equalsIgnoreCase(requestDTO.getEntityType())) {
            return null;
        }
        // A PATIENT-typed row whose resource id is not a UUID keeps the event
        // and loses only the key. Never the other way round.
        UUID parsed = parseUuidOrNull(resolvedResourceId);
        if (parsed == null) {
            log.debug("[AUDIT] entityType=PATIENT but resourceId is not a UUID ({}) — no patient key",
                resolvedResourceId);
        }
        return parsed;
    }

    /**
     * The hospital a row with no assignment is filed at.
     *
     * <p>QA D786: a SYSTEM row (no actor user, so no assignment) that the
     * server wrote for one hospital's data belongs to that hospital's audit
     * log. A user's row is anchored on the user's own assignment there (QA
     * D521/D533), never on a hospital it merely names. A self-booking is anchored by the
     * committed appointment matching the patient, actor and hospital.
     *
     * <p>Review of #1246 (platform admin rules, rule 1c): an organisation
     * admin acts at hospitals of its organisation where it holds no
     * assignment, so its grants, the codes it shows and its confirmations
     * were filed nowhere a hospital could read them. When the actor holds an
     * ACTIVE {@code ADMIN} assignment whose organisation owns the hospital the
     * event names, the row is filed at that hospital, and its own
     * administrator reads it. The check is the actor's assignments, not the
     * request: an emitter cannot file a row at a hospital the actor has no
     * reach at.
     */
    private UUID anchoredHospital(AuditEventRequestDTO requestDTO, User user,
                                  UserRoleHospitalAssignment assignment) {
        if (assignment != null) {
            // Stamped by the entity from the assignment itself.
            return null;
        }
        UUID named = requestDTO.getHospitalId();
        if (user == null) {
            return named;
        }
        if (named == null) return null;
        if (isCommittedSelfBooking(requestDTO, user, named)) return named;
        return reachesAsOrganisationAdmin(user, named) || superAdminActsAt(named) ? named : null;
    }

    private boolean isCommittedSelfBooking(AuditEventRequestDTO event, User actor, UUID hospital) {
        if (event.getEventType() != AuditEventType.APPOINTMENT_CREATED
                || !"APPOINTMENT".equals(event.getEntityType()) || event.getPatientId() == null) {
            return false;
        }
        UUID booking = parseUuidOrNull(event.getResourceId());
        return booking != null && auditRepository.matchesSelfBooking(
            booking, hospital, event.getPatientId(), actor.getId());
    }

    /**
     * Scorecard M6: a super-admin acting at a hospital they hold no assignment at (the hospital is pinned by the
     * server-resolved acting scope, never by the request) files the row at that hospital, so its administrators read
     * what a super-admin changed there. A super-admin in global view, or pinned elsewhere, files nothing at it.
     */
    private static boolean superAdminActsAt(UUID hospitalId) {
        return hospitalId.equals(com.example.hms.security.tenant.ActingScopeResolver.superAdminPinnedHospitalIdOrNull());
    }

    private boolean reachesAsOrganisationAdmin(User actor, UUID hospitalId) {
        List<UserRoleHospitalAssignment> held = assignmentRepository.findByUser_IdAndActiveTrue(actor.getId());
        if (held == null) {
            return false;
        }
        java.util.Set<UUID> own = held.stream()
            .filter(row -> row.getHospital() != null && "ADMIN".equals(
                com.example.hms.service.support.UserAccountAccess.roleCode(row.getRole())))
            .map(row -> row.getHospital().getId())
            .collect(java.util.stream.Collectors.toSet());
        if (own.isEmpty()) {
            return false;
        }
        java.util.Set<UUID> organisation = assignmentRepository.findClinicalHospitalIdsInOrganisationsOf(own);
        return organisation != null && organisation.contains(hospitalId);
    }

    /**
     * Resolve the acting user. Returns {@code null} when no user can be found
     * (e.g. SYSTEM / bootstrap flows) — this is intentional, not an error.
     */
    private User resolveUser(AuditEventRequestDTO requestDTO) {
        if (requestDTO.getUserId() != null) {
            return userRepository.findById(requestDTO.getUserId()).orElse(null);
        }
        if (requestDTO.getUserName() != null && !requestDTO.getUserName().isBlank()) {
            return userRepository.findByUsername(requestDTO.getUserName()).orElse(null);
        }
        return null;
    }

    private UserRoleHospitalAssignment resolveAssignment(AuditEventRequestDTO requestDTO, User user) {
        UserRoleHospitalAssignment assignment = null;
        if (requestDTO.getAssignmentId() != null) {
            assignment = assignmentRepository.findById(requestDTO.getAssignmentId()).orElse(null);
        } else if (requestDTO.getRoleName() != null && requestDTO.getHospitalName() != null && user != null) {
            assignment = assignmentRepository.findByUserIdAndRoleNameAndHospitalName(
                user.getId(), requestDTO.getRoleName(), requestDTO.getHospitalName()
            ).orElse(null);
        }
        if (assignment != null && user != null && assignment.getUser() != null
            && !assignment.getUser().getId().equals(user.getId())) {
            log.debug("Audit assignment/user mismatch (assignment user id: {}, actor id: {}). Dropping assignment link.",
                assignment.getUser().getId(), user.getId());
            assignment = null;
        }
        // QA D521/D533: no usable assignment, but the emitter named the hospital
        // the action happened at. Anchor on the actor's own active assignment
        // there, so the row reaches that hospital's audit log with its name.
        // QA D1632: of the actor's assignments there, the one of the role they
        // act under (the role the emitter named, else the request's token when
        // it is the actor's own), not the first active row.
        if (assignment == null && user != null && requestDTO.getHospitalId() != null) {
            assignment = com.example.hms.security.audit.ActingAssignments
                .resolve(assignmentRepository, user.getId(), requestDTO.getHospitalId(), actingRolesOf(requestDTO, user))
                .orElse(null);
        }
        // A sign-in event names no hospital: a staff account's row is filed at
        // its own hospital, so that hospital's administrator reads who signed
        // in, who failed to and which account was locked.
        if (assignment == null && user != null && requestDTO.getHospitalId() == null
                && SIGN_IN_EVENTS.contains(requestDTO.getEventType())) {
            assignment = staffHomeAssignment(user);
        }
        return assignment;
    }

    /** The events of a session opening, failing to open, or closing. */
    private static final java.util.Set<com.example.hms.enums.AuditEventType> SIGN_IN_EVENTS = java.util.EnumSet.of(
        com.example.hms.enums.AuditEventType.LOGIN,
        com.example.hms.enums.AuditEventType.LOGOUT,
        com.example.hms.enums.AuditEventType.LOGIN_FAILURE,
        com.example.hms.enums.AuditEventType.ACCOUNT_LOCKED,
        com.example.hms.enums.AuditEventType.MFA_FAILURE);

    /**
     * The active staff assignment a sign-in row is filed under: the first by
     * hospital and role, so the same account always files at the same place.
     * None for an account that is a patient only.
     */
    private UserRoleHospitalAssignment staffHomeAssignment(User user) {
        List<UserRoleHospitalAssignment> held = assignmentRepository.findByUser_IdAndActiveTrue(user.getId());
        if (held == null) {
            return null;
        }
        return held.stream()
            .filter(row -> row.getHospital() != null && row.getHospital().getId() != null && row.getRole() != null)
            .filter(row -> !"PATIENT".equals(com.example.hms.service.support.UserAccountAccess.roleCode(row.getRole())))
            .min(java.util.Comparator
                .comparing((UserRoleHospitalAssignment row) -> row.getHospital().getId().toString())
                .thenComparing(row -> String.valueOf(row.getRole().getCode())))
            .orElse(null);
    }

    /**
     * The roles the actor is acting under: the one the emitter named, else the
     * current request's own roles when the request is the actor's (a job or
     * another user's request says nothing about this actor's role).
     */
    private static List<String> actingRolesOf(AuditEventRequestDTO requestDTO, User user) {
        if (requestDTO.getRoleName() != null && !requestDTO.getRoleName().isBlank()) {
            return List.of(requestDTO.getRoleName());
        }
        org.springframework.security.core.Authentication auth =
            org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (com.example.hms.security.PrincipalUserIds.of(auth).filter(user.getId()::equals).isEmpty()) {
            return List.of();
        }
        return com.example.hms.security.audit.ActingAssignments.actingRoles(auth);
    }

    private String resolveHospitalName(AuditEventRequestDTO requestDTO, UserRoleHospitalAssignment assignment) {
        String hospitalName = requestDTO.getHospitalName();
        if ((hospitalName == null || hospitalName.isBlank()) && assignment != null && assignment.getHospital() != null) {
            hospitalName = assignment.getHospital().getName();
        }
        return hospitalName;
    }

    private String resolveRoleName(AuditEventRequestDTO requestDTO, UserRoleHospitalAssignment assignment,
                                   User user, String hospitalName) {
        String roleName = requestDTO.getRoleName();
        if (roleName == null || roleName.isBlank()) {
            roleName = com.example.hms.security.audit.ActingAssignments.roleName(assignment,
                user == null ? List.of() : actingRolesOf(requestDTO, user));
        }
        if ((roleName == null || roleName.isBlank()) && user != null) {
            roleName = effectiveRoleOf(user, hospitalName);
        }
        // One format for every writer (QA D187): the bare code, DOCTOR not
        // ROLE_DOCTOR, whichever path supplied it.
        String bare = RoleNames.bareRole(roleName);
        return bare == null ? RoleNames.UNKNOWN_ROLE : bare;
    }

    /**
     * The role an event with no assignment is filed under: the actor's ACTIVE
     * role at the event's hospital, else a role they effectively hold
     * (EffectiveRoles). The first raw {@code user_roles} link used to be taken,
     * which filed a break-glass at hospital B under ROLE_NURSE from an
     * inactive assignment at hospital A (QA D110, D165) and a receptionist's
     * check-in under a leftover ROLE_PATIENT (QA D132).
     */
    private String effectiveRoleOf(User user, String hospitalName) {
        List<UserRoleHospitalAssignment> rows = assignmentRepository.findAllByUserId(user.getId());
        if (hospitalName != null && !hospitalName.isBlank()) {
            Optional<String> atHospital = rows.stream()
                .filter(a -> Boolean.TRUE.equals(a.getActive()))
                .filter(a -> a.getHospital() != null && hospitalName.equals(a.getHospital().getName()))
                .map(UserRoleHospitalAssignment::getRole)
                .filter(Objects::nonNull)
                .map(com.example.hms.model.Role::getCode)
                .filter(Objects::nonNull)
                .sorted()
                .findFirst();
            if (atHospital.isPresent()) {
                return atHospital.get();
            }
        }
        return EffectiveRoles.codes(user, rows).stream().sorted().findFirst().orElse(null);
    }

    /**
     * The patient a PATIENT-typed row names only by its resource name (a full
     * name, an email, a phone number, an MRN).
     *
     * <p>QA round 16 residual #13 (class: an audit row's patient taken as the
     * first free-text match in the whole database). The desk records shared
     * family numbers and a name or an email can belong to several people, so
     * "the first holder" filed a disclosure row under somebody else, possibly
     * at another hospital. The rule now: the request's own patient id wins;
     * otherwise only patients actively registered at the event's hospital are
     * candidates, and the name resolves only when exactly one of them matches.
     * No hospital, or two holders, leaves the resource unresolved: an access
     * row with no patient is honest, one under the wrong patient is not.
     */
    private String resolvePatientResourceId(AuditEventRequestDTO requestDTO, String resourceId, String resourceName,
                                            UserRoleHospitalAssignment assignment) {
        if (resourceId != null && !resourceId.isBlank()) {
            return resourceId;
        }
        if (requestDTO.getPatientId() != null) {
            return requestDTO.getPatientId().toString();
        }
        if (resourceName == null || resourceName.isBlank()) {
            return resourceId;
        }
        UUID hospitalId = eventHospitalId(requestDTO, assignment);
        if (hospitalId == null) {
            return resourceId;
        }
        String identifier = resourceName.trim();
        java.util.Set<UUID> holders = new java.util.LinkedHashSet<>();
        registrationRepository.findActiveByHospitalIdAndIdentifier(hospitalId, identifier).stream()
            .map(r -> r.getPatient() != null ? r.getPatient().getId() : null)
            .filter(Objects::nonNull)
            .forEach(holders::add);
        if (identifier.matches("\\+?\\d{6,}")) {
            holders.addAll(phoneHoldersAt(identifier, hospitalId, assignment));
        }
        if (holders.size() != 1) {
            if (holders.size() > 1) {
                log.debug("[AUDIT] PATIENT resource name matches {} patients at the event's hospital; left unresolved",
                    holders.size());
            }
            return resourceId;
        }
        return holders.iterator().next().toString();
    }

    /** The hospital the event happened at: the request's, else its assignment's. */
    private static UUID eventHospitalId(AuditEventRequestDTO requestDTO, UserRoleHospitalAssignment assignment) {
        if (requestDTO.getHospitalId() != null) {
            return requestDTO.getHospitalId();
        }
        return assignment != null && assignment.getHospital() != null ? assignment.getHospital().getId() : null;
    }

    /**
     * Every patient registered at {@code hospitalId} whose primary or
     * secondary number is {@code number}: as stored, or the same subscriber
     * (QA D942, the hospital's calling code for a national number).
     */
    private java.util.Set<UUID> phoneHoldersAt(String number, UUID hospitalId, UserRoleHospitalAssignment assignment) {
        java.util.Set<UUID> holders = new java.util.LinkedHashSet<>();
        java.util.stream.Stream.concat(
                patientRepository.findAllByPhoneNumberPrimary(number).stream(),
                patientRepository.findAllByPhoneNumberSecondary(number).stream())
            .map(Patient::getId)
            .filter(Objects::nonNull)
            .filter(id -> registrationRepository.isPatientRegisteredInHospitalFixed(id, hospitalId))
            .forEach(holders::add);
        String key = com.example.hms.utility.PatientMatchKeys.phoneKey(number);
        if (com.example.hms.utility.PatientMatchKeys.isSubscriberKey(key)) {
            String country = assignment != null && assignment.getHospital() != null
                    && hospitalId.equals(assignment.getHospital().getId())
                ? assignment.getHospital().getCountry()
                : hospitalRepository.findById(hospitalId).map(com.example.hms.model.Hospital::getCountry).orElse(null);
            String callingCode = com.example.hms.utility.PhoneNumbers.callingCodeForCountry(country);
            patientRepository.findAllByPhoneSubscriberAtHospital("%" + key, hospitalId,
                    org.springframework.data.domain.PageRequest.of(0, PatientRepository.PHONE_SUBSCRIBER_CAP)).stream()
                .filter(p -> com.example.hms.utility.PatientMatchKeys.samePhone(
                        p.getPhoneNumberPrimary(), number, callingCode)
                    || com.example.hms.utility.PatientMatchKeys.samePhone(
                        p.getPhoneNumberSecondary(), number, callingCode))
                .map(Patient::getId)
                .filter(Objects::nonNull)
                .forEach(holders::add);
        }
        return holders;
    }

    /** {@link UUID#fromString} without the throw. */
    private UUID parseUuidOrNull(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(candidate.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * Helper method to convert the details object to a JSON string.
     */
    private String convertDetailsToString(Object details) {
        if (details == null) {
            return null;
        }
        if (details instanceof String string) {
            return string;
        }
        try {
            return objectMapper.writeValueAsString(details);
        } catch (JacksonException e) {
            log.warn("Could not serialize audit event details: {}", e.getMessage());
            return "{\"error\":\"Could not serialize details object\"}";
        }
    }

    // ── Cognitive-complexity extracts (Sonar S3776) ───────────────────────────

    /** (actorType, userName) pair derived from the resolved user + request. */
    private record ActorContext(ActorType actorType, String userName) {}

    /** (userId, username) pair for the impersonating super-admin, if any. */
    private record ImpersonatorIdentity(UUID userId, String username) {}

    private ActorContext resolveActorContext(AuditEventRequestDTO requestDTO, User user) {
        if (user != null) {
            return new ActorContext(ActorType.USER, user.getFirstName() + " " + user.getLastName());
        }
        if (requestDTO.getUserName() != null && !requestDTO.getUserName().isBlank()) {
            return new ActorContext(ActorType.SYSTEM, requestDTO.getUserName());
        }
        return new ActorContext(ActorType.SYSTEM, "SYSTEM");
    }

    /**
     * MVP-4 — caller may have explicitly set impersonator fields on the request
     * (boundary events from SupportImpersonationService); for every other event
     * we read the request-scoped ImpersonationContext so any action taken under
     * a support-impersonation token carries the real super-admin's identity
     * even though {@code user} points at the impersonated target.
     */
    private ImpersonatorIdentity resolveImpersonatorIdentity(AuditEventRequestDTO requestDTO) {
        UUID userId = requestDTO.getImpersonatorUserId();
        String username = requestDTO.getImpersonatorUsername();
        if (userId != null && username != null) {
            return new ImpersonatorIdentity(userId, username);
        }
        ImpersonationContext ctx = ImpersonationContextHolder.get().orElse(null);
        if (ctx == null) {
            return new ImpersonatorIdentity(userId, username);
        }
        return new ImpersonatorIdentity(
            userId != null ? userId : ctx.impersonatorUserId(),
            username != null ? username : ctx.impersonatorUsername()
        );
    }
}

